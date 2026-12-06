package cn.normanclub.admin;

import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface AdminMapper {
    class UserView {public String id,name,playerId,phoneMasked;public boolean disabled;public long createdAt;}
    class BankDetail {public String bankName,lastFour,verificationProvider;}
    @Select("SELECT u.id,u.name,u.disabled,u.created_at,p.id AS player_id,i.masked_value AS phone_masked FROM club_user u LEFT JOIN service_profile p ON p.user_id=u.id LEFT JOIN login_identity i ON i.user_id=u.id AND i.provider='phone' WHERE u.closed_at IS NULL ORDER BY u.created_at DESC,u.id LIMIT 1000") List<UserView> users();
    @Update("UPDATE club_user SET disabled=#{disabled} WHERE id=#{id} AND closed_at IS NULL") int disable(String id,boolean disabled);
    @Select("""
        SELECT b.bank_name,b.last_four,b.verification_provider FROM member_bank_account b
        JOIN service_profile p ON p.id=b.player_id WHERE p.user_id=#{id}
        """) BankDetail bankDetail(String id);
    @Select("SELECT id FROM staff_account WHERE role='admin' AND disabled=FALSE ORDER BY id FOR UPDATE") List<String> lockAdmins();
}
