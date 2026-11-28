type AuthTokens = {accessToken: string; jwtToken: string};
type SdkResult = {code?: number | string; spToken?: unknown};
type SdkCallbacks = {
  timeout: number;
  success: (result: SdkResult) => void;
  error: (result?: SdkResult) => void;
};

interface H5PhoneSdk {
  checkLoginAvailable(options: AuthTokens & SdkCallbacks): void;
  getLoginToken(options: SdkCallbacks & {
    authPageOption: {navText: string; btnText: string; isDialog: boolean; manualClose: boolean};
    watch: (status: number | string) => void;
  }): void;
  closeLoginPage(): void;
}

const successCode = '600000';
const timeoutCode = '600015';
const timeoutMessage = '本机号码认证超时，请重试或使用短信登录';
const unavailableMessage = '当前无法使用本机号码登录，请开启移动数据或使用短信登录';
let requesting = false;

function sdkError(result?: SdkResult) {
  return new Error(String(result?.code) === timeoutCode ? timeoutMessage : unavailableMessage);
}

export function invokeH5PhoneAuthorization(sdk: H5PhoneSdk, auth: AuthTokens, authorizationTimeoutMs = 120_000): Promise<string> {
  return new Promise((resolve, reject) => {
    let settled = false;
    let pageRequested = false;
    let deadline = setTimeout(() => finish(new Error(timeoutMessage)), 12_000);

    function finish(result: string | Error) {
      if (settled) return;
      settled = true;
      clearTimeout(deadline);
      if (pageRequested) {
        try { sdk.closeLoginPage(); } catch { /* Keep the result if the SDK already removed its dialog. */ }
      }
      if (typeof result === 'string') resolve(result);
      else reject(result);
    }

    try {
      sdk.checkLoginAvailable({
        ...auth,
        timeout: 10,
        success(result) {
          if (settled || pageRequested) return;
          if (String(result?.code) !== successCode) {
            finish(sdkError(result));
            return;
          }
          pageRequested = true;
          clearTimeout(deadline);
          deadline = setTimeout(() => finish(new Error(timeoutMessage)), authorizationTimeoutMs);
          try {
            sdk.getLoginToken({
              timeout: 6,
              authPageOption: {navText: '本机号码登录', btnText: '登录', isDialog: true, manualClose: true},
              success(result) {
                const token = result?.spToken;
                finish(String(result?.code) === successCode && typeof token === 'string' && token.trim()
                  ? token : sdkError(result));
              },
              error: result => finish(sdkError(result)),
              watch(status) {
                if (String(status) === '2') {
                  const cancelled = new Error('已取消号码认证');
                  cancelled.name = 'AbortError';
                  finish(cancelled);
                }
              },
            });
          } catch { finish(new Error(unavailableMessage)); }
        },
        error(result) { if (!pageRequested) finish(sdkError(result)); },
      });
    } catch { finish(new Error(unavailableMessage)); }
  });
}

export async function requestH5PhoneToken(getAuth: () => Promise<AuthTokens>): Promise<string> {
  // #ifdef H5
  if (typeof window !== 'undefined' && typeof document !== 'undefined') {
    if (requesting) throw new Error('本机号码认证正在进行');
    requesting = true;
    try {
      const {sdk, auth} = await prepare(getAuth);
      return await invokeH5PhoneAuthorization(sdk, auth);
    } finally { requesting = false; }
  }
  // #endif
  throw new Error(unavailableMessage);
}

// #ifdef H5
function prepare(getAuth: () => Promise<AuthTokens>): Promise<{sdk: H5PhoneSdk; auth: AuthTokens}> {
  return new Promise((resolve, reject) => {
    let expired = false;
    const deadline = setTimeout(() => {
      expired = true;
      reject(new Error(timeoutMessage));
    }, 20_000);
    void (async () => {
      try {
        const module: {
          PhoneNumberServer?: typeof import('aliyun_numberauthsdk_web').PhoneNumberServer;
          default?: typeof import('aliyun_numberauthsdk_web');
        } = await import('aliyun_numberauthsdk_web');
        if (expired) return;
        const PhoneNumberServer = module.PhoneNumberServer ?? module.default?.PhoneNumberServer;
        if (!PhoneNumberServer) throw new Error();
        // The published declarations omit the runtime closeLoginPage method.
        const sdk = new PhoneNumberServer() as InstanceType<typeof PhoneNumberServer> & H5PhoneSdk;
        if (typeof sdk.closeLoginPage !== 'function') throw new Error();
        sdk.setLoggerEnable(false);
        const auth = await getAuth();
        if (typeof auth?.accessToken !== 'string' || !auth.accessToken.trim()
          || typeof auth.jwtToken !== 'string' || !auth.jwtToken.trim()) throw new Error();
        resolve({sdk, auth: {accessToken: auth.accessToken, jwtToken: auth.jwtToken}});
      } catch { reject(new Error(unavailableMessage)); }
      finally { clearTimeout(deadline); }
    })();
  });
}
// #endif
