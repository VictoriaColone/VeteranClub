package cn.normanclub.payment;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.time.*;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.spec.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.json.JsonMapper;
import com.wechat.pay.java.service.payments.model.Transaction;
import com.wechat.pay.java.service.payments.model.TransactionAmount;
import cn.normanclub.business.Rows;
import cn.normanclub.common.ApiException;
import cn.normanclub.config.ClubConfig;
import cn.normanclub.security.Crypto;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WechatGatewayTest {
    private static final String PUBLIC_KEY_ID = "PUB_KEY_ID_0001";
    private static final String SHARED_APP = "wx1234567890123456";
    private static final String NATIVE_APP = "wx9876543210987654";
    @TempDir Path root;KeyPair platform;WechatGateway gateway;
    final Clock clock=Clock.fixed(Instant.parse("2026-11-02T01:00:00Z"),ZoneOffset.UTC);
    final JsonMapper json=JsonMapper.builder().build();final String apiKey="0123456789abcdef0123456789abcdef";
    MockEnvironment base(){return new MockEnvironment().withProperty("club.encryption-key","AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=").withProperty("club.hash-key","AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=").withProperty("club.allowed-origins","https://payments.example");}
    String pem(String name,String type,byte[] bytes)throws Exception{Path p=root.resolve(name);Files.writeString(p,"-----BEGIN "+type+"-----\n"+Base64.getMimeEncoder(64,new byte[]{10}).encodeToString(bytes)+"\n-----END "+type+"-----\n");return p.toString();}
    MockEnvironment merchantEnvironment() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        platform = generator.generateKeyPair();
        var merchant = generator.generateKeyPair();
        return base()
            .withProperty("club.wechat.merchant-id", "1234567890")
            .withProperty("club.wechat.app-id", "wx1234567890123456")
            .withProperty("club.wechat.serial", "A".repeat(40))
            .withProperty("club.wechat.origin", "https://payments.example")
            .withProperty("club.wechat.public-key-id", PUBLIC_KEY_ID)
            .withProperty("club.wechat.private-key-path", pem("merchant.pem", "PRIVATE KEY", merchant.getPrivate().getEncoded()))
            .withProperty("club.wechat.public-key-path", pem("platform.pem", "PUBLIC KEY", platform.getPublic().getEncoded()))
            .withProperty("club.wechat.api-key-file", Files.writeString(root.resolve("api-key"), apiKey).toString());
    }
    WechatGateway gateway(MockEnvironment env) {
        return new WechatGateway(new WechatConfig(env,new ClubConfig(env)),mock(WechatIdentityMapper.class),mock(cn.normanclub.business.OrderMapper.class),mock(Crypto.class),clock,json);
    }
    private MockEnvironment jsapiEnvironment(boolean jobsEnabled) throws Exception {
        return merchantEnvironment()
            .withProperty("club.jobs-enabled", Boolean.toString(jobsEnabled))
            .withProperty("club.wechat.enabled", "true")
            .withProperty("club.wechat.app-secret-file", Files.writeString(root.resolve("app-secret"), "fixtureAppSecret123456789").toString());
    }
    void configured(boolean jobsEnabled) throws Exception {
        gateway = gateway(jsapiEnvironment(jobsEnabled));
    }
    private WechatGateway splitGateway() throws Exception {
        return gateway(jsapiEnvironment(true).withProperty("club.wechat.native-app-id", NATIVE_APP)
                .withProperty("club.wechat.native-enabled", "true").withProperty("club.wechat.h5-enabled", "true"));
    }
    byte[] payload(String app)throws Exception{return payload(app, "JSAPI");}
    byte[] payload(String app, String tradeType)throws Exception{
        String plain=json.writeValueAsString(Map.of("appid",app,"mchid","1234567890","out_trade_no","a".repeat(32),"transaction_id","fixture-txn","trade_state","SUCCESS","trade_type",tradeType,"amount",Map.of("total",100,"currency","CNY")));
        String nonce="0123456789ab",aad="transaction";var cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(apiKey.getBytes(StandardCharsets.UTF_8),"AES"),new GCMParameterSpec(128,nonce.getBytes(StandardCharsets.UTF_8)));cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));String encrypted=Base64.getEncoder().encodeToString(cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8)));
        return json.writeValueAsBytes(Map.of("id","fixture-event","event_type","TRANSACTION.SUCCESS","resource_type","encrypt-resource","resource",Map.of("algorithm","AEAD_AES_256_GCM","ciphertext",encrypted,"associated_data",aad,"nonce",nonce,"original_type","transaction")));
    }
    Map<String,String> signed(byte[] body,long timestamp)throws Exception{String nonce="fixture-notification";var signature=Signature.getInstance("SHA256withRSA");signature.initSign(platform.getPrivate());signature.update((timestamp+"\n"+nonce+"\n"+new String(body,StandardCharsets.UTF_8)+"\n").getBytes(StandardCharsets.UTF_8));return Map.of("wechatpay-timestamp",Long.toString(timestamp),"wechatpay-nonce",nonce,"wechatpay-serial",PUBLIC_KEY_ID,"wechatpay-signature",Base64.getEncoder().encodeToString(signature.sign()));}
    @Test void nativeOnlyStartsWithoutOfficialAccountSecretAndVerifiesNativeNotification() throws Exception {
        gateway = gateway(merchantEnvironment().withProperty("club.wechat.native-enabled", "true")
            .withProperty("club.jobs-enabled", "true"));
        assertTrue(gateway.configured());
        assertNull(gateway.checkoutUnavailableReason("wechat_native"));
        assertNotNull(gateway.checkoutUnavailableReason("wechat"));
        assertNotNull(gateway.checkoutUnavailableReason("wechat_h5"));
        var body = payload("wx1234567890123456", "NATIVE");
        var headers = new HashMap<>(signed(body, clock.instant().getEpochSecond()));
        assertEquals("wechat_native", gateway.verify(headers, body).channel());
        headers.put("wechatpay-serial", "PUB_KEY_ID_0002");
        assertThrows(ApiException.class, () -> gateway.verify(headers, body));
    }
    @Test void nativeStartupRejectsInvalidWechatPayPublicKeyId() throws Exception {
        var env = merchantEnvironment().withProperty("club.wechat.native-enabled", "true");
        for (String invalid : List.of("PUB_KEY_ID_", "PUB_KEY_ID_typo", "A".repeat(40))) {
            env.setProperty("club.wechat.public-key-id", invalid);
            assertTrue(assertThrows(IllegalStateException.class, () -> gateway(env)).getMessage().contains("微信支付公钥 ID"));
        }
    }
    @Test void nativeAppCanStandAloneAndAnInvalidOverrideFailsAtStartup() throws Exception {
        var env = merchantEnvironment().withProperty("club.wechat.native-enabled", "true")
            .withProperty("club.wechat.app-id", "").withProperty("club.wechat.native-app-id", NATIVE_APP);
        gateway = gateway(env);
        assertNull(gateway.checkoutUnavailableReason("wechat_native"));
        var noApp = payload("", "JSAPI");
        assertThrows(ApiException.class, () -> gateway.verify(signed(noApp,clock.instant().getEpochSecond()),noApp));
        env.setProperty("club.wechat.native-app-id", "wx-invalid");
        assertThrows(IllegalStateException.class, () -> gateway(env));
    }
    @Test void eachSignedTradeProductAcceptsOnlyItsConfiguredApplication() throws Exception {
        gateway = splitGateway();
        for (var product : Map.of("JSAPI", "wechat", "MWEB", "wechat_h5", "NATIVE", "wechat_native").entrySet()) {
            boolean nativePay = product.getKey().equals("NATIVE");
            var valid = payload(nativePay ? NATIVE_APP : SHARED_APP, product.getKey());
            assertEquals(product.getValue(), gateway.verify(signed(valid,clock.instant().getEpochSecond()),valid).channel());
            var wrong = payload(nativePay ? SHARED_APP : NATIVE_APP, product.getKey());
            assertThrows(ApiException.class, () -> gateway.verify(signed(wrong,clock.instant().getEpochSecond()),wrong));
        }
    }
    @Test void queryMatchesLocalChannelAppEvenWhenWechatOmitsTradeType() throws Exception {
        gateway = splitGateway();
        Rows.Payment pay = new Rows.Payment();
        pay.id = "localpayment"; pay.channel = "wechat_native";
        var transaction = new Transaction();
        transaction.setMchid("1234567890"); transaction.setOutTradeNo(pay.id);
        transaction.setAppid(NATIVE_APP); transaction.setTradeState(Transaction.TradeStateEnum.NOTPAY);
        assertEquals("pending", gateway.queryResult(pay,transaction).state());
        transaction.setAppid(SHARED_APP);
        assertThrows(ApiException.class, () -> gateway.queryResult(pay,transaction));
        pay.channel = "wechat";
        transaction.setTradeType(Transaction.TradeTypeEnum.MWEB);
        transaction.setTradeState(Transaction.TradeStateEnum.CLOSED);
        assertThrows(ApiException.class, () -> gateway.queryResult(pay,transaction));
        pay.channel = "wechat_h5";
        assertEquals("closed", gateway.queryResult(pay,transaction).state());
        pay.channel = "wechat_native";
        transaction.setTradeType(Transaction.TradeTypeEnum.NATIVE);
        transaction.setTradeState(Transaction.TradeStateEnum.SUCCESS);
        assertThrows(ApiException.class, () -> gateway.queryResult(pay,transaction));
        transaction.setAppid(NATIVE_APP); transaction.setTransactionId("fixture-id");
        var amount = new TransactionAmount(); amount.setTotal(100); amount.setCurrency("CNY"); transaction.setAmount(amount);
        assertEquals("wechat_native", gateway.queryResult(pay,transaction).payment().channel());
        transaction.setTradeType(null);
        assertThrows(ApiException.class, () -> gateway.queryResult(pay,transaction));
    }
    @Test void disabledConfigurationDoesNotReadKeysOrAcceptPayments(){var env=base();var config=new WechatConfig(env,new ClubConfig(env));assertFalse(config.enabled);var disabled=new WechatGateway(config,null,null,null,clock,json);assertEquals(503,assertThrows(ApiException.class,()->disabled.verify(Map.of(),new byte[]{1})).status);}
    @Test void pausedJobsDisableCheckoutWhileSignedNotificationsStillVerify() throws Exception {
        configured(false);
        assertTrue(gateway.configured());
        assertEquals("微信支付服务暂停，请稍后再试。", gateway.checkoutUnavailableReason());
        var body = payload("wx1234567890123456");
        assertEquals(100, gateway.verify(signed(body, clock.instant().getEpochSecond()), body).amount());
    }
    @Test void officialSdkVerifiesSignatureAndDecryptsNotificationBeforeCrediting()throws Exception{configured(true);var body=payload("wx1234567890123456");var headers=signed(body,clock.instant().getEpochSecond());var verified=gateway.verify(headers,body);assertEquals(100,verified.amount());assertEquals("fixture-event",verified.eventId());assertEquals("wechat",verified.channel());body[body.length-2]^=1;assertEquals(400,assertThrows(ApiException.class,()->gateway.verify(headers,body)).status);}
    @Test void signedWebNotificationsIdentifyTheRealTradeProduct() throws Exception {
        configured(true);
        for (var scene: Map.of("MWEB","wechat_h5","NATIVE","wechat_native").entrySet()) {
            var body = payload("wx1234567890123456",scene.getKey());
            assertEquals(scene.getValue(), gateway.verify(signed(body,clock.instant().getEpochSecond()),body).channel());
            assertNotNull(gateway.checkoutUnavailableReason(scene.getValue())); // JSAPI permission alone does not enable either.
        }
        var other = payload("wx1234567890123456","APP");
        assertThrows(ApiException.class, () -> gateway.verify(signed(other,clock.instant().getEpochSecond()),other));
    }
    @Test void staleOrWrongAppNotificationIsRejectedEvenWhenSigned()throws Exception{configured(true);var body=payload("wx9999999999999999");assertThrows(ApiException.class,()->gateway.verify(signed(body,clock.instant().getEpochSecond()),body));var good=payload("wx1234567890123456");assertThrows(ApiException.class,()->gateway.verify(signed(good,clock.instant().getEpochSecond()-301),good));}
}
