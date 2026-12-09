package cn.normanclub.wallet;

import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface WalletMapper {
    class Bank {public String playerId,holderCipher,numberCipher,bankName,lastFour,verificationProvider;public long updatedAt;}
    class PayeeQr {public String playerId,updatedBy;public byte[] qrImage;public long updatedAt;}
    class WithdrawalQr {public byte[] qrImage;}
    class Balance {public long total,pending,available,frozen,paid,simulation,virtualPending,virtualHolding;}
    class Income {public String incomeId,orderId,playerId,fundMode;public long amount,frozen,paid,releaseAt;public boolean blocked;}
    class Withdrawal {public String id,userId,playerId,playerName,requestKey,channel,status,holderCipher,numberCipher,bankName,lastFour,reviewNote,paymentReference,paymentNote;public long amount,createdAt,updatedAt;public Long paidAt;}
    class Allocation {public String incomeId;public long amount;}
    class Entry {public String id,playerId,fundMode,kind,referenceId;public long amount,createdAt;}
    class PlatformFunds {public long orderNet,memberCost;}
    class MemberFundTotals {public long balance,withdrawing,withdrawn,totalCount;}
    class MemberFunds {public String playerId,name;public long balance,withdrawing,withdrawn;}
    class SettlementReceipt {
        public String id,reference,sourceId,appId,offerId,payerScope,recordedBy;
        public long amount,allocated,paidAt,settledAt,recordedAt;
    }
    class SettlementAllocation {
        public String orderId,receiptId,releasedBy;
        public long amount,releasedAt;
    }
    class PendingSettlementOrder {
        public String orderId;
        public long orderAmount,memberAmount,memberCount,finishedAt,withdrawableAt;
    }
    class CashSource {
        public String id,appId,offerId,openidCipher,reference;
        public int amount;
        public boolean standalone;
    }
    @Select("SELECT * FROM member_bank_account WHERE player_id=#{id}") Bank bank(String id);
    @Delete("DELETE FROM member_bank_account WHERE player_id=#{id}") void deleteBank(String id);
    @Insert("INSERT INTO member_bank_account(player_id,holder_cipher,number_cipher,bank_name,last_four,updated_at,verification_provider) VALUES(#{playerId},#{holderCipher},#{numberCipher},#{bankName},#{lastFour},#{updatedAt},#{verificationProvider})") void insertBank(Bank b);
    @Select("SELECT CASE WHEN EXISTS (SELECT 1 FROM member_wechat_payee_qr WHERE player_id=#{id}) THEN 1 ELSE 0 END") boolean hasWechatPayeeQr(String id);
    @Select("SELECT * FROM member_wechat_payee_qr WHERE player_id=#{id}") PayeeQr wechatPayeeQr(String id);
    @Delete("DELETE FROM member_wechat_payee_qr WHERE player_id=#{id}") void deleteWechatPayeeQr(String id);
    @Insert("INSERT INTO member_wechat_payee_qr(player_id,qr_image,updated_by,updated_at) VALUES(#{playerId},#{qrImage},#{updatedBy},#{updatedAt})") void insertWechatPayeeQr(PayeeQr qr);
    @Insert("INSERT INTO withdrawal_wechat_qr(withdrawal_id,qr_image) VALUES(#{withdrawalId},#{qrImage})") void insertWithdrawalWechatQr(@Param("withdrawalId") String withdrawalId,@Param("qrImage") byte[] qrImage);
    @Select("SELECT qr_image FROM withdrawal_wechat_qr WHERE withdrawal_id=#{id}") WithdrawalQr withdrawalWechatQr(String id);
    @Select("""
        SELECT CASE WHEN EXISTS (SELECT 1 FROM wallet_income
            WHERE player_id=#{id} AND fund_mode IN ('real','virtual_pending') AND amount>paid)
        OR EXISTS (SELECT 1 FROM withdrawal_request
            WHERE player_id=#{id} AND status='pending')
        THEN 1 ELSE 0 END
        """) boolean hasWalletObligations(String id);
    @Select("""
        SELECT COALESCE(SUM(CASE WHEN fund_mode='real' THEN amount ELSE 0 END),0) total,
               COALESCE(SUM(CASE WHEN fund_mode='real' AND (release_at>#{now} OR blocked=TRUE) THEN amount-frozen-paid ELSE 0 END),0) pending,
               COALESCE(SUM(CASE WHEN fund_mode='real' AND release_at<=#{now} AND blocked=FALSE THEN amount-frozen-paid ELSE 0 END),0) available,
               COALESCE(SUM(CASE WHEN fund_mode='real' THEN frozen ELSE 0 END),0) frozen,
               COALESCE(SUM(CASE WHEN fund_mode='real' THEN paid ELSE 0 END),0) paid,
               COALESCE(SUM(CASE WHEN fund_mode='simulation' THEN amount ELSE 0 END),0) simulation,
               COALESCE(SUM(CASE WHEN fund_mode='virtual_pending' THEN amount ELSE 0 END),0) virtual_pending,
               COALESCE(SUM(CASE WHEN fund_mode='real' AND (release_at>#{now} OR blocked=TRUE)
                    AND EXISTS (SELECT 1 FROM wechat_virtual_settlement_allocation a WHERE a.order_id=w.order_id)
                    THEN amount-frozen-paid ELSE 0 END),0) virtual_holding
        FROM wallet_income w WHERE player_id=#{id}
        """) Balance balance(String id,long now);
    @Select("SELECT * FROM wallet_income WHERE player_id=#{id} AND fund_mode='real' AND release_at<=#{now} AND blocked=FALSE AND amount>frozen+paid ORDER BY release_at,income_id FOR UPDATE") List<Income> available(String id,long now);
    @Select("SELECT * FROM wallet_income WHERE order_id=#{id} ORDER BY player_id") List<Income> orderIncome(String id);
    @Select("SELECT * FROM wallet_income WHERE order_id=#{id} ORDER BY player_id FOR UPDATE") List<Income> lockOrderIncome(String id);
    @Select("SELECT * FROM wallet_income WHERE income_id=#{id} FOR UPDATE") Income income(String id);
    @Insert("INSERT INTO wallet_income(income_id,order_id,player_id,fund_mode,amount,release_at) VALUES(#{incomeId},#{orderId},#{playerId},#{fundMode},#{amount},#{releaseAt})") void insertIncome(Income i);
    @Update("UPDATE wallet_income SET amount=#{amount},frozen=#{frozen},paid=#{paid},blocked=#{blocked} WHERE income_id=#{incomeId}") void updateIncome(Income i);
    @Select("SELECT * FROM withdrawal_request WHERE user_id=#{user} AND request_key=#{key}") Withdrawal request(String user,String key);
    @Select("SELECT * FROM withdrawal_request WHERE id=#{id}") Withdrawal withdrawal(String id);
    @Select("<script>SELECT * FROM withdrawal_request <where><if test='player!=null'>player_id=#{player}</if></where> ORDER BY created_at DESC,id DESC LIMIT 200</script>") List<Withdrawal> withdrawals(String player);
    @Select("SELECT COUNT(*) FROM withdrawal_request WHERE player_id=#{id} AND status='pending'") int active(String id);
    @Select("SELECT COUNT(*) FROM withdrawal_request WHERE status='pending'") int pendingWithdrawalCount();
    @Select("SELECT id FROM withdrawal_request WHERE payment_reference=#{reference}") String referenceOwner(String reference);
    @Insert("INSERT INTO withdrawal_request(id,user_id,player_id,player_name,request_key,channel,amount,status,holder_cipher,number_cipher,bank_name,last_four,created_at,updated_at) VALUES(#{id},#{userId},#{playerId},#{playerName},#{requestKey},#{channel},#{amount},#{status},#{holderCipher},#{numberCipher},#{bankName},#{lastFour},#{createdAt},#{updatedAt})") void insertWithdrawal(Withdrawal w);
    @Update("UPDATE withdrawal_request SET status=#{status},review_note=#{reviewNote},payment_reference=#{paymentReference},payment_note=#{paymentNote},updated_at=#{updatedAt},paid_at=#{paidAt} WHERE id=#{id}") void updateWithdrawal(Withdrawal w);
    @Insert("INSERT INTO withdrawal_allocation(withdrawal_id,income_id,amount) VALUES(#{withdrawal},#{income},#{amount})") void allocate(String withdrawal,String income,long amount);
    @Select("SELECT income_id,amount FROM withdrawal_allocation WHERE withdrawal_id=#{id} ORDER BY income_id") List<Allocation> allocations(String id);
    @Insert("INSERT INTO wallet_entry(id,player_id,fund_mode,kind,reference_id,amount,created_at) VALUES(#{id},#{playerId},#{fundMode},#{kind},#{referenceId},#{amount},#{createdAt})") void entry(Entry e);
    @Select("SELECT * FROM wallet_entry WHERE player_id=#{id} ORDER BY created_at DESC,id DESC LIMIT 100") List<Entry> entries(String id);
    @Update("UPDATE income_entry SET amount=#{amount},status=#{status},paid_at=#{paidAt} WHERE id=#{id}") void syncIncome(String id,int amount,String status,Long paidAt);

    @Select("""
        <script>
        SELECT COALESCE(SUM(GREATEST(p.amount-CASE WHEN o.refund_status='refunded'
                 THEN COALESCE(o.refund_amount,0) ELSE 0 END,0)),0) order_net,
               COALESCE(SUM(o.earnings),0) member_cost
        FROM club_order o
        JOIN payment_attempt p ON p.id=o.payment_id AND p.order_id=o.id
          AND p.user_id=o.boss_id AND p.amount=o.amount
        WHERE o.status='completed' AND o.paid_at IS NOT NULL AND o.finished_at IS NOT NULL
          AND p.status='paid' AND p.currency='CNY' AND p.transaction_id IS NOT NULL AND p.merchant_id IS NOT NULL
          AND (p.channel=#{virtualChannel} OR p.channel IN
            <foreach collection="cashChannels" item="channel" open="(" separator="," close=")">#{channel}</foreach>)
        </script>
        """) PlatformFunds platformFunds(@Param("cashChannels") List<String> cashChannels,
            @Param("virtualChannel") String virtualChannel);

    String MEMBER_FUND_AMOUNTS = """
        COALESCE(SUM(CASE WHEN w.fund_mode='virtual_pending' THEN w.amount
                         ELSE w.amount-w.frozen-w.paid END),0) balance,
        COALESCE(SUM(CASE WHEN w.fund_mode='real' THEN w.frozen ELSE 0 END),0) withdrawing,
        COALESCE(SUM(CASE WHEN w.fund_mode='real' THEN w.paid ELSE 0 END),0) withdrawn
        """;
    String MEMBER_FUND_FILTER = "WHERE w.fund_mode IN ('real','virtual_pending') AND w.amount>0";

    @Select("SELECT " + MEMBER_FUND_AMOUNTS + ",COUNT(DISTINCT w.player_id) total_count FROM wallet_income w "
        + MEMBER_FUND_FILTER)
    MemberFundTotals memberFundTotals();

    @Select("SELECT w.player_id,COALESCE(NULLIF(p.name,''),w.player_id) name," + MEMBER_FUND_AMOUNTS + """
        FROM wallet_income w LEFT JOIN service_profile p ON p.id=w.player_id
        """ + MEMBER_FUND_FILTER + """
         GROUP BY w.player_id,p.name ORDER BY balance DESC,w.player_id LIMIT #{limit} OFFSET #{offset}
        """)
    List<MemberFunds> memberFunds(@Param("limit") int limit,@Param("offset") long offset);

    @Select("""
        SELECT * FROM wechat_virtual_settlement_receipt
        ORDER BY (amount>allocated) DESC, settled_at DESC, id DESC LIMIT 200
        """) List<SettlementReceipt> virtualReceipts();
    @Select("SELECT * FROM wechat_virtual_settlement_receipt WHERE source_id=#{id}") SettlementReceipt virtualReceiptBySource(String id);
    @Insert("""
        INSERT INTO wechat_virtual_settlement_receipt(id,reference,source_id,app_id,offer_id,payer_scope,amount,paid_at,settled_at,recorded_by,recorded_at)
        VALUES(#{id},#{reference},#{sourceId},#{appId},#{offerId},#{payerScope},#{amount},#{paidAt},#{settledAt},#{recordedBy},#{recordedAt})
        """) void insertVirtualReceipt(SettlementReceipt receipt);
    @Update("""
        UPDATE wechat_virtual_settlement_receipt SET allocated=allocated+#{amount}
        WHERE id=#{id} AND allocated<=amount-#{amount}
        """) int allocateVirtualReceipt(String id,long amount);
    @Insert("""
        INSERT INTO wechat_virtual_settlement_allocation(order_id,receipt_id,amount,released_by,released_at)
        VALUES(#{orderId},#{receiptId},#{amount},#{releasedBy},#{releasedAt})
        """) void insertVirtualAllocation(SettlementAllocation allocation);
    @Update("""
        UPDATE wallet_income SET fund_mode='real', release_at=LEAST(release_at,#{now})
        WHERE income_id=#{id} AND fund_mode='virtual_pending' AND blocked=FALSE AND frozen=0 AND paid=0
        """) int releaseVirtualIncome(@Param("id") String id,@Param("now") long now);
    @Select("""
        SELECT v.* FROM wechat_virtual_settlement_receipt v
        WHERE v.app_id=#{appId} AND v.offer_id=#{offerId} AND v.payer_scope=#{payerScope}
          AND paid_at<=#{orderPaidAt} AND allocated<amount
          AND (EXISTS (SELECT 1 FROM wechat_virtual_recharge r JOIN payment_attempt p ON p.id=r.payment_id
                 WHERE r.id=v.source_id AND p.user_id=#{buyerId} AND r.status IN ('paid','credited')
                   AND r.cash_refund_id IS NULL AND UPPER(r.channel_order_id)=v.reference)
               OR EXISTS (SELECT 1 FROM wechat_coin_wallet_recharge r WHERE r.id=v.source_id AND r.user_id=#{buyerId}
                   AND r.status='paid' AND r.cash_refund_id IS NULL AND UPPER(r.channel_order_id)=v.reference)
               OR (NOT EXISTS (SELECT 1 FROM wechat_virtual_recharge r WHERE r.id=v.source_id)
                   AND NOT EXISTS (SELECT 1 FROM wechat_coin_wallet_recharge r WHERE r.id=v.source_id)))
        ORDER BY v.id LIMIT 200 FOR UPDATE
        """) List<SettlementReceipt> lockAvailableReceipts(String appId,String offerId,String payerScope,String buyerId,long orderPaidAt);
    String CASH_SOURCES = """
        SELECT id,app_id,offer_id,openid_cipher,reference,amount,standalone
        FROM (
          SELECT r.id,c.app_id,c.offer_id,c.openid_cipher,r.channel_order_id reference,r.amount,FALSE standalone,r.created_at
          FROM wechat_virtual_recharge r JOIN payment_attempt p ON p.id=r.payment_id
          JOIN wechat_virtual_payment_context c ON c.payment_id=p.id
          WHERE p.user_id=#{userId} AND p.channel='wechat_virtual' AND c.app_id=#{appId} AND c.offer_id=#{offerId}
            AND r.status IN ('paid','credited') AND r.cash_refund_id IS NULL AND r.channel_order_id IS NOT NULL
          UNION ALL
          SELECT r.id,r.app_id,r.offer_id,r.openid_cipher,r.channel_order_id,r.coins*100,TRUE,r.created_at
          FROM wechat_coin_wallet_recharge r
          WHERE r.user_id=#{userId} AND r.app_id=#{appId} AND r.offer_id=#{offerId}
            AND r.status='paid' AND r.cash_refund_id IS NULL AND r.channel_order_id IS NOT NULL
        ) sources
        WHERE created_at<=#{orderPaidAt}
        """;
    String UNVERIFIED_CASH_SOURCES = CASH_SOURCES + """
          AND NOT EXISTS (SELECT 1 FROM wechat_virtual_settlement_receipt v WHERE v.source_id=sources.id)
        """;
    @Select("SELECT COUNT(*) FROM (" + UNVERIFIED_CASH_SOURCES + ") candidates")
    long unverifiedCashSourceCount(String userId,String appId,String offerId,long orderPaidAt);
    @Select(UNVERIFIED_CASH_SOURCES + " ORDER BY created_at DESC,id DESC LIMIT 4 OFFSET #{offset}")
    List<CashSource> unverifiedCashSources(String userId,String appId,String offerId,long orderPaidAt,long offset);
    @Select("SELECT openid_cipher FROM (" + CASH_SOURCES + ") candidates LIMIT 128")
    List<String> cashSourceIdentities(String userId,String appId,String offerId,long orderPaidAt);
    @Select("""
        SELECT EXISTS (SELECT 1 FROM wechat_virtual_recharge WHERE id=#{id})
            OR EXISTS (SELECT 1 FROM wechat_coin_wallet_recharge WHERE id=#{id})
        """) boolean localCashSourceExists(String id);
    @Select("""
        SELECT r.id,c.app_id,c.offer_id,c.openid_cipher,r.channel_order_id reference,r.amount,FALSE standalone
        FROM wechat_virtual_recharge r JOIN payment_attempt p ON p.id=r.payment_id
        JOIN wechat_virtual_payment_context c ON c.payment_id=p.id
        WHERE r.id=#{id} AND p.user_id=#{userId} AND p.channel='wechat_virtual' AND r.status IN ('paid','credited')
          AND r.cash_refund_id IS NULL AND r.channel_order_id IS NOT NULL FOR UPDATE
        """) CashSource lockTiedCashSource(String id,String userId);
    @Select("""
        SELECT id,app_id,offer_id,openid_cipher,channel_order_id reference,coins*100 amount,TRUE standalone
        FROM wechat_coin_wallet_recharge WHERE id=#{id} AND user_id=#{userId}
          AND status='paid' AND cash_refund_id IS NULL AND channel_order_id IS NOT NULL FOR UPDATE
        """) CashSource lockStandaloneCashSource(String id,String userId);
    @Select("""
        SELECT o.id order_id,o.amount order_amount,o.finished_at,
               SUM(w.amount) member_amount,COUNT(*) member_count,MAX(w.release_at) withdrawable_at
        FROM club_order o
        JOIN payment_attempt p ON p.id=o.payment_id AND p.order_id=o.id AND p.user_id=o.boss_id AND p.amount=o.amount
        JOIN wechat_virtual_payment_context c ON c.payment_id=p.id AND c.offer_id=p.merchant_id
        JOIN wallet_income w ON w.order_id=o.id
        WHERE o.status='completed' AND o.paid_at IS NOT NULL AND o.finished_at IS NOT NULL
          AND o.refund_status NOT IN ('pending','processing') AND p.channel='wechat_virtual'
          AND p.status='paid' AND p.currency='CNY' AND p.transaction_id=CONCAT('xpay:',p.id)
          AND NOT EXISTS (SELECT 1 FROM wechat_virtual_settlement_allocation a WHERE a.order_id=o.id)
        GROUP BY o.id,o.amount,o.finished_at
        HAVING SUM(w.amount)>0 AND SUM(CASE WHEN w.fund_mode='virtual_pending' AND w.blocked=FALSE
             AND w.frozen=0 AND w.paid=0 THEN 1 ELSE 0 END)=COUNT(*)
           AND COUNT(*)=(SELECT COUNT(*) FROM order_member m WHERE m.order_id=o.id)
        ORDER BY o.finished_at,o.id LIMIT 200
        """) List<PendingSettlementOrder> pendingVirtualSettlementOrders();
    @Select("""
        SELECT o.id FROM club_order o JOIN payment_attempt p ON p.id=o.payment_id
        WHERE o.status='completed' AND o.paid_at IS NOT NULL AND o.refund_status NOT IN ('pending','processing')
          AND p.channel='wechat_virtual' AND p.status='paid'
          AND EXISTS (SELECT 1 FROM wallet_income w WHERE w.order_id=o.id AND w.fund_mode='virtual_pending'
            AND w.amount>0 AND w.blocked=FALSE)
          AND NOT EXISTS(SELECT 1 FROM background_task t WHERE t.type='VIRTUAL_SETTLEMENT' AND t.aggregate_id=o.id)
        ORDER BY o.finished_at,o.id LIMIT 100
        """) List<String> unqueuedVirtualSettlementOrders();
}
