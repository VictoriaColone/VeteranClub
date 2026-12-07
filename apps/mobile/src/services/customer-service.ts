import { apiRequestUrl, type WechatCustomerService } from '@stellar/core';

export const MINI_PROGRAM_NAME = '君茂竞技';

const MINI_URL_LINK_RE = /^https:\/\/wxaurl\.cn\/[A-Za-z0-9_-]{4,64}$/;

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
  if ((isWechatUserAgent(userAgent) || isMobileUserAgent(userAgent)) && validMiniProgramUrlLink(info.miniUrlLink)) {
    return info.miniUrlLink;
  }
  return null;
}

export function customerServiceQrUrl(baseUrl: string): string {
  return apiRequestUrl(baseUrl, '/v1/auth/wechat/customer-service/qrcode');
}
