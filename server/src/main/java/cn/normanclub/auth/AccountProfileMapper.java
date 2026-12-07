package cn.normanclub.auth;

import org.apache.ibatis.annotations.*;

@Mapper
public interface AccountProfileMapper {
    class Avatars {
        public byte[] userJpeg;
        public byte[] escortJpeg;
    }

    @Select("SELECT user_jpeg,escort_jpeg FROM account_avatar WHERE user_id=#{id}")
    Avatars avatars(String id);

    @Insert("""
        INSERT INTO account_avatar(user_id,user_jpeg,escort_jpeg) VALUES(#{id},#{userJpeg},#{escortJpeg})
        ON DUPLICATE KEY UPDATE user_jpeg=#{userJpeg},escort_jpeg=#{escortJpeg}
        """)
    void saveAvatars(String id, byte[] userJpeg, byte[] escortJpeg);

    @Delete("DELETE FROM account_avatar WHERE user_id=#{id}")
    void deleteAvatars(String id);

    @Update("UPDATE club_user SET name=#{name} WHERE id=#{id}")
    void nickname(String id, String name);

    @Update("UPDATE club_user SET default_wechat_cipher=#{cipher} WHERE id=#{id}")
    void defaultWechat(String id, String cipher);

    @Update("UPDATE service_profile SET name=#{name} WHERE user_id=#{id}")
    void escortName(String id, String name);

    @Update("UPDATE service_profile SET bio=#{bio} WHERE user_id=#{id}")
    void escortBio(String id, String bio);
}
