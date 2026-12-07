<script setup lang="ts">
import {computed,onUnmounted,ref,watch} from 'vue';
import {onShow,onHide,onLoad,onResize} from '@dcloudio/uni-app';
import UniIcons from '@club-ui/uni-icons/uni-icons.vue';
import {accountServiceAvailable,api,useIdentity} from '../../store';
import {accountHeaderStyle,accountPageStyle,getPlatformLayout,isWeixinMiniProgram} from '../../services/platform';
import {currentWechatLoginChannel,openWechatOAuth,requestWechatLoginCode} from '../../services/wechat-login';
// #ifdef MP-WEIXIN
import {avatarCanvasId,miniAvatar} from '../../services/profile-avatar';
// #endif
const identity=useIdentity(),layout=ref(getPlatformLayout()),phone=ref(''),mode=ref<'reset'|'close'|'bind-wechat'>('reset');
const pageStyle=computed(()=>accountPageStyle(layout.value)),headerStyle=computed(()=>accountHeaderStyle(layout.value));
const loginUnavailable=!accountServiceAvailable;
const code=ref(''),password=ref(''),repeatPassword=ref(''),busy=ref(false),sending=ref(false),remaining=ref(0),error=ref(''),confirmed=ref(false);
const wechatChannel=currentWechatLoginChannel(isWeixinMiniProgram);
const channelKey=isWeixinMiniProgram?'miniProgram':'h5';
const wechatEnabled=ref(false),wechatBound=ref(false),smsEnabled=ref(false);
const wechatPhoneEnabled=ref(false),useSmsForBind=ref(false);
type LookupState='loading'|'ready'|'failed';
const bindingLoad=ref<LookupState>('loading'),phoneLoad=ref<LookupState>('loading'),phoneError=ref('');
// Nickname/avatar come from WeChat's own avatar and nickname components; WeChat never exposes the WeChat ID.
const profileLoad=ref<LookupState>('loading'),nickname=ref(''),avatar=ref(''),savedNickname=ref(''),savedAvatar=ref(''),profileError=ref('');
const avatarBusy=ref(false);
const inWechatMode=computed(()=>mode.value==='bind-wechat');
const boundMiniProfile=computed(()=>isWeixinMiniProgram&&inWechatMode.value&&bindingLoad.value==='ready'&&wechatBound.value);
const needsBindProfile=computed(()=>isWeixinMiniProgram&&inWechatMode.value&&!wechatBound.value);
const canBindWithWechatPhone=computed(()=>needsBindProfile.value&&wechatPhoneEnabled.value);
const usingWechatPhone=computed(()=>canBindWithWechatPhone.value&&!useSmsForBind.value);
const validNickname=computed(()=>{const value=nickname.value.trim();return value.length>=1&&value.length<=32;});
const profileChanged=computed(()=>nickname.value.trim()!==savedNickname.value||avatar.value!==savedAvatar.value);
const actionMessage=computed(()=>{
  if(mode.value==='bind-wechat'){
    if(bindingLoad.value==='loading')return '正在查询微信绑定状态…';
    if(bindingLoad.value==='failed')return '微信绑定状态暂时无法读取。';
    if(wechatBound.value)return '微信已绑定到当前账号';
    if(!wechatEnabled.value)return '当前微信绑定通道尚未开通。';
    if(!wechatChannel)return '请在微信内打开本站，绑定当前微信账号。';
  }
  if(phoneLoad.value==='loading')return '正在检查手机验证方式…';
  if(phoneLoad.value==='failed')return phoneError.value;
  if(!phone.value)return '当前账号尚未登记手机号。';
  if(!smsEnabled.value&&!canBindWithWechatPhone.value)return '此操作需要验证已登记的手机号，当前没有可用的验证方式。';
  return '';
});
const canRetry=computed(()=>phoneLoad.value==='failed'||(mode.value==='bind-wechat'&&bindingLoad.value==='failed'));
const maskedPhone=computed(()=>phone.value?phone.value.slice(0,3)+'****'+phone.value.slice(-4):phoneLoad.value==='ready'?'未绑定手机号':'—');
let timer:ReturnType<typeof setInterval>|undefined;
let pageRevision=0;
let openInBindingMode=false;
function back(){uni.navigateBack({fail:()=>uni.reLaunch({url:'/pages/index/index'})});}
function clear(){code.value='';password.value='';repeatPassword.value='';confirmed.value=false;}
function clearProfile(){
  nickname.value='';avatar.value='';savedNickname.value='';savedAvatar.value='';profileError.value='';profileLoad.value='loading';
}
function profileInput(){
  if(!validNickname.value){
    profileError.value='请点击昵称输入框，使用微信昵称（不超过 32 个字）。';
    return null;
  }
  profileError.value='';
  return {nickname:nickname.value.trim(),...(avatar.value?{avatar:avatar.value}:{})};
}
// #ifdef MP-WEIXIN
async function chooseWechatAvatar(event:{detail?:{avatarUrl?:string}}){
  const path=event.detail?.avatarUrl;
  if(!path||avatarBusy.value)return;
  const revision=pageRevision;
  avatarBusy.value=true;profileError.value='';
  try{
    const value=await miniAvatar(path);
    if(revision===pageRevision)avatar.value=value;
  }catch(cause){
    if(revision===pageRevision)profileError.value=cause instanceof Error?cause.message:'无法读取微信头像，请重试。';
  }finally{avatarBusy.value=false;}
}
// #endif
function nicknameChanged(event:unknown){
  // The WeChat nickname suggestion may only arrive through blur/change events.
  const value=(event as {detail?:{value?:unknown}}|null)?.detail?.value;
  if(typeof value==='string')nickname.value=value;
  profileError.value='';
}
async function loadProfile(current:()=>boolean){
  profileLoad.value='loading';profileError.value='';
  try{
    const result=await api.wechatProfile();
    if(!current())return;
    savedNickname.value=result.nickname??'';
    savedAvatar.value=result.avatar??'';
    nickname.value=savedNickname.value;
    avatar.value=savedAvatar.value;
    profileLoad.value='ready';
  }catch(cause){
    if(!current())return;
    profileLoad.value='failed';
    profileError.value=cause instanceof Error?cause.message:'暂时无法读取微信资料，请重试。';
  }
}
async function saveProfile(){
  if(!boundMiniProfile.value||profileLoad.value!=='ready'||busy.value||sending.value||avatarBusy.value)return;
  const input=profileInput();
  if(!input||!profileChanged.value)return;
  const owner=identity.session?.userId,revision=pageRevision;
  const current=()=>revision===pageRevision&&identity.session?.userId===owner;
  busy.value=true;
  try{
    const result=await api.saveWechatProfile(input);
    if(!current())return;
    savedNickname.value=result.nickname??'';
    savedAvatar.value=result.avatar??'';
    nickname.value=savedNickname.value;
    avatar.value=savedAvatar.value;
    uni.showToast({title:'微信资料已更新',icon:'none'});
  }catch(cause){
    if(current())profileError.value=cause instanceof Error?cause.message:'保存失败，请重试。';
  }finally{busy.value=false;}
}
async function send(){
  if(loginUnavailable||busy.value||sending.value||remaining.value||!phone.value||!smsEnabled.value||actionMessage.value)return;sending.value=true;error.value='';
  try{const result=await api.sendSms(phone.value,mode.value);remaining.value=result.retryAfter;if(timer)clearInterval(timer);timer=setInterval(()=>{remaining.value=Math.max(0,remaining.value-1);if(!remaining.value&&timer)clearInterval(timer);},1000);}
  catch(e){error.value=e instanceof Error?e.message:'验证码发送失败';}finally{sending.value=false;}
}
async function submit(){
  if(loginUnavailable||busy.value||sending.value||!phone.value||!smsEnabled.value||usingWechatPhone.value||!/^\d{6}$/.test(code.value)||actionMessage.value)return;
  const bindProfile=needsBindProfile.value?profileInput():null;
  if(needsBindProfile.value&&!bindProfile)return;
  if(mode.value==='reset'&&password.value!==repeatPassword.value){error.value='两次填写的密码不一致';return;}
  if(mode.value==='close'&&!confirmed.value){error.value='请先确认注销说明';return;}
  if(mode.value==='close'){
    const result=await new Promise<boolean>(resolve=>uni.showModal({title:'确认注销账号',content:'注销后会退出所有设备，清除登录和身份登记信息。历史订单及必要交易记录保留，原有入驻资格不能恢复。',confirmText:'确认注销',cancelText:'暂不注销',success:r=>resolve(r.confirm),fail:()=>resolve(false)}));
    if(!result)return;
  }
  busy.value=true;error.value='';
  try{
    if(mode.value==='bind-wechat'){
      const owner=identity.session?.userId,smsCode=code.value;
      if(wechatChannel==='miniProgram'){
        await bindMiniProgram(smsCode,bindProfile!);
      }else if(wechatChannel==='h5'){
        const {url}=await api.bindWechatH5(smsCode);
        if(identity.session?.userId===owner)openWechatOAuth(url);
      }
      return;
    }
    if(mode.value==='reset')await api.resetUserPassword(phone.value,code.value,password.value);else await api.closeAccount(code.value);
    identity.clear();clear();uni.reLaunch({url:'/pages/index/index'});uni.showToast({title:mode.value==='reset'?'密码已重置，请重新登录':'账号已注销',icon:'none'});
  }
  catch(e){error.value=e instanceof Error?e.message:'操作失败，请重试';}finally{busy.value=false;}
}
async function bindMiniProgram(verification:string|{phoneCode:string},profile:{nickname:string;avatar?:string}){
  const owner=identity.session?.userId,revision=pageRevision;
  const current=()=>revision===pageRevision&&identity.session?.userId===owner;
  const loginCode=await requestWechatLoginCode();
  if(!current())return;
  await api.bindWechatMiniProgram(loginCode,verification,profile);
  if(!current())return;
  wechatBound.value=true;clear();
  savedNickname.value=profile.nickname;
  savedAvatar.value=profile.avatar??'';
  profileLoad.value='ready';
  uni.showToast({title:'已绑定当前微信',icon:'none'});
}
// #ifdef MP-WEIXIN
async function bindWithWechatPhone(event:{detail?:{code?:string}}){
  if(busy.value||sending.value||!usingWechatPhone.value||actionMessage.value)return;
  const profile=profileInput();
  if(!profile)return;
  const phoneCode=event.detail?.code;
  if(!phoneCode){
    error.value=smsEnabled.value?'未获得手机号授权，请重新授权或改用短信验证。':'未获得手机号授权，请重试。';
    useSmsForBind.value=smsEnabled.value;
    return;
  }
  const owner=identity.session?.userId,revision=pageRevision;
  busy.value=true;error.value='';
  try{await bindMiniProgram({phoneCode},profile);}
  catch(cause){
    if(revision!==pageRevision||identity.session?.userId!==owner)return;
    error.value=cause instanceof Error?cause.message:'微信手机号验证失败，请重试。';
    useSmsForBind.value=smsEnabled.value;
  }finally{busy.value=false;}
}
// #endif
watch(mode,()=>{clear();error.value='';useSmsForBind.value=false;});
watch(()=>identity.session?.userId,(userId,previous)=>{
  if(!previous&&userId)return;
  pageRevision++;
  wechatEnabled.value=false;wechatBound.value=false;smsEnabled.value=false;
  wechatPhoneEnabled.value=false;useSmsForBind.value=false;
  bindingLoad.value='loading';phoneLoad.value='loading';phone.value='';
  clear();clearProfile();mode.value=openInBindingMode?'bind-wechat':'reset';
  if(userId)void loadAccount();
});
async function loadAccount(){
  if(loginUnavailable)return;
  bindingLoad.value='loading';
  phoneLoad.value='loading';
  phoneError.value='';
  error.value='';
  const revision=++pageRevision;
  try{
    if(!identity.session&&!await identity.restore())throw new Error('请先返回首页登录');
    if(revision!==pageRevision)return;
    const userId=identity.session?.userId;
    const current=()=>revision===pageRevision&&userId===identity.session?.userId;
    async function loadPhone(){
      try{
        const [contact,channels]=await Promise.all([api.registrationContact(),api.phoneLoginChannels()]);
        if(!current()||contact.userId!==userId)return;
        phone.value=contact.phone;
        smsEnabled.value=channels.sms;
        wechatPhoneEnabled.value=channels.wechatMini;
        phoneLoad.value='ready';
      }catch(e){
        if(current()){
          phoneError.value=e instanceof Error?e.message:'手机验证方式暂时无法读取。';
          phoneLoad.value='failed';
        }
      }
    }
    async function loadWechat(){
      try{
        const channels=await api.wechatLoginChannels();
        const enabled=channels[channelKey];
        const bound=enabled&&(await api.wechatBindings())[channelKey];
        if(!current())return;
        wechatEnabled.value=enabled;
        wechatBound.value=bound;
        bindingLoad.value='ready';
        if(isWeixinMiniProgram&&bound)await loadProfile(current);
      }catch{
        if(current())bindingLoad.value='failed';
      }
    }
    await Promise.all([loadPhone(),loadWechat()]);
  }catch(e){
    if(revision!==pageRevision)return;
    phoneError.value=e instanceof Error?e.message:'账号信息加载失败。';
    phoneLoad.value='failed';
    bindingLoad.value='failed';
  }
}
onLoad(options=>{
  if(isWeixinMiniProgram&&options?.mode==='bind-wechat'){
    openInBindingMode=true;
    mode.value='bind-wechat';
  }
});
onShow(()=>{layout.value=getPlatformLayout();void loadAccount();});
onResize(()=>{layout.value=getPlatformLayout();});
onHide(()=>{
  pageRevision++;clear();phone.value='';
  if(wechatBound.value)clearProfile();
});
onUnmounted(()=>{pageRevision++;clear();clearProfile();phone.value='';if(timer)clearInterval(timer);});
</script>

<template>
  <view class="account-subpage" :style="pageStyle">
    <view class="account-subpage-nav" :style="headerStyle">
      <button hover-class="club-pressed" class="account-subpage-back" aria-label="返回上一页" @tap="back">
        <UniIcons type="arrow-left" :size="22" color="#e9ebf1"/>
      </button>
      <view class="account-subpage-title">账号安全</view>
    </view>
    <scroll-view scroll-y class="account-subpage-scroll" :show-scrollbar="false">
      <view class="account-subpage-body">
        <view v-if="loginUnavailable" class="account-subpage-group account-subpage-feedback">当前预览尚未连接登录服务。</view>
        <template v-else>
          <view class="account-subpage-summary security-summary">
            <view class="account-subpage-icon"><UniIcons type="locked" :size="22" color="#d9fd88"/></view>
            <view>
              <view class="account-subpage-note">绑定手机</view>
              <view class="account-subpage-heading">{{maskedPhone}}</view>
            </view>
          </view>
          <view class="security-modes">
            <button hover-class="club-pressed" :class="{active:mode==='reset'}" :disabled="busy||sending" @tap="mode='reset'">修改密码</button>
            <button hover-class="club-pressed" :class="{active:mode==='bind-wechat'}" :disabled="busy||sending" @tap="mode='bind-wechat'">微信绑定</button>
            <button hover-class="club-pressed" :class="{active:mode==='close'}" :disabled="busy||sending" @tap="mode='close'">注销账号</button>
          </view>
          <template v-if="boundMiniProfile">
            <view class="account-subpage-group account-subpage-form">
              <view class="account-subpage-heading">已绑定当前微信</view>
              <view v-if="profileLoad==='loading'" class="account-subpage-note" role="status">正在读取微信资料…</view>
              <template v-else-if="profileLoad==='failed'">
                <view class="account-subpage-note account-subpage-error" role="alert">{{profileError}}</view>
                <button class="secondary contact-retry" hover-class="club-pressed" @tap="loadAccount">重试</button>
              </template>
              <template v-else>
                <view class="account-subpage-note">{{savedNickname?'可重新获取微信头像和昵称。':'补充微信头像和昵称，便于识别已绑定的微信。'}}</view>
                <!-- #ifdef MP-WEIXIN -->
                <view class="wechat-profile">
                  <button class="wechat-avatar" open-type="chooseAvatar" hover-class="club-pressed" :disabled="busy||avatarBusy" aria-label="获取微信头像" @chooseavatar="chooseWechatAvatar">
                    <image v-if="avatar" :src="avatar" mode="aspectFill" class="wechat-avatar-image"/>
                    <UniIcons v-else type="person" :size="26" color="#9299aa"/>
                  </button>
                  <input v-model="nickname" type="nickname" class="form-input wechat-nickname" :maxlength="32" :disabled="busy"
                    aria-label="微信昵称" placeholder="点击获取微信昵称" placeholder-class="field-placeholder"
                    @blur="nicknameChanged" @change="nicknameChanged"/>
                </view>
                <!-- #endif -->
                <view v-if="profileError" class="account-subpage-note account-subpage-error" role="alert">{{profileError}}</view>
              </template>
            </view>
            <view v-if="profileLoad==='ready'" class="account-subpage-action">
              <button hover-class="club-pressed" class="primary full"
                :disabled="busy||avatarBusy||!validNickname||!profileChanged" @tap="saveProfile">
                {{busy?'正在保存…':'保存微信资料'}}
              </button>
            </view>
          </template>
          <view v-else-if="actionMessage" class="account-subpage-group account-subpage-feedback" role="status">
            {{actionMessage}}
            <button v-if="canRetry" class="secondary" hover-class="club-pressed" @tap="loadAccount">重试</button>
          </view>
          <template v-else>
            <view class="account-subpage-group account-subpage-form">
              <view class="account-subpage-heading">{{mode==='reset'?'验证手机，设置新密码':mode==='bind-wechat'?'绑定当前微信':'注销前请确认'}}</view>
              <view class="account-subpage-note" v-if="mode==='reset'">修改后所有设备上的旧登录会失效，需重新登录。</view>
              <view class="account-subpage-note" v-else-if="mode==='bind-wechat'">{{isWeixinMiniProgram?'获取当前微信的头像和昵称，再验证已登记的手机号。绑定后可使用当前微信登录同一平台账号。':'验证已登记的手机号后，可使用当前微信登录同一平台账号。'}}</view>
              <view class="account-subpage-note" v-else>请先处理未完成订单、售后及未结清收益。注销后释放手机号、微信和证件绑定，清除密码及身份资料，历史交易记录保留。重新注册将是新账号，不继承原入驻资格。</view>
              <!-- #ifdef MP-WEIXIN -->
              <view v-if="needsBindProfile" class="wechat-profile">
                <button class="wechat-avatar" open-type="chooseAvatar" hover-class="club-pressed" :disabled="busy||avatarBusy" aria-label="获取微信头像" @chooseavatar="chooseWechatAvatar">
                  <image v-if="avatar" :src="avatar" mode="aspectFill" class="wechat-avatar-image"/>
                  <UniIcons v-else type="person" :size="26" color="#9299aa"/>
                </button>
                <input v-model="nickname" type="nickname" class="form-input wechat-nickname" :maxlength="32" :disabled="busy"
                  aria-label="微信昵称" placeholder="点击获取微信昵称" placeholder-class="field-placeholder"
                  @blur="nicknameChanged" @change="nicknameChanged"/>
              </view>
              <view v-if="needsBindProfile" class="account-subpage-note">点头像选择「用微信头像」，点昵称框选择微信昵称。</view>
              <view v-if="needsBindProfile&&profileError" class="account-subpage-note account-subpage-error" role="alert">{{profileError}}</view>
              <!-- #endif -->
              <template v-if="!usingWechatPhone">
                <view class="form-label">短信验证码</view>
                <view class="security-code">
                  <input v-model="code" class="form-input" type="number" :maxlength="6" aria-label="短信验证码" placeholder="6位验证码" placeholder-class="field-placeholder"/>
                  <button hover-class="club-pressed" class="secondary small" :disabled="busy||sending||remaining>0||!phone" @tap="send">{{remaining?remaining+'s 后重发':sending?'发送中…':'获取验证码'}}</button>
                </view>
              </template>
              <template v-if="mode==='reset'">
                <view class="form-label">新密码</view>
                <input v-model="password" class="form-input" password :maxlength="72" aria-label="新密码" placeholder="至少8位，包含字母和数字" placeholder-class="field-placeholder"/>
                <view class="form-label">确认密码</view>
                <input v-model="repeatPassword" class="form-input" password :maxlength="72" aria-label="确认密码" placeholder="再次填写新密码" placeholder-class="field-placeholder"/>
              </template>
              <button hover-class="club-pressed" v-if="mode==='close'" class="account-subpage-consent" role="checkbox" :aria-checked="confirmed" :disabled="busy" @tap="confirmed=!confirmed">
                <text class="account-subpage-check" :class="{checked:confirmed}">{{confirmed?'✓':''}}</text><text>我已阅读并确认注销说明</text>
              </button>
              <view v-if="error" class="account-subpage-note account-subpage-error" role="alert">{{error}}</view>
            </view>
            <view class="account-subpage-action">
              <!-- #ifdef MP-WEIXIN -->
              <button v-if="usingWechatPhone" open-type="getPhoneNumber" class="primary full" hover-class="club-pressed"
                :disabled="busy||sending||avatarBusy||!validNickname" @getphonenumber="bindWithWechatPhone">
                {{busy?'正在验证…':'授权手机号并绑定'}}
              </button>
              <!-- #endif -->
              <button v-if="!usingWechatPhone" hover-class="club-pressed" class="primary full" :class="{danger:mode==='close'}"
                :disabled="busy||sending||!phone||code.length!==6||(mode==='reset'&&(!password||!repeatPassword))||(mode==='close'&&!confirmed)||(needsBindProfile&&(!validNickname||avatarBusy))"
                @tap="submit">{{busy?'正在处理…':mode==='reset'?'重置密码':mode==='bind-wechat'?'绑定微信':'注销账号'}}</button>
              <button v-if="canBindWithWechatPhone&&smsEnabled" hover-class="club-pressed" class="security-verification-alternative"
                :disabled="busy||sending" @tap="useSmsForBind=!useSmsForBind;error=''">
                {{usingWechatPhone?'使用短信验证码':'改用微信手机号授权'}}
              </button>
            </view>
          </template>
        </template>
      </view>
    </scroll-view>
    <!-- #ifdef MP-WEIXIN -->
    <canvas :canvas-id="avatarCanvasId" class="avatar-processing" aria-hidden="true"/>
    <!-- #endif -->
  </view>
</template>

<style lang="scss">@import "../../styles/mobile.scss";</style>
<style scoped lang="scss">
@use "../../styles/account-layout";

.security-summary { align-items: center; }
.security-modes { display: flex; gap: 6px; margin-bottom: 16px; padding: 4px; border: 1px solid var(--club-border); border-radius: var(--club-radius-sm); background: var(--club-surface); }
.security-modes > button { flex: 1; min-height: 40px; padding: 7px 5px; border-radius: 8px; color: var(--club-secondary); font-size: 13px; white-space: nowrap; }
.security-modes > button.active { background: var(--club-green-bg); color: var(--club-primary); font-weight: 650; }
.security-code { display: flex; align-items: center; gap: 8px; }
.security-code > input { flex: 1; min-width: 0; }
.security-code > button { flex-shrink: 0; white-space: nowrap; }
.contact-retry { min-height: 44px; margin-top: 8px; }
.wechat-profile { display: flex; align-items: center; gap: 12px; margin-top: 4px; }
.wechat-avatar { display: flex; flex: 0 0 56px; align-items: center; justify-content: center; width: 56px; height: 56px; padding: 0; overflow: hidden; border: 1px solid var(--club-border); border-radius: 14px; background: var(--club-surface); }
.wechat-avatar-image { width: 56px; height: 56px; }
.wechat-nickname { flex: 1; min-width: 0; }
.avatar-processing { position: fixed; left: -9999px; top: 0; width: 192px; height: 192px; }
.security-verification-alternative { width: 100%; min-height: 44px; margin-top: 8px; color: var(--club-primary); font-size: 14px; }
.account-subpage-action > .danger { background: #efaaaa; color: #351616; }
</style>
