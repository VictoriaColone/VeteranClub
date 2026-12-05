CREATE TABLE account_avatar (
    user_id VARCHAR(48) NOT NULL PRIMARY KEY,
    user_jpeg BLOB,
    escort_jpeg BLOB,
    CONSTRAINT fk_account_avatar_owner FOREIGN KEY (user_id) REFERENCES club_user(id)
);
