import assert from 'node:assert/strict';
import test from 'node:test';
import {ClubApi,type PaymentAttempt,type Transport,type WechatSandboxPayment,type WechatWalletRecharge} from '../packages/core/src';
import {developmentWechatPayment,invokeWechatCoinRecharge,invokeWechatSandboxPayment,invokeWechatWalletRecharge,productionWechatPayment,readWechatCoinCheckout,wechatWalletCoinCount} from '../apps/mobile/src/services/wechat-virtual-payment';
import {createUniHttpTransport} from '../apps/mobile/src/services/transport';

const payment:WechatSandboxPayment={
  attemptId:'sandbox-attempt',mode:'short_series_goods',
  signData:'{ "env": 1, "outTradeNo": "VS_TEST_ORDER" }',
  paySig:'a'.repeat(64),signature:'b'.repeat(64)
};

test('只有支持原生接口的小程序开发版可以执行沙箱支付',()=>{
  const previous=Object.getOwnPropertyDescriptor(globalThis,'wx');
  try{
    for(const version of ['develop','trial','release']){
      const native={
        getAccountInfoSync:()=>({miniProgram:{envVersion:version}}),
        requestVirtualPayment(){assert.equal(this,native);}
      };
      Object.defineProperty(globalThis,'wx',{value:native,configurable:true});
      const invoke=developmentWechatPayment();
      assert.equal(typeof productionWechatPayment(),'function');
      if(version==='develop')assert.equal(typeof invoke,'function');
      else assert.equal(invoke,null);
    }
  }finally{
    if(previous)Object.defineProperty(globalThis,'wx',previous);
    else Reflect.deleteProperty(globalThis,'wx');
  }
});

test('正式小程序只拉起经确认的同一笔金币充值，签名字符串原样传递',async()=>{
  const attempt:PaymentAttempt={
    id:'official-attempt',orderId:'NC_TEST',channel:'wechat_virtual',amount:200,currency:'CNY',status:'pending',
    clientParams:{kind:'recharge',rechargeId:'recharge-plan-id',requiredCoins:2,balanceCoins:1,shortageCoins:1,rechargeCoins:2,
      mode:'short_series_coin',paySig:payment.paySig,signature:payment.signature,
      signData:'{ "env": 0, "outTradeNo": "recharge-plan-id", "attach": "recharge-plan-id", "currencyType": "CNY", "offerId": "test-offer", "buyQuantity": 2 }'}
  };
  const order={id:attempt.orderId,amount:attempt.amount,status:'unpaid' as const};
  assert.equal(await invokeWechatCoinRecharge(attempt,order,options=>{
    assert.equal(options.mode,'short_series_coin');
    assert.equal(options.signData,attempt.clientParams?.signData);
    assert.equal(options.paySig,payment.paySig);
    assert.equal(options.signature,payment.signature);
    options.success();
  }),'submitted');
  assert.equal(await invokeWechatCoinRecharge(attempt,order,options=>options.fail({errCode:-2})),'cancelled');
  assert.equal(await invokeWechatCoinRecharge(attempt,order,options=>options.fail({errCode:-15002})),'unknown');
  const unused=()=>assert.fail('不匹配/非正式的参数不能发起原生充值');
  for(const [from,to] of [['"env": 0','"env": 1'],['recharge-plan-id','other-attempt'],['"buyQuantity": 2','"buyQuantity": 1']]){
    const signData=String(attempt.clientParams?.signData).replace(from,to);
    const malformed={...attempt,clientParams:{...attempt.clientParams,signData}};
    await assert.rejects(invokeWechatCoinRecharge(malformed,order,unused),/正式充值参数无效/);
  }
  await assert.rejects(invokeWechatCoinRecharge({...attempt,channel:'wechat'},order,unused),/订单付款信息已变化/);
  await assert.rejects(invokeWechatCoinRecharge(attempt,{...order,id:'another-order'},unused),/订单付款信息已变化/);
  const pending={...attempt,clientParams:{...attempt.clientParams,kind:'recharge_pending'}};
  await assert.rejects(invokeWechatCoinRecharge(pending,order,unused),/充值信息已变化/);
});

test('金币扣减需单独确认整元金额，已确认中的扣减可用独立状态恢复',()=>{
  const ready:PaymentAttempt={id:'coin-attempt',orderId:'NC_TEST',channel:'wechat_virtual',amount:200,currency:'CNY',status:'pending',
    clientParams:{kind:'debit',requiredCoins:2,balanceCoins:4,shortageCoins:0}};
  const order={id:ready.orderId,amount:200,status:'unpaid' as const};
  assert.deepEqual(readWechatCoinCheckout(ready,order),{kind:'debit',requiredCoins:2,balanceCoins:4,shortageCoins:0});
  assert.deepEqual(readWechatCoinCheckout({...ready,clientParams:undefined,virtualAction:'debit_pending'},order),{kind:'debit_pending'});
  assert.throws(()=>readWechatCoinCheckout({...ready,amount:199},{...order,amount:199}),/金币支付金额无效/);
});

test('独立充值按同一笔服务端单号和金币数拉起原生支付',async()=>{
  const id='W'+'a'.repeat(31);
  const body={env:0,outTradeNo:id,attach:id,currencyType:'CNY',offerId:'offer',buyQuantity:30};
  const ticket:WechatWalletRecharge={id,coins:30,status:'pending',createdAt:1,
    clientParams:{mode:'short_series_coin',signData:JSON.stringify(body),paySig:payment.paySig,signature:payment.signature}};
  const unused=()=>assert.fail('无效或已确认的充值单不能再次拉起微信');
  assert.equal(await invokeWechatWalletRecharge(ticket,options=>{
    assert.equal(options.signData,ticket.clientParams?.signData);
    options.success();
  }),'submitted');
  for(const bad of [{...ticket,status:'paid' as const},{...ticket,id:'R'+'a'.repeat(31)},{...ticket,coins:31},
    {...ticket,clientParams:{...ticket.clientParams!,signData:JSON.stringify({...body,attach:'unrelated'})}}]){
    await assert.rejects(invokeWechatWalletRecharge(bad,unused),/充值(信息|参数)/);
  }
  assert.deepEqual([0,1,1000,1001,2.5,'30'].map(wechatWalletCoinCount),[false,true,true,false,false,false]);
});

test('独立充值走小程序钱包路由并保留原请求号',async()=>{
  const previous=Object.getOwnPropertyDescriptor(globalThis,'uni');
  const requests:{url:string;method:string;data:unknown;header:Record<string,string>}[]=[];
  try{
    Object.defineProperty(globalThis,'uni',{configurable:true,value:{
      request(options:typeof requests[number]&{success:Function}){
        requests.push(options);
        options.success({statusCode:200,data:{code:0,data:{}}});
      }
    }});
    const api=new ClubApi(createUniHttpTransport('https://example.com/api',true),
      {userId:'u-buyer',name:'测试用户',role:'user',token:'test-token'});
    await api.createWechatWalletRecharge(30,'fresh-code-1','req_same_key');
    await api.createWechatWalletRecharge(30,'fresh-code-2','req_same_key');
    assert.deepEqual(requests.map(({url,method,data,header})=>[url,method,data,header['Idempotency-Key'],header['X-Client-Type']]),[
      ['https://example.com/api/v1/wallet/wechat-coins/recharges','POST',{coins:30,loginCode:'fresh-code-1'},'req_same_key','mini-program'],
      ['https://example.com/api/v1/wallet/wechat-coins/recharges','POST',{coins:30,loginCode:'fresh-code-2'},'req_same_key','mini-program']
    ]);
  }finally{
    if(previous)Object.defineProperty(globalThis,'uni',previous);
    else Reflect.deleteProperty(globalThis,'uni');
  }
});

test('正式付款重试使用原请求号及新的微信登录凭证',async()=>{
  const calls:unknown[][]=[];
  const transport:Transport=async <T>(...args:Parameters<Transport>)=>{
    calls.push(args);
    return {} as T;
  };
  const api=new ClubApi(transport,{userId:'u-buyer',name:'测试用户',role:'user',token:'test-token'});
  for(const code of ['fresh-code-1','fresh-code-2'])await api.createWechatVirtualPayment('NC_TEST',code,'stable-key');
  await api.debitWechatCoins('coin-attempt','debit-code');
  assert.deepEqual(calls,[
    ['POST','/v1/orders/NC_TEST/payment-attempts',{channel:'wechat_virtual',code:'fresh-code-1'},'test-token','stable-key'],
    ['POST','/v1/orders/NC_TEST/payment-attempts',{channel:'wechat_virtual',code:'fresh-code-2'},'test-token','stable-key'],
    ['POST','/v1/payments/coin-attempt/wechat-virtual/debit',{code:'debit-code'},'test-token',undefined],
  ]);
});

test('金币退款会话仅查询和更新微信凭证',async()=>{
  const calls:unknown[][]=[];
  const transport:Transport=async <T>(...args:Parameters<Transport>)=>{
    calls.push(args);
    return {refreshRequired:args[0]==='GET'} as T;
  };
  const api=new ClubApi(transport,{userId:'u-buyer',name:'测试用户',role:'user',token:'test-token'});
  assert.deepEqual(await api.wechatRefundSession(),{refreshRequired:true});
  assert.deepEqual(await api.refreshWechatRefundSession('fresh-code'),{refreshRequired:false});
  assert.deepEqual(calls,[
    ['GET','/v1/payments/wechat-virtual/refund-session',undefined,'test-token',undefined],
    ['POST','/v1/payments/wechat-virtual/refund-session',{code:'fresh-code'},'test-token',undefined],
  ]);
});

test('沙箱原生接口保留支付签名原串，拒绝外部环境，区分取消及未确认',async()=>{
  assert.equal(await invokeWechatSandboxPayment(payment,options=>{
    assert.equal(options.signData,payment.signData);
    assert.equal(options.paySig,payment.paySig);
    assert.equal(options.signature,payment.signature);
    assert.equal('attemptId' in options,false);
    options.success();
  }),'submitted');
  assert.equal(await invokeWechatSandboxPayment(payment,options=>options.fail({errCode:-2})),'cancelled');
  assert.equal(await invokeWechatSandboxPayment(payment,options=>options.fail({errCode:-1})),'unknown');
  const unused=()=>assert.fail('非沙箱或无效参数不能发起原生支付');
  await assert.rejects(invokeWechatSandboxPayment({...payment,signData:'{"env":0}'},unused),/环境无效/);
  await assert.rejects(invokeWechatSandboxPayment({...payment,paySig:'unsigned'},unused),/参数无效/);
});

test('沙箱重复签名及查单都使用同一个请求号，独立于正式支付接口',async()=>{
  const calls:{method:string;path:string;body:unknown;token?:string}[]=[];
  const transport:Transport=async <T>(method:string,path:string,body?:unknown,token?:string)=>{
    calls.push({method,path,body,token});return {} as T;
  };
  const api=new ClubApi(transport,{userId:'u-buyer',name:'测试用户',role:'user',token:'test-token'});
  const orderId='NC_TEST',requestId='same-request-id';
  await api.wechatSandboxPaymentCapability();
  await api.createWechatSandboxPayment(orderId,'fresh-code-1',requestId);
  await api.wechatSandboxPaymentStatus(orderId,requestId);
  await api.createWechatSandboxPayment(orderId,'fresh-code-2',requestId);
  assert.deepEqual(calls,[
    {method:'GET',path:'/v1/payments/wechat-virtual-sandbox',body:undefined,token:'test-token'},
    {method:'POST',path:'/v1/orders/NC_TEST/wechat-virtual-sandbox',body:{code:'fresh-code-1',requestId},token:'test-token'},
    {method:'POST',path:'/v1/orders/NC_TEST/wechat-virtual-sandbox/status',body:{requestId},token:'test-token'},
    {method:'POST',path:'/v1/orders/NC_TEST/wechat-virtual-sandbox',body:{code:'fresh-code-2',requestId},token:'test-token'}
  ]);
});
