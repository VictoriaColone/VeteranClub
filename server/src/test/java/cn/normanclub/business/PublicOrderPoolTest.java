package cn.normanclub.business;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronizationUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PublicOrderPoolTest {
    private final OrderMapper db = mock(OrderMapper.class);
    private final RedisPublicOrderIndex index = mock(RedisPublicOrderIndex.class);
    private final PublicOrderPool pool = new PublicOrderPool(db, Optional.of(index));

    @Test
    void cachedIdsAreHydratedFromMySql() {
        List<String> ids = List.of("available", "no-longer-in-pool");
        var available = order("available");
        when(index.read()).thenReturn(new RedisPublicOrderIndex.Snapshot("existing", ids));
        when(db.publicPoolByIds(ids)).thenReturn(List.of(available));

        assertEquals(List.of(available), pool.orders());
        verify(db).publicPoolByIds(ids);
    }

    @Test
    void cachedEmptyPoolDoesNotQueryMySql() {
        when(index.read()).thenReturn(new RedisPublicOrderIndex.Snapshot("ids:", List.of()));

        assertEquals(List.of(), pool.orders());
        verifyNoInteractions(db);
    }

    @Test
    void cacheMissPublishesIdsAndReturnsCurrentRows() {
        var miss = new RedisPublicOrderIndex.Snapshot(null, null);
        var order = order("public-order");
        order.contactPhoneEnc = "must-not-be-cached";
        when(index.read()).thenReturn(miss);
        when(db.publicPool()).thenReturn(List.of(order));

        assertEquals(List.of(order), pool.orders());
        verify(index).saveIfUnchanged(miss, List.of(order.id));
    }

    @Test
    void transactionalReadDoesNotUseOrPopulateTheSharedIndex() {
        var order = order("transactional-order");
        when(db.publicPool()).thenReturn(List.of(order));

        withSynchronization(() -> {
            assertEquals(List.of(order), pool.orders());
            verifyNoInteractions(index);
        });
    }

    @Test
    void rollbackDoesNotInvalidateSharedIds() {
        withSynchronization(() -> {
            pool.changed();
            TransactionSynchronizationUtils.triggerAfterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
            verifyNoInteractions(index);
        });
    }

    @Test
    void commitInvalidatesSharedIdsOnlyAfterCommit() {
        withSynchronization(() -> {
            pool.changed();
            verifyNoInteractions(index);

            TransactionSynchronizationUtils.triggerAfterCommit();

            verify(index).invalidate();
        });
    }

    @Test
    void redisReadFailureFallsBackToMySql() {
        var order = order("available-during-redis-outage");
        when(index.read()).thenThrow(new TransientDataAccessResourceException("Redis unavailable"));
        when(db.publicPool()).thenReturn(List.of(order));

        assertEquals(List.of(order), pool.orders());
        verify(db).publicPool();
    }

    private static Rows.Order order(String id) {
        var order = new Rows.Order();
        order.id = id;
        return order;
    }

    private static void withSynchronization(Runnable operation) {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            operation.run();
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
            TransactionSynchronizationManager.clearSynchronization();
        }
    }
}
