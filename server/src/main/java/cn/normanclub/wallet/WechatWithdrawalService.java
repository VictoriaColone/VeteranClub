package cn.normanclub.wallet;

import cn.normanclub.auth.AuthMapper;
import cn.normanclub.auth.UserIdentityMapper;
import cn.normanclub.auth.WechatLoginService;
import cn.normanclub.payment.WechatMerchantTransferGateway;
import cn.normanclub.security.AbuseService;
import cn.normanclub.security.Actor;
import cn.normanclub.security.Crypto;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import static cn.normanclub.business.Rows.map;
import static cn.normanclub.common.ApiException.require;

@Service
class WechatWithdrawalService {
    private static final long AUTH_WINDOW = Duration.ofHours(24).toMillis();
    private static final long AUTHORIZE_RETRY = Duration.ofSeconds(45).toMillis();

    private final WechatWithdrawalMapper db;
    private final WechatMerchantTransferGateway gateway;
    private final WechatLoginService login;
    private final AuthMapper users;
    private final UserIdentityMapper identities;
    private final Crypto crypto;
    private final Clock clock;
    private final AbuseService abuse;
    private final TransactionTemplate tx;

    WechatWithdrawalService(WechatWithdrawalMapper db, WechatMerchantTransferGateway gateway,
            WechatLoginService login, AuthMapper users, UserIdentityMapper identities, Crypto crypto,
            Clock clock, AbuseService abuse, PlatformTransactionManager manager) {
        this.db = db;
        this.gateway = gateway;
        this.login = login;
        this.users = users;
        this.identities = identities;
        this.crypto = crypto;
        this.clock = clock;
        this.abuse = abuse;
        this.tx = new TransactionTemplate(manager);
        this.tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    boolean enabled() {
        return gateway.enabled() && login.miniAppId().equals(gateway.miniAppId());
    }

    Map<String, Object> status(Actor actor) {
        if (!enabled()) return map("enabled", false, "wechatBound", false, "authorized", false, "singleLimit", 0, "dailyLimit", 0);
        var recipient = recipient(actor);
        var current = refreshMatching(actor.id(), recipient);
        return map("enabled", true, "wechatBound", recipient.openId != null, "authorized", active(current),
            "singleLimit", gateway.singleLimitFen(), "dailyLimit", gateway.userDailyLimitFen());
    }

    Map<String, Object> authorize(Actor actor) {
        actor.user();
        require(enabled(), 503, "微信提现暂未开通");
        require(actor.bearer(), 403, "请在微信小程序中授权收款");
        abuse.limit("wechat-withdraw-authorize", actor.id(), 10, 300_000);
        var initial = recipient(actor);
        requireRecipient(initial);
        var known = refreshMatching(actor.id(), initial);
        if (active(known)) return map("authorized", true);

        var draft = tx.execute(status -> prepareAuthorization(actor, initial));
        if (active(draft)) return map("authorized", true);
        if (draft.packageCipher != null) return authorizeView(draft);
        var result = gateway.authorize(draft.requestNo, initial.openId, "君茂竞技成员");
        var saved = tx.execute(status -> {
            var current = db.lockAuthorization(draft.requestNo);
            require(sameRecipient(current, initial) && draft.requestNo.equals(result.requestNo()), 409, "微信收款绑定已变更");
            if (active(current) || "CLOSED".equals(current.state)) return current;
            if (result.appId() != null || result.openId() != null) verifyIdentity(current, result);
            require("WAIT_USER_CONFIRM".equals(result.state()) && result.packageInfo() != null
                && !result.packageInfo().isBlank(), 502, "微信收款授权申请异常，请刷新后重试");
            current.packageCipher = crypto.encrypt(result.packageInfo());
            current.updatedAt = clock.millis();
            db.updateAuthorization(current);
            return current;
        });
        if (active(saved)) return map("authorized", true);
        return authorizeView(saved);
    }

    private Map<String, Object> authorizeView(WechatWithdrawalMapper.Authorization authorization) {
        require(authorization.packageCipher != null && !"CLOSED".equals(authorization.state), 409, "请重新发起微信收款授权");
        return map("appId", authorization.appId, "mchId", authorization.merchantId,
            "packageInfo", crypto.decrypt(authorization.packageCipher));
    }

    private WechatWithdrawalMapper.Authorization prepareAuthorization(Actor actor, Recipient initial) {
        var user = users.lockUser(actor.id());
        require(user != null && !user.disabled && initial.equals(recipient(actor)), 409, "微信收款绑定或实名认证已变更");
        var current = db.authorization(actor.id(), gateway.miniAppId());
        long now = clock.millis();
        if (sameRecipient(current, initial)) {
            current = db.lockAuthorization(current.requestNo);
            if (active(current)) return current;
            if ("WAIT_USER_CONFIRM".equals(current.state) && current.createdAt + AUTH_WINDOW > now) {
                if (current.packageCipher != null) return current;
                require(current.updatedAt + AUTHORIZE_RETRY <= now, 409, "微信收款授权正在创建，请稍后刷新");
                current.updatedAt = now;
                db.updateAuthorization(current);
                return current;
            }
        } else {
            require(!active(current), 409, "收款身份已变更，请先在微信关闭原收款授权");
        }
        var draft = new WechatWithdrawalMapper.Authorization();
        draft.userId = actor.id();
        draft.appId = gateway.miniAppId();
        draft.merchantId = gateway.merchantId();
        draft.requestNo = Crypto.id("");
        draft.recipientScope = initial.scope;
        draft.legalNameScope = initial.nameScope;
        draft.state = "WAIT_USER_CONFIRM";
        draft.createdAt = now;
        draft.updatedAt = now;
        db.createAuthorization(draft);
        return draft;
    }

    private WechatWithdrawalMapper.Authorization refreshMatching(String userId, Recipient recipient) {
        if (recipient.scope == null || recipient.nameScope == null) return null;
        var saved = db.authorization(userId, gateway.miniAppId());
        if (!sameRecipient(saved, recipient) || "CLOSED".equals(saved.state)) return null;
        if (!active(saved) && (saved.packageCipher == null || saved.createdAt + AUTH_WINDOW <= clock.millis())) return saved;
        return refresh(saved.requestNo);
    }

    private WechatWithdrawalMapper.Authorization refresh(String requestNo) {
        var result = gateway.queryAuthorization(requestNo);
        require(requestNo.equals(result.requestNo()), 502, "微信收款授权单号不符");
        return tx.execute(status -> applyAuthorization(result));
    }

    void notification(Map<String, String> headers, byte[] body) {
        require(gateway.enabled(), 503, "微信提现暂未开通");
        var verified = gateway.verifyAuthorizationNotification(headers, body);
        tx.executeWithoutResult(status -> applyAuthorization(verified));
    }

    private WechatWithdrawalMapper.Authorization applyAuthorization(WechatMerchantTransferGateway.Authorization result) {
        var stored = db.lockAuthorization(result.requestNo());
        if (stored == null) return null;
        verifyIdentity(stored, result);
        if ("CLOSED".equals(stored.state)) return stored;
        switch (result.state()) {
            case "CLOSED" -> {
                if (stored.providerAuthorizationId != null) {
                    require(Crypto.equal(stored.providerAuthorizationId, result.authorizationId()), 502, "微信授权单号不一致");
                }
                stored.state = "CLOSED";
                stored.packageCipher = null;
            }
            case "TAKING_EFFECT" -> {
                require(result.authorizationId() != null && !result.authorizationId().isBlank(), 502, "微信未返回收款授权单号");
                if (stored.providerAuthorizationId != null) {
                    require(Crypto.equal(stored.providerAuthorizationId, result.authorizationId()), 502, "微信授权单号不一致");
                }
                stored.state = "TAKING_EFFECT";
                stored.providerAuthorizationId = result.authorizationId();
                stored.packageCipher = null;
            }
            case "WAIT_USER_CONFIRM" -> { return stored; }
            default -> throw new cn.normanclub.common.ApiException(502, "无法核验微信收款授权状态");
        }
        stored.updatedAt = clock.millis();
        db.updateAuthorization(stored);
        return stored;
    }

    private void verifyIdentity(WechatWithdrawalMapper.Authorization stored, WechatMerchantTransferGateway.Authorization result) {
        require(stored.merchantId.equals(gateway.merchantId()) && stored.appId.equals(result.appId())
            && result.openId() != null && Crypto.equal(stored.recipientScope, scope(stored.appId, result.openId())), 502, "微信收款授权身份不符");
    }

    WechatWithdrawalMapper.Payout prepareRequest(Actor actor) {
        require(enabled(), 503, "微信提现暂未开通");
        var recipient = recipient(actor);
        requireRecipient(recipient);
        var stored = refreshMatching(actor.id(), recipient);
        require(sameRecipient(stored, recipient) && active(stored), 409, "请先在小程序授权微信零钱收款");
        var payout = new WechatWithdrawalMapper.Payout();
        payout.userId = actor.id();
        payout.merchantId = stored.merchantId;
        payout.appId = stored.appId;
        payout.recipientScope = stored.recipientScope;
        payout.legalNameScope = stored.legalNameScope;
        payout.legalNameCipher = crypto.encrypt(recipient.legalName);
        payout.authorizationNo = stored.requestNo;
        payout.providerAuthorizationId = stored.providerAuthorizationId;
        payout.state = "pending";
        payout.runAt = clock.millis();
        return payout;
    }

    void verifyRequestSnapshot(Actor actor, WechatWithdrawalMapper.Payout payout) {
        require(enabled() && matches(payout, db.lockAuthorization(payout.authorizationNo)), 409, "请重新授权微信零钱收款");
        var current = recipient(actor);
        require(Crypto.equal(payout.recipientScope, current.scope) && Crypto.equal(payout.legalNameScope, current.nameScope),
            409, "微信收款绑定或实名认证已变更");
    }

    boolean validateDispatch(WechatWithdrawalMapper.Payout payout) {
        if (!currentRecipientMatches(payout)) return false;
        return matches(payout, refresh(payout.authorizationNo));
    }

    boolean currentRecipientMatches(WechatWithdrawalMapper.Payout payout) {
        if (!payout.appId.equals(gateway.miniAppId()) || !payout.merchantId.equals(gateway.merchantId())) return false;
        var current = recipient(payout.userId);
        return Crypto.equal(payout.recipientScope, current.scope) && Crypto.equal(payout.legalNameScope, current.nameScope);
    }

    private boolean matches(WechatWithdrawalMapper.Payout payout, WechatWithdrawalMapper.Authorization auth) {
        return active(auth) && payout.appId.equals(auth.appId) && payout.merchantId.equals(auth.merchantId)
            && Crypto.equal(payout.recipientScope, auth.recipientScope) && Crypto.equal(payout.legalNameScope, auth.legalNameScope)
            && Crypto.equal(payout.providerAuthorizationId, auth.providerAuthorizationId);
    }

    private boolean sameRecipient(WechatWithdrawalMapper.Authorization prior, Recipient recipient) {
        return prior != null && gateway.merchantId().equals(prior.merchantId)
            && Crypto.equal(prior.recipientScope, recipient.scope) && Crypto.equal(prior.legalNameScope, recipient.nameScope);
    }

    private static boolean active(WechatWithdrawalMapper.Authorization auth) {
        return auth != null && "TAKING_EFFECT".equals(auth.state) && auth.providerAuthorizationId != null;
    }

    private static void requireRecipient(Recipient recipient) {
        require(recipient.openId != null, 409, "请先绑定微信小程序账号");
        require(recipient.nameScope != null, 409, "请先填写实名认证信息");
    }

    private Recipient recipient(Actor actor) {
        actor.user();
        return recipient(actor.id());
    }

    private Recipient recipient(String userId) {
        String openId = login.boundMiniOpenId(userId);
        var details = identities.get(userId);
        String legalName = details != null && details.identitySubmittedAt != null && details.realNameCipher != null
            ? crypto.decrypt(details.realNameCipher) : null;
        return new Recipient(openId, openId == null ? null : scope(gateway.miniAppId(), openId), legalName,
            legalName == null ? null : crypto.digest("wechat-withdraw-name:" + legalName));
    }

    String scope(String appId, String openId) {
        return crypto.digest("wechat-withdraw-recipient:" + appId + ":" + openId);
    }

    private record Recipient(String openId, String scope, String legalName, String nameScope) {
        @Override public String toString() { return "WechatWithdrawalRecipient"; }
    }
}
