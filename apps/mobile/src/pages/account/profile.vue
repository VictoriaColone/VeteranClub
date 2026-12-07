<script setup lang="ts">
import {computed, nextTick, onMounted, onUnmounted, ref, watch} from 'vue';
import {onHide, onLoad, onResize, onShow} from '@dcloudio/uni-app';
import {ApiError, type AccountProfile, type AccountProfileInput} from '@stellar/core';
import UniIcons from '@club-ui/uni-icons/uni-icons.vue';
import ProfileAvatarField from '../../components/ProfileAvatarField.vue';
import {accountServiceAvailable, api, useIdentity} from '../../store';
import {useButtonKeys} from '../../services/button-keys';
import {accountHeaderStyle, accountPageStyle, getPlatformLayout, isWeixinMiniProgram} from '../../services/platform';
import {avatarCanvasId, chooseProfileAvatar, miniAvatar} from '../../services/profile-avatar';
import {currentWechatLoginChannel, openWechatOAuth, requestWechatLoginCode} from '../../services/wechat-login';

const identity=useIdentity();
const layout=ref(getPlatformLayout());
const owner=computed(()=>identity.session?.userId);
const details=ref<AccountProfile|null>(null);
const nickname=ref(''), avatar=ref(''), defaultWechat=ref(''), escortAvatar=ref(''), bio=ref('');
const loading=ref(true), saving=ref(false), selecting=ref<'account'|'escort'|'wechat'|null>(null);
const error=ref(''), nicknameError=ref(''), defaultWechatError=ref(''), loadFailed=ref(false);
const locked=computed(()=>loading.value||saving.value||selecting.value!==null);
const initial=computed(()=>Array.from(nickname.value.trim())[0]||'✳');
const bioLength=computed(()=>Array.from(bio.value.trim()).length);
const dirty=computed(()=>{
  const old=details.value;
  return !!old&&(nickname.value.trim()!==old.nickname.trim()||avatar.value!==old.avatar||
    defaultWechat.value.trim()!==(old.defaultWechat||'').trim()||
    !!old.escort&&(escortAvatar.value!==old.escort.avatar||bio.value.trim()!==old.escort.bio.trim()));
});
let visible=false, disposed=false, generation=0;
useButtonKeys('.profile-editor uni-button[role="button"]');

// WeChat binding state
const wechatChannel=currentWechatLoginChannel(isWeixinMiniProgram);
const channelKey=isWeixinMiniProgram?'miniProgram':'h5';
const wechatLoad=ref<'loading'|'ready'|'failed'>('loading');
const wechatEnabled=ref(false), wechatBound=ref(false), smsEnabled=ref(false), wechatPhoneEnabled=ref(false);
const useSmsForBind=ref(false), focusWechatBind=ref(false);
const bindPhone=ref(''), smsCode=ref(''), smsRemaining=ref(0), smsSending=ref(false), wechatBusy=ref(false);
const wxNickname=ref(''), wxAvatar=ref(''), savedWxNickname=ref(''), savedWxAvatar=ref(''), wechatError=ref('');
const canBindWithWechatPhone=computed(()=>isWeixinMiniProgram&&!wechatBound.value&&wechatEnabled.value&&wechatPhoneEnabled.value);
const usingWechatPhone=computed(()=>canBindWithWechatPhone.value&&!useSmsForBind.value);
const validWxNickname=computed(()=>{const v=wxNickname.value.trim();return !v||Array.from(v).length<=32;});
const hasWxProfileInput=computed(()=>!!wxNickname.value.trim()||!!wxAvatar.value);
const wxProfileChanged=computed(()=>wxNickname.value.trim()!==savedWxNickname.value||wxAvatar.value!==savedWxAvatar.value);
let smsTimer:ReturnType<typeof setInterval>|undefined;

function back(){
  if(saving.value)return;
  uni.navigateBack({fail:()=>uni.reLaunch({url:'/pages/index/index'})});
}
function populate(value:AccountProfile){
  const old=details.value;
  if(!old||nickname.value.trim()===old.nickname.trim())nickname.value=value.nickname;
  if(!old||avatar.value===old.avatar)avatar.value=value.avatar;
  if(!old||defaultWechat.value.trim()===(old.defaultWechat||'').trim())defaultWechat.value=value.defaultWechat||'';
  if(!old?.escort||!value.escort||escortAvatar.value===old.escort.avatar)escortAvatar.value=value.escort?.avatar||'';
  if(!old?.escort||!value.escort||bio.value.trim()===old.escort.bio.trim())bio.value=value.escort?.bio||'';
  details.value=value;
}
function clear(){
  generation++;
  details.value=null;
  nickname.value=avatar.value=defaultWechat.value=escortAvatar.value=bio.value=error.value=nicknameError.value=defaultWechatError.value='';
  selecting.value=null;
  saving.value=false;
  wechatLoad.value='loading';
  wechatEnabled.value=wechatBound.value=smsEnabled.value=wechatPhoneEnabled.value=useSmsForBind.value=wechatBusy.value=false;
  bindPhone.value=smsCode.value=wxNickname.value=wxAvatar.value=savedWxNickname.value=savedWxAvatar.value=wechatError.value='';
}
async function loadWechatState(userId:string,version:number){
  if(!accountServiceAvailable){wechatLoad.value='ready';return;}
  wechatLoad.value='loading';
  wechatError.value='';
  const current=()=>!disposed&&version===generation&&owner.value===userId;
  try{
    const [channels,bindings,contact,phoneChannels]=await Promise.all([
      api.wechatLoginChannels(),
      api.wechatBindings(),
      api.registrationContact().catch(()=>({userId:'',phone:''})),
      api.phoneLoginChannels().catch(()=>({sms:false,h5:false,wechatMini:false})),
    ]);
    if(!current())return;
    const enabled=channels[channelKey];
    const bound=enabled&&bindings[channelKey];
    wechatEnabled.value=enabled;
    wechatBound.value=bound;
    bindPhone.value=contact.userId===userId?contact.phone:'';
    smsEnabled.value=phoneChannels.sms;
    wechatPhoneEnabled.value=phoneChannels.wechatMini;
    if(isWeixinMiniProgram&&bound){
      try{
        const wp=await api.wechatProfile();
        if(!current())return;
        savedWxNickname.value=wp.nickname??'';
        savedWxAvatar.value=wp.avatar??'';
        wxNickname.value=savedWxNickname.value;
        wxAvatar.value=savedWxAvatar.value;
      }catch{/* Non-fatal if profile hasn't been set yet */}
    }
    if(current())wechatLoad.value='ready';
  }catch(cause){
    if(current()){
      wechatLoad.value='failed';
      wechatError.value=cause instanceof Error?cause.message:'微信绑定状态暂时无法读取。';
    }
  }
}
async function load(restore=true){
  const version=++generation;
  loading.value=true;
  loadFailed.value=false;
  error.value='';
  try{
    if(restore&&accountServiceAvailable)await identity.restore();
    if(version!==generation)return;
    if(!owner.value)throw new Error('请先登录，再编辑个人资料。');
    const value=await identity.refreshProfile();
    if(version===generation&&value&&value.userId===owner.value){
      populate(value);
      void loadWechatState(owner.value,version);
    }
  }catch(cause){
    if(version===generation){
      loadFailed.value=true;
      error.value=cause instanceof Error?cause.message:'无法读取资料，请重试。';
    }
  }finally{if(version===generation)loading.value=false;}
}
watch(owner,()=>{
  clear();
  const version=generation;
  void nextTick(()=>{if(visible&&!disposed&&version===generation)void load(false);});
},{flush:'sync'});

async function choose(kind:'account'|'escort'){
  if(locked.value||!details.value||(kind==='escort'&&!details.value.escort))return;
  const userId=owner.value;
  const current=details.value;
  selecting.value=kind;
  error.value='';
  try{
    const value=await chooseProfileAvatar();
    if(!disposed&&details.value===current&&owner.value===userId&&value!==null){
      if(kind==='account')avatar.value=value;
      else escortAvatar.value=value;
    }
  }catch(cause){
    if(!disposed&&owner.value===userId)error.value=cause instanceof Error?cause.message:'图片处理失败，请重试。';
  }finally{if(!disposed&&owner.value===userId)selecting.value=null;}
}
async function save(){
  const old=details.value;
  if(locked.value||!dirty.value||!old||old.userId!==owner.value)return;
  error.value=nicknameError.value=defaultWechatError.value='';
  const name=nickname.value.trim();
  const wechatId=defaultWechat.value.trim();
  if(name!==old.nickname.trim()&&(!name||Array.from(name).length>32)){nicknameError.value='昵称需为 1 至 32 个字。';return;}
  if(wechatId!==(old.defaultWechat||'').trim()&&Array.from(wechatId).length>64){defaultWechatError.value='默认微信号最多 64 个字符。';return;}
  if(old.escort&&bio.value.trim()!==old.escort.bio.trim()&&bioLength.value>200){error.value='个人简介最多可写 200 个字。';return;}
  const input:AccountProfileInput={expectedUserId:old.userId};
  if(name!==old.nickname.trim())input.nickname=name;
  if(avatar.value!==old.avatar)input.avatar=avatar.value;
  if(wechatId!==(old.defaultWechat||'').trim())input.defaultWechat=wechatId;
  if(old.escort){
    const changed:NonNullable<AccountProfileInput['escort']>={};
    if(escortAvatar.value!==old.escort.avatar)changed.avatar=escortAvatar.value;
    if(bio.value.trim()!==old.escort.bio.trim())changed.bio=bio.value.trim();
    if(Object.keys(changed).length)input.escort=changed;
  }
  const version=generation;
  saving.value=true;
  try{
    const result=await api.updateAccountProfile(input);
    if(disposed||version!==generation||!identity.applySavedProfile(result))return;
    saving.value=false;
    uni.showToast({title:'资料已保存',icon:'success'});
    back();
  }catch(cause){
    if(disposed||version!==generation)return;
    if(cause instanceof ApiError&&[401,403,409].includes(cause.code))await load();
    if(!disposed&&old.userId===owner.value)error.value=cause instanceof Error?cause.message:'保存失败，请重试。';
  }finally{if(old.userId===owner.value)saving.value=false;}
}
// #ifdef MP-WEIXIN
async function chooseWechatAvatar(event:{detail?:{avatarUrl?:string}}){
  const path=event.detail?.avatarUrl;
  if(!path||selecting.value!==null||wechatBusy.value)return;
  const version=generation;
  selecting.value='wechat';wechatError.value='';
  try{
    const value=await miniAvatar(path);
    if(!disposed&&version===generation)wxAvatar.value=value;
  }catch(cause){
    if(!disposed&&version===generation)wechatError.value=cause instanceof Error?cause.message:'无法读取微信头像，请重试。';
  }finally{if(!disposed&&version===generation)selecting.value=null;}
}
// #endif
function wxNicknameChanged(event:unknown){
  const value=(event as {detail?:{value?:unknown}}|null)?.detail?.value;
  if(typeof value==='string')wxNickname.value=value;
  wechatError.value='';
}
function wechatProfilePayload(){
  const name=wxNickname.value.trim();
  if(name&&Array.from(name).length>32){
    wechatError.value='微信昵称不能超过 32 个字。';
    return null;
  }
  if(!name&&!wxAvatar.value)return undefined;
  return {...(name?{nickname:name}:{}),...(wxAvatar.value?{avatar:wxAvatar.value}:{})};
}
async function sendBindSms(){
  if(!bindPhone.value||!smsEnabled.value||smsSending.value||smsRemaining.value>0||wechatBusy.value)return;
  smsSending.value=true;wechatError.value='';
  try{
    const result=await api.sendSms(bindPhone.value,'bind-wechat');
    smsRemaining.value=result.retryAfter;
    if(smsTimer)clearInterval(smsTimer);
    smsTimer=setInterval(()=>{smsRemaining.value=Math.max(0,smsRemaining.value-1);if(!smsRemaining.value&&smsTimer)clearInterval(smsTimer);},1000);
  }catch(cause){
    wechatError.value=cause instanceof Error?cause.message:'验证码发送失败';
  }finally{smsSending.value=false;}
}
async function syncPlatformFromWechat(){
  const version=generation,userId=owner.value;
  if(!userId)return;
  const refreshed=await identity.refreshProfile();
  if(!disposed&&version===generation&&refreshed&&refreshed.userId===userId){
    identity.applySavedProfile(refreshed);
    details.value=null;
    populate(refreshed);
  }
}
async function bindMiniProgram(verification:string|{phoneCode:string}){
  const userId=owner.value,version=generation;
  const current=()=>!disposed&&version===generation&&owner.value===userId;
  const payload=wechatProfilePayload();
  if(payload===null)return;
  const loginCode=await requestWechatLoginCode();
  if(!current())return;
  await api.bindWechatMiniProgram(loginCode,verification,payload);
  if(!current())return;
  wechatBound.value=true;
  smsCode.value='';
  savedWxNickname.value=wxNickname.value.trim();
  savedWxAvatar.value=wxAvatar.value;
  await syncPlatformFromWechat();
  if(current())uni.showToast({title:'已绑定当前微信',icon:'success'});
}
// #ifdef MP-WEIXIN
async function bindWithWechatPhone(event:{detail?:{code?:string}}){
  if(wechatBusy.value||smsSending.value||!usingWechatPhone.value)return;
  const phoneCode=event.detail?.code;
  if(!phoneCode){
    wechatError.value=smsEnabled.value?'未获得手机号授权，请重新授权或改用短信验证。':'未获得手机号授权，请重试。';
    useSmsForBind.value=smsEnabled.value;
    return;
  }
  const userId=owner.value,version=generation;
  wechatBusy.value=true;wechatError.value='';
  try{await bindMiniProgram({phoneCode});}
  catch(cause){
    if(disposed||version!==generation||owner.value!==userId)return;
    wechatError.value=cause instanceof Error?cause.message:'微信手机号验证失败，请重试。';
    useSmsForBind.value=smsEnabled.value;
  }finally{if(!disposed&&owner.value===userId)wechatBusy.value=false;}
}
// #endif
async function submitWechatBind(){
  if(wechatBusy.value||smsSending.value||!/^\d{6}$/.test(smsCode.value))return;
  const userId=owner.value,version=generation;
  wechatBusy.value=true;wechatError.value='';
  try{
    if(wechatChannel==='miniProgram'){
      await bindMiniProgram(smsCode.value);
    }else if(wechatChannel==='h5'){
      const {url}=await api.bindWechatH5(smsCode.value);
      if(!disposed&&version===generation&&owner.value===userId)openWechatOAuth(url);
    }
  }catch(cause){
    if(!disposed&&version===generation&&owner.value===userId){
      wechatError.value=cause instanceof Error?cause.message:'绑定失败，请重试。';
    }
  }finally{if(!disposed&&owner.value===userId)wechatBusy.value=false;}
}
async function syncBoundWechatProfile(){
  if(!isWeixinMiniProgram||!wechatBound.value||wechatBusy.value||selecting.value!==null)return;
  const payload=wechatProfilePayload();
  if(!payload)return;
  const userId=owner.value,version=generation;
  wechatBusy.value=true;wechatError.value='';
  try{
    const result=await api.saveWechatProfile(payload);
    if(disposed||version!==generation||owner.value!==userId)return;
    savedWxNickname.value=result.nickname??'';
    savedWxAvatar.value=result.avatar??'';
    wxNickname.value=savedWxNickname.value;
    wxAvatar.value=savedWxAvatar.value;
    await syncPlatformFromWechat();
    if(!disposed&&version===generation&&owner.value===userId)uni.showToast({title:'已同步微信头像和昵称',icon:'success'});
  }catch(cause){
    if(!disposed&&version===generation&&owner.value===userId){
      wechatError.value=cause instanceof Error?cause.message:'同步失败，请重试。';
    }
  }finally{if(!disposed&&owner.value===userId)wechatBusy.value=false;}
}
onLoad(options=>{
  if(options?.mode==='bind-wechat')focusWechatBind.value=true;
});
onShow(()=>{
  visible=true;
  layout.value=getPlatformLayout();
  // Opening the system image picker can hide a mini program. Keep the active draft and picker callback.
  if(!selecting.value&&!saving.value)void load();
});
onHide(()=>{visible=false;});
onResize(()=>{layout.value=getPlatformLayout();});
onUnmounted(()=>{disposed=true;clear();if(smsTimer)clearInterval(smsTimer);});
// #ifdef H5
function recheckBrowserSession(){
  if(!visible||!accountServiceAvailable||selecting.value||saving.value)return;
  if(document.hidden)loading.value=true;
  else void load();
}
onMounted(()=>document.addEventListener('visibilitychange',recheckBrowserSession));
onUnmounted(()=>document.removeEventListener('visibilitychange',recheckBrowserSession));
// #endif
</script>

<template>
  <view class="account-subpage profile-editor" :style="accountPageStyle(layout)">
    <view class="account-subpage-nav" :style="accountHeaderStyle(layout)">
      <button class="account-subpage-back" role="button" :tabindex="saving?-1:0" :disabled="saving" aria-label="返回我的" hover-class="club-pressed" @tap="back">
        <UniIcons type="arrow-left" color="currentColor" :size="22"/>
      </button>
      <view class="account-subpage-title" role="heading" aria-level="1">编辑资料</view>
    </view>
    <scroll-view scroll-y class="account-subpage-scroll" :show-scrollbar="false">
      <view class="account-subpage-body">
        <view v-if="loading" class="account-subpage-feedback" role="status">正在读取资料…</view>
        <view v-else-if="!details||loadFailed" class="account-subpage-feedback">
          <view role="alert">{{error}}</view>
          <button class="profile-secondary" role="button" tabindex="0" hover-class="club-pressed" @tap="load()">重新加载</button>
        </view>
        <template v-else>
          <view class="profile-title" role="heading" aria-level="2">账号资料</view>
          <view class="account-subpage-group profile-card">
            <ProfileAvatarField label="账号头像" :initial="initial" :value="avatar" :disabled="locked" :processing="selecting==='account'" @choose="choose('account')" @remove="avatar=''"/>
            <view class="profile-label">昵称</view>
            <input v-model="nickname" aria-label="昵称" :aria-invalid="!!nicknameError" :disabled="locked" :maxlength="-1" class="profile-input"
              placeholder="填写昵称" placeholder-class="field-placeholder" @input="nicknameError=''"/>
            <view v-if="nicknameError" class="profile-error" role="alert">{{nicknameError}}</view>
            <view class="profile-label">默认微信号</view>
            <input v-model="defaultWechat" aria-label="默认微信号" :aria-invalid="!!defaultWechatError" :disabled="locked" :maxlength="64" class="profile-input"
              placeholder="选填，下单时自动填入联系方式" placeholder-class="field-placeholder" @input="defaultWechatError=''"/>
            <view class="profile-note">下单时联系方式里的微信号会默认使用此处填写的微信号，也可在下单时临时修改。</view>
            <view v-if="defaultWechatError" class="profile-error" role="alert">{{defaultWechatError}}</view>
          </view>
          <template v-if="accountServiceAvailable">
            <view class="profile-title" role="heading" aria-level="2">微信绑定</view>
            <view class="account-subpage-group profile-card" :class="{'profile-card-highlight':focusWechatBind&&!wechatBound}">
              <view v-if="wechatLoad==='loading'" class="profile-note" role="status">正在查询微信绑定状态…</view>
              <template v-else-if="wechatLoad==='failed'">
                <view class="profile-error" role="alert">{{wechatError}}</view>
                <button class="profile-secondary profile-retry" hover-class="club-pressed" @tap="loadWechatState(details.userId,generation)">重试</button>
              </template>
              <template v-else-if="wechatBound">
                <view class="wechat-bound-head">
                  <text class="wechat-bound-badge">已绑定当前微信</text>
                  <text class="profile-note">可使用当前微信直接登录</text>
                </view>
                <!-- #ifdef MP-WEIXIN -->
                <view class="wechat-profile">
                  <button class="wechat-avatar" open-type="chooseAvatar" hover-class="club-pressed" :disabled="wechatBusy||selecting!==null" aria-label="获取微信头像" @chooseavatar="chooseWechatAvatar">
                    <image v-if="wxAvatar" :src="wxAvatar" mode="aspectFill" class="wechat-avatar-image"/>
                    <UniIcons v-else type="person" :size="26" color="#9299aa"/>
                  </button>
                  <input v-model="wxNickname" type="nickname" class="profile-input wechat-nickname" :maxlength="32" :disabled="wechatBusy"
                    aria-label="微信昵称" placeholder="点击获取微信昵称" placeholder-class="field-placeholder"
                    @blur="wxNicknameChanged" @change="wxNicknameChanged"/>
                </view>
                <view class="profile-note">点上方头像或昵称框可获取微信信息，同步后将直接设为平台头像和昵称。</view>
                <view v-if="wechatError" class="profile-error" role="alert">{{wechatError}}</view>
                <button class="profile-secondary profile-sync-btn" hover-class="club-pressed"
                  :disabled="wechatBusy||selecting!==null||!hasWxProfileInput||!validWxNickname||!wxProfileChanged"
                  @tap="syncBoundWechatProfile">{{wechatBusy?'正在同步…':'同步微信头像和昵称到平台'}}</button>
                <!-- #endif -->
              </template>
              <template v-else-if="!wechatEnabled">
                <view class="profile-note" role="status">当前微信绑定通道尚未开通。</view>
              </template>
              <template v-else-if="!wechatChannel">
                <view class="profile-note" role="status">请在微信内打开本站，绑定当前微信账号。</view>
              </template>
              <template v-else>
                <view class="profile-note">{{isWeixinMiniProgram?'获取当前微信头像和昵称并验证手机号后，将自动设为平台头像和昵称，并可使用当前微信登录。':'验证已登记的手机号后将跳转微信授权，自动获取微信头像和昵称并设为平台头像和昵称。'}}</view>
                <!-- #ifdef MP-WEIXIN -->
                <view class="wechat-profile">
                  <button class="wechat-avatar" open-type="chooseAvatar" hover-class="club-pressed" :disabled="wechatBusy||selecting!==null" aria-label="获取微信头像" @chooseavatar="chooseWechatAvatar">
                    <image v-if="wxAvatar" :src="wxAvatar" mode="aspectFill" class="wechat-avatar-image"/>
                    <UniIcons v-else type="person" :size="26" color="#9299aa"/>
                  </button>
                  <input v-model="wxNickname" type="nickname" class="profile-input wechat-nickname" :maxlength="32" :disabled="wechatBusy"
                    aria-label="微信昵称" placeholder="点击获取微信昵称（可选）" placeholder-class="field-placeholder"
                    @blur="wxNicknameChanged" @change="wxNicknameChanged"/>
                </view>
                <!-- #endif -->
                <template v-if="!bindPhone">
                  <view class="profile-error">当前账号尚未登记手机号，无法绑定微信。</view>
                </template>
                <template v-else-if="!smsEnabled&&!canBindWithWechatPhone">
                  <view class="profile-error">当前没有可用的手机验证方式。</view>
                </template>
                <template v-else>
                  <template v-if="!usingWechatPhone">
                    <view class="profile-label">短信验证码</view>
                    <view class="profile-sms-row">
                      <input v-model="smsCode" class="profile-input" type="number" :maxlength="6" aria-label="短信验证码" placeholder="6位验证码" placeholder-class="field-placeholder"/>
                      <button hover-class="club-pressed" class="profile-secondary profile-sms-btn" :disabled="wechatBusy||smsSending||smsRemaining>0" @tap="sendBindSms">
                        {{smsRemaining?smsRemaining+'s 后重发':smsSending?'发送中…':'获取验证码'}}
                      </button>
                    </view>
                  </template>
                  <view v-if="wechatError" class="profile-error" role="alert">{{wechatError}}</view>
                  <!-- #ifdef MP-WEIXIN -->
                  <button v-if="usingWechatPhone" open-type="getPhoneNumber" class="profile-bind-btn" hover-class="club-pressed"
                    :disabled="wechatBusy||smsSending||selecting!==null||!validWxNickname" @getphonenumber="bindWithWechatPhone">
                    {{wechatBusy?'正在验证…':'绑定当前微信'}}
                  </button>
                  <!-- #endif -->
                  <button v-if="!usingWechatPhone" class="profile-bind-btn" hover-class="club-pressed"
                    :disabled="wechatBusy||smsSending||selecting!==null||smsCode.length!==6||!validWxNickname" @tap="submitWechatBind">
                    {{wechatBusy?'正在绑定…':'绑定当前微信'}}
                  </button>
                  <button v-if="canBindWithWechatPhone&&smsEnabled" hover-class="club-pressed" class="profile-link-btn"
                    :disabled="wechatBusy||smsSending" @tap="useSmsForBind=!useSmsForBind;wechatError=''">
                    {{usingWechatPhone?'使用短信验证码':'改用微信手机号授权'}}
                  </button>
                </template>
              </template>
            </view>
          </template>
          <template v-if="details.escort">
            <view class="profile-title" role="heading" aria-level="2">护航公开资料</view>
            <view class="account-subpage-group profile-card">
              <ProfileAvatarField label="护航头像" :initial="initial" :value="escortAvatar" :disabled="locked" :processing="selecting==='escort'" @choose="choose('escort')" @remove="escortAvatar=''"/>
              <view class="profile-label">个人简介</view>
              <textarea v-model="bio" class="profile-textarea" aria-label="个人简介" :disabled="locked" :maxlength="-1"
                :disable-default-padding="true" :cursor-spacing="24" placeholder="介绍擅长的游戏或护航风格" placeholder-class="field-placeholder"/>
              <view class="profile-count" :class="{'profile-error':bioLength>200&&bio.trim()!==details.escort.bio.trim()}">{{bioLength}} / 200</view>
            </view>
          </template>
          <view v-if="error" class="profile-error" role="alert">{{error}}</view>
          <button class="profile-save" role="button" :tabindex="locked||!dirty?-1:0" :disabled="locked||!dirty"
            :aria-disabled="locked||!dirty" :aria-busy="saving" hover-class="club-pressed" @tap="save">{{saving?'正在保存…':'保存资料'}}</button>
        </template>
      </view>
    </scroll-view>
    <!-- #ifdef MP-WEIXIN -->
    <canvas :canvas-id="avatarCanvasId" class="avatar-processing" aria-hidden="true"/>
    <!-- #endif -->
  </view>
</template>

<style scoped lang="scss">
@use "../../styles/account-layout";
.profile-card { padding:16px; }
.profile-card-highlight { border-color:var(--club-primary); }
.profile-title { margin:0 0 10px; font-size:16px; font-weight:650; }
.profile-card + .profile-title { margin-top:22px; }
.profile-label { border-top:1px solid var(--club-border); padding-top:14px; margin-bottom:8px; color:var(--club-text); font-size:14px; font-weight:600; }
.profile-note { margin-top:6px; color:var(--club-secondary); font-size:12px; line-height:1.6; }
.profile-input,.profile-textarea { display:block; width:100%; padding:10px 12px; border:1px solid var(--club-border); border-radius:8px; background:var(--club-bg); color:var(--club-text); font-size:16px; line-height:1.5; }
.profile-input { height:46px; }
.profile-textarea { height:92px; }
.profile-count { margin-top:6px; text-align:right; color:var(--club-secondary); font-size:12px; }
.profile-error { margin-top:8px; color:var(--club-danger); font-size:13px; line-height:1.6; }
.profile-save,.profile-secondary,.profile-bind-btn { display:flex; align-items:center; justify-content:center; min-height:46px; padding:10px 16px; border-radius:10px; font-size:15px; font-weight:650; line-height:1.4; }
.profile-save { width:100%; margin-top:20px; background:var(--club-primary); color:var(--club-bg); }
.profile-bind-btn { width:100%; margin-top:14px; background:var(--club-green-bg); color:var(--club-primary); border:1px solid rgba(217,253,136,.35); }
.profile-sync-btn { width:100%; margin-top:12px; }
.profile-retry { margin-top:10px; }
.profile-sms-row { display:flex; align-items:center; gap:8px; }
.profile-sms-row > input { flex:1; min-width:0; }
.profile-sms-btn { flex-shrink:0; white-space:nowrap; font-size:13px; }
.profile-link-btn { width:100%; min-height:40px; margin-top:6px; color:var(--club-primary); font-size:13px; background:transparent; }
.wechat-bound-head { display:flex; align-items:center; justify-content:space-between; gap:8px; flex-wrap:wrap; }
.wechat-bound-badge { padding:3px 10px; border-radius:999px; background:var(--club-green-bg); color:var(--club-primary); font-size:12px; font-weight:650; }
.wechat-profile { display:flex; align-items:center; gap:12px; margin-top:12px; }
.wechat-avatar { display:flex; flex:0 0 56px; align-items:center; justify-content:center; width:56px; height:56px; padding:0; overflow:hidden; border:1px solid var(--club-border); border-radius:14px; background:var(--club-surface); }
.wechat-avatar-image { width:56px; height:56px; }
.wechat-nickname { flex:1; min-width:0; }
.profile-editor .profile-save[disabled],.profile-editor .profile-bind-btn[disabled],.profile-secondary[disabled],.profile-secondary { background:var(--club-raised); color:var(--club-secondary); opacity:1; }
.avatar-processing { position:fixed; left:-256px; top:0; width:192px; height:192px; pointer-events:none; }
</style>
