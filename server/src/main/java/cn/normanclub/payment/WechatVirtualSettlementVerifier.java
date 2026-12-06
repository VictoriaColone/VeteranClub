package cn.normanclub.payment;

import cn.normanclub.security.Crypto;
import java.time.Clock;
import java.util.Optional;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import static cn.normanclub.common.ApiException.require;

/** Only a cash top-up can have a WeChat settlement record. Coin debits are reconciled locally. */
@Component
public class WechatVirtualSettlementVerifier {
    private final WechatVirtualPaymentConfig config;
    private final WechatVirtualSandboxClient client;
    private final Crypto crypto;
    private final Clock clock;

    WechatVirtualSettlementVerifier(WechatVirtualPaymentConfig config, WechatVirtualSandboxClient client,
        Crypto crypto, Clock clock) {
        this.config = config;
        this.client = client;
        this.crypto = crypto;
        this.clock = clock;
    }

    public record Charge(String id, String appId, String offerId, String openidCipher, String reference, int amount) {
        @Override public String toString() { return "Charge[redacted]"; }
    }

    public record Receipt(String reference, String sourceId, String appId, String offerId, String payerScope,
        long amount, long paidAt, long settledAt) { }

    public boolean enabled() { return config.enabled; }

    public String payerScope(String appId, String offerId, String openidCipher) {
        return digestPayer(appId, offerId, crypto.decrypt(openidCipher));
    }

    public Optional<Receipt> verify(Charge source) {
        require(source.amount()>0 && source.amount()%100==0 && source.reference()!=null, 409, "金币充值记录无效");
        return verifyCash(source.id(),source.appId(),source.offerId(),source.openidCipher(),source);
    }

    /** The caller supplies a recharge ID found in the authenticated, same-payer WeChat export. */
    public Optional<Receipt> verifyHistorical(String id,String appId,String offerId,String openidCipher) {
        return verifyCash(id,appId,offerId,openidCipher,null);
    }

    private Optional<Receipt> verifyCash(String id,String appId,String offerId,String openidCipher,Charge local) {
        if (!enabled() || !config.appId.equals(appId) || !config.offerId.equals(offerId)) return Optional.empty();
        require(id.matches("[CW][a-f0-9]{31}"), 409, "金币充值记录无效");
        var openid = crypto.decrypt(openidCipher);
        require(openid.matches("[A-Za-z0-9_-]{16,128}"), 409, "金币充值身份无效");
        var response = client.queryProduction(config.appId, config.appSecret, config.appKey, openid, id);
        int code = number(response, "errcode");
        if (code == 268490011) return Optional.empty();
        require(code==0, 502, "微信现金充值查单暂不可用");

        var order = response.path("order");
        int type = number(order,"order_type");
        String reference = order.path("wx_order_id").asText("");
        require(id.equals(order.path("order_id").asText()) && number(order,"env_type")==1
            && (type==0 || type==7) && reference.matches("[A-Za-z0-9_-]{1,120}")
            && (local==null || reference.equals(local.reference()))
            && (!order.has("openid") || openid.equals(order.path("openid").asText())), 502,
            "微信现金充值单与本地记录不一致");
        if (number(order,"status")!=4 || number(order,"sett_state")!=2) return Optional.empty();

        long paidAt = epochMillis(order,"paid_time"), settledAt = epochMillis(order,"sett_time");
        int remaining = number(order,"left_fee");
        int platformFee = number(order,"platform_fee_fen"), cpsFee = number(order,"cps_fee_fen");
        int gross = number(order,"paid_fee");
        require(gross>0 && gross%100==0 && number(order,"order_fee")==gross && (local==null || gross==local.amount())
            && remaining>=0 && remaining<=gross && platformFee>=0 && cpsFee>=0
            && settledAt>=paidAt && settledAt<=clock.millis(), 502, "微信结算金额、费用或时间待核对");
        long net = (long)remaining-platformFee-cpsFee;
        if (net<=0) return Optional.empty();
        return Optional.of(new Receipt(reference,id,config.appId,config.offerId,
            digestPayer(config.appId,config.offerId,openid),net,paidAt,settledAt));
    }

    private String digestPayer(String appId, String offerId, String openid) {
        return crypto.digest("xpay-settlement:"+appId+":"+offerId+":"+openid);
    }

    private static int number(JsonNode node, String name) {
        var field = node.path(name);
        return field.isIntegralNumber() && field.canConvertToInt() ? field.intValue() : -1;
    }

    private static long epochMillis(JsonNode node, String name) {
        var field = node.path(name);
        require(field.isIntegralNumber() && field.canConvertToLong() && field.longValue()>0
            && field.longValue()<=Long.MAX_VALUE/1000, 502, "微信结算时间无效");
        return field.longValue()*1000;
    }
}
