<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { onResize, onShow, onUnload } from '@dcloudio/uni-app';
import UniIcons from '@club-ui/uni-icons/uni-icons.vue';
import { ApiError, requestKey, time, type WechatWalletRecharge } from '@stellar/core';
import { api, httpMode, useIdentity } from '../../store';
import { accountHeaderStyle, accountPageStyle, getPlatformLayout } from '../../services/platform';
import { requestWechatLoginCode } from '../../services/wechat-login';
import { invokeWechatWalletRecharge, productionWechatPayment, wechatWalletCoinCount } from '../../services/wechat-virtual-payment';

const presets = [10, 30, 50, 100];
const statusText: Record<WechatWalletRecharge['status'], string> = {
  pending: '待确认', paid: '充值成功', closed: '已关闭', review: '核对中', refunded: '已退款',
};
type RechargeDraft = { key: string; coins: number; id?: string };

const identity = useIdentity();
const owner = computed(() => identity.session?.userId);
const layout = ref(getPlatformLayout());
const pageStyle = computed(() => accountPageStyle(layout.value));
const headerStyle = computed(() => accountHeaderStyle(layout.value));
const native = productionWechatPayment();
const loading = ref(true);
const action = ref<'load' | 'balance' | 'query' | 'recharge' | null>(null);
const busy = computed(() => action.value !== null);
const refreshing = computed(() => action.value === 'balance');
const enabled = ref(false);
const bound = ref(false);
const balance = ref<number | null>(null);
const records = ref<WechatWalletRecharge[]>([]);
const input = ref('30');
const draft = ref<RechargeDraft>();
const error = ref('');
const note = ref('');
let active = true;

const coins = computed(() => /^\d{1,4}$/.test(input.value) ? Number(input.value) : 0);
const validCoins = computed(() => wechatWalletCoinCount(coins.value));
const canRecharge = computed(() => enabled.value && bound.value && !!native);
const unavailableText = computed(() => {
  if (!owner.value) return '请先登录，再查看或充值微信金币。';
  if (!enabled.value) return '钱包充值暂未开放。';
  if (!bound.value) return '绑定当前微信后，即可查看金币和充值。';
  if (!native) return '请在支持虚拟支付的微信版本中充值。';
  return '';
});

function storageKey(userId: string) {
  return 'junmao.wallet.recharge.' + userId;
}

function readDraft(userId: string): RechargeDraft | undefined {
  try {
    const saved = uni.getStorageSync(storageKey(userId)) as RechargeDraft | undefined;
    if (saved && /^req_[A-Za-z0-9_-]{4,76}$/.test(saved.key)
      && wechatWalletCoinCount(saved.coins) && (!saved.id || /^W[0-9a-f]{31}$/.test(saved.id))) return saved;
  } catch {
    // Recharges can still be recovered from the server list.
  }
}

function saveDraft(userId: string, value?: RechargeDraft) {
  draft.value = value;
  try {
    if (value) uni.setStorageSync(storageKey(userId), value);
    else uni.removeStorageSync(storageKey(userId));
  } catch {
    // The server still preserves the order and its idempotency key.
  }
}

function current(userId: string) {
  return active && owner.value === userId;
}

function message(cause: unknown, fallback: string) {
  return cause instanceof Error ? cause.message : fallback;
}

function resetView(userId?: string) {
  loading.value = true;
  draft.value = userId ? readDraft(userId) : undefined;
  input.value = String(draft.value?.coins ?? 30);
  enabled.value = false;
  bound.value = false;
  balance.value = null;
  records.value = [];
  error.value = '';
  note.value = '';
}

function rememberStatus(userId: string, result: WechatWalletRecharge) {
  records.value = [result, ...records.value.filter(row => row.id !== result.id)].slice(0, 10);
  if (draft.value?.id === result.id && ['paid', 'closed', 'refunded', 'review'].includes(result.status)) {
    saveDraft(userId);
  }
}

async function refreshBalance(userId: string) {
  const loginCode = await requestWechatLoginCode();
  if (!current(userId)) return;
  const result = await api.wechatCoinWalletBalance(loginCode);
  if (current(userId)) balance.value = result.balanceCoins;
}

async function load() {
  if (busy.value) return;
  action.value = 'load';
  error.value = '';
  try {
    if (!httpMode) return;
    const session = await identity.restore();
    if (!session || !current(session.userId)) return;
    const userId = session.userId;
    let capability;
    try {
      capability = await api.wechatCoinWalletCapability();
    } catch (cause) {
      if (cause instanceof ApiError && cause.code === 404) return;
      throw cause;
    }
    if (!current(userId)) return;
    enabled.value = capability.enabled;
    const [binding, items] = await Promise.all([api.wechatBindings(), api.wechatWalletRecharges()]);
    if (!current(userId)) return;
    bound.value = binding.miniProgram;
    records.value = items;
    const existing = draft.value?.id && items.find(row => row.id === draft.value?.id);
    if (existing && existing.status !== 'pending') saveDraft(userId);
    if (enabled.value && bound.value) await refreshBalance(userId);
  } catch (cause) {
    if (active) error.value = message(cause, '暂时无法读取金币钱包，请重试。');
  } finally {
    if (active) {
      loading.value = false;
      action.value = null;
    }
  }
}

async function refreshWalletBalance() {
  const userId = owner.value;
  if (!userId || busy.value || !enabled.value || !bound.value) return;
  action.value = 'balance';
  error.value = '';
  try {
    await refreshBalance(userId);
  } catch (cause) {
    if (current(userId)) error.value = message(cause, '余额刷新失败，请重试。');
  } finally {
    if (active) action.value = null;
  }
}

async function checkStatus(userId: string, id: string, pendingNote = '支付结果待确认，可稍后查询。') {
  const result = await api.wechatWalletRecharge(id);
  if (!current(userId)) return;
  rememberStatus(userId, result);
  note.value = result.status === 'pending' ? pendingNote : statusText[result.status];
  if (result.status === 'paid' && enabled.value && bound.value) {
    try { await refreshBalance(userId); }
    catch { if (current(userId)) note.value = '充值成功，余额稍后可刷新。'; }
  }
}

async function query(id: string) {
  const userId = owner.value;
  if (busy.value || !userId) return;
  action.value = 'query';
  error.value = '';
  note.value = '';
  try {
    await checkStatus(userId, id);
  } catch (cause) {
    if (current(userId)) error.value = message(cause, '暂时无法查询这笔充值。');
  } finally {
    if (active) action.value = null;
  }
}

function confirmRecharge(amount: number, retry: boolean) {
  return new Promise<boolean>(resolve => uni.showModal({
    title: retry ? '继续这笔充值' : '确认充值',
    content: '充值 ' + amount + ' 金币，微信支付 ' + amount + ' 元。',
    confirmText: '继续',
    success: result => resolve(result.confirm),
    fail: () => resolve(false),
  }));
}

async function recharge() {
  const userId = owner.value;
  const previous = draft.value;
  const amount = previous?.coins ?? coins.value;
  if (busy.value || !userId || !canRecharge.value || !native || !wechatWalletCoinCount(amount)) return;
  action.value = 'recharge';
  error.value = '';
  note.value = '';
  try {
    if (!await confirmRecharge(amount, !!previous) || !current(userId)) return;
    const loginCode = await requestWechatLoginCode();
    if (!current(userId)) return;
    const pending = previous ?? { key: requestKey(), coins: amount };
    saveDraft(userId, pending);
    const ticket = await api.createWechatWalletRecharge(amount, loginCode, pending.key);
    if (!current(userId)) return;
    if (ticket.coins !== amount || (pending.id && pending.id !== ticket.id)) throw new Error('充值单已变化，请查询充值记录。');
    saveDraft(userId, { ...pending, id: ticket.id });
    rememberStatus(userId, { id: ticket.id, coins: ticket.coins, status: ticket.status, createdAt: ticket.createdAt });
    if (ticket.status !== 'pending' || !ticket.clientParams) {
      await checkStatus(userId, ticket.id);
      return;
    }
    const outcome = await invokeWechatWalletRecharge(ticket, native);
    if (current(userId)) {
      await checkStatus(userId, ticket.id, outcome === 'cancelled'
        ? '已退出微信收银台。可查询结果，或继续这笔充值。' : undefined);
    }
  } catch (cause) {
    if (current(userId)) error.value = message(cause, '暂时无法确认这笔充值，请稍后查询。');
  } finally {
    if (active) action.value = null;
  }
}

function chooseOtherAmount() {
  const userId = owner.value;
  if (!userId || busy.value) return;
  saveDraft(userId);
  note.value = '';
  error.value = '';
}

function back() {
  uni.navigateBack({fail: () => uni.reLaunch({url: '/pages/index/index'})});
}

function bindWechat() {
  uni.navigateTo({url: '/pages/account/security?mode=bind-wechat'});
}

resetView(owner.value);
watch(owner, resetView);
onResize(() => { layout.value = getPlatformLayout(); });
onShow(() => { layout.value = getPlatformLayout(); void load(); });
onUnload(() => { active = false; });
</script>

<template>
  <view class="account-subpage coin-page" :style="pageStyle">
    <view class="account-subpage-nav" :style="headerStyle">
      <button class="account-subpage-back" hover-class="club-pressed" aria-label="返回钱包" @tap="back">
        <UniIcons type="arrow-left" size="22" color="#e9edf6" />
      </button>
      <view class="account-subpage-title" role="heading" aria-level="1">金币充值</view>
    </view>
    <scroll-view scroll-y class="account-subpage-scroll" :show-scrollbar="false">
      <view class="account-subpage-body coin-body">
        <view class="account-subpage-summary coin-balance">
          <view class="coin-balance-amount">
            <view class="account-subpage-note">微信金币余额</view>
            <view class="coin-value">{{ balance === null ? '—' : balance }}<text> 金币</text></view>
          </view>
          <view class="coin-balance-actions">
            <text class="coin-rate">1 元 = 1 金币</text>
            <button v-if="loading || (enabled && bound)" class="coin-link coin-refresh" hover-class="club-pressed"
              :disabled="loading || busy" :aria-busy="refreshing" @tap="refreshWalletBalance">
              {{ refreshing ? '刷新中…' : '刷新余额' }}
            </button>
          </view>
        </view>
        <view v-if="loading" class="account-subpage-feedback">正在查询金币钱包…</view>
        <view v-else-if="unavailableText" class="account-subpage-group account-subpage-feedback">
          {{ unavailableText }}
          <button v-if="enabled && owner && !bound && !error" class="primary" hover-class="club-pressed" @tap="bindWechat">去绑定微信</button>
          <button v-else-if="!owner" class="secondary" hover-class="club-pressed" @tap="back">返回</button>
        </view>
        <view v-else class="account-subpage-group coin-form">
          <view class="account-subpage-heading" role="heading" aria-level="2">充值金额</view>
          <template v-if="draft">
            <view class="coin-value">{{ draft.coins }}<text> 金币</text></view>
          </template>
          <template v-else>
            <view class="coin-presets">
              <button v-for="option in presets" :key="option" class="coin-preset" hover-class="club-pressed"
                :class="{ selected: coins === option }" :aria-pressed="coins === option"
                :disabled="action === 'recharge'" @tap="input = String(option)">
                <view class="coin-preset-label"><text class="coin-preset-value">{{ option }}</text><text>金币</text></view>
              </button>
            </view>
            <view class="coin-input">
              <input v-model="input" type="number" maxlength="4" placeholder="自定义 1–1000" aria-label="自定义充值金币" :disabled="action === 'recharge'" />
              <text>金币</text>
            </view>
          </template>
          <button class="primary full coin-submit" hover-class="club-pressed" :disabled="busy || (!draft && !validCoins)"
            :loading="action === 'recharge'" @tap="recharge">
            {{ draft ? '继续这笔充值' : '确认充值' }}
          </button>
          <button v-if="draft" class="coin-link" hover-class="club-pressed" :disabled="busy" @tap="chooseOtherAmount">开始另一笔充值</button>
        </view>
        <view v-if="error" class="account-subpage-feedback account-subpage-error" role="alert">
          {{ error }}
          <button class="secondary coin-retry" hover-class="club-pressed" :disabled="busy" @tap="load">重试</button>
        </view>
        <view v-if="note" class="account-subpage-feedback" role="status">{{ note }}</view>
        <view v-if="records.length" class="account-subpage-group coin-history">
          <view class="account-subpage-heading" role="heading" aria-level="2">最近充值</view>
          <view v-for="row in records" :key="row.id" class="account-subpage-row">
            <view>
              <view>{{ row.coins }} 金币</view>
              <view class="account-subpage-note">{{ time(row.createdAt) }}</view>
            </view>
            <view class="coin-status">
              <text>{{ statusText[row.status] }}</text>
              <button v-if="row.status === 'pending' || row.status === 'review'" class="coin-link" hover-class="club-pressed"
                :disabled="busy" :aria-label="'查询 ' + row.coins + ' 金币充值状态'" @tap="query(row.id)">查结果</button>
            </view>
          </view>
        </view>
      </view>
    </scroll-view>
  </view>
</template>

<style lang="scss">
@import '../../styles/mobile.scss';
</style>
<style scoped lang="scss">
@use "../../styles/account-layout";

.coin-body { display: grid; gap: 16px; }
.coin-body .account-subpage-group { margin: 0; }
.coin-balance { justify-content: space-between; align-items: center; gap: 8px 12px; margin-bottom: 0; }
.coin-balance-amount { min-width: 0; }
.coin-balance-actions { display: flex; flex: none; align-items: flex-end; flex-direction: column; }
.coin-refresh { align-self: flex-end; min-width: 64px; padding-right: 0; text-align: right; }
.coin-value { color: var(--club-primary); font-size: 32px; line-height: 1.3; font-weight: 700; font-variant-numeric: tabular-nums; }
.coin-balance-amount .coin-value { overflow-wrap: anywhere; }
.coin-value text, .coin-rate { font-size: 13px; font-weight: 500; }
.coin-rate { color: var(--club-secondary); line-height: 20px; }
.coin-form, .coin-history { padding: 16px; }
.coin-form { display: grid; gap: 12px; }
.coin-form .primary { margin-top: 4px; }
.coin-presets { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 8px; }
.coin-preset, .coin-input { min-height: 48px; border: 1px solid var(--club-border); border-radius: 10px; }
.coin-preset { display: flex; align-items: center; justify-content: center; margin: 0; color: inherit; font-size: 14px; }
.coin-preset::after { border: 0; }
.coin-preset-label { display: flex; align-items: baseline; justify-content: center; gap: 4px; line-height: 1.3; }
.coin-preset-value { font-size: 20px; font-weight: 700; font-variant-numeric: tabular-nums; }
.coin-preset.selected { color: var(--club-primary); border-color: var(--club-primary); background: rgba(217, 253, 136, .07); }
.coin-preset[disabled] { color: var(--club-secondary); background: transparent; opacity: 1; }
.coin-preset.selected[disabled] { color: var(--club-primary); background: rgba(217, 253, 136, .07); }
.coin-input { display: flex; align-items: center; padding: 0 12px; gap: 8px; }
.coin-input input { flex: 1 1 0; min-width: 0; min-height: 44px; }
.coin-history .account-subpage-row { margin-right: 0; margin-left: 0; }
.coin-status { display: flex; flex-direction: column; align-items: flex-end; gap: 2px; text-align: right; }
.coin-link { display: flex; align-items: center; justify-content: center; min-height: 44px; margin: 0; padding: 0 8px; color: var(--club-primary); font-size: 13px; line-height: 1.4; }
.coin-link.coin-refresh { justify-content: flex-end; padding-right: 0; }
.coin-link[disabled] { color: var(--club-secondary); background: transparent; opacity: 1; }
.coin-submit[disabled], .coin-retry[disabled] { color: var(--club-secondary); background: var(--club-raised); opacity: 1; }
.coin-link::after { border: 0; }
</style>
