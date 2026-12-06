package cn.normanclub.payment;

import cn.normanclub.common.ApiException;
import com.wechat.pay.java.core.RSAPublicKeyConfig;
import com.wechat.pay.java.core.cipher.AeadCipher;
import com.wechat.pay.java.core.cipher.PrivacyEncryptor;
import com.wechat.pay.java.core.cipher.Signer;
import com.wechat.pay.java.core.cipher.Verifier;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class WechatMerchantTransferClient {
    private static final String ORIGIN = "https://api.mch.weixin.qq.com";
    private static final int MAX_BODY = 65_536;
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private final OkHttpClient http;
    private final Clock clock;
    private final String merchantId;
    private final JsonMapper json;
    private final Signer signer;
    private final Verifier verifier;
    private final PrivacyEncryptor encryptor;
    private final AeadCipher notificationCipher;

    WechatMerchantTransferClient(WechatMerchantTransferCredentials merchant, Clock clock, OkHttpClient http, JsonMapper json) {
        this.http = http;
        this.clock = clock;
        this.merchantId = merchant.merchantId();
        this.json = json.rebuild().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
        var sdk = new RSAPublicKeyConfig.Builder().merchantId(merchant.merchantId())
            .privateKeyFromPath(merchant.privateKeyPath()).merchantSerialNumber(merchant.serial())
            .publicKeyFromPath(merchant.publicKeyPath()).publicKeyId(merchant.publicKeyId())
            .apiV3Key(merchant.apiKey()).build();
        signer = sdk.createSigner();
        verifier = sdk.createVerifier();
        encryptor = sdk.createEncryptor();
        notificationCipher = sdk.createAeadCipher();
    }

    String encryptName(String realName) {
        try {
            return encryptor.encrypt(realName);
        } catch (RuntimeException ex) {
            throw unavailable();
        }
    }

    JsonNode get(String path, boolean transferQuery) {
        return exchange("GET", path, null, transferQuery);
    }

    JsonNode post(String path, Map<String, Object> request) {
        return exchange("POST", path, request, false);
    }

    private JsonNode exchange(String method, String path, Map<String, Object> payload, boolean transferQuery) {
        try {
            var target = URI.create(ORIGIN + path);
            String body = payload == null ? "" : json.writeValueAsString(payload);
            // Use the SDK signer without exposing the signed request or provider body to the HTTP logger.
            long time = clock.instant().getEpochSecond();
            String nonce = UUID.randomUUID().toString().replace("-", "");
            var signature = signer.sign(method + "\n" + target.getRawPath() + "\n" + time + "\n" + nonce + "\n" + body + "\n");
            String authorization = "WECHATPAY2-SHA256-RSA2048 mchid=\"" + merchantId + "\",nonce_str=\"" + nonce
                + "\",timestamp=\"" + time + "\",serial_no=\"" + signature.getCertificateSerialNumber()
                + "\",signature=\"" + signature.getSign() + "\"";
            var request = new Request.Builder().url(target.toString()).header("Authorization", authorization)
                .header("Accept", "application/json").header("Wechatpay-Serial", encryptor.getWechatpaySerial())
                .method(method, payload == null ? null : RequestBody.create(body, JSON)).build();
            try (var response = http.newCall(request).execute()) {
                var responseBody = response.body();
                if (responseBody == null) throw unavailable();
                String raw = utf8(responseBody.byteStream().readNBytes(MAX_BODY + 1));
                if (!verified(name -> only(response.headers(name)), raw)) throw unavailable();
                JsonNode data = object(raw);
                if (response.code() == 200) return data;
                if (transferQuery && response.code() == 404
                    && "NOT_FOUND".equals(data.path("code").asText(""))) {
                    throw new WechatMerchantTransferGateway.BillNotFound();
                }
            }
        } catch (WechatMerchantTransferGateway.BillNotFound ex) {
            throw ex;
        } catch (IOException | RuntimeException ex) {
            throw unavailable();
        }
        throw unavailable();
    }

    record Notification(String eventType, JsonNode resource) {}

    Notification verifyAuthorizationNotification(Map<String, String> headers, byte[] body) {
        try {
            String raw = utf8(body);
            if (!verified(name -> only(headers.entrySet().stream()
                    .filter(entry -> entry.getKey().equalsIgnoreCase(name)).map(Map.Entry::getValue).toList()), raw)) {
                throw invalidNotification();
            }
            JsonNode envelope = object(raw);
            JsonNode resource = envelope.path("resource");
            if (!"encrypt-resource".equals(envelope.path("resource_type").asText(""))
                || !"AEAD_AES_256_GCM".equals(resource.path("algorithm").asText(""))
                || !"mch_payment".equals(resource.path("original_type").asText(""))) throw invalidNotification();
            byte[] aad = resource.path("associated_data").asText("").getBytes(StandardCharsets.UTF_8);
            byte[] nonce = resource.path("nonce").asText("").getBytes(StandardCharsets.UTF_8);
            if (nonce.length != 12) throw invalidNotification();
            byte[] ciphertext = Base64.getDecoder().decode(resource.path("ciphertext").asText(""));
            String plaintext = notificationCipher.decrypt(aad, nonce, ciphertext);
            return new Notification(envelope.path("event_type").asText(""), object(plaintext));
        } catch (IOException | RuntimeException ex) {
            throw invalidNotification();
        }
    }

    private boolean verified(Function<String, String> header, String body) {
        String time = header.apply("Wechatpay-Timestamp");
        String nonce = header.apply("Wechatpay-Nonce");
        String serial = header.apply("Wechatpay-Serial");
        String signature = header.apply("Wechatpay-Signature");
        return verifier.getSerialNumber().equals(serial) && time.matches("[0-9]{10,12}")
            && Math.abs(clock.instant().getEpochSecond() - Long.parseLong(time)) <= 300
            && nonce.matches("[\\x21-\\x7e]{1,128}") && signature.matches("[A-Za-z0-9+/=]{1,1024}")
            && verifier.verify(serial, time + "\n" + nonce + "\n" + body + "\n", signature);
    }

    private static String only(java.util.List<String> values) {
        return values.size() == 1 && values.getFirst() != null ? values.getFirst() : "";
    }

    private static String utf8(byte[] bytes) throws IOException {
        if (bytes.length == 0 || bytes.length > MAX_BODY) throw unavailable();
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    }

    private JsonNode object(String raw) {
        JsonNode tree = json.readTree(raw);
        if (tree == null || !tree.isObject()) throw unavailable();
        return tree;
    }

    static ApiException unavailable() { return new ApiException(503, "微信转账渠道结果待核对"); }

    static ApiException invalidNotification() { return new ApiException(400, "微信收款授权通知核验未通过"); }
}
