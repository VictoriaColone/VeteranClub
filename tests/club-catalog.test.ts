import test from 'node:test';
import assert from 'node:assert/strict';
import {retainLegacyInvitation} from './catalog-fixtures';
import {ClubApi,createMockTransport,MemoryStorage,createMockServer,STORAGE_KEY,isClubProduct,CLUB_NAME} from '../packages/core/src/index';

function fixture(){const storage=new MemoryStorage(),server=createMockServer(storage);const db=server.read();db.orders=[];storage.setItem(STORAGE_KEY,JSON.stringify(db));return {storage,buyer:new ClubApi(createMockTransport(storage,0)),member:new ClubApi(createMockTransport(storage,0))};}

test('目录仅提供俱乐部商品，无资格用户可购买、不能篡改价格或任务',async()=>{
  const {buyer,member}=fixture();await buyer.login('user');await member.login('user','u-hourly');
  const catalog=await buyer.products();assert.equal(catalog.length,6);assert.ok(catalog.every(isClubProduct));
  const item=catalog.find(p=>p.id==='club-escort-delta')!;assert.equal(item.sellerName,CLUB_NAME);
  const o=await buyer.createOrder({contactPhone:'13800000000',productId:item.id,serviceType:'escort',gameId:'delta',region:'国服',quantity:1,taskPrice:1,task:'改成简单任务'});
  assert.equal(o.amount,12800);assert.equal(o.task,'100w纯带出');assert.equal(o.preferredPlayerId,undefined);
  await assert.rejects(buyer.orders({scope:'hall'}),/资格/);assert.equal((await member.orders({scope:'hall'})).length,0);
  await buyer.act(o.id,'pay');assert.equal((await member.orders({scope:'hall'})).length,0); // 仅组队资格不能看护航单。
  await member.login('user','u-escort');assert.ok((await member.orders({scope:'hall'})).some(p=>p.id===o.id));
  const again=await buyer.createOrder({contactPhone:'13800000000',productId:item.id,serviceType:'escort',gameId:'delta',region:'国服',quantity:1});assert.notEqual(again.id,o.id);
  const invitation=await buyer.createOrder({contactPhone:'13800000000',productId:item.id,serviceType:'escort',gameId:'delta',region:'国服',quantity:1,playerId:'p-escort'});
  assert.equal(invitation.preferredPlayerId,'p-escort');
  await buyer.act(invitation.id,'pay');
  assert.ok((await member.orders()).some(p=>p.id===invitation.id));
  assert.ok(!(await member.orders({scope:'hall'})).some(p=>p.id===invitation.id));
  await assert.rejects(buyer.createOrder({contactPhone:'13800000000',productId:item.id,serviceType:'escort',gameId:'delta',region:'国服',quantity:1,playerId:'p-hourly'}),/无法接受/);
});

for(const reason of [undefined,'','退'])test(`售后原因 ${JSON.stringify(reason)} 可直接进入审核并移出公共池`,async()=>{
  const {buyer,member}=fixture();await buyer.login('user');await member.login('user','u-hourly');
  const o=await buyer.createOrder({contactPhone:'13800000000',productId:'club-hourly-valorant',serviceType:'hourly',gameId:'valorant',region:'国服 · 华东',quantity:2,taskPrice:99999});assert.equal(o.amount,13600);
  await buyer.act(o.id,'pay');assert.ok((await member.orders({scope:'hall'})).some(p=>p.id===o.id));
  const refund=await buyer.act(o.id,'refund',{amount:o.amount,reason});assert.equal(refund.refundStatus,'pending');assert.equal(refund.refundReason,reason||'用户申请售后');
  assert.equal((await member.orders({scope:'hall'})).length,0);await assert.rejects(member.act(o.id,'accept'),/售后/);
});

test('未支付的旧个人商品订单保留快照，不能发起付款',async()=>{
  const {storage,buyer}=fixture();await buyer.login('user');
  const order=await buyer.createOrder({contactPhone:'13800000000',productId:'club-hourly-valorant',gameId:'valorant',serviceType:'hourly',region:'国服 · 华东',quantity:2});
  const old=retainLegacyInvitation(storage,order.id,'p-hourly');
  await assert.rejects(buyer.act(order.id,'pay'),/下架|已停止/);
  const current=await buyer.order(order.id);
  assert.equal(current.productId,old.productId);
  assert.equal(current.productTitle,old.productTitle);
  assert.equal(current.preferredPlayerName,old.preferredPlayerName);
  assert.equal(current.amount,old.amount);
  assert.equal(current.status,'unpaid');
});
