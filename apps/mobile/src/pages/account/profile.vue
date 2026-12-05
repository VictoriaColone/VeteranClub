<script setup lang="ts">
import {computed, nextTick, onMounted, onUnmounted, ref, watch} from 'vue';
import {onHide, onResize, onShow} from '@dcloudio/uni-app';
import {ApiError, type AccountProfile, type AccountProfileInput} from '@stellar/core';
import UniIcons from '@club-ui/uni-icons/uni-icons.vue';
import ProfileAvatarField from '../../components/ProfileAvatarField.vue';
import {accountServiceAvailable, api, useIdentity} from '../../store';
import {useButtonKeys} from '../../services/button-keys';
import {accountHeaderStyle, accountPageStyle, getPlatformLayout} from '../../services/platform';
import {avatarCanvasId, chooseProfileAvatar} from '../../services/profile-avatar';

const identity=useIdentity();
const layout=ref(getPlatformLayout());
const owner=computed(()=>identity.session?.userId);
const details=ref<AccountProfile|null>(null);
const nickname=ref(''), avatar=ref(''), escortAvatar=ref(''), bio=ref('');
const loading=ref(true), saving=ref(false), selecting=ref<'account'|'escort'|null>(null);
const error=ref(''), nicknameError=ref(''), loadFailed=ref(false);
const locked=computed(()=>loading.value||saving.value||selecting.value!==null);
const initial=computed(()=>Array.from(nickname.value.trim())[0]||'✳');
const bioLength=computed(()=>Array.from(bio.value.trim()).length);
const dirty=computed(()=>{
  const old=details.value;
  return !!old&&(nickname.value.trim()!==old.nickname.trim()||avatar.value!==old.avatar||
    !!old.escort&&(escortAvatar.value!==old.escort.avatar||bio.value.trim()!==old.escort.bio.trim()));
});
let visible=false, disposed=false, generation=0;
useButtonKeys('.profile-editor uni-button[role="button"]');

function back(){
  if(saving.value)return;
  uni.navigateBack({fail:()=>uni.reLaunch({url:'/pages/index/index'})});
}
function populate(value:AccountProfile){
  const old=details.value;
  if(!old||nickname.value.trim()===old.nickname.trim())nickname.value=value.nickname;
  if(!old||avatar.value===old.avatar)avatar.value=value.avatar;
  if(!old?.escort||!value.escort||escortAvatar.value===old.escort.avatar)escortAvatar.value=value.escort?.avatar||'';
  if(!old?.escort||!value.escort||bio.value.trim()===old.escort.bio.trim())bio.value=value.escort?.bio||'';
  details.value=value;
}
function clear(){
  generation++;
  details.value=null;
  nickname.value=avatar.value=escortAvatar.value=bio.value=error.value=nicknameError.value='';
  selecting.value=null;
  saving.value=false;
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
    if(version===generation&&value&&value.userId===owner.value)populate(value);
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
  error.value=nicknameError.value='';
  const name=nickname.value.trim();
  if(name!==old.nickname.trim()&&(!name||Array.from(name).length>32)){nicknameError.value='昵称需为 1 至 32 个字。';return;}
  if(old.escort&&bio.value.trim()!==old.escort.bio.trim()&&bioLength.value>200){error.value='个人简介最多可写 200 个字。';return;}
  const input:AccountProfileInput={expectedUserId:old.userId};
  if(name!==old.nickname.trim())input.nickname=name;
  if(avatar.value!==old.avatar)input.avatar=avatar.value;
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
onShow(()=>{
  visible=true;
  layout.value=getPlatformLayout();
  // Opening the system image picker can hide a mini program. Keep the active draft and picker callback.
  if(!selecting.value&&!saving.value)void load();
});
onHide(()=>{visible=false;});
onResize(()=>{layout.value=getPlatformLayout();});
onUnmounted(()=>{disposed=true;clear();});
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
          </view>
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
.profile-title { margin:0 0 10px; font-size:16px; font-weight:650; }
.profile-card + .profile-title { margin-top:22px; }
.profile-label { border-top:1px solid var(--club-border); padding-top:14px; margin-bottom:8px; color:var(--club-text); font-size:14px; font-weight:600; }
.profile-input,.profile-textarea { display:block; width:100%; padding:10px 12px; border:1px solid var(--club-border); border-radius:8px; background:var(--club-bg); color:var(--club-text); font-size:16px; line-height:1.5; }
.profile-input { height:46px; }
.profile-textarea { height:92px; }
.profile-count { margin-top:6px; text-align:right; color:var(--club-secondary); font-size:12px; }
.profile-error { margin-top:8px; color:var(--club-danger); font-size:13px; line-height:1.6; }
.profile-save,.profile-secondary { display:flex; align-items:center; justify-content:center; min-height:46px; padding:10px 16px; border-radius:10px; font-size:15px; font-weight:650; line-height:1.4; }
.profile-save { width:100%; margin-top:20px; background:var(--club-primary); color:var(--club-bg); }
.profile-editor .profile-save[disabled],.profile-secondary { background:var(--club-raised); color:var(--club-secondary); opacity:1; }
.avatar-processing { position:fixed; left:-256px; top:0; width:192px; height:192px; pointer-events:none; }
</style>
