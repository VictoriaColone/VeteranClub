import assert from 'node:assert/strict';
import test from 'node:test';
import type { PaymentAttempt } from '../packages/core/src/types';
import { h5PaymentUrl, nativePaymentImage, orderContinuationUrl, unresolvedPayment, webActionDeadline, webPaymentChannel } from '../apps/mobile/src/services/wechat-web-checkout';

const origin = 'https://www.veteranclub.icu';
const endpoint = 'https://wx.tenpay.com/cgi-bin/mmpayweb-bin/checkmweb?prepay_id=test';
const back = encodeURIComponent(origin + '/#/pages/account/wechat-pay?orderId=test-order');

test('复制到微信的普通订单链接只携带原订单编号，丢弃当前页面的查询参数和授权状态', () => {
  assert.equal(orderContinuationUrl('o_123-A', origin + '/?code=fixture&state=old#/elsewhere'),
    origin + '/#/pages/flow/index?kind=pay&id=o_123-A');
  for (const id of ['', '../orders', 'a&payer=other', 'a'.repeat(81)]) {
    assert.throws(() => orderContinuationUrl(id, origin));
  }
  assert.throws(() => orderContinuationUrl('valid', 'https://user@www.veteranclub.icu'));
});

test('使用付款设备识别 JSAPI、H5 和 Native，兼容 iPad 桌面 UA', () => {
  assert.equal(webPaymentChannel('iPhone Mobile/15 MicroMessenger/8', 5), 'wechat');
  assert.equal(webPaymentChannel('Android 12 Mobile Safari', 4), 'wechat_h5');
  assert.equal(webPaymentChannel('Macintosh Intel Mac OS X Safari', 5), 'wechat_h5');
  assert.equal(webPaymentChannel('Macintosh Intel Mac OS X Safari', 0), 'wechat_native');
  assert.equal(webPaymentChannel('Windows NT 10.0 MicroMessenger/4', 10), 'wechat_native');
});

test('H5 只跳转微信官方收银台并校验唯一同源返回地址', () => {
  const link = endpoint + '&redirect_url=' + back;
  assert.equal(h5PaymentUrl(link, origin), link);
  for (const value of [link.replace('wx.tenpay.com', 'wx.tenpay.com.example'), link.replace('https:', 'http:'),
    link.replace('//wx.', '//user@wx.'), link + '&redirect_url=' + back, endpoint, endpoint + '&redirect_url=https://example.com']) {
    assert.throws(() => h5PaymentUrl(value, origin), /支付链接无效/);
  }
});

test('Native 只在本地把微信付款链接编码为付款码', () => {
  for (const value of ['weixin://wxpay/bizpayurl?pr=fixture', 'weixin://wxpay/bizpayurl/up?pr=fixture&groupid=00', 'weixin://wxpay/future-form/fixture']) {
    assert.match(nativePaymentImage(value), /^data:image\/gif;base64,R0lG/);
  }
  for (const value of ['', 'https://example.com', 'weixin://other/bizpayurl?pr=fixture', 'weixin://wxpay.example.com/path', 'weixin://wxpay@evil.example/other', null]) {
    assert.throws(() => nativePaymentImage(value), /付款码无效/);
  }
});

test('付款记录跨设备复用，确认付款优先，缺失期限的网页链接立即过期', () => {
  const row = (status: string): PaymentAttempt => ({ id: status, orderId: 'test', channel: 'wechat_native', amount: 10, currency: 'CNY', status });
  assert.equal(unresolvedPayment([row('closed')]), null);
  assert.equal(unresolvedPayment([row('closed'), row('unknown')])?.status, 'unknown');
  assert.equal(unresolvedPayment([row('pending'), row('paid')])?.status, 'paid');
  assert.equal(webActionDeadline(row('creating')), null);
  assert.equal(webActionDeadline(row('pending')), 0);
  assert.equal(webActionDeadline({ ...row('pending'), clientParams: {expiresAt: 100} }), 100);
  assert.equal(webActionDeadline({ ...row('pending'), channel: 'wechat' }), null);
});
