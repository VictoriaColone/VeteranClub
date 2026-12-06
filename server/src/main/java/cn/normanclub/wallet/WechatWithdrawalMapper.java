package cn.normanclub.wallet;

import org.apache.ibatis.annotations.*;

@Mapper
interface WechatWithdrawalMapper {
    class Authorization {
        public String userId, appId, merchantId, requestNo, recipientScope, legalNameScope, state;
        public String providerAuthorizationId, packageCipher;
        public long createdAt, updatedAt;
    }

    class Payout {
        public String withdrawalId, userId, appId, merchantId, recipientScope, legalNameScope, legalNameCipher;
        public String authorizationNo, providerAuthorizationId, state, activeBillNo, leaseToken;
        public long paidAmount, runAt;
        public Long leaseUntil;
    }

    class Bill {
        public String billNo, withdrawalId, merchantId, recipientScope, state, providerBillNo;
        public int amount;
        public long createdAt, reservedDay;
        public Long finishedDay;
    }

    @Select("SELECT * FROM wallet_wechat_authorization WHERE user_id=#{userId} AND app_id=#{appId}")
    Authorization authorization(String userId, String appId);

    @Select("SELECT * FROM wallet_wechat_authorization WHERE request_no=#{requestNo} FOR UPDATE")
    Authorization lockAuthorization(String requestNo);

    @Insert("""
        INSERT INTO wallet_wechat_authorization(user_id,app_id,merchant_id,request_no,recipient_scope,legal_name_scope,state,created_at,updated_at)
        VALUES(#{userId},#{appId},#{merchantId},#{requestNo},#{recipientScope},#{legalNameScope},#{state},#{createdAt},#{updatedAt})
        ON DUPLICATE KEY UPDATE merchant_id=#{merchantId},request_no=#{requestNo},recipient_scope=#{recipientScope},
          legal_name_scope=#{legalNameScope},state=#{state},created_at=#{createdAt},updated_at=#{updatedAt},
          provider_authorization_id=NULL,package_cipher=NULL
        """)
    void createAuthorization(Authorization authorization);

    @Update("""
        UPDATE wallet_wechat_authorization SET state=#{state}, provider_authorization_id=#{providerAuthorizationId},
          package_cipher=#{packageCipher}, updated_at=#{updatedAt} WHERE request_no=#{requestNo}
        """)
    void updateAuthorization(Authorization authorization);

    @Select("SELECT * FROM wallet_wechat_payout WHERE withdrawal_id=#{withdrawalId} FOR UPDATE")
    Payout lockPayout(String withdrawalId);

    @Insert("""
        INSERT INTO wallet_wechat_payout(withdrawal_id,user_id,app_id,merchant_id,recipient_scope,legal_name_scope,legal_name_cipher,authorization_no,
          provider_authorization_id,state,run_at)
        VALUES(#{withdrawalId},#{userId},#{appId},#{merchantId},#{recipientScope},#{legalNameScope},#{legalNameCipher},#{authorizationNo},
          #{providerAuthorizationId},#{state},#{runAt})
        """)
    void insertPayout(Payout payout);

    @Update("""
        UPDATE wallet_wechat_payout SET state=#{state},paid_amount=#{paidAmount},active_bill_no=#{activeBillNo},
          run_at=#{runAt},lease_token=#{leaseToken},lease_until=#{leaseUntil} WHERE withdrawal_id=#{withdrawalId}
        """)
    void updatePayout(Payout payout);

    @Select("""
        SELECT * FROM wallet_wechat_payout
        WHERE state='queued' AND merchant_id=#{merchantId} AND app_id=#{appId}
          AND run_at<=#{now} AND (lease_until IS NULL OR lease_until<=#{now})
        ORDER BY run_at,withdrawal_id LIMIT 1 FOR UPDATE SKIP LOCKED
        """)
    Payout due(String merchantId, String appId, long now);

    @Insert("""
        INSERT INTO wallet_wechat_merchant_quota(merchant_id) VALUES(#{merchantId})
        ON DUPLICATE KEY UPDATE merchant_id=#{merchantId}
        """)
    void ensureQuota(String merchantId);

    @Select("SELECT merchant_id FROM wallet_wechat_merchant_quota WHERE merchant_id=#{merchantId} FOR UPDATE")
    String lockQuota(String merchantId);

    @Select("""
        SELECT COALESCE(SUM(amount),0) FROM wallet_wechat_bill WHERE merchant_id=#{merchantId}
          AND (reserved_day=#{day} OR finished_day=#{day} OR state='in_flight')
        """)
    long merchantUsed(String merchantId, long day);

    @Select("""
        SELECT COALESCE(SUM(amount),0) FROM wallet_wechat_bill WHERE merchant_id=#{merchantId}
          AND recipient_scope=#{recipientScope} AND (reserved_day=#{day} OR finished_day=#{day} OR state='in_flight')
        """)
    long recipientUsed(String merchantId, String recipientScope, long day);

    @Select("SELECT * FROM wallet_wechat_bill WHERE bill_no=#{billNo}")
    Bill bill(String billNo);

    @Insert("""
        INSERT INTO wallet_wechat_bill(bill_no,withdrawal_id,merchant_id,recipient_scope,amount,state,created_at,reserved_day)
        VALUES(#{billNo},#{withdrawalId},#{merchantId},#{recipientScope},#{amount},#{state},#{createdAt},#{reservedDay})
        """)
    void insertBill(Bill bill);

    @Update("""
        UPDATE wallet_wechat_bill SET state=#{state},finished_day=#{finishedDay},provider_bill_no=#{providerBillNo}
        WHERE bill_no=#{billNo}
        """)
    void updateBill(Bill bill);
}
