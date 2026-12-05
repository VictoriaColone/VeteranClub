CREATE TABLE wechat_coin_wallet_recharge (
 id VARCHAR(32) PRIMARY KEY,
 user_id VARCHAR(48) NOT NULL,
 request_hash CHAR(64) NOT NULL,
 app_id VARCHAR(32) NOT NULL,
 offer_id VARCHAR(64) NOT NULL,
 openid_cipher VARCHAR(1024) NOT NULL,
 coins INT NOT NULL,
 status VARCHAR(16) NOT NULL,
 channel_order_id VARCHAR(120),
 cash_refund_id VARCHAR(120),
 created_at BIGINT NOT NULL,
 CONSTRAINT uq_coin_wallet_request UNIQUE (user_id,request_hash),
 CONSTRAINT uq_coin_wallet_channel UNIQUE (app_id,channel_order_id),
 CONSTRAINT uq_coin_wallet_refund UNIQUE (app_id,cash_refund_id),
 CHECK (coins BETWEEN 1 AND 1000),
 CHECK (status IN ('pending','paid','closed','review','refunded')),
 FOREIGN KEY (user_id) REFERENCES club_user(id)
);
CREATE INDEX ix_coin_wallet_recent ON wechat_coin_wallet_recharge(user_id,created_at,id);
