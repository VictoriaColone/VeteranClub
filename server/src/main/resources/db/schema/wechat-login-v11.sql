CREATE TABLE wechat_login_state (
 state_hash VARCHAR(64) PRIMARY KEY,
 browser_hash VARCHAR(64) NOT NULL,
 account_id VARCHAR(48),
 session_hash VARCHAR(64),
 expires_at BIGINT NOT NULL,
 INDEX ix_wechat_login_state_expiry(expires_at),
 INDEX ix_wechat_login_state_account(account_id)
);
