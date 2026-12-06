-- Cash-out channel changes apply to new requests only.
ALTER TABLE withdrawal_request MODIFY COLUMN holder_cipher VARCHAR(1024) NULL;
ALTER TABLE withdrawal_request MODIFY COLUMN number_cipher VARCHAR(1024) NULL;
ALTER TABLE withdrawal_request MODIFY COLUMN bank_name VARCHAR(80) NULL;
ALTER TABLE withdrawal_request MODIFY COLUMN last_four VARCHAR(4) NULL;
ALTER TABLE withdrawal_allocation ADD COLUMN settled_amount BIGINT NOT NULL DEFAULT 0;

CREATE TABLE wallet_wechat_authorization (
    user_id VARCHAR(48) NOT NULL,
    app_id VARCHAR(32) NOT NULL,
    merchant_id VARCHAR(32) NOT NULL,
    request_no VARCHAR(32) NOT NULL UNIQUE,
    recipient_scope VARCHAR(64) NOT NULL,
    legal_name_scope VARCHAR(64) NOT NULL,
    state VARCHAR(24) NOT NULL,
    provider_authorization_id VARCHAR(32),
    package_cipher VARCHAR(2048),
    created_at BIGINT NOT NULL,
    updated_at BIGINT NOT NULL,
    PRIMARY KEY (user_id, app_id)
);

CREATE TABLE wallet_wechat_payout (
    withdrawal_id VARCHAR(48) PRIMARY KEY,
    user_id VARCHAR(48) NOT NULL,
    app_id VARCHAR(32) NOT NULL,
    merchant_id VARCHAR(32) NOT NULL,
    recipient_scope VARCHAR(64) NOT NULL,
    legal_name_scope VARCHAR(64) NOT NULL,
    legal_name_cipher VARCHAR(1024) NOT NULL,
    authorization_no VARCHAR(32) NOT NULL,
    provider_authorization_id VARCHAR(32) NOT NULL,
    paid_amount BIGINT NOT NULL DEFAULT 0 CHECK (paid_amount >= 0),
    state VARCHAR(16) NOT NULL,
    active_bill_no VARCHAR(32),
    run_at BIGINT NOT NULL,
    lease_token VARCHAR(32),
    lease_until BIGINT,
    FOREIGN KEY (withdrawal_id) REFERENCES withdrawal_request(id)
);
CREATE INDEX ix_wallet_wechat_payout_due ON wallet_wechat_payout(state, run_at, lease_until);

CREATE TABLE wallet_wechat_merchant_quota (
    merchant_id VARCHAR(32) PRIMARY KEY
);

CREATE TABLE wallet_wechat_bill (
    bill_no VARCHAR(32) PRIMARY KEY,
    withdrawal_id VARCHAR(48) NOT NULL,
    merchant_id VARCHAR(32) NOT NULL,
    recipient_scope VARCHAR(64) NOT NULL,
    amount INT NOT NULL CHECK (amount > 0),
    state VARCHAR(16) NOT NULL,
    created_at BIGINT NOT NULL,
    reserved_day BIGINT NOT NULL,
    finished_day BIGINT,
    provider_bill_no VARCHAR(64) UNIQUE,
    FOREIGN KEY (withdrawal_id) REFERENCES withdrawal_request(id)
);
CREATE INDEX ix_wallet_wechat_bill_quota ON wallet_wechat_bill(merchant_id, recipient_scope, state, reserved_day, finished_day);
