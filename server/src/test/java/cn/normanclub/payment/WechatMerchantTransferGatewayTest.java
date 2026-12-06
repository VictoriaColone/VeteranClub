package cn.normanclub.payment;

import cn.normanclub.common.ApiException;
import cn.normanclub.config.ClubConfig;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class WechatMerchantTransferGatewayTest {
    private static final String APP = "wx0011223344556677";
    private static final String OTHER_APP = "wx7766554433221100";
    private static final String MERCHANT = "1234567890";
    private static final String PAYIN_MERCHANT = "9876543210";
    private static final String SERIAL = "A".repeat(40);
    private static final String PLATFORM_ID = "PUB_KEY_ID_12345678";
    private static final String API_KEY = "0123456789abcdef0123456789abcdef";
    private static final String AUTH_NO = "WA123";
    private static final String AUTH_ID = "201202504101000123456789012";
    private static final String OPEN_ID = "op_fixture_specific_to_app";
    private static final String BILL = "WT123";
    private static final String TRANSFER_BILL = "1330000071100999991182020050700019480001";
    private static final String TIME = "2026-12-06T22:00:00+08:00";
    private static final String NONCE = "fixture-signature-nonce";
    private static final String CONFIRMED = "MCHTRANSFER.AUTHORIZATION.CONFIRMED";
    private static final String CLOSED = "MCHTRANSFER.AUTHORIZATION.CLOSED";
    private static final String PREFIX = "club.wechat-transfer.";
    private static final Clock CLOCK = Clock.fixed(Instant.parse(TIME), ZoneOffset.UTC);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    @TempDir Path directory;
    private KeyPair platform, merchant;
    private MockEnvironment env;
    private final ArrayDeque<Reply> replies = new ArrayDeque<>();
    private final ArrayDeque<Request> requests = new ArrayDeque<>();

    @BeforeEach void prepare() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        platform = generator.generateKeyPair();
        merchant = generator.generateKeyPair();
        env = new MockEnvironment().withProperty("club.encryption-key", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")
            .withProperty("club.hash-key", "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=")
            .withProperty("club.allowed-origins", "https://payments.example")
            .withProperty("club.wechat-login.mini-enabled", "true").withProperty("club.wechat-login.mini-app-id", APP)
            .withProperty("club.wechat.merchant-id", PAYIN_MERCHANT).withProperty("club.wechat.app-id", OTHER_APP)
            .withProperty(PREFIX + "enabled", "true").withProperty(PREFIX + "merchant-id", MERCHANT)
            .withProperty(PREFIX + "app-id", APP).withProperty(PREFIX + "serial", SERIAL)
            .withProperty(PREFIX + "public-key-id", PLATFORM_ID).withProperty(PREFIX + "origin", "https://payments.example")
            .withProperty(PREFIX + "api-key-file", Files.writeString(directory.resolve("api-key"), API_KEY).toString())
            .withProperty(PREFIX + "private-key-path", pem("merchant.pem", "PRIVATE KEY", merchant.getPrivate().getEncoded()))
            .withProperty(PREFIX + "public-key-path", pem("platform.pem", "PUBLIC KEY", platform.getPublic().getEncoded()));
    }

    @Test void disabledPayoutAndDedicatedAccountNeverInheritsPayinCredentials() {
        env.setProperty(PREFIX + "enabled", "false");
        env.setProperty(PREFIX + "merchant-id", "");
        env.setProperty(PREFIX + "api-key-file", "");
        var off = gateway();
        assertFalse(off.enabled());
        assertEquals("", off.merchantId());
        assertEquals(503, assertThrows(ApiException.class, () -> off.query(BILL)).status);
        assertTrue(requests.isEmpty());
        env.setProperty(PREFIX + "enabled", "true");
        assertThrows(IllegalStateException.class, this::gateway);
        env.setProperty(PREFIX + "merchant-id", MERCHANT);
        env.setProperty(PREFIX + "app-id", OTHER_APP);
        assertThrows(IllegalStateException.class, this::gateway);
    }

    @Test void authorizesWithMiniIdentityAndVerifiesActiveAuthorization() throws Exception {
        reply(Map.of("out_authorization_no", AUTH_NO, "state", "WAIT_USER_CONFIRM",
            "package_info", "0002-fixture==", "create_time", TIME));
        reply(authorization(APP, "TAKING_EFFECT"));
        var gateway = gateway();
        var created = gateway.authorize(AUTH_NO, OPEN_ID, "测试队友");
        assertEquals("0002-fixture==", created.packageInfo());
        assertEquals(OPEN_ID, created.openId());
        Request request = requests.removeFirst();
        assertEquals("POST", request.method());
        assertEquals("/v3/fund-app/mch-transfer/user-confirm-authorization", request.url().encodedPath());
        JsonNode sent = checkedRequest(request);
        assertEquals(AUTH_NO, sent.path("out_authorization_no").asText());
        assertEquals(APP, sent.path("appid").asText());
        assertEquals(OPEN_ID, sent.path("openid").asText());
        assertEquals("1005", sent.path("transfer_scene_id").asText());
        assertEquals("https://payments.example/api/v1/payments/notify/wechat-transfer-authorization",
            sent.path("authorization_notify_url").asText());
        var active = gateway.queryAuthorization(AUTH_NO);
        assertEquals("TAKING_EFFECT", active.state());
        assertEquals(AUTH_ID, active.authorizationId());
        assertEquals(CLOCK.millis(), active.authorizedAt());
        assertNull(active.packageInfo());
        assertTrue(requests.removeFirst().url().encodedPath().endsWith("/out-authorization-no/" + AUTH_NO));
    }

    @Test void sendsCompensationUnderDedicatedMerchantWithoutTransferCallbackOrOpenId() throws Exception {
        reply(bill(MERCHANT));
        var confirmedBill = new LinkedHashMap<>(bill(MERCHANT));
        confirmedBill.put("transfer_amount", 851);
        reply(confirmedBill);
        var gateway = gateway();
        assertEquals(MERCHANT, gateway.merchantId());
        assertEquals(20_000, gateway.singleLimitFen());
        assertEquals(20_000, gateway.userDailyLimitFen());
        assertEquals(500_000, gateway.merchantDailyLimitFen());
        var sent = gateway.submit(BILL, AUTH_ID, 851, "张三");
        assertEquals("SUCCESS", sent.state());
        assertNull(sent.amountFen());
        assertNull(sent.openId());
        assertEquals(TRANSFER_BILL, sent.transferBillNo());
        Request request = requests.removeFirst();
        assertEquals("/v3/fund-app/mch-transfer/transfer-bills/transfer", request.url().encodedPath());
        JsonNode body = checkedRequest(request);
        assertEquals(AUTH_ID, body.path("authorization_id").asText());
        assertEquals(BILL, body.path("out_bill_no").asText());
        assertEquals(APP, body.path("appid").asText());
        assertEquals("1005", body.path("transfer_scene_id").asText());
        assertEquals(851, body.path("transfer_amount").asInt());
        assertFalse(body.has("openid"));
        assertFalse(body.has("notify_url"));
        assertEquals("岗位类型", body.path("transfer_scene_report_infos").get(0).path("info_type").asText());
        assertEquals("报酬说明", body.path("transfer_scene_report_infos").get(1).path("info_type").asText());
        var rsa = Cipher.getInstance("RSA/ECB/OAEPWithSHA-1AndMGF1Padding");
        rsa.init(Cipher.DECRYPT_MODE, platform.getPrivate());
        assertEquals("张三", new String(rsa.doFinal(Base64.getDecoder().decode(body.path("user_name").asText())),
            StandardCharsets.UTF_8));
        assertEquals(851, gateway.query(BILL).amountFen());
        assertTrue(requests.removeFirst().url().encodedPath().endsWith("/out-bill-no/" + BILL));
    }

    @Test void treatsOnlySignedNotFoundAsAbsentAndRejectsWrongIdentityAndUnsignedSuccess() {
        var gateway = gateway();
        replies.add(new Reply(404, "{\"code\":\"NOT_FOUND\"}", true));
        replies.add(new Reply(404, "{\"code\":\"NOT_FOUND\"}", false));
        reply(bill(PAYIN_MERCHANT));
        replies.add(new Reply(200, JSON.writeValueAsString(bill(MERCHANT)), false));
        assertThrows(WechatMerchantTransferGateway.BillNotFound.class, () -> gateway.query(BILL));
        assertEquals(503, assertThrows(ApiException.class, () -> gateway.query(BILL)).status);
        assertEquals(503, assertThrows(ApiException.class, () -> gateway.submit(BILL, AUTH_ID, 851, "张三")).status);
        assertEquals(503, assertThrows(ApiException.class, () -> gateway.submit(BILL, AUTH_ID, 851, "张三")).status);
        assertEquals(4, requests.size());
    }

    @Test void authenticatesAndDecryptsBothAuthorizationEventsAndRejectsMismatches() throws Exception {
        var gateway = gateway();
        String confirmed = notification(CONFIRMED, authorization(APP, "TAKING_EFFECT"));
        assertEquals(AUTH_ID, notification(gateway, confirmed, CLOCK.instant().getEpochSecond()).authorizationId());
        String closed = notification(CLOSED, authorization(APP, "CLOSED"));
        assertEquals(CLOCK.millis(), notification(gateway, closed, CLOCK.instant().getEpochSecond()).closedAt());
        String wrongApp = notification(CONFIRMED, authorization(OTHER_APP, "TAKING_EFFECT"));
        assertEquals(400, assertThrows(ApiException.class,
            () -> notification(gateway, wrongApp, CLOCK.instant().getEpochSecond())).status);
        String mismatch = notification(CLOSED, authorization(APP, "TAKING_EFFECT"));
        assertEquals(400, assertThrows(ApiException.class,
            () -> notification(gateway, mismatch, CLOCK.instant().getEpochSecond())).status);
        assertEquals(400, assertThrows(ApiException.class,
            () -> notification(gateway, confirmed, CLOCK.instant().getEpochSecond() - 301)).status);
        assertTrue(requests.isEmpty());
    }

    private WechatMerchantTransferGateway gateway() {
        var http = new OkHttpClient.Builder().addInterceptor(chain -> {
            requests.add(chain.request());
            Reply reply = replies.removeFirst();
            var response = new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(reply.status()).message("fixture").body(ResponseBody.create(reply.body(), MediaType.get("application/json")));
            if (reply.signed()) headers(reply.body(), CLOCK.instant().getEpochSecond()).forEach(response::header);
            return response.build();
        }).build();
        return new WechatMerchantTransferGateway(env, new ClubConfig(env), CLOCK, JSON, http);
    }

    private JsonNode checkedRequest(Request request) throws Exception {
        Buffer buffer = new Buffer();
        request.body().writeTo(buffer);
        String body = buffer.readUtf8();
        String authorization = request.header("Authorization");
        String prefix = "WECHATPAY2-SHA256-RSA2048 ";
        assertNotNull(authorization);
        assertTrue(authorization.startsWith(prefix));
        Map<String, String> parts = new LinkedHashMap<>();
        for (String part : authorization.substring(prefix.length()).split(",")) {
            String[] tokens = part.strip().split("=", 2);
            parts.put(tokens[0], tokens[1].replace("\"", ""));
        }
        assertEquals(MERCHANT, parts.get("mchid"));
        assertEquals(SERIAL, parts.get("serial_no"));
        assertEquals(PLATFORM_ID, request.header("Wechatpay-Serial"));
        var verifier = Signature.getInstance("SHA256withRSA");
        verifier.initVerify(merchant.getPublic());
        verifier.update((request.method() + "\n" + request.url().encodedPath() + "\n" + parts.get("timestamp")
            + "\n" + parts.get("nonce_str") + "\n" + body + "\n").getBytes(StandardCharsets.UTF_8));
        assertTrue(verifier.verify(Base64.getDecoder().decode(parts.get("signature"))));
        return JSON.readTree(body);
    }

    private static Map<String, Object> authorization(String app, String state) {
        var data = new LinkedHashMap<String, Object>(Map.of("out_authorization_no", AUTH_NO, "appid", app,
            "openid", OPEN_ID, "authorization_id", AUTH_ID, "state", state, "authorize_time", TIME));
        if ("CLOSED".equals(state)) data.put("close_info", Map.of("close_time", TIME, "close_reason", "USER_CLOSE"));
        return data;
    }

    private static Map<String, Object> bill(String merchant) {
        return Map.of("mch_id", merchant, "appid", APP, "out_bill_no", BILL, "transfer_bill_no", TRANSFER_BILL,
            "state", "SUCCESS", "create_time", TIME, "update_time", TIME);
    }

    private void reply(Map<String, Object> data) { replies.add(new Reply(200, JSON.writeValueAsString(data), true)); }

    private record Reply(int status, String body, boolean signed) {}

    private Map<String, String> headers(String body, long timestamp) {
        return Map.of("Wechatpay-Timestamp", Long.toString(timestamp), "Wechatpay-Nonce", NONCE,
            "Wechatpay-Serial", PLATFORM_ID, "Wechatpay-Signature", sign(platform.getPrivate(), timestamp + "\n" + NONCE + "\n" + body + "\n"));
    }

    private static String sign(PrivateKey key, String message) {
        try {
            var signer = Signature.getInstance("SHA256withRSA");
            signer.initSign(key);
            signer.update(message.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(signer.sign());
        } catch (java.security.GeneralSecurityException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String notification(String type, Map<String, Object> clear) throws Exception {
        String nonce = "nonce0123456", aad = "mch_payment";
        var aes = Cipher.getInstance("AES/GCM/NoPadding");
        aes.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(API_KEY.getBytes(StandardCharsets.UTF_8), "AES"),
            new GCMParameterSpec(128, nonce.getBytes(StandardCharsets.UTF_8)));
        aes.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
        var ciphertext = Base64.getEncoder().encodeToString(aes.doFinal(JSON.writeValueAsBytes(clear)));
        return JSON.writeValueAsString(Map.of("event_type", type, "resource_type", "encrypt-resource", "resource", Map.of(
            "algorithm", "AEAD_AES_256_GCM", "original_type", "mch_payment", "nonce", nonce,
            "associated_data", aad, "ciphertext", ciphertext)));
    }

    private WechatMerchantTransferGateway.Authorization notification(WechatMerchantTransferGateway gateway,
                                                                      String body, long timestamp) {
        return gateway.verifyAuthorizationNotification(headers(body, timestamp), body.getBytes(StandardCharsets.UTF_8));
    }

    private String pem(String filename, String type, byte[] key) throws Exception {
        String payload = Base64.getMimeEncoder(64, new byte[] {10}).encodeToString(key);
        return Files.writeString(directory.resolve(filename), "-----BEGIN " + type + "-----\n" + payload
            + "\n-----END " + type + "-----\n").toString();
    }
}
