import { apiRequestUrl, type WechatCustomerService } from '@stellar/core';

export const OFFICIAL_ACCOUNT_NAME = '君茂竞技';
export const OFFICIAL_ACCOUNT_ID = 'gh_6f722840e5c5';

type OfficialAccountOpener = (options: {
  username: string;
  success?: () => void;
  fail?: () => void;
}) => void;

declare const wx: {
  openOfficialAccountProfile?: OfficialAccountOpener;
} | undefined;

const PROFILE_URL_RE =
  /^https:\/\/mp\.weixin\.qq\.com\/mp\/profile_ext\?action=home&__biz=[A-Za-z0-9+/=%]{8,48}#wechat_redirect$/;
const MINI_URL_LINK_RE = /^https:\/\/wxaurl\.cn\/[A-Za-z0-9_-]{4,64}$/;

export function validOfficialAccountProfileUrl(url?: string): url is string {
  return typeof url === 'string' && PROFILE_URL_RE.test(url);
}

export function validMiniProgramUrlLink(url?: string): url is string {
  return typeof url === 'string' && MINI_URL_LINK_RE.test(url);
}

export function isWechatUserAgent(userAgent: string): boolean {
  return /\bMicroMessenger\//i.test(userAgent);
}

export function isMobileUserAgent(userAgent: string): boolean {
  return /\b(Android|iPhone|iPad|iPod|Mobile|HarmonyOS)\b/i.test(userAgent);
}

export function resolveH5CustomerServiceRedirect(
  info: WechatCustomerService | null | undefined,
  userAgent: string,
): string | null {
  if (!info) return null;
  if (isWechatUserAgent(userAgent)) {
    if (validOfficialAccountProfileUrl(info.profileUrl)) return info.profileUrl;
    if (validMiniProgramUrlLink(info.miniUrlLink)) return info.miniUrlLink;
    return null;
  }
  if (isMobileUserAgent(userAgent) && validMiniProgramUrlLink(info.miniUrlLink)) {
    return info.miniUrlLink;
  }
  return null;
}

export function customerServiceQrUrl(baseUrl: string): string {
  return apiRequestUrl(baseUrl, '/v1/auth/wechat/customer-service/qrcode');
}

export function openOfficialAccountInMiniProgram(
  onFallback: () => void,
  opener?: OfficialAccountOpener | null,
): void {
  const invoke =
    opener !== undefined
      ? opener
      : typeof wx !== 'undefined' && typeof wx.openOfficialAccountProfile === 'function'
        ? wx.openOfficialAccountProfile.bind(wx)
        : null;
  if (!invoke) {
    onFallback();
    return;
  }
  try {
    invoke({
      username: OFFICIAL_ACCOUNT_ID,
      fail: () => onFallback(),
    });
  } catch {
    onFallback();
  }
}
