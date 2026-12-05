package cn.normanclub.payment;

import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import com.wechat.pay.java.core.*;
import com.wechat.pay.java.core.exception.ServiceException;
import com.wechat.pay.java.core.notification.*;
import com.wechat.pay.java.service.payments.jsapi.JsapiServiceExtension;
import com.wechat.pay.java.service.payments.jsapi.model.*;
import com.wechat.pay.java.service.payments.model.Transaction;
import com.wechat.pay.java.service.refund.RefundService;
import com.wechat.pay.java.service.refund.model.AmountReq;
import com.wechat.pay.java.service.refund.model.CreateRequest;
import com.wechat.pay.java.service.refund.model.QueryByOutRefundNoRequest;
import tools.jackson.databind.json.JsonMapper;
import cn.normanclub.business.*;
import cn.normanclub.common.*;
import cn.normanclub.security.Crypto;
import static cn.normanclub.common.ApiException.require;
import static cn.normanclub.business.Rows.map;

/** APIv3 public-key mode, using the official SDK to sign requests and verify successful responses and notifications. */
public class WechatGateway implements PaymentGateway {
    private final WechatConfig config;private final WechatIdentityMapper identities;private final OrderMapper orders;private final Crypto crypto;private final Clock clock;private final JsonMapper json;
    public static final List<String> CHANNELS = List.of("wechat", "wechat_h5", "wechat_native");
    private final WechatWebPrepay web;
    private final JsapiServiceExtension jsapi;private final RefundService refunds;private final NotificationParser parser;
    public WechatGateway(WechatConfig config,WechatIdentityMapper identities,OrderMapper orders,Crypto crypto,Clock clock,JsonMapper json){
        this.config=config;this.identities=identities;this.orders=orders;this.crypto=crypto;this.clock=clock;this.json=json;
        if(!config.anyEnabled()){web=null;jsapi=null;refunds=null;parser=null;return;}
        var sdk=new RSAPublicKeyConfig.Builder().merchantId(config.merchantId).privateKeyFromPath(config.privateKeyPath).merchantSerialNumber(config.serial).publicKeyFromPath(config.publicKeyPath).publicKeyId(config.publicKeyId).apiV3Key(config.apiKey).build();
        web = new WechatWebPrepay(config, clock,
            new com.wechat.pay.java.service.payments.h5.H5Service.Builder().config(sdk).build(),
            new com.wechat.pay.java.service.payments.nativepay.NativePayService.Builder().config(sdk).build());
        jsapi=new JsapiServiceExtension.Builder().config(sdk).build();refunds=new RefundService.Builder().config(sdk).build();
        parser=new NotificationParser(new RSAPublicKeyNotificationConfig.Builder().publicKeyFromPath(config.publicKeyPath).publicKeyId(config.publicKeyId).apiV3Key(config.apiKey).build());
    }
    public String channel(){return "wechat";}public boolean configured(){return config.anyEnabled();}public String merchantId(){return config.merchantId;}
    @Override public String checkoutUnavailableReason(){return config.checkoutUnavailableReason();}
    @Override public List<String> channels(){return CHANNELS;}
    @Override public String checkoutUnavailableReason(String channel){return config.checkoutUnavailableReason(channel);}
    private void enabled(){require(configured(),503,"微信支付尚未配置，当前不会收款");}
    public Map<String,Object> create(Rows.Payment payment){
        enabled();
        String unavailable = config.checkoutUnavailableReason(payment.channel);
        require(unavailable == null, 503, unavailable);
        var order = orders.order(payment.orderId);
        require(order != null && order.expiresAt > clock.millis() + 60_000, 409, "剩余付款时间不足，请重新确认订单");
        if ("wechat_h5".equals(payment.channel)) {
            String clientIp = json.readTree(payment.clientParams).path("payerClientIp").asText("");
            return web.h5(payment, order, clientIp);
        }
        if ("wechat_native".equals(payment.channel)) return web.nativePay(payment, order);
        String cipher=identities.openid(payment.userId,config.appId);require(cipher!=null,409,"请先完成微信支付授权");
        PrepayRequest r=new PrepayRequest();r.setAppid(config.appId);r.setMchid(config.merchantId);r.setOutTradeNo(payment.id);r.setDescription(WechatWebPrepay.description(order));r.setNotifyUrl(config.notifyUrl());r.setTimeExpire(WechatWebPrepay.expireTime(order.expiresAt));
        Amount amount=new Amount();amount.setTotal(payment.amount);amount.setCurrency("CNY");r.setAmount(amount);Payer payer=new Payer();payer.setOpenid(crypto.decrypt(cipher));r.setPayer(payer);
        try{var p=jsapi.prepayWithRequestPayment(r);return map("appId",p.getAppId(),"timeStamp",p.getTimeStamp(),"nonceStr",p.getNonceStr(),"package",p.getPackageVal(),"signType",p.getSignType(),"paySign",p.getPaySign());}catch(Exception e){throw new ApiException(503,"微信下单暂未完成，请查询订单结果后重试");}
    }
    private String header(Map<String,String> headers,String name){return headers.entrySet().stream().filter(e->e.getKey().equalsIgnoreCase(name)).map(Map.Entry::getValue).findFirst().orElse("");}
    public VerifiedPayment verify(Map<String,String> headers,byte[] body){
        enabled();require(body.length>0&&body.length<=65536,400,"支付通知格式无效");String timestamp=header(headers,"Wechatpay-Timestamp");
        try{require(timestamp.matches("[0-9]{10,12}")&&Math.abs(clock.instant().getEpochSecond()-Long.parseLong(timestamp))<=300,400,"支付通知已过期");var request=new RequestParam.Builder().serialNumber(header(headers,"Wechatpay-Serial")).nonce(header(headers,"Wechatpay-Nonce")).signature(header(headers,"Wechatpay-Signature")).timestamp(timestamp).body(new String(body,StandardCharsets.UTF_8)).build();
            var transaction=parser.parse(request,Transaction.class);var envelope=json.readTree(body);require("TRANSACTION.SUCCESS".equals(envelope.path("event_type").asText()),400,"不是支付成功通知");return verified(transaction,envelope.path("id").asText());
        }catch(ApiException e){throw e;}catch(Exception e){throw new ApiException(400,"微信支付通知核验未通过");}
    }
    private static String channelFor(Transaction.TradeTypeEnum tradeType) {
        require(tradeType != null, 400, "缺少微信交易类型");
        return switch(tradeType) {
            case JSAPI -> "wechat";
            case MWEB -> "wechat_h5";
            case NATIVE -> "wechat_native";
            default -> throw new ApiException(400, "不支持的微信交易类型");
        };
    }
    VerifiedPayment verified(Transaction t,String event){
        require(t!=null&&Transaction.TradeStateEnum.SUCCESS.equals(t.getTradeState())&&config.merchantId.equals(t.getMchid())&&t.getAmount()!=null&&"CNY".equals(t.getAmount().getCurrency()),400,"微信支付结果身份或状态不匹配");
        String paymentChannel = channelFor(t.getTradeType());
        require(config.matchesAppId(paymentChannel, t.getAppid()), 400, "微信支付结果 AppID 不匹配");
        return new VerifiedPayment(paymentChannel,t.getOutTradeNo(),t.getTransactionId(),t.getMchid(),t.getAmount().getTotal(),t.getAmount().getCurrency(),event);
    }
    public Status query(Rows.Payment p){
        enabled();var r=new QueryOrderByOutTradeNoRequest();r.setMchid(config.merchantId);r.setOutTradeNo(p.id);
        try{return queryResult(p, jsapi.queryOrderByOutTradeNo(r));}
        catch(ServiceException e){if("ORDER_NOT_EXIST".equals(e.getErrorCode()))return new Status("pending",null);throw new ApiException(503,"微信查单暂不可用");}
    }
    Status queryResult(Rows.Payment payment, Transaction result) {
        require(result != null && payment.id.equals(result.getOutTradeNo()) && config.merchantId.equals(result.getMchid())
                && config.matchesAppId(payment.channel, result.getAppid()), 400, "微信查单归属不匹配");
        if (result.getTradeType() != null)
            require(payment.channel.equals(channelFor(result.getTradeType())), 400, "微信查单渠道不匹配");
        if (Transaction.TradeStateEnum.SUCCESS.equals(result.getTradeState()))
            return new Status("paid", verified(result, "query:" + result.getTransactionId()));
        boolean closed = Set.of("CLOSED","REVOKED","PAYERROR").contains(String.valueOf(result.getTradeState()));
        return new Status(closed ? "closed" : "pending", null);
    }
    public Status close(Rows.Payment p){enabled();var r=new CloseOrderRequest();r.setMchid(config.merchantId);r.setOutTradeNo(p.id);try{jsapi.closeOrder(r);return new Status("closed",null);}catch(ServiceException e){if("ORDERPAID".equals(e.getErrorCode()))return query(p);if("ORDER_NOT_EXIST".equals(e.getErrorCode())||"ORDERCLOSED".equals(e.getErrorCode()))return new Status("closed",null);throw new ApiException(503,"微信关单结果待确认");}}
    public RefundStatus refund(Rows.Refund r,Rows.Payment p){
        enabled();String key="R"+Crypto.sha256(r.id).substring(0,31);com.wechat.pay.java.service.refund.model.Refund result;
        var query=new QueryByOutRefundNoRequest();query.setOutRefundNo(key);
        try{result=refunds.queryByOutRefundNo(query);}catch(ServiceException ex){if(!"RESOURCE_NOT_EXISTS".equals(ex.getErrorCode()))throw new ApiException(503,"退款结果待确认");require(p.transactionId!=null&&!p.transactionId.isBlank(),409,"缺少已核实的微信支付交易号");var request=new CreateRequest();request.setTransactionId(p.transactionId);request.setOutRefundNo(key);request.setReason("订单售后退款");var amount=new AmountReq();amount.setTotal((long)p.amount);amount.setRefund((long)r.amount);amount.setCurrency("CNY");request.setAmount(amount);result=refunds.create(request);}
        require(key.equals(result.getOutRefundNo())&&p.id.equals(result.getOutTradeNo())&&Objects.equals(p.transactionId,result.getTransactionId())&&result.getAmount()!=null&&result.getAmount().getRefund()==r.amount&&result.getAmount().getTotal()==p.amount&&"CNY".equals(result.getAmount().getCurrency()),400,"微信退款结果归属或金额不匹配");
        require(Set.of("SUCCESS","PROCESSING").contains(String.valueOf(result.getStatus())),409,"微信退款异常，须人工核对渠道结果；钱包保持冻结");
        return new RefundStatus("SUCCESS".equals(String.valueOf(result.getStatus()))?"refunded":"processing",r.id,result.getRefundId(),r.amount);
    }
}
