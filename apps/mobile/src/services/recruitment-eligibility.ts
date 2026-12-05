import type { UserIdentity } from '@stellar/core';

export function recruitmentEligibility(identity:UserIdentity,owner:string) {
  if(identity.userId!==owner)return 'changed';
  if(identity.status!=='self_declared')return 'missing';
  if(!identity.adult)return 'underage';
  return identity.canOrder?'eligible':'missing';
}
