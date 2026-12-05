import { compactMoney, money } from '@stellar/core';
import { isWeixinMiniProgram } from './platform';

export function miniCashAmount(fen: number) {
  return `${money(fen)} 元`;
}

export function miniOrderAmount(fen: number) {
  if (Number.isSafeInteger(fen) && fen > 0 && fen % 100 === 0) {
    return `${fen / 100} 金币`;
  }
  return miniCashAmount(fen);
}

export function orderAmount(fen: number, compactForH5 = false) {
  if (isWeixinMiniProgram) return miniOrderAmount(fen);
  return `¥${compactForH5 ? compactMoney(fen) : money(fen)}`;
}

export function cashAmount(fen: number) {
  return isWeixinMiniProgram ? miniCashAmount(fen) : `¥${money(fen)}`;
}
