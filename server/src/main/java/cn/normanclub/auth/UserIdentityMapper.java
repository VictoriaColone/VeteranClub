package cn.normanclub.auth;

import org.apache.ibatis.annotations.*;

@Mapper
public interface UserIdentityMapper {
    class Entry {public String id,realNameCipher,idNumberCipher,identityConsentVersion;public Long identitySubmittedAt;}
    @Select("SELECT id,real_name_cipher,id_number_cipher,identity_submitted_at,identity_consent_version FROM club_user WHERE id=#{id}") Entry get(String id);
    @Update("UPDATE club_user SET real_name_cipher=#{realNameCipher},id_number_cipher=#{idNumberCipher},identity_submitted_at=#{identitySubmittedAt},identity_consent_version=#{identityConsentVersion} WHERE id=#{id} AND identity_submitted_at IS NULL AND disabled=FALSE AND closed_at IS NULL") int submit(Entry entry);
}
