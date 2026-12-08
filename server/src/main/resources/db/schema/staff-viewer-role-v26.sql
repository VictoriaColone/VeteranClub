ALTER TABLE staff_account DROP CONSTRAINT ck_staff_role;
ALTER TABLE staff_account ADD CONSTRAINT ck_staff_role CHECK (role IN ('admin','customer_service','finance','viewer'));
