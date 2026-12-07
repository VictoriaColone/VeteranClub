-- Retire WeChat balance cash-out (merchant transfer). Run only when no WeChat payout or bill exists.
DROP TABLE wallet_wechat_bill;
DROP TABLE wallet_wechat_payout;
DROP TABLE wallet_wechat_merchant_quota;
DROP TABLE wallet_wechat_authorization;
ALTER TABLE withdrawal_allocation DROP COLUMN settled_amount;
ALTER TABLE withdrawal_request MODIFY COLUMN holder_cipher VARCHAR(1024) NOT NULL;
ALTER TABLE withdrawal_request MODIFY COLUMN number_cipher VARCHAR(1024) NOT NULL;
ALTER TABLE withdrawal_request MODIFY COLUMN bank_name VARCHAR(80) NOT NULL;
ALTER TABLE withdrawal_request MODIFY COLUMN last_four VARCHAR(4) NOT NULL;
