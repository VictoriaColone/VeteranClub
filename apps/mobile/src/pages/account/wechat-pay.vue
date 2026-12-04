<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue';
import { onHide, onLoad, onResize, onShow } from '@dcloudio/uni-app';
import UniIcons from '@club-ui/uni-icons/uni-icons.vue';
import { ApiError, CLUB_NAME, money, type Order } from '@stellar/core';
import { api, httpMode, useIdentity } from '../../store';
import { accountHeaderStyle, accountPageStyle, getPlatformLayout, isWeixinMiniProgram } from '../../services/platform';
import { currentWechatLoginChannel, openWechatOAuth } from '../../services/wechat-login';
import { invokeWechatPay, waitForWechatPayBridge, wechatOrderPaymentMessage, type WechatPayBridge } from '../../services/wechat-jsapi-payment';

const identity = useIdentity();
const layout = ref(getPlatformLayout());
const order = ref<Order | null>(null);
const enabled = ref(false);
const busy = ref(false);
const checking = ref(false);
const wechat = ref(false);
const feedback = ref('');
const queryError = ref('');
const loginRequired = '请先返回首页登录，再发起支付。';
const awaitingPayment = '正在等待服务端确认支付结果…';
const paymentUncertain = '支付结果尚未确认，请稍后查询，勿重复付款。';
const pageStyle = computed(() => accountPageStyle(layout.value));
const headerStyle = computed(() => accountHeaderStyle(layout.value));
const canPay = computed(() => !busy.value && !checking.value && enabled.value && wechat.value && order.value?.status === 'unpaid');
const message = computed(() => {
  if (isWeixinMiniProgram) return '小程序微信支付尚未开通，当前不会扣款。';
  const paymentMessage = order.value && wechatOrderPaymentMessage(order.value);
  if (paymentMessage) return paymentMessage;
  if (queryError.value) return queryError.value;
  if (feedback.value) return feedback.value;
  if (!order.value || checking.value) return '正在检查支付状态…';
  if (!enabled.value) return '微信支付尚未开通，当前不会收款。订单超时后自动关闭。';
  if (!wechat.value) return '请在微信中打开用户端后付款。';
  return `收款方为${CLUB_NAME}所属经营主体，付款金额以当前订单为准。`;
});

let orderId = '';
let page: AbortController | undefined;
let timer: ReturnType<typeof setTimeout> | undefined;
let suspended = false;

function stop() {
  page?.abort();
  page = undefined;
  clearTimeout(timer);
  busy.value = false;
  checking.value = false;
}

function back() {
  stop();
  uni.navigateBack({ fail: () => uni.reLaunch({ url: '/pages/index/index' }) });
}

function errorMessage(error: unknown, fallback: string) {
  if (error instanceof ApiError && error.code === 401) {
    identity.clear();
    return loginRequired;
  }
  return error instanceof Error ? error.message : fallback;
}

async function load() {
  // #ifdef H5
  const signal = page?.signal;
  if (!signal || checking.value) return;
  if (!orderId) {
    queryError.value = '订单信息无效，请从订单页重新进入。';
    return;
  }
  checking.value = true;
  try {
    if (httpMode && !identity.session) await identity.restore();
    if (signal.aborted) return;
    const owner = identity.session?.userId;
    if (!owner) throw new Error(loginRequired);
    const value = await api.order(orderId);
    if (signal.aborted) return;
    if (value.bossId !== owner) throw new Error('仅下单账号可以查询订单付款。');
    order.value = value;
    if (httpMode && value.status === 'unpaid') {
      const channels = await api.paymentChannels();
      if (signal.aborted) return;
      enabled.value = channels.some(channel => channel.channel === 'wechat' && channel.enabled);
    }
    queryError.value = '';
  } catch (error) {
    if (signal.aborted) return;
    enabled.value = false;
    queryError.value = errorMessage(error, '支付状态查询失败，请稍后重试。');
  } finally {
    if (!signal.aborted) checking.value = false;
  }
  // #endif
}

function waitForAttempt(signal: AbortSignal) {
  return new Promise<void>(resolve => {
    const finish = () => {
      clearTimeout(pause);
      signal.removeEventListener('abort', finish);
      resolve();
    };
    const pause = setTimeout(finish, 1_000);
    signal.addEventListener('abort', finish, { once: true });
  });
}

async function pay() {
  // #ifdef H5
  const signal = page?.signal;
  if (!signal || !canPay.value || !order.value || order.value.bossId !== identity.session?.userId) return;
  busy.value = true;
  feedback.value = '正在准备微信支付…';
  try {
    const authorization = await api.authorizeWechat(orderId);
    if (signal.aborted) return;
    if (!authorization.authorized) {
      feedback.value = '';
      openWechatOAuth(authorization.url || '');
      return;
    }

    const bridge = await waitForWechatPayBridge(
      () => (window as Window & { WeixinJSBridge?: WechatPayBridge }).WeixinJSBridge,
      document,
      signal,
    );
    if (signal.aborted) return;
    const attempts = await api.paymentAttempts(orderId);
    if (signal.aborted) return;
    if (attempts.some(attempt => attempt.status === 'paid')) {
      feedback.value = awaitingPayment;
      await load();
      return;
    }
    let attempt = attempts.find(item => ['creating', 'pending', 'unknown'].includes(item.status));
    if (attempt && attempt.channel !== 'wechat') throw new Error(paymentUncertain);
    if (!attempt) attempt = await api.createPayment(orderId, 'wechat');
    for (let i = 0; i < 20 && attempt.status === 'creating' && !signal.aborted; i++) {
      await waitForAttempt(signal);
      if (signal.aborted) return;
      attempt = await api.payment(attempt.id);
    }
    if (signal.aborted) return;
    if (attempt.status === 'paid') {
      feedback.value = awaitingPayment;
    } else {
      if (attempt.status !== 'pending' || !attempt.clientParams) throw new Error(paymentUncertain);
      feedback.value = awaitingPayment;
      const result = await invokeWechatPay(bridge, attempt.clientParams, signal);
      if (signal.aborted) return;
      if (result === 'cancelled') feedback.value = '已取消支付，可稍后继续。';
      if (result === 'uncertain') feedback.value = paymentUncertain;
    }
    await load();
  } catch (error) {
    if (!signal.aborted) feedback.value = errorMessage(error, '微信支付暂不可用，请稍后重试。');
  } finally {
    if (!signal.aborted) busy.value = false;
  }
  // #endif
}

function schedule(signal: AbortSignal) {
  if (signal.aborted) return;
  timer = setTimeout(async () => {
    if (!signal.aborted && orderId && identity.session && (!order.value || order.value.status === 'unpaid')) {
      if (!busy.value) await load();
      schedule(signal);
    }
  }, 5_000);
}

function start() {
  stop();
  page = new AbortController();
  const { signal } = page;
  void load().then(() => schedule(signal));
}

function suspendPage() {
  suspended = !!page;
  stop();
}

function resumePage(event: PageTransitionEvent) {
  if (event.persisted && suspended) start();
  suspended = false;
}

onLoad(options => {
  const requestedOrder = options?.orderId;
  if (typeof requestedOrder === 'string' && /^[A-Za-z0-9_-]{1,80}$/.test(requestedOrder)) orderId = requestedOrder;
  if (options?.wechatPayAuth === 'expired') feedback.value = '微信支付授权已过期，请重新点击微信支付。';
  if (options?.wechatPayAuth === 'failed') feedback.value = '微信支付授权未完成，请重新点击微信支付。';
});
onShow(() => {
  layout.value = getPlatformLayout();
  // #ifdef H5
  wechat.value = currentWechatLoginChannel(false) === 'h5';
  if (!page) start();
  // #endif
});
onResize(() => { layout.value = getPlatformLayout(); });
onHide(stop);
onMounted(() => {
  // #ifdef H5
  window.addEventListener('pagehide', suspendPage);
  window.addEventListener('pageshow', resumePage);
  // #endif
});
onUnmounted(() => {
  stop();
  // #ifdef H5
  window.removeEventListener('pagehide', suspendPage);
  window.removeEventListener('pageshow', resumePage);
  // #endif
});
watch(() => identity.session?.userId, (owner, previous) => {
  if (!previous) return;
  const visible = !!page;
  stop();
  order.value = null;
  enabled.value = false;
  queryError.value = '';
  feedback.value = owner ? '' : loginRequired;
  if (visible && owner) start();
}, { flush: 'sync' });
</script>
<template>
  <view class="account-subpage" :style="pageStyle">
    <view class="account-subpage-nav" :style="headerStyle">
      <button hover-class="club-pressed" class="account-subpage-back" aria-label="返回订单" @tap="back">
        <UniIcons type="arrow-left" :size="22" color="#e9ebf1"/>
      </button>
      <view class="account-subpage-title">订单支付</view>
    </view>
    <scroll-view scroll-y class="account-subpage-scroll" :show-scrollbar="false">
      <view class="account-subpage-body">
        <view class="account-subpage-group payment-summary">
          <view v-if="order&&!isWeixinMiniProgram" class="payment-amount">
            <text class="account-subpage-note">{{order.gameName}} · 订单金额</text>
            <view class="payment-total">¥{{money(order.amount)}}</view>
          </view>
          <view class="account-subpage-feedback" role="status">{{message}}</view>
        </view>
        <view class="account-subpage-action payment-actions" v-if="!isWeixinMiniProgram">
          <button hover-class="club-pressed" v-if="order?.status==='unpaid'" class="primary full" :disabled="!canPay" @tap="pay">{{busy?'请稍候…':'微信支付'}}</button>
          <button hover-class="club-pressed" class="secondary full" :disabled="busy||checking" @tap="load">查询支付结果</button>
        </view>
      </view>
    </scroll-view>
  </view>
</template>
<style lang="scss">@import '../../styles/mobile.scss';</style>
<style scoped lang="scss">
@use "../../styles/account-layout";

.payment-amount { padding: 24px 16px 0; text-align: center; }
.payment-total { margin-top: 6px; color: var(--club-primary); font-size: 36px; font-weight: 700; }
.payment-actions { display: flex; flex-direction: column; gap: 10px; }
.payment-actions .full { margin-top: 0; }
</style>
