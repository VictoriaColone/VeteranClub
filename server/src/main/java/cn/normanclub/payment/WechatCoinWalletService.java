package cn.normanclub.payment;

import cn.normanclub.auth.WechatLoginService;
import cn.normanclub.jobs.TaskService;
import cn.normanclub.payment.WechatCoinWalletMapper.Recharge;
import cn.normanclub.security.AbuseService;
import cn.normanclub.security.Actor;
import cn.normanclub.security.Crypto;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static cn.normanclub.common.ApiException.require;

@Service
class WechatCoinWalletService {
    private final WechatCoinWalletMapper store;
    private final WechatVirtualPaymentMapper users;
    private final WechatVirtualPaymentProvider provider;
    private final WechatLoginService login;
    private final Crypto crypto;
    private final TaskService tasks;
    private final AbuseService abuse;
    private final Clock clock;
    private final TransactionTemplate tx;

    WechatCoinWalletService(WechatCoinWalletMapper store, WechatVirtualPaymentMapper users,
            WechatVirtualPaymentProvider provider, WechatLoginService login, Crypto crypto,
            TaskService tasks, AbuseService abuse, Clock clock, PlatformTransactionManager manager) {
        this.store=store; this.users=users; this.provider=provider; this.login=login; this.crypto=crypto;
        this.tasks=tasks; this.abuse=abuse; this.clock=clock; this.tx=new TransactionTemplate(manager);
    }

    boolean enabled() { return provider.checkoutEnabled(); }

    long balance(Actor actor, String code, String ip) {
        return provider.queryBalance(provider.verifyCode(actor,code),ip);
    }

    Map<String,Object> create(Actor actor, int coins, String code, String key) {
        require(enabled(),503,"小程序金币充值暂未开放");
        require(coins>=1 && coins<=1000,400,"单笔充值支持 1 至 1000 金币");
        require(key!=null && key.matches("[A-Za-z0-9_-]{8,80}"),400,"需要有效的 Idempotency-Key");
        var identity=provider.verifyCode(actor,code);
        String hash=Crypto.sha256(key);
        return tx.execute(state->{
            require(actor.id().equals(users.lockUser(actor.id())),403,"账号不可用");
            require(Crypto.equal(login.miniOpenId(actor),identity.openId()),403,"小程序绑定身份已变化");
            Recharge row=store.byKey(actor.id(),hash);
            if (row==null) {
                row=new Recharge(); row.id="W"+Crypto.id("").substring(1); row.userId=actor.id(); row.requestHash=hash;
                row.appId=provider.appId(); row.offerId=provider.offerId(); row.openidCipher=crypto.encrypt(identity.openId());
                row.coins=coins; row.status="pending"; row.createdAt=clock.millis(); store.insert(row);
            } else {
                require(row.coins==coins,409,"请为不同的充值数量使用新的请求标识");
                identity(row,identity.openId());
            }
            var result=view(row);
            if ("pending".equals(row.status)) result.put("clientParams",provider.signRecharge(row.id,coins*100,identity));
            return result;
        });
    }

    List<Map<String,Object>> recent(Actor actor) {
        return store.recent(actor.id()).stream().map(WechatCoinWalletService::view).toList();
    }

    Map<String,Object> detail(Actor actor, String id) {
        Recharge row=find(id);
        require(Crypto.equal(row.userId,actor.id()),404,"充值单不存在");
        if ("pending".equals(row.status) || "paid".equals(row.status)) {
            String openId=login.miniOpenId(actor); identity(row,openId);
            abuse.limit("coin-wallet-query",actor.id(),30,60_000);
            row=observe(row,openId);
        }
        return view(row);
    }

    void confirm(String id,String openId,int coins,Integer actualFen,String attach) {
        Recharge row=find(id); identity(row,openId);
        require(coins==row.coins && (actualFen==null || actualFen==100 || actualFen==coins*100)
                && (attach==null || Crypto.equal(id,attach)),409,"微信充值通知与原单不符");
        Recharge observed="pending".equals(row.status) ? observe(row,openId) : row;
        require(List.of("paid","refunded","review").contains(observed.status) && observed.channelOrderId!=null,
                409,"微信充值结果仍待确认");
    }

    void refund(String id,String openId,String refundId,Integer fen,boolean success,String wxOrderId) {
        Recharge row=find(id); identity(row,openId);
        if (!success) return;
        require(fen!=null && fen>0 && refundId!=null && wxOrderId!=null,400,"退款通知不完整");
        if ("refunded".equals(row.status) && Crypto.equal(refundId,row.cashRefundId)
                && Crypto.equal(wxOrderId,row.channelOrderId) && fen==row.coins*100) return;
        // A refund may arrive before the purchase push. Verify both original and refund transactions.
        var original=provider.queryRecharge(id,openId,row.coins*100);
        var refund=provider.queryExternalRefund(refundId,openId,fen);
        require("refunded".equals(refund.status()) && Crypto.equal(refund.transactionId(),refundId),409,"微信现金退款仍待确认");
        require("paid".equals(original.status()) && original.transactionId()!=null,409,"微信原充值单仍待确认");
        tx.executeWithoutResult(state->{
            Recharge locked=store.lock(id);
            if (locked.channelOrderId==null) locked.channelOrderId=original.transactionId();
            if (!Crypto.equal(original.transactionId(),wxOrderId) || fen!=locked.coins*100 || original.remainingFee()!=0
                    || (locked.channelOrderId!=null && !Crypto.equal(locked.channelOrderId,wxOrderId))
                    || (locked.cashRefundId!=null && !Crypto.equal(locked.cashRefundId,refundId))) {
                review(locked,refundId,"退款范围或关联需核对，微信退款单 "+refundId+"，金额 "+fen+" 分");
            } else {
                locked.status="refunded"; locked.channelOrderId=wxOrderId; locked.cashRefundId=refundId; store.update(locked);
                tasks.resolveReview("COIN_WALLET_REFUND_REVIEW",locked.id);
            }
        });
    }

    private Recharge observe(Recharge row,String openId) {
        var result=provider.queryRecharge(row.id,openId,row.coins*100);
        if ("pending".equals(result.status()) || "not_created".equals(result.status())) return store.get(row.id);
        require("closed".equals(result.status()) || ("paid".equals(result.status()) && result.transactionId()!=null),502,"充值状态待核对");
        return tx.execute(state->{
            Recharge locked=store.lock(row.id);
            if ("pending".equals(locked.status)) {
                locked.status=result.status(); locked.channelOrderId=result.transactionId(); store.update(locked);
            }
            if ("paid".equals(locked.status) && "paid".equals(result.status()) && result.remainingFee()>=0
                    && result.remainingFee()<locked.coins*100) {
                locked.status="review"; store.update(locked);
                tasks.flagReview("COIN_WALLET_REFUND_REVIEW",locked.id,"原微信充值单显示已退金额，请核对现金退款通知");
            }
            return locked;
        });
    }

    private void review(Recharge row,String refundId,String detail) {
        if (!"refunded".equals(row.status)) row.status="review";
        store.update(row);
        tasks.flagReview("COIN_WALLET_REFUND_REVIEW",Crypto.sha256(refundId).substring(0,40),"充值单 "+row.id+"，"+detail);
    }

    private Recharge find(String id) {
        require(isWalletId(id),400,"无效充值单号"); Recharge row=store.get(id);
        require(row!=null,404,"充值单不存在"); return row;
    }

    static boolean isWalletId(String id) { return id!=null && id.matches("W[a-f0-9]{31}"); }

    private void identity(Recharge row,String openId) {
        require(provider.enabled() && Crypto.equal(row.appId,provider.appId()) && Crypto.equal(row.offerId,provider.offerId()),
                503,"原充值渠道暂不可用");
        require(Crypto.equal(crypto.decrypt(row.openidCipher),openId),403,"充值微信身份不匹配");
    }

    private static Map<String,Object> view(Recharge row) {
        Map<String,Object> out=new LinkedHashMap<>(); out.put("id",row.id); out.put("coins",row.coins);
        out.put("status",row.status); out.put("createdAt",row.createdAt); return out;
    }
}
