import test from 'node:test';
import assert from 'node:assert/strict';
import {ClubApi,createMockServer,MemoryStorage,STORAGE_KEY,type Session,type Transport,type UserIdentity} from '../packages/core/src/index';

test('客户端区分注册、短信登录、密码登录和找回，并绑定短信用途',async()=>{
  const calls:{method:string;path:string;body:any}[]=[];
  const transport:Transport=async<T>(method:string,path:string,body?:unknown)=>{calls.push({method,path,body});return {} as T;};
  const api=new ClubApi(transport);
  await api.sendSms('13800000000','register');await api.smsRegister('13800000000','123456','Synthetic_42');
  await api.passwordLogin('13800000000','Synthetic_42');await api.resetUserPassword('13800000000','123456','Synthetic_43');
  assert.deepEqual(calls.map(c=>c.path),['/v1/auth/sms/send','/v1/auth/sms/register','/v1/auth/password/login','/v1/auth/password/reset']);
  assert.equal(calls[0].body.purpose,'register');assert.equal(calls[1].body.password,'Synthetic_42');
});

test('已入驻的演示成员仍须有明确成年登记才能下单或支付旧单',()=>{
  const storage=new MemoryStorage(),server=createMockServer(storage);
  const member=server.dispatch('POST','/v1/auth/mock-login',{role:'user',accountId:'u-player'}).data as Session;
  const current=()=>server.dispatch('GET','/v1/account/identity',{},member.token).data as UserIdentity;
  const create=()=>server.dispatch('POST','/v1/orders',{gameId:'delta',region:'国服',quantity:1,contactPhone:'13800000000'},member.token).data as {id:string};
  assert.equal(current().onboarded,true);
  assert.equal(current().canOrder,true);
  const order=create();
  const pay=()=>server.dispatch('POST',`/v1/orders/${order.id}/pay`,{},member.token);
  const db=server.read();
  delete db.demoIdentityAdults;
  storage.setItem(STORAGE_KEY,JSON.stringify(db));
  assert.equal(current().status,'missing');
  assert.equal(current().canOrder,false);
  assert.throws(create,/实名认证/);
  assert.throws(pay,/实名认证/);
  db.demoIdentityAdults={[member.userId]:false};
  storage.setItem(STORAGE_KEY,JSON.stringify(db));
  assert.equal(current().status,'self_declared');
  assert.equal(current().canOrder,false);
  assert.throws(create,/未满18周岁/);
  assert.throws(pay,/未满18周岁/);
  assert.equal(server.read().orders.find(o=>o.id===order.id)?.status,'unpaid');
  db.demoIdentityAdults[member.userId]=true;
  storage.setItem(STORAGE_KEY,JSON.stringify(db));
  assert.doesNotThrow(pay);
  assert.throws(()=>server.dispatch('POST','/v1/account/identity',{name:'测试身份',idNumber:'not-a-real-id'},member.token),/不接收真实证件/);
  assert.ok(!storage.getItem(STORAGE_KEY)!.includes('not-a-real-id'));
});

test('同一设备的两个会话只读取各自的身份登记状态',()=>{
  const storage=new MemoryStorage();
  const server=createMockServer(storage);
  const login=(accountId:string)=>server.dispatch('POST','/v1/auth/mock-login',{role:'user',accountId}).data as Session;
  const first=login('u-boss'),second=login('u-player');
  const db=server.read();
  db.demoIdentityAdults={[first.userId]:true};
  storage.setItem(STORAGE_KEY,JSON.stringify(db));

  const read=(session:Session)=>server.dispatch('GET','/v1/account/identity',{},session.token).data as UserIdentity;
  const registered=read(first),unregistered=read(second);
  assert.equal(registered.userId,first.userId);
  assert.equal(registered.status,'self_declared');
  assert.equal(unregistered.userId,second.userId);
  assert.equal(unregistered.status,'missing');
  assert.equal(unregistered.maskedIdNumber,'');
});
