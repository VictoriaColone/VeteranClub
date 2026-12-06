import type {WechatWithdrawalChallenge} from '@stellar/core';

type NativeAuthorization = (params: {
  appId: string;
  mchId: string;
  package: string;
  success: () => void;
  fail: () => void;
}) => void;

declare const wx: {
  canIUse?: (name: string) => boolean;
  getAccountInfoSync?: () => {miniProgram?: {appId?: string}};
  requestMerchantTransfer?: NativeAuthorization;
} | undefined;

export function miniWechatWithdrawalReceiver() {
  try {
    if (typeof wx === 'undefined' || !wx.canIUse?.('requestMerchantTransfer') || !wx.requestMerchantTransfer) return null;
    const appId = wx.getAccountInfoSync?.().miniProgram?.appId;
    return appId ? {appId, invoke: wx.requestMerchantTransfer.bind(wx)} : null;
  } catch {
    return null;
  }
}

export async function requestMiniWechatWithdrawalConsent(
  authorization: WechatWithdrawalChallenge,
  receiver: {appId: string; invoke: NativeAuthorization},
) {
  const {appId, mchId, packageInfo} = authorization;
  if (receiver.appId !== appId || !/^wx[a-f0-9]{16}$/i.test(appId) || !/^\d{1,32}$/.test(mchId)
    || typeof packageInfo !== 'string' || !/^[\x21-\x7e]{1,1024}$/.test(packageInfo)) {
    throw new Error('微信零钱收款授权信息无效，请重新获取。');
  }
  return new Promise<boolean>(resolve => {
    const finish = (opened: boolean) => { clearTimeout(timeout); resolve(opened); };
    const timeout = setTimeout(() => finish(false), 120_000);
    try {
      // Opening WeChat's page does not prove that the recipient has authorized it.
      receiver.invoke({appId, mchId, package: packageInfo, success: () => finish(true), fail: () => finish(false)});
    } catch {
      finish(false);
    }
  });
}

export function wechatMiniProgramHandoff(value: string | undefined) {
  if (!value) return null;
  try {
    const link = new URL(value);
    if (link.origin === 'https://wxaurl.cn' && !link.username && !link.password && /^\/[A-Za-z0-9_-]+$/.test(link.pathname)) {
      return link.href;
    }
  } catch { /* Show instructions if no valid WeChat URL Link was configured. */ }
  return null;
}
