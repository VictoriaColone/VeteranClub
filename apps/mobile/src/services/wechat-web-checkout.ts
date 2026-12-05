import qrcode from 'qrcode-generator';
import type { PaymentAttempt } from '@stellar/core';
import { readClubFlow } from './club-flow';

export type WebPaymentChannel = 'wechat' | 'wechat_h5' | 'wechat_native';

export function orderContinuationUrl(orderId: string, siteOrigin: string): string {
  const flow = readClubFlow({kind: 'pay', id: orderId});
  if (!flow) throw new Error('订单链接无效，请从订单页重新进入。');
  const url = new URL('/', siteOrigin);
  if (!['http:', 'https:'].includes(url.protocol) || url.username || url.password) {
    throw new Error('无法生成本站订单链接。');
  }
  url.hash = '/pages/flow/index?' + new URLSearchParams({kind: flow.kind, id: orderId});
  return url.href;
}

export function orderContinuationImage(orderId: string, siteOrigin: string): string {
  return qrImage(orderContinuationUrl(orderId, siteOrigin));
}

export function webPaymentChannel(userAgent: string, maxTouchPoints: number): WebPaymentChannel {
  // iPadOS can request a desktop site and identify itself as a Mac.
  const mobile = /android|iphone|ipad|ipod|mobile|harmonyos/i.test(userAgent)
    || (/Macintosh/i.test(userAgent) && maxTouchPoints > 1);
  if (!mobile) return 'wechat_native';
  return /\bMicroMessenger\//i.test(userAgent) ? 'wechat' : 'wechat_h5';
}

export function unresolvedPayment(attempts: PaymentAttempt[]): PaymentAttempt | null {
  return attempts.find(item => ['paid', 'duplicate_paid', 'late_paid'].includes(item.status))
    ?? attempts.find(item => ['creating', 'pending', 'unknown'].includes(item.status)) ?? null;
}

export function webActionDeadline(attempt: PaymentAttempt) {
  if (attempt.channel === 'wechat' || attempt.status !== 'pending') return null;
  const expiresAt = attempt.clientParams?.expiresAt;
  return typeof expiresAt === 'number' && Number.isSafeInteger(expiresAt) ? expiresAt : 0;
}

export function h5PaymentUrl(value: unknown, siteOrigin: string) {
  if (typeof value === 'string') {
    try {
      const url = new URL(value);
      const callbacks = url.searchParams.getAll('redirect_url');
      const callback = callbacks.length === 1 ? new URL(callbacks[0]) : null;
      if (url.origin === 'https://wx.tenpay.com' && !url.username && !url.password
        && callback && callback.origin === siteOrigin && !callback.username && !callback.password) return url.href;
    } catch { /* The checkout only follows a merchant-issued WeChat payment link. */ }
  }
  throw new Error('微信支付链接无效，请返回订单查询支付状态。');
}

export function nativePaymentImage(value: unknown) {
  // WeChat may change the link path or its parameters. Encode the original bytes.
  if (typeof value !== 'string' || value.length > 512 || !/^weixin:\/\/wxpay(?=\/|\?|$)/i.test(value)
    || /[\s\u0000-\u001f\u007f]/.test(value)) {
    throw new Error('微信付款码无效，请返回订单查询支付状态。');
  }
  return qrImage(value);
}

function qrImage(value: string) {
  const qr = qrcode(0, 'M');
  qr.addData(value, 'Byte');
  qr.make();
  return qr.createDataURL(6, 24);
}
