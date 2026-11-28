package cn.normanclub.business;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import cn.normanclub.business.Rows.Order;

/** Redis can share candidate IDs; MySQL remains authoritative for orders and claims. */
@Component
public class PublicOrderPool {
    private static final Logger log = LoggerFactory.getLogger(PublicOrderPool.class);
    private static final long CACHE_NANOS = TimeUnit.SECONDS.toNanos(5);
    private final OrderMapper db;
    private final RedisPublicOrderIndex redis;
    private List<Order> snapshot;
    private long refreshedAt;
    private volatile long retryRedisAt = System.nanoTime();

    public PublicOrderPool(OrderMapper db) {
        this(db, Optional.empty());
    }

    @Autowired
    public PublicOrderPool(OrderMapper db, Optional<RedisPublicOrderIndex> redis) {
        this.db = db;
        this.redis = redis.orElse(null);
    }

    public List<Order> orders() {
        // Grab runs in a transaction and must not publish a transaction's view of the pool.
        if (TransactionSynchronizationManager.isActualTransactionActive()) return db.publicPool();
        if (!canUseRedis()) return localOrders();

        RedisPublicOrderIndex.Snapshot cached;
        try {
            cached = redis.read();
        } catch (DataAccessException failure) {
            redisUnavailable();
            return localOrders();
        }
        if (cached.ids() != null) {
            return cached.ids().isEmpty() ? List.of() : db.publicPoolByIds(cached.ids());
        }
        List<Order> current = db.publicPool();
        if (current.size() <= RedisPublicOrderIndex.MAX_IDS) {
            try {
                redis.saveIfUnchanged(cached, current.stream().map(order -> order.id).toList());
            } catch (DataAccessException failure) {
                redisUnavailable();
            }
        }
        return current;
    }

    private synchronized List<Order> localOrders(){
        long now=System.nanoTime();
        if(snapshot==null||now-refreshedAt>=CACHE_NANOS){
            snapshot=List.copyOf(db.publicPool());refreshedAt=now;
        }
        return snapshot;
    }

    public void invalidate() {
        synchronized (this) {
            snapshot = null;
        }
        if (canUseRedis()) {
            try {
                redis.invalidate();
            } catch (DataAccessException failure) {
                redisUnavailable();
            }
        }
    }

    private boolean canUseRedis() {
        return redis != null && System.nanoTime() - retryRedisAt >= 0;
    }

    private void redisUnavailable() {
        retryRedisAt = System.nanoTime() + CACHE_NANOS;
        log.warn("Redis public order index unavailable; retrying after a short pause.");
    }

    // Never publish uncommitted state, nor invalidate a newer cache from a rollback.
    public void changed(){
        if(TransactionSynchronizationManager.isSynchronizationActive()){
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
                @Override public void afterCommit(){invalidate();}
            });
        }else invalidate();
    }
}
