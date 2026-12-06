package cn.normanclub.jobs;

import cn.normanclub.config.ClubConfig;
import cn.normanclub.wallet.WalletService;
import java.time.Clock;
import org.springframework.boot.task.ThreadPoolTaskSchedulerBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;

@Component
public class VirtualSettlementRunner {
    private final WalletService wallets;
    private final TaskService tasks;
    private final ClubConfig config;
    private final Clock clock;

    public VirtualSettlementRunner(WalletService wallets,TaskService tasks,ClubConfig config,Clock clock){
        this.wallets=wallets;
        this.tasks=tasks;
        this.config=config;
        this.clock=clock;
    }

    @Scheduled(fixedDelay=10_000,scheduler="virtualSettlementScheduler")
    public void run(){
        if(!config.jobsEnabled)return;
        var task=tasks.claimVirtualSettlement();
        if(task==null)return;
        boolean done;
        try{
            done=wallets.reconcileVirtualIncome(task.aggregateId);
        }catch(Exception unavailable){
            tasks.retryVirtualSettlement(task);
            return;
        }
        tasks.finishVirtualSettlement(task,done);
    }

    @Scheduled(fixedDelay=60_000,scheduler="virtualSettlementScheduler")
    public void recover(){
        if(!config.jobsEnabled)return;
        long now=clock.millis();
        for(String orderId:wallets.unqueuedVirtualSettlementOrders())tasks.enqueueVirtualSettlement(orderId,now);
    }
}

@Configuration(proxyBeanMethods=false)
class VirtualSettlementScheduling {
    // Keep the default Spring scheduler for payments, refunds and unrelated tasks.
    @Bean("taskScheduler")
    ThreadPoolTaskScheduler taskScheduler(ThreadPoolTaskSchedulerBuilder builder){return builder.build();}

    @Bean("virtualSettlementScheduler")
    ThreadPoolTaskScheduler virtualSettlementScheduler(ThreadPoolTaskSchedulerBuilder builder){
        return builder.poolSize(1).threadNamePrefix("virtual-settlement-").build();
    }
}
