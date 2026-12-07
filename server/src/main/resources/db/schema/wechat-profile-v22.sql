ALTER TABLE login_identity ADD COLUMN wechat_nickname_cipher VARCHAR(512) DEFAULT NULL;
ALTER TABLE login_identity ADD COLUMN wechat_avatar_jpeg BLOB DEFAULT NULL;
