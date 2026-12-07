import test from 'node:test';
import assert from 'node:assert/strict';
import { ApiError, ClubApi, createMockServer, createMockTransport, MemoryStorage, STORAGE_KEY } from '../packages/core/src';

test('成员列表不返回敏感资料，专用详情接口只允许管理员查看',async()=>{
  const storage=new MemoryStorage();
  const admin=new ClubApi(createMockTransport(storage,0));
  const operator=new ClubApi(createMockTransport(storage,0));
  await admin.login('admin');
  await operator.login('customer_service');
  const user=(await admin.users()).find(user=>user.id==='u-boss');
  assert.ok(user);
  assert.ok(!('phone' in user)&&!('bank' in user)&&!('contactWechat' in user)&&!('wechatPayeeQr' in user));
  assert.deepEqual(await admin.memberDetails(user.id),{id:user.id,phone:null,bank:null,contactWechat:null,isPlayer:false,wechatPayeeQr:null,wechatPayeeQrUpdatedAt:null});
  await assert.rejects(operator.memberDetails(user.id),(error:unknown)=>error instanceof ApiError&&error.code===403);
  await assert.rejects(admin.memberDetails('u-boss/details'),(error:unknown)=>error instanceof ApiError&&error.code===400);
});

test('管理员删除用户后撤销会话并保留历史订单，未完成订单会阻止删除',async()=>{
  const storage=new MemoryStorage();
  const server=createMockServer(storage);
  const db=server.read();
  db.orders=[];
  storage.setItem(STORAGE_KEY,JSON.stringify(db));
  const admin=new ClubApi(createMockTransport(storage,0));
  const operator=new ClubApi(createMockTransport(storage,0));
  const member=new ClubApi(createMockTransport(storage,0));
  await admin.login('admin');
  await operator.login('customer_service');
  await member.login('user','u-boss');
  const userId=member.session!.userId;
  const order=await member.createOrder({productId:'club-escort-delta',serviceType:'escort',gameId:'delta',region:'国服',quantity:1,contactPhone:'13800000000'});
  await assert.rejects(operator.deleteUser(userId),(e:unknown)=>e instanceof ApiError&&e.code===403);
  await assert.rejects(admin.deleteUser(userId),(e:unknown)=>e instanceof ApiError&&e.code===409);
  assert.ok((await admin.users()).some(user=>user.id===userId));
  await member.act(order.id,'cancel');
  await admin.deleteUser(userId);
  await admin.deleteUser(userId);
  assert.ok(!(await admin.users()).some(user=>user.id===userId));
  assert.equal((await admin.order(order.id)).bossId,userId);
  await assert.rejects(member.currentSession(),(e:unknown)=>e instanceof ApiError&&e.code===401);
  await assert.rejects(member.login('user','u-boss'),(e:unknown)=>e instanceof ApiError&&e.code===403);
});
