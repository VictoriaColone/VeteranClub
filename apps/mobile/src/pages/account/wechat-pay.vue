<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue';
import { onHide, onLoad, onResize, onShow } from '@dcloudio/uni-app';
import UniIcons from '@club-ui/uni-icons/uni-icons.vue';
import { ApiError, CLUB_NAME, money, statusLabels, type Order, type PaymentAttempt } from '@stellar/core';
import { api, httpMode, useIdentity } from '../../store';
import { accountHeaderStyle, accountPageStyle, getPlatformLayout, isWeixinMiniProgram } from '../../services/platform';
import { openWechatOAuth } from '../../services/wechat-login';
import { invokeWechatPay, waitForWechatPayBridge, wechatOrderPaymentMessage, type WechatPayBridge } from '../../services/wechat-jsapi-payment';

// #ifdef H5
import { h5PaymentUrl, nativePaymentImage, orderContinuationImage, orderContinuationUrl, unresolvedPayment, webActionDeadline, webPaymentChannel } from '../../services/wechat-web-checkout';
// #endif
import type { WebPaymentChannel } from '../../services/wechat-web-checkout';

const identity = useIdentity();
const layout = ref(getPlatformLayout());
const order = ref<Order | null>(null);
const channels = ref<Awaited<ReturnType<typeof api.paymentChannels>> | null>(null);
const busy = ref(false);
const checking = ref(false);
const channel = ref<WebPaymentChannel>('wechat');
const currentChannel = computed(() => channels.value?.find(item => item.channel === channel.value));
const enabled = computed(() => currentChannel.value?.enabled === true);
const activeAttempt = ref<PaymentAttempt | null>(null);
const expired = ref(false);
const qrImage = ref('');
const differentChannel = computed(() => !!activeAttempt.value && activeAttempt.value.channel !== channel.value);
const mayClose = computed(() => enabled.value && activeAttempt.value?.status === 'pending' && (differentChannel.value || expired.value));
const feedback = ref('');
const queryError = ref('');
const loginRequired = '请登录下单时使用的账号，继续查看这笔订单。';
const awaitingPayment = '正在等待服务端确认支付结果…';
const paymentUncertain = '支付结果尚未确认，请稍后查询，勿重复付款。';
const pageStyle = computed(() => accountPageStyle(layout.value));
const headerStyle = computed(() => accountHeaderStyle(layout.value));
const canPay = computed(() => !busy.value && !checking.value && enabled.value && order.value?.status === 'unpaid'
  && !differentChannel.value && !expired.value && (!activeAttempt.value || activeAttempt.value.status === 'pending'));
const payLabel = computed(() => {
  if (channel.value === 'wechat_native') return '显示微信付款码';
  return channel.value === 'wechat_h5' ? '打开微信付款' : '微信支付';
});
const externalUnpaid = computed(() => channel.value === 'wechat_h5' && channels.value !== null && !enabled.value
  && order.value?.status === 'unpaid' && order.value.bossId === identity.session?.userId
  && !activeAttempt.value && !queryError.value);
const offerWechat = computed(() => externalUnpaid.value && channels.value?.some(item => item.channel === 'wechat' && item.enabled));
const offerDesktop = computed(() => externalUnpaid.value && channels.value?.some(item => item.channel === 'wechat_native' && item.enabled));
const orderLink = computed(() => {
  // #ifdef H5
  if (offerWechat.value && order.value) return orderContinuationUrl(order.value.id, window.location.origin);
  // #endif
  return '';
});
const showOrderCode = ref(false);
const orderCode = computed(() => {
  // #ifdef H5
  if (showOrderCode.value && orderLink.value && order.value) return orderContinuationImage(order.value.id, window.location.origin);
  // #endif
  return '';
});
const copyState = ref<'idle' | 'copied' | 'manual'>('idle');

function resetContinuation() {
  showOrderCode.value = false;
  copyState.value = 'idle';
}
watch(orderLink, resetContinuation);

async function copyOrderLink() {
  // #ifdef H5
  const link = orderLink.value;
  const signal = page?.signal;
  if (!link || !signal || signal.aborted) return;
  try {
    await navigator.clipboard.writeText(link);
    if (!signal.aborted && orderLink.value === link) copyState.value = 'copied';
  } catch {
    if (!signal.aborted && orderLink.value === link) copyState.value = 'manual';
  }
  // #endif
}

// uni-app renders H5 buttons as custom elements. Match native keyboard activation.
function activateButton(event: KeyboardEvent) {
  // #ifdef H5
  if (!page || event.defaultPrevented || event.isComposing || (event.key !== 'Enter' && event.key !== ' ')) return;
  const element = document.activeElement;
  if (!(element instanceof HTMLElement) || element !== event.target || !element.matches('.checkout uni-button[role="button"]')) return;
  event.preventDefault();
  if (!event.repeat && !element.hasAttribute('disabled')) element.click();
  // #endif
}

const sectionTitle = computed(() => {
  if (isWeixinMiniProgram) return '小程序支付';
  if (!order.value || queryError.value) return '订单状态';
  if (order.value.status !== 'unpaid') return '支付结果';
  if (activeAttempt.value && (differentChannel.value || expired.value || activeAttempt.value.status !== 'pending')) return '付款进度';
  if (offerWechat.value) return '在微信内继续付款';
  if (offerDesktop.value) return '在电脑上继续付款';
  if (!enabled.value) return '支付状态';
  return channel.value === 'wechat_native' ? '微信扫码支付' : '微信支付方式';
});
const message = computed(() => {
  if (isWeixinMiniProgram) return '小程序微信支付尚未开通，当前不会扣款。';
  const paymentMessage = order.value && wechatOrderPaymentMessage(order.value);
  if (paymentMessage) return paymentMessage;
  if (queryError.value) return queryError.value;
  if (!order.value) return feedback.value || '正在检查支付状态…';
  const attempt = activeAttempt.value;
  if (attempt && ['paid', 'late_paid', 'duplicate_paid'].includes(attempt.status)) return awaitingPayment;
  if (attempt?.status === 'unknown') return paymentUncertain;
  if (attempt?.status === 'creating') return '正在获取微信付款信息…';
  if (differentChannel.value) return enabled.value ? '这笔订单已在其他支付入口发起。若已付款，请先查询结果。'
    : '当前设备的付款渠道尚未开通，请返回原设备继续付款或查询结果。';
  if (expired.value) return enabled.value ? '付款链接已过期。若未付款，可关闭原付款后重新获取。'
    : '付款链接已过期，请先查询原付款结果。';
  if (feedback.value) return feedback.value;
  if (!channels.value && checking.value) return '正在检查支付状态…';
  if (offerWechat.value) return '将订单链接发到微信文件传输助手，在微信中打开，登录下单账号继续付款。';
  if (offerDesktop.value) return '在电脑打开君茂竞技，登录下单账号，从「我的订单」打开这笔订单，用手机微信扫一扫付款。';
  if (!enabled.value) return currentChannel.value?.message || '微信支付尚未开通，当前不会收款。';
  if (qrImage.value) return '打开手机微信「扫一扫」，扫描上方二维码付款。';
  if (channel.value === 'wechat_h5') return '付款后请返回此页查看结果。';
  if (channel.value === 'wechat_native') return '点击下方按钮获取付款码，再用手机微信扫码。';
  return `收款方为${CLUB_NAME}所属经营主体，付款金额以当前订单为准。`;
});

let orderId = '';
let page: AbortController | undefined;
let timer: ReturnType<typeof setTimeout> | undefined;
let suspended = false;
let deadlineTimer: ReturnType<typeof setTimeout> | undefined;
let renderedCode: unknown;

function clearAction() {
  clearTimeout(deadlineTimer);
  qrImage.value = '';
  renderedCode = undefined;
  expired.value = false;
  activeAttempt.value = null;
}

function showAttempt(attempt: PaymentAttempt | null) {
  // #ifdef H5
  const previousId = activeAttempt.value?.id;
  activeAttempt.value = attempt;
  if (previousId !== attempt?.id) feedback.value = '';
  clearTimeout(deadlineTimer);
  const deadline = attempt && webActionDeadline(attempt);
  expired.value = deadline !== null && deadline <= Date.now();
  if (deadline !== null && !expired.value) {
    deadlineTimer = setTimeout(() => {
      expired.value = true;
      qrImage.value = '';
      renderedCode = undefined;
      feedback.value = '';
    }, deadline - Date.now());
  }
  const code = attempt?.channel === 'wechat_native' && channel.value === 'wechat_native' && attempt.status === 'pending'
    && enabled.value && !expired.value ? attempt.clientParams?.codeUrl : undefined;
  if (code !== renderedCode) {
    qrImage.value = '';
    if (code !== undefined) qrImage.value = nativePaymentImage(code);
    renderedCode = code;
  }
  // #endif
}

function stop() {
  channels.value = null;
  resetContinuation();
  clearAction();
  // #ifdef H5
  document.removeEventListener('keydown', activateButton, true);
  // #endif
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

function loginForOrder() {
  const url = '/pages/flow/index?kind=pay&id=' + encodeURIComponent(orderId);
  uni.redirectTo({ url, fail: () => uni.reLaunch({ url }) });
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
      const [availableChannels, attempts] = await Promise.all([api.paymentChannels(), api.paymentAttempts(orderId)]);
      if (signal.aborted) return;
      channels.value = availableChannels;
      showAttempt(unresolvedPayment(attempts));
    } else clearAction();
    queryError.value = '';
  } catch (error) {
    if (signal.aborted) return;
    clearAction();
    channels.value = null;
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
    let attempt = unresolvedPayment(await api.paymentAttempts(orderId));
    if (signal.aborted) return;
    showAttempt(attempt);
    if (attempt && (attempt.channel !== channel.value || expired.value || !['pending', 'creating'].includes(attempt.status))) {
      feedback.value = '';
      await load();
      return;
    }

    let bridge: WechatPayBridge | undefined;
    if (channel.value === 'wechat') {
      const authorization = await api.authorizeWechat(orderId);
      if (signal.aborted) return;
      if (!authorization.authorized) {
        feedback.value = '';
        openWechatOAuth(authorization.url || '');
        return;
      }
      bridge = await waitForWechatPayBridge(
        () => (window as Window & { WeixinJSBridge?: WechatPayBridge }).WeixinJSBridge, document, signal);
      if (signal.aborted) return;
    }

    if (!attempt) attempt = await api.createPayment(orderId, channel.value);
    for (let i = 0; i < 20 && attempt.status === 'creating' && !signal.aborted; i++) {
      await waitForAttempt(signal);
      if (signal.aborted) return;
      attempt = await api.payment(attempt.id);
    }
    if (signal.aborted) return;
    showAttempt(attempt);
    if (attempt.status === 'pending' && attempt.channel === channel.value && !expired.value) {
      const params = attempt.clientParams || {};
      if (bridge) {
        feedback.value = awaitingPayment;
        const result = await invokeWechatPay(bridge, params, signal);
        if (signal.aborted) return;
        if (result === 'cancelled') feedback.value = '已取消支付，可稍后继续。';
        if (result === 'uncertain') feedback.value = paymentUncertain;
      } else if (channel.value === 'wechat_h5') {
        const url = h5PaymentUrl(params.h5Url, window.location.origin);
        feedback.value = '已发起微信付款，返回后请查询支付结果。';
        window.location.assign(url);
        return;
      } else {
        if (!qrImage.value) throw new Error('无法获取付款码，请稍后查询。');
        feedback.value = '';
      }
    } else feedback.value = '';
    await load();
  } catch (error) {
    if (!signal.aborted) feedback.value = errorMessage(error, '微信支付暂不可用，请稍后重试。');
  } finally {
    if (!signal.aborted) busy.value = false;
  }
  // #endif
}

async function closeOriginal() {
  const attempt = activeAttempt.value;
  const signal = page?.signal;
  if (!signal || !attempt || !mayClose.value || busy.value || checking.value || order.value?.bossId !== identity.session?.userId) return;
  busy.value = true;
  feedback.value = '正在核对原付款状态…';
  try {
    const result = await api.closePayment(attempt.id);
    if (signal.aborted) return;
    feedback.value = '';
    await load();
    if (!signal.aborted && result.status === 'closed' && !activeAttempt.value) {
      feedback.value = '原付款已关闭，可重新发起微信支付。';
    }
  } catch (error) {
    if (!signal.aborted) feedback.value = errorMessage(error, paymentUncertain);
  } finally {
    if (!signal.aborted) busy.value = false;
  }
}

function schedule(signal: AbortSignal) {
  if (signal.aborted) return;
  timer = setTimeout(async () => {
    if (!signal.aborted && orderId && identity.session && (!order.value || order.value.status === 'unpaid')) {
      if (!busy.value && !document.hidden) await load();
      schedule(signal);
    }
  }, 5_000);
}

function start() {
  stop();
  page = new AbortController();
  // #ifdef H5
  document.addEventListener('keydown', activateButton, true);
  // #endif
  const { signal } = page;
  void load().then(() => schedule(signal));
}

function suspendPage() {
  suspended = !!page;
  stop();
}

function onVisibilityChange() {
  if (!document.hidden && page && !busy.value) void load();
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
  channel.value = webPaymentChannel(navigator.userAgent, navigator.maxTouchPoints);
  if (!page) start();
  // #endif
});
onResize(() => { layout.value = getPlatformLayout(); });
onHide(stop);
onMounted(() => {
  // #ifdef H5
  window.addEventListener('pagehide', suspendPage);
  window.addEventListener('pageshow', resumePage);
  document.addEventListener('visibilitychange', onVisibilityChange);
  // #endif
});
onUnmounted(() => {
  stop();
  // #ifdef H5
  window.removeEventListener('pagehide', suspendPage);
  window.removeEventListener('pageshow', resumePage);
  document.removeEventListener('visibilitychange', onVisibilityChange);
  // #endif
});
watch(() => identity.session?.userId, (owner, previous) => {
  if (!previous) return;
  const visible = !!page;
  stop();
  order.value = null;
  queryError.value = '';
  feedback.value = owner ? '' : loginRequired;
  if (visible && owner) start();
}, { flush: 'sync' });
</script>
<template>
  <view class="account-subpage checkout" :style="pageStyle">
    <view class="account-subpage-nav" :style="headerStyle">
      <button hover-class="club-pressed" class="account-subpage-back" role="button" tabindex="0" aria-label="返回订单" @tap="back">
        <UniIcons type="arrow-left" :size="22" color="currentColor"/>
      </button>
      <view class="account-subpage-title" role="heading" aria-level="1">订单支付</view>
    </view>
    <scroll-view scroll-y class="account-subpage-scroll" :show-scrollbar="false">
      <view class="checkout-body" :class="{'has-summary': order && !isWeixinMiniProgram}">
        <view v-if="order && !isWeixinMiniProgram" class="receipt">
          <view class="receipt-top">
            <text class="receipt-label">订单金额</text>
            <text class="receipt-status">{{statusLabels[order.status]}}</text>
          </view>
          <view class="payment-total"><text class="currency">¥</text>{{money(order.amount)}}</view>
          <view class="receipt-details">
            <view class="receipt-name">{{order.productTitle || order.gameName}}</view>
            <view v-if="order.productTitle && order.gameName && order.productTitle !== order.gameName" class="receipt-game">{{order.gameName}}</view>
            <view class="order-ref"><text>订单号</text><text selectable user-select>{{order.id}}</text></view>
          </view>
        </view>
        <view class="payment-panel">
          <view class="payment-heading" role="heading" aria-level="2">{{sectionTitle}}</view>
          <!-- #ifdef H5 -->
          <img v-if="qrImage && order?.status==='unpaid'" class="payment-qr" :src="qrImage" alt="本订单的微信付款码"/>
          <!-- #endif -->
          <view class="payment-note" :class="{'notice-error':queryError && message !== loginRequired}" role="status" aria-live="polite">{{message}}</view>
          <view v-if="!isWeixinMiniProgram" class="payment-actions">
            <button v-if="message===loginRequired" hover-class="club-pressed" class="primary full" role="button" tabindex="0" @tap="loginForOrder">登录后返回订单</button>
            <button v-else-if="order?.status==='unpaid' && mayClose" hover-class="club-pressed" class="secondary full" role="button" tabindex="0" :disabled="busy||checking" :aria-disabled="busy||checking" @tap="closeOriginal">{{differentChannel?'关闭原付款并更换方式':'关闭已过期的付款'}}</button>
            <button v-else-if="order?.status==='unpaid' && enabled && !qrImage && !differentChannel && !expired && (!activeAttempt || activeAttempt.status === 'pending')" hover-class="club-pressed" class="primary full" role="button" tabindex="0" :disabled="!canPay" :aria-disabled="!canPay" @tap="pay">{{busy?'请稍候…':payLabel}}</button>
            <!-- #ifdef H5 -->
            <template v-if="offerWechat">
              <button hover-class="club-pressed" class="primary full" role="button" tabindex="0" @tap="copyOrderLink">复制订单链接</button>
              <view v-if="copyState==='copied'" class="copy-feedback" role="status">链接已复制，可粘贴到微信。</view>
              <view v-if="copyState==='manual'" class="manual-copy">
                <view class="copy-feedback" role="status">请长按下方地址，选择「复制链接」。</view>
                <a class="manual-link" :href="orderLink">{{orderLink}}</a>
              </view>
              <button hover-class="club-pressed" class="secondary full" role="button" tabindex="0" :aria-expanded="showOrderCode" aria-controls="continuation-qr" @tap="showOrderCode=!showOrderCode">
                {{showOrderCode?'收起订单二维码':'用另一部手机扫码'}}
              </button>
              <view v-if="showOrderCode" id="continuation-qr" class="order-code">
                <img class="order-link-qr" :src="orderCode" alt="在微信内打开此订单的网页二维码"/>
                <view class="payment-note">用微信扫一扫打开订单，再登录下单账号付款。</view>
              </view>
              <view v-if="offerDesktop" class="desktop-option">也可在电脑登录下单账号，从「我的订单」打开付款码，用手机微信扫一扫。</view>
            </template>
            <!-- #endif -->
            <button v-if="message !== loginRequired && orderId" hover-class="club-pressed" class="refresh-payment" role="button" tabindex="0" :disabled="busy||checking" :aria-disabled="busy||checking" @tap="load">查询支付结果</button>
          </view>
        </view>
      </view>
    </scroll-view>
  </view>
</template>
<style lang="scss">@import '../../styles/mobile.scss';</style>
<style scoped lang="scss">
@use "../../styles/account-layout";

.checkout { max-width: 760px; }
.checkout .account-subpage-back { flex-basis: 48px; min-height: 48px; color: var(--club-text); }
.checkout .account-subpage-back, .checkout button { touch-action: manipulation; }
.checkout button:focus-visible, .manual-link:focus-visible { outline: 2px solid var(--club-primary); outline-offset: 2px; }
.checkout-body {
  display: grid;
  gap: 16px;
  padding: 20px 16px calc(28px + var(--club-safe-bottom, env(safe-area-inset-bottom, 0px)));
}
.receipt, .payment-panel {
  min-width: 0;
  padding: 24px;
  border: 1px solid var(--club-border);
  border-radius: var(--club-radius);
}
.receipt {
  align-self: start;
  background: linear-gradient(125deg, var(--club-green-bg), transparent 78%), var(--club-surface);
}
.receipt-top, .order-ref { display: flex; align-items: baseline; justify-content: space-between; gap: 12px; }
.receipt-label, .receipt-game, .order-ref, .payment-note, .desktop-option { color: var(--club-secondary); }
.receipt-label { font-size: 14px; }
.receipt-status {
  padding: 3px 9px;
  border: 1px solid var(--club-border);
  border-radius: 6px;
  color: var(--club-text);
  background: var(--club-surface);
  font-size: 12px;
  line-height: 1.5;
}
.payment-total {
  margin: 12px 0 22px;
  color: var(--club-text);
  font-size: clamp(36px, 8vw, 46px);
  font-weight: 700;
  line-height: 1.15;
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}
.currency { margin-right: 4px; font-size: .56em; }
.receipt-details { padding-top: 16px; border-top: 1px solid var(--club-border); }
.receipt-name, .payment-heading { color: var(--club-text); font-weight: 650; line-height: 1.5; overflow-wrap: anywhere; }
.receipt-name { font-size: 16px; }
.receipt-game, .order-ref { font-size: 13px; line-height: 1.55; }
.order-ref { margin-top: 8px; }
.order-ref > :first-child { flex-shrink: 0; }
.order-ref > :last-child { overflow-wrap: anywhere; text-align: right; user-select: text; }
.payment-panel { background: var(--club-surface); }
.payment-heading { font-size: 19px; }
.payment-note, .desktop-option { margin-top: 8px; font-size: 14px; line-height: 1.7; overflow-wrap: anywhere; }
.notice-error { color: var(--club-danger); }
.payment-qr, .order-link-qr {
  display: block;
  box-sizing: border-box;
  width: 216px;
  max-width: 100%;
  height: auto;
  aspect-ratio: 1;
  margin: 18px auto 12px;
  border: 8px solid white;
  border-radius: var(--club-radius-sm);
  background: white;
  image-rendering: pixelated;
}
.payment-actions { display: grid; gap: 10px; margin-top: 18px; }
.payment-actions:empty { display: none; }
.payment-actions button { width: 100%; min-height: 46px; margin: 0; padding: 10px 14px; font-size: 15px; line-height: 1.5; cursor: pointer; }
.payment-actions button[disabled] { cursor: default; }
.refresh-payment { background: transparent; color: var(--club-secondary); font-weight: 550; }
.copy-feedback { color: var(--club-primary); font-size: 14px; line-height: 1.6; }
.manual-link { display: block; padding: 8px 0; color: var(--club-text); font-size: 14px; overflow-wrap: anywhere; user-select: all; }
.order-code { padding: 4px 12px 12px; border-radius: var(--club-radius-sm); background: var(--club-bg); text-align: center; }
.desktop-option { margin-top: 2px; padding-top: 14px; border-top: 1px solid var(--club-border); }
@media (min-width: 680px) {
  .checkout-body { max-width: 440px; margin: 0 auto; padding-top: 44px; }
  .checkout-body.has-summary { max-width: none; grid-template-columns: minmax(240px,.88fr) minmax(0,1.12fr); align-items: start; gap: 20px; }
}
</style>
