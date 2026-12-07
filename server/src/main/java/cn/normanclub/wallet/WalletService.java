package cn.normanclub.wallet;

import java.time.Clock;
import java.time.Duration;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import cn.normanclub.auth.*;
import cn.normanclub.business.*;
import cn.normanclub.business.Rows.*;
import cn.normanclub.common.*;
import cn.normanclub.payment.WechatGateway;
import cn.normanclub.payment.WechatVirtualPaymentGateway;
import cn.normanclub.payment.WechatVirtualPaymentMapper;
import cn.normanclub.payment.WechatVirtualSettlementHistory;
import cn.normanclub.payment.WechatVirtualSettlementVerifier;
import cn.normanclub.security.*;
import static cn.normanclub.common.ApiException.require;
import static cn.normanclub.business.Rows.map;

/** Order-related money mutations lock the order before member profiles. */
@Service
public class WalletService {
    public static final String CHANNEL_BANK="bank";
    public static final String CHANNEL_WECHAT_QR="wechat_qr";
    private static final int MEMBER_FUNDS_PAGE_SIZE=20;
    private static final int VIRTUAL_HOLD_DAYS=3;
    private static final Duration VIRTUAL_HOLD=Duration.ofDays(VIRTUAL_HOLD_DAYS);
    private final WalletMapper db;private final CatalogMapper profiles;private final AuthMapper users;private final UserIdentityMapper identities;
    private final LedgerMapper ledger;private final Crypto crypto;private final Clock clock;private final AuditService audit;private final AbuseService abuse;private final PasswordEncoder passwords;
    private final BankVerificationProvider bankVerifier;
    private final TransactionTemplate walletTransaction;
    private final OrderMapper orders;
    private final WechatVirtualPaymentMapper virtualPayments;
    private final WechatVirtualSettlementVerifier settlementVerifier;
    private final WechatVirtualSettlementHistory settlementHistory;
    public WalletService(WalletMapper db,CatalogMapper profiles,AuthMapper users,UserIdentityMapper identities,LedgerMapper ledger,Crypto crypto,Clock clock,AuditService audit,AbuseService abuse,PasswordEncoder passwords,BankVerificationProvider bankVerifier,PlatformTransactionManager transactions,OrderMapper orders,WechatVirtualPaymentMapper virtualPayments,WechatVirtualSettlementVerifier settlementVerifier,WechatVirtualSettlementHistory settlementHistory){
        this.bankVerifier=bankVerifier;
        walletTransaction=new TransactionTemplate(transactions);
        walletTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.orders=orders;this.virtualPayments=virtualPayments;this.settlementVerifier=settlementVerifier;this.settlementHistory=settlementHistory;
        this.db=db;this.profiles=profiles;this.users=users;this.identities=identities;this.ledger=ledger;this.crypto=crypto;this.clock=clock;this.audit=audit;this.abuse=abuse;this.passwords=passwords;
    }
    private Profile member(Actor a){
        a.user();require(a.playerId()!=null,403,"当前账号没有成员档案");
        Profile p=profiles.lockProfile(a.playerId());require(p!=null&&p.userId.equals(a.id()),403,"无权查看该钱包");
        var user=users.user(a.id());require(user!=null&&!user.disabled,403,"账号不可用");
        require((p.approved&&!profiles.qualifications(p.id).isEmpty())||db.hasWalletObligations(p.id),403,"仅通过考核的服务成员可使用余额钱包");
        return p;
    }
    private void password(Actor a,String password){
        abuse.limit("wallet-password",a.audience()+":"+a.id(),10,300_000);
        String hash;if(a.staff()){var s=users.lockStaff(a.id());require(s!=null&&!s.disabled&&s.role.equals(a.role()),403,"管理账号不可用");hash=s.passwordHash;}
        else {var u=users.user(a.id());require(u!=null&&!u.disabled,403,"账号不可用");hash=users.latestUserPassword(a.id());}
        require(hash!=null&&passwords.matches(password,hash),403,"密码验证未通过；未设置密码请先到账号安全设置");
    }
    public static boolean bankNumber(String value){
        if(value==null||(!value.matches("[0-9]{16,19}")||value.chars().distinct().count()==1))return false;int total=0;boolean twice=false;
        for(int i=value.length()-1;i>=0;i--){int n=value.charAt(i)-'0';if(twice){n*=2;if(n>9)n-=9;}total+=n;twice=!twice;}return total%10==0;
    }
    private String plain(Inputs in,String name,int min,int max){String s=in.text(name,min,max);require(s.chars().noneMatch(Character::isISOControl),400,"字段包含无效字符");return s;}
    public static String bankVerificationStatus(String provider){return BankVerificationProvider.SOURCE.equals(provider)?"verified":"manual_required";}
    private Map<String,Object> bankView(WalletMapper.Bank b){return b==null?null:map("bankName",b.bankName,"lastFour",b.lastFour,"maskedHolder",ResidentIdentity.maskedName(crypto.decrypt(b.holderCipher)),"updatedAt",b.updatedAt,"verification",bankVerificationStatus(b.verificationProvider));}
    @Transactional(isolation=Isolation.READ_COMMITTED) public Map<String,Object> summary(Actor a){
        member(a);var b=db.balance(a.playerId(),clock.millis());
        // Automatic credit is visible while the withdrawal hold is still in effect.
        long balance=b.pending+b.available;
        return map("total",b.total,"balance",balance,"pending",b.pending,"available",b.available,"frozen",b.frozen,"settled",b.paid,"simulation",b.simulation,
            "virtualPending",b.virtualPending,"virtualHolding",b.virtualHolding,"holdHours",0L,"virtualHoldDays",VIRTUAL_HOLD_DAYS,
            "wechatQrConfigured",db.hasWechatPayeeQr(a.playerId()),
            "bank",bankView(db.bank(a.playerId())),"withdrawals",db.withdrawals(a.playerId()).stream().map(this::view).toList(),"entries",db.entries(a.playerId()));
    }
    Map<String,Object> verificationStatus(Actor actor) {
        actor.user();
        return map("enabled", bankVerifier.enabled());
    }

    public Map<String,Object> saveVerifiedBank(Actor actor, Map<String,Object> body) {
        actor.user();
        require(bankVerifier.enabled(), 503, "银行卡核验服务尚未开通");
        var in = new Inputs(body, "holder", "bankName", "bankNumber", "password", "consent");
        var form = bankForm(in);
        String password = in.secret("password", 1, 72);
        var original = walletTransaction.execute(status -> {
            password(actor, password);
            return verificationSnapshot(actor, form);
        });
        abuse.limit("bank-verification-user", actor.id(), 5, 86_400_000);
        String residentId = ResidentIdentity.number(crypto.decrypt(original.identityCipher), clock);
        bankVerifier.verify(form.holder, residentId, form.number);
        return walletTransaction.execute(status -> {
            var current = verificationSnapshot(actor, form);
            require(original.equals(current), 409, "身份或收款账户已变更，请重新核验");
            return saveVerifiedCard(actor, form);
        });
    }

    private record BankForm(String holder, String bankName, String number) {
        @Override public String toString() { return "BankForm[redacted]"; }
    }

    private record BankSnapshot(String identityCipher, String priorCardCipher) {
        @Override public String toString() { return "BankSnapshot[redacted]"; }
    }

    private BankForm bankForm(Inputs in) {
        require(in.bool("consent"), 400, "请同意收款信息处理说明");
        String number = plain(in, "bankNumber", 16, 19);
        require(bankNumber(number), 400, "银行卡号码格式或校验位无效");
        return new BankForm(ResidentIdentity.name(plain(in, "holder", 2, 60)), plain(in, "bankName", 2, 80), number);
    }

    private UserIdentityMapper.Entry checkBankOwner(Actor a, BankForm form) {
        member(a);
        require(db.active(a.playerId()) == 0, 409, "存在处理中提现，暂不能更换收款账户");
        var identity = identities.get(a.id());
        require(identity != null && identity.identitySubmittedAt != null, 409, "请先填写实名认证信息");
        require(form.holder.equals(crypto.decrypt(identity.realNameCipher)), 400, "收款人姓名须与本人身份信息一致");
        return identity;
    }

    private BankSnapshot verificationSnapshot(Actor a, BankForm form) {
        var user = users.lockUser(a.id());
        require(user != null && !user.disabled, 403, "账号不可用");
        var identity = checkBankOwner(a, form);
        var session = users.lockSession(a.tokenHash());
        require(session != null && session.bearer == a.bearer() && "user".equals(session.audience) && a.id().equals(session.accountId)
            && session.expiresAt > clock.millis(), 401, "登录已失效，请重新登录");
        var card = db.bank(a.playerId());
        return new BankSnapshot(identity.idNumberCipher, card == null ? null : card.numberCipher);
    }

    private Map<String,Object> saveVerifiedCard(Actor a, BankForm form) {
        var bank = new WalletMapper.Bank();
        bank.playerId = a.playerId();
        bank.holderCipher = crypto.encrypt(form.holder);
        bank.numberCipher = crypto.encrypt(form.number);
        bank.bankName = form.bankName;
        bank.lastFour = form.number.substring(form.number.length()-4);
        bank.updatedAt = clock.millis();
        bank.verificationProvider = BankVerificationProvider.SOURCE;
        db.deleteBank(a.playerId());
        db.insertBank(bank);
        audit.record(a.name(), "更新收款银行卡", a.playerId(), "已通过阿里云银行卡三要素核验");
        return bankView(bank);
    }
    @Transactional(isolation=Isolation.READ_COMMITTED) public Map<String,Object> withdraw(Actor a,Map<String,Object> body,String key){
        a.user();Inputs in=new Inputs(body,"amount","password","channel");
        String channel=in.has("channel")?in.text("channel",1,16):CHANNEL_BANK;
        require(CHANNEL_BANK.equals(channel)||CHANNEL_WECHAT_QR.equals(channel),400,"不支持的提现方式");
        password(a,in.secret("password",1,72));Profile p=member(a);
        require(key!=null&&key.matches("[A-Za-z0-9_-]{8,80}"),400,"提现需要有效的 Idempotency-Key");long amount=in.integer("amount",100,5_000_000);
        var prior=db.request(a.id(),key);if(prior!=null){String priorCh=prior.channel==null?CHANNEL_BANK:prior.channel;require(prior.amount==amount&&priorCh.equals(channel),409,"同一请求号不能用于不同提现金额");return view(prior);}
        abuse.limit("wallet-withdraw",a.id(),20,86_400_000);
        WalletMapper.Withdrawal w=new WalletMapper.Withdrawal();w.id=Crypto.id("WD_");w.userId=a.id();w.playerId=p.id;w.playerName=p.name;w.requestKey=key;w.channel=channel;w.amount=amount;w.status="pending";
        byte[] snapshotQr=null;
        if(CHANNEL_WECHAT_QR.equals(channel)){
            var payeeQr=db.wechatPayeeQr(p.id);
            require(payeeQr!=null&&payeeQr.qrImage!=null&&payeeQr.qrImage.length>0,409,"未配置微信收款二维码，暂不支持提现到微信");
            snapshotQr=payeeQr.qrImage;
            w.bankName="微信收款码";
        }else{
            var bank=db.bank(a.playerId());require(bank!=null,409,"请先设置本人收款银行卡");
            require(BankVerificationProvider.SOURCE.equals(bank.verificationProvider), 409, "请先核验本人收款银行卡再申请提现");
            w.holderCipher=bank.holderCipher;w.numberCipher=bank.numberCipher;w.bankName=bank.bankName;w.lastFour=bank.lastFour;
        }
        require(db.balance(a.playerId(),clock.millis()).available>=amount,409,"可提现余额不足，待结算与模拟收入不能提现");
        w.createdAt=clock.millis();w.updatedAt=w.createdAt;db.insertWithdrawal(w);
        if(snapshotQr!=null)db.insertWithdrawalWechatQr(w.id,snapshotQr);
        long left=amount;for(var i:db.available(p.id,clock.millis())){long part=Math.min(left,i.amount-i.frozen-i.paid);if(part<=0)continue;i.frozen+=part;db.updateIncome(i);db.allocate(w.id,i.incomeId,part);left-=part;if(left==0)break;}require(left==0,409,"钱包余额已更新，请重试");
        entry(p.id,"real","freeze",w.id,amount);audit.record(a.name(),CHANNEL_WECHAT_QR.equals(channel)?"申请提现到微信":"申请提现",w.id,amount+" 分；余额已冻结");return view(w);
    }
    public Map<String,Object> view(WalletMapper.Withdrawal w){
        String channel=w.channel==null?CHANNEL_BANK:w.channel;
        boolean wechatQr=CHANNEL_WECHAT_QR.equals(channel);
        return map("id",w.id,"playerId",w.playerId,"playerName",w.playerName,"channel",channel,"amount",w.amount,"status",w.status,
            "bankName",wechatQr?"微信收款码":w.bankName,"lastFour",w.lastFour==null?"":w.lastFour,
            "maskedHolder",w.holderCipher==null?"":ResidentIdentity.maskedName(crypto.decrypt(w.holderCipher)),
            "reviewNote",w.reviewNote,"paymentReference",w.paymentReference,"paymentNote",w.paymentNote,"createdAt",w.createdAt,"updatedAt",w.updatedAt,"paidAt",w.paidAt);
    }
    public List<Map<String,Object>> list(Actor a){a.roles("admin","finance");return db.withdrawals(null).stream().map(this::view).toList();}
    private WalletMapper.Withdrawal locked(String id){var snapshot=db.withdrawal(Inputs.identifier(id));require(snapshot!=null,404,"提现记录不存在");require(profiles.lockProfile(snapshot.playerId)!=null,409,"成员档案缺失");return db.withdrawal(id);}
    @Transactional(isolation=Isolation.READ_COMMITTED) public Map<String,Object> cancel(Actor a,String id){a.user();var w=locked(id);require(w.userId.equals(a.id()),403,"无权撤销该提现");require(w.status.equals("pending"),409,"仅待审核提现可以撤销");release(w,"cancelled");audit.record(a.name(),"撤销提现",w.id,"余额已解冻");return view(w);}
    @Transactional(isolation=Isolation.READ_COMMITTED) public Map<String,Object> details(Actor a,String id,Map<String,Object> body){
        a.roles("admin","finance");Inputs in=new Inputs(body,"password");password(a,in.secret("password",1,72));var w=locked(id);require(Set.of("approved","processing").contains(w.status),409,"审核通过后可核对付款账户");audit.record(a.name(),"查看提现付款账户",w.id,"敏感账户信息仅本次展示，不记入日志");
        String channel=w.channel==null?CHANNEL_BANK:w.channel;
        if(CHANNEL_WECHAT_QR.equals(channel)){
            var snapshot=db.withdrawalWechatQr(w.id);
            byte[] qr=snapshot==null?null:snapshot.qrImage;
            if(qr==null){var current=db.wechatPayeeQr(w.playerId);qr=current==null?null:current.qrImage;}
            require(qr!=null&&qr.length>0,409,"该提现缺少微信收款二维码记录");
            return map("channel",CHANNEL_WECHAT_QR,"playerName",w.playerName,"qrCode",PayeeQrImage.view(qr),"amount",w.amount);
        }
        return map("channel",CHANNEL_BANK,"holder",crypto.decrypt(w.holderCipher),"bankNumber",crypto.decrypt(w.numberCipher),"bankName",w.bankName,"amount",w.amount);
    }
    @Transactional(isolation=Isolation.READ_COMMITTED) public Map<String,Object> action(Actor a,String id,String action,Map<String,Object> body){
        a.roles("admin","finance");Inputs in=new Inputs(body,"note","password","reference","confirm");password(a,in.secret("password",1,72));var w=locked(id);String note=plain(in,"note",2,500);
        switch(action){
            case "approve" -> {if(w.status.equals("approved"))return view(w);require(w.status.equals("pending"),409,"提现已经审核");w.status="approved";w.reviewNote=note;}
            case "reject" -> {require(Set.of("pending","approved").contains(w.status),409,"已进入付款处理，须先核对实际打款结果");w.reviewNote=note;release(w,"rejected");}
            case "start" -> {if(w.status.equals("processing"))return view(w);require(w.status.equals("approved"),409,"请先审核提现");w.status="processing";w.paymentNote=note;}
            case "paid" -> {
                String reference=plain(in,"reference",4,100);require(in.bool("confirm"),400,"请确认已核对实际到账及银行流水");
                if(w.status.equals("paid")){require(reference.equals(w.paymentReference),409,"已登记不同的银行流水");return view(w);}
                require(w.status.equals("processing"),409,"请先进入付款处理");require(db.referenceOwner(reference)==null,409,"该银行流水已用于其他提现");
                for(var x:db.allocations(w.id)){var i=db.income(x.incomeId);require(i.frozen>=x.amount,409,"提现冻结记录不一致");i.frozen-=x.amount;i.paid+=x.amount;db.updateIncome(i);if(i.paid==i.amount)db.syncIncome(i.incomeId,(int)i.amount,"paid",clock.millis());}
                w.status="paid";w.paymentReference=reference;w.paymentNote=note;w.paidAt=clock.millis();entry(w.playerId,"real","paid",w.id,w.amount);
            }
            case "not-paid" -> {require(w.status.equals("processing")&&in.bool("confirm"),409,"需确认银行侧未付款，状态不明时不得解冻");w.paymentNote=note;release(w,"failed");}
            default -> throw new ApiException(404,"不支持的提现操作");
        }
        w.updatedAt=clock.millis();db.updateWithdrawal(w);audit.record(a.name(),"提现："+action,w.id,w.amount+" 分；"+w.status);return view(w);
    }
    private void release(WalletMapper.Withdrawal w,String status){for(var x:db.allocations(w.id)){var i=db.income(x.incomeId);require(i.frozen>=x.amount,409,"冻结余额异常");i.frozen-=x.amount;db.updateIncome(i);}w.status=status;w.updatedAt=clock.millis();db.updateWithdrawal(w);entry(w.playerId,"real","unfreeze",w.id,w.amount);}
    private void entry(String player,String mode,String kind,String reference,long amount){var e=new WalletMapper.Entry();e.id=Crypto.id("WE_");e.playerId=player;e.fundMode=mode;e.kind=kind;e.referenceId=reference;e.amount=amount;e.createdAt=clock.millis();db.entry(e);}
    public static String incomeFundMode(Payment payment){
        if(payment==null||!"paid".equals(payment.status))return "simulation";
        if(WechatVirtualPaymentGateway.CHANNEL.equals(payment.channel))return "virtual_pending";
        return WechatGateway.CHANNELS.contains(payment.channel)?"real":"simulation";
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> financeOverview(Actor a,int page){
        a.roles("admin","finance");
        require(page>=1,400,"页码须大于等于 1");
        var platform=db.platformFunds(WechatGateway.CHANNELS,WechatVirtualPaymentGateway.CHANNEL);
        var members=db.memberFundTotals();
        long offset=(page-1L)*MEMBER_FUNDS_PAGE_SIZE;
        List<WalletMapper.MemberFunds> items=offset>=members.totalCount?List.of():db.memberFunds(MEMBER_FUNDS_PAGE_SIZE,offset);
        return map("platform",map("orderNet",platform.orderNet,"memberCost",platform.memberCost,
                "profit",platform.orderNet-platform.memberCost),
            "members",map("balance",members.balance,"withdrawing",members.withdrawing,"withdrawn",members.withdrawn,
                "items",items,"totalCount",members.totalCount,"page",page,"pageSize",MEMBER_FUNDS_PAGE_SIZE));
    }

    @Transactional(readOnly=true) public Map<String,Object> virtualSettlement(Actor a){
        a.roles("admin","finance");
        return map("holdHours",VIRTUAL_HOLD.toHours(),"virtualHoldDays",VIRTUAL_HOLD_DAYS,
            "receipts",db.virtualReceipts().stream().map(WalletService::settlementReceiptView).toList(),
            "pendingOrders",db.pendingVirtualSettlementOrders());
    }

    public List<String> unqueuedVirtualSettlementOrders(){
        return settlementVerifier.enabled()?db.unqueuedVirtualSettlementOrders():List.of();
    }

    private record VerifiedCash(WalletMapper.CashSource source,WechatVirtualSettlementVerifier.Receipt receipt) {}

    /** Runs only on the durable reconciliation worker; WeChat calls precede the database transaction. */
    public boolean reconcileVirtualIncome(String orderId){
        Order snapshot=orders.order(orderId);
        if(snapshot==null||"cancelled".equals(snapshot.status))return true;
        if(!"completed".equals(snapshot.status)||Set.of("pending","processing").contains(snapshot.refundStatus))return false;
        var booking=db.orderIncome(orderId);
        if(booking.stream().noneMatch(income->"virtual_pending".equals(income.fundMode)&&income.amount>0))return true;
        if(!settlementVerifier.enabled())return false;
        var context=originalVirtualContext(snapshot);
        String scope=settlementVerifier.payerScope(context.appId,context.offerId,context.openidCipher);
        var historical=historicalCash(snapshot,context,scope);
        List<VerifiedCash> proofs=new ArrayList<>();
        long unverified=db.unverifiedCashSourceCount(snapshot.bossId,context.appId,context.offerId,snapshot.paidAt);
        if(unverified>0){
            // Move one page per pending-task retry, including payers with many older recharges.
            long offset=Math.floorMod(clock.millis()/1_800_000L,(unverified+3)/4)*4;
            for(var source:db.unverifiedCashSources(snapshot.bossId,context.appId,context.offerId,snapshot.paidAt,offset)){
                if(!scope.equals(settlementVerifier.payerScope(source.appId,source.offerId,source.openidCipher)))continue;
                var charge=new WechatVirtualSettlementVerifier.Charge(source.id,source.appId,source.offerId,
                    source.openidCipher,source.reference,source.amount);
                try{
                    settlementVerifier.verify(charge).ifPresent(receipt->proofs.add(new VerifiedCash(source,receipt)));
                }catch(ApiException unavailable){
                    // A missing or unavailable provider proof cannot fund any member share.
                }
            }
        }
        // Store independently verified cash before allocating; no worker holds a new receipt
        // while also trying to acquire the other receipts for the same payer.
        if(!proofs.isEmpty()||!historical.isEmpty())walletTransaction.executeWithoutResult(tx->{
            for(var proof:proofs.stream().sorted(Comparator.comparing(p->p.source.id)).toList()){
                if(validProof(proof,context,scope,snapshot.paidAt))saveVirtualReceipt(proof.receipt);
            }
            for(var proof:historical.values()){
                if(!db.localCashSourceExists(proof.sourceId()))saveVirtualReceipt(proof);
            }
        });
        return Boolean.TRUE.equals(walletTransaction.execute(tx->reconcileVirtualBooking(orderId,scope,historical)));
    }

    private Map<String,WechatVirtualSettlementVerifier.Receipt> historicalCash(Order order,WechatVirtualPaymentMapper.Context context,String scope){
        var local=db.cashSourceIdentities(order.bossId,context.appId,context.offerId,order.paidAt);
        if(local.size()>=128||local.stream().anyMatch(cipher->scope.equals(settlementVerifier.payerScope(context.appId,context.offerId,cipher))))return Map.of();
        Map<String,WechatVirtualSettlementVerifier.Receipt> proofs=new TreeMap<>();
        for(String id:settlementHistory.find(context.appId,context.offerId,context.openidCipher,order.paidAt)){
            if(!id.matches("[CW][a-f0-9]{31}")||db.localCashSourceExists(id))continue;
            try{
                settlementVerifier.verifyHistorical(id,context.appId,context.offerId,context.openidCipher)
                    .filter(proof->id.equals(proof.sourceId())&&validProof(proof,context,scope,order.paidAt))
                    .ifPresent(proof->proofs.putIfAbsent(id,proof));
            }catch(ApiException unavailable){
                // Historic export inclusion is never enough without fresh official order settlement proof.
            }
        }
        return proofs;
    }

    private boolean reconcileVirtualBooking(String id,String scope,Map<String,WechatVirtualSettlementVerifier.Receipt> historical){
        Order order=orders.lock(id);
        if(order==null||"cancelled".equals(order.status))return true;
        if(!"completed".equals(order.status)||Set.of("pending","processing").contains(order.refundStatus))return false;
        var outstanding=db.orderIncome(id);
        if(outstanding.stream().noneMatch(income->"virtual_pending".equals(income.fundMode)&&income.amount>0))return true;
        var context=originalVirtualContext(order);
        require(scope.equals(settlementVerifier.payerScope(context.appId,context.offerId,context.openidCipher)),409,"订单付款来源已变更");
        List<Member> members=orders.members(id);
        require(!members.isEmpty(),409,"订单缺少有效成员收入");
        for(String playerId:members.stream().map(m->m.playerId).sorted().toList()){
            require(profiles.lockProfile(playerId)!=null,409,"订单成员档案不存在");
        }
        var incomes=db.lockOrderIncome(id);
        long amount=verifiedVirtualEarnedAmount(order,members,incomes);
        if(amount<=0)return true;
        var receipts=db.lockAvailableReceipts(context.appId,context.offerId,scope,order.bossId,order.paidAt);
        long remaining=amount;
        Map<WalletMapper.SettlementReceipt,Long> matches=new LinkedHashMap<>();
        for(var receipt:receipts.stream().sorted(Comparator.comparingLong((WalletMapper.SettlementReceipt row)->row.paidAt).reversed()).toList()){
            long defensible=eligibleCashSource(receipt,order.bossId)?receipt.amount:historicalCapacity(receipt,historical.get(receipt.sourceId));
            long allocation=Math.min(remaining,defensible-receipt.allocated);
            if(allocation<=0)continue;
            matches.put(receipt,allocation);
            remaining-=allocation;
            if(remaining==0)break;
        }
        if(remaining!=0)return false;
        long now=clock.millis();
        for(var part:matches.entrySet()){
            var receipt=part.getKey();
            require(db.allocateVirtualReceipt(receipt.id,part.getValue())==1,409,"到账凭证可用额度已经变化");
            var allocation=new WalletMapper.SettlementAllocation();
            allocation.orderId=id;allocation.receiptId=receipt.id;allocation.amount=part.getValue();
            allocation.releasedBy="SYSTEM";allocation.releasedAt=now;
            db.insertVirtualAllocation(allocation);
        }
        for(var income:incomes){
            require(db.releaseVirtualIncome(income.incomeId)==1,409,"成员收入状态已变更，请稍后重试");
            if(income.amount>0)entry(income.playerId,"real","virtual_release",income.incomeId,income.amount);
        }
        audit.record("系统","微信虚拟支付成员收入对账",id,"核实 "+matches.size()+" 笔到账来源，释放 "+amount+" 分");
        return true;
    }

    private boolean validProof(VerifiedCash verified,WechatVirtualPaymentMapper.Context scope,String payerScope,long orderPaidAt){
        var proof=verified.receipt;
        return verified.source.id.equals(proof.sourceId())&&proof.amount()<=verified.source.amount
            &&Objects.equals(proof.reference(),verified.source.reference)&&validProof(proof,scope,payerScope,orderPaidAt);
    }

    private boolean validProof(WechatVirtualSettlementVerifier.Receipt proof,WechatVirtualPaymentMapper.Context scope,String payerScope,long orderPaidAt){
        return scope.appId.equals(proof.appId())&&scope.offerId.equals(proof.offerId())&&payerScope.equals(proof.payerScope())
            &&proof.amount()>0&&proof.paidAt()>0&&proof.paidAt()<=orderPaidAt&&proof.settledAt()>=proof.paidAt()&&proof.settledAt()<=clock.millis()
            &&proof.reference()!=null
            &&proof.reference().matches("[A-Za-z0-9][A-Za-z0-9_-]{0,119}");
    }

    private long historicalCapacity(WalletMapper.SettlementReceipt receipt,WechatVirtualSettlementVerifier.Receipt proof){
        if(proof==null||db.localCashSourceExists(receipt.sourceId))return 0;
        if(!receipt.sourceId.equals(proof.sourceId())||!receipt.appId.equals(proof.appId())||!receipt.offerId.equals(proof.offerId())
            ||!receipt.payerScope.equals(proof.payerScope())||!receipt.reference.equals(proof.reference().toUpperCase(Locale.ROOT))
            ||receipt.paidAt!=proof.paidAt())return 0;
        return Math.min(receipt.amount,proof.amount());
    }

    private void saveVirtualReceipt(WechatVirtualSettlementVerifier.Receipt proof){
        if(db.virtualReceiptBySource(proof.sourceId())!=null)return;
        var receipt=new WalletMapper.SettlementReceipt();
        receipt.id=Crypto.id("VR_");receipt.reference=proof.reference().toUpperCase(Locale.ROOT);
        receipt.sourceId=proof.sourceId();receipt.appId=proof.appId();receipt.offerId=proof.offerId();receipt.payerScope=proof.payerScope();
        receipt.amount=proof.amount();receipt.paidAt=proof.paidAt();receipt.settledAt=proof.settledAt();
        receipt.recordedBy="SYSTEM";receipt.recordedAt=clock.millis();
        try{db.insertVirtualReceipt(receipt);}
        catch(DuplicateKeyException alreadyRecorded){return;}
        audit.record("系统","核实微信金币充值到账",receipt.id,"已核实到账 "+receipt.amount+" 分");
    }

    private boolean eligibleCashSource(WalletMapper.SettlementReceipt receipt,String buyerId){
        var tied=db.lockTiedCashSource(receipt.sourceId,buyerId);
        var standalone=db.lockStandaloneCashSource(receipt.sourceId,buyerId);
        if((tied==null)==(standalone==null))return false;
        var current=tied==null?standalone:tied;
        return current.amount>=receipt.amount&&current.reference!=null&&receipt.reference.equals(current.reference.toUpperCase(Locale.ROOT))
            &&receipt.appId.equals(current.appId)&&receipt.offerId.equals(current.offerId)
            &&receipt.payerScope.equals(settlementVerifier.payerScope(current.appId,current.offerId,current.openidCipher));
    }

    private static Map<String,Object> settlementReceiptView(WalletMapper.SettlementReceipt receipt){
        return map("id",receipt.id,"reference",receipt.reference,"amount",receipt.amount,"allocated",receipt.allocated,
            "remaining",receipt.amount-receipt.allocated,"settledAt",receipt.settledAt,"recordedAt",receipt.recordedAt);
    }

    private WechatVirtualPaymentMapper.Context originalVirtualContext(Order order){
        var payment=ledger.payment(order.paymentId);
        require(order.paidAt!=null&&order.finishedAt!=null&&payment!=null&&WechatVirtualPaymentGateway.CHANNEL.equals(payment.channel)
            &&"paid".equals(payment.status)&&order.id.equals(payment.orderId)&&order.bossId.equals(payment.userId)&&payment.amount==order.amount
            &&payment.amount>0&&payment.amount%100==0&&"CNY".equals(payment.currency)&&("xpay:"+payment.id).equals(payment.transactionId),
            409,"订单没有可核实的原始微信金币付款");
        var context=virtualPayments.context(payment.id);
        require(context!=null&&context.appId!=null&&context.offerId!=null&&context.offerId.equals(payment.merchantId),
            409,"订单原始金币付款归属不一致");
        return context;
    }

    private long verifiedVirtualEarnedAmount(Order order,List<Member> members,List<WalletMapper.Income> incomes){
        require(incomes.size()==members.size(),409,"订单成员收入尚未完整记账");
        var byPlayer=new HashMap<String,WalletMapper.Income>();
        for(var income:incomes){
            require(byPlayer.putIfAbsent(income.playerId,income)==null,409,"订单包含重复成员收入");
        }
        long amount=0;
        for(int index=0;index<members.size();index++){
            Member member=members.get(index);
            var wallet=byPlayer.get(member.playerId);
            var income=ledger.income(order.id,member.playerId);
            require(wallet!=null&&income!=null&&wallet.incomeId.equals(member.settlementId)&&wallet.incomeId.equals(income.id)
                &&"virtual_pending".equals(wallet.fundMode)&&wallet.frozen==0&&wallet.paid==0&&!wallet.blocked
                &&wallet.amount==income.amount&&wallet.amount==CommissionAmounts.share(order,members,index),
                409,"订单成员收入与微信金币账务状态不一致");
            amount+=wallet.amount;
        }
        return amount;
    }

    /** No legacy backfill: only newly credited orders enter the new wallet. */
    public void credit(Order order,List<Member> members){
        if(members.isEmpty())return;
        members.stream().map(m->m.playerId).sorted().forEach(profiles::lockProfile);
        String mode=incomeFundMode(ledger.payment(order.paymentId));
        long releaseAt=clock.millis();
        if(!"simulation".equals(mode)){
            require(order.finishedAt!=null,409,"订单缺少确认完成时间");
            releaseAt="virtual_pending".equals(mode)?order.finishedAt+VIRTUAL_HOLD.toMillis():order.finishedAt;
        }
        for(var m:members){var income=ledger.income(order.id,m.playerId);if(income==null||db.income(income.id)!=null)continue;
            var i=new WalletMapper.Income();i.incomeId=income.id;i.orderId=order.id;i.playerId=m.playerId;i.fundMode=mode;i.amount=income.amount;i.releaseAt=releaseAt;db.insertIncome(i);entry(m.playerId,mode,"credit",income.id,i.amount);
        }
    }
    public boolean refundable(Order o){var incomes=db.orderIncome(o.id);incomes.stream().map(i->i.playerId).distinct().sorted().forEach(profiles::lockProfile);return !incomes.isEmpty()&&db.orderIncome(o.id).stream().allMatch(i->i.paid==0&&i.frozen==0);}
    public void refundState(Order o,OrderMapper orders){
        var income=db.orderIncome(o.id);income.stream().map(i->i.playerId).distinct().sorted().forEach(profiles::lockProfile);
        var members=orders.members(o.id);
        for(var i:db.orderIncome(o.id)){i.blocked=Set.of("pending","processing").contains(o.refundStatus);
            if("refunded".equals(o.refundStatus)){require(i.paid==0&&i.frozen==0,409,"存在已提现资金，须先核对退款冲账");int index=0;while(index<members.size()&&!members.get(index).playerId.equals(i.playerId))index++;require(index<members.size(),409,"订单成员缺失");long amount=CommissionAmounts.share(o,members,index);long delta=amount-i.amount;i.amount=amount;db.syncIncome(i.incomeId,(int)amount,amount==0?"paid":"credited",amount==0?clock.millis():null);if(delta!=0)entry(i.playerId,i.fundMode,"refund",i.incomeId,delta);}
            db.updateIncome(i);
        }
    }
}
