package cn.normanclub.payment;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface WechatVirtualPaymentMapper {
    class Context {
        public String paymentId, appId, offerId, openidCipher, debitIpCipher, refundRequestId, refundIpCipher;
        public Long debitLeaseUntil, refundLeaseUntil;
    }

    class Recharge {
        public String id, paymentId, status, channelOrderId, cashRefundId;
        public int amount, targetCoins;
        public long createdAt;
    }

    @Insert("INSERT INTO wechat_virtual_payment_context(payment_id,app_id,offer_id,openid_cipher) VALUES(#{paymentId},#{appId},#{offerId},#{openidCipher})")
    void insert(Context context);

    @Select("SELECT * FROM wechat_virtual_payment_context WHERE payment_id=#{paymentId}")
    Context context(String paymentId);

    @Select("SELECT id FROM club_user WHERE id=#{userId} AND disabled=FALSE FOR UPDATE")
    String lockUser(String userId);

    @Update("""
            UPDATE wechat_virtual_payment_context SET debit_ip_cipher=COALESCE(debit_ip_cipher,#{ipCipher}), debit_lease_until=#{lease}
            WHERE payment_id=#{paymentId} AND (debit_lease_until IS NULL OR debit_lease_until<=#{now})
            """)
    int claimDebit(String paymentId, String ipCipher, long now, long lease);

    @Update("UPDATE wechat_virtual_payment_context SET debit_lease_until=NULL WHERE payment_id=#{paymentId} AND debit_lease_until=#{lease}")
    int finishDebit(String paymentId, long lease);

    @Update("""
            UPDATE wechat_virtual_payment_context SET refund_request_id=#{refundId},
                refund_ip_cipher=COALESCE(refund_ip_cipher,#{ipCipher}), refund_lease_until=#{lease}
            WHERE payment_id=#{paymentId} AND (refund_request_id IS NULL OR refund_request_id=#{refundId})
                AND (refund_lease_until IS NULL OR refund_lease_until<=#{now})
            """)
    int claimRefund(String paymentId, String refundId, String ipCipher, long now, long lease);

    @Update("UPDATE wechat_virtual_payment_context SET refund_lease_until=NULL WHERE payment_id=#{paymentId} AND refund_lease_until=#{lease}")
    int finishRefund(String paymentId,long lease);

    @Insert("INSERT INTO wechat_virtual_recharge(id,payment_id,amount,target_coins,status,created_at) VALUES(#{id},#{paymentId},#{amount},#{targetCoins},'pending',#{createdAt})")
    void insertRecharge(Recharge recharge);

    @Select("SELECT * FROM wechat_virtual_recharge WHERE id=#{id}")
    Recharge recharge(String id);

    @Select("""
            SELECT r.* FROM wechat_virtual_recharge r JOIN payment_attempt p ON p.id=r.payment_id
            WHERE p.user_id=#{userId} AND r.status IN ('pending','paid') ORDER BY r.created_at DESC,r.id DESC LIMIT 1
            """)
    Recharge pendingRecharge(String userId);

    @Update("UPDATE wechat_virtual_recharge SET status=#{status},channel_order_id=#{channelOrderId} WHERE id=#{id} AND status='pending'")
    int resolveRecharge(String id, String status, String channelOrderId);

    @Update("UPDATE wechat_virtual_recharge SET status='credited' WHERE id=#{id} AND status='paid'")
    int observeCredit(String id);

    @Update("UPDATE wechat_virtual_recharge SET cash_refund_id=#{refundId},status='refunded' WHERE id=#{id} AND cash_refund_id IS NULL")
    int flagCashRefund(String id, String refundId);
}
