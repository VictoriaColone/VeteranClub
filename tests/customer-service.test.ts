import test from 'node:test';
import assert from 'node:assert/strict';
import { ClubApi, createMockTransport, MemoryStorage } from '../packages/core/src';
import {
  MINI_PROGRAM_NAME,
  customerServiceQrUrl,
  resolveH5CustomerServiceRedirect,
  validMiniProgramUrlLink,
} from '../apps/mobile/src/services/customer-service';
import { readClubFlow } from '../apps/mobile/src/services/club-flow';
import { decodedBase64Bytes, scaledPayeeQrSize } from '../apps/admin/src/payee-qr';

const WECHAT_UA =
  'Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X) AppleWebKit/605.1.15 Mobile/15E148 MicroMessenger/8.0.50';
const MOBILE_SAFARI_UA =
  'Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X) AppleWebKit/605.1.15 Version/17.4 Mobile/15E148 Safari/604.1';
const DESKTOP_CHROME_UA =
  'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36';

test('小程序与 H5 联系客服路由至小程序客服承接页并拦截非官方域名', async () => {
  const api = new ClubApi(createMockTransport(new MemoryStorage(), 0));
  const info = await api.wechatCustomerService();
  assert.equal(info.name, '君茂竞技');
  assert.equal(info.qrCodeAvailable, false);

  assert.deepEqual(readClubFlow({ kind: 'help' }), { kind: 'help' });
  assert.deepEqual(readClubFlow({ scene: 'help' }), { kind: 'help' });

  const validMini = 'https://wxaurl.cn/jmHelp01';
  assert.equal(validMiniProgramUrlLink(validMini), true);
  assert.equal(validMiniProgramUrlLink('https://evil.example.com/jmHelp01'), false);

  const released = { name: MINI_PROGRAM_NAME, miniUrlLink: validMini, qrCodeAvailable: true };
  assert.equal(resolveH5CustomerServiceRedirect(released, WECHAT_UA), validMini);
  assert.equal(resolveH5CustomerServiceRedirect(released, MOBILE_SAFARI_UA), validMini);
  assert.equal(resolveH5CustomerServiceRedirect(released, DESKTOP_CHROME_UA), null);
  assert.equal(
    resolveH5CustomerServiceRedirect({ name: MINI_PROGRAM_NAME, miniUrlLink: 'https://evil.example.com/x', qrCodeAvailable: false }, WECHAT_UA),
    null,
  );

  assert.equal(customerServiceQrUrl('/api'), '/api/v1/auth/wechat/customer-service/qrcode');
  assert.equal(
    customerServiceQrUrl('https://www.veteranclub.icu/api'),
    'https://www.veteranclub.icu/api/v1/auth/wechat/customer-service/qrcode',
  );
});

test('管理后台仅允许为已入驻打手配置微信收款二维码，且保持收款码长宽比不裁切', async () => {
  assert.deepEqual(scaledPayeeQrSize(720, 1080), { width: 373, height: 560 });
  assert.deepEqual(scaledPayeeQrSize(320, 420), { width: 320, height: 420 });
  assert.equal(decodedBase64Bytes('data:image/jpeg;base64,AAAA'), 3);

  const api = new ClubApi(createMockTransport(new MemoryStorage(), 0));
  await api.login('admin');

  // u-boss (林序) has no approved player qualifications; isPlayer must be false and QR upload rejected.
  const bossDetails = await api.memberDetails('u-boss');
  assert.equal(bossDetails.isPlayer, false);
  const sampleQr = 'data:image/jpeg;base64,' + 'A'.repeat(64);
  await assert.rejects(() => api.saveMemberWechatPayeeQr('u-boss', sampleQr), /已入驻的打手成员/);

  // u-player (岚) is an approved qualified player; admin can configure and remove their payee QR.
  const playerBefore = await api.memberDetails('u-player');
  assert.equal(playerBefore.isPlayer, true);
  assert.equal(playerBefore.wechatPayeeQr, null);

  const saved = await api.saveMemberWechatPayeeQr('u-player', sampleQr);
  assert.equal(saved.wechatPayeeQr, sampleQr);
  const playerAfter = await api.memberDetails('u-player');
  assert.equal(playerAfter.wechatPayeeQr, sampleQr);

  const cleared = await api.saveMemberWechatPayeeQr('u-player', '');
  assert.equal(cleared.wechatPayeeQr, null);
});

test('提现接口在银行卡默认方式下保持原载荷，提现到微信显式携带 wechat_qr 渠道', async () => {
  const bodies: unknown[] = [];
  const api = new ClubApi(async (_method, _path, body) => {
    bodies.push(body);
    return {} as never;
  });
  await api.withdraw(5000, 'Pass1234', 'req_bank_0001');
  await api.withdraw(5000, 'Pass1234', 'req_wx_00001', 'wechat_qr');
  assert.deepEqual(bodies, [
    { amount: 5000, password: 'Pass1234' },
    { amount: 5000, password: 'Pass1234', channel: 'wechat_qr' },
  ]);
});
