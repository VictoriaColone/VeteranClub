CREATE TABLE wechat_virtual_settlement_receipt (
 id VARCHAR(48) PRIMARY KEY,
 source_id VARCHAR(48) NOT NULL,
 reference VARCHAR(120) NOT NULL,
 app_id VARCHAR(32) NOT NULL,
 offer_id VARCHAR(64) NOT NULL,
 payer_scope VARCHAR(64) NOT NULL,
 amount BIGINT NOT NULL,
 allocated BIGINT NOT NULL DEFAULT 0,
 paid_at BIGINT NOT NULL,
 settled_at BIGINT NOT NULL,
 recorded_by VARCHAR(48) NOT NULL,
 recorded_at BIGINT NOT NULL,
 CONSTRAINT uq_virtual_settlement_source UNIQUE (source_id),
 CONSTRAINT uq_virtual_settlement_reference UNIQUE (reference),
 CONSTRAINT ck_virtual_settlement_capacity CHECK (amount > 0 AND allocated >= 0 AND allocated <= amount),
 CONSTRAINT ck_virtual_settlement_receipt_time CHECK (paid_at > 0 AND settled_at >= paid_at AND recorded_at >= settled_at)
);
CREATE TABLE wechat_virtual_settlement_allocation (
 order_id VARCHAR(48) NOT NULL,
 receipt_id VARCHAR(48) NOT NULL,
 amount BIGINT NOT NULL,
 released_by VARCHAR(48) NOT NULL,
 released_at BIGINT NOT NULL,
 PRIMARY KEY (order_id,receipt_id),
 CONSTRAINT fk_virtual_settlement_order FOREIGN KEY (order_id) REFERENCES club_order(id),
 CONSTRAINT fk_virtual_settlement_receipt FOREIGN KEY (receipt_id) REFERENCES wechat_virtual_settlement_receipt(id),
 CONSTRAINT ck_virtual_settlement_allocation_amount CHECK (amount > 0),
 CONSTRAINT ck_virtual_settlement_release_time CHECK (released_at > 0)
);
CREATE INDEX ix_virtual_settlement_receipt ON wechat_virtual_settlement_allocation(receipt_id);
CREATE INDEX ix_virtual_settlement_payer ON wechat_virtual_settlement_receipt(app_id,offer_id,payer_scope,paid_at,id);
