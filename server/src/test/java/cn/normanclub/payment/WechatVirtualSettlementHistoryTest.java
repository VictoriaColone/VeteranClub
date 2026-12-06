package cn.normanclub.payment;

import cn.normanclub.common.ApiException;
import cn.normanclub.config.ClubConfig;
import cn.normanclub.security.Crypto;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.Flow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WechatVirtualSettlementHistoryTest {
    private static final String APP="wx1234567890abcdef";
    private static final String SECRET="1234567890abcdefghijklmnopqrstuv";
    private static final String OFFER="fixture-offer";
    private static final String KEY="fixture-production-app-key";
    private static final String OPEN_ID="example_openid_0123456789";
    private static final String MATCHED="C"+"a".repeat(31);
    private static final String OTHER="W"+"b".repeat(31);
    private static final String HOST="mmbizwxaintpcos-1258344707.cos.ap-shanghai.myqcloud.com";
    private static final String URL="https://"+HOST+"/fixture.csv?sign=fixture";
    private static final String HEADER="交易单号,商户单号,用户ID,订单金额,实付金额,技术服务费,退款金额,平台回退金额,订单状态,支付时间,结算时间,CPS服务费";
    private static final Clock CLOCK=Clock.fixed(Instant.parse("2026-12-06T02:30:00Z"),ZoneOffset.UTC);
    private final JsonMapper json=JsonMapper.builder().build();
    @TempDir Path credentials;

    @Test void signedClientDiscoversExactOrderInShanghaiDateWindowAndCachesTheIdentityScopedResult() throws Exception {
        var client=mock(WechatVirtualSandboxClient.class);
        var environment=environment();
        var club=new ClubConfig(environment);
        var crypto=new Crypto(club);
        var history=new WechatVirtualSettlementHistory(new WechatVirtualPaymentConfig(environment,club),client,crypto,CLOCK);
        when(client.startOrderExport(APP,SECRET,KEY,OPEN_ID,20261106,20261206))
            .thenReturn(json.readTree("{\"errcode\":0,\"task_id\":\"fixture-task\"}"));
        when(client.queryOrderExport(APP,SECRET,KEY,"fixture-task"))
            .thenReturn(json.readTree("{\"errcode\":268490011}"),
                json.readTree("{\"errcode\":0,\"task_id\":\"fixture-task\",\"status\":2,\"download_url\":\""+URL+"\"}"));
        when(client.downloadOrderExport(URI.create(URL))).thenReturn((HEADER+"\n"+row("trade",MATCHED,OPEN_ID,"已支付"))
            .getBytes(StandardCharsets.UTF_8));
        long debit=Instant.parse("2026-12-05T16:30:00Z").toEpochMilli();
        assertEquals(List.of(MATCHED),history.find(APP,OFFER,crypto.encrypt(OPEN_ID),debit));
        assertEquals(List.of(MATCHED),history.find(APP,OFFER,crypto.encrypt(OPEN_ID),debit));
        verify(client).startOrderExport(APP,SECRET,KEY,OPEN_ID,20261106,20261206);
        verify(client,times(2)).queryOrderExport(APP,SECRET,KEY,"fixture-task");
        verify(client).downloadOrderExport(URI.create(URL));
        assertThrows(ApiException.class,()->history.find(APP,"another-offer",crypto.encrypt(OPEN_ID),debit));
        verifyNoMoreInteractions(client);
    }

    @Test void payerAndMerchantIdentifierMustBeExactInTheNamedCsvColumns(){
        String records="\ufeff"+HEADER+"\r\n"+
            row(MATCHED,OTHER,"other_"+OPEN_ID,"\""+OPEN_ID+",带逗号\"")+"\r\n"+
            row(OTHER,"other",OPEN_ID,"已支付")+"\r\n"+
            row("trade","`"+MATCHED,"`"+OPEN_ID,"\"含转义\"\"引用\"")+"\n"+
            row("trade",MATCHED,OPEN_ID,"交易成功");
        assertEquals(List.of(MATCHED),WechatVirtualSettlementHistory.matchingOrders(records.getBytes(StandardCharsets.UTF_8),OPEN_ID));
        String wrongHeader=HEADER.replace("用户ID","其他编号")+"\n"+row("trade",MATCHED,OPEN_ID,"交易成功");
        assertThrows(ApiException.class,()->WechatVirtualSettlementHistory.matchingOrders(wrongHeader.getBytes(StandardCharsets.UTF_8),OPEN_ID));
    }

    @Test void stopsAtFourUniqueOrdersAndRejectsMalformedOrOversizedExports(){
        StringBuilder csv=new StringBuilder(HEADER).append('\n');
        var ids=List.of(MATCHED,OTHER,"C"+"c".repeat(31),"W"+"d".repeat(31),"C"+"e".repeat(31));
        for(String id:ids)csv.append(row("trade",id,OPEN_ID,"交易成功")).append('\n');
        assertEquals(ids.subList(0,4),WechatVirtualSettlementHistory.matchingOrders(csv.toString().getBytes(StandardCharsets.UTF_8),OPEN_ID));
        assertThrows(ApiException.class,()->WechatVirtualSettlementHistory.matchingOrders(new byte[512*1024+1],OPEN_ID));
        assertThrows(ApiException.class,()->WechatVirtualSettlementHistory.matchingOrders(new byte[]{(byte)0xff},OPEN_ID));
    }

    @Test void downloadsOnlyFromTheKnownWechatStorageFamilyAndCapsTheStreamingBody(){
        assertEquals(URI.create(URL),WechatVirtualSettlementHistory.downloadTarget(URL));
        for(String untrusted:List.of("http://"+HOST,"https://"+HOST+":8080","https://"+HOST+".other.test",
            "https://user@"+HOST,"https://unrelated.cos.ap-shanghai.myqcloud.com/file","https://127.0.0.1/file")){
            assertThrows(ApiException.class,()->WechatVirtualSettlementHistory.downloadTarget(untrusted));
        }
        HttpClient http=mock(HttpClient.class);
        var upstream=mock(Flow.Subscription.class);
        when(http.<byte[]>sendAsync(any(HttpRequest.class),any())).thenAnswer(invocation->{
            HttpResponse.BodyHandler<byte[]> handle=invocation.getArgument(1);
            var body=handle.apply(mock(HttpResponse.ResponseInfo.class));
            body.onSubscribe(upstream);
            body.onNext(List.of(ByteBuffer.allocate(512*1024),ByteBuffer.allocate(1)));
            return body.getBody().toCompletableFuture().thenApply(data->mock(HttpResponse.class));
        });
        var client=new WechatVirtualSandboxClient(CLOCK,json,http);
        var failure=assertThrows(ApiException.class,()->client.downloadOrderExport(URI.create(URL)));
        verify(upstream).cancel();
        assertNull(failure.getCause());
        assertFalse(failure.getMessage().contains("fixture"));
    }

    private MockEnvironment environment()throws Exception{
        return new MockEnvironment()
            .withProperty("club.allowed-origins","https://club.example.com")
            .withProperty("club.encryption-key","AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")
            .withProperty("club.hash-key","AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=")
            .withProperty("club.wechat-login.mini-enabled","true")
            .withProperty("club.wechat-login.mini-app-id",APP)
            .withProperty("club.wechat-login.mini-app-secret-file",Files.writeString(credentials.resolve("app"),SECRET).toString())
            .withProperty("club.wechat-virtual.enabled","true")
            .withProperty("club.wechat-virtual.offer-id",OFFER)
            .withProperty("club.wechat-virtual.app-key-file",Files.writeString(credentials.resolve("xpay"),KEY).toString());
    }

    private static String row(String trade,String merchant,String payer,String status){
        return trade+","+merchant+","+payer+",5,5,0,0,0,"+status+",2026-12-06,,0";
    }
}
