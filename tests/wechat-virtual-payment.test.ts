import assert from 'node:assert/strict';
import test from 'node:test';
import {ClubApi,type Transport,type WechatSandboxPayment} from '../packages/core/src';
import {developmentWechatPayment,invokeWechatSandboxPayment} from '../apps/mobile/src/services/wechat-virtual-payment';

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
      if(version==='develop')assert.equal(typeof invoke,'function');
      else assert.equal(invoke,null);
    }
  }finally{
    if(previous)Object.defineProperty(globalThis,'wx',previous);
    else Reflect.deleteProperty(globalThis,'wx');
  }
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
