package cn.normanclub.payment;

import java.time.Clock;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import cn.normanclub.business.*;
import cn.normanclub.auth.UserIdentityService;
import cn.normanclub.business.Rows.*;
import cn.normanclub.common.*;
import cn.normanclub.jobs.TaskService;
import cn.normanclub.security.*;
import static cn.normanclub.common.ApiException.require;
import static cn.normanclub.business.Rows.map;

@Service
public class PaymentService {
    private final PublicOrderPool pool;private final Map<String,PaymentGateway> gateways;private final OrderMapper orders;private final LedgerMapper db;private final CatalogMapper catalog;private final CatalogService services;
    private final LedgerService ledger;private final TaskService tasks;private final AuditService audit;private final Clock clock;private final JsonMapper json;private final TransactionTemplate tx;
    private final cn.normanclub.wallet.WalletService wallets;private final UserIdentityService identities;
    public PaymentService(List<PaymentGateway> gateways,OrderMapper orders,LedgerMapper db,CatalogMapper catalog,CatalogService services,LedgerService ledger,TaskService tasks,AuditService audit,Clock clock,JsonMapper json,PlatformTransactionManager manager,PublicOrderPool pool,UserIdentityService identities,cn.normanclub.wallet.WalletService wallets){this.wallets=wallets;this.identities=identities;this.pool=pool;this.gateways=gateways.stream().flatMap(g -> g.channels().stream().map(channel -> Map.entry(channel, g))).collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));this.orders=orders;this.db=db;this.catalog=catalog;this.services=services;this.ledger=ledger;this.tasks=tasks;this.audit=audit;this.clock=clock;this.json=json;tx=new TransactionTemplate(manager);tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);}
    public PaymentGateway gateway(String name){PaymentGateway g=gateways.get(name);require(g!=null,400,"不支持的支付渠道");return g;}
    public List<Map<String,Object>> channels(){
        return gateways.keySet().stream().sorted().map(channel -> {
            String unavailable = gateway(channel).checkoutUnavailableReason(channel);
            return map("channel", channel, "enabled", unavailable == null, "message", unavailable == null ? "可用" : unavailable);
        }).toList();
    }
    @Transactional public Map<String,Object> create(Actor actor,String orderId,Map<String,Object> body,String requestKey){
        return create(actor, orderId, body, requestKey, null);
    }
    @Transactional public Map<String,Object> create(Actor actor,String orderId,Map<String,Object> body,String requestKey,String clientIp){
        actor.user();
        identities.requireOrdering(actor);
        String channel = new Inputs(body, "channel").text("channel", 1, 24);
        PaymentGateway gateway = gateway(channel);
        require(!(gateway instanceof WechatGateway) || !actor.bearer(), 400, "请使用网页收银台付款");
        require(requestKey!=null&&requestKey.matches("[A-Za-z0-9_-]{8,80}"),400,"需要有效的 Idempotency-Key");
        Order o=orders.lock(Inputs.identifier(orderId));require(o!=null,404,"订单不存在");require(o.bossId.equals(actor.id()),403,"只能支付自己的订单");
        Payment prior=db.paymentRequest(actor.id(),requestKey);if(prior!=null){require(prior.orderId.equals(o.id)&&prior.channel.equals(channel),409,"请求号已经用于其他支付");return view(prior);}
        String unavailable = gateway.checkoutUnavailableReason(channel);
        require(unavailable == null, 503, unavailable);
        require(o.status.equals("unpaid")&&o.expiresAt>clock.millis(),409,"订单已关闭或支付超时");
        if (gateway instanceof WechatGateway) require(o.expiresAt > clock.millis() + 65_000,409,"剩余付款时间不足，请重新下单");
        if(o.productId!=null){Product product=catalog.lockProduct(o.productId);require(product!=null&&product.active,409,"商品已下架或不存在");}
        if(o.preferredPlayerId!=null){
            require(o.productId!=null,409,"请使用平台商品重新发起指定招募");
            services.lockInvitee(o.preferredPlayerId,actor.id(),o.serviceType,o.gameId);
        }
        Payment active=db.payments(o.id).stream().filter(p->Set.of("creating","pending","unknown").contains(p.status)).findFirst().orElse(null);
        require(active==null,409,"订单已有支付尝试，请先查询结果，勿重复支付");
        Payment p=new Payment();
        if (channel.equals("wechat_h5")) p.clientParams = json.writeValueAsString(Map.of("payerClientIp", AbuseService.literal(clientIp)));
        p.id=Crypto.id("");p.orderId=o.id;p.userId=actor.id();p.channel=channel;p.requestKey=requestKey;p.amount=o.amount;p.currency="CNY";p.status="creating";p.createdAt=clock.millis();p.updatedAt=p.createdAt;db.insertPayment(p);
        tasks.enqueue("PAYMENT_CREATE",p.id,clock.millis());
        // Reconcile even if prepay reached WeChat but its response was lost.
        if (gateway instanceof WechatGateway) tasks.enqueue("PAYMENT_QUERY",p.id,p.createdAt + 10_000);
        return view(p);
    }
    public List<Map<String,Object>> attempts(Actor actor,String id){
        actor.user();
        var order=orders.order(Inputs.identifier(id));
        require(order!=null,404,"订单不存在");
        require(order.bossId.equals(actor.id()),403,"无权查看支付记录");
        var history=db.payments(id);
        boolean showCheckout=history.stream().anyMatch(this::hasCheckout)&&identities.canOrder(actor.id());
        return history.stream().map(p->view(p,showCheckout)).toList();
    }
    public Map<String,Object> get(Actor actor,String id){
        Payment payment=db.payment(Inputs.identifier(id));
        require(payment!=null,404,"支付尝试不存在");
        require(actor.staff()||payment.userId.equals(actor.id()),403,"无权查看支付记录");
        boolean showCheckout=!actor.staff()&&hasCheckout(payment)&&identities.canOrder(actor.id());
        return view(payment,showCheckout);
    }
    private boolean hasCheckout(Payment p){return p.clientParams!=null&&"pending".equals(p.status);}
    private Map<String,Object> view(Payment p){return view(p,true);}
    private Map<String,Object> view(Payment p,boolean showCheckout){return map("id",p.id,"orderId",p.orderId,"channel",p.channel,"amount",p.amount,"currency",p.currency,"status",p.status,"clientParams",!showCheckout||!hasCheckout(p)?null:json.readValue(p.clientParams,new TypeReference<Map<String,Object>>(){}),"createdAt",p.createdAt);}
    public boolean configuredFor(Payment p){return p!=null&&gateway(p.channel).configured();}
    public Payment payment(String id){return db.payment(id);}
    public Refund refund(String id){return db.lockRefund(id);}
    public void prepare(String id){
        Payment p=db.payment(id);if(p==null||!p.status.equals("creating"))return;
        if(!identities.canOrder(p.userId)){
            // An earlier attempt may already have reached the provider. Reconcile it without issuing a prepay.
            tasks.enqueue("PAYMENT_QUERY",p.id,clock.millis());
            return;
        }
        PaymentGateway gateway=gateway(p.channel);require(gateway.configured(),503,"渠道未配置");
        Map<String,Object> parameters=gateway.create(p);
        tx.executeWithoutResult(status->{Order o=orders.lock(p.orderId);Payment current=db.lockPayment(id);if(current.status.equals("creating")){current.status="pending";current.clientParams=json.writeValueAsString(parameters);current.updatedAt=clock.millis();db.updatePayment(current);tasks.enqueue("PAYMENT_QUERY",id,clock.millis()+5000);}});
    }
    @Transactional public void notify(String channel,Map<String,String> headers,byte[] body){
        PaymentGateway gateway=gateway(channel);require(gateway.configured(),503,"支付渠道尚未接入，当前不会收款");
        require(channel.equals(gateway.channel()),400,"支付通知入口错误");
        var verified=gateway.verify(headers,body);
        validateVerified(verified);
        require(gateway.channels().contains(verified.channel()),400,"支付结果与本次渠道或支付单不匹配");
        acceptVerified(verified);
    }
    private static boolean reference(String value){return value!=null&&!value.isBlank()&&value.length()<=120&&value.chars().noneMatch(Character::isISOControl);}
    private static void validateVerified(PaymentGateway.VerifiedPayment verified){
        require(verified!=null&&reference(verified.paymentId())&&reference(verified.eventId())&&reference(verified.transactionId())&&reference(verified.merchantId())&&verified.amount()>0,400,"支付通知格式无效");
    }
    private static void verifySource(PaymentGateway.VerifiedPayment verified,String channel,String paymentId){
        validateVerified(verified);
        require(Objects.equals(channel,verified.channel())&&(paymentId==null||paymentId.equals(verified.paymentId())),400,"支付结果与本次渠道或支付单不匹配");
    }
    @Transactional public void acceptVerified(PaymentGateway.VerifiedPayment verified){
        validateVerified(verified);
        Payment snapshot=db.payment(Inputs.identifier(verified.paymentId()));require(snapshot!=null,404,"支付尝试不存在");Order o=orders.lock(snapshot.orderId);Payment p=db.lockPayment(snapshot.id);PaymentGateway gateway=gateway(p.channel);
        require(gateway.configured()&&p.channel.equals(verified.channel())&&Crypto.equal(verified.merchantId(),gateway.merchantId())&&verified.amount()==p.amount&&verified.amount()==o.amount&&"CNY".equals(verified.currency())&&Objects.equals(p.currency,verified.currency()),400,"支付通知核验未通过");
        if(p.transactionId!=null)require(p.transactionId.equals(verified.transactionId()),409,"渠道交易号不一致");
        String key=p.channel+":"+verified.eventId();String prior=db.notificationPayment(key);
        if(prior!=null){require(prior.equals(p.id),409,"通知事件已经用于其他支付");return;}
        db.notification(key,p.id,clock.millis());p.clientParams=null;p.transactionId=verified.transactionId();p.merchantId=verified.merchantId();p.updatedAt=clock.millis();
        if(o.paidAt!=null){p.status=Objects.equals(o.paymentId,p.id)?"paid":"duplicate_paid";if(p.status.equals("duplicate_paid"))tasks.enqueue("PAYMENT_EXCEPTION",p.id,clock.millis());db.updatePayment(p);return;}
        if(o.status.equals("cancelled")){p.status="late_paid";db.updatePayment(p);tasks.enqueue("PAYMENT_EXCEPTION",p.id,clock.millis());audit.record("系统","支付异常",o.id,"已关闭订单收到渠道收款，待退款补偿");return;}
        p.status="paid";db.updatePayment(p);o.paidAt=clock.millis();o.paymentId=p.id;o.status="waiting";require(orders.update(o)==1,409,"订单状态冲突");pool.changed();event(o,"渠道支付已确认",null);audit.record("系统","收款确认",o.id,p.channel+" · "+p.amount+" 分");
    }
    public boolean query(String id){
        Payment p=db.payment(id);if(p==null||Set.of("paid","closed","late_paid","duplicate_paid").contains(p.status))return true;
        PaymentGateway gateway=gateway(p.channel);require(gateway.configured(),503,"渠道未配置");PaymentGateway.Status state=gateway.query(p);
        if("paid".equals(state.state())){acceptInTransaction(p,state.payment());return true;}
        if("closed".equals(state.state())){markClosed(p);return true;}
        Order o=orders.order(p.orderId);if(o!=null&&o.expiresAt<=clock.millis()){PaymentGateway.Status closed=gateway.close(p);if("paid".equals(closed.state())){acceptInTransaction(p,closed.payment());return true;}if("closed".equals(closed.state())){markClosed(p);return true;}}
        return false;
    }
    public Map<String,Object> closeAttempt(Actor actor, String id) {
        actor.user();
        Payment p = db.payment(Inputs.identifier(id));
        require(p != null, 404, "支付尝试不存在");
        require(p.userId.equals(actor.id()) && !actor.bearer(), 403, "只能从本人网页账号关闭支付");
        PaymentGateway gateway = gateway(p.channel);
        require(gateway instanceof WechatGateway, 400, "仅支持关闭微信支付尝试");
        if (Set.of("closed", "paid", "late_paid", "duplicate_paid").contains(p.status)) return view(p);
        require("pending".equals(p.status), 409, "正在确认下单结果，请稍后再试");
        PaymentGateway.Status state = gateway.query(p);
        if ("pending".equals(state.state())) state = gateway.close(p);
        if ("paid".equals(state.state())) acceptInTransaction(p, state.payment());
        else if ("closed".equals(state.state())) markClosed(p);
        else throw new ApiException(409, "原付款仍在确认中");
        return get(actor, id);
    }
    private void acceptInTransaction(Payment expected,PaymentGateway.VerifiedPayment payment){verifySource(payment,expected.channel,expected.id);tx.executeWithoutResult(s->acceptVerified(payment));}
    private void markClosed(Payment p){tx.executeWithoutResult(s->{orders.lock(p.orderId);Payment current=db.lockPayment(p.id);if(!Set.of("paid","late_paid","duplicate_paid").contains(current.status)){current.status="closed";current.clientParams=null;current.updatedAt=clock.millis();db.updatePayment(current);}});}
    public boolean processRefund(String id){
        Refund refund=db.lockRefund(id);if(refund==null||!refund.status.equals("processing"))return true;Payment p=db.payment(refund.paymentId);PaymentGateway gateway=gateway(p.channel);require(gateway.configured(),503,"退款渠道未配置");
        PaymentGateway.RefundStatus state=gateway.refund(refund,p);if(!"refunded".equals(state.state()))return false;
        require(id.equals(state.refundId())&&refund.amount==state.amount()&&reference(state.channelRefundId()),400,"退款结果核验未通过");
        tx.executeWithoutResult(s->{Order o=orders.lock(refund.orderId);Refund r=db.lockRefund(id);if(r.status.equals("refunded"))return;require(o.refundStatus.equals("processing"),409,"退款状态冲突");r.status="refunded";r.channelRefundId=state.channelRefundId();db.updateRefund(r);o.refundStatus="refunded";o.earnings=o.memberCommission?cn.normanclub.business.CommissionAmounts.total(o,orders.members(o.id)):(int)((long)(o.amount-r.amount)*(10000-o.commissionBps)/10000);if(r.amount==o.amount){o.status="cancelled";orders.release(o.id);}wallets.refundState(o,orders);ledger.credit(o);require(orders.update(o)==1,409,"订单状态冲突");pool.changed();services.statusChanged();event(o,"渠道退款已确认",r.reviewNote);audit.record("系统","退款完成",o.id,r.amount+" 分");});return true;
    }
    private void event(Order o,String label,String note){Event e=new Event();e.id=Crypto.id("ev_");e.orderId=o.id;e.at=clock.millis();e.actor="系统";e.label=label;e.note=note;orders.event(e);}
}
