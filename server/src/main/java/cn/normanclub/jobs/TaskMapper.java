package cn.normanclub.jobs;

import java.util.List;
import org.apache.ibatis.annotations.*;
import cn.normanclub.business.Rows.Task;

@Mapper
public interface TaskMapper {
    @Insert("INSERT INTO background_task(id,type,aggregate_id,state,run_at,attempts) VALUES(#{id},#{type},#{aggregateId},'pending',#{runAt},0) ON DUPLICATE KEY UPDATE aggregate_id=#{aggregateId}") void enqueue(Task t);
    @Select("""
        SELECT * FROM background_task WHERE type<>'VIRTUAL_SETTLEMENT'
        AND ((state='pending' AND run_at<=#{now}) OR (state='running' AND lease_until<=#{now}))
        ORDER BY run_at LIMIT 1 FOR UPDATE SKIP LOCKED
        """) Task due(long now);
    @Select("""
        SELECT * FROM background_task WHERE type='VIRTUAL_SETTLEMENT'
        AND ((state='pending' AND run_at<=#{now}) OR (state='running' AND lease_until<=#{now}) OR state='failed')
        ORDER BY run_at LIMIT 1 FOR UPDATE SKIP LOCKED
        """) Task dueVirtualSettlement(long now);
    @Update("UPDATE background_task SET state='running',lease_until=#{lease},attempts=attempts+1 WHERE id=#{id}") void claim(String id,long lease);
    @Update("UPDATE background_task SET state=#{state},run_at=#{runAt},lease_until=NULL,last_error=#{error} WHERE id=#{id}") void finish(String id,String state,long runAt,String error);
    @Update("UPDATE background_task SET state='pending',attempts=0,run_at=#{runAt},lease_until=NULL,last_error=NULL WHERE id=#{id}") void awaitingChannel(String id,long runAt);
    @Update("""
        UPDATE background_task SET state=#{state},attempts=#{attempts},run_at=#{runAt},lease_until=NULL,last_error=#{error}
        WHERE id=#{id} AND type='VIRTUAL_SETTLEMENT' AND state='running' AND lease_until=#{lease}
        """) void finishVirtualSettlement(String id,long lease,String state,int attempts,long runAt,String error);
    @Insert("""
        INSERT INTO background_task(id,type,aggregate_id,state,run_at,attempts,last_error)
        VALUES(#{id},#{type},#{aggregateId},'blocked',#{runAt},0,#{lastError}) ON DUPLICATE KEY UPDATE aggregate_id=#{aggregateId}
        """) void flagReview(Task task);
    @Update("UPDATE background_task SET state='done',last_error=NULL WHERE type=#{type} AND aggregate_id=#{aggregate}")
    void resolveReview(String type,String aggregate);
    @Select("SELECT * FROM background_task WHERE state IN ('blocked','failed') ORDER BY run_at LIMIT 100") List<Task> problems();
    @Select("SELECT COUNT(*) FROM background_task WHERE type='VIRTUAL_REFUND_REVIEW' AND aggregate_id=#{id} AND state IN ('blocked','failed')")
    int virtualRefundOnHold(String id);
    @Insert("""
        INSERT INTO background_task(id,type,aggregate_id,state,run_at,attempts,last_error)
        VALUES(#{id},'VIRTUAL_REFUND_REVIEW',#{aggregateId},'blocked',#{runAt},0,#{lastError})
        ON DUPLICATE KEY UPDATE state='blocked',run_at=#{runAt},last_error=#{lastError}
        """) void holdVirtualRefund(Task task);
    @Update("""
        UPDATE background_task SET state='pending',run_at=#{now},lease_until=NULL,last_error=NULL
        WHERE type='REFUND' AND aggregate_id=#{id} AND state IN ('pending','done')
        """) void wakeRefund(String id,long now);
    @Update("""
        UPDATE background_task SET state='pending',run_at=#{now},attempts=0,lease_until=NULL,last_error=NULL
        WHERE type='AUTO_CONFIRM_ORDER' AND aggregate_id=#{id} AND state='done'
        """) void wakePausedAutoConfirmation(String id,long now);
}
