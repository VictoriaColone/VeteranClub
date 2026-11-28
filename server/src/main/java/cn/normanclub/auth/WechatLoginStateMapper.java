package cn.normanclub.auth;

import org.apache.ibatis.annotations.*;

@Mapper
interface WechatLoginStateMapper {
    class State {
        public String stateHash, browserHash, accountId, sessionHash;
        public long expiresAt;
    }

    @Insert("INSERT INTO wechat_login_state(state_hash,browser_hash,account_id,session_hash,expires_at) VALUES(#{stateHash},#{browserHash},#{accountId},#{sessionHash},#{expiresAt})")
    void insert(State state);

    @Select("SELECT * FROM wechat_login_state WHERE state_hash=#{stateHash} AND browser_hash=#{browserHash} AND expires_at>#{now}")
    State active(String stateHash, String browserHash, long now);

    @Delete("DELETE FROM wechat_login_state WHERE state_hash=#{stateHash} AND browser_hash=#{browserHash} AND expires_at>#{now}")
    int consume(String stateHash, String browserHash, long now);

    @Delete("DELETE FROM wechat_login_state WHERE expires_at<=#{now}")
    void purge(long now);
}
