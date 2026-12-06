package cn.normanclub.wallet;

import cn.normanclub.config.ClubConfig;
import cn.normanclub.payment.WechatMerchantTransferGateway;
import cn.normanclub.security.Crypto;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Objects;
import org.springframework.boot.task.ThreadPoolTaskSchedulerBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import static cn.normanclub.common.ApiException.require;

@Component
class WechatWithdrawalRunner {
    private static final ZoneId SETTLEMENT_ZONE = ZoneId.of("Asia/Shanghai");
    private static final long LEASE_MILLIS = Duration.ofMinutes(3).toMillis();
    private static final long RETRY_MILLIS = Duration.ofMinutes(1).toMillis();
    private static final long MIDNIGHT_BUFFER_MILLIS = Duration.ofMinutes(2).toMillis();
    private static final long MAX_REPLY_AGE_MILLIS = Duration.ofDays(29).toMillis();
    private static final int MIN_BILL_FEN = 100;

    private final WechatWithdrawalMapper db;
    private final WechatWithdrawalService withdrawals;
    private final WalletService wallets;
    private final WechatMerchantTransferGateway gateway;
    private final ClubConfig config;
    private final Crypto crypto;
    private final Clock clock;
    private final TransactionTemplate tx;

    WechatWithdrawalRunner(WechatWithdrawalMapper db, WechatWithdrawalService withdrawals,
            WalletService wallets, WechatMerchantTransferGateway gateway, ClubConfig config,
            Crypto crypto, Clock clock, PlatformTransactionManager manager) {
        this.db = db;
        this.withdrawals = withdrawals;
        this.wallets = wallets;
        this.gateway = gateway;
        this.config = config;
        this.crypto = crypto;
        this.clock = clock;
        this.tx = new TransactionTemplate(manager);
        this.tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Scheduled(fixedDelay=10_000,scheduler="wechatWithdrawalScheduler")
    public void run() {
        if (config.jobsEnabled) runOnce();
    }

    void runOnce() {
        if (!withdrawals.enabled()) return;
        var claim = tx.execute(status -> claim());
        if (claim == null) return;
        try {
            if (claim.activeBillNo == null) submitNextBill(claim);
            else reconcile(claim);
        } catch (RuntimeException failure) {
            // Unknown channel outcomes never release the frozen amount or create a new bill number.
            reschedule(claim, clock.millis() + RETRY_MILLIS);
        }
    }

    private WechatWithdrawalMapper.Payout claim() {
        long now = clock.millis();
        var payout = db.due(gateway.merchantId(), gateway.miniAppId(), now);
        if (payout == null) return null;
        payout.leaseToken = Crypto.id("");
        payout.leaseUntil = now + LEASE_MILLIS;
        db.updatePayout(payout);
        return payout;
    }

    private void submitNextBill(WechatWithdrawalMapper.Payout claim) {
        long now = clock.millis();
        if (nearMidnight(now)) {
            reschedule(claim, nextDay(now));
            return;
        }
        boolean stillAuthorized = withdrawals.validateDispatch(claim);
        var bill = tx.execute(status -> prepareNewBill(claim, stillAuthorized));
        if (bill == null) return;
        sendStableBill(claim, bill);
        reschedule(claim, clock.millis() + RETRY_MILLIS);
    }

    private WechatWithdrawalMapper.Bill prepareNewBill(WechatWithdrawalMapper.Payout claim, boolean stillAuthorized) {
        var withdrawal = wallets.locked(claim.withdrawalId);
        var payout = db.lockPayout(claim.withdrawalId);
        if (!ownsLease(claim, payout) || payout.activeBillNo != null) return null;
        require(withdrawal.userId.equals(payout.userId), 409, "微信零钱收款人账户不一致");
        require("approved".equals(withdrawal.status) || "processing".equals(withdrawal.status), 409, "提现状态已变更");
        if (!stillAuthorized || !withdrawals.currentRecipientMatches(payout)) {
            wallets.failedWechatPayout(withdrawal, payout.paidAmount);
            finish(payout);
            return null;
        }
        long now = clock.millis();
        if (nearMidnight(now)) {
            waitUntil(payout, nextDay(now));
            return null;
        }

        db.ensureQuota(payout.merchantId);
        db.lockQuota(payout.merchantId);
        now = clock.millis();
        if (nearMidnight(now)) {
            waitUntil(payout, nextDay(now));
            return null;
        }
        long day = businessDay(now).toEpochDay();
        long remaining = withdrawal.amount - payout.paidAmount;
        long allowed = Math.min(gateway.singleLimitFen(), Math.min(
            gateway.merchantDailyLimitFen() - db.merchantUsed(payout.merchantId, day),
            gateway.userDailyLimitFen() - db.recipientUsed(payout.merchantId, payout.recipientScope, day)));
        int amount = billAmount(remaining, allowed);
        if (amount == 0) {
            waitUntil(payout, nextDay(now));
            return null;
        }

        var bill = new WechatWithdrawalMapper.Bill();
        bill.billNo = Crypto.id("");
        bill.withdrawalId = payout.withdrawalId;
        bill.merchantId = payout.merchantId;
        bill.recipientScope = payout.recipientScope;
        bill.amount = amount;
        bill.state = "in_flight";
        bill.createdAt = now;
        bill.reservedDay = day;
        db.insertBill(bill);
        payout.activeBillNo = bill.billNo;
        db.updatePayout(payout);
        wallets.inProgressWechatPayout(withdrawal);
        return bill;
    }

    static int billAmount(long remaining, long allowed) {
        long tranche = Math.min(remaining, allowed);
        if (remaining > tranche && remaining - tranche < MIN_BILL_FEN) tranche = remaining - MIN_BILL_FEN;
        return tranche < MIN_BILL_FEN ? 0 : (int) tranche;
    }

    private void reconcile(WechatWithdrawalMapper.Payout claim) {
        var bill = db.bill(claim.activeBillNo);
        require(bill != null && claim.withdrawalId.equals(bill.withdrawalId) && claim.merchantId.equals(bill.merchantId),
            409, "微信转账单记录不一致");
        if (clock.millis() - bill.createdAt >= MAX_REPLY_AGE_MILLIS) {
            tx.executeWithoutResult(status -> flagReview(claim));
            return;
        }

        WechatMerchantTransferGateway.Transfer transfer;
        try {
            transfer = gateway.query(bill.billNo);
        } catch (WechatMerchantTransferGateway.BillNotFound notFound) {
            if (withdrawals.validateDispatch(claim)) sendStableBill(claim, bill);
            reschedule(claim, clock.millis() + RETRY_MILLIS);
            return;
        }
        verifyTransfer(claim, bill, transfer);
        switch (transfer.state()) {
            case "SUCCESS", "FAIL", "CANCELLED" ->
                tx.executeWithoutResult(status -> applyResult(claim, bill, transfer));
            default -> reschedule(claim, clock.millis() + RETRY_MILLIS);
        }
    }

    private void verifyTransfer(WechatWithdrawalMapper.Payout payout, WechatWithdrawalMapper.Bill bill,
            WechatMerchantTransferGateway.Transfer transfer) {
        // In authorization mode WeChat may omit OpenID. The saved authorization is already locked to its verified recipient.
        require(bill.billNo.equals(transfer.billNo()) && bill.merchantId.equals(transfer.merchantId())
            && payout.appId.equals(transfer.appId()) && Objects.equals(transfer.amountFen(), bill.amount)
            && transfer.transferBillNo() != null && !transfer.transferBillNo().isBlank()
            && (transfer.openId() == null || Crypto.equal(payout.recipientScope, withdrawals.scope(payout.appId, transfer.openId()))),
            502, "微信转账单渠道、收款身份或金额不一致");
    }

    private void sendStableBill(WechatWithdrawalMapper.Payout claim, WechatWithdrawalMapper.Bill bill) {
        long now = clock.millis();
        // These bounds leave room for the provider request before the lease or business day expires.
        if (nearMidnight(now) || claim.leaseUntil == null || claim.leaseUntil - now <= 30_000L) return;
        if (!withdrawals.currentRecipientMatches(claim)) return;
        // The persisted merchant bill number is the provider's idempotency key. Never generate a replacement here.
        gateway.submit(bill.billNo, claim.providerAuthorizationId, bill.amount, crypto.decrypt(claim.legalNameCipher));
    }

    private void applyResult(WechatWithdrawalMapper.Payout claim, WechatWithdrawalMapper.Bill checkedBill,
            WechatMerchantTransferGateway.Transfer transfer) {
        var withdrawal = wallets.locked(claim.withdrawalId);
        var payout = db.lockPayout(claim.withdrawalId);
        if (!ownsLease(claim, payout) || !checkedBill.billNo.equals(payout.activeBillNo)) return;
        db.lockQuota(payout.merchantId);
        var bill = db.bill(checkedBill.billNo);
        if (!"in_flight".equals(bill.state)) return;
        verifyTransfer(payout, bill, transfer);
        long now = clock.millis();
        if ("SUCCESS".equals(transfer.state())) {
            payout.paidAmount += bill.amount;
            wallets.settleWechatBill(withdrawal, bill, transfer.transferBillNo(), payout.paidAmount);
            bill.state = "paid";
        } else {
            wallets.failedWechatPayout(withdrawal, payout.paidAmount);
            bill.state = "failed";
        }
        bill.providerBillNo = transfer.transferBillNo();
        // Count this on the confirmation day too, even when the provider was delayed across midnight.
        bill.finishedDay = businessDay(now).toEpochDay();
        db.updateBill(bill);
        payout.activeBillNo = null;
        if ("paid".equals(bill.state) && payout.paidAmount < withdrawal.amount) waitUntil(payout, now);
        else finish(payout);
    }

    private void reschedule(WechatWithdrawalMapper.Payout claim, long when) {
        tx.executeWithoutResult(status -> {
            var payout = db.lockPayout(claim.withdrawalId);
            if (ownsLease(claim, payout)) waitUntil(payout, when);
        });
    }

    private void flagReview(WechatWithdrawalMapper.Payout claim) {
        var withdrawal = wallets.locked(claim.withdrawalId);
        var payout = db.lockPayout(claim.withdrawalId);
        if (!ownsLease(claim, payout)) return;
        payout.state = "review";
        payout.leaseToken = null;
        payout.leaseUntil = null;
        db.updatePayout(payout);
        wallets.reviewWechatPayout(withdrawal);
    }

    private boolean ownsLease(WechatWithdrawalMapper.Payout claim, WechatWithdrawalMapper.Payout current) {
        return current != null && "queued".equals(current.state) && claim.leaseToken.equals(current.leaseToken)
            && current.leaseUntil != null && clock.millis() < current.leaseUntil;
    }

    private void finish(WechatWithdrawalMapper.Payout payout) {
        payout.state = "done";
        waitUntil(payout, clock.millis());
    }

    private void waitUntil(WechatWithdrawalMapper.Payout payout, long when) {
        payout.runAt = when;
        payout.leaseToken = null;
        payout.leaseUntil = null;
        db.updatePayout(payout);
    }

    static LocalDate businessDay(long timestamp) {
        return Instant.ofEpochMilli(timestamp).atZone(SETTLEMENT_ZONE).toLocalDate();
    }

    private static long nextDay(long timestamp) {
        return businessDay(timestamp).plusDays(1).atStartOfDay(SETTLEMENT_ZONE).toInstant().toEpochMilli();
    }

    private static boolean nearMidnight(long timestamp) {
        return nextDay(timestamp) - timestamp <= MIDNIGHT_BUFFER_MILLIS;
    }
}

@Configuration(proxyBeanMethods=false)
class WechatWithdrawalScheduling {
    @Bean("wechatWithdrawalScheduler")
    ThreadPoolTaskScheduler wechatWithdrawalScheduler(ThreadPoolTaskSchedulerBuilder builder) {
        return builder.poolSize(1).threadNamePrefix("wechat-withdrawal-").build();
    }
}
