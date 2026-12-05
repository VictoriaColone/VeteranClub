package cn.normanclub.payment;

import cn.normanclub.auth.WechatLoginService;
import cn.normanclub.auth.UserIdentityService;
import cn.normanclub.business.CatalogMapper;
import cn.normanclub.business.OrderMapper;
import cn.normanclub.business.Rows.Order;
import cn.normanclub.common.ApiException;
import cn.normanclub.common.Inputs;
import cn.normanclub.security.AbuseService;
import cn.normanclub.security.Actor;
import cn.normanclub.security.Crypto;
import java.time.Clock;
import java.util.Map;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static cn.normanclub.business.Rows.map;
import static cn.normanclub.common.ApiException.require;

/** Exercises the WeChat sandbox without posting a payment, fulfilment, or wallet entry. */
@Service
class WechatVirtualSandboxService {
    private static final int ENVIRONMENT = 1;
    private static final int SANDBOX_RESPONSE_ENV = 2;
    private static final int DATA_GENERATING = 268490011;

    private final WechatVirtualSandboxConfig config;
    private final WechatVirtualSandboxClient client;
    private final WechatLoginService login;
    private final UserIdentityService identities;
    private final OrderMapper orders;
    private final CatalogMapper catalog;
    private final Crypto crypto;
    private final AbuseService abuse;
    private final Clock clock;
    private final JsonMapper json;

    WechatVirtualSandboxService(WechatVirtualSandboxConfig config, WechatVirtualSandboxClient client,
            WechatLoginService login, OrderMapper orders, CatalogMapper catalog, Crypto crypto,
            AbuseService abuse, Clock clock, JsonMapper json, UserIdentityService identities) {
        this.identities = identities;
        this.config = config;
        this.client = client;
        this.login = login;
        this.orders = orders;
        this.catalog = catalog;
        this.crypto = crypto;
        this.abuse = abuse;
        this.clock = clock;
        this.json = json;
    }

    boolean available(Actor actor) {
        return actor != null && !actor.staff() && actor.bearer() && config.enabled;
    }

    Map<String, Object> prepare(Actor actor, String orderId, Map<String, Object> body) {
        requireAvailable(actor);
        Inputs in = new Inputs(body, "code", "requestId");
        String request = requestId(in);
        String code = in.secret("code", 1, 256);
        Order order = ownedOrder(actor, orderId);
        identities.requireOrdering(actor);
        require("unpaid".equals(order.status) && order.paidAt == null && order.preferredPlayerId == null
            && order.expiresAt > clock.millis(), 409, "订单当前不能进行沙箱测试");
        var product = order.productId == null ? null : catalog.product(order.productId);
        String goods = order.productId == null ? null : config.goodsByProduct.get(order.productId);
        require(product != null && product.active && goods != null, 409, "这个平台商品尚未配置微信沙箱道具");
        int quantity = Math.multiplyExact(order.quantity, order.copies);
        require(quantity > 0 && order.unitPrice > 0 && (long) quantity * order.unitPrice == order.amount,
            409, "订单金额快照不一致");
        var identity = login.verifyMiniPaymentCode(actor, code);
        String attempt = attemptId(actor, order, request);
        String signData = json.writeValueAsString(map(
            "offerId", config.offerId, "buyQuantity", quantity, "env", ENVIRONMENT, "currencyType", "CNY",
            "productId", goods, "goodsPrice", order.unitPrice, "outTradeNo", attempt, "attach", attempt));
        return map("attemptId", attempt, "mode", "short_series_goods", "signData", signData,
            "paySig", WechatVirtualSandboxClient.hmac(config.appKey, "requestVirtualPayment&" + signData),
            "signature", WechatVirtualSandboxClient.hmac(identity.sessionKey(), signData));
    }

    Map<String, Object> status(Actor actor, String orderId, Map<String, Object> body) {
        requireAvailable(actor);
        String request = requestId(new Inputs(body, "requestId"));
        Order order = ownedOrder(actor, orderId);
        abuse.limit("wechat-virtual-sandbox-query", actor.id(), 30, 60_000);
        String attempt = attemptId(actor, order, request);
        JsonNode response = client.query(config.appId, config.appSecret, config.appKey, login.miniOpenId(actor), attempt);
        int code = intField(response, "errcode");
        if (code == DATA_GENERATING) return map("attemptId", attempt, "status", "pending");
        require(code == 0, 503, "微信沙箱查单尚未确认，请稍后用同一单号重查");
        JsonNode result = response.path("order");
        require(attempt.equals(result.path("order_id").asText()) && intField(result, "env_type") == SANDBOX_RESPONSE_ENV
            && intField(result, "order_type") == 0, 503, "微信沙箱查单结果与本次订单不匹配");
        String status = switch (intField(result, "status")) {
            case 0, 1, 5, 7 -> "pending";
            case 2, 3, 4 -> {
                require(intField(result, "order_fee") == order.amount && intField(result, "paid_fee") == order.amount
                    && result.path("paid_time").asLong(0) > 0, 503, "微信沙箱付款金额或时间不匹配");
                yield "paid";
            }
            case 6 -> "closed";
            case 8 -> "refunded";
            default -> throw new ApiException(503, "微信沙箱订单状态暂无法确认");
        };
        return map("attemptId", attempt, "status", status);
    }

    private void requireAvailable(Actor actor) {
        actor.user();
        require(actor.bearer(), 403, "请在微信小程序中进行沙箱测试");
        require(config.enabled, 503, "微信虚拟支付沙箱尚未开启");
    }

    private Order ownedOrder(Actor actor, String orderId) {
        Order order = orders.order(Inputs.identifier(orderId));
        require(order != null && actor.id().equals(order.bossId), 404, "订单不存在");
        return order;
    }

    private static String requestId(Inputs in) {
        String request = in.secret("requestId", 8, 80);
        require(request.matches("[A-Za-z0-9_-]{8,80}"), 400, "测试请求编号格式不正确");
        return request;
    }

    private String attemptId(Actor actor, Order order, String request) {
        return "vps" + crypto.digest(String.join(":", "wechat-virtual-sandbox", config.appId, config.offerId,
            actor.id(), order.id, request)).substring(0, 29);
    }

    private static int intField(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isIntegralNumber() && value.canConvertToInt() ? value.intValue() : -1;
    }
}
