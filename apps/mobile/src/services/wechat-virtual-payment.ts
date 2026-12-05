import type {Order, PaymentAttempt, WechatSandboxPayment, WechatWalletRecharge} from '@stellar/core';

type NativeOutcome='submitted'|'cancelled'|'unknown';
type SignedPayment=Omit<WechatSandboxPayment,'attemptId'|'mode'>&{mode:'short_series_goods'|'short_series_coin'};
type NativePaymentOptions=SignedPayment&{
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

export function productionWechatPayment():NativePayment|null{
  return typeof wx!=='undefined'&&typeof wx.requestVirtualPayment==='function'?wx.requestVirtualPayment.bind(wx):null;
}

export function invokeWechatSandboxPayment(payment:WechatSandboxPayment,nativePayment:NativePayment):Promise<NativeOutcome>{
  const params=paymentParams(payment,'short_series_goods');
  if(!params){
    return Promise.reject(new Error('沙箱支付参数无效'));
  }
  try{
    if(JSON.parse(params.signData)?.env!==1)throw new Error();
  }catch{return Promise.reject(new Error('沙箱支付环境无效'));}
  return invokeNativePayment(params,nativePayment);
}

type Coins={requiredCoins:number;balanceCoins:number;shortageCoins:number};
export type WechatCoinCheckout = {kind:'debit_pending'}
  | ({kind:'debit'}&Coins)
  | ({kind:'recharge_pending';rechargeId:string}&Coins)
  | ({kind:'recharge';rechargeId:string;rechargeCoins:number}&Coins);
type PendingOrder=Pick<Order,'id'|'amount'|'status'>;

function validCoinCount(value:unknown):value is number {
  return typeof value==='number'&&Number.isSafeInteger(value)&&value>=0;
}

export function readWechatCoinCheckout(attempt:PaymentAttempt,order:PendingOrder):WechatCoinCheckout {
  if(attempt.channel!=='wechat_virtual'||attempt.status!=='pending'||order.status!=='unpaid'
    ||attempt.orderId!==order.id||attempt.currency!=='CNY'||attempt.amount!==order.amount){
    throw new Error('订单付款信息已变化，请重新查询。');
  }
  const {kind,requiredCoins,balanceCoins,shortageCoins,rechargeId,rechargeCoins=shortageCoins}=attempt.clientParams||{};
  if(kind==='debit_pending'||attempt.virtualAction==='debit_pending')return {kind:'debit_pending'};
  if(!validCoinCount(requiredCoins)||requiredCoins===0||requiredCoins*100!==order.amount
    ||!validCoinCount(balanceCoins)||!validCoinCount(shortageCoins))throw new Error('金币支付金额无效，请重新查询。');
  const coins={requiredCoins,balanceCoins,shortageCoins};
  if(kind==='debit'&&balanceCoins>=requiredCoins&&shortageCoins===0)return {kind,...coins};
  if (typeof rechargeId==='string'&&/^[A-Za-z0-9_-]{8,64}$/.test(rechargeId)) {
    if(kind==='recharge_pending')return {kind,rechargeId,...coins};
    if(kind==='recharge'&&shortageCoins>0&&shortageCoins===requiredCoins-balanceCoins
      &&validCoinCount(rechargeCoins)&&rechargeCoins>0)return {kind,rechargeId,rechargeCoins,...coins};
  }
  throw new Error('金币支付状态无效，请重新查询。');
}

export async function invokeWechatCoinRecharge(
  attempt:PaymentAttempt,order:PendingOrder,nativePayment:NativePayment
):Promise<NativeOutcome>{
  const checkout=readWechatCoinCheckout(attempt,order);
  if(checkout.kind!=='recharge')throw new Error('当前充值信息已变化，请重新查询。');
  return invokeSignedCoinRecharge(attempt.clientParams,checkout.rechargeId,checkout.rechargeCoins,nativePayment);
}

export async function invokeWechatWalletRecharge(recharge:WechatWalletRecharge,nativePayment:NativePayment):Promise<NativeOutcome>{
  if(recharge.status!=='pending'||!/^W[0-9a-f]{31}$/.test(recharge.id)||!wechatWalletCoinCount(recharge.coins)){
    throw new Error('当前充值信息已变化，请重新查询。');
  }
  return invokeSignedCoinRecharge(recharge.clientParams,recharge.id,recharge.coins,nativePayment);
}

export function wechatWalletCoinCount(value:unknown):value is number {
  return validCoinCount(value)&&value>=1&&value<=1000;
}

function invokeSignedCoinRecharge(
  value:Partial<Record<keyof SignedPayment,unknown>>|undefined,id:string,coins:number,nativePayment:NativePayment
):Promise<NativeOutcome>{
  const params=paymentParams(value,'short_series_coin');
  if(!params)throw new Error('当前充值信息已变化，请重新查询。');
  try{
    const data=JSON.parse(params.signData);
    if(data?.env!==0||data.outTradeNo!==id||data.attach!==id||data.currencyType!=='CNY'
      ||typeof data.offerId!=='string'||!data.offerId||data.buyQuantity!==coins
      ||data.productId!==undefined||data.goodsPrice!==undefined||data.activitySellingPrice!==undefined)throw new Error();
  }catch{throw new Error('正式充值参数无效，请重新查询。');}
  return invokeNativePayment(params,nativePayment);
}

function paymentParams(value:Partial<Record<keyof SignedPayment,unknown>>|undefined,expectedMode:SignedPayment['mode']):SignedPayment|null{
  const {mode,signData,paySig,signature}=value||{};
  const signed=(part:unknown):part is string=>typeof part==='string'&&/^[0-9a-f]{64}$/i.test(part);
  if(mode!==expectedMode||typeof signData!=='string'||!signed(paySig)||!signed(signature))return null;
  return {mode:expectedMode,signData,paySig,signature};
}

function invokeNativePayment(params:SignedPayment,nativePayment:NativePayment):Promise<NativeOutcome>{
  return new Promise(resolve=>{
    const finish=(outcome:NativeOutcome)=>{clearTimeout(timeout);resolve(outcome);};
    const timeout=setTimeout(()=>finish('unknown'),120_000);
    try{
      nativePayment({
        ...params,
        success:()=>finish('submitted'),
        fail:error=>finish(error?.errCode===-2?'cancelled':'unknown')
      });
    }catch{finish('unknown');}
  });
}
