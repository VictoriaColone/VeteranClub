<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue';
import UniIcons from '@club-ui/uni-icons/uni-icons.vue';
import { ApiError, time, withdrawalStatusLabel, type MemberWallet } from '@stellar/core';
import { api, httpMode, useIdentity } from '../store';
import { accountHeaderStyle, accountPageStyle, getPlatformLayout } from '../services/platform';
import { miniCashAmount } from '../services/mobile-amounts';

const props = defineProps<{
  kind: 'withdrawals' | 'entries';
  visible: boolean;
  layout: ReturnType<typeof getPlatformLayout>;
}>();
const identity = useIdentity();
const wallet = ref<MemberWallet | null>(null);
const loading = ref(true);
const error = ref('');
const cancelling = ref('');
const title = computed(() => props.kind === 'withdrawals' ? '提现记录' : '收支明细');
const entryLabels: Record<string, string> = {
  credit: '订单收入', refund: '退款调整', freeze: '申请提现', unfreeze: '提现解冻', paid: '提现已付款',
  virtual_release: '金币收入对账',
};
let revision = 0;
let timer: ReturnType<typeof setTimeout> | undefined;

function back() {
  uni.navigateBack({fail: () => uni.redirectTo({url: '/pages/account/wallet'})});
}
async function load() {
  clearTimeout(timer);
  const current = ++revision;
  if (!props.visible) return;
  loading.value = !wallet.value;
  try {
    if (!identity.session) await identity.restore();
    if (current !== revision) return;
    if (!identity.session) throw new Error('请先返回首页登录。');
    const profile = await identity.refreshProfile();
    if (current !== revision) return;
    if (!profile?.escort) {
      wallet.value = null;
      error.value = '仅已取得服务资格的成员可查看钱包记录。';
      return;
    }
    const result = await api.memberWallet();
    if (current !== revision) return;
    wallet.value = result;
    error.value = '';
  } catch (e) {
    if (current !== revision) return;
    if (e instanceof ApiError && (e.code === 401 || e.code === 403)) wallet.value = null;
    error.value = e instanceof Error ? e.message : '记录暂时无法读取，请重试。';
  } finally {
    if (current === revision) {
      loading.value = false;
      if (props.visible && identity.session && wallet.value) timer = setTimeout(load, 30_000);
    }
  }
}
async function cancel(id: string) {
  const owner = identity.session?.userId;
  if (cancelling.value || !owner || !httpMode) return;
  cancelling.value = id;
  const current = () => props.visible && identity.session?.userId === owner && cancelling.value === id;
  try {
    const confirmed = await new Promise<boolean>(resolve => uni.showModal({
      title: '撤销提现', content: '撤销后冻结金额将退回可提现余额。',
      success: result => resolve(result.confirm), fail: () => resolve(false),
    }));
    if (!confirmed || !current()) return;
    await api.cancelWithdrawal(id);
    if (current()) await load();
  } catch (e) {
    if (current()) error.value = e instanceof Error ? e.message : '撤销失败，请稍后查询。';
  } finally {
    if (current()) cancelling.value = '';
  }
}
watch(() => [props.visible, identity.session?.userId] as const, () => {
  revision++;
  clearTimeout(timer);
  cancelling.value = '';
  wallet.value = null;
  error.value = '';
  if (props.visible) void load();
}, { immediate: true, flush: 'sync' });
onUnmounted(() => { revision++; clearTimeout(timer); });
</script>

<template>
  <view class="account-subpage" :style="accountPageStyle(layout)">
    <view class="account-subpage-nav" :style="accountHeaderStyle(layout)">
      <button class="account-subpage-back" hover-class="club-pressed" aria-label="返回我的钱包" @tap="back">
        <UniIcons type="arrow-left" :size="22" color="#e9ebf1"/>
      </button>
      <view class="account-subpage-title" role="heading" aria-level="1">{{title}}</view>
    </view>
    <scroll-view scroll-y class="account-subpage-scroll" :show-scrollbar="false">
      <view class="account-subpage-body">
        <view v-if="error" class="account-subpage-feedback account-subpage-error" role="alert">
          {{error}}<button class="secondary small" hover-class="club-pressed" @tap="load">重新加载</button>
        </view>
        <view v-if="loading" class="account-subpage-feedback" role="status">正在加载{{title}}…</view>
        <template v-else-if="wallet">
          <view v-if="kind==='withdrawals'" class="account-subpage-group records">
            <view v-if="!wallet.withdrawals.length" class="account-subpage-feedback" role="status">暂无提现记录</view>
            <view v-for="w in wallet.withdrawals" :key="w.id" class="record">
              <view class="record-head"><text>{{miniCashAmount(w.amount)}}</text><text class="badge">{{withdrawalStatusLabel(w)}}</text></view>
              <view class="account-subpage-note"><text v-if="w.payoutChannel==='wechat'">微信零钱 · </text>{{time(w.createdAt)}}</view>
              <view v-if="w.payoutChannel==='wechat'&&w.paidAmount&&w.paidAmount<w.amount" class="account-subpage-note">已到账 {{miniCashAmount(w.paidAmount)}}</view>
              <view v-if="w.reviewNote" class="account-subpage-note">审核说明：{{w.reviewNote}}</view>
              <view v-if="w.paymentNote" class="account-subpage-note">付款说明：{{w.paymentNote}}</view>
              <view v-if="w.paymentReference" class="account-subpage-note">付款流水：{{w.paymentReference}}</view>
              <button v-if="httpMode&&w.status==='pending'" class="secondary cancel-button" :disabled="!!cancelling" hover-class="club-pressed" @tap="cancel(w.id)">撤销申请</button>
            </view>
          </view>
          <view v-else class="account-subpage-group records">
            <view v-if="!wallet.entries.length" class="account-subpage-feedback" role="status">暂无收支明细</view>
            <view v-for="e in wallet.entries" :key="e.id" class="record">
              <view class="record-head">
                <text>{{entryLabels[e.kind] || e.kind}}</text>
                <text>{{e.amount<0?'−':''}}{{miniCashAmount(Math.abs(e.amount))}}</text>
              </view>
              <view class="account-subpage-note">{{time(e.createdAt)}}<text v-if="e.kind==='virtual_release'"> · 转入人民币收益</text><text v-else-if="e.fundMode==='simulation'"> · 模拟</text><text v-else-if="e.fundMode==='virtual_pending'"> · 待渠道对账</text></view>
            </view>
          </view>
        </template>
      </view>
    </scroll-view>
  </view>
</template>
<style lang="scss">@import '../styles/mobile.scss';</style>
<style scoped lang="scss">
@use "../styles/account-layout";
.account-subpage-back { flex-basis:44px;min-height:44px; }
.account-subpage-feedback > button { min-height:44px; }
.records { padding:0 16px; }
.record { padding:14px 0; }
.record+.record { border-top:1px solid var(--club-border); }
.record-head { display:flex;justify-content:space-between;align-items:center;gap:8px;margin-bottom:5px;font-size:15px;font-weight:600; }
.record-head .badge { padding:3px 8px;color:var(--club-purple);background:var(--club-purple-bg);border-radius:6px;font-size:12px; }
.cancel-button { min-height:44px;margin:8px 0 0 auto;padding:4px 12px;font-size:13px; }
.cancel-button[disabled] { color:var(--club-secondary);background:var(--club-raised);opacity:1; }
</style>
