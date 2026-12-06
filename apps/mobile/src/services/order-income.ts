import {orderMembers,participantEarnings,type Order,type Settlement} from '@stellar/core';

export function virtualIncomeHoldNotice(days=3){
  return `微信虚拟支付有 T+3 结算期。订单确认完成满 ${days} 天且微信结算核验通过后解冻。`;
}

export function orderIncome(order:Order,playerId:string|undefined,settlements:Settlement[]){
  const member=orderMembers(order).find(m=>m.playerId===playerId);
  if(!member)return null;
  const amount=order.status==='cancelled'?0:participantEarnings(order,playerId);
  const amountLabel=order.status==='completed'?'个人报酬':'预计报酬';
  const settlement=settlements.find(s=>s.id===member.settlementId&&s.playerId===playerId&&s.orderIds.includes(order.id));
  if(order.status==='cancelled')return {amount,amountLabel:'个人报酬',status:'cancelled',label:'未产生报酬'};
  if(['pending','processing'].includes(order.refundStatus))return {amount,amountLabel,status:'frozen',label:'售后处理中 · 暂缓结算'};
  if(order.status!=='completed')return {amount,amountLabel,status:'estimated',label:'确认完成后自动结算'};
  if(settlement){
    const label=settlement.fundMode==='simulation'?'已结算 · 模拟收入'
      :settlement.fundMode==='virtual_pending'?'已入账 · 待解冻'
      :settlement.status==='paid'?'已自动结算'
      :settlement.status==='credited'?(settlement.fundMode==='real'?'已入账 · 收益余额':'已记账 · 待渠道转账')
      :'自动结算处理中';
    return {amount,amountLabel,status:settlement.status,label,settlement};
  }
  return {amount,amountLabel,status:'pending',label:'自动结算处理中'};
}
