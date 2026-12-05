CREATE TABLE wechat_virtual_payment_context (
 payment_id VARCHAR(48) PRIMARY KEY,
 app_id VARCHAR(32) NOT NULL,
 offer_id VARCHAR(64) NOT NULL,
 openid_cipher VARCHAR(1024) NOT NULL,
 debit_ip_cipher VARCHAR(1024),
 debit_lease_until BIGINT,
 refund_request_id VARCHAR(48),
 refund_ip_cipher VARCHAR(1024),
 refund_lease_until BIGINT,
 FOREIGN KEY(payment_id) REFERENCES payment_attempt(id)
);
CREATE TABLE wechat_virtual_recharge (
 id VARCHAR(32) PRIMARY KEY,
 payment_id VARCHAR(48) NOT NULL,
 amount INT NOT NULL,
 target_coins INT NOT NULL,
 status VARCHAR(16) NOT NULL,
 channel_order_id VARCHAR(120),
 cash_refund_id VARCHAR(120),
 created_at BIGINT NOT NULL,
 CHECK (amount > 0 AND target_coins > 0),
 FOREIGN KEY(payment_id) REFERENCES payment_attempt(id)
);
CREATE INDEX ix_virtual_recharge_payment ON wechat_virtual_recharge(payment_id,status);
