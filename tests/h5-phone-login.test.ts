import assert from 'node:assert/strict';
import test from 'node:test';
import {invokeH5PhoneAuthorization, requestH5PhoneToken} from '../apps/mobile/src/services/h5-phone-login';

const auth = {accessToken: 'fixture-access-token', jwtToken: 'fixture-jwt-token'};
type Sdk = Parameters<typeof invokeH5PhoneAuthorization>[0];
type LoginOptions = Parameters<Sdk['getLoginToken']>[0];

test('H5 phone login only accepts the token returned by the authorized SDK page', async () => {
  let page: LoginOptions | undefined;
  let closed = 0;
  const sdk: Sdk = {
    checkLoginAvailable(options) {
      assert.equal(options.accessToken, auth.accessToken);
      assert.equal(options.jwtToken, auth.jwtToken);
      assert.equal(options.timeout, 10);
      options.success({code: '600000'});
    },
    getLoginToken(options) { page = options; },
    closeLoginPage() { closed++; },
  };
  const payment = invokeH5PhoneAuthorization(sdk, auth);
  assert.ok(page);
  assert.match(page.authPageOption.btnText, /登录/);
  assert.equal(page.authPageOption.manualClose, true);
  page.watch(9);
  page.watch(8);
  page.watch(5);
  assert.equal(closed, 0);
  page.success({code: 600000, spToken: 'fixture-provider-token'});
  assert.equal(await payment, 'fixture-provider-token');
  assert.equal(closed, 1);
});

test('H5 phone login settles cancellation once even if the SDK also sends a callback', async () => {
  let closed = 0;
  const sdk: Sdk = {
    checkLoginAvailable(options) { options.success({code: 600000}); },
    getLoginToken(options) {
      options.watch('2');
      options.success({code: 600000, spToken: 'late-provider-token'});
    },
    closeLoginPage() { closed++; },
  };
  await assert.rejects(invokeH5PhoneAuthorization(sdk, auth), {name: 'AbortError', message: '已取消号码认证'});
  assert.equal(closed, 1);
});

test('H5 phone login closes after a missing SDK callback and redacts vendor errors', async () => {
  let closed = 0;
  const sdk: Sdk = {
    checkLoginAvailable(options) { options.success({code: 600000}); },
    getLoginToken() {},
    closeLoginPage() { closed++; },
  };
  await assert.rejects(invokeH5PhoneAuthorization(sdk, auth, 1), /认证超时/);
  assert.equal(closed, 1);
  sdk.checkLoginAvailable = () => { throw new Error('fixture-access-token fixture-jwt-token'); };
  await assert.rejects(invokeH5PhoneAuthorization(sdk, auth), {
    message: '当前无法使用本机号码登录，请开启移动数据或使用短信登录',
  });
  assert.equal(closed, 1);
});

test('H5 phone login outside a browser never fetches authorization credentials', async () => {
  await assert.rejects(requestH5PhoneToken(() => {
    assert.fail('credentials were requested outside the browser');
  }), /无法使用本机号码登录/);
});
