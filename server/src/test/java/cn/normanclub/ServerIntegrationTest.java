package cn.normanclub;

import java.net.URI;
import java.net.http.*;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.*;
import org.springframework.test.context.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import cn.normanclub.auth.*;
import cn.normanclub.admin.*;
import cn.normanclub.business.*;
import cn.normanclub.business.Rows.*;
import cn.normanclub.business.Rows.Order;
import cn.normanclub.business.Rows.Profile;
import cn.normanclub.common.ApiException;
import cn.normanclub.common.ClubBrand;
import cn.normanclub.config.ClubConfig;
import cn.normanclub.jobs.*;
import cn.normanclub.payment.*;
import cn.normanclub.security.*;
import static org.junit.jupiter.api.Assertions.*;
import static cn.normanclub.business.Rows.map;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
    "club.development=true","club.cookie-secure=false","club.jobs-enabled=false","club.allowed-origins=http://127.0.0.1:4180",
    "club.wechat-login.mini-app-id=wx0000000000000001",
    "club.sms-daily-limit=2000","club.encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=","club.hash-key=AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=",
    "logging.file.name=target/integration.log"})
@Import(ServerIntegrationTest.Fixtures.class)
class ServerIntegrationTest {
    static final AtomicInteger SEQUENCE=new AtomicInteger(new java.security.SecureRandom().nextInt(90_000_000));
    static final String PASSWORD="TestOnly_42LongPassword";
    @DynamicPropertySource static void database(DynamicPropertyRegistry r){
        r.add("spring.datasource.url",()->System.getenv().getOrDefault("TEST_DB_URL","jdbc:h2:mem:norman;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"));
        r.add("spring.datasource.username",()->System.getenv().getOrDefault("TEST_DB_USERNAME","sa"));
        r.add("spring.datasource.password",()->System.getenv().getOrDefault("TEST_DB_PASSWORD",""));
    }
    @TestConfiguration static class Fixtures {
        @Bean @Primary TestClock testClock(){return new TestClock();}
        @Bean @Primary RecordingSms sms(){return new RecordingSms();}
        @Bean StubGateway stubGateway(){return new StubGateway();}
    }
    static class TestClock extends Clock {
        final AtomicLong now=new AtomicLong(Instant.parse("2026-10-25T01:00:00Z").toEpochMilli());
        public ZoneId getZone(){return ZoneOffset.UTC;}public Clock withZone(ZoneId zone){return this;}public Instant instant(){return Instant.ofEpochMilli(now.get());}void advance(long millis){now.addAndGet(millis);}
    }
    static class RecordingSms implements SmsSender {final Map<String,String> codes=new ConcurrentHashMap<>();public void send(String phone,String code,String purpose){codes.put(phone,code);}}
    static class StubGateway implements PaymentGateway {
        final Map<String,Status> queryResults=new ConcurrentHashMap<>(),closeResults=new ConcurrentHashMap<>();
        VerifiedPayment notification;
        public String channel(){return "test";}public boolean configured(){return true;}public String merchantId(){return "test-merchant";}
        public Map<String,Object> create(Payment p){return Map.of("testOnly",true);}
        public VerifiedPayment verify(Map<String,String> headers,byte[] body){if(notification!=null)return notification;throw new UnsupportedOperationException("no public test callback");}
        public Status query(Payment p){return queryResults.getOrDefault(p.id,new Status("pending",null));}public Status close(Payment p){return closeResults.getOrDefault(p.id,new Status("closed",null));}
        public RefundStatus refund(Refund r,Payment p){return new RefundStatus("refunded",r.id,"stub-refund-"+r.id,r.amount);}
    }
    @Autowired AuthService auth;@Autowired AuthMapper authDb;@Autowired CatalogService catalog;@Autowired CatalogMapper profiles;
    @Autowired UserIdentityService identities;@Autowired UserIdentityMapper identityDb;
    @Autowired AuditService identityAudit;@Autowired AccountClosureService closure;
    @Autowired OrderService orders;@Autowired OrderMapper orderDb;@Autowired LedgerMapper ledgerDb;@Autowired LedgerService ledger;
    @Autowired PresenceUpdates presence;
    @Autowired PaymentService payments;@Autowired TaskService tasks;@Autowired TaskMapper taskDb;@Autowired TaskRunner runner;
    @Autowired StaffService staff;@Autowired AdminService admin;@Autowired RecordingSms sms;@Autowired TestClock clock;
    @Autowired AbuseService abuse;@Autowired ClubConfig config;@Autowired Crypto crypto;@Autowired JsonMapper json;@Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @Autowired cn.normanclub.wallet.WalletService wallets;
    @Autowired cn.normanclub.wallet.WalletMapper walletDb;
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    cn.normanclub.wallet.BankVerificationProvider bankVerification;
    @Autowired StubGateway gateway;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean(name="wechatGateway")
    PaymentGateway webGateway;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    cn.normanclub.payment.WechatVirtualPaymentGateway virtualGateway;
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    WechatVirtualSettlementVerifier settlementVerifier;
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    WechatVirtualSettlementHistory settlementHistory;
    @LocalServerPort int port;
    final Actor operator=new Actor("integration-operator","测试管理员","admin",null,"","staff",false);
    record User(Actor actor,String token,String phone) { }
    String phone(){return "139"+String.format(Locale.ROOT,"%08d",SEQUENCE.incrementAndGet());}
    String unique(){return UUID.randomUUID().toString().replace("-","");}
    User rawUser(){String phone=phone(),ip="198.51.100."+(SEQUENCE.get()%200+1);auth.sendCode(phone,ip,"register");var login=auth.smsRegister(phone,sms.codes.get(phone),PASSWORD,ip,true);return new User(auth.authenticate(login.token(),"user",true),login.token(),phone);}
    User user(){User value=rawUser();identities.submit(value.actor,identityInput(syntheticIdentity("19900101")));return value;}
    User qualified(String type){User u=user();var application=catalog.apply(u.actor,map("serviceType",type,"gameIds",List.of("delta"),"introduction","这是独立考核测试申请，有丰富的协作经验。"));String id=(String)application.get("id");catalog.review(operator,id,map("status","assessment","note","资料核验通过，安排考核"));catalog.review(operator,id,map("status","approved","score",88,"note","专项考核记录核实通过"));catalog.updateProfile(operator,u.actor.playerId(),map("available",true));return u;}
    Actor webActor(Actor a){return new Actor(a.id(),a.name(),a.role(),a.playerId(),a.tokenHash(),a.audience(),false);}
    Order create(User u,String type,int amount){
        Product item=new Product();item.id="fixture-"+unique();item.sellerType="club";item.sellerName="诺曼部落";item.gameId="delta";item.serviceType=type;item.title="测试商品";item.description="集成测试专用定价商品";item.price=type.equals("escort")?amount:6800;item.task=type.equals("escort")?"100w纯带出":"";item.active=true;item.createdAt=clock.millis();profiles.insertProduct(item);
        return orderDb.order((String)orders.create(webActor(u.actor),map("productId",item.id,"gameId","delta","serviceType",type,"region","国服","contactPhone","13800000000","quantity",1,"note","集成测试服务需求"),unique()).get("id"));
    }
    Payment paid(User u,Order order){String id=(String)payments.create(u.actor,order.id,map("channel","test"),unique()).get("id");payments.prepare(id);Payment p=ledgerDb.payment(id);payments.acceptVerified(new PaymentGateway.VerifiedPayment("test",p.id,"txn-"+p.id,"test-merchant",p.amount,"CNY","event-"+p.id));return ledgerDb.payment(id);}
    String staffAccount(String role){String username="staff_"+unique().substring(0,12);staff.create(operator,map("username",username,"name","测试员工","role",role,"password",PASSWORD));return username;}
    HttpResponse<String> request(String method,String path,Object body,Map<String,String> headers)throws Exception{
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(15)).header("Content-Type","application/json");headers.forEach(builder::header);
        builder.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));return HttpClient.newHttpClient().send(builder.build(),HttpResponse.BodyHandlers.ofString());
    }
    JsonNode data(HttpResponse<String> response){return json.readTree(response.body()).path("data");}
    Map<String,String> bearer(User user){return Map.of("Authorization","Bearer "+user.token,"X-Session-Audience","user","X-Client-Type","mini-program");}
    @Test @Timeout(15) void authenticatedPresenceCompletesAsyncWithoutCreatingAnHttpSession()throws Exception{
        String path="/v1/players/events";
        assertEquals(401,request("GET",path,null,Map.of("Accept","text/event-stream")).statusCode());
        var account=rawUser();
        var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
            .header("Accept","text/event-stream")
            .header("Cookie","norman-user-session="+auth.passwordLogin(account.phone(),PASSWORD,"192.0.2.42",false).token())
            .GET().build();
        try{
            var response=HttpClient.newHttpClient().send(req,HttpResponse.BodyHandlers.ofInputStream());
            try(var stream=new BufferedReader(new InputStreamReader(response.body(),StandardCharsets.UTF_8))){
                assertEquals(200,response.statusCode());
                assertTrue(response.headers().allValues("Set-Cookie").isEmpty());
                assertEquals("event:presence",stream.readLine());
                assertEquals("data:refresh",stream.readLine());
                assertEquals("retry:1500",stream.readLine());
                assertEquals("",stream.readLine());
                presence.close();
                // A committed stream must end cleanly, without another authorization response or a broken chunk.
                assertNull(stream.readLine());
            }
        }finally{
            presence.close();
        }
        assertEquals(401,request("GET",path,null,Map.of("Accept","text/event-stream")).statusCode());
    }
    Map<String,String> cookieHeaders(HttpResponse<String> login,boolean csrf){
        Map<String,String> headers=new HashMap<>();headers.put("X-Session-Audience","staff");StringJoiner cookies=new StringJoiner("; ");for(String value:login.headers().allValues("set-cookie")){String pair=value.split(";",2)[0];cookies.add(pair);if(csrf&&pair.startsWith("norman-staff-csrf="))headers.put("X-CSRF-Token",pair.substring("norman-staff-csrf=".length()));}headers.put("Cookie",cookies.toString());return headers;
    }
    @Test void switchingWebProductsRequiresConfirmedClosureAndCannotExposePrivatePrepayData() {
        var buyer = user();
        var a = buyer.actor;
        var web = new Actor(a.id(),a.name(),a.role(),a.playerId(),a.tokenHash(),a.audience(),false);
        var order = create(buyer,"escort",235);
        org.mockito.Mockito.doReturn(true).when(webGateway).configured();
        org.mockito.Mockito.doReturn(null).when(webGateway).checkoutUnavailableReason(org.mockito.ArgumentMatchers.anyString());
        org.mockito.Mockito.doReturn(Map.of("h5Url","https://wx.tenpay.com/test","expiresAt",order.expiresAt))
                .when(webGateway).create(org.mockito.ArgumentMatchers.any());
        var first = payments.create(web,order.id,map("channel","wechat_h5"),unique(),"192.0.2.7");
        String id = (String)first.get("id");
        assertFalse(first.containsKey("clientParams"));
        assertFalse(payments.get(web,id).containsKey("clientParams"));
        assertTrue(ledgerDb.payment(id).clientParams.contains("192.0.2.7"));
        assertThrows(ApiException.class, () -> payments.closeAttempt(web,id));
        payments.prepare(id);
        assertFalse(ledgerDb.payment(id).clientParams.contains("192.0.2.7"));
        assertFalse(payments.get(operator,id).containsKey("clientParams"));
        assertThrows(ApiException.class, () -> payments.create(web,order.id,map("channel","wechat_native"),unique()));
        org.mockito.Mockito.doReturn(new PaymentGateway.Status("pending",null)).when(webGateway).query(org.mockito.ArgumentMatchers.any());
        org.mockito.Mockito.doThrow(new ApiException(503,"待确认")).when(webGateway).close(org.mockito.ArgumentMatchers.any());
        assertThrows(ApiException.class, () -> payments.closeAttempt(web,id));
        assertEquals("pending",ledgerDb.payment(id).status);
        org.mockito.Mockito.doReturn(new PaymentGateway.Status("closed",null)).when(webGateway).close(org.mockito.ArgumentMatchers.any());
        assertEquals("closed",payments.closeAttempt(web,id).get("status"));
        assertNull(ledgerDb.payment(id).clientParams);
        String next = (String)payments.create(web,order.id,map("channel","wechat_native"),unique()).get("id");
        org.mockito.Mockito.doReturn("fixture-merchant").when(webGateway).merchantId();
        var wrong = new PaymentGateway.VerifiedPayment("wechat_h5",next,"fixture-"+next,"fixture-merchant",235,"CNY","wrong-"+next);
        assertThrows(ApiException.class, () -> payments.acceptVerified(wrong));
        var success = new PaymentGateway.VerifiedPayment("wechat_native",next,"fixture-"+next,"fixture-merchant",235,"CNY","paid-"+next);
        org.mockito.Mockito.doReturn(success).when(webGateway).verify(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any());
        payments.notify("wechat",Map.of(),new byte[]{1});
        payments.notify("wechat",Map.of(),new byte[]{1});
        assertEquals(next,orderDb.order(order.id).paymentId);
        assertEquals("paid",ledgerDb.payment(next).status);
        assertNull(ledgerDb.payment(next).clientParams);
    }
    @Test void adminEditsAndDelistsOfficialProductWithoutChangingExistingOrder() throws Exception {
        User buyer=user();
        Order original=create(buyer,"escort",2500);
        String id=original.productId, list="/v1/admin/products", route=list+"/"+id;
        assertEquals(401,request("GET",list,null,Map.of()).statusCode());
        assertEquals(403,request("GET",list,null,bearer(buyer)).statusCode());
        for(String role:List.of("finance","customer_service")){
            var restricted=new Actor("staff-"+role,"员工",role,null,"","staff",false);
            assertEquals(403,assertThrows(ApiException.class,()->catalog.adminProducts(restricted)).status);
            assertEquals(403,assertThrows(ApiException.class,()->catalog.updateProduct(restricted,id,map("active",false))).status);
        }
        var login=request("POST","/v1/auth/staff/login",map("username",staffAccount("admin"),"password",PASSWORD),Map.of());
        var headers=cookieHeaders(login,true);
        assertEquals(403,request("PATCH",route,map("active",false),cookieHeaders(login,false)).statusCode());
        var change=map("title","新的护航服务","description","当期可预订","task","完成新任务","price",3500,"active",false);
        assertEquals(200,request("PATCH",route,change,headers).statusCode());
        assertEquals(200,request("PATCH",route,change,headers).statusCode());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE target=? AND action='更新官方商品'",Integer.class,id));
        assertFalse(profiles.product(id).active);
        assertTrue(catalog.products().stream().noneMatch(p->p.id.equals(id)));
        assertTrue(data(request("GET",list,null,headers)).toString().contains(id));
        var input=map("productId",id,"serviceType","escort","gameId","delta","region","国服","quantity",1,"contactPhone","13800000000");
        assertEquals(409,assertThrows(ApiException.class,()->orders.create(webActor(buyer.actor),input,unique())).status);
        assertEquals(400,request("PATCH",route,map("price",99,"active",true),headers).statusCode());
        assertEquals(400,request("PATCH",route,map("task"," "),headers).statusCode());
        assertEquals(400,request("PATCH",route,map("gameId","lol"),headers).statusCode());
        assertFalse(profiles.product(id).active);
        assertEquals(200,request("PATCH",route,map("active",true),headers).statusCode());
        Order updated=orderDb.order((String)orders.create(webActor(buyer.actor),input,unique()).get("id"));
        assertEquals(3500,updated.unitPrice);assertEquals("新的护航服务",updated.productTitle);assertEquals("完成新任务",updated.task);
        Order history=orderDb.order(original.id);
        assertEquals(2500,history.amount);assertEquals(original.productTitle,history.productTitle);assertEquals(original.task,history.task);
    }

    @Test void adminCreatesUnlistedOfficialProductsAndCanPublishThem() throws Exception {
        String list="/v1/admin/products";
        var escort=map("gameId","lol","serviceType","escort","title","测试新增护航","description","使用独立的商品说明",
                "price",18000,"task","完成约定护航任务","requestId",unique());
        assertEquals(401,request("POST",list,escort,Map.of()).statusCode());
        assertEquals(403,request("POST",list,escort,bearer(user())).statusCode());
        for(String role:List.of("finance","customer_service")){
            var employee=new Actor("staff-"+role,"员工",role,null,"","staff",false);
            assertEquals(403,assertThrows(ApiException.class,()->catalog.createProduct(employee,escort)).status);
        }
        var login=request("POST","/v1/auth/staff/login",map("username",staffAccount("admin"),"password",PASSWORD),Map.of());
        var headers=cookieHeaders(login,true);
        assertEquals(403,request("POST",list,escort,cookieHeaders(login,false)).statusCode());
        assertEquals(400,request("POST",list,map("gameId","lol","serviceType","escort","title","缺少约定任务","price",18000),headers).statusCode());
        assertEquals(400,request("POST",list,map("gameId","lol","serviceType","hourly","title","附有任务的组队","price",18000,"task","多余任务"),headers).statusCode());
        for(int invalidPrice:List.of(0,18001,100100)){
            assertEquals(400,request("POST",list,map("gameId","lol","serviceType","hourly","title","无效单价","price",invalidPrice),headers).statusCode());
        }
        var created=request("POST",list,escort,headers);
        assertEquals(200,created.statusCode());
        var product=data(created);
        String id=product.path("id").asText();
        assertFalse(id.isEmpty());
        assertFalse(product.path("active").asBoolean(true));
        assertEquals("club",product.path("sellerType").asText());
        assertEquals("lol",product.path("gameId").asText());
        assertEquals("escort",product.path("serviceType").asText());
        assertEquals("完成约定护航任务",product.path("task").asText());
        assertEquals(18000,product.path("price").asInt());
        assertEquals(id,data(request("POST",list,escort,headers)).path("id").asText());
        var conflicting=new HashMap<>(escort);
        conflicting.put("price",18500);
        assertEquals(409,request("POST",list,conflicting,headers).statusCode());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE target=? AND action='新增官方商品'",Integer.class,id));
        assertTrue(data(request("GET",list,null,headers)).toString().contains(id));
        assertFalse(data(request("GET","/v1/products",null,Map.of())).toString().contains(id));
        try{
            assertEquals(200,request("PATCH",list+"/"+id,map("active",true),headers).statusCode());
            assertTrue(data(request("GET","/v1/products",null,Map.of())).toString().contains(id));
        }finally{
            assertEquals(200,request("PATCH",list+"/"+id,map("active",false),headers).statusCode());
        }
        var hourly=request("POST",list,map("gameId","lol","serviceType","hourly","title","测试新增组队","price",100),headers);
        assertEquals(200,hourly.statusCode());
        assertEquals("",data(hourly).path("task").asText(null));
    }

    @Test void smsCreatesUnqualifiedUserAndCodeIsSingleUse(){
        User u=user();Profile p=profiles.byUser(u.actor.id());assertFalse(p.approved);assertTrue(profiles.qualifications(p.id).isEmpty());assertThrows(ApiException.class,()->auth.smsLogin(u.phone,sms.codes.get(u.phone),"192.0.2.1",true));
        AuthMapper.Identity id=authDb.phone(crypto.digest("phone:"+u.phone));assertFalse(id.subjectCipher.contains(u.phone));assertEquals(u.phone,crypto.decrypt(id.subjectCipher));assertEquals(u.phone.substring(0,3)+"****"+u.phone.substring(7),id.maskedValue);
    }
    @Test void smsRegistrationCodeRejectsOtherPurposesAndOnlyOneConcurrentRegistrationSucceeds() throws Exception {
        String phone = phone(), ip = "192.0.2.189";
        auth.sendCode(phone, ip, "register");
        String code = sms.codes.get(phone);
        assertEquals(401, assertThrows(ApiException.class, () -> auth.verifyPhoneLoginSms(phone, code, ip)).status);

        var start = new CountDownLatch(1);
        Callable<Integer> register = () -> {
            start.await();
            try {
                auth.smsRegister(phone, code, PASSWORD, ip, false);
                return 200;
            } catch (ApiException ex) {
                return ex.status;
            }
        };
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(register);
            var second = workers.submit(register);
            start.countDown();
            var results = new ArrayList<>(List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS)));
            Collections.sort(results);
            assertEquals(List.of(200, 401), results);
        }
    }
    Map<String,Object> identityInput(String number){return map("name","测试身份","idNumber",number,"consent",true,"consentVersion",UserIdentityService.CONSENT_VERSION);}
    String syntheticIdentity(String birth){return ResidentIdentityTest.number(birth,SEQUENCE.incrementAndGet());}
    @Test void registrationRejectsExistingPhoneAndLoginDoesNotSilentlyRegister(){
        User existing=user();clock.advance(60_001);auth.sendCode(existing.phone,"192.0.2.180","register");String code=sms.codes.get(existing.phone);
        assertEquals(409,assertThrows(ApiException.class,()->auth.smsRegister(existing.phone,code,PASSWORD,"192.0.2.180",true)).status);
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM login_identity WHERE subject_hash=?",Integer.class,crypto.digest("phone:"+existing.phone)));
        clock.advance(60_001);auth.sendCode(existing.phone,"192.0.2.180");
        assertEquals(existing.actor.id(),auth.smsLogin(existing.phone,sms.codes.get(existing.phone),"192.0.2.180",true).session().get("userId"));
        String fresh=phone();auth.sendCode(fresh,"192.0.2.181");
        assertEquals(404,assertThrows(ApiException.class,()->auth.smsLogin(fresh,sms.codes.get(fresh),"192.0.2.181",true)).status);
        assertNull(authDb.phone(crypto.digest("phone:"+fresh)));
    }
    @Test void identityIsEncryptedMaskedImmutableAndOnlyVisibleToItsOwner()throws Exception{
        User one=rawUser(),two=rawUser();String number=syntheticIdentity("19900101");
        assertEquals(401,request("GET","/v1/account/identity",null,Map.of()).statusCode());
        assertEquals("missing",identities.current(one.actor).get("status"));
        var saved=request("POST","/v1/account/identity",identityInput(number),bearer(one));assertEquals(200,saved.statusCode());
        assertEquals("self_declared",data(saved).path("status").asText());assertTrue(data(saved).path("adult").asBoolean());assertEquals("not_verified",data(saved).path("verification").asText());
        assertEquals(one.actor.id(),data(saved).path("userId").asText());
        assertFalse(saved.body().contains(number));assertFalse(saved.body().contains("测试身份"));
        var row=identityDb.get(one.actor.id());assertNotEquals(number,row.idNumberCipher);assertEquals(number,crypto.decrypt(row.idNumberCipher));assertEquals("测试身份",crypto.decrypt(row.realNameCipher));
        assertNull(jdbc.queryForObject("SELECT id_number_hash FROM club_user WHERE id=?",String.class,one.actor.id()));
        var otherView=data(request("GET","/v1/account/identity?userId="+one.actor.id(),null,bearer(two)));
        assertEquals("missing",otherView.path("status").asText());assertEquals(two.actor.id(),otherView.path("userId").asText());
        assertEquals(409,assertThrows(ApiException.class,()->identities.submit(one.actor,identityInput(syntheticIdentity("19800101")))).status);
        assertEquals(403,assertThrows(ApiException.class,()->identities.current(operator)).status);
        assertFalse(auth.current(one.actor).containsKey("idNumber"));assertFalse(auth.current(one.actor).containsKey("realName"));
    }
    @Test void identityValidationRequiresConsentAndRejectsForgedAgeFlagsAndUnderFourteen(){
        User user=rawUser();String number=syntheticIdentity("19900101");Map<String,Object> input=identityInput(number);input.put("consent",false);
        assertEquals(400,assertThrows(ApiException.class,()->identities.submit(user.actor,input)).status);
        Map<String,Object> oldConsent=identityInput(number);oldConsent.put("consentVersion","2026-10-31");
        assertEquals(400,assertThrows(ApiException.class,()->identities.submit(user.actor,oldConsent)).status);
        Map<String,Object> forged=identityInput(number);forged.put("adult",true);assertEquals(400,assertThrows(ApiException.class,()->identities.submit(user.actor,forged)).status);
        assertEquals(400,assertThrows(ApiException.class,()->identities.submit(user.actor,identityInput(number.substring(0,17)+"!"))).status);
        assertEquals(403,assertThrows(ApiException.class,()->identities.submit(user.actor,identityInput(syntheticIdentity("20200101")))).status);
        assertNull(identityDb.get(user.actor.id()).identitySubmittedAt);
        assertEquals(false,identities.submit(user.actor,identityInput(syntheticIdentity("20100101"))).get("adult"));
    }
    @Test void differentAccountsCanSubmitSameIdentityConcurrentlyAndReadOnlyTheirOwnEntry()throws Exception{
        User legacy=rawUser(),first=rawUser(),second=rawUser();String number=syntheticIdentity("19900101");
        String legacyHash=crypto.digest("resident-id:"+number);
        String legacyNumberCipher=crypto.encrypt(number);
        jdbc.update("""
                UPDATE club_user SET real_name_cipher=?, id_number_cipher=?, id_number_hash=?,
                identity_submitted_at=?, identity_consent_version=? WHERE id=?
                """,crypto.encrypt("历史填写"),legacyNumberCipher,legacyHash,clock.millis(),"2026-10-31",legacy.actor.id());
        var firstInput=identityInput(number);firstInput.put("name","甲方填写");
        var secondInput=identityInput(number);secondInput.put("name","乙方填写");
        assertEquals(List.of(200,200),submitConcurrently(first,firstInput,second,secondInput));
        var own=data(request("GET","/v1/account/identity?userId="+second.actor.id(),null,bearer(first)));
        var other=data(request("GET","/v1/account/identity?userId="+first.actor.id(),null,bearer(second)));
        assertEquals(first.actor.id(),own.path("userId").asText());assertEquals(second.actor.id(),other.path("userId").asText());
        assertEquals(ResidentIdentity.maskedName("甲方填写"),own.path("maskedName").asText());
        assertEquals(ResidentIdentity.maskedName("乙方填写"),other.path("maskedName").asText());
        assertEquals(own.path("maskedIdNumber").asText(),other.path("maskedIdNumber").asText());
        assertEquals(number,crypto.decrypt(identityDb.get(first.actor.id()).idNumberCipher));
        assertEquals(number,crypto.decrypt(identityDb.get(second.actor.id()).idNumberCipher));
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM club_user WHERE id IN (?,?) AND id_number_hash IS NULL",Integer.class,first.actor.id(),second.actor.id()));
        assertEquals(legacyHash,jdbc.queryForObject("SELECT id_number_hash FROM club_user WHERE id=?",String.class,legacy.actor.id()));
        var legacyIdentity=identityDb.get(legacy.actor.id());
        assertEquals("2026-10-31",legacyIdentity.identityConsentVersion);
        assertEquals(legacyNumberCipher,legacyIdentity.idNumberCipher);
    }
    @Test void sameAccountCanSubmitOnlyOnceIncludingConcurrentSubmissions()throws Exception{
        User user=rawUser();
        var results=submitConcurrently(user,identityInput(syntheticIdentity("19900101")),user,identityInput(syntheticIdentity("19800101")));
        assertEquals(List.of(200,409),results);
        assertNotNull(identityDb.get(user.actor.id()).identitySubmittedAt);
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE target=? AND action='提交身份信息'",Integer.class,user.actor.id()));
    }
    private List<Integer> submitConcurrently(User first,Map<String,Object> firstInput,User second,Map<String,Object> secondInput)throws Exception{
        CountDownLatch start=new CountDownLatch(1);ExecutorService executor=Executors.newFixedThreadPool(2);
        try{
            var firstResult=executor.submit(()->{start.await();return request("POST","/v1/account/identity",firstInput,bearer(first)).statusCode();});
            var secondResult=executor.submit(()->{start.await();return request("POST","/v1/account/identity",secondInput,bearer(second)).statusCode();});
            start.countDown();
            return java.util.stream.Stream.of(firstResult.get(15,TimeUnit.SECONDS),secondResult.get(15,TimeUnit.SECONDS)).sorted().toList();
        }finally{executor.shutdownNow();}
    }
    @Test void identitySubmissionRejectsExpectedAccountIfTheAuthenticatedSessionChanged()throws Exception{
        User first=rawUser(),second=rawUser();var input=identityInput(syntheticIdentity("19900101"));
        input.put("expectedUserId",first.actor.id());
        var stale=request("POST","/v1/account/identity",input,bearer(second));
        assertEquals(409,stale.statusCode());
        assertEquals("登录账号已变化，请重新打开实名认证",json.readTree(stale.body()).path("message").asText());
        assertNull(identityDb.get(first.actor.id()).identitySubmittedAt);assertNull(identityDb.get(second.actor.id()).identitySubmittedAt);
        var saved=request("POST","/v1/account/identity",input,bearer(first));
        assertEquals(200,saved.statusCode());assertEquals(first.actor.id(),data(saved).path("userId").asText());
        assertNull(identityDb.get(second.actor.id()).identitySubmittedAt);
    }
    @Test void onboardingDoesNotGrantOrderingPermissionOrPreventAMinorFromAcceptingWork(){
        User missing=rawUser(),minor=rawUser(),adult=user();
        identities.submit(minor.actor,identityInput(syntheticIdentity("20100101")));
        for(User restricted:List.of(missing,minor)){
            assertEquals(false,identities.current(restricted.actor).get("canOrder"));
            assertEquals(403,assertThrows(ApiException.class,()->create(restricted,"hourly",6800)).status);
            approveGame(applyGame(restricted,"hourly","delta"));
            var identity=identities.current(restricted.actor);
            assertEquals(true,identity.get("onboarded"));
            assertEquals(false,identity.get("canOrder"));
            assertEquals(403,assertThrows(ApiException.class,()->create(restricted,"hourly",6800)).status);
        }
        assertEquals(true,identities.current(adult.actor).get("canOrder"));
        var order=create(adult,"hourly",6800);
        paid(adult,order);
        catalog.updateProfile(operator,minor.actor.playerId(),map("available",true));
        assertEquals("accepted",orders.act(minor.actor,order.id,"accept",Map.of()).get("status"));
    }
    @Test void historicalOrdersCannotIssueNewCheckoutButCanReconcileAndRefund(){
        User buyer=user();
        approveGame(applyGame(buyer,"hourly","delta"));
        var pending=create(buyer,"hourly",6800);
        var queued=create(buyer,"hourly",6800);
        String prepared=(String)payments.create(buyer.actor,pending.id,map("channel","test"),unique()).get("id");
        String waiting=(String)payments.create(buyer.actor,queued.id,map("channel","test"),unique()).get("id");
        payments.prepare(prepared);
        assertTrue(payments.get(buyer.actor,prepared).containsKey("clientParams"));

        // These attempts predate the age restriction. Only this isolated fixture changes its recorded age.
        jdbc.update("UPDATE club_user SET id_number_cipher=? WHERE id=?",crypto.encrypt(syntheticIdentity("20100101")),buyer.actor.id());
        assertEquals(403,assertThrows(ApiException.class,()->payments.create(buyer.actor,pending.id,map("channel","test"),unique())).status);
        assertFalse(payments.get(buyer.actor,prepared).containsKey("clientParams"));
        assertFalse(payments.attempts(buyer.actor,pending.id).getFirst().containsKey("clientParams"));
        payments.prepare(waiting);
        assertEquals("creating",ledgerDb.payment(waiting).status);
        assertNull(ledgerDb.payment(waiting).clientParams);
        var success=new PaymentGateway.VerifiedPayment("test",prepared,"txn-"+prepared,"test-merchant",pending.amount,"CNY","event-"+prepared);
        payments.acceptVerified(success);
        assertEquals("paid",payments.get(buyer.actor,prepared).get("status"));
        orders.act(buyer.actor,pending.id,"refund",map("amount",pending.amount,"reason","历史支付测试退款"));
        orders.act(operator,pending.id,"review-refund",map("approve",true,"note","历史支付测试退款核实"));
        assertTrue(payments.processRefund(orderDb.order(pending.id).refundId));
        assertEquals("refunded",orderDb.order(pending.id).refundStatus);

        jdbc.update("UPDATE club_user SET identity_submitted_at=NULL,real_name_cipher=NULL,id_number_cipher=NULL WHERE id=?",buyer.actor.id());
        assertEquals(403,assertThrows(ApiException.class,()->payments.create(buyer.actor,queued.id,map("channel","test"),unique())).status);
        gateway.queryResults.put(waiting,new PaymentGateway.Status("closed",null));
        assertTrue(payments.query(waiting));
        assertEquals("closed",payments.get(buyer.actor,waiting).get("status"));
    }
    @Test void userPasswordsAreHashedResetRevokesSessionsAndSmsPurposesCannotBeMixed(){
        User user=user();assertTrue(authDb.userPassword(user.actor.id()).startsWith("$2a$12$"));assertNotEquals(PASSWORD,authDb.userPassword(user.actor.id()));
        assertEquals(user.actor.id(),auth.passwordLogin(user.phone,PASSWORD,"192.0.2.185",true).session().get("userId"));
        assertEquals("手机号或密码不正确",assertThrows(ApiException.class,()->auth.passwordLogin(user.phone,"incorrect","192.0.2.185",true)).getMessage());
        assertEquals("手机号或密码不正确",assertThrows(ApiException.class,()->auth.passwordLogin(phone(),"incorrect","192.0.2.185",true)).getMessage());
        clock.advance(60_001);auth.sendCode(user.phone,"192.0.2.185","login");String loginCode=sms.codes.get(user.phone);
        assertEquals(401,assertThrows(ApiException.class,()->auth.resetPassword(user.phone,loginCode,"NewPassword_43","192.0.2.185")).status);
        clock.advance(60_001);auth.sendCode(user.phone,"192.0.2.185","reset");String resetCode=sms.codes.get(user.phone);
        auth.resetPassword(user.phone,resetCode,"NewPassword_43","192.0.2.185");assertNull(auth.authenticate(user.token,"user",true));
        assertThrows(ApiException.class,()->auth.passwordLogin(user.phone,PASSWORD,"192.0.2.185",true));assertNotNull(auth.passwordLogin(user.phone,"NewPassword_43","192.0.2.185",true));
        assertThrows(ApiException.class,()->auth.resetPassword(user.phone,resetCode,"OtherPassword_44","192.0.2.185"));
    }
    @Test void userPasswordLoginIsThrottledPerAccountAcrossFailedRequests(){
        User user=user();for(int i=0;i<10;i++)assertEquals(401,assertThrows(ApiException.class,()->auth.passwordLogin(user.phone,"incorrect",unique(),true)).status);
        assertEquals(429,assertThrows(ApiException.class,()->auth.passwordLogin(user.phone,PASSWORD,"192.0.2.186",true)).status);
        for(String weak:List.of("12345678","abcdefgh","short1","a1".repeat(40)))assertThrows(ApiException.class,()->AuthService.validateUserPassword(weak));
    }
    @Test void passwordResetDuringLoginCannotIssueASessionWithTheOldPassword()throws Exception{
        User user=user();clock.advance(60_001);auth.sendCode(user.phone,"192.0.2.189","reset");String code=sms.codes.get(user.phone);
        CountDownLatch verified=new CountDownLatch(1),resume=new CountDownLatch(1);
        var delegate=new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder(12);
        var paused=new org.springframework.security.crypto.password.PasswordEncoder(){
            public String encode(CharSequence raw){return delegate.encode(raw);}
            public boolean matches(CharSequence raw,String hash){boolean result=delegate.matches(raw,hash);verified.countDown();try{if(!resume.await(10,TimeUnit.SECONDS))throw new IllegalStateException("test timeout");}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}return result;}
        };
        AuthService concurrent=new AuthService(authDb,profiles,crypto,clock,sms,abuse,paused,identityAudit,config,transactions);ExecutorService executor=Executors.newSingleThreadExecutor();
        try{
            Future<Integer> result=executor.submit(()->{try{new TransactionTemplate(transactions).execute(s->concurrent.passwordLogin(user.phone,PASSWORD,"192.0.2.189",true));return 200;}catch(ApiException e){return e.status;}});
            assertTrue(verified.await(10,TimeUnit.SECONDS));auth.resetPassword(user.phone,code,"NewPassword_45","192.0.2.189");resume.countDown();assertEquals(401,result.get(10,TimeUnit.SECONDS));
        }finally{resume.countDown();executor.shutdownNow();}
    }
    @Test void accountClosureRequiresFreshOwnedSmsBlocksOpenOrdersAndClearsOnlyItsOwnIdentity(){
        User user=user(),other=rawUser();String number=crypto.decrypt(identityDb.get(user.actor.id()).idNumberCipher);
        identities.submit(other.actor,identityInput(number));var otherIdentity=identityDb.get(other.actor.id());
        jdbc.update("UPDATE club_user SET id_number_hash=? WHERE id=?","synthetic-legacy-hash",user.actor.id());
        assertThrows(ApiException.class,()->closure.close(user.actor,map("code","000000","confirm",true),"192.0.2.187"));
        var order=create(user,"hourly",6800);clock.advance(60_001);auth.sendCode(user.phone,"192.0.2.187","close");
        assertEquals(409,assertThrows(ApiException.class,()->closure.close(user.actor,map("code",sms.codes.get(user.phone),"confirm",true),"192.0.2.187")).status);assertNotNull(auth.authenticate(user.token,"user",true));
        orders.act(user.actor,order.id,"cancel",Map.of());clock.advance(60_001);auth.sendCode(user.phone,"192.0.2.187","close");
        closure.close(user.actor,map("code",sms.codes.get(user.phone),"confirm",true),"192.0.2.187");assertNull(auth.authenticate(user.token,"user",true));
        assertNull(authDb.phone(crypto.digest("phone:"+user.phone)));assertNull(identityDb.get(user.actor.id()).idNumberCipher);assertNull(authDb.userPassword(user.actor.id()));
        assertNull(jdbc.queryForObject("SELECT id_number_hash FROM club_user WHERE id=?",String.class,user.actor.id()));
        assertEquals(otherIdentity.idNumberCipher,identityDb.get(other.actor.id()).idNumberCipher);
        assertEquals(otherIdentity.identitySubmittedAt,identityDb.get(other.actor.id()).identitySubmittedAt);
        assertNotNull(orderDb.order(order.id));assertThrows(ApiException.class,()->admin.disableUser(operator,user.actor.id(),false));
        clock.advance(60_001);auth.sendCode(user.phone,"192.0.2.187","register");var again=auth.smsRegister(user.phone,sms.codes.get(user.phone),PASSWORD,"192.0.2.187",true);
        assertNotEquals(user.actor.id(),again.session().get("userId"));var actor=auth.authenticate(again.token(),"user",true);assertDoesNotThrow(()->identities.submit(actor,identityInput(number)));
    }
    @Test void adminDeleteRetiresDisabledUserOnlyAfterFundsAndOrdersAreResolved()throws Exception{
        User target=user();
        Order historical=create(target,"escort",100);
        String id=target.actor.id(),path="/v1/admin/users/"+id;
        var confirm=map("confirm",true);
        String adminName=staffAccount("admin"), financeName=staffAccount("finance");
        var adminLogin=request("POST","/v1/auth/staff/login",map("username",adminName,"password",PASSWORD),Map.of());
        var financeLogin=request("POST","/v1/auth/staff/login",map("username",financeName,"password",PASSWORD),Map.of());
        var adminHeaders=cookieHeaders(adminLogin,true);
        assertEquals(401,request("DELETE",path,confirm,Map.of()).statusCode());
        assertEquals(403,request("DELETE",path,confirm,bearer(target)).statusCode());
        assertEquals(403,request("DELETE",path,confirm,cookieHeaders(financeLogin,true)).statusCode());
        assertEquals(403,request("DELETE",path,confirm,cookieHeaders(adminLogin,false)).statusCode());
        assertEquals(400,request("DELETE",path,map("confirm",false),adminHeaders).statusCode());
        assertEquals(404,request("DELETE","/v1/admin/users/"+authDb.staffByUsername(financeName).id,confirm,adminHeaders).statusCode());
        assertEquals(409,request("DELETE",path,confirm,adminHeaders).statusCode());
        assertNotNull(auth.authenticate(target.token,"user",true));
        orders.act(target.actor,historical.id,"cancel",Map.of());
        String topup="W"+unique().substring(1);
        jdbc.update("INSERT INTO wechat_coin_wallet_recharge(id,user_id,request_hash,app_id,offer_id,openid_cipher,coins,status,created_at) VALUES(?,?,?,?,?,?,?,?,?)",
                topup,id,"a".repeat(64),"wx0000000000000001","fixture",crypto.encrypt("fake-open-id"),1,"pending",clock.millis());
        assertEquals(409,request("DELETE",path,confirm,adminHeaders).statusCode());
        jdbc.update("UPDATE wechat_coin_wallet_recharge SET status='review' WHERE id=?",topup);
        assertEquals(409,request("DELETE",path,confirm,adminHeaders).statusCode());
        jdbc.update("UPDATE wechat_coin_wallet_recharge SET status='closed' WHERE id=?",topup);
        admin.disableUser(operator,id,true);
        assertEquals(200,request("DELETE",path,confirm,adminHeaders).statusCode());
        assertEquals(200,request("DELETE",path,confirm,adminHeaders).statusCode());
        assertNotNull(authDb.user(id).closedAt);
        assertNull(auth.authenticate(target.token,"user",true));
        assertNull(authDb.phone(crypto.digest("phone:"+target.phone)));
        assertNull(identityDb.get(id).idNumberCipher);
        assertEquals("cancelled",orderDb.order(historical.id).status);
        assertEquals("closed",jdbc.queryForObject("SELECT status FROM wechat_coin_wallet_recharge WHERE id=?",String.class,topup));
        assertFalse(admin.users(operator).stream().anyMatch(u->u.id.equals(id)));
        assertFalse(catalog.profiles(operator,null).stream().anyMatch(p->id.equals(p.get("userId"))));
        assertThrows(ApiException.class,()->admin.disableUser(operator,id,false));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE target=? AND action='删除用户账号'",Integer.class,id));
    }
    @Test void accountDeleteAndOrderCreationSerializeOnTheBuyerRow()throws Exception{
        User buyer=user();var created=new CountDownLatch(1);var release=new CountDownLatch(1);
        try(var executor=Executors.newFixedThreadPool(2)){
            Future<Order> first=executor.submit(()->new TransactionTemplate(transactions).execute(status->{
                Order order=create(buyer,"escort",100);
                created.countDown();
                try{assertTrue(release.await(10,TimeUnit.SECONDS));}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
                return order;
            }));
            assertTrue(created.await(10,TimeUnit.SECONDS));
            var second=executor.submit(()->assertThrows(ApiException.class,
                    ()->closure.deleteUser(operator,buyer.actor.id(),map("confirm",true))).status);
            try{
                release.countDown();
                assertEquals(409,second.get(10,TimeUnit.SECONDS));
                Order order=first.get(10,TimeUnit.SECONDS);
                orders.act(buyer.actor,order.id,"cancel",Map.of());
                closure.deleteUser(operator,buyer.actor.id(),map("confirm",true));
                assertEquals(403,assertThrows(ApiException.class,()->create(buyer,"escort",100)).status);
            }finally{release.countDown();}
        }
    }
    @Test void accountDeleteAndBuyerRefundSerializeOnTheBuyerRow()throws Exception{
        var fixture=completedWallet(true,100);
        var refund=map("amount",1,"reason","测试退款");
        var prepared=new CountDownLatch(1);var commit=new CountDownLatch(1);
        try(var executor=Executors.newFixedThreadPool(2)){
            var first=executor.submit(()->new TransactionTemplate(transactions).executeWithoutResult(status->{
                orders.act(fixture.buyer.actor,fixture.order.id,"refund",refund);
                prepared.countDown();
                try{assertTrue(commit.await(10,TimeUnit.SECONDS));}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
            }));
            try{
                assertTrue(prepared.await(10,TimeUnit.SECONDS));
                var second=executor.submit(()->{
                    try{closure.deleteUser(operator,fixture.buyer.actor.id(),map("confirm",true));return 200;}
                    catch(ApiException error){return error.status;}
                });
                assertThrows(TimeoutException.class,()->second.get(250,TimeUnit.MILLISECONDS));
                commit.countDown();
                first.get(10,TimeUnit.SECONDS);
                assertEquals(409,second.get(10,TimeUnit.SECONDS));
                assertEquals("pending",orderDb.order(fixture.order.id).refundStatus);
            }finally{commit.countDown();}
        }
        var deleted=completedWallet(true,100);
        closure.deleteUser(operator,deleted.buyer.actor.id(),map("confirm",true));
        assertEquals(403,assertThrows(ApiException.class,()->orders.act(deleted.buyer.actor,deleted.order.id,"refund",refund)).status);
        assertEquals("none",orderDb.order(deleted.order.id).refundStatus);
    }
    @Test void registrationContactUsesAuthenticatedSmsIdentityWithoutPuttingPhoneInSession()throws Exception{
        User one=user(),two=user();
        assertEquals(401,request("GET","/v1/auth/contact",null,Map.of()).statusCode());
        var first=request("GET","/v1/auth/contact?userId="+two.actor.id(),null,bearer(one));
        assertEquals(200,first.statusCode());assertEquals(one.phone,data(first).path("phone").asText());assertEquals(one.actor.id(),data(first).path("userId").asText());assertFalse(first.body().contains(two.phone));
        assertTrue(first.headers().firstValue("cache-control").orElse("").contains("no-store"));
        var restored=auth.authenticate(one.token,"user",true);assertEquals(one.phone,auth.registrationContact(restored).get("phone"));
        assertFalse(auth.current(restored).containsKey("phone"));assertFalse(request("GET","/v1/auth/session",null,bearer(one)).body().contains(one.phone));
        assertEquals(403,assertThrows(ApiException.class,()->auth.registrationContact(operator)).status);
        String username=staffAccount("admin");var staffLogin=request("POST","/v1/auth/staff/login",map("username",username,"password",PASSWORD),Map.of("X-Session-Audience","staff"));
        assertEquals(403,request("GET","/v1/auth/contact",null,cookieHeaders(staffLogin,true)).statusCode());
    }
    @Test void wrongSmsAttemptsPersistAndExpiryIsEnforced(){
        String phone=phone(),ip="192.0.2.11";auth.sendCode(phone,ip);String correct=sms.codes.get(phone),wrong=correct.equals("000000")?"111111":"000000";
        for(int n=0;n<5;n++)assertThrows(ApiException.class,()->auth.smsLogin(phone,wrong,ip,true));assertThrows(ApiException.class,()->auth.smsLogin(phone,correct,ip,true));assertEquals(6,authDb.sms(crypto.digest("phone:"+phone)).attempts);
        String expired=phone();auth.sendCode(expired,"192.0.2.12");clock.advance(300_001);assertThrows(ApiException.class,()->auth.smsLogin(expired,sms.codes.get(expired),"192.0.2.12",true));
    }
    @Test void smsSendRateLimitIsPersistentAcrossServiceCalls(){String phone=phone();auth.sendCode(phone,"192.0.2.13");ApiException error=assertThrows(ApiException.class,()->auth.sendCode(phone,"192.0.2.14"));assertEquals(429,error.status);}
    @Test void totpUsesRfc6238VectorAndRejectsReplay(){
        String secret="GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";assertEquals("287082",Totp.code(secret,59/30));long step=Totp.verify(secret,"287082",59_000,-1);assertEquals(1,step);assertEquals(-1,Totp.verify(secret,"287082",59_000,step));
    }
    @Test void staffPasswordLoginUsesCookieCsrfAndRevocableSession()throws Exception{
        String username=staffAccount("admin");
        var wrong=request("POST","/v1/auth/staff/login",map("username",username,"password","wrong-password"),Map.of());
        var missing=request("POST","/v1/auth/staff/login",map("username","missing_"+unique(),"password","wrong-password"),Map.of());
        assertEquals(401,wrong.statusCode());assertEquals(401,missing.statusCode());assertEquals(json.readTree(wrong.body()).path("message"),json.readTree(missing.body()).path("message"));
        var login=request("POST","/v1/auth/staff/login",map("username",username,"password",PASSWORD),Map.of("X-Session-Audience","staff"));assertEquals(200,login.statusCode());
        assertEquals("admin",data(login).path("role").asText());assertEquals("",data(login).path("token").asText());assertFalse(login.body().contains("passwordHash"));assertFalse(login.body().contains("secret"));
        assertTrue(login.headers().allValues("set-cookie").stream().anyMatch(c->c.contains("HttpOnly")&&c.contains("SameSite=Strict")));
        assertNotEquals(PASSWORD,authDb.staffByUsername(username).passwordHash);assertTrue(authDb.staffByUsername(username).passwordHash.startsWith("$2a$12$"));
        assertEquals(401,request("GET","/v1/admin/users",null,Map.of("X-Session-Audience","staff")).statusCode());
        Map<String,String> headers=cookieHeaders(login,true),without=cookieHeaders(login,false);
        assertEquals(200,request("GET","/v1/admin/users",null,headers).statusCode());assertEquals(403,request("POST","/v1/admin/staff",Map.of(),without).statusCode());
        assertEquals(200,request("POST","/v1/auth/logout",null,headers).statusCode());assertEquals(401,request("GET","/v1/auth/session",null,headers).statusCode());
        assertEquals(401,request("GET","/v1/admin/users",null,headers).statusCode());
    }
    @Test void staffSessionsExpireAndDisabledAccountsCannotLogin(){
        String username=staffAccount("admin");var login=auth.staffLogin(username,PASSWORD,"192.0.2.101");assertNotNull(auth.authenticate(login.token(),"staff",false));
        clock.advance(1_800_001);assertNull(auth.authenticate(login.token(),"staff",false));
        var again=auth.staffLogin(username,PASSWORD,"192.0.2.101");staff.disable(operator,authDb.staffByUsername(username).id,true);
        assertNull(auth.authenticate(again.token(),"staff",false));assertThrows(ApiException.class,()->auth.staffLogin(username,PASSWORD,"192.0.2.101"));
    }
    @Test void staffLoginThrottlesPersistAfterFailedTransactions(){
        String username=staffAccount("admin");
        for(int attempt=0;attempt<10;attempt++){int index=attempt;assertEquals(401,assertThrows(ApiException.class,()->auth.staffLogin(username,"bad-password","198.51.100."+(index+1))).status);}
        assertEquals(429,assertThrows(ApiException.class,()->auth.staffLogin(username,PASSWORD,"198.51.100.22")).status);
    }
    @Test void managerProvisioningIsIdempotentAndAcceptsConfiguredPasswordPolicy(){
        String hash=new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder(12).encode(PASSWORD);
        staff.provisionManager(hash);var manager=authDb.staffByUsername("norman_app_manager");assertEquals("admin",manager.role);assertFalse(manager.disabled);
        staff.provisionManager(new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder(12).encode("OtherPassword_42"));
        assertEquals(hash,authDb.staffByUsername("norman_app_manager").passwordHash);
        assertThrows(ApiException.class,()->staff.provisionManager("plaintext-is-not-a-hash"));
        assertDoesNotThrow(()->StaffService.validatePassword("Example_42"));assertThrows(ApiException.class,()->StaffService.validatePassword("short1"));
    }
    @Test void viewerStaffCanBrowseAllAdminPagesButCannotMutateOrReadSensitiveDetails() throws Exception {
        String viewerName = staffAccount("viewer");
        var login = request("POST", "/v1/auth/staff/login", map("username", viewerName, "password", PASSWORD), Map.of());
        assertEquals(200, login.statusCode(), login::body);
        var headers = cookieHeaders(login, true);
        assertEquals(200, request("GET", "/v1/admin/dashboard", null, headers).statusCode());
        assertEquals(200, request("GET", "/v1/orders?scope=all", null, headers).statusCode());
        assertEquals(200, request("GET", "/v1/admin/products", null, headers).statusCode());
        assertEquals(200, request("GET", "/v1/admin/users", null, headers).statusCode());
        assertEquals(200, request("GET", "/v1/applications", null, headers).statusCode());
        assertEquals(200, request("GET", "/v1/admin/wallet/overview", null, headers).statusCode());
        assertEquals(200, request("GET", "/v1/admin/wallet/virtual-settlement", null, headers).statusCode());
        assertEquals(200, request("GET", "/v1/admin/withdrawals", null, headers).statusCode());

        User target = qualified("escort");
        Order order = create(user(), "escort", 10000);
        assertEquals(403, request("GET", "/v1/admin/users/" + target.actor.id() + "/details", null, headers).statusCode());
        assertEquals(403, request("POST", "/v1/orders/" + order.id + "/assign", map("playerId", target.actor.playerId()), headers).statusCode());
        assertEquals(403, request("POST", "/v1/orders/" + order.id + "/refund", map("amount", 10000), headers).statusCode());
        assertEquals(403, request("POST", "/v1/admin/products", map("gameId", "delta", "serviceType", "hourly", "title", "测试商品", "description", "d", "price", 1000, "requestId", unique()), headers).statusCode());
        assertEquals(403, request("PATCH", "/v1/admin/players/" + target.actor.playerId(), map("available", false), headers).statusCode());
        assertEquals(403, request("DELETE", "/v1/admin/users/" + target.actor.id(), map("confirm", true), headers).statusCode());
        assertEquals(403, request("POST", "/v1/admin/withdrawals/WD_TEST/bank", Map.of(), headers).statusCode());
        assertEquals(403, request("POST", "/v1/admin/withdrawals/WD_TEST/paid", Map.of(), headers).statusCode());
        assertEquals(403, request("POST", "/v1/admin/staff", map("username", "v_" + unique().substring(0, 8), "name", "测试", "role", "viewer", "password", PASSWORD), headers).statusCode());
    }

    @Test void userCannotCallAdminApisOrSwitchAudience()throws Exception{User u=user();assertEquals(403,request("GET","/v1/admin/users",null,bearer(u)).statusCode());Map<String,String> h=new HashMap<>(bearer(u));h.put("X-Session-Audience","staff");assertEquals(401,request("GET","/v1/admin/users",null,h).statusCode());}
    @Test void disablingAccountRevokesExistingSessions()throws Exception{User u=user();admin.disableUser(operator,u.actor.id(),true);assertNull(auth.authenticate(u.token,"user",true));assertEquals(401,request("GET","/v1/orders",null,bearer(u)).statusCode());}
    @Test void qualificationTypesRemainIndependentAndRegisteredUsersAreListed(){
        User u=qualified("hourly");assertEquals(1,profiles.qualifications(u.actor.playerId()).size());assertTrue(servicesQualified(u,"hourly"));assertFalse(servicesQualified(u,"escort"));assertTrue(admin.users(operator).stream().anyMatch(v->v.id.equals(u.actor.id())));
    }
    boolean servicesQualified(User u,String type){return catalog.qualified(profiles.profile(u.actor.playerId()),type,"delta");}
    String applyGame(User u,String type,String game){return (String)catalog.apply(u.actor,map("serviceType",type,"gameIds",List.of(game),"introduction","单个游戏单种服务独立申请，参与专项考核。")).get("id");}
    void approveGame(String id){catalog.review(operator,id,map("status","assessment","note","该项资料审核通过"));catalog.review(operator,id,map("status","approved","score",90,"note","该游戏该服务专项考核通过"));}
    @Test void assessmentSchedulingAndApprovalAllowMissingOrBlankNote(){
        User member=user();
        String hourly=applyGame(member,"hourly","delta"),escort=applyGame(member,"escort","delta"),rejectedApp=applyGame(user(),"escort","delta");
        assertEquals(409,assertThrows(ApiException.class,()->catalog.review(operator,hourly,map("status","approved","score",90))).status);
        var rejected=catalog.review(operator,rejectedApp,map("status","rejected"));
        assertEquals("rejected",rejected.get("status"));assertEquals("",rejected.get("reviewNote"));
        var scheduled=catalog.review(operator,hourly,map("status","assessment"));
        assertEquals("assessment",scheduled.get("status"));assertEquals("",scheduled.get("reviewNote"));
        assertEquals(409,assertThrows(ApiException.class,()->catalog.review(operator,hourly,map("status","assessment"))).status);
        var scheduledEscort=catalog.review(operator,escort,map("status","assessment","note","  "));
        assertEquals("",scheduledEscort.get("reviewNote"));
        assertEquals(400,assertThrows(ApiException.class,()->catalog.review(operator,hourly,map("status","approved","score",59))).status);
        var approved=catalog.review(operator,hourly,map("status","approved","score",60));
        assertEquals("approved",approved.get("status"));assertEquals(60,approved.get("score"));assertEquals("",approved.get("reviewNote"));
        assertTrue(servicesQualified(member,"hourly"));assertFalse(servicesQualified(member,"escort"));
        var approvedEscort=catalog.review(operator,escort,map("status","approved","score",100,"note","  "));
        assertEquals("",approvedEscort.get("reviewNote"));assertTrue(servicesQualified(member,"escort"));
    }
    @Test void gameAndServiceAreIndependentAcrossApplicationHallAcceptAndAssignment(){
        User member=user(),buyer=user();String hourlyDelta=applyGame(member,"hourly","delta"),escortDelta=applyGame(member,"escort","delta"),hourlyValorant=applyGame(member,"hourly","valorant");
        assertThrows(ApiException.class,()->applyGame(member,"hourly","delta"));approveGame(hourlyDelta);approveGame(escortDelta);catalog.updateProfile(operator,member.actor.playerId(),map("available",true));
        assertThrows(ApiException.class,()->applyGame(member,"hourly","delta"));
        assertThrows(ApiException.class,()->catalog.apply(member.actor,map("serviceType","escort","gameIds",List.of("valorant","lol"),"introduction","不能将多个游戏合在同一次考核中")));
        for(String game:List.of("delta","valorant","lol"))for(String type:List.of("hourly","escort")){
            boolean allowed=game.equals("delta");assertEquals(allowed,catalog.qualified(profiles.profile(member.actor.playerId()),type,game));
            String region=((List<String>)CatalogService.game(game).get("regions")).getFirst();
            String id=(String)orders.create(webActor(buyer.actor),map("productId","club-"+type+"-"+game,"gameId",game,"serviceType",type,"region",region,"contactPhone","13800000000","quantity",1),unique()).get("id");paid(buyer,orderDb.order(id));
            assertEquals(allowed,orders.list(member.actor,Map.of("scope","hall")).stream().anyMatch(o->id.equals(o.get("id"))));
            if(allowed)assertEquals("accepted",orders.act(member.actor,id,"accept",Map.of()).get("status"));
            else {
                assertThrows(ApiException.class,()->orders.act(member.actor,id,"accept",Map.of()));
                assertThrows(ApiException.class,()->orders.act(operator,id,"assign",map("playerId",member.actor.playerId(),"reason","校验跨游戏派单限制")));
            }
            orders.act(buyer.actor,id,"refund",map("amount",orderDb.order(id).amount,"reason","结束独立资格测试"));
            orders.act(operator,id,"review-refund",map("approve",true,"note","测试结束，模拟退回款项"));payments.processRefund(orderDb.order(id).refundId);
        }
        approveGame(hourlyValorant);assertTrue(catalog.qualified(profiles.profile(member.actor.playerId()),"hourly","valorant"));assertFalse(catalog.qualified(profiles.profile(member.actor.playerId()),"escort","valorant"));assertTrue(catalog.qualified(profiles.profile(member.actor.playerId()),"escort","delta"));
        assertNotNull(applyGame(member,"hourly","lol"));assertNotNull(applyGame(member,"escort","valorant"));
        var view=catalog.profileView(profiles.profile(member.actor.playerId()));assertEquals(List.of("delta"),((Map<?,?>)view.get("qualificationGames")).get("escort"));
    }
    @Autowired PublicOrderPool publicPool;
    @Test void officialCatalogPriceAndPoolRecoverFromDatabaseAndRefundWithoutReason(){
        User buyer=user(),member=qualified("escort");
        var official=catalog.products().stream().filter(p->p.id.equals("club-escort-delta")).findFirst().orElseThrow();
        assertEquals("club",official.sellerType);assertNull(official.playerId);assertEquals("君茂竞技",official.sellerName);
        assertEquals("君茂竞技 · 任务护航",official.title);
        assertEquals("诺曼部落 · 任务护航",profiles.product(official.id).title);
        assertEquals("欢迎加入君茂竞技",profiles.profile(buyer.actor.playerId()).subtitle);
        var input=map("productId",official.id,"gameId","delta","serviceType","escort","region","国服","contactPhone","13800000000","quantity",1,"taskPrice",1,"task","试图修改任务");
        Order o=orderDb.order((String)orders.create(webActor(buyer.actor),input,unique()).get("id"));assertEquals(12800,o.amount);assertEquals("100w纯带出",o.task);assertNull(o.preferredPlayerId);
        assertEquals("君茂竞技 · 任务护航",o.productTitle);
        assertTrue(orderDb.publicPoolByIds(List.of(o.id)).isEmpty());
        assertFalse(publicPool.orders().stream().anyMatch(v->v.id.equals(o.id)));paid(buyer,o);
        assertEquals(List.of(o.id),orderDb.publicPoolByIds(List.of(o.id)).stream().map(v->v.id).toList());
        assertTrue(orders.list(member.actor,Map.of("scope","hall")).stream().anyMatch(v->v.get("id").equals(o.id)));
        var rebuilt=new PublicOrderPool(orderDb);assertTrue(rebuilt.orders().stream().anyMatch(v->v.id.equals(o.id)));
        orders.act(buyer.actor,o.id,"refund",map("amount",o.amount));assertEquals("用户申请售后",orderDb.order(o.id).refundReason);
        assertFalse(publicPool.orders().stream().anyMatch(v->v.id.equals(o.id)));
        orders.act(operator,o.id,"review-refund",map("approve",false,"note","核实后恢复订单"));
        assertTrue(publicPool.orders().stream().anyMatch(v->v.id.equals(o.id)));
        orders.act(member.actor,o.id,"accept",Map.of());assertFalse(publicPool.orders().stream().anyMatch(v->v.id.equals(o.id)));
        assertTrue(orderDb.publicPoolByIds(List.of(o.id)).isEmpty());
        var invitation=orders.create(webActor(buyer.actor),map("productId",official.id,"gameId","delta","serviceType","escort","region","国服","contactPhone","13800000000","quantity",1,"playerId",member.actor.playerId()),unique());
        Order directed=orderDb.order((String)invitation.get("id"));
        assertEquals(member.actor.playerId(),directed.preferredPlayerId);
        paid(buyer,directed);
        assertFalse(publicPool.orders().stream().anyMatch(item->item.id.equals(directed.id)));
        assertTrue(orders.list(member.actor,Map.of()).stream().anyMatch(item->directed.id.equals(item.get("id"))));
    }
    @Test void rebrandAdaptsOldCatalogAndProfileDefaultsWhileKeepingOrderSnapshots() throws Exception {
        assertEquals("君茂竞技",data(request("GET","/v1/club",null,Map.of())).path("name").asText());
        for(String oldName:List.of("诺曼部落","君茂部落","君茂电竞")) {
            assertEquals("君茂竞技",ClubBrand.catalogSeller(oldName));
            assertEquals("君茂竞技 · 时长组队",ClubBrand.catalogTitle(oldName+" · 时长组队"));
            assertEquals("欢迎加入君茂竞技",ClubBrand.profileSubtitle("欢迎加入"+oldName));
        }
        assertEquals("自定义商家",ClubBrand.catalogSeller("自定义商家"));
        assertEquals("节日活动 · 君茂部落",ClubBrand.catalogTitle("节日活动 · 君茂部落"));
        assertEquals("君茂部落纪念成员",ClubBrand.profileSubtitle("君茂部落纪念成员"));
        User buyer=user();Order historic=create(buyer,"escort",12800);
        String titleBeforeRename="君茂电竞 · 历史护航";
        jdbc.update("UPDATE club_order SET product_title=? WHERE id=?",titleBeforeRename,historic.id);
        assertEquals(titleBeforeRename,orders.get(buyer.actor,historic.id).get("productTitle"));
    }
    @Test void accountAvatarsAndEscortDirectoryRespectOwnershipAndQualification() throws Exception {
        User member=qualified("hourly"),buyer=user();
        String accountPath="/v1/account/profile";
        String directory="/v1/catalog/escorts";
        String memberPath=directory+"/"+member.actor.playerId();
        assertEquals(401,request("GET",accountPath,null,Map.of()).statusCode());
        assertEquals(403,request("PATCH",accountPath,map("expectedUserId",buyer.actor.id(),"escort",map("bio","不应公开")),bearer(buyer)).statusCode());
        assertEquals(409,request("PATCH",accountPath,map("expectedUserId",member.actor.id(),"nickname","越权修改"),bearer(buyer)).statusCode());
        assertEquals(400,request("PATCH",accountPath,map("expectedUserId",member.actor.id(),"avatar","data:image/jpeg;base64,AAAA"),bearer(member)).statusCode());
        var image=new java.awt.image.BufferedImage(24,24,java.awt.image.BufferedImage.TYPE_INT_RGB);
        var output=new java.io.ByteArrayOutputStream();
        assertTrue(javax.imageio.ImageIO.write(image,"JPEG",output));
        String jpeg="data:image/jpeg;base64,"+Base64.getEncoder().encodeToString(output.toByteArray());
        var update=map("expectedUserId",member.actor.id(),"nickname","验收护航",
                "avatar",jpeg,"defaultWechat","Escort_Default_WX","escort",map("avatar",jpeg,"bio","介绍和头像公开展示"));
        var updated=request("PATCH",accountPath,update,bearer(member));
        assertEquals(200,updated.statusCode(),updated.body());
        assertEquals("验收护航",data(updated).path("nickname").asText());
        assertEquals("Escort_Default_WX",data(updated).path("defaultWechat").asText());
        assertTrue(data(updated).path("avatar").asText().startsWith("data:image/jpeg;base64,"));
        assertEquals("验收护航",data(request("GET","/v1/auth/session",null,bearer(member))).path("name").asText());
        var publicProfile=data(request("GET",memberPath,null,Map.of()));
        assertEquals("验收护航",publicProfile.path("name").asText());
        assertEquals("介绍和头像公开展示",publicProfile.path("bio").asText());
        assertFalse(publicProfile.has("userId"));
        assertFalse(publicProfile.has("avatar"));
        assertFalse(publicProfile.has("defaultWechat"));
        var matched=data(request("GET",directory+"?gameId=delta&serviceType=hourly&query="+
                java.net.URLEncoder.encode("验收护航",java.nio.charset.StandardCharsets.UTF_8),null,Map.of()));
        assertEquals(member.actor.playerId(),matched.get(0).path("id").asText());
        assertEquals(0,data(request("GET",directory+"?query=%25",null,Map.of())).size());
        var avatar=request("GET",memberPath+"/avatar",null,Map.of());
        assertEquals(200,avatar.statusCode(),()->avatar.statusCode()!=200?avatar.body():"");
        assertEquals("image/jpeg",avatar.headers().firstValue("Content-Type").orElseThrow());
        var wrongGame=data(request("GET",directory+"?gameId=lol&serviceType=hourly",null,Map.of()));
        for (var entry : wrongGame) assertNotEquals(member.actor.playerId(),entry.path("id").asText());
        catalog.updateProfile(operator,member.actor.playerId(),map("approved",false));
        assertEquals(404,request("GET",memberPath+"/avatar",null,Map.of()).statusCode());
        assertTrue(data(request("GET",accountPath,null,bearer(member))).path("escort").isNull());
    }
    @Test void oldClientsCannotPublishManageListOrBuyMemberProducts()throws Exception{
        User member=qualified("escort"),buyer=user();
        var publish=map("gameId","delta","serviceType","escort","title","私人商品","description","旧客户端尝试发布商品","price",101,"task","100w纯带出");
        assertEquals(405,request("POST","/v1/products",publish,bearer(member)).statusCode());
        assertEquals(404,request("PATCH","/v1/products/retired-product",map("active",true),bearer(member)).statusCode());
        assertEquals(400,request("GET","/v1/products?scope=mine",null,bearer(member)).statusCode());
        assertEquals(200,request("GET","/v1/products?scope=public",null,bearer(member)).statusCode());
        assertEquals(200,request("GET","/v1/products",null,Map.of()).statusCode());
        var body=map("productId","retired-product","gameId","delta","serviceType","escort","region","国服","contactPhone","13800000000","quantity",1);
        assertEquals(409,assertThrows(ApiException.class,()->orders.create(webActor(buyer.actor),body,unique())).status);
        body.remove("productId");body.put("playerId",member.actor.playerId());
        assertEquals(400,assertThrows(ApiException.class,()->orders.create(webActor(buyer.actor),body,unique())).status);
        body.put("productId","club-escort-delta");
        body.put("playerId",buyer.actor.playerId());
        assertEquals(409,assertThrows(ApiException.class,()->orders.create(webActor(buyer.actor),body,unique())).status);
    }
    void retainLegacyInvitation(Order order,User member){
        jdbc.update("UPDATE club_order SET product_id=?, product_title=?, preferred_player_id=?, preferred_player_name=? WHERE id=?",
            "retired-"+unique(),"历史定向服务快照",member.actor.playerId(),member.actor.name(),order.id);
        publicPool.invalidate();
    }
    @Test void legacyInvitationBlocksNewPaymentsButReconcilesAnExistingAttemptAndAllowsRefund(){
        User buyer=user(),member=qualified("hourly");
        Order order=create(buyer,"hourly",6800);
        String requestKey=unique();
        String paymentId=(String)payments.create(buyer.actor,order.id,map("channel","test"),requestKey).get("id");
        payments.prepare(paymentId);
        retainLegacyInvitation(order,member);

        assertEquals(409,assertThrows(ApiException.class,()->payments.create(buyer.actor,order.id,map("channel","test"),unique())).status);
        assertEquals(paymentId,payments.create(buyer.actor,order.id,map("channel","test"),requestKey).get("id"));
        payments.acceptVerified(new PaymentGateway.VerifiedPayment("test",paymentId,"txn-"+paymentId,"test-merchant",order.amount,"CNY","event-"+paymentId));
        Order paidOrder=orderDb.order(order.id);
        assertEquals("waiting",paidOrder.status);
        assertEquals("历史定向服务快照",paidOrder.productTitle);
        assertEquals(member.actor.playerId(),paidOrder.preferredPlayerId);
        assertEquals(order.amount,paidOrder.amount);
        assertFalse(publicPool.orders().stream().anyMatch(item->item.id.equals(order.id)));
        orders.act(buyer.actor,order.id,"refund",map("amount",100,"reason","退"));
        assertEquals("pending",orderDb.order(order.id).refundStatus);
    }
    @Test void memberCannotChangeOwnPlatformControlledStatus(){
        User member=qualified("escort");
        for(boolean value:List.of(false,true)){
            assertEquals(403,assertThrows(ApiException.class,()->catalog.availability(member.actor,map("available",value))).status);
            assertTrue(profiles.profile(member.actor.playerId()).available);
            assertThrows(ApiException.class,()->catalog.updateProfile(member.actor,member.actor.playerId(),map("available",value)));
        }
        catalog.updateProfile(operator,member.actor.playerId(),map("available",false));
        assertEquals(403,assertThrows(ApiException.class,()->catalog.availability(member.actor,map("available",true))).status);
        assertFalse(profiles.profile(member.actor.playerId()).available);
        User buyer=user(),allowed=qualified("escort");
        Order order=create(buyer,"escort",100);paid(buyer,order);
        assertEquals(409,assertThrows(ApiException.class,()->orders.grab(member.actor,map("serviceType","escort","gameId","delta"))).status);
        assertEquals(403,assertThrows(ApiException.class,()->orders.act(member.actor,order.id,"accept",Map.of())).status);
        assertEquals(403,assertThrows(ApiException.class,()->orders.act(operator,order.id,"assign",map("playerId",member.actor.playerId()))).status);
        orders.act(allowed.actor,order.id,"accept",Map.of());
        assertEquals(403,assertThrows(ApiException.class,()->orders.act(allowed.actor,order.id,"add-assistant",map("playerId",member.actor.playerId()))).status);
        catalog.updateProfile(operator,member.actor.playerId(),map("available",true));assertTrue(profiles.profile(member.actor.playerId()).available);
        assertDoesNotThrow(()->orders.act(allowed.actor,order.id,"add-assistant",map("playerId",member.actor.playerId())));
    }
    @Test void acceptingPublicOrPrivateOrderUpdatesReadOnlyStatusUntilServiceCompletes(){
        for(boolean invited:List.of(false,true)){
            User member=qualified("escort"),buyer=user();Order order=create(buyer,"escort",12800);
            paid(buyer,order);
            if(invited)retainLegacyInvitation(order,member);
            orders.act(member.actor,order.id,"accept",Map.of());
            assertEquals(true,catalog.profileView(profiles.profile(member.actor.playerId())).get("busy"));
            assertEquals(403,assertThrows(ApiException.class,()->catalog.availability(member.actor,map("available",true))).status);
            orders.act(member.actor,order.id,"start",Map.of());orders.act(member.actor,order.id,"finish",map("taskCompleted",true,"note","本次任务已经达成"));orders.act(buyer.actor,order.id,"confirm",Map.of());
            var idle=catalog.profileView(profiles.profile(member.actor.playerId()));assertEquals(false,idle.get("busy"));assertEquals(true,idle.get("available"));
        }
    }
    @Test void presenceStreamRequiresAuthenticationAndDeliversCommittedChanges()throws Exception{
        assertEquals(401,request("GET","/v1/players/events",null,Map.of()).statusCode());
        User watcher=user(),member=qualified("escort");
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/v1/players/events")).GET();bearer(watcher).forEach(builder::header);
        var response=HttpClient.newHttpClient().send(builder.build(),HttpResponse.BodyHandlers.ofInputStream());assertEquals(200,response.statusCode());assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("text/event-stream"));
        try(var input=new java.io.BufferedReader(new java.io.InputStreamReader(response.body()));var executor=Executors.newSingleThreadExecutor()){
            assertEquals("event:presence",input.readLine());while(!input.readLine().isEmpty()){}
            catalog.updateProfile(operator,member.actor.playerId(),map("available",false));
            var received=executor.submit(()->{String line;while((line=input.readLine())!=null)if(line.equals("event:presence"))return true;return false;});assertTrue(received.get(5,TimeUnit.SECONDS));
        }
    }
    @Test void orderCreationIsIdempotentAndRejectsRequestKeyReuse(){
        qualified("hourly");User u=user();Map<String,Object> body=map("gameId","delta","serviceType","hourly","region","国服","contactPhone","13800000000","quantity",1);String key=unique();var one=orders.create(webActor(u.actor),body,key);var two=orders.create(webActor(u.actor),body,key);assertEquals(one.get("id"),two.get("id"));Map<String,Object> altered=new HashMap<>(body);altered.put("quantity",2);assertThrows(ApiException.class,()->orders.create(webActor(u.actor),altered,key));
    }
    @Test void multipleCopiesCreateOneOrderWithTotalIncomeAndFullDuration(){
        for(String type:List.of("hourly","escort")){
            User buyer=user(),member=qualified(type);int hours=type.equals("hourly")?6:1;int copies=type.equals("hourly")?1:3;
            Map<String,Object> body=map("productId","club-"+type+"-delta","gameId","delta","serviceType",type,"region","国服","contactPhone","13800000000","quantity",hours,"copies",copies,"taskPrice",1);
            String key=unique();var created=orders.create(webActor(buyer.actor),body,key);String id=(String)created.get("id");assertEquals(id,orders.create(webActor(buyer.actor),body,key).get("id"));
            Map<String,Object> changed=new HashMap<>(body);changed.put("copies",4);assertEquals(409,assertThrows(ApiException.class,()->orders.create(webActor(buyer.actor),changed,key)).status);
            Order order=orderDb.order(id);assertEquals(copies,order.copies);assertEquals(order.unitPrice*hours*copies,order.amount);assertEquals((int)((long)order.amount*8/10),order.earnings);
            paid(buyer,order);assertEquals(1,orders.list(member.actor,Map.of("scope","hall")).stream().filter(o->o.get("id").equals(id)).count());
            orders.act(member.actor,id,"accept",Map.of());orders.act(member.actor,id,"start",Map.of());
            if(type.equals("hourly")){clock.advance(2*3_600_000L);assertThrows(ApiException.class,()->orders.act(member.actor,id,"finish",map("note","还没有完成全部份数")));clock.advance(4*3_600_000L);}
            else assertThrows(ApiException.class,()->orders.act(member.actor,id,"finish",map("note","任务尚未全部完成","taskCompleted",false)));
            orders.act(member.actor,id,"finish",map("note","全部三份约定服务已完成","taskCompleted",true));orders.act(buyer.actor,id,"confirm",Map.of());assertEquals(order.earnings,ledgerDb.income(id,member.actor.playerId()).amount);
        }
    }
    @Test void copyCountIsStrictlyValidatedAndOmittedCountRemainsOne(){
        User buyer=user();Map<String,Object> body=map("productId","club-escort-delta","gameId","delta","serviceType","escort","region","国服","contactPhone","13800000000","quantity",1);
        String old=(String)orders.create(webActor(buyer.actor),body,unique()).get("id");assertEquals(1,orderDb.order(old).copies);
        for(Object invalid:new Object[]{0,-1,100,1.5,"3","1 OR 1=1",true,null}){Map<String,Object> input=new HashMap<>(body);input.put("copies",invalid);assertEquals(400,assertThrows(ApiException.class,()->orders.create(webActor(buyer.actor),input,unique())).status);}
        body.put("copies",99);String max=(String)orders.create(webActor(buyer.actor),body,unique()).get("id");assertEquals(12800*99,orderDb.order(max).amount);
    }
    @Test void orderContactsAreRequiredEncryptedAndVisibleOnlyToAuthorizedParticipants(){
        User buyer=user(),member=qualified("escort");
        Map<String,Object> body=map("productId","club-escort-delta","gameId","delta","serviceType","escort","region","国服","quantity",1,"contactPhone","13800000000","contactWechat","test_wechat");
        for(Object value:new Object[]{"",123,"abc","123","1".repeat(25)}){
            var invalid=new HashMap<>(body);invalid.put("contactPhone",value);assertEquals(400,assertThrows(ApiException.class,()->orders.create(webActor(buyer.actor),invalid,unique())).status);
        }
        var absent=new HashMap<>(body);absent.remove("contactPhone");assertEquals(400,assertThrows(ApiException.class,()->orders.create(webActor(buyer.actor),absent,unique())).status);
        var created=orders.create(webActor(buyer.actor),body,unique());String id=(String)created.get("id");Order stored=orderDb.order(id);
        assertEquals("13800000000",created.get("contactPhone"));assertEquals("test_wechat",created.get("contactWechat"));
        assertTrue(stored.contactPhoneEnc.startsWith("v1:"));assertFalse(stored.contactPhoneEnc.contains("13800000000"));assertFalse(created.containsKey("contactPhoneEnc"));
        paid(buyer,stored);
        var publicView=orders.list(member.actor,Map.of("scope","hall")).stream().filter(o->id.equals(o.get("id"))).findFirst().orElseThrow();
        assertFalse(publicView.containsKey("contactPhone"));assertFalse(publicView.containsKey("contactWechat"));assertFalse(publicView.containsKey("contactPhoneEnc"));
        assertEquals("13800000000",orders.act(member.actor,id,"accept",Map.of()).get("contactPhone"));
        assertEquals("test_wechat",orders.get(operator,id).get("contactWechat"));
        var hourly=new HashMap<>(body);hourly.put("productId","club-hourly-delta");hourly.put("serviceType","hourly");hourly.put("copies",2);
        assertEquals(400,assertThrows(ApiException.class,()->orders.create(webActor(buyer.actor),hourly,unique())).status);
    }
    @Test void concurrentAcceptAllowsOnlyOneWinner()throws Exception{
        User buyer=user();Order order=create(buyer,"escort",103);paid(buyer,order);List<User> members=List.of(qualified("escort"),qualified("escort"),qualified("escort"));CountDownLatch start=new CountDownLatch(1);AtomicInteger winners=new AtomicInteger();
        try(ExecutorService pool=Executors.newFixedThreadPool(3)){List<Future<?>> futures=new ArrayList<>();for(User u:members)futures.add(pool.submit(()->{try{start.await();orders.act(u.actor,order.id,"accept",Map.of());winners.incrementAndGet();}catch(Exception expected){}}));start.countDown();for(Future<?> f:futures)f.get(15,TimeUnit.SECONDS);}
        assertEquals(1,winners.get());assertEquals(1,orderDb.members(order.id).size());
    }
    @Test void cachedPublicPoolConcurrentGrabSkipsOrdersAlreadyClaimed()throws Exception{
        User buyer=user();List<User> members=List.of(qualified("escort"),qualified("escort"),qualified("escort"));
        for(User u:members){Qualification q=new Qualification();q.playerId=u.actor.playerId();q.serviceType="escort";q.gameId="lol";q.grantedAt=clock.millis();profiles.grant(q);}
        Set<String> expected=new HashSet<>();for(int n=0;n<2;n++){String id=(String)orders.create(webActor(buyer.actor),map("productId","club-escort-lol","gameId","lol","serviceType","escort","region","艾欧尼亚","contactPhone","13800000000","quantity",1),unique()).get("id");expected.add(id);paid(buyer,orderDb.order(id));}
        publicPool.orders();Set<String> taken=java.util.concurrent.ConcurrentHashMap.newKeySet();CountDownLatch start=new CountDownLatch(1);
        try(ExecutorService workers=Executors.newFixedThreadPool(3)){List<Future<?>> futures=new ArrayList<>();for(User u:members)futures.add(workers.submit(()->{try{start.await();taken.add((String)orders.grab(u.actor,map("serviceType","escort","gameId","lol")).get("id"));}catch(ApiException unavailable){assertEquals(404,unavailable.status);}catch(InterruptedException e){throw new RuntimeException(e);}}));start.countDown();for(Future<?> f:futures)f.get(15,TimeUnit.SECONDS);}
        assertEquals(expected,taken);for(String id:expected)assertEquals(1,orderDb.members(id).size());
    }
    @Test void sameMemberCannotOccupyTwoOrdersConcurrently()throws Exception{
        User buyer=user(),member=qualified("escort");Order a=create(buyer,"escort",105),b=create(buyer,"escort",107);paid(buyer,a);paid(buyer,b);CountDownLatch start=new CountDownLatch(1);AtomicInteger winners=new AtomicInteger();
        try(ExecutorService pool=Executors.newFixedThreadPool(2)){List<Future<?>> work=new ArrayList<>();for(Order o:List.of(a,b))work.add(pool.submit(()->{try{start.await();orders.act(member.actor,o.id,"accept",Map.of());winners.incrementAndGet();}catch(Exception expected){}}));start.countDown();for(Future<?> f:work)f.get(15,TimeUnit.SECONDS);}
        assertEquals(1,winners.get());assertNotNull(orderDb.busy(member.actor.playerId()));
    }
    @Test void collaborationSplitsPenniesOnceAndDoesNotClaimTransfersWerePaid(){
        User buyer=user(),lead=qualified("escort"),assistant=qualified("escort");Order o=create(buyer,"escort",104);paid(buyer,o);orders.act(lead.actor,o.id,"accept",Map.of());orders.act(lead.actor,o.id,"add-assistant",map("playerId",assistant.actor.playerId()));orders.act(lead.actor,o.id,"start",Map.of());assertThrows(ApiException.class,()->orders.act(lead.actor,o.id,"remove-assistant",map("playerId",assistant.actor.playerId())));orders.act(lead.actor,o.id,"finish",map("taskCompleted",true));orders.act(buyer.actor,o.id,"confirm",Map.of());orders.act(buyer.actor,o.id,"confirm",Map.of());
        Income a=ledgerDb.income(o.id,lead.actor.playerId()),b=ledgerDb.income(o.id,assistant.actor.playerId());assertEquals(82,a.amount+b.amount);assertTrue(Math.abs(a.amount-b.amount)<=1);assertEquals("credited",a.status);assertNull(a.paidAt);assertNull(orderDb.busy(lead.actor.playerId()));assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM income_entry WHERE order_id=?",Integer.class,o.id));assertEquals(0L,ledger.wallet(lead.actor).get("settled"));
    }
    @Test void partialRefundRemainsFrozenUntilVerifiedChannelResult(){
        User buyer=user(),lead=qualified("escort");Order o=create(buyer,"escort",101);paid(buyer,o);orders.act(lead.actor,o.id,"accept",Map.of());orders.act(lead.actor,o.id,"start",Map.of());orders.act(lead.actor,o.id,"finish",map("taskCompleted",true,"note","等待用户验收"));orders.act(buyer.actor,o.id,"refund",map("amount",50,"reason","申请退还未达成的部分"));assertThrows(ApiException.class,()->orders.act(buyer.actor,o.id,"confirm",Map.of()));
        orders.act(operator,o.id,"review-refund",map("approve",true,"note","核实后批准部分退款"));assertEquals("processing",orderDb.order(o.id).refundStatus);assertNull(ledgerDb.income(o.id,lead.actor.playerId()));payments.processRefund(orderDb.order(o.id).refundId);orders.act(buyer.actor,o.id,"confirm",Map.of());assertEquals(40,ledgerDb.income(o.id,lead.actor.playerId()).amount);assertThrows(ApiException.class,()->orders.act(buyer.actor,o.id,"refund",map("amount",1,"reason","再次申请退款测试")));
    }
    @Test void automaticConfirmationAtDeadlineCompetesWithManualAndCreditsEachAllocationOnce()throws Exception{
        User buyer=user(),lead=qualified("escort"),assistant=qualified("escort");
        catalog.updateProfile(operator,assistant.actor.playerId(),map("commissionBps",10_000));
        Order order=create(buyer,"escort",100);
        paid(buyer,order);
        orders.act(lead.actor,order.id,"accept",Map.of());
        orders.act(lead.actor,order.id,"add-assistant",map("playerId",assistant.actor.playerId()));
        orders.act(lead.actor,order.id,"start",Map.of());
        long due=clock.millis()+OrderService.AUTO_CONFIRM_DELAY_MS;
        assertEquals(due,orders.act(lead.actor,order.id,"finish",map("taskCompleted",true)).get("autoConfirmAt"));
        assertEquals(due,jdbc.queryForObject("SELECT run_at FROM background_task WHERE type='AUTO_CONFIRM_ORDER' AND aggregate_id=?",Long.class,order.id));
        clock.advance(OrderService.AUTO_CONFIRM_DELAY_MS-1);
        assertFalse(orders.autoConfirm(order.id));
        assertEquals("confirming",orderDb.order(order.id).status);
        assertNull(ledgerDb.income(order.id,lead.actor.playerId()));
        clock.advance(1);
        var start=new CountDownLatch(1);
        try(var workers=Executors.newFixedThreadPool(2)){
            var automatic=workers.submit(()->{start.await();return orders.autoConfirm(order.id);});
            var manual=workers.submit(()->{start.await();return orders.act(buyer.actor,order.id,"confirm",Map.of());});
            start.countDown();
            assertTrue(automatic.get(10,TimeUnit.SECONDS));
            assertEquals("completed",manual.get(10,TimeUnit.SECONDS).get("status"));
        }
        var completed=orderDb.order(order.id);
        assertEquals(due,completed.finishedAt);
        assertEquals(40,ledgerDb.income(order.id,lead.actor.playerId()).amount);
        var zero=ledgerDb.income(order.id,assistant.actor.playerId());
        assertEquals(0,zero.amount);
        assertEquals("paid",zero.status);
        assertEquals(2,jdbc.queryForObject("SELECT count(*) FROM income_entry WHERE order_id=?",Integer.class,order.id));
        assertEquals(2,jdbc.queryForObject("SELECT count(*) FROM wallet_income WHERE order_id=?",Integer.class,order.id));
        assertEquals(2,jdbc.queryForObject("SELECT count(*) FROM order_member WHERE order_id=? AND settlement_id IS NOT NULL",Integer.class,order.id));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM busy_slot WHERE order_id=?",Integer.class,order.id));
        assertFalse(orders.get(buyer.actor,order.id).containsKey("autoConfirmAt"));
    }
    @Test void automaticConfirmationRecoversLegacySubmissionAndResumesAfterVerifiedPartialRefund(){
        User buyer=user(),lead=qualified("hourly");Order order=create(buyer,"hourly",0);
        paid(buyer,order);
        orders.act(lead.actor,order.id,"accept",Map.of());
        orders.act(lead.actor,order.id,"start",Map.of());
        clock.advance(3_600_000L);
        var submitted=orders.act(lead.actor,order.id,"finish",Map.of());
        jdbc.update("DELETE FROM background_task WHERE type='AUTO_CONFIRM_ORDER' AND aggregate_id=?",order.id);
        clock.advance(OrderService.AUTO_CONFIRM_DELAY_MS);
        assertTrue(orderDb.dueAutoConfirmations(clock.millis()-OrderService.AUTO_CONFIRM_DELAY_MS).contains(order.id));
        tasks.ensureDueAutoConfirmation(order.id,clock.millis());
        orders.act(buyer.actor,order.id,"refund",map("amount",1000,"reason","等待平台部分退款"));
        var job=new Rows.Task();
        job.id=jdbc.queryForObject("SELECT id FROM background_task WHERE type='AUTO_CONFIRM_ORDER' AND aggregate_id=?",String.class,order.id);
        job.type="AUTO_CONFIRM_ORDER";job.aggregateId=order.id;
        runner.execute(job);
        assertEquals("done",jdbc.queryForObject("SELECT state FROM background_task WHERE id=?",String.class,job.id));
        assertFalse(orderDb.dueAutoConfirmations(clock.millis()-OrderService.AUTO_CONFIRM_DELAY_MS).contains(order.id));
        orders.act(operator,order.id,"review-refund",map("approve",true,"note","同意部分退款"));
        assertFalse(orderDb.dueAutoConfirmations(clock.millis()-OrderService.AUTO_CONFIRM_DELAY_MS).contains(order.id));
        assertEquals(submitted.get("autoConfirmAt"),orders.get(buyer.actor,order.id).get("autoConfirmAt"));
        assertNull(ledgerDb.income(order.id,lead.actor.playerId()));
        assertTrue(payments.processRefund(orderDb.order(order.id).refundId));
        assertTrue(orderDb.dueAutoConfirmations(clock.millis()-OrderService.AUTO_CONFIRM_DELAY_MS).contains(order.id));
        tasks.ensureDueAutoConfirmation(order.id,clock.millis());
        assertEquals("pending",jdbc.queryForObject("SELECT state FROM background_task WHERE id=?",String.class,job.id));
        runner.execute(job);
        assertEquals("completed",orderDb.order(order.id).status);
        assertEquals(4640,ledgerDb.income(order.id,lead.actor.playerId()).amount);
        assertTrue(orderDb.events(order.id).stream().anyMatch(e->"超时自动确认完成".equals(e.label)));
    }
    @Test void automaticConfirmationDoesNotGuessMissingSubmissionTimeAndRecoversRejectedRefund(){
        User buyer=user(),lead=qualified("escort");Order order=create(buyer,"escort",100);
        paid(buyer,order);
        orders.act(lead.actor,order.id,"accept",Map.of());
        orders.act(lead.actor,order.id,"start",Map.of());
        orders.act(lead.actor,order.id,"finish",map("taskCompleted",true));
        Long submittedAt=orderDb.completionSubmittedAt(order.id);
        jdbc.update("DELETE FROM order_event WHERE order_id=? AND label=?",order.id,OrderMapper.COMPLETION_SUBMITTED_EVENT);
        clock.advance(OrderService.AUTO_CONFIRM_DELAY_MS);
        assertTrue(orders.autoConfirm(order.id));
        assertEquals("confirming",orderDb.order(order.id).status);
        assertFalse(orders.get(buyer.actor,order.id).containsKey("autoConfirmAt"));
        jdbc.update("INSERT INTO order_event(id,order_id,at,actor,label) VALUES(?,?,?,?,?)",
            unique(),order.id,submittedAt,lead.actor.name(),OrderMapper.COMPLETION_SUBMITTED_EVENT);
        orders.act(buyer.actor,order.id,"refund",map("amount",100,"reason","退款处理时暂停确认"));
        assertTrue(orders.autoConfirm(order.id));
        assertNull(ledgerDb.income(order.id,lead.actor.playerId()));
        orders.act(operator,order.id,"review-refund",map("approve",false,"note","退款未通过"));
        assertTrue(orders.autoConfirm(order.id));
        assertEquals("completed",orderDb.order(order.id).status);
        assertEquals(80,ledgerDb.income(order.id,lead.actor.playerId()).amount);
    }
    @Test void hourlyOrdersUseServerTimeAndRealServerHasNoDemoElapsedEndpoint(){
        User member=qualified("hourly"),buyer=user();Order o=create(buyer,"hourly",0);paid(buyer,o);orders.act(member.actor,o.id,"accept",Map.of());orders.act(member.actor,o.id,"start",Map.of());assertThrows(ApiException.class,()->orders.act(member.actor,o.id,"finish",map("note","时长尚未走满")));assertThrows(ApiException.class,()->orders.act(member.actor,o.id,"demo-elapse",Map.of()));clock.advance(3_600_000);orders.act(member.actor,o.id,"finish",Map.of());assertEquals("confirming",orderDb.order(o.id).status);
    }
    @Test void paymentVerificationRejectsTamperingAndRepeatedCallbacksAreIdempotent(){
        User buyer=user();Order o=create(buyer,"escort",100);String id=(String)payments.create(buyer.actor,o.id,map("channel","test"),unique()).get("id");Payment p=ledgerDb.payment(id);
        assertThrows(ApiException.class,()->payments.acceptVerified(new PaymentGateway.VerifiedPayment("test",id,"transaction_"+id,"wrong-merchant",100,"CNY",unique())));assertThrows(ApiException.class,()->payments.acceptVerified(new PaymentGateway.VerifiedPayment("test",id,"transaction_"+id,"test-merchant",1,"CNY",unique())));assertEquals("unpaid",orderDb.order(o.id).status);
        var event=new PaymentGateway.VerifiedPayment("test",id,"transaction_"+id,"test-merchant",100,"CNY",unique());payments.acceptVerified(event);payments.acceptVerified(event);assertEquals("waiting",orderDb.order(o.id).status);assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM payment_notification WHERE payment_id=?",Integer.class,id));
    }
    @Test void disabledPaymentPortsCannotBeUsedToFakePaidOrders()throws Exception{
        User buyer=user();Order o=create(buyer,"escort",100);assertThrows(ApiException.class,()->orders.act(buyer.actor,o.id,"pay",Map.of()));assertThrows(ApiException.class,()->payments.create(buyer.actor,o.id,map("channel","wechat"),unique()));assertEquals(503,request("POST","/v1/payments/notify/wechat",Map.of(),Map.of()).statusCode());assertEquals("unpaid",orderDb.order(o.id).status);assertTrue(ledgerDb.payments(o.id).isEmpty());
    }
    @Test void confirmedCoinsStayOutOfWithdrawableWalletAndUncertainDebitPreventsExpiry() {
        org.mockito.Mockito.doReturn(true).when(virtualGateway).configured();
        org.mockito.Mockito.doReturn("virtual-offer-fixture").when(virtualGateway).merchantId();
        User buyer=user(),member=qualified("escort");
        Order order=create(buyer,"escort",100), uncertain=create(buyer,"escort",100), rechargeOnly=create(buyer,"escort",100);
        Payment accepted=insertVirtualAttempt(order,"unknown"), unresolved=insertVirtualAttempt(uncertain,"unknown"),
            recharge=insertVirtualAttempt(rechargeOnly,"pending");
        assertThrows(ApiException.class,()->payments.acceptVerified(virtualAuthorization(recharge)));
        payments.acceptVerified(virtualAuthorization(accepted));
        payments.acceptVerified(virtualAuthorization(accepted));
        assertEquals("waiting",orderDb.order(order.id).status);
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM payment_notification WHERE payment_id=?",Integer.class,accepted.id));
        assertThrows(ApiException.class,()->orders.act(buyer.actor,order.id,"refund",map("amount",99,"reason","优惠积分不能部分撤销")));
        orders.act(member.actor,order.id,"accept",Map.of());
        orders.act(member.actor,order.id,"start",Map.of());
        orders.act(member.actor,order.id,"finish",map("taskCompleted",true,"note","小程序订单已履约"));
        orders.act(buyer.actor,order.id,"confirm",Map.of());
        assertEquals(80,ledgerDb.income(order.id,member.actor.playerId()).amount);
        var credited=wallets.summary(member.actor);
        assertEquals(80L,credited.get("virtualPending"));
        assertEquals(0L,credited.get("balance"));
        assertEquals(0L,credited.get("pending"));
        assertEquals("virtual_pending",memberSettlement(member.actor).get("fundMode"));
        clock.advance(172_800_000L);
        var wallet=wallets.summary(member.actor);
        assertEquals(80L,wallet.get("virtualPending"));
        assertEquals(0L,wallet.get("available"));
        assertEquals(0L,wallet.get("simulation"));

        assertFalse(orders.closeExpired(uncertain.id));
        assertEquals("unpaid",orderDb.order(uncertain.id).status);
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM background_task WHERE type='VIRTUAL_DEBIT_REVIEW' AND state='blocked' AND aggregate_id=?",Integer.class,unresolved.id));
        assertTrue(orders.closeExpired(rechargeOnly.id));
        assertEquals("cancelled",orderDb.order(rechargeOnly.id).status);
    }

    private Payment insertVirtualAttempt(Order order,String status) {
        var payment=new Payment();
        payment.id=unique();payment.channel="wechat_virtual";payment.orderId=order.id;payment.userId=order.bossId;
        payment.requestKey=unique();payment.amount=order.amount;payment.currency="CNY";payment.status=status;
        payment.createdAt=clock.millis();payment.updatedAt=payment.createdAt;
        ledgerDb.insertPayment(payment);
        return payment;
    }

    private PaymentGateway.VerifiedPayment virtualAuthorization(Payment payment) {
        String reference="xpay:"+payment.id;
        return new PaymentGateway.VerifiedPayment("wechat_virtual",payment.id,reference,"virtual-offer-fixture",payment.amount,"CNY",reference);
    }
    @Test void callbackEventsCannotBeReusedForAnotherPaymentOrAlterAnExistingTransaction(){
        User buyer=user();Order one=create(buyer,"escort",100),two=create(buyer,"escort",100);
        String a=(String)payments.create(buyer.actor,one.id,map("channel","test"),unique()).get("id"),b=(String)payments.create(buyer.actor,two.id,map("channel","test"),unique()).get("id"),event=unique();
        var first=new PaymentGateway.VerifiedPayment("test",a,"txn-"+a,"test-merchant",100,"CNY",event);payments.acceptVerified(first);
        assertEquals(409,assertThrows(ApiException.class,()->payments.acceptVerified(new PaymentGateway.VerifiedPayment("test",b,"txn-"+b,"test-merchant",100,"CNY",event))).status);
        assertEquals(409,assertThrows(ApiException.class,()->payments.acceptVerified(new PaymentGateway.VerifiedPayment("test",a,"changed-transaction","test-merchant",100,"CNY",event))).status);
        payments.acceptVerified(first);assertEquals("unpaid",orderDb.order(two.id).status);assertNull(ledgerDb.payment(b).transactionId);
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM payment_notification WHERE event_key=?",Integer.class,"test:"+event));
    }
    @Test void queryAndCloseCannotConfirmADifferentPayment(){
        User buyer=user();Order one=create(buyer,"escort",100),two=create(buyer,"escort",100);
        String a=(String)payments.create(buyer.actor,one.id,map("channel","test"),unique()).get("id"),b=(String)payments.create(buyer.actor,two.id,map("channel","test"),unique()).get("id");
        var wrong=new PaymentGateway.Status("paid",new PaymentGateway.VerifiedPayment("test",b,"txn-"+b,"test-merchant",100,"CNY",unique()));
        try{
            gateway.queryResults.put(a,wrong);assertEquals(400,assertThrows(ApiException.class,()->payments.query(a)).status);
            gateway.queryResults.remove(a);gateway.closeResults.put(a,wrong);clock.advance(600_000);assertEquals(400,assertThrows(ApiException.class,()->payments.query(a)).status);
            assertEquals("unpaid",orderDb.order(one.id).status);assertEquals("unpaid",orderDb.order(two.id).status);assertNull(ledgerDb.payment(b).transactionId);
        }finally{gateway.queryResults.remove(a);gateway.closeResults.remove(a);}
    }
    @Test void notificationRouteBindsChannelAndRejectsMalformedVerifiedResults(){
        User buyer=user();Order o=create(buyer,"escort",100);String id=(String)payments.create(buyer.actor,o.id,map("channel","test"),unique()).get("id");
        try{
            gateway.notification=new PaymentGateway.VerifiedPayment("wechat",id,"txn-"+id,"test-merchant",100,"CNY",unique());
            var rejected=assertThrows(ApiException.class,()->payments.notify("test",Map.of(),new byte[0]));assertEquals(400,rejected.status);assertTrue(rejected.getMessage().contains("本次渠道"));
            for(var invalid:List.of(
                new PaymentGateway.VerifiedPayment("test",id," ","test-merchant",100,"CNY",unique()),
                new PaymentGateway.VerifiedPayment("test",id,"txn-"+id,"test-merchant",100,null,unique()),
                new PaymentGateway.VerifiedPayment("test",id,"txn-"+id,"test-merchant",100,"USD",unique()),
                new PaymentGateway.VerifiedPayment("test",id,"txn-"+id,"test-merchant",100,"CNY","bad\nevent")))assertEquals(400,assertThrows(ApiException.class,()->payments.acceptVerified(invalid)).status);
            assertEquals("unpaid",orderDb.order(o.id).status);assertNull(ledgerDb.payment(id).transactionId);
        }finally{gateway.notification=null;}
    }
    @Test void timeoutTaskSurvivesWithoutClientRequestsAndLatePaymentCannotReopenOrder(){
        User buyer=user();Order plain=create(buyer,"escort",100),paidLate=create(buyer,"escort",100);String id=(String)payments.create(buyer.actor,paidLate.id,map("channel","test"),unique()).get("id");payments.prepare(id);clock.advance(600_000);
        assertFalse(orders.closeExpired(paidLate.id));assertTrue(payments.query(id));assertTrue(orders.closeExpired(paidLate.id));
        var recreated=new TaskService(taskDb,clock);for(int n=0;n<200;n++){Task task=recreated.claim();if(task==null)break;runner.execute(task);}assertEquals("cancelled",orderDb.order(plain.id).status);
        payments.acceptVerified(new PaymentGateway.VerifiedPayment("test",id,"late-"+id,"test-merchant",100,"CNY",unique()));assertEquals("cancelled",orderDb.order(paidLate.id).status);assertEquals("late_paid",ledgerDb.payment(id).status);
    }
    @Test void sqlInjectionUnknownFieldsAndOtherUsersOrdersAreRejected()throws Exception{
        User owner=user(),other=user();Order o=create(owner,"escort",100);assertEquals(403,request("GET","/v1/orders/"+o.id,null,bearer(other)).statusCode());String query=java.net.URLEncoder.encode("' OR 1=1 --",java.nio.charset.StandardCharsets.UTF_8);var result=request("GET","/v1/orders?query="+query,null,bearer(other));assertEquals(200,result.statusCode());assertEquals(0,data(result).size());
        Map<String,Object> body=map("gameId","delta","serviceType","escort","region","国服","contactPhone","13800000000","quantity",1,"task","测试任务","taskPrice",100,"commissionBps",0);Map<String,String> headers=new HashMap<>(bearer(owner));headers.put("Idempotency-Key",unique());assertEquals(400,request("POST","/v1/orders",body,headers).statusCode());assertEquals(2000,orderDb.order(o.id).commissionBps);assertEquals(401,request("POST","/v1/auth/staff/login",map("username","' OR 1=1 --","password","anything"),Map.of()).statusCode());
    }
    @Test void csrfOriginLimitsAndSpoofedIpCannotBypassBan()throws Exception{
        assertEquals(403,request("POST","/v1/auth/sms/send",map("phone",phone()),Map.of("Origin","https://attacker.example")).statusCode());
        String ip="203.0.113.9";abuse.ban(ip,"集成测试临时封禁",clock.millis()+60000,"测试");MockHttpServletRequest req=new MockHttpServletRequest("GET","/v1/club");req.setRemoteAddr(ip);req.addHeader("X-Real-IP","198.51.100.99");req.addHeader("X-Forwarded-For","198.51.100.99");MockHttpServletResponse res=new MockHttpServletResponse();AtomicBoolean passed=new AtomicBoolean();new ApiSecurityFilter(auth,abuse,config,json).doFilter(req,res,(r,s)->passed.set(true));assertEquals(403,res.getStatus());assertFalse(passed.get());
        String key=unique();for(int n=0;n<5;n++)assertTrue(abuse.allow("atomic-test",key,5,60000));assertFalse(abuse.allow("atomic-test",key,5,60000));
    }
    @Test void browserLoginRequiresTrustedOriginAndCrossSiteRequestsCannotOmitIt()throws Exception{
        assertEquals(403,request("POST","/v1/auth/staff/login",map("username","missing","password","wrong"),Map.of("X-Client-Type","h5")).statusCode());
        assertEquals(403,request("POST","/v1/auth/sms/send",map("phone",phone()),Map.of("Sec-Fetch-Site","cross-site")).statusCode());
        assertEquals(403,request("GET","/v1/club",null,Map.of("Sec-Fetch-Site","cross-site","Origin","null")).statusCode());
        assertEquals(200,request("GET","/v1/club",null,Map.of("Sec-Fetch-Site","same-origin")).statusCode());
        assertEquals(400,request("POST","/v1/auth/sms/send",map("phone","invalid"),Map.of("X-Client-Type","h5","Origin","http://127.0.0.1:4180","Sec-Fetch-Site","same-origin")).statusCode());
        User nativeUser=user();assertEquals(200,request("GET","/v1/auth/session",null,bearer(nativeUser)).statusCode());
    }
    Map<String,String> miniRuntimeHeaders(){
        return new HashMap<>(Map.of("X-Client-Type","mini-program","X-Session-Audience","user","Sec-Fetch-Site","cross-site",
            "Referer","https://servicewechat.com/wx0000000000000001/devtools/page-frame.html"));
    }
    @Test void trustedMiniRuntimeSupportsPublicReadsAndBearerSessions()throws Exception{
        Map<String,String> mini=miniRuntimeHeaders();
        assertEquals(200,request("GET","/v1/catalog/games",null,mini).statusCode());
        assertEquals(200,request("GET","/v1/auth/phone/channels",null,mini).statusCode());
        assertEquals(401,request("GET","/v1/auth/session",null,mini).statusCode());
        mini.put("Referer","https://servicewechat.com/wx0000000000000001/0/page-frame.html");
        User account=rawUser();
        var login=request("POST","/v1/auth/password/login",map("phone",account.phone,"password",PASSWORD),mini);
        assertEquals(200,login.statusCode());
        assertTrue(login.headers().allValues("Set-Cookie").isEmpty());
        mini.put("Authorization","Bearer "+data(login).path("token").asText());
        var session=request("GET","/v1/auth/session",null,mini);
        assertEquals(200,session.statusCode());
        assertEquals(account.actor.id(),data(session).path("userId").asText());
    }
    @Test void miniRuntimeRejectsUntrustedMetadataAndStaffRoutes()throws Exception{
        for(var overrides:List.of(
            Map.of("Origin","https://other.example"),Map.of("Origin","null"),
            Map.of("X-Client-Type","h5"),Map.of("X-Session-Audience","staff"),
            Map.of("Referer","https://servicewechat.com/wx0000000000000002/devtools/page-frame.html"),
            Map.of("Referer","https://servicewechat.com.other.example/wx0000000000000001/devtools/page-frame.html"),
            Map.of("Referer","https://servicewechat.com/wx0000000000000001/unknown/page-frame.html"))){
            Map<String,String> mini=miniRuntimeHeaders();mini.putAll(overrides);
            assertEquals(403,request("GET","/v1/catalog/games",null,mini).statusCode(),overrides.toString());
        }
        for(String required:List.of("Referer","X-Client-Type","X-Session-Audience")){
            Map<String,String> mini=miniRuntimeHeaders();mini.remove(required);
            assertEquals(403,request("GET","/v1/catalog/games",null,mini).statusCode(),required);
        }
        assertEquals(403,request("GET","/v1/admin/users",null,miniRuntimeHeaders()).statusCode());
        assertEquals(403,request("POST","/v1/auth/staff/login",Map.of(),miniRuntimeHeaders()).statusCode());
    }
    @Test void miniRuntimeIgnoresCookieSessionsWhileSameOriginBrowserKeepsCsrf()throws Exception{
        User account=rawUser();
        Map<String,String> browser=new HashMap<>(Map.of("X-Client-Type","h5","X-Session-Audience","user",
            "Sec-Fetch-Site","same-origin","Origin","http://127.0.0.1:4180"));
        var login=request("POST","/v1/auth/password/login",map("phone",account.phone,"password",PASSWORD),browser);
        assertEquals(200,login.statusCode());
        String sessionCookie=login.headers().allValues("Set-Cookie").stream().map(value->value.split(";",2)[0])
            .filter(value->value.startsWith("norman-user-session=")).findFirst().orElseThrow();
        browser.put("Cookie",sessionCookie);
        assertEquals(200,request("GET","/v1/auth/session",null,browser).statusCode());
        assertEquals(403,request("POST","/v1/auth/logout",Map.of(),browser).statusCode());

        Map<String,String> mini=miniRuntimeHeaders();mini.put("Cookie",sessionCookie);
        assertEquals(401,request("GET","/v1/auth/session",null,mini).statusCode());
        assertEquals(401,request("POST","/v1/auth/logout",Map.of(),mini).statusCode());
        assertEquals(200,request("GET","/v1/auth/session",null,browser).statusCode());
    }
    @Test void automaticIpBanSurvivesFailedBusinessTransaction(){
        String ip="192.0.2.242";for(int i=0;i<20;i++)abuse.loginFailed(ip);
        assertThrows(IllegalStateException.class,()->new TransactionTemplate(transactions).executeWithoutResult(s->{abuse.loginFailed(ip);throw new IllegalStateException("rollback simulated business");}));
        assertEquals(403,assertThrows(ApiException.class,()->abuse.check(ip)).status);
        assertThrows(ApiException.class,()->AbuseService.literal("deadbeef"));assertThrows(ApiException.class,()->AbuseService.literal("127.0.0.1.attacker.example"));
    }
    @Test void concurrencyDoesNotBypassPersistentRateLimit()throws Exception{
        String key=unique();CountDownLatch start=new CountDownLatch(1);AtomicInteger accepted=new AtomicInteger();
        try(ExecutorService pool=Executors.newFixedThreadPool(6)){
            List<Future<?>> work=new ArrayList<>();for(int i=0;i<12;i++)work.add(pool.submit(()->{try{start.await();if(abuse.allow("parallel-rate",key,5,60000))accepted.incrementAndGet();}catch(InterruptedException e){Thread.currentThread().interrupt();}}));
            start.countDown();for(Future<?> f:work)f.get(15,TimeUnit.SECONDS);
        }
        assertEquals(5,accepted.get());
    }
    @Test void staffRoleBoundariesAndBlankMoneyCannotBeBypassed(){
        User buyer=user(),member=qualified("escort");Order o=create(buyer,"escort",100);paid(buyer,o);
        Actor customerService=new Actor("service-test","客服","customer_service",null,"","staff",false);
        orders.act(customerService,o.id,"assign",map("playerId",member.actor.playerId()));orders.act(buyer.actor,o.id,"refund",map("amount",1,"reason","申请核实退款内容"));
        assertEquals(403,assertThrows(ApiException.class,()->orders.act(customerService,o.id,"review-refund",map("approve",true,"note","越权审批测试"))).status);
        assertEquals(403,assertThrows(ApiException.class,()->catalog.updateProfile(customerService,member.actor.playerId(),map("price",100))).status);
        assertThrows(ApiException.class,()->catalog.updateProfile(operator,member.actor.playerId(),map("price",0)));
        assertThrows(ApiException.class,()->catalog.updateProfile(operator,member.actor.playerId(),map("approved",true)));
    }
    @Test void streamingBodyLimitAndMethodOverrideAreEnforced()throws Exception{
        User u=user();Map<String,String> headers=new HashMap<>(bearer(u));headers.put("X-HTTP-Method-Override","DELETE");assertEquals(400,request("POST","/v1/admin/players/p1",Map.of(),headers).statusCode());
        String large="x".repeat(66_000);assertEquals(413,request("POST","/v1/auth/sms/send",map("phone",large),Map.of()).statusCode());
        String unusedPhone=phone();byte[] chunked=(" ".repeat(66000)+json.writeValueAsString(map("phone",unusedPhone))).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var chunkedRequest=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/v1/auth/sms/send")).header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofInputStream(()->new java.io.ByteArrayInputStream(chunked))).build();
        int rejected=HttpClient.newHttpClient().send(chunkedRequest,HttpResponse.BodyHandlers.ofString()).statusCode();assertTrue(rejected==400||rejected==413);assertFalse(sms.codes.containsKey(unusedPhone));
        assertThrows(ApiException.class,()->orders.create(webActor(u.actor),map("gameId","delta","serviceType","escort","region","国服","contactPhone","13800000000","quantity",1,"task",List.of("注入对象"),"taskPrice",100),unique()));
    }
    @Test void dashboardUsesDatabaseFinancialAggregates(){
        var before=admin.dashboard(operator);User buyer=user();Order o=create(buyer,"escort",123);paid(buyer,o);var after=admin.dashboard(operator);
        assertEquals(((Number)before.get("todayRevenue")).longValue()+123,((Number)after.get("todayRevenue")).longValue());
        assertEquals(((Number)before.get("todayOrders")).longValue()+1,((Number)after.get("todayOrders")).longValue());
        assertFalse(((List<?>)after.get("recentOrders")).isEmpty());assertEquals(7,((List<?>)after.get("revenueTrend")).size());
    }
    @Test void memberCommissionIsAdminOnlyAndDoesNotControlProductPricing()throws Exception{
        User member=qualified("escort");String pid=member.actor.playerId();assertEquals(2000,profiles.profile(pid).commissionBps);
        for(Object value:List.of(-1,10001,12.5,"2000",true))assertThrows(ApiException.class,()->catalog.updateProfile(operator,pid,map("commissionBps",value)));
        assertEquals(403,request("PATCH","/v1/admin/players/"+pid,map("commissionBps",0),bearer(member)).statusCode());
        assertThrows(ApiException.class,()->catalog.updateProfile(operator,pid,map("price",100)));
        for(int rate:List.of(0,10000,1234))assertEquals(rate,catalog.updateProfile(operator,pid,map("commissionBps",rate)).get("commissionBps"));
        assertEquals(12800,profiles.product("club-escort-delta").price);
    }
    @Test void memberCommissionSnapshotsDriveOffersCollaborationRefundAndLedger(){
        User buyer=user(),lead=qualified("escort"),assistant=qualified("escort");
        catalog.updateProfile(operator,lead.actor.playerId(),map("commissionBps",1000));catalog.updateProfile(operator,assistant.actor.playerId(),map("commissionBps",3000));
        Order o=create(buyer,"escort",10001);paid(buyer,o);
        var leadOffer=orders.list(lead.actor,Map.of("scope","hall")).stream().filter(v->o.id.equals(v.get("id"))).findFirst().orElseThrow();assertEquals(9000,leadOffer.get("earnings"));
        var assistantOffer=orders.list(assistant.actor,Map.of("scope","hall")).stream().filter(v->o.id.equals(v.get("id"))).findFirst().orElseThrow();assertEquals(7000,assistantOffer.get("earnings"));assertFalse(leadOffer.containsKey("contactPhone"));
        orders.act(lead.actor,o.id,"accept",Map.of());assertEquals(1000,orderDb.members(o.id).getFirst().commissionBps);
        catalog.updateProfile(operator,lead.actor.playerId(),map("commissionBps",4000));orders.act(lead.actor,o.id,"add-assistant",map("playerId",assistant.actor.playerId()));assertEquals(8000,orderDb.order(o.id).earnings);
        catalog.updateProfile(operator,assistant.actor.playerId(),map("commissionBps",2000));assertEquals(3000,orderDb.members(o.id).get(1).commissionBps);
        orders.act(lead.actor,o.id,"remove-assistant",map("playerId",assistant.actor.playerId()));assertEquals(9000,orderDb.order(o.id).earnings);
        orders.act(lead.actor,o.id,"add-assistant",map("playerId",assistant.actor.playerId()));assertEquals(8500,orderDb.order(o.id).earnings);
        orders.act(buyer.actor,o.id,"refund",map("amount",1001));orders.act(operator,o.id,"review-refund",map("approve",true,"note","核实后部分退款"));assertEquals(8500,orderDb.order(o.id).earnings);payments.processRefund(orderDb.order(o.id).refundId);assertEquals(7650,orderDb.order(o.id).earnings);
        orders.act(lead.actor,o.id,"start",Map.of());orders.act(lead.actor,o.id,"finish",map("taskCompleted",true,"note","约定任务已经完成"));orders.act(buyer.actor,o.id,"confirm",Map.of());orders.act(buyer.actor,o.id,"confirm",Map.of());
        assertEquals(4050,ledgerDb.income(o.id,lead.actor.playerId()).amount);assertEquals(3600,ledgerDb.income(o.id,assistant.actor.playerId()).amount);
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM income_entry WHERE order_id=?",Integer.class,o.id));
        var completed = orders.list(lead.actor,Map.of("status","completed")).stream()
            .filter(view->o.id.equals(view.get("id"))).findFirst().orElseThrow();
        assertEquals(orders.get(lead.actor,o.id).get("settlementStatus"),completed.get("settlementStatus"));
        assertEquals("13800000000",completed.get("contactPhone"));
    }
    @Test void legacyOrderCommissionAndAllocationsDoNotChangeAfterMemberRatesAreAdjusted(){
        User buyer=user(),lead=qualified("escort"),assistant=qualified("escort");Order o=create(buyer,"escort",10000);
        jdbc.update("UPDATE club_order SET member_commission=FALSE,commission_bps=2500,earnings=7500 WHERE id=?",o.id);paid(buyer,o);
        catalog.updateProfile(operator,lead.actor.playerId(),map("commissionBps",0));catalog.updateProfile(operator,assistant.actor.playerId(),map("commissionBps",10000));
        orders.act(lead.actor,o.id,"accept",Map.of());orders.act(lead.actor,o.id,"add-assistant",map("playerId",assistant.actor.playerId()));assertEquals(7500,orderDb.order(o.id).earnings);assertNull(orderDb.members(o.id).getFirst().commissionBps);
        orders.act(lead.actor,o.id,"start",Map.of());orders.act(lead.actor,o.id,"finish",map("taskCompleted",true,"note","旧订单沿用历史规则"));orders.act(buyer.actor,o.id,"confirm",Map.of());
        assertEquals(3750,ledgerDb.income(o.id,lead.actor.playerId()).amount);assertEquals(3750,ledgerDb.income(o.id,assistant.actor.playerId()).amount);
    }
    @Test void zeroMemberIncomeDoesNotEnqueueAZeroValuePayout(){
        User buyer=user(),member=qualified("escort");catalog.updateProfile(operator,member.actor.playerId(),map("commissionBps",10000));Order o=create(buyer,"escort",100);paid(buyer,o);orders.act(member.actor,o.id,"accept",Map.of());assertEquals(0,orderDb.order(o.id).earnings);
        orders.act(member.actor,o.id,"start",Map.of());orders.act(member.actor,o.id,"finish",map("taskCompleted",true,"note","约定服务已完成"));orders.act(buyer.actor,o.id,"confirm",Map.of());Income income=ledgerDb.income(o.id,member.actor.playerId());assertEquals(0,income.amount);assertEquals("paid",income.status);assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM payout WHERE income_id=?",Integer.class,income.id));
    }
    record WalletFixture(User buyer,User member,Order order,Payment payment){}
    WalletFixture completedWallet(boolean real,int amount){
        User buyer=user(),member=qualified("escort");Order o=create(buyer,"escort",amount);Payment p=paid(buyer,o);
        // Isolated test database fixture only; no external payment request.
        if(real)jdbc.update("UPDATE payment_attempt SET channel='wechat' WHERE id=?",p.id);
        orders.act(member.actor,o.id,"accept",Map.of());orders.act(member.actor,o.id,"start",Map.of());orders.act(member.actor,o.id,"finish",map("taskCompleted",true,"note","钱包集成测试完成服务"));orders.act(buyer.actor,o.id,"confirm",Map.of());
        // Exercise settlement and withdrawal with an authenticated web member.
        var web = auth.passwordLogin(member.phone(), PASSWORD, "192.0.2.42", false);
        var webMember = new User(auth.authenticate(web.token(), "user", false), web.token(), member.phone());
        return new WalletFixture(buyer,webMember,orderDb.order(o.id),p);
    }
    Actor finance(){var row=authDb.staffByUsername(staffAccount("finance"));return new Actor(row.id,row.name,row.role,null,"","staff",false);}
    void bind(User member){org.mockito.Mockito.when(bankVerification.enabled()).thenReturn(true);wallets.saveVerifiedBank(member.actor,map("holder","测试身份","bankName","测试银行","bankNumber","4111111111111111","password",PASSWORD,"consent",true));}
    long available(User member){return ((Number)wallets.summary(member.actor).get("available")).longValue();}
    String withdrawal(User member,int amount,String key){return (String)wallets.withdraw(member.actor,map("amount",amount,"password",PASSWORD),key).get("id");}
    Map<String,Object> review(String note){return map("note",note,"password",PASSWORD);}
    Map<?,?> memberSettlement(Actor actor){return (Map<?,?>)((List<?>)ledger.wallet(actor).get("settlements")).getFirst();}
    @ParameterizedTest
    @CsvSource({"wechat_h5,false", "wechat_native,true"})
    void verifiedWebWechatIncomeIsWithdrawableAsSoonAsTheOrderIsConfirmed(String channel,boolean automatic) throws Exception {
        User buyer=user(),member=qualified("escort");
        Order order=create(buyer,"escort",10000);
        var webLogin=auth.passwordLogin(member.phone(),PASSWORD,"192.0.2.42",false);
        var headers=Map.of("Cookie","norman-user-session="+webLogin.token(),"X-Session-Audience","user");

        String merchant="verified-wechat-fixture";
        org.mockito.Mockito.doReturn(true).when(webGateway).configured();
        org.mockito.Mockito.doReturn(merchant).when(webGateway).merchantId();
        org.mockito.Mockito.doReturn(null).when(webGateway).checkoutUnavailableReason(channel);
        org.mockito.Mockito.doReturn(Map.of("fixture",true)).when(webGateway).create(org.mockito.ArgumentMatchers.any());
        String paymentId=(String)payments.create(webActor(buyer.actor),order.id,map("channel",channel),unique(),"192.0.2.7").get("id");
        payments.prepare(paymentId);
        var receipt=new PaymentGateway.VerifiedPayment(channel,paymentId,"wx-"+paymentId,merchant,order.amount,"CNY","event-"+paymentId);
        org.mockito.Mockito.doReturn(receipt).when(webGateway).verify(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any());
        payments.notify("wechat",Map.of(),new byte[]{1});
        assertEquals(paymentId,orderDb.order(order.id).paymentId);

        orders.act(member.actor,order.id,"accept",Map.of());
        orders.act(member.actor,order.id,"start",Map.of());
        orders.act(member.actor,order.id,"finish",map("taskCompleted",true));
        assertEquals("confirming",orderDb.order(order.id).status);
        assertTrue(walletDb.orderIncome(order.id).isEmpty());
        assertEquals(0,available(member));

        if(automatic){
            clock.advance(OrderService.AUTO_CONFIRM_DELAY_MS-1);
            assertFalse(orders.autoConfirm(order.id));
            assertEquals(0,available(member));
            clock.advance(1);
            assertTrue(orders.autoConfirm(order.id));
        }else{
            clock.advance(1000);
            orders.act(buyer.actor,order.id,"confirm",Map.of());
        }

        var income=walletDb.orderIncome(order.id).getFirst();
        assertEquals("real",income.fundMode);
        assertEquals(orderDb.order(order.id).finishedAt,income.releaseAt);
        var response=request("GET","/v1/wallet",null,headers);
        assertEquals(200,response.statusCode(),response::body);
        var wallet=data(response);
        assertEquals(8000,wallet.path("available").asLong());
        assertEquals(0,wallet.path("pending").asLong());
        assertEquals(0,wallet.path("virtualPending").asLong());
        assertEquals(0,wallet.path("holdHours").asLong(-1));
        assertEquals(409,assertThrows(ApiException.class,()->withdrawal(member,100,unique())).status);
        bind(member);
        assertEquals("pending",walletDb.withdrawal(withdrawal(member,100,unique())).status);
    }
    @Test void walletCreditsRealAndSimulationSeparatelyAndNeverBackfillsLegacy() throws Exception {
        var demo=completedWallet(false,10000);var summary=wallets.summary(demo.member.actor);
        assertEquals(8000L,summary.get("simulation"));assertEquals(0L,summary.get("total"));assertEquals(0L,summary.get("balance"));
        assertEquals("simulation",memberSettlement(demo.member.actor).get("fundMode"));
        clock.advance(86400001);assertEquals(0,available(demo.member));bind(demo.member);
        assertEquals(409,assertThrows(ApiException.class,()->withdrawal(demo.member,100,unique())).status);
        var real=completedWallet(true,10000);
        var result=request("GET","/v1/wallet",null,Map.of("Cookie","norman-user-session="+real.member.token,"X-Session-Audience","user"));
        assertEquals(200,result.statusCode());
        var credited=data(result);
        assertEquals(8000L,credited.path("balance").asLong());assertEquals(0,credited.path("pending").asLong());assertEquals(8000L,credited.path("available").asLong());
        assertEquals("real",memberSettlement(real.member.actor).get("fundMode"));
        var withoutProfile=new Actor(real.member.actor.id(),real.member.actor.name(),"user",null,"","user",false);
        var empty=ledger.wallet(withoutProfile);
        assertEquals(0L,empty.get("total"));assertEquals(List.of(),empty.get("settlements"));
        assertEquals(8000L,wallets.summary(real.member.actor).get("balance"));
        String income=ledgerDb.income(real.order.id,real.member.actor.playerId()).id;jdbc.update("DELETE FROM wallet_entry WHERE reference_id=?",income);jdbc.update("DELETE FROM wallet_income WHERE income_id=?",income);
        new TransactionTemplate(transactions).executeWithoutResult(t->ledger.credit(orderDb.lock(real.order.id)));assertEquals(0,available(real.member));assertNull(walletDb.income(income));
        assertFalse(memberSettlement(real.member.actor).containsKey("fundMode"));
    }
    @Test void bankBindingIsEncryptedReauthenticatedAndNotShownToOtherUsers()throws Exception{
        var f=completedWallet(true,10000);String pid=f.member.actor.playerId();assertFalse(cn.normanclub.wallet.WalletService.bankNumber("0".repeat(16)));assertFalse(cn.normanclub.wallet.WalletService.bankNumber("4111111111111112"));
        org.mockito.Mockito.when(bankVerification.enabled()).thenReturn(true);
        assertEquals(403,assertThrows(ApiException.class,()->wallets.saveVerifiedBank(f.member.actor,map("holder","测试身份","bankName","测试银行","bankNumber","4111111111111111","password","wrong","consent",true))).status);assertNull(walletDb.bank(pid));
        assertThrows(ApiException.class,()->wallets.saveVerifiedBank(f.member.actor,map("holder","其他姓名","bankName","测试银行","bankNumber","4111111111111111","password",PASSWORD,"consent",true)));bind(f.member);
        assertNotEquals("4111111111111111",walletDb.bank(pid).numberCipher);assertEquals("4111111111111111",crypto.decrypt(walletDb.bank(pid).numberCipher));String serialized=json.writeValueAsString(wallets.summary(f.member.actor));assertFalse(serialized.contains("4111111111111111"));assertFalse(serialized.contains("测试身份"));
        assertEquals(403,assertThrows(ApiException.class,()->wallets.summary(f.buyer.actor)).status);assertEquals(401,request("GET","/v1/wallet",null,Map.of()).statusCode());assertEquals(403,request("GET","/v1/admin/withdrawals",null,bearer(f.buyer)).statusCode());
    }
    @Test void nativeBankEndpointsRequireAuthenticationAndFailClosedWhenDisabled() throws Exception {
        var member = user();
        String status = "/v1/wallet/bank/verification";
        assertEquals(401,request("GET",status,null,Map.of()).statusCode());
        var result = request("GET",status,null,bearer(member));
        assertEquals(200,result.statusCode());
        assertTrue(data(result).path("enabled").isBoolean());
        assertFalse(data(result).path("enabled").asBoolean());
        assertEquals(409,request("POST","/v1/wallet/bank",Map.of(),bearer(member)).statusCode());
        assertEquals(503,request("POST","/v1/wallet/bank/verified",Map.of(),bearer(member)).statusCode());
    }
    @Test void webBankVerificationRequiresTrustedOriginCsrfAndFreshConsent() throws Exception {
        var member=qualified("escort");
        var login=auth.passwordLogin(member.phone(),PASSWORD,"192.0.2.41",false);
        var headers=new HashMap<>(Map.of("Cookie","norman-user-session="+login.token(),
            "X-Session-Audience","user","X-Client-Type","h5","Origin","http://127.0.0.1:4180"));
        String verified="/v1/wallet/bank/verified";
        var form=map("holder","测试身份","bankName","测试银行","bankNumber","4111111111111111","password",PASSWORD,"consent",true);
        var off=request("GET","/v1/wallet/bank/verification",null,headers);
        assertEquals(200,off.statusCode());
        assertFalse(data(off).get("enabled").asBoolean());
        org.mockito.Mockito.when(bankVerification.enabled()).thenReturn(true);
        assertEquals(403,request("POST",verified,form,headers).statusCode());
        headers.put("X-CSRF-Token",login.csrf());
        headers.put("Origin","https://other.example");
        assertEquals(403,request("POST",verified,form,headers).statusCode());
        headers.put("Origin","http://127.0.0.1:4180");
        assertEquals(409,request("POST","/v1/wallet/bank",form,headers).statusCode());
        form.put("consent",false);
        assertEquals(400,request("POST",verified,form,headers).statusCode());
        assertNull(walletDb.bank(member.actor().playerId()));
        org.mockito.Mockito.verify(bankVerification,org.mockito.Mockito.never())
            .verify(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString());
        form.put("consent",true);
        var response=request("POST",verified,form,headers);
        assertEquals(200,response.statusCode());
        assertEquals("verified",data(response).get("verification").asText());
        assertFalse(response.body().contains("4111111111111111"));
        assertEquals(409,request("POST","/v1/wallet/bank",form,headers).statusCode());
        assertEquals("verified",data(request("GET","/v1/wallet",null,bearer(member))).get("bank").get("verification").asText());
    }
    @Test void walletRequiresCurrentQualificationButKeepsOutstandingEarnedFundsAccessible() throws Exception {
        var unqualified=user();
        assertEquals(403,request("GET","/v1/wallet",null,bearer(unqualified)).statusCode());
        org.mockito.Mockito.when(bankVerification.enabled()).thenReturn(true);
        var bank=map("holder","测试身份","bankName","测试银行","bankNumber","4111111111111111","password",PASSWORD,"consent",true);
        assertEquals(403,request("POST","/v1/wallet/bank/verified",bank,bearer(unqualified)).statusCode());
        var fixture=completedWallet(true,10000);
        catalog.updateProfile(operator,fixture.member.actor.playerId(),map("approved",false));
        assertEquals(8000L,wallets.summary(fixture.member.actor).get("total"));
    }
    @Test void adminMemberDetailsAreLazyPrivateAndOldAuditOutputsAreEmpty()throws Exception{
        User target=qualified("escort");
        bind(target);
        String id=target.actor.id(),profile="/v1/admin/users/"+id+"/details",contact="Fixture_Wechat";
        var adminLogin=request("POST","/v1/auth/staff/login",map("username",staffAccount("admin"),"password",PASSWORD),Map.of());
        var financeLogin=request("POST","/v1/auth/staff/login",map("username",staffAccount("finance"),"password",PASSWORD),Map.of());
        var adminHeaders=cookieHeaders(adminLogin,true);
        assertEquals(401,request("GET",profile,null,Map.of()).statusCode());
        assertEquals(403,request("GET",profile,null,bearer(target)).statusCode());
        assertEquals(403,request("GET",profile,null,cookieHeaders(financeLogin,true)).statusCode());
        var unbound=data(request("GET",profile,null,adminHeaders));
        assertFalse(unbound.path("wechatBound").asBoolean());
        assertTrue(unbound.path("contactWechat").isNull());
        String bindingId=unique();
        jdbc.update("INSERT INTO login_identity(id,user_id,provider,app_id,subject_hash,subject_cipher,masked_value,created_at) VALUES(?,?,'wechat-mini','wx0000000000000001',?,?,'',1)",
            bindingId,id,crypto.digest("fixture-binding:"+id),crypto.encrypt("fixture-openid-not-contact"));
        var missingContact=data(request("GET",profile,null,adminHeaders));
        assertTrue(missingContact.path("wechatBound").asBoolean());
        assertTrue(missingContact.path("contactWechat").isNull());
        assertTrue(missingContact.path("wechatNickname").isMissingNode()||missingContact.path("wechatNickname").isNull());
        jdbc.update("UPDATE login_identity SET contact_wechat_cipher=?,wechat_nickname_cipher=? WHERE id=?",crypto.encrypt(contact),crypto.encrypt("测试昵称"),bindingId);
        var list=request("GET","/v1/admin/users",null,adminHeaders);
        assertFalse(list.body().contains(target.phone));assertFalse(list.body().contains(contact));
        var details=request("GET",profile,null,adminHeaders);
        assertEquals(200,details.statusCode());
        assertTrue(details.headers().firstValue("cache-control").orElse("").contains("no-store"));
        var found=data(details);
        assertEquals(target.phone,found.path("phone").asText());
        assertTrue(found.path("wechatBound").asBoolean());
        assertEquals(contact,found.path("contactWechat").asText());
        assertEquals("测试昵称",found.path("wechatNickname").asText());
        assertEquals("测试银行",found.path("bank").path("bankName").asText());
        assertEquals("1111",found.path("bank").path("lastFour").asText());
        assertEquals("verified",found.path("bank").path("verification").asText());
        assertFalse(details.body().contains("4111111111111111"));assertFalse(details.body().contains("fixture-openid-not-contact"));
        assertEquals(3,jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE target=? AND action='查看成员详情'",Integer.class,id));
        assertEquals(0,data(request("GET","/v1/admin/audit",null,adminHeaders)).size());
        assertEquals(0,data(request("GET","/v1/admin/dashboard",null,adminHeaders)).path("activity").size());
    }
    @Test void withdrawalIsAtomicIdempotentAndRejectRestoresExactlyOnce(){
        var f=completedWallet(true,10000);bind(f.member);String key=unique(),id=withdrawal(f.member,5000,key);assertEquals(id,withdrawal(f.member,5000,key));assertEquals(3000,available(f.member));assertEquals(5000L,wallets.summary(f.member.actor).get("frozen"));
        assertEquals(3000L,wallets.summary(f.member.actor).get("balance"));
        assertEquals(409,assertThrows(ApiException.class,()->withdrawal(f.member,6000,key)).status);assertEquals(409,assertThrows(ApiException.class,()->bind(f.member)).status);assertEquals(409,assertThrows(ApiException.class,()->wallets.cancel(f.member.actor,id)).status);
        wallets.action(finance(),id,"reject",Map.of());assertEquals(8000,available(f.member));assertEquals("rejected",wallets.action(finance(),id,"reject",Map.of()).get("status"));assertEquals(8000,available(f.member));assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM wallet_entry WHERE reference_id=?",Integer.class,id));
    }
    @Test void financeOverviewUsesCompletedVerifiedOrdersAndSeparatesMemberFunds()throws Exception{
        String path="/v1/admin/wallet/overview";
        String financeUsername=staffAccount("finance");
        var financeLogin=request("POST","/v1/auth/staff/login",map("username",financeUsername,"password",PASSWORD),Map.of());
        var serviceLogin=request("POST","/v1/auth/staff/login",map("username",staffAccount("customer_service"),"password",PASSWORD),Map.of());
        var financeHeaders=cookieHeaders(financeLogin,true);
        assertEquals(401,request("GET",path,null,Map.of()).statusCode());
        assertEquals(403,request("GET",path,null,bearer(user())).statusCode());
        assertEquals(403,request("GET",path,null,cookieHeaders(serviceLogin,true)).statusCode());
        assertEquals(400,request("GET",path+"?page=0",null,financeHeaders).statusCode());
        assertEquals(400,request("GET",path+"?page=invalid",null,financeHeaders).statusCode());
        var beforeResponse=request("GET",path,null,financeHeaders);
        assertEquals(200,beforeResponse.statusCode());
        var before=data(beforeResponse);

        var cash=completedWallet(true,10000);
        bind(cash.member);
        var fin=finance();
        String paidWithdrawal=withdrawal(cash.member,1200,unique());
        wallets.action(fin,paidWithdrawal,"paid",Map.of());
        withdrawal(cash.member,2000,unique());
        catalog.updateProfile(operator,cash.member.actor.playerId(),map("approved",false));
        jdbc.update("""
            INSERT INTO payment_attempt(id,order_id,user_id,channel,request_key,amount,currency,status,transaction_id,merchant_id,created_at,updated_at)
            SELECT ?,order_id,user_id,'wechat_native',?,amount,currency,'duplicate_paid',?,merchant_id,created_at,updated_at
            FROM payment_attempt WHERE id=?
            """,unique(),unique(),unique(),cash.payment.id);

        var partial=completedWallet(true,3500);
        orders.act(partial.buyer.actor,partial.order.id,"refund",map("amount",500,"reason","报酬核算部分退款"));
        orders.act(operator,partial.order.id,"review-refund",map("approve",true,"note","部分退款审核通过"));
        // Use the local payment fixture for the confirmed refund, then restore the canonical channel.
        jdbc.update("UPDATE payment_attempt SET channel='test' WHERE id=?",partial.payment.id);
        assertTrue(payments.processRefund(orderDb.order(partial.order.id).refundId));
        jdbc.update("UPDATE payment_attempt SET channel='wechat' WHERE id=?",partial.payment.id);

        enableVirtualReconciliationFixture();
        var virtual=qualified("escort");
        completedVirtualSettlementOrder(user(),List.of(virtual),500);
        completedWallet(false,9000);

        var freshLogin=request("POST","/v1/auth/staff/login",map("username",financeUsername,"password",PASSWORD),Map.of());
        var freshHeaders=cookieHeaders(freshLogin,true);
        var result=request("GET",path+"?page=1",null,freshHeaders);
        assertEquals(200,result.statusCode());
        assertTrue(result.headers().firstValue("cache-control").orElse("").contains("no-store"));
        var overview=data(result);
        var platform=overview.path("platform");
        assertEquals(13500,platform.path("orderNet").asLong()-before.path("platform").path("orderNet").asLong());
        assertEquals(10800,platform.path("memberCost").asLong()-before.path("platform").path("memberCost").asLong());
        assertEquals(2700,platform.path("profit").asLong()-before.path("platform").path("profit").asLong());
        var memberFunds=overview.path("members");
        var previousFunds=before.path("members");
        assertEquals(7600,memberFunds.path("balance").asLong()-previousFunds.path("balance").asLong());
        assertEquals(2000,memberFunds.path("withdrawing").asLong()-previousFunds.path("withdrawing").asLong());
        assertEquals(1200,memberFunds.path("withdrawn").asLong()-previousFunds.path("withdrawn").asLong());
        assertEquals(3,memberFunds.path("totalCount").asLong()-previousFunds.path("totalCount").asLong());
        assertEquals(1,memberFunds.path("page").asInt());
        assertEquals(20,memberFunds.path("pageSize").asInt());
        Map<String,JsonNode> rows=new HashMap<>();
        int pages=(memberFunds.path("totalCount").asInt()+19)/20;
        for(int page=1;page<=pages;page++){
            var pageFunds=page==1?memberFunds:data(request("GET",path+"?page="+page,null,freshHeaders)).path("members");
            assertEquals(memberFunds.path("balance"),pageFunds.path("balance"));
            for(var row:pageFunds.path("items"))assertNull(rows.put(row.path("playerId").asText(),row));
        }
        var cashRow=rows.get(cash.member.actor.playerId());
        assertEquals(4800,cashRow.path("balance").asLong());
        assertEquals(2000,cashRow.path("withdrawing").asLong());
        assertEquals(1200,cashRow.path("withdrawn").asLong());
        assertEquals(400,rows.get(virtual.actor.playerId()).path("balance").asLong());
        assertFalse(result.body().contains("4111111111111111"));
        assertTrue(data(request("GET",path+"?page="+(pages+1),null,freshHeaders)).path("members").path("items").isEmpty());
        var historicalIds=new ArrayList<String>();
        for(int index=0;index<20;index++){
            String id="past-"+unique();
            jdbc.update("INSERT INTO wallet_income(income_id,order_id,player_id,fund_mode,amount,release_at) VALUES(?,?,?,'real',1,0)",
                unique(),cash.order.id,id);
            historicalIds.add(id);
        }
        var secondPage=data(request("GET",path+"?page=2",null,freshHeaders)).path("members");
        assertEquals(2,secondPage.path("page").asInt());
        assertEquals(memberFunds.path("balance").asLong()+20,secondPage.path("balance").asLong());
        assertEquals(memberFunds.path("totalCount").asLong()+20,secondPage.path("totalCount").asLong());
        assertFalse(secondPage.path("items").isEmpty());
        for(String id:historicalIds)jdbc.update("DELETE FROM wallet_income WHERE player_id=?",id);
    }
    @Test void concurrentWithdrawalsCannotOverspendOneIncome()throws Exception{
        var f=completedWallet(true,10000);bind(f.member);var gate=new CountDownLatch(1);try(var executor=Executors.newFixedThreadPool(2)){var work=new ArrayList<Future<Integer>>();for(int n=0;n<2;n++)work.add(executor.submit(()->{gate.await();try{withdrawal(f.member,5000,unique());return 200;}catch(ApiException e){return e.status;}}));gate.countDown();var result=new ArrayList<Integer>();for(var future:work)result.add(future.get(20,TimeUnit.SECONDS));Collections.sort(result);assertEquals(List.of(200,409),result);}assertEquals(3000,available(f.member));assertEquals(5000L,wallets.summary(f.member.actor).get("frozen"));
    }
    @Test void simplifiedThreeStateWithdrawalAllowsDirectPaidAndRejectWithoutPasswordOrNote(){
        var f=completedWallet(true,10000);bind(f.member);String id=withdrawal(f.member,4000,unique());Actor fin=finance();
        assertEquals("4111111111111111",wallets.details(fin,id,Map.of()).get("bankNumber"));
        assertEquals(404,assertThrows(ApiException.class,()->wallets.action(fin,id,"approve",Map.of())).status);
        assertEquals(404,assertThrows(ApiException.class,()->wallets.action(fin,id,"start",Map.of())).status);
        assertEquals(404,assertThrows(ApiException.class,()->wallets.action(fin,id,"not-paid",Map.of())).status);
        wallets.action(fin,id,"paid",Map.of());wallets.action(fin,id,"paid",Map.of());
        assertEquals("paid",walletDb.withdrawal(id).status);
        assertEquals(4000L,wallets.summary(f.member.actor).get("settled"));assertEquals(4000,available(f.member));assertEquals("credited",ledgerDb.income(f.order.id,f.member.actor.playerId()).status);
        assertEquals(409,assertThrows(ApiException.class,()->wallets.action(fin,id,"reject",Map.of())).status);
        clock.advance(300001);String second=withdrawal(f.member,4000,unique());
        wallets.action(fin,second,"reject",Map.of());assertEquals("rejected",walletDb.withdrawal(second).status);
        assertEquals(4000,available(f.member));
        assertEquals(409,assertThrows(ApiException.class,()->wallets.action(fin,second,"paid",Map.of())).status);
    }
    @Test void completedRefundFreezesIncomeAndCannotRaceAnAllocatedWithdrawal(){
        var f=completedWallet(true,10000);bind(f.member);String id=withdrawal(f.member,1000,unique());
        assertEquals(409,assertThrows(ApiException.class,()->orders.act(f.buyer.actor,f.order.id,"refund",map("amount",1000,"reason","核实部分服务退款"))).status);wallets.action(finance(),id,"reject",Map.of());
        orders.act(f.buyer.actor,f.order.id,"refund",map("amount",1000,"reason","核实部分服务退款"));assertEquals(0,available(f.member));assertThrows(ApiException.class,()->withdrawal(f.member,100,unique()));
        assertEquals(8000L,wallets.summary(f.member.actor).get("pending"));assertEquals(8000L,wallets.summary(f.member.actor).get("balance"));
        orders.act(operator,f.order.id,"review-refund",map("approve",false,"note","核实服务无需退款"));assertEquals(8000,available(f.member));
        orders.act(f.buyer.actor,f.order.id,"refund",map("amount",1000,"reason","再次核实后部分退款"));orders.act(operator,f.order.id,"review-refund",map("approve",true,"note","核实部分退款通过"));
        // Only the isolated gateway fixture processes this test refund.
        jdbc.update("UPDATE payment_attempt SET channel='test' WHERE id=?",f.payment.id);assertTrue(payments.processRefund(orderDb.order(f.order.id).refundId));assertEquals(7200,available(f.member));assertEquals(7200,ledgerDb.income(f.order.id,f.member.actor.playerId()).amount);
        assertEquals(7200L,wallets.summary(f.member.actor).get("balance"));
    }

    private Order completedVirtualSettlementOrder(User buyer,List<User> members,int amount){
        return completedVirtualSettlementOrder(buyer,members,amount,Duration.ZERO);
    }

    private Order completedVirtualSettlementOrder(User buyer,List<User> members,int amount,Duration confirmationDelay){
        Order order=create(buyer,"escort",amount);
        Payment payment=insertVirtualAttempt(order,"unknown");
        jdbc.update("INSERT INTO wechat_virtual_payment_context(payment_id,app_id,offer_id,openid_cipher) VALUES(?,?,?,?)",
            payment.id,"wx0000000000000001","virtual-offer-fixture",crypto.encrypt("virtual-reconciliation-test-openid"));
        payments.acceptVerified(virtualAuthorization(payment));
        var lead=members.getFirst().actor;
        orders.act(lead,order.id,"accept",Map.of());
        for(User assistant:members.subList(1,members.size()))orders.act(lead,order.id,"add-assistant",map("playerId",assistant.actor.playerId()));
        orders.act(lead,order.id,"start",Map.of());
        orders.act(lead,order.id,"finish",map("taskCompleted",true));
        clock.advance(confirmationDelay.toMillis());
        orders.act(buyer.actor,order.id,"confirm",Map.of());
        return orderDb.order(order.id);
    }

    private void enableVirtualReconciliationFixture(){
        org.mockito.Mockito.doReturn(true).when(virtualGateway).configured();
        org.mockito.Mockito.doReturn("virtual-offer-fixture").when(virtualGateway).merchantId();
        org.mockito.Mockito.when(settlementVerifier.enabled()).thenReturn(true);
        org.mockito.Mockito.when(settlementVerifier.payerScope(org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString())).thenAnswer(call->
                settlementScope(crypto.decrypt(call.getArgument(2))));
        org.mockito.Mockito.when(settlementVerifier.verify(org.mockito.ArgumentMatchers.any())).thenReturn(Optional.empty());
    }

    private String settlementScope(String openid){
        return crypto.digest("xpay-settlement:wx0000000000000001:virtual-offer-fixture:"+openid);
    }

    private String standaloneCash(Order order,int coins,String openid,String providerRef){
        String id="W"+unique().substring(1);
        jdbc.update("INSERT INTO wechat_coin_wallet_recharge(id,user_id,request_hash,app_id,offer_id,openid_cipher,coins,status,channel_order_id,created_at) VALUES(?,?,?,?,?,?,?,?,?,?)",
            id,order.bossId,crypto.digest(id),"wx0000000000000001","virtual-offer-fixture",crypto.encrypt(openid),coins,"paid",providerRef,order.paidAt-1000);
        return id;
    }

    private String tiedCash(Order order,int amount,String providerRef){
        String id="C"+unique().substring(1);
        jdbc.update("INSERT INTO wechat_virtual_recharge(id,payment_id,amount,target_coins,status,channel_order_id,created_at) VALUES(?,?,?,?,?,?,?)",
            id,order.paymentId,amount,amount/100,"credited",providerRef,order.paidAt-1000);
        return id;
    }

    private void verifySettledCash(String source,String reference,long net,long paidAt){
        org.mockito.Mockito.when(settlementVerifier.verify(org.mockito.ArgumentMatchers.argThat(
            (WechatVirtualSettlementVerifier.Charge item)->item!=null&&item.id().equals(source)))).thenAnswer(call->{
                assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
                return Optional.of(new WechatVirtualSettlementVerifier.Receipt(reference,source,"wx0000000000000001",
                    "virtual-offer-fixture",settlementScope("virtual-reconciliation-test-openid"),net,paidAt,clock.millis()));
            });
    }

    @Test void automaticVirtualReconciliationReleasesOnlyFullyBackedEarnedShares() throws Exception{
        enableVirtualReconciliationFixture();
        User buyer=user(),lead=qualified("escort"),assistant=qualified("escort");
        Order order=completedVirtualSettlementOrder(buyer,List.of(lead,assistant),10000);
        String base="/v1/admin/wallet/virtual-settlement";
        var login=request("POST","/v1/auth/staff/login",map("username",staffAccount("finance"),"password",PASSWORD),Map.of());
        var headers=cookieHeaders(login,true);
        assertEquals(401,request("GET",base,null,Map.of()).statusCode());
        assertEquals(403,request("GET",base,null,bearer(lead)).statusCode());
        assertFalse(wallets.reconcileVirtualIncome(order.id));
        org.mockito.Mockito.verify(settlementVerifier,org.mockito.Mockito.never()).verify(org.mockito.ArgumentMatchers.any());
        var listed=data(request("GET",base,null,headers));
        assertEquals(72,listed.path("holdHours").asInt());
        assertTrue(listed.path("pendingOrders").toString().contains(order.id));

        String firstProof="first_"+unique(),secondProof="second_"+unique(),foreignProof="foreign_"+unique();
        String first=tiedCash(order,5000,firstProof);
        String second=standaloneCash(order,40,"virtual-reconciliation-test-openid",secondProof);
        String foreign=standaloneCash(order,100,"another-wechat-identity",foreignProof);
        verifySettledCash(first,firstProof,4600,order.paidAt);
        verifySettledCash(foreign,foreignProof,10000,order.paidAt);
        assertFalse(wallets.reconcileVirtualIncome(order.id));
        assertNull(walletDb.virtualReceiptBySource(foreign));
        assertEquals(0,walletDb.virtualReceiptBySource(first).allocated);
        assertEquals(4000L,wallets.summary(lead.actor).get("virtualPending"));
        verifySettledCash(second,secondProof,3500,order.paidAt+1000);
        assertFalse(wallets.reconcileVirtualIncome(order.id));
        verifySettledCash(second,secondProof,3500,order.paidAt);
        assertTrue(wallets.reconcileVirtualIncome(order.id));
        assertTrue(wallets.reconcileVirtualIncome(order.id));

        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM wechat_virtual_settlement_allocation WHERE order_id=?",Integer.class,order.id));
        assertEquals(8000,walletDb.virtualReceiptBySource(first).allocated+walletDb.virtualReceiptBySource(second).allocated);
        assertFalse(data(request("GET",base,null,headers)).path("pendingOrders").toString().contains(order.id));
        for(User member:List.of(lead,assistant)){
            var summary=wallets.summary(member.actor);
            assertEquals(0L,summary.get("virtualPending"));assertEquals(4000L,summary.get("pending"));
            assertEquals(4000L,summary.get("balance"));assertEquals(0L,summary.get("available"));
            var entry=ledgerDb.income(order.id,member.actor.playerId());
            assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM wallet_entry WHERE kind='credit' AND reference_id=?",Integer.class,entry.id));
            assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM wallet_entry WHERE kind='virtual_release' AND reference_id=?",Integer.class,entry.id));
        }
        clock.advance(Duration.ofDays(1).toMillis());
        assertEquals(0,available(lead));assertEquals(0,available(assistant));
        clock.advance(Duration.ofDays(2).toMillis()-1);
        assertEquals(0,available(lead));assertEquals(0,available(assistant));
        bind(lead);
        assertEquals(409,assertThrows(ApiException.class,()->withdrawal(lead,4000,unique())).status);
        clock.advance(1);
        assertEquals(4000,available(lead));assertEquals(4000,available(assistant));
    }

    @Test void virtualPayoutSimulationCompletesAutomaticallyAfterConfirmedSettlementAndTPlusThree() throws Exception {
        enableVirtualReconciliationFixture();
        User member=qualified("escort");
        Order order=completedVirtualSettlementOrder(user(),List.of(member),500,Duration.ofMinutes(15));
        bind(member);
        long withdrawableAt=order.finishedAt+Duration.ofDays(3).toMillis();
        assertTrue(order.finishedAt>order.paidAt);
        assertEquals(withdrawableAt,walletDb.orderIncome(order.id).getFirst().releaseAt);

        var memberHeaders=new HashMap<>(bearer(member));
        memberHeaders.put("Idempotency-Key",unique());
        var amount=map("amount",400,"password",PASSWORD);
        String walletPath="/v1/wallet",withdrawalPath=walletPath+"/withdrawals";
        String proof="fixture-recharge-"+unique();
        String recharge=standaloneCash(order,5,"virtual-reconciliation-test-openid",proof);
        assertFalse(wallets.reconcileVirtualIncome(order.id));
        clock.advance(withdrawableAt-clock.millis()-1);
        var beforeDeadline=request("POST",withdrawalPath,amount,memberHeaders);
        assertEquals(409,beforeDeadline.statusCode(),beforeDeadline::body);

        clock.advance(1);
        assertEquals(withdrawableAt,clock.millis());
        assertFalse(wallets.reconcileVirtualIncome(order.id));
        var waitingForWechat=request("GET",walletPath,null,memberHeaders);
        assertEquals(200,waitingForWechat.statusCode(),waitingForWechat::body);
        assertEquals(3,data(waitingForWechat).path("virtualHoldDays").asInt());
        assertEquals(400,data(waitingForWechat).path("virtualPending").asLong());
        assertEquals(0,data(waitingForWechat).path("available").asLong());
        var withoutProof=request("POST",withdrawalPath,amount,memberHeaders);
        assertEquals(409,withoutProof.statusCode(),withoutProof::body);
        assertTrue(walletDb.withdrawals(member.actor.playerId()).isEmpty());

        verifySettledCash(recharge,proof,450,order.paidAt-1000);
        assertTrue(wallets.reconcileVirtualIncome(order.id));
        assertEquals(400,walletDb.virtualReceiptBySource(recharge).allocated);
        assertEquals(400,available(member));
        var submitted=request("POST",withdrawalPath,amount,memberHeaders);
        assertEquals(200,submitted.statusCode(),submitted::body);
        var withdrawal=data(submitted);
        assertEquals("pending",withdrawal.path("status").asText());
        assertEquals(400,withdrawal.path("amount").asLong());
        String id=withdrawal.path("id").asText();
        assertFalse(id.isBlank());
        assertEquals(400L,wallets.summary(member.actor).get("frozen"));

        var financeLogin=request("POST","/v1/auth/staff/login",map("username",staffAccount("finance"),"password",PASSWORD),Map.of());
        assertEquals(200,financeLogin.statusCode(),financeLogin::body);
        var financeHeaders=cookieHeaders(financeLogin,true);
        String payoutPath="/v1/admin/withdrawals/"+id;
        for(int attempt=0;attempt<2;attempt++){
            var recorded=request("POST",payoutPath+"/paid",Map.of(),financeHeaders);
            assertEquals(200,recorded.statusCode(),recorded::body);
            assertEquals("paid",data(recorded).path("status").asText());
        }

        var replay=request("POST",withdrawalPath,amount,memberHeaders);
        assertEquals(200,replay.statusCode(),replay::body);
        assertEquals(id,data(replay).path("id").asText());
        assertEquals("paid",data(replay).path("status").asText());
        var finalWallet=request("GET",walletPath,null,memberHeaders);
        assertEquals(200,finalWallet.statusCode(),finalWallet::body);
        var summary=data(finalWallet);
        assertEquals(0,summary.path("available").asLong());
        assertEquals(0,summary.path("frozen").asLong());
        assertEquals(400,summary.path("settled").asLong());
        assertEquals(1,walletDb.withdrawals(member.actor.playerId()).size());
        assertEquals(List.of("freeze","paid"),jdbc.queryForList(
            "SELECT kind FROM wallet_entry WHERE reference_id=? ORDER BY kind",String.class,id));
    }

    @Test void concurrentVirtualReconciliationCannotAllocateTheSameReceiptMoneyTwice() throws Exception{
        enableVirtualReconciliationFixture();
        User buyer=user(),first=qualified("escort"),second=qualified("escort");
        Order a=completedVirtualSettlementOrder(buyer,List.of(first),10000),b=completedVirtualSettlementOrder(buyer,List.of(second),10000);
        String reference="verified_"+unique();
        String source=standaloneCash(a,100,"virtual-reconciliation-test-openid",reference);
        verifySettledCash(source,reference,9000,a.paidAt);
        var gate=new CountDownLatch(1);
        try(var workers=Executors.newFixedThreadPool(2)){
            Callable<Boolean> one=()->{gate.await();return wallets.reconcileVirtualIncome(a.id);};
            Callable<Boolean> two=()->{gate.await();return wallets.reconcileVirtualIncome(b.id);};
            var x=workers.submit(one);var y=workers.submit(two);gate.countDown();
            assertNotEquals(x.get(15,TimeUnit.SECONDS),y.get(15,TimeUnit.SECONDS));
        }
        var receipt=walletDb.virtualReceiptBySource(source);
        assertEquals(8000,receipt.allocated);
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM wechat_virtual_settlement_allocation WHERE receipt_id=?",Integer.class,receipt.id));
    }

    @Test void historicalCashRequiresFreshNetProofAndCannotBypassKnownLocalRefunds(){
        enableVirtualReconciliationFixture();
        User buyer=user(),member=qualified("escort");
        Order order=completedVirtualSettlementOrder(buyer,List.of(member),500);
        String source="C"+unique().substring(1),reference="historic_"+unique();
        String refunded=standaloneCash(order,10,"virtual-reconciliation-test-openid","refunded_"+unique());
        jdbc.update("UPDATE wechat_coin_wallet_recharge SET status='refunded' WHERE id=?",refunded);
        org.mockito.Mockito.when(settlementHistory.find(org.mockito.ArgumentMatchers.eq("wx0000000000000001"),
            org.mockito.ArgumentMatchers.eq("virtual-offer-fixture"),org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.eq(order.paidAt))).thenReturn(List.of(source,refunded));
        org.mockito.Mockito.when(settlementVerifier.verifyHistorical(org.mockito.ArgumentMatchers.eq(source),
            org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString()))
            .thenReturn(Optional.empty());
        assertFalse(wallets.reconcileVirtualIncome(order.id));assertNull(walletDb.virtualReceiptBySource(source));
        org.mockito.Mockito.verify(settlementVerifier,org.mockito.Mockito.never()).verifyHistorical(
            org.mockito.ArgumentMatchers.eq(refunded),org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString());

        long cashPaidAt=order.paidAt-1000;
        String payerScope=settlementScope("virtual-reconciliation-test-openid");
        var previous=new cn.normanclub.wallet.WalletMapper.SettlementReceipt();
        previous.id=unique();previous.sourceId=source;previous.reference=reference.toUpperCase(Locale.ROOT);
        previous.appId="wx0000000000000001";previous.offerId="virtual-offer-fixture";previous.payerScope=payerScope;
        previous.amount=500;previous.paidAt=cashPaidAt;previous.settledAt=order.paidAt;
        previous.recordedAt=clock.millis();previous.recordedBy="SYSTEM";
        walletDb.insertVirtualReceipt(previous);
        org.mockito.Mockito.when(settlementVerifier.verifyHistorical(org.mockito.ArgumentMatchers.eq(source),
            org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString()))
            .thenReturn(Optional.of(new WechatVirtualSettlementVerifier.Receipt(reference,source,previous.appId,previous.offerId,
                payerScope,399,cashPaidAt,previous.settledAt)));
        assertFalse(wallets.reconcileVirtualIncome(order.id));assertEquals(0,walletDb.virtualReceiptBySource(source).allocated);
        org.mockito.Mockito.when(settlementVerifier.verifyHistorical(org.mockito.ArgumentMatchers.eq(source),
            org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString()))
            .thenReturn(Optional.of(new WechatVirtualSettlementVerifier.Receipt(reference,source,previous.appId,previous.offerId,
                payerScope,450,cashPaidAt,previous.settledAt)));
        assertTrue(wallets.reconcileVirtualIncome(order.id));assertEquals(400,walletDb.virtualReceiptBySource(source).allocated);
        assertEquals(400L,wallets.summary(member.actor).get("balance"));assertEquals(0,available(member));
    }

    @Test void unavailableWeChatQueryKeepsReconcilingWithoutMarkingPaymentFailed() {
        var payment = org.mockito.Mockito.mock(PaymentService.class);
        var attempt = new Payment();
        attempt.id = unique();
        org.mockito.Mockito.when(payment.payment(attempt.id)).thenReturn(attempt);
        org.mockito.Mockito.when(payment.configuredFor(attempt)).thenReturn(true);
        org.mockito.Mockito.when(payment.query(attempt.id)).thenThrow(new ApiException(503,"待确认"));
        var task = new Task();
        task.id=unique(); task.type="PAYMENT_QUERY"; task.aggregateId=attempt.id; task.runAt=clock.millis(); task.attempts=12;
        taskDb.enqueue(task);
        new TaskRunner(tasks,orders,orderDb,payment,config,clock,authDb,org.mockito.Mockito.mock(SecurityMapper.class)).execute(task);
        assertEquals("pending",jdbc.queryForObject("SELECT state FROM background_task WHERE id=?",String.class,task.id));
        assertEquals(clock.millis()+3_600_000,jdbc.queryForObject("SELECT run_at FROM background_task WHERE id=?",Long.class,task.id));
    }

    @Test void normalRefundProcessingDoesNotExhaustNetworkFailureRetries(){
        var payment=org.mockito.Mockito.mock(PaymentService.class);var refund=new Refund();refund.id=unique();refund.paymentId=unique();
        org.mockito.Mockito.when(payment.refund(refund.id)).thenReturn(refund);org.mockito.Mockito.when(payment.configuredFor(org.mockito.ArgumentMatchers.any())).thenReturn(true);org.mockito.Mockito.when(payment.processRefund(refund.id)).thenReturn(false);
        Task task=new Task();task.id=unique();task.type="REFUND";task.aggregateId=refund.id;task.runAt=clock.millis();taskDb.enqueue(task);task.attempts=8;
        new TaskRunner(tasks,orders,orderDb,payment,config,clock,authDb,org.mockito.Mockito.mock(SecurityMapper.class)).execute(task);
        assertEquals("pending",jdbc.queryForObject("SELECT state FROM background_task WHERE id=?",String.class,task.id));assertEquals(0,jdbc.queryForObject("SELECT attempts FROM background_task WHERE id=?",Integer.class,task.id));
    }

}
