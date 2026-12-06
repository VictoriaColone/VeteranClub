package cn.normanclub.auth;

import java.time.Clock;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import cn.normanclub.business.*;
import cn.normanclub.common.ApiException;
import cn.normanclub.common.Inputs;
import cn.normanclub.security.*;
import static cn.normanclub.common.ApiException.require;

@Service
public class AccountClosureService {
    private final AuthMapper users;private final AuthService auth;private final CatalogMapper catalog;private final AccountClosureMapper db;private final Crypto crypto;private final Clock clock;private final AuditService audit;private final PresenceUpdates presence;
    public AccountClosureService(AuthMapper users,AuthService auth,CatalogMapper catalog,AccountClosureMapper db,Crypto crypto,Clock clock,AuditService audit,PresenceUpdates presence){this.users=users;this.auth=auth;this.catalog=catalog;this.db=db;this.crypto=crypto;this.clock=clock;this.audit=audit;this.presence=presence;}
    @Transactional(isolation=Isolation.READ_COMMITTED,noRollbackFor=ApiException.class)
    public void close(Actor actor,Map<String,Object> body,String ip){
        actor.user();Inputs in=new Inputs(body,"code","confirm");require(in.bool("confirm"),400,"请确认注销账号");
        var phone=users.phoneByUser(actor.id());require(phone!=null,403,"体验账号不支持注销，请联系平台");
        auth.consumeCode(crypto.decrypt(phone.subjectCipher),in.text("code",6,6),ip,"close");
        var user=users.lockUser(actor.id());require(user!=null&&!user.disabled,403,"当前账号暂不可用");
        retire(actor,user.id,"注销用户账号","短信验证成功");
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public void deleteUser(Actor operator,String id,Map<String,Object> body) {
        operator.roles("admin");
        require(new Inputs(body,"confirm").bool("confirm"),400,"请确认删除用户");
        var user=users.lockUser(Inputs.identifier(id));
        require(user!=null,404,"用户不存在");
        if(user.closedAt!=null)return;
        retire(operator,user.id,"删除用户账号","管理员确认删除");
    }

    private void retire(Actor operator,String userId,String action,String confirmation) {
        var profile=catalog.byUser(userId);if(profile!=null)profile=catalog.lockProfile(profile.id);
        String playerId=profile==null?null:profile.id;
        require(db.openOrders(userId,playerId)==0&&db.openPayments(userId)==0&&db.openCoinRecharges(userId)==0,
                409,"账号还有未完成订单、售后、支付或充值，请处理后重试");
        require(db.unpaidIncome(playerId)==0&&db.withdrawals(playerId)==0,409,"账号还有未结清收益或提现，请处理后重试");
        long now=clock.millis();
        require(db.close(userId,now)==1,409,"账号状态已更新，请重试");
        users.revoke(userId,"user");
        db.identities(userId);db.wechatIdentity(userId);db.wechatWithdrawalAuthorization(userId);db.wechatState(userId);db.wechatLoginStates(userId);
        db.bank(playerId);db.avatars(userId);db.profile(userId);db.qualifications(playerId);db.applications(userId,now);
        audit.record(operator.name(),action,userId,confirmation+"，解除手机号和微信登录及清除账号身份资料，保留历史交易记录");
        presence.changed();
    }
}
