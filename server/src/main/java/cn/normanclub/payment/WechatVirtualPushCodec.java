package cn.normanclub.payment;

import cn.normanclub.common.ApiException;
import cn.normanclub.security.Crypto;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static cn.normanclub.common.ApiException.require;

/** WeChat's JSON message push in safe mode, which uses a separate token and AES key. */
final class WechatVirtualPushCodec {
    private static final int PREFIX_BYTES = 20;
    private static final int PADDING_BLOCK_BYTES = 32;
    // WeChat can retry payment push up to 15 times with exponential backoff.
    private static final long MAX_MESSAGE_AGE = 86_400;
    private static final long FUTURE_TOLERANCE = 300;

    private final String token;
    private final byte[] key;
    private final Clock clock;
    private final JsonMapper json;

    WechatVirtualPushCodec(String token, String encodingAesKey, Clock clock, JsonMapper json) {
        if (!token.matches("[A-Za-z0-9]{3,32}") || !encodingAesKey.matches("[A-Za-z0-9+/]{43}")) {
            throw new IllegalArgumentException("微信虚拟支付推送凭据格式无效");
        }
        this.token = token;
        this.key = Base64.getDecoder().decode(encodingAesKey + "=");
        this.clock = clock;
        this.json = json;
    }

    String echo(String timestamp, String nonce, String signature, String echo) {
        validateSignature(timestamp, nonce, signature, null);
        require(echo != null && echo.matches("[A-Za-z0-9_-]{1,128}"), 400, "微信推送验证内容无效");
        return echo;
    }

    JsonNode decrypt(String timestamp, String nonce, String signature, String appId, byte[] body) {
        String cipherText = parse(body).path("Encrypt").asText("");
        require(!cipherText.isEmpty() && cipherText.length() <= 65_536, 400, "微信推送密文无效");
        validateSignature(timestamp, nonce, signature, cipherText);
        byte[] data = unpack(cipherText);
        int messageLength = ByteBuffer.wrap(data, 16, Integer.BYTES).getInt();
        require(messageLength > 0 && messageLength <= data.length - PREFIX_BYTES, 400, "微信推送消息无效");
        int appOffset = PREFIX_BYTES + messageLength;
        String receiver = new String(data, appOffset, data.length - appOffset, StandardCharsets.UTF_8);
        require(Crypto.equal(appId, receiver), 403, "微信推送 AppID 不匹配");
        return parse(Arrays.copyOfRange(data, PREFIX_BYTES, appOffset));
    }

    private void validateSignature(String timestamp, String nonce, String provided, String cipherText) {
        require(timestamp != null && timestamp.matches("[0-9]{1,12}")
                && nonce != null && nonce.matches("[A-Za-z0-9_-]{1,128}")
                && provided != null && provided.matches("[0-9a-f]{40}"), 400, "微信推送签名参数无效");
        long seconds = Long.parseLong(timestamp);
        long now = clock.instant().getEpochSecond();
        require(seconds >= now - MAX_MESSAGE_AGE && seconds <= now + FUTURE_TOLERANCE,
                403, "微信推送签名已过期");
        String[] parts = cipherText == null ? new String[]{token, timestamp, nonce}
                : new String[]{token, timestamp, nonce, cipherText};
        Arrays.sort(parts);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-1")
                    .digest(String.join("", parts).getBytes(StandardCharsets.UTF_8));
            require(Crypto.equal(HexFormat.of().formatHex(digest), provided), 403, "微信推送签名无效");
        } catch (GeneralSecurityException impossible) {
            throw new IllegalStateException("微信推送签名算法不可用", impossible);
        }
    }

    private byte[] unpack(String encoded) {
        byte[] padded;
        try {
            byte[] cipherText = Base64.getDecoder().decode(encoded);
            require(cipherText.length > 0 && cipherText.length % PADDING_BLOCK_BYTES == 0,
                    400, "微信推送密文无效");
            Cipher aes = Cipher.getInstance("AES/CBC/NoPadding");
            aes.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(key, 0, 16));
            padded = aes.doFinal(cipherText);
        } catch (GeneralSecurityException | IllegalArgumentException ex) {
            throw new ApiException(400, "微信推送密文无效");
        }
        int padding = Byte.toUnsignedInt(padded[padded.length - 1]);
        require(padding >= 1 && padding <= PADDING_BLOCK_BYTES && padded.length - padding >= PREFIX_BYTES,
                400, "微信推送消息无效");
        for (int i = padded.length - padding; i < padded.length; i++) {
            require(padded[i] == padding, 400, "微信推送消息无效");
        }
        return Arrays.copyOf(padded, padded.length - padding);
    }

    private JsonNode parse(byte[] bytes) {
        try {
            JsonNode result = json.readTree(bytes);
            require(result != null && result.isObject(), 400, "微信推送消息格式无效");
            return result;
        } catch (JacksonException ex) {
            throw new ApiException(400, "微信推送消息格式无效");
        }
    }
}
