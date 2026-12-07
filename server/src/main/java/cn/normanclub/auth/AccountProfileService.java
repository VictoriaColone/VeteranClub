package cn.normanclub.auth;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import cn.normanclub.business.CatalogMapper;
import cn.normanclub.business.PresenceUpdates;
import cn.normanclub.business.Rows.Profile;
import cn.normanclub.common.Inputs;
import cn.normanclub.security.Actor;
import cn.normanclub.security.Crypto;
import static cn.normanclub.business.Rows.map;
import static cn.normanclub.common.ApiException.require;

@Service
public class AccountProfileService {
    private final AuthMapper accounts;
    private final CatalogMapper catalog;
    private final AccountProfileMapper profiles;
    private final PresenceUpdates presence;
    private final Crypto crypto;

    public AccountProfileService(AuthMapper accounts, CatalogMapper catalog,
            AccountProfileMapper profiles, PresenceUpdates presence, Crypto crypto) {
        this.accounts = accounts;
        this.catalog = catalog;
        this.profiles = profiles;
        this.presence = presence;
        this.crypto = crypto;
    }

    @Transactional(readOnly=true)
    public Map<String,Object> get(Actor actor) {
        actor.user();
        var account = accounts.user(actor.id());
        require(account != null && !account.disabled,403,"当前账号暂不可用");
        return view(account, catalog.byUser(account.id));
    }

    @Transactional
    public Map<String,Object> update(Actor actor, Map<String,Object> fields) {
        actor.user();
        var input = new Inputs(fields,"expectedUserId","nickname","avatar","defaultWechat","escort");
        require(actor.id().equals(input.text("expectedUserId",1,48)),409,"登录账号已变化，请重新打开资料");
        var escort = escortInput(fields,input);
        require(input.has("nickname") || input.has("avatar") || input.has("defaultWechat") || escort.has("avatar") || escort.has("bio"),
                400,"请填写要修改的资料");
        String nickname = input.has("nickname") ? input.text("nickname",1,32) : null;
        require(nickname == null || nickname.chars().noneMatch(Character::isISOControl),400,"昵称不能包含控制字符");
        String defaultWechat = input.has("defaultWechat") ? input.text("defaultWechat",0,64) : null;
        require(defaultWechat == null || defaultWechat.codePoints().noneMatch(Character::isISOControl),400,"默认微信号不能包含控制字符");
        String bio = escort.has("bio") ? escort.text("bio",0,200) : null;
        byte[] userJpeg = input.has("avatar") ? AvatarImage.decode(input.text("avatar",0,AvatarImage.MAX_TEXT)) : null;
        byte[] escortJpeg = escort.has("avatar") ? AvatarImage.decode(escort.text("avatar",0,AvatarImage.MAX_TEXT)) : null;

        // Account closure takes the same locks in this order. All updates use the authenticated owner.
        var account = accounts.lockUser(actor.id());
        require(account != null && !account.disabled,403,"当前账号暂不可用");
        var profile = catalog.byUser(account.id);
        if (profile != null && (nickname != null || input.has("escort"))) profile = catalog.lockProfile(profile.id);
        if (input.has("escort")) require(qualified(profile),403,"取得接单资格后可编辑护航者资料");
        if (nickname != null) {
            profiles.nickname(account.id,nickname);
            if (profile != null) profiles.escortName(account.id,nickname);
            account.name = nickname;
        }
        if (defaultWechat != null) {
            String cipher = defaultWechat.isEmpty() ? null : crypto.encrypt(defaultWechat);
            profiles.defaultWechat(account.id, cipher);
            account.defaultWechatCipher = cipher;
        }
        if (bio != null) {
            profiles.escortBio(account.id,bio);
            profile.bio = bio;
        }
        if (input.has("avatar") || escort.has("avatar")) {
            var existing = profiles.avatars(account.id);
            if (!input.has("avatar") && existing != null) userJpeg = existing.userJpeg;
            if (!escort.has("avatar") && existing != null) escortJpeg = existing.escortJpeg;
            if (userJpeg == null && escortJpeg == null) profiles.deleteAvatars(account.id);
            else profiles.saveAvatars(account.id,userJpeg,escortJpeg);
        }
        if (nickname != null || input.has("escort")) presence.changed();
        return view(account,profile);
    }

    private Inputs escortInput(Map<String,Object> fields, Inputs input) {
        if (!input.has("escort")) return new Inputs(null);
        Object value = fields.get("escort");
        require(value instanceof Map<?,?>,400,"护航者资料格式无效");
        var escort = new LinkedHashMap<String,Object>();
        for (var field : ((Map<?,?>) value).entrySet()) {
            require(field.getKey() instanceof String,400,"护航者资料格式无效");
            escort.put((String) field.getKey(),field.getValue());
        }
        require(!escort.isEmpty(),400,"请填写要修改的护航者资料");
        return new Inputs(escort,"avatar","bio");
    }

    private boolean qualified(Profile profile) {
        return profile != null && profile.approved && !catalog.qualifications(profile.id).isEmpty();
    }

    private Map<String,Object> view(AuthMapper.User account, Profile profile) {
        var avatars = profiles.avatars(account.id);
        var escort = qualified(profile) ? map("avatar",AvatarImage.view(avatars == null ? null : avatars.escortJpeg),
                "bio",profile.bio) : null;
        var result = map("userId",account.id,"nickname",account.name,
                "avatar",AvatarImage.view(avatars == null ? null : avatars.userJpeg),
                "defaultWechat",account.defaultWechatCipher == null ? "" : crypto.decrypt(account.defaultWechatCipher));
        result.put("escort",escort);
        return result;
    }
}
