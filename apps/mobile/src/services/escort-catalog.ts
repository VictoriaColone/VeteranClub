import { isClubProduct, qualifiedGames, type EscortProfile, type Product, type ServiceType } from '@stellar/core';

export function escortProducts(profile: EscortProfile, products: Product[], gameId: string, type: ServiceType) {
  const games = qualifiedGames(profile, type);
  return products.filter(product => product.active && isClubProduct(product) && product.serviceType === type
    && games.includes(product.gameId) && (gameId === 'all' || product.gameId === gameId));
}

export function canRecruitMember(profile: EscortProfile, product: Product, ownPlayerId?: string) {
  return profile.available && profile.id !== ownPlayerId && product.active && isClubProduct(product)
    && qualifiedGames(profile, product.serviceType).includes(product.gameId);
}

export function escortStatus(profile: EscortProfile) {
  if (!profile.available) return '暂停接单';
  return profile.busy ? '服务中 · 可预约' : '接单中';
}
