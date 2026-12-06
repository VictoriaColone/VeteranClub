import test from 'node:test';
import assert from 'node:assert/strict';
import {ClubApi,createHttpTransport,createMockTransport,ApiError,type Transport} from '../packages/core/src/index';
import {createUniHttpTransport} from '../apps/mobile/src/services/transport';
import {requestMiniWechatWithdrawalConsent,wechatMiniProgramHandoff} from '../apps/mobile/src/services/wechat-withdrawal';

const bankInput={holder:'测试姓名',bankName:'测试银行',bankNumber:'4111111111111111',password:'fixture-password',consent:true};

test('提现响应丢失时沿用显式请求号，客户端不缓存密码指纹',async()=>{
 const keys:string[]=[];let calls=0;const transport:Transport=async<T>(_method,_path,_body,_token,key)=>{keys.push(key!);if(calls++===0)throw new ApiError(503,'response lost');return {id:'withdrawal'} as T;};
 const api=new ClubApi(transport);await assert.rejects(api.withdraw(100,'fixture-password','wallet-stable-key'));await api.withdraw(100,'new-password','wallet-stable-key');assert.deepEqual(keys,['wallet-stable-key','wallet-stable-key']);assert.equal((api as any).pendingRequests.size,0);
});
test('H5提现带原请求号与CSRF并禁止重定向和缓存',async()=>{
 const saved=globalThis.fetch,doc=Object.getOwnPropertyDescriptor(globalThis,'document');let call:RequestInit|undefined;
 try{Object.defineProperty(globalThis,'document',{configurable:true,value:{cookie:'norman-user-csrf=fixture-csrf'}});globalThis.fetch=async(_url,options)=>{call=options;return new Response(JSON.stringify({code:0,data:{id:'w'}}),{status:200});};
 await new ClubApi(createHttpTransport('/api')).withdraw(100,'fixture-password','wallet-stable-key');assert.equal((call?.headers as Record<string,string>)['Idempotency-Key'],'wallet-stable-key');assert.equal((call?.headers as Record<string,string>)['X-CSRF-Token'],'fixture-csrf');assert.equal(call?.cache,'no-store');assert.equal(call?.redirect,'error');
 }finally{globalThis.fetch=saved;if(doc)Object.defineProperty(globalThis,'document',doc);else delete (globalThis as any).document;}
});
test('原生提现也透传显式请求号，服务端仍决定余额',async()=>{
 const old=(globalThis as any).uni;let header:any;
 try{(globalThis as any).uni={request(options:any){header=options.header;options.success({statusCode:200,data:{code:0,data:{id:'w'}}});}};await new ClubApi(createUniHttpTransport('https://api.example.com',true)).withdraw(100,'fixture-password','wallet-native-key');assert.equal(header['Idempotency-Key'],'wallet-native-key');}
 finally{(globalThis as any).uni=old;}
});

test('微信零钱提现在 H5 和小程序提交同一申请载荷及显式请求号',async()=>{
 const savedFetch=globalThis.fetch,savedUni=(globalThis as any).uni;
 const calls:{url:string;headers:Record<string,string>;body:unknown}[]=[];
 try{
   globalThis.fetch=async(url,options)=>{
     calls.push({url:String(url),headers:options?.headers as Record<string,string>,body:JSON.parse(String(options?.body))});
     return new Response(JSON.stringify({code:0,data:{id:'w',payoutChannel:'wechat',status:'pending'}}),{status:200});
   };
   (globalThis as any).uni={request(options:any){calls.push({url:options.url,headers:options.header,body:options.data});options.success({statusCode:200,data:{code:0,data:{id:'w',payoutChannel:'wechat',status:'pending'}}});}};
   for(const transport of [createHttpTransport('https://api.example.com'),createUniHttpTransport('https://api.example.com',true)]){
     const record=await new ClubApi(transport).requestWechatWithdrawal(45000,'fixture-password','wechat-wallet-key');
     assert.equal(record.status,'pending');
   }
   assert.equal(calls.length,2);
   for(const call of calls){
     assert.equal(call.url,'https://api.example.com/v1/wallet/wechat-withdrawal/requests');
     assert.equal(call.headers['Idempotency-Key'],'wechat-wallet-key');
     assert.deepEqual(call.body,{amount:45000,password:'fixture-password'});
   }
 }finally{globalThis.fetch=savedFetch;(globalThis as any).uni=savedUni;}
});

test('零钱授权须匹配小程序 AppID，H5 仅打开官方小程序链接',async()=>{
 const authorization={appId:'wx0011223344556677',mchId:'1234567890',packageInfo:'0002-fixture=='};
 let nativeCalls=0;
 const receiver={appId:authorization.appId,invoke(params:{appId:string;mchId:string;package:string;success:()=>void}){
   nativeCalls++;
   assert.deepEqual({appId:params.appId,mchId:params.mchId,package:params.package},
     {appId:authorization.appId,mchId:authorization.mchId,package:authorization.packageInfo});
   params.success();
 }};
 await assert.rejects(requestMiniWechatWithdrawalConsent(authorization,{...receiver,appId:'wx1111223344556677'}),/授权信息无效/);
 assert.equal(nativeCalls,0);
 assert.equal(await requestMiniWechatWithdrawalConsent(authorization,receiver),true);
 assert.equal(nativeCalls,1);
 for(const url of ['http://wxaurl.cn/fixture','https://wxaurl.cn.example.com/fixture','https://example.com@wxaurl.cn/fixture']){
   assert.equal(wechatMiniProgramHandoff(url),null);
 }
 assert.equal(wechatMiniProgramHandoff('https://wxaurl.cn/fixture'),'https://wxaurl.cn/fixture');
});

test('H5银行卡核验复用浏览器会话，在提交时携带CSRF',async()=>{
 const saved=globalThis.fetch,doc=Object.getOwnPropertyDescriptor(globalThis,'document');
 const calls:{url:string;options:RequestInit|undefined}[]=[];
 try{
   Object.defineProperty(globalThis,'document',{configurable:true,value:{cookie:'norman-user-csrf=fixture-csrf'}});
   globalThis.fetch=async(url,options)=>{
     calls.push({url:String(url),options});
     return new Response(JSON.stringify({code:0,data:options?.method==='GET'?{enabled:true}:{verification:'verified'}}),{status:200});
   };
   const api=new ClubApi(createHttpTransport('/api'));
   assert.equal((await api.walletBankVerification()).enabled,true);
   assert.equal((await api.saveVerifiedBank(bankInput)).verification,'verified');
   assert.equal(calls[0].url,'/api/v1/wallet/bank/verification');
   assert.equal(calls[1].url,'/api/v1/wallet/bank/verified');
   assert.equal(calls[1].options?.credentials,'include');
   assert.equal((calls[1].options?.headers as Record<string,string>)['X-CSRF-Token'],'fixture-csrf');
   assert.deepEqual(JSON.parse(String(calls[1].options?.body)),bankInput);
 }finally{globalThis.fetch=saved;if(doc)Object.defineProperty(globalThis,'document',doc);else Reflect.deleteProperty(globalThis,'document');}
});

test('纯Mock钱包不可把演示收益提现或保存真实银行卡',async()=>{
 const api=new ClubApi(createMockTransport());await api.login('user');const wallet=await api.memberWallet();assert.equal(wallet.available,0);assert.equal(wallet.total,0);assert.deepEqual(wallet.withdrawals,[]);assert.deepEqual(await api.walletBankVerification(),{enabled:false});await assert.rejects(api.withdraw(100,'fixture-password','wallet-demo-key'),/演示/);await assert.rejects(api.saveVerifiedBank(bankInput),/演示/);
});
