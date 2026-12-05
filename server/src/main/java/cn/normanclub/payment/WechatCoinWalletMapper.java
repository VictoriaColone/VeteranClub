package cn.normanclub.payment;

import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface WechatCoinWalletMapper {
    class Recharge {
        public String id, userId, requestHash, appId, offerId, openidCipher, status, channelOrderId, cashRefundId;
        public int coins;
        public long createdAt;
    }

    @Insert("""
        INSERT INTO wechat_coin_wallet_recharge(id,user_id,request_hash,app_id,offer_id,openid_cipher,coins,status,created_at)
        VALUES(#{id},#{userId},#{requestHash},#{appId},#{offerId},#{openidCipher},#{coins},'pending',#{createdAt})
        """) void insert(Recharge recharge);
    @Select("SELECT * FROM wechat_coin_wallet_recharge WHERE user_id=#{userId} AND request_hash=#{requestHash} FOR UPDATE")
    Recharge byKey(String userId, String requestHash);
    @Select("SELECT * FROM wechat_coin_wallet_recharge WHERE id=#{id}") Recharge get(String id);
    @Select("SELECT * FROM wechat_coin_wallet_recharge WHERE id=#{id} FOR UPDATE") Recharge lock(String id);
    @Select("""
        SELECT * FROM wechat_coin_wallet_recharge WHERE user_id=#{userId}
        ORDER BY CASE WHEN status IN ('pending','review') THEN 0 ELSE 1 END,created_at DESC,id DESC LIMIT 10
        """) List<Recharge> recent(String userId);
    @Update("UPDATE wechat_coin_wallet_recharge SET status=#{status},channel_order_id=#{channelOrderId},cash_refund_id=#{cashRefundId} WHERE id=#{id}")
    void update(Recharge recharge);
}
