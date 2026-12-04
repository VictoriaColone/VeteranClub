import assert from 'node:assert/strict';
import test from 'node:test';
import { invokeWechatPay, waitForWechatPayBridge, wechatOrderPaymentMessage, type WechatPayBridge } from '../apps/mobile/src/services/wechat-jsapi-payment';

class BridgeEvents extends EventTarget {
  registrations = 0;

  override addEventListener(...args: Parameters<EventTarget['addEventListener']>) {
    super.addEventListener(...args);
    this.registrations++;
  }

  override removeEventListener(...args: Parameters<EventTarget['removeEventListener']>) {
    super.removeEventListener(...args);
    this.registrations--;
  }
}

const params = { appId: 'test-app', timeStamp: '12345', nonceStr: 'nonce', package: 'prepay_id=prepay', signType: 'RSA', paySign: 'test-signature' };

test('JSAPI 等待微信 Bridge 就绪，已有 Bridge 时直接使用', async () => {
  const events = new BridgeEvents();
  const signal = new AbortController().signal;
  const bridge: WechatPayBridge = { invoke: () => {} };
  let available: WechatPayBridge | undefined;
  const pending = waitForWechatPayBridge(() => available, events, signal);
  events.dispatchEvent(new Event('WeixinJSBridgeReady'));
  assert.equal(events.registrations, 1);
  available = bridge;
  events.dispatchEvent(new Event('WeixinJSBridgeReady'));
  assert.equal(await pending, bridge);
  assert.equal(events.registrations, 0);
  assert.equal(await waitForWechatPayBridge(() => bridge, events, signal), bridge);
  assert.equal(events.registrations, 0);
});

test('Bridge 超时或离开页面都会释放就绪监听', async () => {
  const events = new BridgeEvents();
  const abort = new AbortController();
  await assert.rejects(waitForWechatPayBridge(() => undefined, events, abort.signal, 5), /尚未就绪/);
  assert.equal(events.registrations, 0);
  const pending = waitForWechatPayBridge(() => undefined, events, abort.signal);
  abort.abort();
  await assert.rejects(pending, { name: 'AbortError' });
  assert.equal(events.registrations, 0);
});

test('JSAPI 只发送签名字段，正常回调仅表示已提交', async () => {
  const signal = new AbortController().signal;
  const attempt = (err_msg?: string) => invokeWechatPay({
    invoke(method, signed, callback) {
      assert.equal(method, 'getBrandWCPayRequest');
      assert.deepEqual(signed, params);
      callback({ err_msg });
    },
  }, { ...params, unexpected: 'ignored' }, signal);
  assert.equal(await attempt('get_brand_wcpay_request:ok'), 'submitted');
  assert.equal(await attempt('get_brand_wcpay_request:cancel'), 'cancelled');
  assert.equal(await attempt('get_brand_wcpay_request:fail'), 'uncertain');
  assert.equal(await attempt(), 'uncertain');
  await assert.rejects(invokeWechatPay({ invoke: () => assert.fail('无效参数不应调起支付') }, { ...params, package: 'prepay_id=' }, signal), /支付参数无效/);
});

test('JSAPI 无回调时进入待确认，页面离开后忽略迟到回调', async () => {
  const abort = new AbortController();
  let callback: Parameters<WechatPayBridge['invoke']>[2] | undefined;
  const bridge: WechatPayBridge = { invoke: (_method, _params, handle) => { callback = handle; } };
  assert.equal(await invokeWechatPay(bridge, params, abort.signal, 5), 'uncertain');
  const pending = invokeWechatPay(bridge, params, abort.signal);
  abort.abort();
  callback?.({ err_msg: 'get_brand_wcpay_request:ok' });
  await assert.rejects(pending, { name: 'AbortError' });
});

test('订单付款确认必须有服务端收款时间，关闭和全额退款优先显示', () => {
  assert.equal(wechatOrderPaymentMessage({ status: 'unpaid', refundStatus: 'none' }), '');
  assert.equal(wechatOrderPaymentMessage({ status: 'waiting', refundStatus: 'none' }), '暂未查询到已确认的收款。');
  assert.equal(wechatOrderPaymentMessage({ status: 'waiting', paidAt: 100, refundStatus: 'none' }), '服务端已确认收款。');
  assert.equal(wechatOrderPaymentMessage({ status: 'cancelled', refundStatus: 'none' }), '订单已关闭。');
  assert.equal(wechatOrderPaymentMessage({ status: 'cancelled', paidAt: 100, refundStatus: 'refunded' }), '订单已退款。');
});
