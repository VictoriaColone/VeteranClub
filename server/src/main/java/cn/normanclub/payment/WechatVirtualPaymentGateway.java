package cn.normanclub.payment;

import cn.normanclub.auth.WechatLoginService.MiniPaymentIdentity;
import cn.normanclub.business.Rows.Payment;
import cn.normanclub.business.Rows.Refund;
import cn.normanclub.common.ApiException;
import cn.normanclub.security.AbuseService;
import cn.normanclub.security.Actor;
import cn.normanclub.security.Crypto;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.scheduling.annotation.Scheduled;
import static cn.normanclub.common.ApiException.require;

@Component
public class WechatVirtualPaymentGateway implements PaymentGateway {
    public static final String CHANNEL = "wechat_virtual";
    private static final int FEN_PER_COIN = 100;
    private static final long REQUEST_LEASE_MS = 30_000;
    private static final long REFUND_KEY_RETENTION_MS = Duration.ofDays(1).toMillis();
    private static final int MAX_REFUND_KEYS = 1024;
    private final WechatVirtualPaymentProvider provider;
    private final WechatVirtualPaymentMapper store;
    private final Crypto crypto;
    private final Clock clock;
    private final Map<String,RefundCredential> refundKeys = new LinkedHashMap<>(16,0.75f,true);

    WechatVirtualPaymentGateway(WechatVirtualPaymentProvider provider, WechatVirtualPaymentMapper store, Crypto crypto, Clock clock) {
        this.provider = provider;
        this.store = store;
        this.crypto = crypto;
        this.clock = clock;
    }

    @Override public String channel() { return CHANNEL; }
    @Override public boolean configured() { return provider.enabled(); }
    @Override public String merchantId() { return provider.offerId(); }
    @Override public String checkoutUnavailableReason() {
        return provider.checkoutEnabled() ? null : "小程序金币支付尚未开放";
    }

    void serializeRecharge(String userId) {
        require(userId.equals(store.lockUser(userId)), 403, "账号不可用");
    }

    public static int coins(int amount) {
        require(amount > 0 && amount % FEN_PER_COIN == 0, 409, "小程序金币只支持整元金额，1 金币等于 1 元");
        return amount / FEN_PER_COIN;
    }

    Map<String, Object> prepare(Payment payment, Actor actor, String code, String clientIp, boolean initial) {
        int required = coins(payment.amount);
        var identity = authorize(payment, actor, code, initial);
        if ("unknown".equals(payment.status)) return debitPending(required);
        String ip = AbuseService.literal(clientIp);
        var recharge = store.pendingRecharge(payment.userId);
        long balance = provider.queryBalance(identity, ip);
        String rechargeState = null;
        if (recharge != null) {
            var prior = store.context(recharge.paymentId);
            if (prior == null || !Crypto.equal(prior.appId, provider.appId()) || !Crypto.equal(prior.offerId, provider.offerId())
                || !Crypto.equal(crypto.decrypt(prior.openidCipher), identity.openId())) {
                if (balance >= required) return details("debit", required, balance);
                throw new ApiException(409, "原充值单属于此前的微信身份，请先联系客服核对充值状态");
            }
            try {
                rechargeState = observeRecharge(recharge, identity.openId());
            } catch (ApiException unavailable) {
                if (balance >= required) return details("debit", required, balance);
                throw unavailable;
            }
        }
        if (recharge != null && "paid".equals(recharge.status) && balance >= recharge.targetCoins) {
            if (store.observeCredit(recharge.id) == 1) recharge.status = "credited";
            else recharge.status = store.recharge(recharge.id).status;
        }
        if (balance >= required) return details("debit", required, balance);
        if (recharge != null && "not_created".equals(rechargeState)) {
            return rechargeParameters(recharge, identity, required, balance);
        }
        if (recharge != null && ("pending".equals(recharge.status) || "paid".equals(recharge.status))) {
            var pending = details("recharge_pending", required, balance);
            pending.put("rechargeId", recharge.id);
            return pending;
        }
        var next = new WechatVirtualPaymentMapper.Recharge();
        next.id = "C" + Crypto.id("").substring(1);
        next.paymentId = payment.id;
        next.amount = Math.multiplyExact(Math.toIntExact(required - balance), FEN_PER_COIN);
        next.targetCoins = required;
        next.createdAt = clock.millis();
        var params = rechargeParameters(next, identity, required, balance);
        store.insertRecharge(next);
        return params;
    }

    private Map<String,Object> rechargeParameters(WechatVirtualPaymentMapper.Recharge recharge, MiniPaymentIdentity identity,
                                                   int required, long balance) {
        var params = details("recharge", required, balance);
        params.put("rechargeId", recharge.id);
        params.put("rechargeCoins", coins(recharge.amount));
        params.putAll(provider.signRecharge(recharge.id, recharge.amount, identity));
        return params;
    }

    static Map<String, Object> debitPending(int required) {
        // No profile or balance should be inferred before a disputed debit has been confirmed.
        return Map.of("kind", "debit_pending", "requiredCoins", required, "balanceCoins", 0, "shortageCoins", 0);
    }

    private Map<String, Object> details(String kind, int required, long balance) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("kind", kind);
        values.put("requiredCoins", required);
        values.put("balanceCoins", balance);
        values.put("shortageCoins", Math.max(0, required - balance));
        return values;
    }

    MiniPaymentIdentity authorize(Payment payment, Actor actor, String code, boolean initial) {
        var identity = provider.verifyCode(actor, code);
        if (!initial) {
            requireOpenId(payment, identity.openId());
            return identity;
        }
        var context = new WechatVirtualPaymentMapper.Context();
        context.paymentId = payment.id;
        context.appId = provider.appId();
        context.offerId = provider.offerId();
        context.openidCipher = crypto.encrypt(identity.openId());
        store.insert(context);
        return identity;
    }

    record Claim(long lease, String ip) { }

    Claim claimDebit(Payment payment, String clientIp) {
        var context = context(payment);
        long now = clock.millis(), lease = now + REQUEST_LEASE_MS;
        String ip = context.debitIpCipher == null ? AbuseService.literal(clientIp) : crypto.decrypt(context.debitIpCipher);
        require(store.claimDebit(payment.id, crypto.encrypt(ip), now, lease) == 1,
            409, "金币扣减正在确认，请稍后重新获取结果");
        return new Claim(lease, ip);
    }

    Claim claimRefund(Payment payment, Refund refund, String clientIp) {
        var context = context(payment);
        long now = clock.millis(), lease = now + REQUEST_LEASE_MS;
        String ip = context.refundIpCipher == null ? AbuseService.literal(clientIp) : crypto.decrypt(context.refundIpCipher);
        require(store.claimRefund(payment.id, refund.id, crypto.encrypt(ip), now, lease) == 1,
            409, "金币退款正在确认，请稍后重试");
        return new Claim(lease, ip);
    }

    record RefundCredential(String cipher,String clientIp,long discardAt) { }

    void rememberRefundKey(Payment payment,MiniPaymentIdentity identity,String clientIp) {
        requireOpenId(payment,identity.openId());
        require(identity.sessionKey()!=null&&!identity.sessionKey().isBlank(),409,"微信登录凭证不可用");
        var credential=new RefundCredential(crypto.encrypt(identity.sessionKey()),
            AbuseService.literal(clientIp),clock.millis()+REFUND_KEY_RETENTION_MS);
        synchronized(this){
            refundKeys.put(payment.id,credential);
            if(refundKeys.size()>MAX_REFUND_KEYS)refundKeys.remove(refundKeys.keySet().iterator().next());
        }
    }

    synchronized RefundCredential refundKey(String paymentId) {
        var cached=refundKeys.get(paymentId);
        if(cached!=null&&cached.discardAt()<=clock.millis()){
            refundKeys.remove(paymentId);
            return null;
        }
        return cached;
    }

    synchronized void forgetRefundKey(Payment payment,RefundCredential credential) {
        if(credential==null)refundKeys.remove(payment.id);
        else refundKeys.remove(payment.id,credential);
    }

    @Scheduled(fixedDelay=60_000) synchronized void discardRefundKeys() {
        long now=clock.millis();
        refundKeys.values().removeIf(key->key.discardAt()<=now);
    }

    MiniPaymentIdentity refundIdentity(Payment payment,RefundCredential credential) {
        String openId=crypto.decrypt(context(payment).openidCipher);
        if(!provider.matchesBinding(payment.userId,openId))return null;
        return new MiniPaymentIdentity(openId,crypto.decrypt(credential.cipher()));
    }

    MiniPaymentIdentity refreshRefundIdentity(Actor actor,String code) { return provider.verifyCode(actor,code); }

    boolean matchesOriginalIdentity(Payment payment,MiniPaymentIdentity identity) {
        var original=store.context(payment.id);
        return original!=null&&Crypto.equal(original.appId,provider.appId())&&Crypto.equal(original.offerId,provider.offerId())
            &&Crypto.equal(crypto.decrypt(original.openidCipher),identity.openId());
    }

    void releaseRefund(Payment payment,Claim claim) {
        require(store.finishRefund(payment.id,claim.lease())==1,409,"退款处理位置已变化");
    }

    boolean refundOutcomeMayBeUnknown(Payment payment) {
        return context(payment).refundLeaseUntil!=null;
    }

    WechatVirtualPaymentProvider.CoinResult debit(Payment payment, Claim claim, MiniPaymentIdentity identity) {
        return provider.debit(payment.id, payment.amount, claim.ip(), identity);
    }

    WechatVirtualPaymentProvider.CoinResult refund(Payment payment, Refund refund, Claim claim, MiniPaymentIdentity identity) {
        return provider.cancelDebit(payment.id, merchantRefundId(refund.id), refund.amount, claim.ip(), identity);
    }

    boolean finishDebit(Payment payment, Claim claim) { return store.finishDebit(payment.id, claim.lease()) == 1; }

    VerifiedPayment verifiedDebit(Payment payment, String reference) {
        require(Crypto.equal(payment.id, reference), 502, "微信金币扣减流水与订单不一致");
        return new VerifiedPayment(CHANNEL, payment.id, "xpay:" + reference, merchantId(), payment.amount, "CNY", "coin:" + reference);
    }

    RefundStatus verifiedRefund(Refund refund, String reference) {
        require(Crypto.equal(merchantRefundId(refund.id), reference), 502, "微信金币退还流水与本地申请不一致");
        return new RefundStatus("refunded", refund.id, "xpay:" + reference, refund.amount);
    }

    WechatVirtualPaymentMapper.Recharge recharge(String id) {
        require(id != null && id.matches("C[a-f0-9]{31}"), 400, "小程序充值单号无效");
        return store.recharge(id);
    }

    boolean reconcileRecharge(WechatVirtualPaymentMapper.Recharge recharge, String openId) {
        return Set.of("paid", "credited", "refunded").contains(observeRecharge(recharge, openId));
    }

    private String observeRecharge(WechatVirtualPaymentMapper.Recharge recharge, String openId) {
        if (!"pending".equals(recharge.status)) return recharge.status;
        var result = provider.queryRecharge(recharge.id, openId, recharge.amount);
        if (Set.of("pending", "not_created").contains(result.status())) return result.status();
        require("closed".equals(result.status()) || "paid".equals(result.status()), 502, "小程序充值尚待核对");
        if (store.resolveRecharge(recharge.id, result.status(), result.transactionId()) == 1) recharge.status = result.status();
        else recharge.status = store.recharge(recharge.id).status;
        return recharge.status;
    }

    boolean verifyCashRefund(String openId, String wxRefundId, int amount) {
        var result = provider.queryExternalRefund(wxRefundId, openId, amount);
        return "refunded".equals(result.status()) && Crypto.equal(wxRefundId, result.transactionId());
    }

    boolean flagCashRefund(String rechargeId, String refundId) { return store.flagCashRefund(rechargeId, refundId) == 1; }

    void requireOpenId(Payment payment, String expected) {
        var context = context(payment);
        require(Crypto.equal(crypto.decrypt(context.openidCipher), expected), 403, "小程序付款身份不匹配");
    }

    private static String merchantRefundId(String refundId) {
        require(refundId != null && refundId.matches("RF_[a-f0-9]{32}"), 409, "小程序退款单号无效");
        return refundId.substring(3);
    }

    private WechatVirtualPaymentMapper.Context context(Payment payment) {
        var context = store.context(payment.id);
        require(configured() && context != null && Crypto.equal(context.appId, provider.appId())
            && Crypto.equal(context.offerId, provider.offerId()), 503, "原小程序支付配置暂不可用");
        return context;
    }

    @Override public Map<String, Object> create(Payment payment) {
        throw new ApiException(409, "请在小程序重新授权付款");
    }

    @Override public VerifiedPayment verify(Map<String, String> headers, byte[] body) {
        throw new ApiException(400, "金币支付只接收小程序扣减结果");
    }

    @Override public Status query(Payment payment) { return new Status("pending", null); }
    @Override public Status close(Payment payment) { return new Status("pending", null); }
    @Override public RefundStatus refund(Refund refund, Payment payment) {
        throw new ApiException(409, "金币退还需要原小程序付款身份");
    }
}
