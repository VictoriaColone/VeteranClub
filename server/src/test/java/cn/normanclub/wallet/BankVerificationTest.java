package cn.normanclub.wallet;

import cn.normanclub.auth.AuthMapper;
import cn.normanclub.auth.AuthService;
import cn.normanclub.common.ApiException;
import cn.normanclub.security.Actor;
import cn.normanclub.security.Crypto;
import com.aliyun.cloudauth20190307.models.BankMetaVerifyResponseBody;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE, properties={
    "spring.datasource.url=jdbc:h2:mem:bank_verification;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.datasource.username=sa","spring.datasource.password=","club.development=true","club.jobs-enabled=false",
    "club.encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
    "club.hash-key=AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE="})
class BankVerificationTest {
    private static final String HOLDER = "虚构测试";
    private static final String ID = "999999199001010016";
    private static final String CARD = "4111111111111111"; // Published test PAN.
    private static final String PASS = "BankFixture_42";
    private static final AtomicInteger SEQ = new AtomicInteger();
    @Autowired AuthService auth;
    @Autowired AuthMapper users;
    @Autowired PasswordEncoder passwords;
    @Autowired JdbcTemplate db;
    @Autowired Crypto crypto;
    @Autowired WalletService wallets;
    @Autowired WalletMapper walletDb;
    @MockitoBean BankVerificationProvider provider;
    Actor mini, web;

    @BeforeEach void member() {
        String phone = "1390000%04d".formatted(SEQ.incrementAndGet());
        var signup = auth.verifiedPhoneLogin(phone, true);
        mini = auth.authenticate(signup.token(), "user", true);
        users.userPasswordUpdate(mini.id(), passwords.encode(PASS));
        var login = auth.passwordLogin(phone, PASS, "192.0.2.8", false);
        web = auth.authenticate(login.token(), "user", false);
        db.update("UPDATE club_user SET real_name_cipher=?,id_number_cipher=?,identity_submitted_at=1 WHERE id=?",
            crypto.encrypt(HOLDER),crypto.encrypt(ID),mini.id());
        db.update("UPDATE service_profile SET approved=TRUE WHERE id=?",mini.playerId());
        db.update("INSERT INTO service_qualification(player_id,service_type,game_id,granted_at) VALUES(?,'escort','delta',1)",mini.playerId());
    }

    private Map<String,Object> form(String name, boolean consent, String password) {
        return Map.of("holder",name,"consent",consent,"password",password,"bankName","测试银行","bankNumber",CARD);
    }

    @Test void loadsOnlyExplicitDedicatedCredentials(@TempDir Path directory) throws Exception {
        Path credentials = directory.resolve("private.properties");
        var config = new MockEnvironment().withProperty("club.bank-verification.enabled","true")
            .withProperty("club.bank-verification.credentials-file",credentials.toString());
        assertThrows(IllegalStateException.class, () -> new BankVerificationProvider(config));
        Files.writeString(credentials,"access_key_id=test-fixture\naccess_key_secret=synthetic-fixture\n");
        assertTrue(new BankVerificationProvider(config).enabled());
    }

    @Test void onlyConfirmedConsistencyProducesVerifiedStatus() {
        var result = new BankMetaVerifyResponseBody.BankMetaVerifyResponseBodyResultObject().setBizCode("1").setSubCode("101");
        var body = new BankMetaVerifyResponseBody().setCode("200").setResultObject(result);
        assertDoesNotThrow(() -> BankVerificationProvider.checkResult(body));
        result.setSubCode(null);
        assertEquals(503, assertThrows(ApiException.class, () -> BankVerificationProvider.checkResult(body)).status);
        for (String noMatch : new String[]{"2","3"}) {
            result.setBizCode(noMatch);
            assertEquals(422, assertThrows(ApiException.class, () -> BankVerificationProvider.checkResult(body)).status);
        }
        body.setCode("Forbidden");
        assertEquals(503, assertThrows(ApiException.class, () -> BankVerificationProvider.checkResult(body)).status);
        assertFalse(new BankVerificationProvider(new MockEnvironment()).enabled());
        assertThrows(IllegalStateException.class, () -> new BankVerificationProvider(
            new MockEnvironment().withProperty("club.bank-verification.enabled","true")));
    }

    private void seedLegacyCard() {
        db.update("INSERT INTO member_bank_account(player_id,holder_cipher,number_cipher,bank_name,last_four,updated_at) VALUES(?,?,?,?,?,1)",
            mini.playerId(),crypto.encrypt(HOLDER),crypto.encrypt(CARD),"测试银行","1111");
    }

    @Test void bothClientsRequireVerifiedCardForNewWithdrawalsButHistoricalRequestsCanBeRecovered() {
        seedLegacyCard();
        var data = form(HOLDER,true,PASS);
        var take = Map.<String,Object>of("amount",100,"password",PASS);
        for (Actor client : new Actor[]{mini,web}) {
            assertEquals("manual_required",((Map<?,?>) wallets.summary(client).get("bank")).get("verification"));
            assertEquals(Map.of("enabled",false),wallets.verificationStatus(client));
            assertEquals(503, assertThrows(ApiException.class, () -> wallets.saveVerifiedBank(client,data)).status);
            assertEquals(409, assertThrows(ApiException.class, () -> wallets.withdraw(client,take,"fixture-key")).status);
        }
        when(provider.enabled()).thenReturn(true);
        doAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return null;
        }).when(provider).verify(HOLDER,ID,CARD);
        assertEquals("verified",wallets.saveVerifiedBank(mini,data).get("verification"));
        verify(provider).verify(HOLDER,ID,CARD);
        assertEquals(BankVerificationProvider.SOURCE,walletDb.bank(mini.playerId()).verificationProvider);
        assertEquals("verified", ((Map<?,?>)wallets.summary(web).get("bank")).get("verification"));
        db.update("INSERT INTO wallet_income(income_id,order_id,player_id,fund_mode,amount,release_at) VALUES(?,?,?,'real',100,0)",
            "fixture-income","fixture-order",mini.playerId());
        var request=wallets.withdraw(web,take,"web-sample");
        assertEquals("pending",request.get("status"));
        // Historical requests can have unverified account snapshots from before V15.
        db.update("UPDATE member_bank_account SET verification_provider=NULL WHERE player_id=?",mini.playerId());
        assertEquals(request.get("id"),wallets.withdraw(mini,take,"web-sample").get("id"));
        assertEquals(request.get("id"),wallets.withdraw(web,take,"web-sample").get("id"));
        assertEquals(409,assertThrows(ApiException.class,() -> wallets.withdraw(web,take,"fresh-key")).status);
        wallets.action(new Actor("st_fin","财务","finance",null,"tok_fin","staff",false),(String)request.get("id"),"reject",Map.of());
        assertEquals(100L,wallets.summary(web).get("available"));
    }

    @Test void consentPasswordOwnIdentityAndProviderFailureAllFailClosed() {
        when(provider.enabled()).thenReturn(true);
        assertThrows(ApiException.class, () -> wallets.saveVerifiedBank(mini,form(HOLDER,false,PASS)));
        assertThrows(ApiException.class, () -> wallets.saveVerifiedBank(mini,form(HOLDER,true,"not-the-password")));
        assertThrows(ApiException.class, () -> wallets.saveVerifiedBank(mini,form("其他姓名",true,PASS)));
        verify(provider,never()).verify(anyString(),anyString(),anyString());
        doThrow(new ApiException(422,"核验未通过")).when(provider).verify(HOLDER,ID,CARD);
        assertEquals(422, assertThrows(ApiException.class, () -> wallets.saveVerifiedBank(mini,form(HOLDER,true,PASS))).status);
        assertNull(walletDb.bank(mini.playerId()));
    }

    @Test void repeatedUnsuccessfulChecksStopBeforeAnAdditionalBillableRequest() {
        when(provider.enabled()).thenReturn(true);
        doThrow(new ApiException(422,"核验未通过")).when(provider).verify(HOLDER,ID,CARD);
        var data = form(HOLDER,true,PASS);
        for (int i=0; i<5; i++) {
            assertEquals(422,assertThrows(ApiException.class, () -> wallets.saveVerifiedBank(mini,data)).status);
        }
        assertEquals(429,assertThrows(ApiException.class, () -> wallets.saveVerifiedBank(mini,data)).status);
        verify(provider,times(5)).verify(HOLDER,ID,CARD);
    }

    @Test void revocationOrAReplacementDuringVerificationCannotOverwriteTheCurrentCard() {
        when(provider.enabled()).thenReturn(true);
        var data = form(HOLDER,true,PASS);
        doAnswer(call -> { seedLegacyCard(); return null; }).when(provider).verify(HOLDER,ID,CARD);
        assertEquals(409,assertThrows(ApiException.class, () -> wallets.saveVerifiedBank(mini,data)).status);
        assertNull(walletDb.bank(mini.playerId()).verificationProvider);
        doAnswer(call -> { auth.logout(web); return null; }).when(provider).verify(HOLDER,ID,CARD);
        assertEquals(401,assertThrows(ApiException.class, () -> wallets.saveVerifiedBank(web,data)).status);
        assertNull(walletDb.bank(mini.playerId()).verificationProvider);
    }
}
