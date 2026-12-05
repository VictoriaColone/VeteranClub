package cn.normanclub.payment;

import cn.normanclub.common.ApiException;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

import static cn.normanclub.common.ApiException.require;

@RestController
@RequestMapping("/v1/payments/wechat-virtual/push")
final class WechatVirtualPushController {
    private final WechatVirtualPushConfig push;
    private final WechatVirtualPaymentProvider provider;
    private final PaymentService payments;

    WechatVirtualPushController(WechatVirtualPushConfig push, WechatVirtualPaymentProvider provider,
            PaymentService payments) {
        this.push = push;
        this.provider = provider;
        this.payments = payments;
    }

    @GetMapping(produces = MediaType.TEXT_PLAIN_VALUE)
    String echo(@RequestParam String timestamp, @RequestParam String nonce, @RequestParam String signature,
            @RequestParam String echostr) {
        return push.codec().echo(timestamp, nonce, signature, echostr);
    }

    @PostMapping
    ResponseEntity<?> receive(@RequestParam String timestamp, @RequestParam String nonce,
            @RequestParam("msg_signature") String signature, @RequestParam("encrypt_type") String encryption,
            @RequestBody byte[] body) {
        require(provider.enabled(), 503, "微信虚拟支付尚未启用");
        require("aes".equals(encryption), 400, "微信推送必须使用安全模式");
        JsonNode event = push.codec().decrypt(timestamp, nonce, signature, provider.appId(), body);
        if (!"event".equals(event.path("MsgType").asText())) return acknowledgeOtherMessage();
        return switch (event.path("Event").asText("")) {
            case "xpay_coin_pay_notify" -> {
                require(integer(event, "Env") == 0, 400, "微信推送环境不匹配");
                JsonNode coin = event.path("CoinInfo");
                int quantity = integer(coin, "Quantity");
                Integer actualFen = optionalInteger(coin, "ActualPrice");
                require(quantity > 0 && (actualFen == null || actualFen >= 0), 400, "微信充值推送金额无效");
                payments.confirmVirtualRecharge(reference(event, "OutTradeNo", true), reference(event, "OpenId", true),
                        quantity, actualFen, reference(coin, "Attach", false));
                yield acknowledgePaymentEvent();
            }
            case "xpay_refund_notify" -> {
                boolean successful = integer(event, "RetCode") == 0;
                Integer actualFen = optionalInteger(event, "RefundFee");
                require((actualFen == null || actualFen >= 0) && (!successful || actualFen != null && actualFen > 0),
                        400, "微信退款推送金额无效");
                payments.confirmVirtualRechargeRefund(reference(event, "MchOrderId", true),
                        reference(event, "OpenId", true), reference(event, "WxRefundId", successful), actualFen,
                        successful, reference(event, "WxOrderId", successful));
                yield acknowledgePaymentEvent();
            }
            case "xpay_subscribe_ios_refund_query_notify" ->
                // The Apple inquiry needs order-specific evidence. Leave the decision to Apple when unavailable.
                throw new ApiException(503, "暂未提供 iOS 退款问询依据");
            default -> acknowledgeOtherMessage();
        };
    }

    private static ResponseEntity<Map<String, Object>> acknowledgePaymentEvent() {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(Map.of("ErrCode", 0, "ErrMsg", "ok"));
    }

    private static ResponseEntity<String> acknowledgeOtherMessage() {
        return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body("success");
    }

    private static Integer optionalInteger(JsonNode event, String name) {
        JsonNode value = event.path(name);
        return value.isMissingNode() || value.isNull() ? null : integer(event, name);
    }

    private static int integer(JsonNode event, String name) {
        JsonNode value = event.path(name);
        require(value.isIntegralNumber() && value.canConvertToInt(), 400, "微信推送金额或状态无效");
        return value.asInt();
    }

    private static String reference(JsonNode event, String name, boolean required) {
        JsonNode value = event.path(name);
        if (!required && (value.isMissingNode() || value.isNull() || "".equals(value.asText()))) return null;
        require(value.isTextual() && value.asText().matches("[A-Za-z0-9_-]{1,120}"), 400, "微信推送标识无效");
        return value.asText();
    }
}
