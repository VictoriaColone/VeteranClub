package cn.normanclub.auth;

import cn.normanclub.business.AuditService;
import cn.normanclub.business.CatalogMapper;
import cn.normanclub.business.PresenceUpdates;
import cn.normanclub.business.Rows.Profile;
import cn.normanclub.common.ApiException;
import cn.normanclub.common.Inputs;
import cn.normanclub.config.ClubConfig;
import cn.normanclub.security.AbuseService;
import cn.normanclub.security.Actor;
import cn.normanclub.security.Crypto;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Map;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import static cn.normanclub.business.Rows.map;
import static cn.normanclub.common.ApiException.require;

@Service
public class WechatLoginService {
    static final String BROWSER_COOKIE = "__Host-norman-wechat-login";
    static final long STATE_SECONDS = 300;
    private static final String MINI_PROVIDER = "wechat-mini";
    private static final String H5_PROVIDER = "wechat-h5";
    private static final String ALREADY_BOUND = "当前账号或此微信已存在其他绑定";

    record Authorization(String url, String browserToken) {}
    record Callback(String location, AuthService.Login login, boolean consumed) {}
    public record MiniPaymentIdentity(String openId, String sessionKey) {
        @Override public String toString() { return "MiniPaymentIdentity"; }
    }

    private final AuthMapper users;
    private final CatalogMapper catalog;
    private final AccountProfileMapper profiles;
    private final PresenceUpdates presence;
    private final AuthService auth;
    private final WechatLoginConfig config;
    private final ClubConfig club;
    private final WechatLoginProvider provider;
    private final WechatMiniPhoneProvider miniPhone;
    private final WechatLoginStateMapper states;
    private final AuditService audit;
    private final Clock clock;
    private final Crypto crypto;
    private final AbuseService abuse;
    private final TransactionTemplate tx;

    WechatLoginService(AuthMapper users, CatalogMapper catalog, AccountProfileMapper profiles, PresenceUpdates presence,
            AuthService auth, WechatLoginConfig config, ClubConfig club, WechatLoginProvider provider,
            WechatMiniPhoneProvider miniPhone, WechatLoginStateMapper states, AuditService audit,
            Clock clock, Crypto crypto, AbuseService abuse, PlatformTransactionManager manager) {
        this.users = users;
        this.catalog = catalog;
        this.profiles = profiles;
        this.presence = presence;
        this.auth = auth;
        this.config = config;
        this.club = club;
        this.provider = provider;
        this.miniPhone = miniPhone;
        this.states = states;
        this.audit = audit;
        this.clock = clock;
        this.crypto = crypto;
        this.abuse = abuse;
        tx = new TransactionTemplate(manager);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    Map<String, Object> channels() {
        return map("miniProgram", config.mini.enabled(), "h5", config.h5.enabled());
    }

    boolean enabled() {
        return config.mini.enabled() || config.h5.enabled();
    }

    Map<String, Object> bindings(Actor actor) {
        actor.user();
        return map("miniProgram", config.mini.enabled() && users.wechatByUser(actor.id(), MINI_PROVIDER, config.mini.id()) != null,
            "h5", config.h5.enabled() && users.wechatByUser(actor.id(), H5_PROVIDER, config.h5.id()) != null);
    }

    AuthService.Login miniLogin(String code, String ip) {
        miniEnabled(ip);
        return login(MINI_PROVIDER, config.mini.id(), provider.miniProgram(code).openId(), true);
    }

    void miniBind(Actor actor, String code, String smsCode, String phoneCode, MiniProfile profile, String ip) {
        actor.user();
        require(actor.bearer(), 403, "请在微信小程序中绑定");
        miniEnabled(ip);
        abuse.limit("wechat-bind-user", actor.id(), 10, 300_000);
        String verifiedPhone = null;
        if (phoneCode != null) {
            require(miniPhone.enabled(), 503, "微信手机号授权暂不可用，请使用短信验证");
            abuse.limit("phone-wechat-mini-ip", ip, 20, 60_000);
            verifiedPhone = AuthService.phone(miniPhone.verifiedPhone(phoneCode));
        }
        String openId = provider.miniProgram(code).openId();
        if (smsCode != null) auth.verifyWechatBindCode(actor, smsCode, ip);
        bind(MINI_PROVIDER, config.mini.id(), openId, actor.id(), actor.tokenHash(), true, profile, verifiedPhone);
    }

    private void miniEnabled(String ip) {
        require(config.mini.enabled(), 503, "小程序微信登录尚未开放");
        abuse.limit("wechat-mini-ip", ip, 30, 60_000);
    }

    public String miniAppId() {
        return config.mini.id();
    }

    public String miniOpenId(Actor actor) {
        return verifyOpenId(miniBinding(actor));
    }

    private AuthMapper.Identity verifiedMiniBinding(Actor actor) {
        var identity=miniBinding(actor);
        verifyOpenId(identity);
        return identity;
    }

    private AuthMapper.Identity miniBinding(Actor actor) {
        actor.user();
        require(actor.bearer(), 403, "请使用微信小程序");
        require(config.mini.enabled(), 503, "小程序微信登录尚未开放");
        var identity = users.wechatByUser(actor.id(), MINI_PROVIDER, miniAppId());
        require(identity != null, 409, "请先绑定微信小程序账号");
        return identity;
    }

    private String verifyOpenId(AuthMapper.Identity identity) {
        String openId=crypto.decrypt(identity.subjectCipher);
        require(Crypto.equal(identity.subjectHash,subject(MINI_PROVIDER,miniAppId(),openId)),403,"微信账号绑定无效");
        return openId;
    }

    /** Nickname and avatar the user picked through WeChat's own avatar/nickname components. */
    record MiniProfile(String nickname, byte[] avatar) {}
    public record MiniBindingStatus(boolean bound, String nickname, String contactWechat) {}

    static MiniProfile profileFrom(Inputs in) {
        require(in.has("nickname") || in.has("avatar"), 400, "请先获取微信头像或昵称");
        String nickname = in.has("nickname") ? in.text("nickname", 1, 32) : null;
        require(nickname == null || nickname.codePoints().noneMatch(Character::isISOControl), 400, "微信昵称包含不支持的字符");
        byte[] avatar = in.has("avatar") ? AvatarImage.decode(in.text("avatar", 1, AvatarImage.MAX_TEXT)) : null;
        return new MiniProfile(nickname, avatar);
    }

    Map<String,Object> profile(Actor actor) {
        var binding=verifiedMiniBinding(actor);
        return profileView(binding);
    }

    Map<String,Object> saveProfile(Actor actor,Map<String,Object> body) {
        actor.user();
        require(actor.bearer(),403,"请使用微信小程序");
        var profile=profileFrom(new Inputs(body,"nickname","avatar"));
        var updated=tx.execute(status->{
            var user=users.lockUser(actor.id());
            require(user!=null&&!user.disabled,403,"当前账号不可用");
            var escort=profile.nickname()!=null?catalog.byUser(actor.id()):null;
            if(escort!=null)escort=catalog.lockProfile(escort.id);
            var binding=verifiedMiniBinding(actor);
            var session=users.lockSession(actor.tokenHash());
            require(session!=null&&session.bearer&&"user".equals(session.audience)&&actor.id().equals(session.accountId)
                &&session.expiresAt>clock.millis(),401,"登录已失效，请重新登录");
            updateProfile(binding,profile);
            applyPlatformProfile(actor.id(),escort,profile);
            return profileView(users.wechatByUser(actor.id(),MINI_PROVIDER,miniAppId()));
        });
        if(profile.nickname()!=null)presence.changed();
        return updated;
    }

    public MiniBindingStatus miniBindingStatus(String userId) {
        var binding=users.wechatByUser(userId,MINI_PROVIDER,miniAppId());
        if(binding==null)return new MiniBindingStatus(false,null,null);
        return new MiniBindingStatus(true,decrypted(binding.wechatNicknameCipher),decrypted(binding.contactWechatCipher));
    }

    private Map<String,Object> profileView(AuthMapper.Identity binding) {
        return map("nickname",decrypted(binding.wechatNicknameCipher),"avatar",AvatarImage.view(binding.wechatAvatarJpeg));
    }

    private void updateProfile(AuthMapper.Identity binding,MiniProfile profile) {
        String nicknameCipher=profile.nickname()!=null?crypto.encrypt(profile.nickname()):binding.wechatNicknameCipher;
        byte[] avatar=profile.avatar()!=null?profile.avatar():binding.wechatAvatarJpeg;
        require(users.updateWechatProfile(binding.id,binding.userId,binding.provider,binding.appId,nicknameCipher,avatar)==1,
            409,"微信绑定已变更，请重新获取");
    }

    private void applyPlatformProfile(String userId, Profile escort, MiniProfile profile) {
        if (profile.nickname() != null) {
            profiles.nickname(userId, profile.nickname());
            if (escort != null) profiles.escortName(userId, profile.nickname());
        }
        if (profile.avatar() != null) {
            var existing = profiles.avatars(userId);
            profiles.saveAvatars(userId, profile.avatar(), existing == null ? null : existing.escortJpeg);
        }
    }

    private String decrypted(String cipher) {
        return cipher==null?null:crypto.decrypt(cipher);
    }

    public MiniPaymentIdentity verifyMiniPaymentCode(Actor actor, String code) {
        String expected = miniOpenId(actor);
        abuse.limit("wechat-mini-payment-code", actor.id(), 15, 60_000);
        var verified = provider.miniProgram(code);
        require(Crypto.equal(expected, verified.openId()), 403, "请使用与平台账号绑定的微信付款");
        return new MiniPaymentIdentity(verified.openId(), verified.sessionKey());
    }

    public boolean matchesMiniPaymentBinding(String userId,String openId) {
        if(!config.mini.enabled())return false;
        var binding=users.wechatByUser(userId,MINI_PROVIDER,miniAppId());
        return binding!=null&&Crypto.equal(binding.subjectHash,subject(MINI_PROVIDER,miniAppId(),openId));
    }

    Authorization h5Authorize(Actor bindingActor, String smsCode, String ip, String origin) {
        require(config.h5.enabled(), 503, "微信网页登录尚未开放");
        require(config.h5Origin.equals(origin), 403, "请在用户平台发起微信授权");
        abuse.limit("wechat-h5-ip", ip, 20, 60_000);
        if (bindingActor != null) {
            bindingActor.user();
            require(!bindingActor.bearer(), 403, "请在微信内打开用户平台绑定");
            abuse.limit("wechat-bind-user", bindingActor.id(), 10, 300_000);
            auth.verifyWechatBindCode(bindingActor, smsCode, ip);
        }
        String stateToken = Crypto.token();
        String browserToken = Crypto.token();
        var state = new WechatLoginStateMapper.State();
        state.stateHash = Crypto.sha256(stateToken);
        state.browserHash = Crypto.sha256(browserToken);
        state.accountId = bindingActor == null ? null : bindingActor.id();
        state.sessionHash = bindingActor == null ? null : bindingActor.tokenHash();
        state.expiresAt = clock.millis() + STATE_SECONDS * 1000;
        states.insert(state);
        String callback = config.h5Origin + WechatLoginConfig.PUBLIC_CALLBACK_PATH;
        String scope = bindingActor != null ? "snsapi_userinfo" : "snsapi_base";
        String url = "https://open.weixin.qq.com/connect/oauth2/authorize?appid=" + config.h5.id()
            + "&redirect_uri=" + URLEncoder.encode(callback, StandardCharsets.UTF_8)
            + "&response_type=code&scope=" + scope + "&state=" + stateToken + "#wechat_redirect";
        return new Authorization(url, browserToken);
    }

    Callback h5Callback(String stateToken, String browserToken, String code, String ip) {
        require(config.h5.enabled(), 503, "微信网页登录尚未开放");
        abuse.limit("wechat-h5-callback-ip", ip, 30, 60_000);
        if (!token(stateToken) || !token(browserToken)) return callback(false, "error", null, false);
        String stateHash = Crypto.sha256(stateToken);
        String browserHash = Crypto.sha256(browserToken);
        long now = clock.millis();
        var state = states.active(stateHash, browserHash, now);
        if (state == null || states.consume(stateHash, browserHash, clock.millis()) != 1) return callback(false, "error", null, false);
        boolean binding = state.accountId != null;
        try {
            if (binding) {
                var bound = provider.h5Bind(code);
                MiniProfile profile = bound.nickname() != null || bound.avatar() != null
                    ? new MiniProfile(bound.nickname(), bound.avatar()) : null;
                bind(H5_PROVIDER, config.h5.id(), bound.openId(), state.accountId, state.sessionHash, false, profile, null);
                return callback(true, "success", null, true);
            }
            String openId = provider.h5(code);
            return callback(false, "success", login(H5_PROVIDER, config.h5.id(), openId, false), true);
        } catch (ApiException e) {
            String result = e.status == 409 ? (binding ? "conflict" : "unbound") : "error";
            return callback(binding, result, null, true);
        }
    }

    @Scheduled(fixedDelay = 3_600_000)
    public void purgeExpiredStates() {
        if (club.jobsEnabled && config.h5.enabled()) states.purge(clock.millis());
    }

    private boolean token(String value) {
        return value != null && value.matches("[A-Za-z0-9_-]{43}");
    }

    private Callback callback(boolean binding, String result, AuthService.Login login, boolean consumed) {
        return new Callback(config.h5Origin + "/mobile/?" + (binding ? "wechatBind" : "wechatLogin") + "=" + result + "#/", login, consumed);
    }

    private String subject(String channel, String appId, String openId) {
        return crypto.digest(channel + ":" + appId + ":" + openId);
    }

    private AuthService.Login login(String channel, String appId, String openId, boolean bearer) {
        return tx.execute(status -> {
            var identity = users.wechatIdentity(channel, appId, subject(channel, appId, openId));
            require(identity != null, 409, "此微信尚未绑定，请先用手机号注册或登录，再到「我的 → 编辑资料」绑定微信");
            var user = users.lockUser(identity.userId);
            require(user != null && !user.disabled, 403, "当前账号暂不可用，请联系管理员");
            var profile = catalog.byUser(user.id);
            audit.record(user.name, "用户登录", user.id, bearer ? "微信小程序验证成功" : "微信网页验证成功");
            return auth.issue(user.id, user.name, "user", profile.id, bearer);
        });
    }

    private void bind(String channel, String appId, String openId, String userId, String sessionHash, boolean bearer,
            MiniProfile profile, String verifiedPhone) {
        try {
            tx.executeWithoutResult(status -> {
                var user = users.lockUser(userId);
                var escort = profile != null && profile.nickname() != null ? catalog.byUser(userId) : null;
                if (escort != null) escort = catalog.lockProfile(escort.id);
                var session = users.lockSession(sessionHash);
                require(user != null && !user.disabled && session != null && "user".equals(session.audience)
                    && user.id.equals(session.accountId) && session.bearer == bearer && session.expiresAt > clock.millis(),
                    403, "登录状态已失效，请重新登录");
                if (verifiedPhone != null) {
                    var registered = users.phoneByUser(userId);
                    require(registered != null && Crypto.equal(registered.subjectHash, crypto.digest("phone:" + verifiedPhone)),
                        403, "微信授权手机号与当前账号的注册手机号不一致，请使用短信验证");
                }
                String hash = subject(channel, appId, openId);
                var previous = users.wechatByUser(userId, channel, appId);
                if (previous != null) {
                    require(Crypto.equal(previous.subjectHash, hash), 409, ALREADY_BOUND);
                    if (profile != null) {
                        updateProfile(previous, profile);
                        applyPlatformProfile(userId, escort, profile);
                    }
                    return;
                }
                var other = users.wechatIdentity(channel, appId, hash);
                require(other == null, 409, ALREADY_BOUND);
                var identity = new AuthMapper.Identity();
                identity.id = Crypto.id("id_");
                identity.userId = userId;
                identity.provider = channel;
                identity.appId = appId;
                identity.subjectHash = hash;
                identity.subjectCipher = crypto.encrypt(openId);
                identity.wechatNicknameCipher = profile == null || profile.nickname() == null ? null : crypto.encrypt(profile.nickname());
                identity.wechatAvatarJpeg = profile == null ? null : profile.avatar();
                identity.maskedValue = "微信";
                identity.createdAt = clock.millis();
                users.insertIdentity(identity);
                if (profile != null) applyPlatformProfile(userId, escort, profile);
                String actorName = profile != null && profile.nickname() != null ? profile.nickname() : user.name;
                audit.record(actorName, "绑定微信", userId, bearer ? "微信小程序" : "微信网页");
            });
            if (profile != null && profile.nickname() != null) presence.changed();
        } catch (DuplicateKeyException e) {
            throw new ApiException(409, ALREADY_BOUND);
        }
    }
}
