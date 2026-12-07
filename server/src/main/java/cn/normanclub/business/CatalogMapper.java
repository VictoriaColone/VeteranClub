package cn.normanclub.business;

import java.util.List;
import org.apache.ibatis.annotations.*;
import cn.normanclub.business.Rows.*;

@Mapper
public interface CatalogMapper {
    class EscortSummary extends Profile { public boolean hasAvatar; }
    class EscortAvatar { public byte[] escortJpeg; }

    @Select("""
        <script>
        SELECT p.*, (a.escort_jpeg IS NOT NULL) AS has_avatar
        FROM service_profile p JOIN club_user u ON u.id=p.user_id
        LEFT JOIN account_avatar a ON a.user_id=p.user_id
        WHERE p.approved=TRUE AND u.disabled=FALSE
        <if test="viewerId != null">AND p.user_id != #{viewerId}</if>
        <if test="id != null">AND p.id=#{id}</if>
        <if test="search != null">AND LOWER(p.name) LIKE #{search} ESCAPE '!'</if>
        AND EXISTS (SELECT 1 FROM service_qualification q WHERE q.player_id=p.id
            <if test="game != null">AND q.game_id=#{game}</if>
            <if test="type != null">AND q.service_type=#{type}</if>)
        ORDER BY p.available DESC,p.created_at DESC,p.id LIMIT 200
        </script>
        """)
    List<EscortSummary> escorts(String viewerId, String id, String game, String type, String search);

    @Select("""
        SELECT a.escort_jpeg FROM account_avatar a
        JOIN service_profile p ON p.user_id=a.user_id JOIN club_user u ON u.id=p.user_id
        WHERE p.id=#{id} AND p.approved=TRUE AND u.disabled=FALSE AND a.escort_jpeg IS NOT NULL
          AND EXISTS (SELECT 1 FROM service_qualification q WHERE q.player_id=p.id)
        """)
    EscortAvatar escortAvatar(String id);
    @Select("SELECT * FROM service_profile WHERE user_id=#{userId}") Profile byUser(String userId);
    @Select("SELECT * FROM service_profile WHERE id=#{id}") Profile profile(String id);
    @Select("SELECT * FROM service_profile WHERE id=#{id} FOR UPDATE") Profile lockProfile(String id);
    @Select("SELECT COUNT(*) FROM club_user WHERE id=#{id} AND disabled=FALSE") int activeAccount(String id);
    @Select("SELECT COUNT(*) FROM club_user WHERE id=#{id} AND closed_at IS NULL") int openAccount(String id);
    @Select("SELECT p.* FROM service_profile p JOIN club_user u ON u.id=p.user_id WHERE u.closed_at IS NULL ORDER BY p.created_at DESC,p.id LIMIT 1000") List<Profile> profiles();
    @Insert("INSERT INTO service_profile(id,user_id,name,subtitle,game_ids,tags,rating,completed,price,commission_bps,color,avatar,available,approved,bio,created_at) VALUES(#{id},#{userId},#{name},#{subtitle},#{gameIds},#{tags},#{rating},#{completed},#{price},#{commissionBps},#{color},#{avatar},#{available},#{approved},#{bio},#{createdAt})") void insertProfile(Profile p);
    @Update("UPDATE service_profile SET name=#{name},game_ids=#{gameIds},price=#{price},commission_bps=#{commissionBps},available=#{available},approved=#{approved} WHERE id=#{id}") void updateProfile(Profile p);
    @Select("SELECT * FROM service_qualification WHERE player_id=#{id}") List<Qualification> qualifications(String id);
    @Select("SELECT * FROM service_qualification") List<Qualification> allQualifications();
    @Select("SELECT MIN(p.price) FROM service_profile p JOIN service_qualification q ON q.player_id=p.id WHERE p.approved=TRUE AND q.service_type=#{type} AND q.game_id=#{game}") Integer minimumPrice(String type,String game);
    @Select("SELECT COUNT(*) FROM service_qualification WHERE player_id=#{id} AND service_type=#{type} AND game_id=#{game}") int qualified(String id,String type,String game);
    @Insert("INSERT INTO service_qualification(player_id,service_type,game_id,granted_at) VALUES(#{playerId},#{serviceType},#{gameId},#{grantedAt})") void grant(Qualification q);
    @Delete("DELETE FROM service_qualification WHERE player_id=#{id}") void revoke(String id);
    @Select("SELECT * FROM product WHERE id=#{id} AND seller_type='club'") Product product(String id);
    @Select("SELECT * FROM product WHERE id=#{id} AND seller_type='club' FOR UPDATE") Product lockProduct(String id);
    @Select("SELECT * FROM product WHERE seller_type='club' AND active=TRUE ORDER BY created_at DESC,id LIMIT 500") List<Product> publicProducts();
    @Select("SELECT * FROM product WHERE seller_type='club' ORDER BY created_at DESC,id") List<Product> adminProducts();
    @Update("UPDATE product SET title=#{title},description=#{description},task=#{task},price=#{price},active=#{active} WHERE id=#{id} AND seller_type='club'") void updateProduct(Product product);
    @Insert("INSERT INTO product(id,seller_type,seller_name,game_id,service_type,title,description,price,task,active,created_at) VALUES(#{id},'club',#{sellerName},#{gameId},#{serviceType},#{title},#{description},#{price},#{task},#{active},#{createdAt})") void insertProduct(Product p);
    @Select("<script>SELECT * FROM qualification_application <if test='!staff'>WHERE user_id=#{userId}</if> ORDER BY created_at DESC LIMIT 500</script>") List<Application> applications(boolean staff,String userId);
    @Select("SELECT COUNT(*) FROM qualification_application WHERE status IN ('pending','assessment')") int pendingApplicationCount();
    @Select("SELECT * FROM qualification_application WHERE id=#{id}") Application application(String id);
    @Select("SELECT * FROM qualification_application WHERE id=#{id} FOR UPDATE") Application lockApplication(String id);
    @Insert("INSERT INTO qualification_application(id,user_id,player_id,name,service_type,game_ids,introduction,status,active_key,created_at) VALUES(#{id},#{userId},#{playerId},#{name},#{serviceType},#{gameIds},#{introduction},#{status},#{activeKey},#{createdAt})") void insertApplication(Application a);
    @Update("UPDATE qualification_application SET status=#{status},active_key=#{activeKey},score=#{score},review_note=#{reviewNote},reviewed_at=#{reviewedAt} WHERE id=#{id}") void updateApplication(Application a);
}
