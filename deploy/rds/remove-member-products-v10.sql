-- Run once as database administrator in the selected application schema.
-- Back up the schema and stop application writes before running this migration.
DELETE FROM product WHERE seller_type = 'member';
ALTER TABLE product ALTER COLUMN seller_type SET DEFAULT 'club';
ALTER TABLE product ADD CONSTRAINT ck_product_official_only CHECK (seller_type = 'club');
