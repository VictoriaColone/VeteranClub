<script setup lang="ts">
import {computed,onUnmounted,ref,watch} from 'vue';
import {onShow,onHide,onLoad,onResize} from '@dcloudio/uni-app';
import UniIcons from '@club-ui/uni-icons/uni-icons.vue';
import {accountServiceAvailable,api,useIdentity} from '../../store';
import {accountHeaderStyle,accountPageStyle,getPlatformLayout,isWeixinMiniProgram} from '../../services/platform';
import {currentWechatLoginChannel,openWechatOAuth,requestWechatLoginCode} from '../../services/wechat-login';
const identity=useIdentity(),layout=ref(getPlatformLayout()),phone=ref(''),mode=ref<'reset'|'close'|'bind-wechat'>('reset');
const pageStyle=computed(()=>accountPageStyle(layout.value)),headerStyle=computed(()=>accountHeaderStyle(layout.value));
const loginUnavailable=!accountServiceAvailable;
const code=ref(''),password=ref(''),repeatPassword=ref(''),busy=ref(false),sending=ref(false),remaining=ref(0),error=ref(''),confirmed=ref(false);
const wechatChannel=currentWechatLoginChannel(isWeixinMiniProgram);
const channelKey=isWeixinMiniProgram?'miniProgram':'h5';
const wechatEnabled=ref(false),wechatBound=ref(false),smsEnabled=ref(false);
type LookupState='loading'|'ready'|'failed';
const bindingLoad=ref<LookupState>('loading'),phoneLoad=ref<LookupState>('loading'),phoneError=ref('');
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
  if(!phone.value)return '当前账号未绑定手机号，无法接收验证码。';
  if(!smsEnabled.value)return '此操作需要验证已登记的手机号，短信验证暂未开通。';
  return '';
});
const canRetry=computed(()=>phoneLoad.value==='failed'||(mode.value==='bind-wechat'&&bindingLoad.value==='failed'));
const maskedPhone=computed(()=>phone.value?phone.value.slice(0,3)+'****'+phone.value.slice(-4):phoneLoad.value==='ready'?'未绑定手机号':'—');
let timer:ReturnType<typeof setInterval>|undefined;
let pageRevision=0;
let returnToCheckout=false;
function back(){uni.navigateBack({fail:()=>uni.reLaunch({url:'/pages/index/index'})});}
function clear(){code.value='';password.value='';repeatPassword.value='';confirmed.value=false;}
async function send(){
  if(loginUnavailable||busy.value||sending.value||remaining.value||!phone.value||actionMessage.value)return;sending.value=true;error.value='';
  try{const result=await api.sendSms(phone.value,mode.value);remaining.value=result.retryAfter;if(timer)clearInterval(timer);timer=setInterval(()=>{remaining.value=Math.max(0,remaining.value-1);if(!remaining.value&&timer)clearInterval(timer);},1000);}
  catch(e){error.value=e instanceof Error?e.message:'验证码发送失败';}finally{sending.value=false;}
}
async function submit(){
  if(loginUnavailable||busy.value||sending.value||!phone.value||!/^\d{6}$/.test(code.value)||actionMessage.value)return;
  if(mode.value==='reset'&&password.value!==repeatPassword.value){error.value='两次填写的密码不一致';return;}
  if(mode.value==='close'&&!confirmed.value){error.value='请先确认注销说明';return;}
  if(mode.value==='close'){
    const result=await new Promise<boolean>(resolve=>uni.showModal({title:'确认注销账号',content:'注销后会退出所有设备，清除登录和身份登记信息。历史订单及必要交易记录保留，原有入驻资格不能恢复。',confirmText:'确认注销',cancelText:'暂不注销',success:r=>resolve(r.confirm),fail:()=>resolve(false)}));
    if(!result)return;
  }
  busy.value=true;error.value='';
  try{
    if(mode.value==='bind-wechat'){
      const owner=identity.session?.userId,smsCode=code.value,revision=pageRevision;
      if(wechatChannel==='miniProgram'){
        const loginCode=await requestWechatLoginCode();
        if(revision!==pageRevision||identity.session?.userId!==owner)return;
        await api.bindWechatMiniProgram(loginCode,smsCode);
        if(revision===pageRevision&&identity.session?.userId===owner){
          wechatBound.value=true;clear();
          if(returnToCheckout && getCurrentPages().length>1)uni.navigateBack();
        }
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
watch(mode,()=>{clear();error.value='';});
watch(()=>identity.session?.userId,()=>{wechatEnabled.value=false;wechatBound.value=false;smsEnabled.value=false;bindingLoad.value='loading';phoneLoad.value='loading';phone.value='';clear();mode.value='reset';});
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
    mode.value='bind-wechat';
    returnToCheckout=options?.returnTo==='checkout';
  }
});
onShow(()=>{layout.value=getPlatformLayout();void loadAccount();});
onResize(()=>{layout.value=getPlatformLayout();});
onHide(()=>{pageRevision++;clear();phone.value='';});onUnmounted(()=>{pageRevision++;clear();phone.value='';if(timer)clearInterval(timer);});
</script>

<template>
  <view class="account-subpage" :style="pageStyle">
    <view class="account-subpage-nav" :style="headerStyle">
      <button hover-class="club-pressed" class="account-subpage-back" aria-label="返回我的" @tap="back">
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
          <view v-if="actionMessage" class="account-subpage-group account-subpage-feedback" role="status">
            {{actionMessage}}
            <button v-if="canRetry" class="secondary" hover-class="club-pressed" @tap="loadAccount">重试</button>
          </view>
          <template v-else>
            <view class="account-subpage-group account-subpage-form">
              <view class="account-subpage-heading">{{mode==='reset'?'验证手机，设置新密码':mode==='bind-wechat'?'绑定当前微信':'注销前请确认'}}</view>
              <view class="account-subpage-note" v-if="mode==='reset'">修改后所有设备上的旧登录会失效，需重新登录。</view>
              <view class="account-subpage-note" v-else-if="mode==='bind-wechat'">通过已绑定手机号验证后，可使用当前微信登录同一平台账号。</view>
              <view class="account-subpage-note" v-else>请先处理未完成订单、售后及未结清收益。注销后释放手机号、微信和证件绑定，清除密码及身份资料，历史交易记录保留。重新注册将是新账号，不继承原入驻资格。</view>
              <view class="form-label">短信验证码</view>
              <view class="security-code">
                <input v-model="code" class="form-input" type="number" :maxlength="6" aria-label="短信验证码" placeholder="6位验证码" placeholder-class="field-placeholder"/>
                <button hover-class="club-pressed" class="secondary small" :disabled="busy||sending||remaining>0||!phone" @tap="send">{{remaining?remaining+'s 后重发':sending?'发送中…':'获取验证码'}}</button>
              </view>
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
              <button hover-class="club-pressed" class="primary full" :class="{danger:mode==='close'}" :disabled="busy||!phone||code.length!==6||(mode==='reset'&&(!password||!repeatPassword))||(mode==='close'&&!confirmed)" @tap="submit">{{busy?'正在处理…':mode==='reset'?'重置密码':mode==='bind-wechat'?'绑定微信':'注销账号'}}</button>
            </view>
          </template>
        </template>
      </view>
    </scroll-view>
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
.account-subpage-action > .danger { background: #efaaaa; color: #351616; }
</style>
