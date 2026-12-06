package cn.normanclub.jobs;

import cn.normanclub.business.Rows.Task;
import cn.normanclub.config.ClubConfig;
import cn.normanclub.wallet.WalletService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class VirtualSettlementRunnerTest {
    private static final long NOW=1_700_000_000_000L;
    private final Clock clock=Clock.fixed(Instant.ofEpochMilli(NOW),ZoneOffset.UTC);
    private final WalletService wallets=mock(WalletService.class);
    private final TaskService tasks=mock(TaskService.class);

    private VirtualSettlementRunner runner(boolean jobsEnabled){
        var env=new MockEnvironment()
            .withProperty("club.development","true")
            .withProperty("club.jobs-enabled",Boolean.toString(jobsEnabled))
            .withProperty("club.allowed-origins","http://localhost")
            .withProperty("club.encryption-key","AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")
            .withProperty("club.hash-key","AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=");
        return new VirtualSettlementRunner(wallets,tasks,new ClubConfig(env),clock);
    }

    @Test
    void standbyDoesNotSearchClaimOrContactProvider(){
        var runner=runner(false);
        runner.recover();
        runner.run();
        verifyNoInteractions(wallets,tasks);
    }

    @Test
    void catchUpQueuesEachReturnedOrderAndRunnerClaimsOnlyOne(){
        var runner=runner(true);
        when(wallets.unqueuedVirtualSettlementOrders()).thenReturn(List.of("NC_existing","NC_recent"));
        runner.recover();
        verify(tasks).enqueueVirtualSettlement("NC_existing",NOW);
        verify(tasks).enqueueVirtualSettlement("NC_recent",NOW);
        var task=new Task();
        task.aggregateId="NC_existing";
        when(tasks.claimVirtualSettlement()).thenReturn(task);
        when(wallets.reconcileVirtualIncome(task.aggregateId)).thenReturn(false,true);

        runner.run();
        verify(tasks).claimVirtualSettlement();
        verify(tasks).finishVirtualSettlement(task,false);
        runner.run();
        verify(tasks).finishVirtualSettlement(task,true);
    }

    @Test
    void providerFailureUsesRetryWithoutFinishingOrCallingAnotherOrder(){
        var runner=runner(true);
        var task=new Task();
        task.aggregateId="NC_pending";
        when(tasks.claimVirtualSettlement()).thenReturn(task);
        when(wallets.reconcileVirtualIncome(task.aggregateId)).thenThrow(new IllegalStateException("transient"));
        runner.run();
        verify(tasks).claimVirtualSettlement();
        verify(tasks).retryVirtualSettlement(task);
        verify(tasks,never()).finishVirtualSettlement(any(),anyBoolean());
    }

    @Test
    void taskFinalizationUsesClaimedLeaseAndKeepsWaitingOrFailedProviderCallsPending(){
        var mapper=mock(TaskMapper.class);
        var service=new TaskService(mapper,clock);
        var task=new Task();
        task.id="task_virtual";
        when(mapper.dueVirtualSettlement(NOW)).thenReturn(task);
        assertSame(task,service.claimVirtualSettlement());
        long lease=NOW+180_000L;
        assertEquals(lease,task.leaseUntil);
        verify(mapper).claim(task.id,lease);
        verify(mapper,never()).due(anyLong());

        service.finishVirtualSettlement(task,false);
        verify(mapper).finishVirtualSettlement(task.id,lease,"pending",0,NOW+1_800_000L,null);
        service.retryVirtualSettlement(task);
        verify(mapper).finishVirtualSettlement(task.id,lease,"pending",1,NOW+60_000L,"微信结算暂不可核对，将自动重试");
        service.finishVirtualSettlement(task,true);
        verify(mapper).finishVirtualSettlement(task.id,lease,"done",0,NOW,null);
    }
}
