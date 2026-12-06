package cn.normanclub.payment;

import cn.normanclub.auth.WechatLoginService;
import cn.normanclub.auth.WechatLoginService.MiniPaymentIdentity;
import cn.normanclub.common.ApiException;
import cn.normanclub.security.AbuseService;
import cn.normanclub.security.Actor;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static cn.normanclub.common.ApiException.require;

@Component
class WechatVirtualPaymentProvider {
    private static final int PRODUCTION_ENV = 0;
    private static final int PRODUCTION_RESPONSE_ENV = 1;
    private static final int ORDINARY_PAYMENT = 0;
    private static final int ORDINARY_REFUND = 1;
    private static final int APPLE_PAYMENT = 7;
    private static final int APPLE_REFUND = 8;
    private static final int DUPLICATE = 268490004;
    private static final int ALREADY_CANCELLED = 268490005;
    private static final int INSUFFICIENT_COINS = 268490006;
    private static final int EXPIRED_SESSION = 268490009;
    private static final int DATA_GENERATING = 268490011;
    private static final int REFUND_IN_PROGRESS = 268490014;
    private static final int FEN_PER_COIN = 100;

    private final WechatVirtualPaymentConfig config;
    private final WechatVirtualSandboxClient client;
    private final WechatLoginService login;
    private final JsonMapper json;

    WechatVirtualPaymentProvider(WechatVirtualPaymentConfig config, WechatVirtualSandboxClient client,
                                 WechatLoginService login, JsonMapper json) {
        this.config = config;
        this.client = client;
        this.login = login;
        this.json = json;
    }

    boolean enabled() { return config.enabled; }

    boolean checkoutEnabled() { return config.checkoutEnabled; }

    String appId() { return config.appId; }

    String offerId() { return config.offerId; }

    MiniPaymentIdentity verifyCode(Actor actor, String code) {
        requireEnabled();
        return login.verifyMiniPaymentCode(actor, code);
    }

    boolean matchesBinding(String userId,String openId) { return login.matchesMiniPaymentBinding(userId,openId); }

    Map<String, Object> signRecharge(String rechargeId, int amountFen, MiniPaymentIdentity identity) {
        require(checkoutEnabled(), 503, "小程序代币充值暂不可用");
        requireRechargeId(rechargeId);
        requireIdentity(identity);
        var payload = json.createObjectNode().put("offerId", config.offerId).put("buyQuantity", coinsFor(amountFen))
            .put("env", PRODUCTION_ENV).put("currencyType", "CNY").put("outTradeNo", rechargeId).put("attach", rechargeId);
        String signData = json.writeValueAsString(payload);
        return Map.of("mode", "short_series_coin", "signData", signData,
            "paySig", WechatVirtualSandboxClient.hmac(config.appKey, "requestVirtualPayment&" + signData),
            "signature", WechatVirtualSandboxClient.hmac(identity.sessionKey(), signData));
    }

    long queryBalance(MiniPaymentIdentity identity, String userIp) {
        requireEnabled();
        requireIdentity(identity);
        var response = client.queryCoinBalance(config.appId, config.appSecret, config.appKey, identity.openId(),
            identity.sessionKey(), AbuseService.literal(userIp));
        int code = coinError(response);
        JsonNode balance = response.path("balance");
        require(code == 0 && balance.isIntegralNumber() && balance.canConvertToLong() && balance.longValue() >= 0
            && balance.longValue() <= 9_007_199_254_740_991L, 502, "小程序代币余额暂无法确认");
        return balance.longValue();
    }

    record CoinResult(String status, String reference) { }

    CoinResult debit(String debitId, int amountFen, String userIp, MiniPaymentIdentity identity) {
        require(checkoutEnabled(), 503, "小程序代币支付暂不可用");
        requireCoinTradeId(debitId);
        requireIdentity(identity);
        var response = client.debitCoins(config.appId, config.appSecret, config.appKey, identity.openId(),
            identity.sessionKey(), AbuseService.literal(userIp), debitId, coinsFor(amountFen));
        int code = coinError(response);
        if (code == INSUFFICIENT_COINS) return new CoinResult("insufficient", null);
        if (code == DATA_GENERATING || code == REFUND_IN_PROGRESS) return new CoinResult("processing", null);
        String returnedId = textField(response, "order_id");
        var orderIdField = response.path("order_id");
        boolean idOmitted = orderIdField.isMissingNode() || orderIdField.isTextual() && returnedId.isEmpty();
        // WeChat documents DUPLICATE as prior success for currency_pay. The caller binds this ID to the same
        // authenticated OpenID and exact amount before sending the first request or retrying it.
        require((code == 0 && debitId.equals(returnedId))
                || (code == DUPLICATE && (idOmitted || debitId.equals(returnedId))),
            502, "小程序代币支付结果待渠道核对");
        return new CoinResult("paid", debitId);
    }

    CoinResult cancelDebit(String debitId, String refundId, int amountFen, String userIp, MiniPaymentIdentity identity) {
        requireEnabled();
        requireCoinTradeId(debitId);
        requireCoinTradeId(refundId);
        require(!debitId.equals(refundId), 409, "小程序退币单号与扣币单号重复");
        requireIdentity(identity);
        var response = client.cancelCoinDebit(config.appId, config.appSecret, config.appKey, identity.openId(),
            identity.sessionKey(), AbuseService.literal(userIp), debitId, refundId, coinsFor(amountFen));
        int code = intField(response,"errcode");
        if (code == EXPIRED_SESSION) return new CoinResult("session_expired",null);
        if (code == REFUND_IN_PROGRESS) return new CoinResult("processing", null);
        if (code == DUPLICATE || code == ALREADY_CANCELLED) {
            throw new ApiException(409, "微信提示存在退币记录，本次退币结果待核对");
        }
        require(code == 0 && refundId.equals(textField(response, "order_id")), 502, "小程序退币结果待渠道核对");
        return new CoinResult("refunded", refundId);
    }

    Query queryRecharge(String rechargeId, String openId, int expectedAmountFen) {
        requireEnabled();
        requireRechargeId(rechargeId);
        requireOpenId(openId);
        coinsFor(expectedAmountFen);
        var response = client.queryProduction(config.appId, config.appSecret, config.appKey, openId, rechargeId);
        JsonNode order = productionOrder(response, "order_id", rechargeId, openId);
        if (order == null) return new Query("pending", null, -1, false, false, -1);
        int type = intField(order, "order_type");
        require(type == ORDINARY_PAYMENT || type == APPLE_PAYMENT, 502, "小程序充值单类型与本次请求不匹配");
        int state = intField(order, "status");
        if (state == 0) return new Query("not_created", null, type, false, false, -1);
        if (state == 1) return new Query("pending", null, type, false, false, -1);
        if (state == 6) return new Query("closed", null, type, false, false, -1);
        require(state == 2 || state == 3 || state == 4, 502, "小程序充值状态待渠道核对");
        require(intField(order, "order_fee") == expectedAmountFen && intField(order, "paid_fee") == expectedAmountFen
            && positiveTimestamp(order, "paid_time"), 502, "小程序充值金额或时间与本次请求不匹配");
        int remainingFee = intField(order, "left_fee");
        if (remainingFee < 0 || remainingFee > expectedAmountFen) remainingFee = -1;
        return new Query("paid", providerId(order, "wx_order_id"), type,
            state == 4 && positiveTimestamp(order, "provide_time"),
            intField(order, "sett_state") == 2 && positiveTimestamp(order, "sett_time"), remainingFee);
    }

    record Query(String status, String transactionId, int orderType, boolean delivered, boolean settled, int remainingFee) { }

    record RefundResult(String status, String transactionId) { }

    RefundResult queryExternalRefund(String wxRefundId, String openId, int amount) {
        requireEnabled();
        require(validProviderId(wxRefundId) && amount > 0, 409, "微信端退款单号或退款金额无效");
        requireOpenId(openId);
        var response = client.queryProductionByWechatId(config.appId, config.appSecret, config.appKey, openId, wxRefundId);
        JsonNode order = productionOrder(response, "wx_order_id", wxRefundId, openId);
        if (order == null) return new RefundResult("processing", null);
        int type = intField(order, "order_type");
        require(type == ORDINARY_REFUND || type == APPLE_REFUND, 502, "小程序退款单类型与本次请求不匹配");
        int state = intField(order, "status");
        if (state == 0 || state == 1 || state == 5) return new RefundResult("processing", null);
        require(state == 8 && intField(order, "refund_fee") == amount && positiveTimestamp(order, "paid_time"),
            502, "小程序退款状态、金额或时间待渠道核对");
        return new RefundResult("refunded", providerId(order, "wx_order_id"));
    }

    private JsonNode productionOrder(JsonNode response, String idField, String id, String openId) {
        int code = intField(response, "errcode");
        if (code == DATA_GENERATING) return null;
        JsonNode order = response.path("order");
        require(code == 0 && id.equals(textField(order, idField)) && intField(order, "env_type") == PRODUCTION_RESPONSE_ENV,
            502, "小程序虚拟支付查单结果与本次请求不匹配");
        require(!order.has("openid") || openId.equals(textField(order, "openid")), 502, "微信返回的付款身份与请求不一致");
        return order;
    }

    private void requireEnabled() {
        require(enabled(), 503, "小程序虚拟支付暂不可用");
    }

    private static void requireTradeId(String value) {
        require(value != null && value.matches("[A-Za-z0-9][A-Za-z0-9_-]{7,31}"), 400, "小程序虚拟支付单号无效");
    }

    private static void requireRechargeId(String value) {
        require(value != null && value.matches("[CW][a-f0-9]{31}"), 400, "小程序代币充值单号无效");
    }

    private static void requireCoinTradeId(String value) {
        requireTradeId(value);
        require(!value.matches("[CW][a-f0-9]{31}"), 400, "充值单号不能用于小程序代币扣减或退还");
    }

    private static int coinsFor(int amountFen) {
        require(amountFen > 0 && amountFen % FEN_PER_COIN == 0, 409, "按 1 元兑 1 代币，金额须为整元");
        return amountFen / FEN_PER_COIN;
    }

    private static void requireIdentity(MiniPaymentIdentity identity) {
        require(identity != null && identity.sessionKey() != null && !identity.sessionKey().isBlank(),
            409, "请重新验证小程序微信身份");
        requireOpenId(identity.openId());
    }

    private static void requireOpenId(String value) {
        require(value != null && value.matches("[A-Za-z0-9_-]{16,128}"), 400, "小程序付款身份无效");
    }

    private static String providerId(JsonNode node, String key) {
        String value = textField(node, key);
        if (!validProviderId(value)) {
            throw new ApiException(502, "小程序虚拟支付返回的单号无效");
        }
        return value;
    }

    private static boolean validProviderId(String value) {
        return value != null && !value.isBlank() && value.length() <= 120 && value.chars().noneMatch(Character::isISOControl);
    }

    private static String textField(JsonNode node, String key) {
        JsonNode value = node.path(key);
        return value.isTextual() ? value.asText() : "";
    }

    private static int intField(JsonNode node, String key) {
        JsonNode value = node.path(key);
        return value.isIntegralNumber() && value.canConvertToInt() ? value.intValue() : -1;
    }

    private static int coinError(JsonNode response) {
        int code = intField(response, "errcode");
        if (code == EXPIRED_SESSION) throw new ApiException(409, "小程序付款授权已失效，请重新验证微信身份");
        return code;
    }

    private static boolean positiveTimestamp(JsonNode node, String key) {
        JsonNode value = node.path(key);
        return value.isIntegralNumber() && value.canConvertToLong() && value.longValue() > 0;
    }
}
