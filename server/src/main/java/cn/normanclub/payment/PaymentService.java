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
        Inputs inputs = new Inputs(body, "channel", "code");
        String channel = inputs.text("channel", 1, 24);
        boolean virtualRequested = WechatVirtualPaymentGateway.CHANNEL.equals(channel);
        require(virtualRequested || !inputs.has("code"), 400, "含有不支持的参数");
        PaymentGateway gateway = gateway(channel);
        require(!(gateway instanceof WechatGateway) || !actor.bearer(), 400, "请使用网页收银台付款");
        require(!virtualRequested || actor.bearer(), 400, "请在微信小程序内付款");
        require(requestKey!=null&&requestKey.matches("[A-Za-z0-9_-]{8,80}"),400,"需要有效的 Idempotency-Key");
        if (virtualRequested) virtualGateway().serializeRecharge(actor.id());
        Order o=orders.lock(Inputs.identifier(orderId));require(o!=null,404,"订单不存在");require(o.bossId.equals(actor.id()),403,"只能支付自己的订单");
        Payment prior=db.paymentRequest(actor.id(),requestKey);
        if(prior!=null){
            require(prior.orderId.equals(o.id)&&prior.channel.equals(channel),409,"请求号已经用于其他支付");
            if (!virtualRequested) return view(prior);
            if (!"pending".equals(prior.status)) return virtualView(prior, actor);
        }
        String unavailable = gateway.checkoutUnavailableReason(channel);
        require(unavailable == null, 503, unavailable);
        require(o.status.equals("unpaid")&&o.expiresAt>clock.millis(),409,"订单已关闭或支付超时");
        if (gateway instanceof WechatGateway || virtualRequested) require(o.expiresAt > clock.millis() + 65_000,409,"剩余付款时间不足，请重新下单");
        if(o.productId!=null){Product product=catalog.lockProduct(o.productId);require(product!=null&&product.active,409,"商品已下架或不存在");}
        if(o.preferredPlayerId!=null){
            require(o.productId!=null,409,"请使用平台商品重新发起指定招募");
            services.lockInvitee(o.preferredPlayerId,actor.id(),o.serviceType,o.gameId);
        }
        Payment active=db.payments(o.id).stream().filter(p->Set.of("creating","pending","unknown").contains(p.status)).findFirst().orElse(null);
        if (virtualRequested && active != null && channel.equals(active.channel)) {
            if ("unknown".equals(active.status)) return virtualView(active, actor);
            require("pending".equals(active.status), 409, "金币扣款结果尚待确认");
            return prepareVirtual(active, actor, inputs, clientIp, false);
        }
        require(active==null,409,"订单已有支付尝试，请先查询结果，勿重复支付");
        Payment p=new Payment();
        if (channel.equals("wechat_h5")) p.clientParams = json.writeValueAsString(Map.of("payerClientIp", AbuseService.literal(clientIp)));
        p.id=Crypto.id("");p.orderId=o.id;p.userId=actor.id();p.channel=channel;p.requestKey=requestKey;p.amount=o.amount;p.currency="CNY";p.status="creating";p.createdAt=clock.millis();p.updatedAt=p.createdAt;db.insertPayment(p);
        if (virtualRequested) return prepareVirtual(p, actor, inputs, clientIp, true);
        tasks.enqueue("PAYMENT_CREATE",p.id,clock.millis());
        // Reconcile even if prepay reached WeChat but its response was lost.
        if (gateway instanceof WechatGateway) tasks.enqueue("PAYMENT_QUERY",p.id,p.createdAt + 10_000);
        return view(p);
    }
    private Map<String,Object> prepareVirtual(Payment payment, Actor actor, Inputs inputs, String clientIp, boolean initial) {
        var params = virtualGateway().prepare(payment, actor, inputs.text("code",1,256), clientIp, initial);
        payment.status = "pending";
        payment.updatedAt = clock.millis();
        db.updatePayment(payment);
        var response = virtualView(payment, actor);
        response.put("clientParams", params);
        return response;
    }
    public List<Map<String,Object>> attempts(Actor actor,String id){
        actor.user();
        var order=orders.order(Inputs.identifier(id));
        require(order!=null,404,"订单不存在");
        require(order.bossId.equals(actor.id()),403,"无权查看支付记录");
        var history=db.payments(id);
        boolean showCheckout=history.stream().anyMatch(this::hasCheckout)&&identities.canOrder(actor.id());
        return history.stream().map(p->WechatVirtualPaymentGateway.CHANNEL.equals(p.channel)
            ? virtualView(p, actor) : view(p,showCheckout)).toList();
    }
    public Map<String,Object> get(Actor actor,String id){
        Payment payment=db.payment(Inputs.identifier(id));
        require(payment!=null,404,"支付尝试不存在");
        require(actor.staff()||payment.userId.equals(actor.id()),403,"无权查看支付记录");
        if (WechatVirtualPaymentGateway.CHANNEL.equals(payment.channel)) return virtualView(payment, actor);
        boolean showCheckout=!actor.staff()&&hasCheckout(payment)&&identities.canOrder(actor.id());
        return view(payment,showCheckout);
    }
    private Map<String,Object> virtualView(Payment payment, Actor actor) {
        var response = view(payment, false);
        if (actor.bearer() && !actor.staff() && payment.userId.equals(actor.id())) {
            var order = orders.order(payment.orderId);
            if ("unknown".equals(payment.status)) {
                boolean retryable = order != null && "unpaid".equals(order.status) && order.expiresAt > clock.millis() + 30_000;
                response.put("virtualAction", retryable ? "debit_pending" : "debit_review");
            }
            if ("paid".equals(payment.status) && order != null && payment.id.equals(order.paymentId)
                && "processing".equals(order.refundStatus) && order.refundId != null) {
                var refund = db.refundRequest(order.refundId);
                if (refund != null && payment.id.equals(refund.paymentId) && "processing".equals(refund.status)) {
                    response.put("virtualRefundCoins", WechatVirtualPaymentGateway.coins(refund.amount));
                }
            }
        }
        return response;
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
        if (WechatVirtualPaymentGateway.CHANNEL.equals(p.channel)) {
            require(Set.of("unknown","paid","late_paid","duplicate_paid").contains(p.status),409,"原金币扣减请求尚未记录");
        }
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

    private Payment virtualPayment(String paymentId) {
        Payment payment = db.payment(Inputs.identifier(paymentId));
        require(payment != null && WechatVirtualPaymentGateway.CHANNEL.equals(payment.channel), 404, "小程序付款单不存在");
        return payment;
    }

    private WechatVirtualPaymentGateway virtualGateway() {
        return (WechatVirtualPaymentGateway) gateway(WechatVirtualPaymentGateway.CHANNEL);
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
        Refund refund=db.refundRequest(id);if(refund==null||!refund.status.equals("processing"))return true;Payment p=db.payment(refund.paymentId);PaymentGateway gateway=gateway(p.channel);require(gateway.configured(),503,"退款渠道未配置");
        if (WechatVirtualPaymentGateway.CHANNEL.equals(p.channel)) return processVirtualRefund(p,refund);
        PaymentGateway.RefundStatus state=gateway.refund(refund,p);if(!"refunded".equals(state.state()))return false;
        settleVerifiedRefund(refund,state);
        return true;
    }

    public Map<String,Object> debitVirtual(Actor actor, String paymentId, Map<String,Object> body, String clientIp) {
        actor.user();
        identities.requireOrdering(actor);
        Payment snapshot = virtualOwner(actor, paymentId);
        if ("paid".equals(snapshot.status)) return virtualView(snapshot, actor);
        var virtual = virtualGateway();
        var identity = virtual.authorize(snapshot, actor, new Inputs(body,"code").text("code",1,256), false);
        var request = tx.execute(status -> {
            Order order = orders.lock(snapshot.orderId);
            Payment current = db.lockPayment(snapshot.id);
            if ("paid".equals(current.status)) return null;
            require(Set.of("pending","unknown").contains(current.status) && "unpaid".equals(order.status)
                && order.expiresAt > clock.millis(), 409, "订单已关闭或金币扣款结果需要财务核对");
            require(order.expiresAt > clock.millis() + 30_000, 409, "剩余支付时间不足，订单将关闭或进入财务核对");
            require(virtual.checkoutUnavailableReason() == null, 503, "小程序金币支付暂未开放");
            require(current.amount == order.amount, 409, "订单价格已变化");
            WechatVirtualPaymentGateway.coins(current.amount);
            Payment other = db.payments(order.id).stream().filter(p -> !p.id.equals(current.id)
                && Set.of("creating","pending","unknown").contains(p.status)).findFirst().orElse(null);
            require(other == null, 409, "订单已有其他付款待确认");
            if (order.productId != null) {
                var product = catalog.lockProduct(order.productId);
                require(product != null && product.active, 409, "商品已下架或不存在");
            }
            if (order.preferredPlayerId != null) services.lockInvitee(order.preferredPlayerId, actor.id(), order.serviceType, order.gameId);
            boolean retry = "unknown".equals(current.status);
            var claim = virtual.claimDebit(current, clientIp);
            current.status = "unknown";
            current.updatedAt = clock.millis();
            db.updatePayment(current);
            return new VirtualDebitRequest(current, claim, retry);
        });
        if (request == null) return virtualView(db.payment(snapshot.id), actor);
        try {
            var result = virtual.debit(request.payment(), request.claim(), identity);
            if ("paid".equals(result.status())) {
                acceptInTransaction(request.payment(), virtual.verifiedDebit(request.payment(), result.reference()));
                virtual.rememberRefundKey(request.payment(),identity,request.claim().ip());
                tasks.resolveReview("VIRTUAL_DEBIT_REVIEW", snapshot.id);
            } else if ("insufficient".equals(result.status()) && !request.retry()) {
                tx.executeWithoutResult(status -> {
                    orders.lock(snapshot.orderId);
                    Payment current = db.lockPayment(snapshot.id);
                    if ("unknown".equals(current.status) && virtual.finishDebit(current, request.claim())) {
                        current.status = "pending";
                        current.updatedAt = clock.millis();
                        db.updatePayment(current);
                    }
                });
                throw new ApiException(409, "金币余额已变动，请重新查询充值或付款方式");
            } else {
                noteVirtualDebitReview(snapshot.id);
            }
        } catch (ApiException failure) {
            if ("unknown".equals(db.payment(snapshot.id).status)) noteVirtualDebitReview(snapshot.id);
            throw failure;
        }
        var current = db.payment(snapshot.id);
        var response = virtualView(current, actor);
        if ("unknown".equals(current.status)) {
            response.put("clientParams", WechatVirtualPaymentGateway.debitPending(WechatVirtualPaymentGateway.coins(current.amount)));
        }
        return response;
    }

    private record VirtualDebitRequest(Payment payment, WechatVirtualPaymentGateway.Claim claim, boolean retry) { }

    private void noteVirtualDebitReview(String paymentId) {
        tasks.flagReview("VIRTUAL_DEBIT_REVIEW", paymentId, "金币扣减结果待核对，请使用原扣减单号");
    }

    public Map<String,Object> refundVirtual(Actor actor, String paymentId, Map<String,Object> body, String clientIp) {
        Payment snapshot = virtualOwner(actor, paymentId);
        require("paid".equals(snapshot.status), 409, "原金币付款尚未确认");
        var order = orders.order(snapshot.orderId);
        if (order != null && snapshot.id.equals(order.paymentId) && "refunded".equals(order.refundStatus)) {
            return virtualView(snapshot, actor);
        }
        var virtual = virtualGateway();
        require(order!=null&&snapshot.id.equals(order.paymentId)&&"processing".equals(order.refundStatus)
            &&order.refundId!=null,409,"退款须先由平台审核");
        var refund=db.refundRequest(order.refundId);
        require(refund!=null&&snapshot.id.equals(refund.paymentId)&&"processing".equals(refund.status),409,"退款申请状态待核对");
        if(!tasks.virtualRefundOnHold(refund.id)){
            var identity=virtual.authorize(snapshot,actor,new Inputs(body,"code").text("code",1,256),false);
            virtual.rememberRefundKey(snapshot,identity,clientIp);
            tasks.wakeRefund(refund.id);
        }
        return virtualView(snapshot,actor);
    }

    public Map<String,Boolean> virtualRefundSession(Actor actor) {
        actor.user();
        require(actor.bearer(),403,"请使用微信小程序");
        var virtual=virtualGateway();
        boolean refresh=virtual.configured()&&db.resumableVirtualRefunds(actor.id()).stream()
            .anyMatch(refund->virtual.refundKey(refund.paymentId)==null);
        return Map.of("refreshRequired",refresh);
    }

    public Map<String,Boolean> refreshVirtualRefundSession(Actor actor,Map<String,Object> body,String clientIp) {
        actor.user();
        require(actor.bearer(),403,"请使用微信小程序");
        String code=new Inputs(body,"code").text("code",1,256);
        var virtual=virtualGateway();
        var refunds=db.resumableVirtualRefunds(actor.id());
        if(!virtual.configured()||refunds.isEmpty())return Map.of("refreshRequired",false);
        var identity=virtual.refreshRefundIdentity(actor,code);
        for(var refund:refunds){
            var payment=db.payment(refund.paymentId);
            if(payment!=null&&virtual.matchesOriginalIdentity(payment,identity)){
                virtual.rememberRefundKey(payment,identity,clientIp);
                tasks.wakeRefund(refund.id);
            }
        }
        return Map.of("refreshRequired",false);
    }

    private boolean processVirtualRefund(Payment payment,Refund refund) {
        var virtual=virtualGateway();
        if(tasks.virtualRefundOnHold(refund.id))return true;
        var credential=virtual.refundKey(payment.id);
        if(credential==null)return false;
        var request=tx.execute(status->{
            Order order=orders.lock(payment.orderId);
            Refund current=db.lockRefund(refund.id);
            if(order==null||current==null||!"processing".equals(current.status)||tasks.virtualRefundOnHold(refund.id))return null;
            require(payment.userId.equals(order.bossId)&&payment.id.equals(order.paymentId)&&"paid".equals(payment.status)
                &&payment.id.equals(current.paymentId)&&current.id.equals(order.refundId)
                &&"processing".equals(order.refundStatus)&&payment.amount==current.amount,409,"退款与原小程序付款不匹配");
            if(catalog.activeAccount(payment.userId)==0)return null;
            WechatVirtualPaymentGateway.coins(current.amount);
            if(virtual.refundOutcomeMayBeUnknown(payment)){
                // Legacy clients could leave a committed lease without a review after a crash.
                tasks.holdVirtualRefund(current.id);
                virtual.forgetRefundKey(payment,credential);
                return null;
            }
            var identity=virtual.refundIdentity(payment,credential);
            if(identity==null){
                virtual.forgetRefundKey(payment,credential);
                return null;
            }
            var claim=virtual.claimRefund(payment,current,credential.clientIp());
            // Persist the uncertain state before crossing the provider boundary. A lost response must never cause an automatic replay.
            tasks.holdVirtualRefund(current.id);
            return new VirtualRefundRequest(current,claim,identity);
        });
        if(request==null)return true;
        try {
            var result=virtual.refund(payment,request.refund(),request.claim(),request.identity());
            if ("refunded".equals(result.status())) {
                settleVerifiedRefund(request.refund(), virtual.verifiedRefund(request.refund(), result.reference()));
                tasks.resolveReview("VIRTUAL_REFUND_REVIEW", request.refund().id);
                virtual.forgetRefundKey(payment,null);
                return true;
            }
            if(Set.of("processing","session_expired").contains(result.status())){
                if("session_expired".equals(result.status()))virtual.forgetRefundKey(payment,credential);
                tx.executeWithoutResult(status->{
                    orders.lock(payment.orderId);
                    virtual.releaseRefund(payment,request.claim());
                    tasks.resolveReview("VIRTUAL_REFUND_REVIEW",refund.id);
                });
                return false;
            }
        } catch (ApiException failure) {
            // The persisted review remains open until the exact provider result is independently verified.
        }
        virtual.forgetRefundKey(payment,credential);
        return true;
    }

    private record VirtualRefundRequest(Refund refund, WechatVirtualPaymentGateway.Claim claim,
        cn.normanclub.auth.WechatLoginService.MiniPaymentIdentity identity) { }

    private Payment virtualOwner(Actor actor, String paymentId) {
        actor.user();
        Payment payment = virtualPayment(paymentId);
        require(actor.bearer() && payment.userId.equals(actor.id()), 403, "请使用本人微信小程序账号操作");
        return payment;
    }

    @Transactional public void confirmVirtualRecharge(String rechargeId, String openId, int coins, Integer actualFen, String attach) {
        var virtual = virtualGateway();
        var recharge = virtual.recharge(rechargeId);
        require(recharge != null, 404, "小程序充值单不存在");
        Payment payment = virtualPayment(recharge.paymentId);
        virtual.requireOpenId(payment, openId);
        require(coins == WechatVirtualPaymentGateway.coins(recharge.amount) && (actualFen == null || actualFen == 100 || actualFen == recharge.amount)
            && (attach == null || Crypto.equal(recharge.id, attach)), 409, "微信充值与原充值单不匹配");
        require(virtual.reconcileRecharge(recharge, openId), 409, "微信充值结果待渠道确认");
    }

    @Transactional public void confirmVirtualRechargeRefund(String rechargeId, String openId, String wxRefundId,
                                                             Integer actualFen, boolean successful, String wxOrderId) {
        var virtual = virtualGateway();
        var recharge = virtual.recharge(rechargeId);
        require(recharge != null, 404, "小程序充值单不存在");
        Payment payment = virtualPayment(recharge.paymentId);
        virtual.requireOpenId(payment, openId);
        if (!successful) return;
        require(reference(wxRefundId) && reference(wxOrderId) && actualFen != null && actualFen > 0 && actualFen <= recharge.amount,
            400, "小程序充值退款推送无效");
        db.lockPayment(payment.id);
        if (recharge.channelOrderId == null || !Crypto.equal(recharge.channelOrderId, wxOrderId) || actualFen != recharge.amount) {
            String key = "wechat_virtual:cash_refund_review:" + Crypto.sha256(wxRefundId);
            if (db.notificationPayment(key) == null) {
                db.notification(key, payment.id, clock.millis());
                tasks.flagReview("VIRTUAL_CASH_REFUND_REVIEW", recharge.id, "现金充值退款范围或原微信现金单号待人工核对");
                audit.record("系统", "微信现金充值退款待核对", payment.orderId, "充值单 " + recharge.id + " · " + actualFen + " 分");
            }
            return;
        }
        require(virtual.verifyCashRefund(openId, wxRefundId, actualFen), 409, "小程序充值退款待渠道确认");
        if (virtual.flagCashRefund(recharge.id, wxRefundId)) {
            audit.record("系统", "微信现金充值退款", payment.orderId, "充值单 " + recharge.id + " · " + actualFen + " 分");
        }
    }

    private void settleVerifiedRefund(Refund refund, PaymentGateway.RefundStatus state) {
        require(refund.id.equals(state.refundId())&&refund.amount==state.amount()&&reference(state.channelRefundId()),400,"退款结果核验未通过");
        tx.executeWithoutResult(s->{
            Order o=orders.lock(refund.orderId);
            Refund r=db.lockRefund(refund.id);
            if(r.status.equals("refunded"))return;
            require(o.refundStatus.equals("processing") && r.id.equals(o.refundId),409,"退款状态冲突");
            applyRefund(o,r,state.channelRefundId());
        });
    }
    private void applyRefund(Order order, Refund refund, String channelRefundId) {
        refund.status = "refunded";
        refund.channelRefundId = channelRefundId;
        db.updateRefund(refund);
        order.refundStatus = "refunded";
        order.earnings = order.memberCommission ? cn.normanclub.business.CommissionAmounts.total(order, orders.members(order.id))
            : (int)((long)(order.amount - refund.amount) * (10000 - order.commissionBps) / 10000);
        if (refund.amount == order.amount) { order.status = "cancelled"; orders.release(order.id); }
        wallets.refundState(order, orders);
        ledger.credit(order);
        require(orders.update(order) == 1, 409, "订单状态冲突");
        pool.changed();
        services.statusChanged();
        event(order, "渠道退款已确认", refund.reviewNote);
        audit.record("系统", "退款完成", order.id, refund.amount + " 分");
    }
    private void event(Order o,String label,String note){Event e=new Event();e.id=Crypto.id("ev_");e.orderId=o.id;e.at=clock.millis();e.actor="系统";e.label=label;e.note=note;orders.event(e);}
}
