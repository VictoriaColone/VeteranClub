import test from 'node:test';
import assert from 'node:assert/strict';
import {createMockServer,MemoryStorage,participantEarnings,STORAGE_KEY,type Order,type Session,type Settlement,type Wallet} from '../packages/core/src/index';
import {orderIncome} from '../apps/mobile/src/services/order-income';
import {orderConfirmation} from '../apps/mobile/src/services/order-confirmation';

test('确认后的个人报酬显示自动结算结果，旧多订单批次不会冒充本单份额',()=>{
  const server=createMockServer(new MemoryStorage());
  const member=server.dispatch('POST','/v1/auth/mock-login',{role:'player'}).data as Session;
  const wallet=()=>server.dispatch('GET','/v1/player/wallet',{},member.token).data as Wallet;
  const before=wallet(),order=before.orders.find(o=>o.refundStatus==='none')!;
  const income=orderIncome(order,member.playerId,before.settlements)!;
  assert.equal(income.label,'已结算 · 模拟收入');assert.equal(income.settlement?.status,'paid');assert.ok(income.settlement?.paidAt);
  const legacyBatch={...income.settlement!,amount:income.amount+10000,orderIds:[order.id,'older-order']};
  assert.equal(orderIncome(order,member.playerId,[legacyBatch])!.amount,participantEarnings(order,member.playerId));
  assert.deepEqual(wallet().settlements,before.settlements);
});

test('护航订单仅显示本人均分份额，售后冻结、未完成与取消状态不冒充已赚取',()=>{
  const base=createMockServer(new MemoryStorage()).read().orders[0];
  const order:Order={...base,status:'completed',earnings:10001,team:[{playerId:'lead',name:'负责人'},{playerId:'assistant',name:'副手'}]};
  assert.equal(orderIncome(order,'lead',[])?.amount,5001);assert.equal(orderIncome(order,'assistant',[])?.amount,5000);
  assert.equal(orderIncome({...order,refundStatus:'pending'},'lead',[])?.label,'售后处理中 · 暂缓结算');
  const unfinished=orderIncome({...order,status:'serving'},'lead',[])!;
  assert.equal(unfinished.amountLabel,'预计报酬');assert.equal(unfinished.label,'确认完成后自动结算');
  const cancelled=orderIncome({...order,status:'cancelled'},'lead',[])!;
  assert.equal(cancelled.amount,0);assert.equal(cancelled.label,'未产生报酬');
});

test('下单用户或尚未接受邀请的用户无个人报酬卡，不匹配的结算记录不显示已付款',()=>{
  const base=createMockServer(new MemoryStorage()).read().orders[0];
  const order:Order={...base,status:'completed',preferredPlayerId:'invited',team:[{playerId:'lead',name:'负责人',settlementId:'JS-1'}]};
  assert.equal(orderIncome(order,undefined,[]),null);assert.equal(orderIncome(order,'buyer',[]),null);assert.equal(orderIncome(order,'invited',[]),null);
  const unrelated:Settlement={id:'JS-1',playerId:'other',playerName:'其他成员',orderIds:[order.id],amount:100,status:'paid',createdAt:1};
  const income=orderIncome(order,'lead',[unrelated])!;
  assert.equal(income.label,'自动结算处理中');assert.equal(income.settlement,undefined);
});

test('真实服务已记账与实际到账分开显示，渠道退款处理中继续冻结报酬',()=>{
  const base=createMockServer(new MemoryStorage()).read().orders[0];
  const order:Order={...base,status:'completed',team:[{playerId:'lead',name:'负责人',settlementId:'INC-1'}]};
  const entry:Settlement={id:'INC-1',playerId:'lead',playerName:'负责人',orderIds:[order.id],amount:order.earnings,status:'credited',createdAt:1};
  const income=orderIncome(order,'lead',[entry])!;
  assert.equal(income.status,'credited');assert.equal(income.label,'已记账 · 待渠道转账');assert.equal(income.settlement?.paidAt,undefined);
  assert.equal(orderIncome({...order,refundStatus:'processing'},'lead',[entry])?.label,'售后处理中 · 暂缓结算');
  assert.equal(orderIncome(order,'lead',[{...entry,fundMode:'real'}])?.label,'已入账 · 收益余额');
  assert.equal(orderIncome(order,'lead',[{...entry,fundMode:'virtual_pending'}])?.label,'已入账 · 待对账');
});

test('验收倒计时到期等待服务端，售后中的订单不会显示自动确认完成',()=>{
  const autoConfirmAt=Date.UTC(2026,11,6,8);
  const order={status:'confirming',refundStatus:'none',autoConfirmAt} as const;
  assert.equal(orderConfirmation(order,autoConfirmAt-60_001)?.label,'剩余 1 分 1 秒自动确认');
  assert.deepEqual(orderConfirmation(order,autoConfirmAt),{label:'等待系统自动确认',dueAt:autoConfirmAt,due:true});
  assert.equal(orderConfirmation({...order,refundStatus:'processing'},autoConfirmAt)?.label,'售后处理中，暂停自动确认');
  assert.equal(orderConfirmation({...order,status:'completed'},autoConfirmAt),null);
  assert.equal(orderConfirmation({...order,autoConfirmAt:undefined},autoConfirmAt)?.label,'等待下单用户确认');
});

test('模拟订单满一小时自动验收并计入模拟收益，售后冻结的订单先等待结果',()=>{
  let now=Date.UTC(2026,11,6,8);
  const storage=new MemoryStorage();
  const server=createMockServer(storage,()=>now);
  const member=server.dispatch('POST','/v1/auth/mock-login',{role:'player'}).data as Session;
  const buyer=server.dispatch('POST','/v1/auth/mock-login',{role:'user'}).data as Session;
  const state=server.read();
  const before=state.orders[0];
  const target:Order={...before,id:'mock-confirmation-order',status:'confirming',paidAt:now,autoConfirmAt:now+60*60_000,
    bossId:buyer.userId,playerId:member.playerId,team:[{playerId:member.playerId!,name:member.name}],refundStatus:'pending',settlementId:undefined,
    timeline:[]};
  state.orders.push(target);
  storage.setItem(STORAGE_KEY,JSON.stringify(state));
  const read=()=>server.dispatch('GET',`/v1/orders/${target.id}`,{},buyer.token).data as Order;
  now+=60*60_000-1;
  assert.equal(read().status,'confirming');
  now+=1;
  assert.equal(read().status,'confirming');
  const thawed=server.read();
  thawed.orders.find(order=>order.id===target.id)!.refundStatus='rejected';
  storage.setItem(STORAGE_KEY,JSON.stringify(thawed));
  const result=read();
  assert.equal(result.status,'completed');
  assert.equal(result.finishedAt,now);
  assert.equal(result.timeline.filter(item=>item.label==='验收超时，系统自动确认完成').length,1);
  assert.equal(read().timeline.length,result.timeline.length);
  const wallet=server.dispatch('GET','/v1/player/wallet',{},member.token).data as Wallet;
  assert.equal(wallet.available,0);
  assert.equal(wallet.settlements.filter(item=>item.orderIds.includes(target.id)).length,1);
  assert.equal(wallet.settlements.find(item=>item.orderIds.includes(target.id))?.fundMode,'simulation');
});
