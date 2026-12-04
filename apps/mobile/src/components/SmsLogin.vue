<script setup lang="ts">
import {computed,onMounted,onUnmounted,ref,watch} from 'vue';
import {CLUB_NAME,CLUB_NAME_EN,type Session} from '@stellar/core';
import {accountServiceAvailable,api,useIdentity} from '../store';
import {isWeixinMiniProgram} from '../services/platform';
// #ifdef H5
import {requestH5PhoneToken} from '../services/h5-phone-login';
// #endif

defineProps<{wechatNotice?:string;icpBeian?:string}>();
const emit=defineEmits<{authenticated:[]}>();
const identity=useIdentity();
const channels=ref<{wechatMini:boolean;h5:boolean;sms:boolean}|null>(null);
const fastEnabled=computed(()=>isWeixinMiniProgram?channels.value?.wechatMini:channels.value?.h5);
const channelsLoading=ref(false),channelError=ref(false),showSms=ref(false);
const mode=ref<'phone'|'password'>('phone');
const phone=ref(''),code=ref(''),password=ref(''),busy=ref(false),sending=ref(false),remaining=ref(0),error=ref(''),delivery=ref('');
let timer:ReturnType<typeof setInterval>|undefined;

async function loadChannels(){
  if(!accountServiceAvailable||channelsLoading.value)return;
  channelsLoading.value=true;
  channelError.value=false;
  try{
    const available=await api.phoneLoginChannels();
    channels.value=available;
    showSms.value=available.sms&&!fastEnabled.value;
    if(!available.sms&&!fastEnabled.value)mode.value='password';
  }catch{
    channelError.value=true;
  }finally{
    channelsLoading.value=false;
  }
}

async function send(){
  if(busy.value||sending.value||remaining.value||!channels.value?.sms)return;
  if(!/^1[3-9]\d{9}$/.test(phone.value)){error.value='请输入有效的手机号';return;}
  sending.value=true;
  error.value='';
  try{
    const result=await api.sendSms(phone.value,'login');
    remaining.value=result.retryAfter;
    delivery.value=result.delivery;
    if(timer)clearInterval(timer);
    timer=setInterval(()=>{
      remaining.value=Math.max(0,remaining.value-1);
      if(!remaining.value&&timer)clearInterval(timer);
    },1000);
  }catch(e){
    error.value=e instanceof Error?e.message:'验证码发送失败，请重试';
  }finally{
    sending.value=false;
  }
}

async function signin(request:()=>Promise<Session>){
  if(busy.value||sending.value)return;
  busy.value=true;
  error.value='';
  try{
    if(await identity.phoneLogin(request())){
      code.value='';
      password.value='';
      emit('authenticated');
    }
  }catch(e){
    if(e instanceof Error&&e.name==='AbortError')return;
    error.value=e instanceof Error?e.message:'登录验证失败，请重试';
    if(mode.value==='phone'&&channels.value?.sms)showSms.value=true;
  }finally{
    busy.value=false;
  }
}

function loginBySms(){
  if(!channels.value?.sms||!/^1[3-9]\d{9}$/.test(phone.value)||!/^\d{6}$/.test(code.value))return;
  void signin(()=>api.phoneLoginWithSms(phone.value,code.value));
}

function loginByPassword(){
  if(!/^1[3-9]\d{9}$/.test(phone.value)||!password.value)return;
  void signin(()=>api.passwordLogin(phone.value,password.value));
}

function switchMode(next:'phone'|'password'){
  mode.value=next;
  error.value='';
  password.value='';
  code.value='';
}

// #ifdef MP-WEIXIN
function loginByWechat(event:{detail?:{code?:string}}){
  if(!channels.value?.wechatMini||busy.value)return;
  const proof=event.detail?.code;
  if(!proof){
    error.value='未获得手机号授权，请重新授权或使用短信登录。';
    if(channels.value.sms)showSms.value=true;
    return;
  }
  void signin(()=>api.phoneLoginWithWechat(proof));
}
// #endif

// #ifdef H5
async function loginByH5(){
  if(!channels.value?.h5||busy.value||sending.value)return;
  busy.value=true;
  error.value='';
  let proof:string;
  try{
    proof=await requestH5PhoneToken(()=>api.h5PhoneLoginToken());
  }catch(e){
    if(!(e instanceof Error&&e.name==='AbortError')){
      error.value=e instanceof Error?e.message:'本机号码认证失败，请重试';
      if(channels.value?.sms)showSms.value=true;
    }
    return;
  }finally{
    busy.value=false;
  }
  await signin(()=>api.phoneLoginWithH5(proof));
}
// #endif

onMounted(loadChannels);
watch(phone,()=>{code.value='';delivery.value='';error.value='';});
onUnmounted(()=>{if(timer)clearInterval(timer);code.value='';password.value='';});
</script>

<template>
  <view class="sms-login">
    <view class="login-brand"><text>✳</text><view>{{CLUB_NAME}}<text>{{CLUB_NAME_EN}}</text></view></view>
    <view class="login-welcome">{{mode==='password'?'手机号密码登录':'手机号登录'}}</view>
    <view v-if="!accountServiceAvailable" class="login-notice" role="status">当前预览尚未连接登录服务。</view>
    <view v-else-if="channelsLoading" class="login-notice" role="status">正在检查登录服务…</view>
    <view v-else-if="channelError" class="login-notice" role="status">
      暂时无法连接登录服务。
      <button hover-class="club-pressed" class="secondary full" @tap="loadChannels">重试</button>
    </view>
    <view v-else-if="channels" class="login-form">
      <view v-if="wechatNotice" class="login-notice" role="status">{{wechatNotice}}</view>
      <template v-if="mode==='password'">
        <view class="form-label">手机号</view>
        <input v-model="phone" class="form-input" type="number" :maxlength="11" :disabled="busy"
          aria-label="手机号" placeholder="请输入 11 位手机号" placeholder-class="field-placeholder"/>
        <view class="form-label">登录密码</view>
        <input v-model="password" class="form-input" :password="true" :maxlength="72" :disabled="busy"
          aria-label="登录密码" placeholder="请输入账号密码" placeholder-class="field-placeholder" @confirm="loginByPassword"/>
        <button hover-class="club-pressed" class="primary full"
          :disabled="busy||phone.length!==11||!password" @tap="loginByPassword">
          {{busy?'正在登录…':'登录'}}
        </button>
        <button v-if="channels.sms||fastEnabled" hover-class="club-pressed" class="login-alternative" :disabled="busy"
          @tap="switchMode('phone')">使用手机号验证登录</button>
        <view v-else class="login-footnote">短信通道开通前，已设置密码的账号可直接登录。</view>
      </template>
      <template v-else>
        <!-- #ifdef MP-WEIXIN -->
        <button v-if="channels.wechatMini" open-type="getPhoneNumber" class="primary full" hover-class="club-pressed"
          :disabled="busy||sending" @getphonenumber="loginByWechat">{{busy?'正在验证…':'手机号一键登录'}}</button>
        <!-- #endif -->
        <!-- #ifdef H5 -->
        <button v-if="channels.h5" class="primary full" hover-class="club-pressed"
          :disabled="busy||sending" @tap="loginByH5">{{busy?'正在验证…':'本机号码一键登录'}}</button>
        <!-- #endif -->
        <button v-if="channels.sms&&!showSms" hover-class="club-pressed" class="login-alternative" :disabled="busy"
          @tap="showSms=true">使用短信验证码</button>
        <template v-if="channels.sms&&showSms">
          <view class="form-label">手机号</view>
          <input v-model="phone" class="form-input" type="number" :maxlength="11" :disabled="busy||sending"
            aria-label="手机号" placeholder="请输入手机号" placeholder-class="field-placeholder"/>
          <view class="form-label">验证码</view>
          <view class="sms-code-row">
            <input v-model="code" class="form-input" type="number" :maxlength="6" :disabled="busy"
              aria-label="验证码" placeholder="6 位短信验证码" placeholder-class="field-placeholder" @confirm="loginBySms"/>
            <button hover-class="club-pressed" class="secondary" :disabled="busy||sending||remaining>0" @tap="send">
              {{remaining?remaining+'s 后重发':sending?'发送中…':'获取验证码'}}
            </button>
          </view>
          <view v-if="delivery==='development-outbox'" class="login-notice" role="status">验证码已写入本地联调短信收件箱。</view>
          <button hover-class="club-pressed" :class="fastEnabled?'secondary full':'primary full'"
            :disabled="busy||sending||phone.length!==11||code.length!==6" @tap="loginBySms">
            {{busy?'正在验证…':'验证并登录'}}
          </button>
        </template>
        <button hover-class="club-pressed" class="login-alternative" :disabled="busy||sending"
          @tap="switchMode('password')">使用密码登录</button>
        <view v-if="channels.sms||fastEnabled" class="login-footnote">首次验证手机号后将自动创建账号。</view>
      </template>
      <view v-if="error" class="login-error" role="alert">{{error}}</view>
    </view>
    <!-- #ifdef H5 -->
    <view v-if="icpBeian" class="login-icp">
      <a href="https://beian.miit.gov.cn/" target="_blank" rel="noopener noreferrer">{{icpBeian}}</a>
    </view>
    <!-- #endif -->
  </view>
</template>

<style scoped lang="scss">
@use "../styles/press-feedback";

.sms-login { min-height: 100%; padding: 48px 26px 36px; box-sizing: border-box; display: flex; flex-direction: column; justify-content: center; }
.login-brand { display: flex; align-items: center; gap: 12px; margin-bottom: 48px; font-size: 23px; font-weight: 700; }
.login-brand > text { color: var(--club-primary); font-size: 42px; }
.login-brand > view > text { display: block; letter-spacing: 3px; font-size: 10px; color: var(--club-secondary); margin-top: 6px; }
.login-welcome { font-size: 28px; font-weight: 700; }
.login-form { margin-top: 16px; }
.form-label { display: flex; align-items: center; margin: 18px 0 9px; color: var(--club-text); font-size: 13px; font-weight: 550; }
.form-input { height: 46px; padding: 0 13px; border: 1px solid var(--club-border); border-radius: 10px; color: var(--club-text); background: var(--club-surface); font-size: 16px; }
.primary, .secondary { display: flex; align-items: center; justify-content: center; min-height: 46px; padding: 10px 14px; border-radius: 10px; font-size: 14px; }
.primary { background: var(--club-primary); color: #1b2412; font-weight: 650; }
.secondary { border: 1px solid var(--club-border); background: var(--club-raised); color: var(--club-text); }
.full { width: 100%; margin-top: 16px; }
.login-alternative { min-height: 44px; margin: 8px auto 0; padding: 8px 12px; background: transparent; color: var(--club-purple); font-size: 13px; }
.sms-code-row { display: flex; align-items: stretch; gap: 10px; }
.sms-code-row .form-input { min-width: 0; flex: 1; }
.sms-code-row button { flex-shrink: 0; font-size: 13px; white-space: nowrap; }
.login-notice, .login-error, .login-footnote { margin-top: 14px; font-size: 12px; line-height: 1.7; }
.login-notice { color: var(--club-purple); }
.login-error { color: #f2a3a3; }
.login-footnote { color: var(--club-secondary); text-align: center; }
.login-icp { margin-top: 28px; text-align: center; font-size: 12px; color: var(--club-secondary); }
.login-icp a { color: inherit; text-decoration: none; }
</style>
