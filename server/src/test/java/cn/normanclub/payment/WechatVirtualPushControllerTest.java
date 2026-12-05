package cn.normanclub.payment;

import cn.normanclub.common.ApiException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class WechatVirtualPushControllerTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String APP_ID = "wx0000000000000000";
    private static final byte[] BODY = new byte[0];
    private final WechatVirtualPushConfig config = mock(WechatVirtualPushConfig.class);
    private final WechatVirtualPushCodec codec = mock(WechatVirtualPushCodec.class);
    private final WechatVirtualPaymentProvider provider = mock(WechatVirtualPaymentProvider.class);
    private final PaymentService payments = mock(PaymentService.class);
    private final WechatVirtualPushController controller = new WechatVirtualPushController(config, provider, payments);

    @BeforeEach
    void configureSafeMode() {
        when(config.codec()).thenReturn(codec);
        when(provider.enabled()).thenReturn(true);
        when(provider.appId()).thenReturn(APP_ID);
    }

    @Test
    void coinEventIsRoutedToRechargeReconciliation() {
        event("""
            {"MsgType":"event","Event":"xpay_coin_pay_notify","Env":0,"OpenId":"open-1","OutTradeNo":"recharge-1",
             "CoinInfo":{"Quantity":5,"ActualPrice":500,"Attach":"recharge-1"}}
            """);

        var response = controller.receive("1", "2", "signature", "aes", BODY);
        assertEquals(200, response.getStatusCode().value());
        assertEquals(MediaType.TEXT_PLAIN, response.getHeaders().getContentType());
        assertEquals("success", response.getBody());
        verify(payments).confirmVirtualRecharge("recharge-1", "open-1", 5, 500, "recharge-1");
        verifyNoMoreInteractions(payments);
    }

    @Test
    void cashRefundEventIsRoutedToRechargeOnly() {
        event("""
            {"MsgType":"event","Event":"xpay_refund_notify","OpenId":"open-1","MchOrderId":"recharge-1",
             "WxRefundId":"cash-refund","WxOrderId":"cash-recharge","RefundFee":500,"RetCode":0}
            """);

        var response = controller.receive("1", "2", "signature", "aes", BODY);
        assertEquals(200, response.getStatusCode().value());
        assertEquals(MediaType.TEXT_PLAIN, response.getHeaders().getContentType());
        assertEquals("success", response.getBody());
        verify(payments).confirmVirtualRechargeRefund("recharge-1", "open-1", "cash-refund", 500, true, "cash-recharge");
        verifyNoMoreInteractions(payments);
    }

    @Test
    void sandboxEventsAndEncryptedRequestsWithInvalidSignaturesCannotReconcilePayment() {
        event("""
            {"MsgType":"event","Event":"xpay_coin_pay_notify","Env":1,"OpenId":"open-1","OutTradeNo":"recharge-1",
             "CoinInfo":{"Quantity":5}}
            """);
        when(codec.decrypt("1", "2", "invalid", APP_ID, BODY)).thenThrow(new ApiException(403, "微信推送签名无效"));

        assertEquals(400, assertThrows(ApiException.class,
                () -> controller.receive("1", "2", "signature", "aes", BODY)).status);
        assertEquals(403, assertThrows(ApiException.class,
                () -> controller.receive("1", "2", "invalid", "aes", BODY)).status);
        verifyNoInteractions(payments);
    }

    private void event(String event) {
        when(codec.decrypt("1", "2", "signature", APP_ID, BODY)).thenReturn(JSON.readTree(event));
    }
}
