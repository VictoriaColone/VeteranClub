import type {WechatSandboxPayment} from '@stellar/core';

type NativeOutcome='submitted'|'cancelled'|'unknown';
type NativePaymentOptions=Omit<WechatSandboxPayment,'attemptId'>&{
  success:()=>void;
  fail:(error:{errCode?:number})=>void;
};
type NativePayment=(options:NativePaymentOptions)=>void;
declare const wx:{
  getAccountInfoSync?:()=>{miniProgram?:{envVersion?:string}};
  requestVirtualPayment?:NativePayment;
}|undefined;

export function developmentWechatPayment():NativePayment|null{
  if(typeof wx==='undefined'||!wx.getAccountInfoSync||!wx.requestVirtualPayment)return null;
  try{
    return wx.getAccountInfoSync().miniProgram?.envVersion==='develop'?wx.requestVirtualPayment.bind(wx):null;
  }catch{return null;}
}

export function invokeWechatSandboxPayment(payment:WechatSandboxPayment,nativePayment:NativePayment):Promise<NativeOutcome>{
  const {mode,signData,paySig,signature}=payment;
  const isSignature=(value:string)=>/^[0-9a-f]{64}$/i.test(value);
  if(mode!=='short_series_goods'||typeof signData!=='string'||!isSignature(paySig)||!isSignature(signature)){
    return Promise.reject(new Error('沙箱支付参数无效'));
  }
  try{
    if(JSON.parse(signData)?.env!==1)throw new Error();
  }catch{return Promise.reject(new Error('沙箱支付环境无效'));}
  return new Promise(resolve=>{
    const finish=(outcome:NativeOutcome)=>{clearTimeout(timeout);resolve(outcome);};
    const timeout=setTimeout(()=>finish('unknown'),120_000);
    try{
      nativePayment({
        mode,signData,paySig,signature,
        success:()=>finish('submitted'),
        fail:error=>finish(error?.errCode===-2?'cancelled':'unknown')
      });
    }catch{finish('unknown');}
  });
}
