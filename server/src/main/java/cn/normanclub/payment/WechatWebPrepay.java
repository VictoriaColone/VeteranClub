package cn.normanclub.payment;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import com.wechat.pay.java.service.payments.h5.H5Service;
import com.wechat.pay.java.service.payments.h5.model.Amount;
import com.wechat.pay.java.service.payments.h5.model.H5Info;
import com.wechat.pay.java.service.payments.h5.model.PrepayRequest;
import com.wechat.pay.java.service.payments.h5.model.SceneInfo;
import com.wechat.pay.java.service.payments.nativepay.NativePayService;
import cn.normanclub.business.Rows.Order;
import cn.normanclub.business.Rows.Payment;
import cn.normanclub.common.ClubBrand;
import cn.normanclub.common.Inputs;
import cn.normanclub.security.AbuseService;
import static cn.normanclub.common.ApiException.require;

/** Direct-merchant H5 and Native prepay share the trade number, amount and callback with JSAPI. */
final class WechatWebPrepay {
    private final Clock clock;
    private final WechatConfig config;
    private final H5Service h5;
    private final NativePayService nativePay;

    WechatWebPrepay(WechatConfig config, Clock clock, H5Service h5, NativePayService nativePay) {
        this.config = config;
        this.clock = clock;
        this.h5 = h5;
        this.nativePay = nativePay;
    }

    static String expireTime(long millis) {
        return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(Instant.ofEpochMilli(millis)
                .truncatedTo(ChronoUnit.SECONDS).atOffset(ZoneOffset.ofHours(8)));
    }

    static String description(Order order) {
        return ClubBrand.NAME + " · " + order.gameName + " · " + ("escort".equals(order.serviceType) ? "任务护航" : "时长组队");
    }

    Map<String,Object> h5(Payment payment, Order order, String clientIp) {
        var request = new PrepayRequest();
        request.setMchid(config.merchantId);
        request.setAppid(config.appId);
        request.setOutTradeNo(payment.id);
        request.setDescription(description(order));
        request.setNotifyUrl(config.notifyUrl());
        long expiresAt = Math.min(order.expiresAt, clock.millis() + 300_000);
        request.setTimeExpire(expireTime(order.expiresAt));
        var amount = new Amount();
        amount.setTotal(payment.amount);
        amount.setCurrency("CNY");
        request.setAmount(amount);
        var scene = new SceneInfo();
        scene.setPayerClientIp(AbuseService.literal(clientIp));
        var site = new H5Info();
        site.setType("Wap");
        site.setAppName(ClubBrand.NAME);
        site.setAppUrl(config.origin);
        scene.setH5Info(site);
        request.setSceneInfo(scene);
        String url = h5.prepay(request).getH5Url();
        URI target = URI.create(url);
        require("https".equals(target.getScheme()) && "wx.tenpay.com".equalsIgnoreCase(target.getHost())
                && target.getPort() == -1 && target.getRawUserInfo() == null && target.getRawFragment() == null,
                502, "微信返回的支付链接无效");
        String returnUrl = config.origin + "/#/pages/account/wechat-pay?orderId=" + Inputs.identifier(order.id);
        String separator = target.getRawQuery() == null ? "?" : "&";
        return Map.of("h5Url", url + separator + "redirect_url=" + URLEncoder.encode(returnUrl, StandardCharsets.UTF_8),
                "expiresAt", expiresAt);
    }

    Map<String,Object> nativePay(Payment payment, Order order) {
        var request = new com.wechat.pay.java.service.payments.nativepay.model.PrepayRequest();
        request.setMchid(config.merchantId);
        request.setAppid(config.appIdFor("wechat_native"));
        request.setOutTradeNo(payment.id);
        request.setDescription(description(order));
        request.setNotifyUrl(config.notifyUrl());
        long expiresAt = Math.min(order.expiresAt, clock.millis() + 7_200_000);
        request.setTimeExpire(expireTime(order.expiresAt));
        var amount = new com.wechat.pay.java.service.payments.nativepay.model.Amount();
        amount.setTotal(payment.amount);
        amount.setCurrency("CNY");
        request.setAmount(amount);
        String url = nativePay.prepay(request).getCodeUrl();
        URI target = URI.create(url);
        require("weixin".equals(target.getScheme()) && "wxpay".equals(target.getRawAuthority()),
                502, "微信返回的支付二维码无效");
        return Map.of("codeUrl", url, "expiresAt", expiresAt);
    }
}
