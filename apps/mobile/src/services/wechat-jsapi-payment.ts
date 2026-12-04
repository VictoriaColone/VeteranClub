import type { Order } from '@stellar/core';

export interface WechatPayBridge {
  invoke(method: 'getBrandWCPayRequest', params: Record<string, string>, callback: (result?: { err_msg?: string }) => void): void;
}

export function waitForWechatPayBridge(
  readBridge: () => WechatPayBridge | undefined,
  events: EventTarget,
  signal: AbortSignal,
  timeoutMs = 8_000,
): Promise<WechatPayBridge> {
  return new Promise((resolve, reject) => {
    if (signal.aborted) return reject(signal.reason);

    const cleanup = () => {
      clearTimeout(timer);
      events.removeEventListener('WeixinJSBridgeReady', ready);
      signal.removeEventListener('abort', abort);
    };
    const ready = () => {
      const bridge = readBridge();
      if (typeof bridge?.invoke !== 'function') return;
      cleanup();
      resolve(bridge);
    };
    const abort = () => {
      cleanup();
      reject(signal.reason);
    };
    const timer = setTimeout(() => {
      cleanup();
      reject(new Error('微信支付环境尚未就绪，请稍后重试。'));
    }, timeoutMs);
    events.addEventListener('WeixinJSBridgeReady', ready);
    signal.addEventListener('abort', abort, { once: true });
    ready();
  });
}

export type WechatPayResult = 'submitted' | 'cancelled' | 'uncertain';

export function invokeWechatPay(
  bridge: WechatPayBridge,
  params: Record<string, unknown>,
  signal: AbortSignal,
  timeoutMs = 120_000,
): Promise<WechatPayResult> {
  const { appId, timeStamp, nonceStr, package: prepay, signType, paySign } = params;
  if (typeof appId !== 'string' || !appId || typeof timeStamp !== 'string' || !/^\d+$/.test(timeStamp)
    || typeof nonceStr !== 'string' || !nonceStr || typeof prepay !== 'string' || !/^prepay_id=\S+$/.test(prepay)
    || signType !== 'RSA' || typeof paySign !== 'string' || !paySign) {
    return Promise.reject(new Error('微信支付参数无效，请稍后查询订单。'));
  }

  return new Promise((resolve, reject) => {
    if (signal.aborted) return reject(signal.reason);

    const cleanup = () => {
      clearTimeout(timer);
      signal.removeEventListener('abort', abort);
    };
    const finish = (result: WechatPayResult) => {
      cleanup();
      resolve(result);
    };
    const abort = () => {
      cleanup();
      reject(signal.reason);
    };
    const timer = setTimeout(() => finish('uncertain'), timeoutMs);
    signal.addEventListener('abort', abort, { once: true });

    try {
      bridge.invoke('getBrandWCPayRequest', { appId, timeStamp, nonceStr, package: prepay, signType, paySign }, result => {
        if (result?.err_msg === 'get_brand_wcpay_request:ok') finish('submitted');
        else if (result?.err_msg === 'get_brand_wcpay_request:cancel') finish('cancelled');
        else finish('uncertain');
      });
    } catch {
      finish('uncertain');
    }
  });
}

export function wechatOrderPaymentMessage(order: Pick<Order, 'status' | 'paidAt' | 'refundStatus'>): string {
  if (order.status === 'cancelled') return order.refundStatus === 'refunded' ? '订单已退款。' : '订单已关闭。';
  if (order.status === 'unpaid') return '';
  return order.paidAt ? '服务端已确认收款。' : '暂未查询到已确认的收款。';
}
