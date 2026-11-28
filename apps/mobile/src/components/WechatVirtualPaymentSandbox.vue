<script setup lang="ts">
import {computed,onMounted,onUnmounted,ref} from 'vue';
import {requestKey,type WechatSandboxPaymentStatus} from '@stellar/core';
import {api,useIdentity} from '../store';
import {requestWechatLoginCode} from '../services/wechat-login';
import {developmentWechatPayment,invokeWechatSandboxPayment} from '../services/wechat-virtual-payment';

const props=defineProps<{orderId:string;ownerId:string;canStart:boolean}>();
const identity=useIdentity();
const nativePayment=developmentWechatPayment();
const storageKey='norman-wechat-virtual-sandbox:'+props.ownerId+':'+props.orderId;
const requestId=ref('');
const enabled=ref(false),busy=ref(false);
const status=ref<WechatSandboxPaymentStatus['status']|null>(null);
const nativeOutcome=ref<'submitted'|'cancelled'|'unknown'|null>(null);
const error=ref('');
let active=true;
let attemptId='';
const current=()=>active&&identity.session?.userId===props.ownerId;
const settled=computed(()=>status.value==='paid'||status.value==='closed'||status.value==='refunded');
const message=computed(()=>{
  if(status.value==='paid')return '服务端已确认沙箱支付。';
  if(status.value==='closed')return '沙箱交易已关闭。';
  if(status.value==='refunded')return '沙箱交易已退款。';
  if(error.value)return error.value;
  if(nativeOutcome.value==='cancelled')return '你已取消微信支付。可查询这次沙箱测试的结果。';
  if(requestId.value)return '沙箱支付结果待确认。可继续同一次测试或查询结果。';
  return '';
});

async function refreshStatus(){
  const detail=await api.wechatSandboxPaymentStatus(props.orderId,requestId.value);
  if(!current())return;
  if(attemptId&&detail.attemptId!==attemptId)throw new Error('沙箱交易编号不一致，请重新查询');
  attemptId=detail.attemptId;
  status.value=detail.status;
}
async function query(){
  if(!enabled.value||!requestId.value||busy.value||!current())return;
  busy.value=true;
  error.value='';
  try{await refreshStatus();}
  catch{if(current())error.value=nativeOutcome.value==='cancelled'?'你已取消微信支付，沙箱结果暂未确认。':'暂时无法查询沙箱结果，请稍后重试。';}
  finally{busy.value=false;}
}
async function start(){
  if(!nativePayment||!enabled.value||!props.canStart||settled.value||nativeOutcome.value==='submitted'||busy.value||!current())return;
  busy.value=true;
  error.value='';
  nativeOutcome.value=null;
  try{
    const code=await requestWechatLoginCode();
    if(!current()||!props.canStart)return;
    if(!requestId.value){
      const id=requestKey();
      uni.setStorageSync(storageKey,id);
      requestId.value=id;
    }
    const payment=await api.createWechatSandboxPayment(props.orderId,code,requestId.value);
    if(!current()||!props.canStart)return;
    if(attemptId&&payment.attemptId!==attemptId)throw new Error('沙箱交易编号不一致，请重新查询');
    attemptId=payment.attemptId;
    const outcome=await invokeWechatSandboxPayment(payment,nativePayment);
    if(current())nativeOutcome.value=outcome;
  }catch(e){
    if(current())error.value=e instanceof Error?e.message:'沙箱支付暂不可用';
  }finally{busy.value=false;}
  if(current()&&nativeOutcome.value)await query();
}

onMounted(async()=>{
  if(!nativePayment)return;
  try{
    const saved=uni.getStorageSync(storageKey);
    if(typeof saved==='string'&&/^[A-Za-z0-9_-]{8,80}$/.test(saved))requestId.value=saved;
    if(!props.canStart&&!requestId.value)return;
    const capability=await api.wechatSandboxPaymentCapability();
    if(!current())return;
    enabled.value=capability.enabled===true;
    if(requestId.value&&enabled.value)await query();
  }catch{/* Keep the development entry hidden when capability cannot be confirmed. */}
});
onUnmounted(()=>{active=false;});
</script>

<template>
  <view v-if="enabled&&(canStart||requestId)" class="virtual-sandbox">
    <view class="virtual-sandbox-title">微信虚拟支付开发沙箱</view>
    <view class="virtual-sandbox-note">仅供开发测试。沙箱交易不会给服务订单付款，也不会增加钱包余额。</view>
    <view v-if="message" class="virtual-sandbox-note" role="status">{{message}}</view>
    <view class="virtual-sandbox-actions">
      <button hover-class="club-pressed" v-if="canStart&&!settled&&nativeOutcome!=='submitted'" class="secondary small" :disabled="busy" @tap="start">{{requestId?'继续同一次测试':'发起沙箱测试'}}</button>
      <button hover-class="club-pressed" v-if="requestId" class="secondary small" :disabled="busy" @tap="query">查询沙箱结果</button>
    </view>
  </view>
</template>

<style scoped lang="scss">
@use "../styles/press-feedback";

.virtual-sandbox{margin:4px 22px 18px;padding:15px;border:1px solid #475267;border-radius:12px;background:#202631}
.virtual-sandbox-title{font-size:14px;font-weight:650;color:#e9ebf1}
.virtual-sandbox-note{margin-top:7px;font-size:12px;line-height:1.65;color:#b0b9cb}
.virtual-sandbox-actions{display:flex;flex-wrap:wrap;gap:8px;margin-top:12px}
</style>
