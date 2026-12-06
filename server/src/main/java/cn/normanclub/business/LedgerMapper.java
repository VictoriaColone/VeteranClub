package cn.normanclub.business;

import java.util.List;
import org.apache.ibatis.annotations.*;
import cn.normanclub.business.Rows.*;

@Mapper
public interface LedgerMapper {
    @Select("SELECT * FROM income_entry WHERE order_id=#{order} AND player_id=#{player}") Income income(String order,String player);
    @Select("""
        <script>
        SELECT order_id,player_id FROM income_entry WHERE status='paid' AND order_id IN
        <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
        </script>
        """)
    List<Income> paidSharesForOrders(@Param("ids") List<String> ids);
    @Select("<script>SELECT * FROM income_entry <if test='player!=null'>WHERE player_id=#{player}</if> ORDER BY created_at DESC LIMIT 1000</script>") List<Income> incomes(String player);
    @Select("""
        SELECT i.*,w.fund_mode FROM income_entry i LEFT JOIN wallet_income w ON w.income_id=i.id
        WHERE i.player_id=#{player} ORDER BY i.created_at DESC LIMIT 1000
        """) List<Income> memberIncomes(String player);
    @Select("SELECT COALESCE(SUM(amount-paid),0) FROM wallet_income WHERE fund_mode='real'") long realPending();
    @Select("<script>SELECT COALESCE(SUM(amount),0) AS total,COALESCE(SUM(CASE WHEN status='paid' THEN amount ELSE 0 END),0) AS paid FROM income_entry <if test='player!=null'>WHERE player_id=#{player}</if></script>") WalletTotals totals(String player);
    @Insert("INSERT INTO income_entry(id,order_id,player_id,player_name,amount,status,created_at) VALUES(#{id},#{orderId},#{playerId},#{playerName},#{amount},#{status},#{createdAt})") void insertIncome(Income i);
    @Insert("INSERT INTO payout(id,income_id,amount,status,created_at,updated_at) VALUES(#{id},#{income},#{amount},'awaiting_channel',#{now},#{now})") void insertPayout(String id,String income,int amount,long now);
    @Select("SELECT * FROM payment_attempt WHERE id=#{id}") Payment payment(String id);
    @Select("SELECT * FROM payment_attempt WHERE id=#{id} FOR UPDATE") Payment lockPayment(String id);
    @Select("SELECT * FROM payment_attempt WHERE user_id=#{user} AND request_key=#{key}") Payment paymentRequest(String user,String key);
    @Select("SELECT * FROM payment_attempt WHERE order_id=#{id}") List<Payment> payments(String id);
    @Insert("INSERT INTO payment_attempt(id,order_id,user_id,channel,request_key,amount,currency,status,client_params,created_at,updated_at) VALUES(#{id},#{orderId},#{userId},#{channel},#{requestKey},#{amount},#{currency},#{status},#{clientParams},#{createdAt},#{updatedAt})") void insertPayment(Payment p);
    @Update("UPDATE payment_attempt SET status=#{status},transaction_id=#{transactionId},merchant_id=#{merchantId},client_params=#{clientParams},updated_at=#{updatedAt} WHERE id=#{id}") void updatePayment(Payment p);
    @Select("SELECT payment_id FROM payment_notification WHERE event_key=#{key}") String notificationPayment(String key);
    @Insert("INSERT INTO payment_notification(event_key,payment_id,received_at) VALUES(#{key},#{payment},#{now})") void notification(String key,String payment,long now);
    @Select("SELECT * FROM refund_request WHERE id=#{id} FOR UPDATE") Refund lockRefund(String id);
    @Select("SELECT * FROM refund_request WHERE id=#{id}") Refund refundRequest(String id);
    @Select("""
        SELECT r.* FROM payment_attempt p JOIN club_order o ON o.id=p.order_id AND o.payment_id=p.id
        JOIN refund_request r ON r.id=o.refund_id AND r.payment_id=p.id AND r.order_id=o.id
        WHERE p.user_id=#{userId} AND p.channel='wechat_virtual' AND p.status='paid'
          AND o.refund_status='processing' AND r.status='processing' AND r.amount=p.amount
          AND NOT EXISTS (SELECT 1 FROM background_task t WHERE t.type='VIRTUAL_REFUND_REVIEW'
            AND t.aggregate_id=r.id AND t.state IN ('blocked','failed'))
        ORDER BY r.created_at,r.id LIMIT 20
        """) List<Refund> resumableVirtualRefunds(String userId);
    @Insert("INSERT INTO refund_request(id,order_id,payment_id,amount,status,reason,created_at) VALUES(#{id},#{orderId},#{paymentId},#{amount},#{status},#{reason},#{createdAt})") void insertRefund(Refund r);
    @Update("UPDATE refund_request SET status=#{status},review_note=#{reviewNote},reviewed_at=#{reviewedAt},channel_refund_id=#{channelRefundId} WHERE id=#{id}") void updateRefund(Refund r);
}
