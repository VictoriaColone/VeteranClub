package cn.normanclub.auth;

import java.time.Clock;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import cn.normanclub.business.AuditService;
import cn.normanclub.business.CatalogMapper;
import cn.normanclub.common.*;
import cn.normanclub.security.*;
import static cn.normanclub.common.ApiException.require;
import static cn.normanclub.business.Rows.map;

@Service
public class UserIdentityService {
    public static final String CONSENT_VERSION="2026-12-05";
    private final UserIdentityMapper db;private final AuthMapper users;private final Crypto crypto;private final Clock clock;private final AbuseService abuse;private final AuditService audit;private final CatalogMapper catalog;
    public UserIdentityService(UserIdentityMapper db,AuthMapper users,Crypto crypto,Clock clock,AbuseService abuse,AuditService audit,CatalogMapper catalog){this.db=db;this.users=users;this.crypto=crypto;this.clock=clock;this.abuse=abuse;this.audit=audit;this.catalog=catalog;}
    public Map<String,Object> current(Actor actor){actor.user();return view(db.get(actor.id()),actor.id());}
    private Map<String,Object> view(UserIdentityMapper.Entry entry,String userId){
        boolean submitted=entry!=null&&entry.identitySubmittedAt!=null;
        String number=submittedNumber(entry);
        var profile=catalog.byUser(userId);boolean onboarded=profile!=null&&profile.approved&&!catalog.qualifications(profile.id).isEmpty();
        boolean adult=isAdult(number);
        return map("userId",userId,"status",submitted?"self_declared":"missing","adult",adult,"onboarded",onboarded,"canOrder",adult,"maskedName",submitted?ResidentIdentity.maskedName(crypto.decrypt(entry.realNameCipher)):"","maskedIdNumber",submitted?ResidentIdentity.maskedNumber(number):"","submittedAt",submitted?entry.identitySubmittedAt:null,"consentVersion",CONSENT_VERSION,"verification","not_verified");
    }
    private String submittedNumber(UserIdentityMapper.Entry entry){
        return entry!=null&&entry.identitySubmittedAt!=null?crypto.decrypt(entry.idNumberCipher):null;
    }
    private boolean isAdult(String number){return number!=null&&ResidentIdentity.adult(number,clock);}
    public boolean canOrder(String userId){return isAdult(submittedNumber(db.get(userId)));}
    public void requireOrdering(Actor actor){
        actor.user();var user=users.user(actor.id());require(user!=null&&!user.disabled,403,"当前账号暂不可用");
        String number=submittedNumber(db.get(actor.id()));
        require(number!=null,403,"请先前往我的 → 实名认证填写身份信息，再下单或付款");
        require(isAdult(number),403,"根据填写的证件信息，您未满18周岁，暂不能下单或付款");
    }
    @Transactional public Map<String,Object> submit(Actor actor,Map<String,Object> body){
        actor.user();abuse.limit("identity-submit",actor.id(),10,86_400_000);
        Inputs in=new Inputs(body,"name","idNumber","consent","consentVersion","expectedUserId");
        if(in.has("expectedUserId"))require(actor.id().equals(in.text("expectedUserId",1,48)),409,"登录账号已变化，请重新打开实名认证");
        require(in.bool("consent")&&CONSENT_VERSION.equals(in.text("consentVersion",1,24)),400,"请阅读并同意身份信息处理说明");
        String name=ResidentIdentity.name(in.text("name",2,60)),number=ResidentIdentity.number(in.text("idNumber",18,18),clock);
        require(!ResidentIdentity.birth(number).plusYears(14).isAfter(ResidentIdentity.today(clock)),403,"暂不受理未满14周岁用户的身份信息，填写内容未保存");
        var user=users.lockUser(actor.id());require(user!=null&&!user.disabled,403,"当前账号暂不可用");
        var previous=db.get(actor.id());require(previous.identitySubmittedAt==null,409,"身份信息已提交，修改请联系平台客服");
        UserIdentityMapper.Entry entry=new UserIdentityMapper.Entry();entry.id=actor.id();entry.realNameCipher=crypto.encrypt(name);entry.idNumberCipher=crypto.encrypt(number);entry.identitySubmittedAt=clock.millis();entry.identityConsentVersion=CONSENT_VERSION;
        require(db.submit(entry)==1,409,"身份信息已更新，请刷新后重试");
        audit.record(actor.name(),"提交身份信息",actor.id(),"用户填报；未联网核验");return view(entry,actor.id());
    }
}
