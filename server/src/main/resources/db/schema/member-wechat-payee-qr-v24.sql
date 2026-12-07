-- Admin-configured WeChat payee QR codes for manual finance transfers on WeChat withdrawal requests.
ALTER TABLE withdrawal_request ADD COLUMN channel VARCHAR(16) NOT NULL DEFAULT 'bank';
ALTER TABLE withdrawal_request MODIFY COLUMN holder_cipher VARCHAR(1024) NULL;
ALTER TABLE withdrawal_request MODIFY COLUMN number_cipher VARCHAR(1024) NULL;
ALTER TABLE withdrawal_request MODIFY COLUMN bank_name VARCHAR(80) NULL;
ALTER TABLE withdrawal_request MODIFY COLUMN last_four VARCHAR(4) NULL;

CREATE TABLE member_wechat_payee_qr (
    player_id VARCHAR(48) NOT NULL PRIMARY KEY,
    qr_image BLOB NOT NULL,
    updated_by VARCHAR(60) NOT NULL,
    updated_at BIGINT NOT NULL,
    CONSTRAINT fk_wechat_payee_qr_player FOREIGN KEY (player_id) REFERENCES service_profile(id)
);

CREATE TABLE withdrawal_wechat_qr (
    withdrawal_id VARCHAR(48) NOT NULL PRIMARY KEY,
    qr_image BLOB NOT NULL,
    CONSTRAINT fk_withdrawal_wechat_qr_request FOREIGN KEY (withdrawal_id) REFERENCES withdrawal_request(id)
);
