import test from 'node:test';
import assert from 'node:assert/strict';
import { ClubApi } from '../packages/core/src/api';
import {
  OFFICIAL_ACCOUNT_ID,
  OFFICIAL_ACCOUNT_NAME,
  customerServiceQrUrl,
  openOfficialAccountInMiniProgram,
  resolveH5CustomerServiceRedirect,
  validMiniProgramUrlLink,
  validOfficialAccountProfileUrl,
} from '../apps/mobile/src/services/customer-service';

const WECHAT_UA =
  'Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X) AppleWebKit/605.1.15 Mobile/15E148 MicroMessenger/8.0.50';
const MOBILE_SAFARI_UA =
  'Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X) AppleWebKit/605.1.15 Version/17.4 Mobile/15E148 Safari/604.1';
const DESKTOP_CHROME_UA =
  'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36';

test('未登录状态也可获取君茂竞技微信服务号客服信息', async () => {
  const api = new ClubApi();
  const info = await api.wechatCustomerService();
  assert.equal(info.name, '君茂竞技');
  assert.equal(info.originalId, 'gh_6f722840e5c5');
  assert.equal(info.qrCodeAvailable, false);
});

test('H5 联系客服按运行环境选择微信服务号直跳链接并拦截非官方域名', () => {
  const validProfile =
    'https://mp.weixin.qq.com/mp/profile_ext?action=home&__biz=MzAxMjM0NTY3OA==#wechat_redirect';
  const validMini = 'https://wxaurl.cn/jmHelp01';

  assert.equal(validOfficialAccountProfileUrl(validProfile), true);
  assert.equal(validOfficialAccountProfileUrl('https://evil.example.com/mp/profile_ext?action=home&__biz=MzAxMjM0NTY3OA==#wechat_redirect'), false);
  assert.equal(validMiniProgramUrlLink(validMini), true);
  assert.equal(validMiniProgramUrlLink('https://evil.example.com/jmHelp01'), false);

  const fullInfo = {
    name: OFFICIAL_ACCOUNT_NAME,
    originalId: OFFICIAL_ACCOUNT_ID,
    profileUrl: validProfile,
    miniUrlLink: validMini,
    qrCodeAvailable: true,
  };
  assert.equal(resolveH5CustomerServiceRedirect(fullInfo, WECHAT_UA), validProfile);
  assert.equal(
    resolveH5CustomerServiceRedirect({ ...fullInfo, profileUrl: undefined }, WECHAT_UA),
    validMini,
  );
  assert.equal(resolveH5CustomerServiceRedirect(fullInfo, MOBILE_SAFARI_UA), validMini);
  assert.equal(resolveH5CustomerServiceRedirect(fullInfo, DESKTOP_CHROME_UA), null);
  assert.equal(
    resolveH5CustomerServiceRedirect(
      { ...fullInfo, profileUrl: 'https://evil.example.com/x', miniUrlLink: 'https://evil.example.com/y' },
      WECHAT_UA,
    ),
    null,
  );
});

test('小程序联系客服同步调用 openOfficialAccountProfile 打开 gh_6f722840e5c5 并在失败时回退', () => {
  const opened: string[] = [];
  let fallbackCount = 0;

  openOfficialAccountInMiniProgram(
    () => {
      fallbackCount++;
    },
    (options) => {
      opened.push(options.username);
    },
  );
  assert.deepEqual(opened, ['gh_6f722840e5c5']);
  assert.equal(fallbackCount, 0);

  openOfficialAccountInMiniProgram(
    () => {
      fallbackCount++;
    },
    (options) => {
      options.fail?.();
    },
  );
  assert.equal(fallbackCount, 1);

  openOfficialAccountInMiniProgram(
    () => {
      fallbackCount++;
    },
    null,
  );
  assert.equal(fallbackCount, 2);

  assert.equal(customerServiceQrUrl('/api'), '/api/v1/auth/wechat/customer-service/qrcode');
  assert.equal(
    customerServiceQrUrl('https://www.veteranclub.icu/api'),
    'https://www.veteranclub.icu/api/v1/auth/wechat/customer-service/qrcode',
  );
});
