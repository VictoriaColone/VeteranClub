<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue';
import { onHide, onLoad, onResize, onShow } from '@dcloudio/uni-app';
import UniIcons from '@club-ui/uni-icons/uni-icons.vue';
import { ApiError, CLUB_NAME, money, requestKey, statusLabels, type Order, type PaymentAttempt } from '@stellar/core';
import { api, httpMode, useIdentity } from '../../store';
import { accountHeaderStyle, accountPageStyle, getPlatformLayout, isWeixinMiniProgram } from '../../services/platform';
import { openWechatOAuth } from '../../services/wechat-login';
import { invokeWechatPay, waitForWechatPayBridge, wechatOrderPaymentMessage, type WechatPayBridge } from '../../services/wechat-jsapi-payment';
import { unresolvedPayment } from '../../services/payment-attempt';

// #ifdef MP-WEIXIN
import WechatVirtualPaymentSandbox from '../../components/WechatVirtualPaymentSandbox.vue';
import { miniCashAmount, miniOrderAmount } from '../../services/mobile-amounts';
import { requestWechatLoginCode } from '../../services/wechat-login';
import { invokeWechatCoinRecharge, productionWechatPayment, readWechatCoinCheckout, type WechatCoinCheckout } from '../../services/wechat-virtual-payment';
// #endif
// #ifdef H5
import { h5PaymentUrl, nativePaymentImage, orderContinuationImage, orderContinuationUrl, webActionDeadline, webPaymentChannel } from '../../services/wechat-web-checkout';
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
const mayClose = computed(() => enabled.value && activeAttempt.value?.status === 'pending'
  && ['wechat', 'wechat_h5', 'wechat_native'].includes(activeAttempt.value.channel) && (differentChannel.value || expired.value));
const feedback = ref('');
const queryError = ref('');
const loginRequired = '请登录下单时使用的账号，继续查看这笔订单。';
const awaitingPayment = '正在等待服务端确认支付结果…';
const paymentUncertain = '支付结果尚未确认，请稍后查询，勿重复付款。';
const pageStyle = computed(() => accountPageStyle(layout.value));
const headerStyle = computed(() => accountHeaderStyle(layout.value));
const canPay = computed(() => !busy.value && !checking.value && enabled.value && order.value?.status === 'unpaid'
  && !differentChannel.value && !expired.value && (!activeAttempt.value || activeAttempt.value.status === 'pending'));
// #ifdef MP-WEIXIN
const nativeMiniPayment = productionWechatPayment();
const coinReceipt = ref<Pick<PaymentAttempt, 'id' | 'orderId'> | null>(null);
const miniReceiptAmount = computed(() => {
  const booking = order.value;
  if (!booking) return '';
  if (booking.paymentId) {
    const receipt = coinReceipt.value;
    return receipt?.orderId === booking.id && receipt.id === booking.paymentId
      ? miniOrderAmount(booking.amount) : miniCashAmount(booking.amount);
  }
  const attempt = activeAttempt.value?.orderId === booking.id ? activeAttempt.value : null;
  if (attempt?.channel === 'wechat_virtual' || (!attempt && booking.status === 'unpaid' && !booking.paidAt)) {
    return miniOrderAmount(booking.amount);
  }
  return miniCashAmount(booking.amount);
});
const miniChannel = computed(() => channels.value?.find(item => item.channel === 'wechat_virtual'));
const miniBound = ref<boolean | null>(null);
const coinCheckout = ref<(WechatCoinCheckout & { attemptId: string }) | null>(null);
const refundCoins = ref<number | null>(null);
const rechargeTicket = ref<PaymentAttempt | null>(null);
const miniNativeOpen = ref(false);
const exactCoinAmount = computed(() => !!order.value && Number.isSafeInteger(order.value.amount) && order.value.amount > 0 && order.value.amount % 100 === 0);
const miniCanUseCoins = computed(() => miniChannel.value?.enabled === true && miniBound.value === true && exactCoinAmount.value
  && !queryError.value && order.value?.status === 'unpaid' && order.value.bossId === identity.session?.userId);
const miniCanPrepare = computed(() => miniCanUseCoins.value
  && (!activeAttempt.value || (activeAttempt.value.channel === 'wechat_virtual' && activeAttempt.value.status === 'pending')));
const miniCanRetryDebit = computed(() => miniCanUseCoins.value && activeAttempt.value?.channel === 'wechat_virtual'
  && activeAttempt.value.status === 'unknown' && activeAttempt.value.virtualAction === 'debit_pending');
const miniNeedsBinding = computed(() => miniChannel.value?.enabled === true && miniBound.value === false
  && !activeAttempt.value && !queryError.value && order.value?.status === 'unpaid' && order.value.bossId === identity.session?.userId);
const miniActionsDisabled = computed(() => busy.value || checking.value || miniNativeOpen.value);
const coinBalance = computed(() => coinCheckout.value && coinCheckout.value.kind !== 'debit_pending' ? coinCheckout.value : null);
const miniCanRecharge = computed(() => miniCanPrepare.value && !!nativeMiniPayment && !!rechargeTicket.value
  && coinCheckout.value?.kind === 'recharge');
// #endif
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
  if (!order.value || queryError.value) return '订单状态';
  // #ifdef MP-WEIXIN
  if (order.value.refundStatus === 'processing') return '退款进度';
  // #endif
  if (order.value.status !== 'unpaid') return '支付结果';
  if (isWeixinMiniProgram) return '金币支付';
  if (activeAttempt.value && (differentChannel.value || expired.value || activeAttempt.value.status !== 'pending')) return '付款进度';
  if (offerWechat.value) return '在微信内继续付款';
  if (offerDesktop.value) return '在电脑上继续付款';
  if (!enabled.value) return '支付状态';
  return channel.value === 'wechat_native' ? '微信扫码支付' : '微信支付方式';
});
const message = computed(() => {
  const paymentMessage = order.value && wechatOrderPaymentMessage(order.value);
  // #ifdef MP-WEIXIN
  if (isWeixinMiniProgram) {
    if (queryError.value) return queryError.value;
    if (!order.value) return feedback.value || '正在读取订单状态…';
    if (order.value.refundStatus === 'processing') return feedback.value || (refundCoins.value
      ? '退款已审核。请确认将金币退回当前小程序账户。' : '退款处理中，请稍后查询。');
    if (paymentMessage) return paymentMessage;
    if (feedback.value) return feedback.value;
    const attempt = activeAttempt.value;
    if (attempt && ['paid', 'late_paid', 'duplicate_paid'].includes(attempt.status)) return awaitingPayment;
    if (attempt?.virtualAction === 'debit_review') return '金币扣减结果待平台核对，请保留订单号。';
    if (attempt?.status === 'unknown') return paymentUncertain;
    if (attempt?.status === 'creating') return '正在获取微信付款信息…';
    if (attempt && attempt.channel !== 'wechat_virtual') return '这笔订单已有付款记录，请先查询结果。';
    if (checking.value && !channels.value) return '正在检查支付状态…';
    if (!miniChannel.value?.enabled) return '小程序微信支付尚未开通。';
    if (!exactCoinAmount.value) return '金币支付仅支持整元订单，这笔订单无法使用金币支付。';
    if (miniNeedsBinding.value) return '付款前请先绑定当前小程序使用的微信。';
    switch (coinCheckout.value?.kind) {
      case 'debit': return '余额充足。确认后将从小程序账户扣除应付金币。';
      case 'debit_pending': return '正在核对金币扣减结果，请勿重复付款。';
      case 'recharge': {
        if (!nativeMiniPayment) return '当前微信版本无法充值金币，请更新微信后重试。';
        const checkout = coinCheckout.value;
        return checkout.rechargeCoins === checkout.shortageCoins
          ? '余额不足。充值到账后，请再确认金币支付。'
          : `当前还差 ${checkout.shortageCoins} 金币，原充值申请为 ${checkout.rechargeCoins} 金币。请核对后确认。`;
      }
      case 'recharge_pending': return '充值结果正在确认，请先查询到账情况。';
      default: return '1 元兑换 1 金币。先查询余额，再确认付款。';
    }
  }
  // #endif
  if (paymentMessage) return paymentMessage;
  if (queryError.value) return queryError.value;
  if (!order.value) return feedback.value || '正在检查支付状态…';
  const attempt = activeAttempt.value;
  if (attempt && ['paid', 'late_paid', 'duplicate_paid'].includes(attempt.status)) return awaitingPayment;
  if (attempt?.status === 'unknown') return paymentUncertain;
  if (attempt?.status === 'creating') return '正在获取微信付款信息…';
  if (attempt?.channel === 'wechat_virtual') return '这笔订单已有小程序付款记录，请先查询支付结果。';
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
// #ifdef MP-WEIXIN
let miniVisible = false;
let miniRevision = 0;
let miniRequestKey = '';
let miniDisposed = false;
let miniActionRevision = 0;
let checkAfterRecharge = false;
// #endif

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
  // #ifdef MP-WEIXIN
  miniVisible = false;
  miniRevision++;
  miniBound.value = null;
  rechargeTicket.value = null;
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
  // #ifdef MP-WEIXIN
  if (!busy.value) feedback.value = '';
  await loadMiniOrder();
  scheduleMiniRefresh();
  void checkMiniAfterRecharge();
  // #endif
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

// #ifdef MP-WEIXIN
async function loadMiniOrder() {
  if (!miniVisible || checking.value || busy.value) return;
  if (!orderId) {
    queryError.value = '订单信息无效，请从订单页重新进入。';
    return;
  }
  const revision = ++miniRevision;
  const current = () => miniVisible && revision === miniRevision;
  checking.value = true;
  queryError.value = '';
  try {
    if (httpMode && !identity.session) await identity.restore();
    if (!current()) return;
    const owner = identity.session?.userId;
    if (!owner) {
      feedback.value = loginRequired;
      return;
    }
    const value = await api.order(orderId);
    if (!current() || owner !== identity.session?.userId) return;
    if (value.id !== orderId || value.bossId !== owner) {
      order.value = null;
      throw new Error('仅下单账号可以查询订单付款。');
    }
    order.value = value;
    refundCoins.value = null;
    if (httpMode && value.status === 'unpaid') {
      const [availableChannels, attempts] = await Promise.all([api.paymentChannels(), api.paymentAttempts(orderId)]);
      if (!current() || identity.session?.userId !== owner) return;
      channels.value = availableChannels;
      const attempt = unresolvedPayment(attempts.filter(item => item.orderId === value.id));
      showMiniAttempt(attempt);
      if (miniChannel.value?.enabled) {
        const bindings = await api.wechatBindings();
        if (current() && identity.session?.userId === owner) miniBound.value = bindings.miniProgram;
      } else miniBound.value = null;
    } else {
      showMiniAttempt(null);
      miniBound.value = null;
      if (httpMode && value.refundStatus === 'processing' && value.paymentId) {
        const paid = await api.payment(value.paymentId);
        if (!current() || identity.session?.userId !== owner) return;
        if (paid.orderId === value.id && paid.id === value.paymentId && paid.status === 'paid' && paid.channel === 'wechat_virtual') {
          showMiniAttempt(paid);
          const coins = paid.virtualRefundCoins;
          if (typeof coins === 'number' && Number.isSafeInteger(coins) && coins > 0 && coins * 100 === value.refundAmount) {
            refundCoins.value = coins;
          }
        }
      }
    }
  } catch (error) {
    if (!current()) return;
    showMiniAttempt(null);
    channels.value = null;
    miniBound.value = null;
    refundCoins.value = null;
    if (error instanceof ApiError && [401, 403, 404].includes(error.code)) order.value = null;
    queryError.value = errorMessage(error, '订单状态查询失败，请稍后重试。');
  } finally {
    if (current()) checking.value = false;
  }
}

function showMiniAttempt(attempt: PaymentAttempt | null) {
  if (attempt?.channel === 'wechat_virtual' && attempt.orderId === order.value?.id) {
    coinReceipt.value = { id: attempt.id, orderId: attempt.orderId };
  }
  activeAttempt.value = attempt && { ...attempt, clientParams: undefined };
  if (attempt?.status !== 'pending' || coinCheckout.value?.attemptId !== attempt.id) coinCheckout.value = null;
  if (attempt?.status !== 'pending' || rechargeTicket.value?.id !== attempt.id) rechargeTicket.value = null;
}

type MiniContext = { booking: Order; current: () => boolean; sameOrder: () => boolean };

async function runMiniAction(label: string, perform: (context: MiniContext) => Promise<void>) {
  const booking = order.value;
  if (!booking || booking.bossId !== identity.session?.userId || miniActionsDisabled.value || !miniVisible) return;
  const revision = miniRevision;
  const action = ++miniActionRevision;
  const sameOrder = () => !miniDisposed && action === miniActionRevision
    && identity.session?.userId === booking.bossId && orderId === booking.id;
  const current = () => sameOrder() && miniVisible && revision === miniRevision;
  busy.value = true;
  feedback.value = label;
  try {
    await perform({ booking, current, sameOrder });
  } catch (error) {
    if (!current()) return;
    feedback.value = errorMessage(error, '金币操作暂不可用，请稍后查询。');
  } finally {
    if (current()) {
      busy.value = false;
      await loadMiniOrder();
      scheduleMiniRefresh();
    }
  }
}

async function inspectMiniCoins() {
  if (!miniCanPrepare.value) return;
  await runMiniAction('正在查询金币余额…', async ({ booking, current }) => {
    const previous = activeAttempt.value;
    rechargeTicket.value = null;
    coinCheckout.value = null;
    const code = await requestWechatLoginCode();
    if (!current()) return;
    miniRequestKey ||= requestKey();
    const attempt = await api.createWechatVirtualPayment(booking.id, code, miniRequestKey);
    if (!current()) return;
    miniRequestKey = '';
    if (previous && previous.id !== attempt.id) throw new Error('付款记录已更新，请先查询支付结果。');
    showMiniAttempt(attempt);
    feedback.value = '';
    if (attempt.status !== 'pending') return;
    const checkout = readWechatCoinCheckout(attempt, booking);
    coinCheckout.value = { ...checkout, attemptId: attempt.id };
    if (checkout.kind === 'recharge') rechargeTicket.value = attempt;
  });
}

async function rechargeMiniCoins() {
  const ticket = rechargeTicket.value;
  if (!miniCanRecharge.value || !ticket || !nativeMiniPayment) return;
  await runMiniAction('正在打开微信充值…', async ({ booking, current, sameOrder }) => {
    if (!current()) return;
    rechargeTicket.value = null;
    miniNativeOpen.value = true;
    try {
      const result = await invokeWechatCoinRecharge(ticket, booking, nativeMiniPayment);
      if (!sameOrder()) return;
      feedback.value = result === 'cancelled' ? '已取消充值。' : '充值结果正在确认，请稍候。';
      checkAfterRecharge = true;
    } finally {
      if (sameOrder()) miniNativeOpen.value = false;
    }
  });
  await checkMiniAfterRecharge();
}

async function checkMiniAfterRecharge() {
  if (!checkAfterRecharge || !miniVisible || miniActionsDisabled.value || !miniCanPrepare.value) return;
  checkAfterRecharge = false;
  await inspectMiniCoins();
}

function confirmMiniCoins(title: string, content: string) {
  return new Promise<boolean>(resolve => uni.showModal({ title, content,
    success: value => resolve(value.confirm), fail: () => resolve(false) }));
}

async function debitMiniCoins() {
  const attemptId = activeAttempt.value?.id;
  const checkout = coinCheckout.value;
  const retry = miniCanRetryDebit.value;
  if (!attemptId || (!retry && (!miniCanPrepare.value || checkout?.kind !== 'debit' || checkout.attemptId !== attemptId))) return;
  await runMiniAction('正在核对金币付款…', async ({ booking, current }) => {
    const amount = booking.amount / 100;
    const detail = retry ? `沿用原单号继续付款。若此前未扣币，将扣除 ${amount} 金币。` : `为本订单支付 ${amount} 金币。`;
    if (!await confirmMiniCoins('确认金币支付', detail)) {
      if (current()) feedback.value = '';
      return;
    }
    if (!current()) return;
    const code = await requestWechatLoginCode();
    if (!current()) return;
    const attempt = await api.debitWechatCoins(attemptId, code);
    if (!current()) return;
    if (attempt.id !== attemptId || attempt.orderId !== booking.id) throw new Error('付款记录已更新，请重新查询。');
    showMiniAttempt(attempt);
    if (attempt.status === 'pending') {
      const status = readWechatCoinCheckout(attempt, booking);
      coinCheckout.value = { ...status, attemptId: attempt.id };
    }
    feedback.value = attempt.status === 'paid' ? awaitingPayment : '';
  });
}

async function refundMiniCoins() {
  const coins = refundCoins.value;
  const paymentId = order.value?.paymentId;
  if (!coins || !paymentId || order.value?.refundStatus !== 'processing') return;
  await runMiniAction('正在核对金币退款…', async ({ booking, current }) => {
    if (!await confirmMiniCoins('确认退回金币', `将审核通过的 ${coins} 金币退回当前小程序账户。`)) {
      if (current()) feedback.value = '';
      return;
    }
    if (!current()) return;
    const code = await requestWechatLoginCode();
    if (!current()) return;
    const attempt = await api.refundWechatCoins(paymentId, code);
    if (!current()) return;
    if (attempt.id !== paymentId || attempt.orderId !== booking.id) throw new Error('退款记录已更新，请重新查询。');
    feedback.value = '退款结果待确认，请稍后查询。';
  });
}

function scheduleMiniRefresh() {
  clearTimeout(timer);
  const pending = order.value?.refundStatus === 'processing' || (order.value?.status === 'unpaid' && !!activeAttempt.value);
  if (!miniVisible || !identity.session || !pending) return;
  timer = setTimeout(async () => {
    await loadMiniOrder();
    scheduleMiniRefresh();
    void checkMiniAfterRecharge();
  }, 5_000);
}

function bindMiniPaymentAccount() {
  if (!miniNeedsBinding.value || busy.value || checking.value) return;
  uni.navigateTo({ url: '/pages/account/security?mode=bind-wechat' });
}
// #endif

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
  // #ifdef MP-WEIXIN
  miniVisible = true;
  void load();
  // #endif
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
  // #ifdef MP-WEIXIN
  miniDisposed = true;
  // #endif
  stop();
  // #ifdef H5
  window.removeEventListener('pagehide', suspendPage);
  window.removeEventListener('pageshow', resumePage);
  document.removeEventListener('visibilitychange', onVisibilityChange);
  // #endif
});
watch(() => identity.session?.userId, (owner, previous) => {
  if (!previous) return;
  // #ifdef MP-WEIXIN
  miniRevision++;
  miniActionRevision++;
  coinReceipt.value = null;
  clearAction();
  clearTimeout(timer);
  channels.value = null;
  miniBound.value = null;
  coinCheckout.value = null;
  refundCoins.value = null;
  rechargeTicket.value = null;
  miniNativeOpen.value = false;
  checkAfterRecharge = false;
  miniRequestKey = '';
  busy.value = false;
  checking.value = false;
  order.value = null;
  queryError.value = '';
  feedback.value = owner ? '' : loginRequired;
  if (miniVisible && owner) void load();
  // #endif
  // #ifdef H5
  const visible = !!page;
  stop();
  order.value = null;
  queryError.value = '';
  feedback.value = owner ? '' : loginRequired;
  if (visible && owner) start();
  // #endif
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
      <view class="checkout-body" :class="{'has-summary': order}">
        <view v-if="order" class="receipt">
          <view class="receipt-top">
            <text class="receipt-label">订单金额</text>
            <text class="receipt-status">{{statusLabels[order.status]}}</text>
          </view>
          <!-- #ifdef MP-WEIXIN -->
          <view class="payment-total">{{miniReceiptAmount}}</view>
          <!-- #endif -->
          <!-- #ifdef H5 -->
          <view class="payment-total"><text class="currency">¥</text>{{money(order.amount)}}</view>
          <!-- #endif -->
          <view class="receipt-details">
            <view class="receipt-name">{{order.productTitle || order.gameName}}</view>
            <view v-if="order.productTitle && order.gameName && order.productTitle !== order.gameName" class="receipt-game">{{order.gameName}}</view>
            <view class="order-ref"><text class="order-ref-label">订单号</text><text class="order-ref-value" selectable user-select>{{order.id}}</text></view>
          </view>
        </view>
        <view class="payment-panel">
          <view class="payment-heading" role="heading" aria-level="2">{{sectionTitle}}</view>
          <!-- #ifdef H5 -->
          <img v-if="qrImage && order?.status==='unpaid'" class="payment-qr" :src="qrImage" alt="本订单的微信付款码"/>
          <!-- #endif -->
          <view class="payment-note" :class="{'notice-error':queryError && message !== loginRequired}" role="status" aria-live="polite">{{message}}</view>
          <!-- #ifdef MP-WEIXIN -->
          <view v-if="coinBalance && !queryError" class="coin-balance">
            <view><text>本单应付</text><text>{{coinBalance.requiredCoins}} 金币</text></view>
            <view><text>当前余额</text><text>{{coinBalance.balanceCoins}} 金币</text></view>
          </view>
          <!-- #endif -->
          <view class="payment-actions">
            <button v-if="message===loginRequired" hover-class="club-pressed" class="primary full" role="button" tabindex="0" @tap="loginForOrder">登录后返回订单</button>
            <!-- #ifdef MP-WEIXIN -->
            <button v-if="miniNeedsBinding" hover-class="club-pressed" class="primary full" role="button" :disabled="miniActionsDisabled" @tap="bindMiniPaymentAccount">去绑定微信</button>
            <button v-else-if="refundCoins && !queryError" hover-class="club-pressed" class="primary full" role="button" :disabled="miniActionsDisabled" @tap="refundMiniCoins">退回 {{refundCoins}} 金币</button>
            <button v-else-if="miniCanRetryDebit" hover-class="club-pressed" class="secondary full" role="button" :disabled="miniActionsDisabled" @tap="debitMiniCoins">继续确认付款</button>
            <template v-else-if="miniCanPrepare">
              <button v-if="miniCanRecharge && coinCheckout?.kind==='recharge'" hover-class="club-pressed" class="primary full" role="button" :disabled="miniActionsDisabled" @tap="rechargeMiniCoins">充值 {{coinCheckout.rechargeCoins}} 金币</button>
              <button v-else-if="coinCheckout?.kind==='debit'" hover-class="club-pressed" class="primary full" role="button" :disabled="miniActionsDisabled" @tap="debitMiniCoins">支付 {{coinCheckout.requiredCoins}} 金币</button>
              <button v-else hover-class="club-pressed" class="primary full" role="button" :disabled="miniActionsDisabled" @tap="inspectMiniCoins">{{coinCheckout?'查询充值结果':'查询金币余额'}}</button>
            </template>
            <!-- #endif -->
            <!-- #ifdef H5 -->
            <button v-else-if="order?.status==='unpaid' && mayClose" hover-class="club-pressed" class="secondary full" role="button" tabindex="0" :disabled="busy||checking" :aria-disabled="busy||checking" @tap="closeOriginal">{{differentChannel?'关闭原付款并更换方式':'关闭已过期的付款'}}</button>
            <button v-else-if="order?.status==='unpaid' && enabled && !qrImage && !differentChannel && !expired && (!activeAttempt || activeAttempt.status === 'pending')" hover-class="club-pressed" class="primary full" role="button" tabindex="0" :disabled="!canPay" :aria-disabled="!canPay" @tap="pay">{{busy?'请稍候…':payLabel}}</button>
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
            <!-- #ifdef MP-WEIXIN -->
            <button v-if="message !== loginRequired && orderId" hover-class="club-pressed" class="refresh-payment" role="button" :disabled="miniActionsDisabled" @tap="load">{{checking?'正在查询…':'查询订单状态'}}</button>
            <!-- #endif -->
            <!-- #ifdef H5 -->
            <button v-if="message !== loginRequired && orderId" hover-class="club-pressed" class="refresh-payment" role="button" tabindex="0" :disabled="busy||checking" :aria-disabled="busy||checking" @tap="load">查询支付结果</button>
            <!-- #endif -->
          </view>
        </view>
        <!-- #ifdef MP-WEIXIN -->
        <WechatVirtualPaymentSandbox v-if="httpMode && miniChannel?.enabled!==true && order && order.bossId===identity.session?.userId"
          :key="order.id" :order-id="order.id" :owner-id="order.bossId" :can-start="order.status==='unpaid' && !queryError"/>
        <!-- #endif -->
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
.order-ref-label { flex-shrink: 0; }
.order-ref-value { overflow-wrap: anywhere; text-align: right; user-select: text; }
.payment-panel { background: var(--club-surface); }
.payment-heading { font-size: 19px; }
.payment-note, .desktop-option { margin-top: 8px; font-size: 14px; line-height: 1.7; overflow-wrap: anywhere; }
.notice-error { color: var(--club-danger); }
.coin-balance { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; margin-top: 16px; }
.coin-balance > view { display: grid; gap: 4px; padding: 12px; border: 1px solid var(--club-border); border-radius: var(--club-radius-sm); }
.coin-balance text:first-child { color: var(--club-secondary); font-size: 13px; }
.coin-balance text:last-child { color: var(--club-text); font-size: 18px; font-weight: 650; overflow-wrap: anywhere; }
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
.payment-actions button { width: 100%; min-height: 48px; margin: 0; padding: 10px 14px; font-size: 15px; line-height: 1.5; cursor: pointer; }
.payment-actions button[disabled] { cursor: default; }
.refresh-payment { background: transparent; color: var(--club-secondary); font-weight: 550; }
.payment-actions .primary[disabled],
.payment-actions .secondary[disabled] { background: var(--club-raised); color: var(--club-secondary); opacity: 1; }
.payment-actions .refresh-payment[disabled] { background: transparent; color: var(--club-secondary); opacity: 1; }
.copy-feedback { color: var(--club-primary); font-size: 14px; line-height: 1.6; }
.manual-link { display: block; padding: 8px 0; color: var(--club-text); font-size: 14px; overflow-wrap: anywhere; user-select: all; }
.order-code { padding: 4px 12px 12px; border-radius: var(--club-radius-sm); background: var(--club-bg); text-align: center; }
.desktop-option { margin-top: 2px; padding-top: 14px; border-top: 1px solid var(--club-border); }
@media (min-width: 680px) {
  .checkout-body { max-width: 440px; margin: 0 auto; padding-top: 44px; }
  .checkout-body.has-summary { max-width: none; grid-template-columns: minmax(240px,.88fr) minmax(0,1.12fr); align-items: start; gap: 20px; }
}
</style>
