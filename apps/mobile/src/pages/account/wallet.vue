<script setup lang="ts">
import {computed,ref,onUnmounted,watch} from 'vue';
import {onShow,onHide,onResize} from '@dcloudio/uni-app';
import UniIcons from '@club-ui/uni-icons/uni-icons.vue';
import BankSelector from '../../components/BankSelector.vue';
import {accountServiceAvailable,api,useIdentity} from '../../store';
import {accountHeaderStyle,accountPageStyle,getPlatformLayout,isWeixinMiniProgram} from '../../services/platform';
import {cashAmount} from '../../services/mobile-amounts';
// #ifdef MP-WEIXIN
import {httpMode} from '../../store';
import {requestWechatLoginCode} from '../../services/wechat-login';
// #endif
import {ApiError,money,requestKey,type MemberWallet} from '@stellar/core';
const identity=useIdentity(),layout=ref(getPlatformLayout()),wallet=ref<MemberWallet|null>(null),error=ref(''),busy=ref(false),loading=ref(true),sheet=ref<'bank'|'withdraw'|'withdraw-wechat'|null>(null);
const pageStyle=computed(()=>accountPageStyle(layout.value)),headerStyle=computed(()=>accountHeaderStyle(layout.value));
const sheetStyle=computed(()=>layout.value?{height:layout.value.sheetHeight+'px'}:{});
const demoMode=!accountServiceAvailable;
const holder=ref(''),bankName=ref(''),bankNumber=ref(''),password=ref(''),amount=ref(''),bankConsent=ref(false);
const memberUnavailable=ref(false);
const pendingUnlock=computed(()=>(wallet.value?.pending??0)+(wallet.value?.virtualPending??0));
const cashBalance=computed(()=>(wallet.value?.available??0)+pendingUnlock.value);
const holdTip=ref(false);
const bankHint=computed(()=>{
  const bank=wallet.value?.bank;
  if(!bank)return '绑定本人的收款银行卡';
  return bank.bankName+' · 尾号'+bank.lastFour+' · '+(bank.verification==='verified'?'已核验':'待实名核验');
});
const bankCheck=ref<'loading'|'ready'|'disabled'|'error'>('loading');
const bankFormAvailable=computed(()=>bankCheck.value==='ready');
const canSubmit=computed(()=>{
  if(busy.value || !password.value || !sheet.value)return false;
  if(sheet.value==='withdraw')return wallet.value?.bank?.verification==='verified';
  if(sheet.value==='withdraw-wechat')return !!wallet.value?.wechatQrConfigured;
  return bankFormAvailable.value && bankConsent.value && !!holder.value.trim()
    && !!bankName.value && /^\d{16,19}$/.test(bankNumber.value.replace(/\s/g,''));
});
let bankRevision=0, walletRevision=0, submitRevision=0;
// #ifdef MP-WEIXIN
const coinBalance=ref<number|null>(null),coinHint=ref('正在查询');
let coinRevision=0;
async function loadCoins(userId:string){
  const revision=++coinRevision;
  const current=()=>alive && revision===coinRevision && identity.session?.userId===userId;
  coinBalance.value=null;
  coinHint.value='正在查询';
  if(!httpMode){coinHint.value='金币钱包未开放';return;}
  try{
    const capability=await api.wechatCoinWalletCapability();
    if(!current())return;
    if(!capability.enabled){coinHint.value='金币钱包未开放';return;}
    const binding=await api.wechatBindings();
    if(!current())return;
    if(!binding.miniProgram){coinHint.value='绑定微信后可查看';return;}
    const loginCode=await requestWechatLoginCode();
    if(!current())return;
    const result=await api.wechatCoinWalletBalance(loginCode);
    if(!current())return;
    if(!Number.isSafeInteger(result.balanceCoins)||result.balanceCoins<0)throw new Error();
    coinBalance.value=result.balanceCoins;
    coinHint.value='';
  }catch(cause){
    if(current())coinHint.value=cause instanceof ApiError&&cause.code===404?'金币钱包未开放':'暂时无法查询';
  }
}
function openRecharge(){uni.navigateTo({url:'/pages/account/coin-recharge'});}
// #endif
function canAccessWallet(){
  if(wallet.value)return true;
  uni.showToast({title:memberUnavailable.value?'此功能仅供俱乐部成员使用':(!identity.session&&!loading.value?'请先登录':error.value||'钱包加载中，请稍候'),icon:'none'});
  return false;
}
// #ifdef MP-WEIXIN
function openHistory(kind:'withdrawals'|'entries'){
  if(canAccessWallet())uni.navigateTo({url:'/pages/account/wallet-'+kind});
}
// #endif
async function checkBankService(){
  const revision=++bankRevision, owner=identity.session?.userId;
  bankCheck.value='loading';
  try{
    const value=await api.walletBankVerification();
    if(revision===bankRevision && owner===identity.session?.userId)bankCheck.value=value.enabled?'ready':'disabled';
  }catch(cause){
    if(revision===bankRevision && owner===identity.session?.userId){
      bankCheck.value=cause instanceof ApiError && cause.code===404?'disabled':'error';
    }
  }
}
function openBank(){
  if(busy.value || !canAccessWallet())return;
  if(demoMode){uni.showToast({title:'演示钱包无法绑定银行卡',icon:'none'});return;}
  clear();
  error.value='';
  sheet.value='bank';
  void checkBankService();
}
function openWithdraw(){
  if(busy.value || !canAccessWallet())return;
  if(demoMode){uni.showToast({title:'演示钱包无法提现',icon:'none'});return;}
  if(wallet.value?.bank?.verification!=='verified'){openBank();return;}
  if(wallet.value.available<100){uni.showToast({title:'可提现金额不足 1 元',icon:'none'});return;}
  clear();
  error.value='';
  sheet.value='withdraw';
}
function openWechatWithdraw(){
  if(busy.value || !canAccessWallet())return;
  if(demoMode){uni.showToast({title:'演示钱包无法提现',icon:'none'});return;}
  if(!wallet.value?.wechatQrConfigured)return;
  if(wallet.value.available<100){uni.showToast({title:'可提现金额不足 1 元',icon:'none'});return;}
  clear();
  error.value='';
  sheet.value='withdraw-wechat';
}
let timer:ReturnType<typeof setTimeout>|undefined,alive=false,key=requestKey(),keySignature='';
function clear(){holder.value='';bankName.value='';bankNumber.value='';password.value='';amount.value='';bankConsent.value=false;}
function close(){
  bankRevision++;submitRevision++;
  holdTip.value=false;sheet.value=null;busy.value=false;clear();
}
function back(){uni.navigateBack({fail:()=>uni.reLaunch({url:'/pages/index/index'})});}
async function load(silent=false){
  const revision=++walletRevision;
  if(!silent){loading.value=true;wallet.value=null;memberUnavailable.value=false;}
  let owner:string|undefined;
  try{
    if(!identity.session)await identity.restore();
    if(!alive||revision!==walletRevision)return;
    owner=identity.session?.userId;
    // #ifdef MP-WEIXIN
    if(owner&&!silent)void loadCoins(owner);
    if(!owner){coinBalance.value=null;coinHint.value='登录后可查看';}
    // #endif
    if(!owner)throw new Error('请先返回首页登录');
    const profile=await identity.refreshProfile();
    if(!alive || revision!==walletRevision || owner!==identity.session?.userId)return;
    if(!profile || profile.userId!==owner || !profile.escort){
      wallet.value=null;memberUnavailable.value=true;error.value='';close();return;
    }
    const value=await api.memberWallet();
    if(alive && revision===walletRevision && identity.session?.userId===owner){
      wallet.value=value;memberUnavailable.value=false;error.value='';
    }
  }catch(e){
    if(!alive || revision!==walletRevision || owner!==identity.session?.userId)return;
    if(e instanceof ApiError && e.code===403){
      wallet.value=null;memberUnavailable.value=true;error.value='';close();
    }else{
      memberUnavailable.value=false;
      if(e instanceof ApiError && (e.code===401||e.code===403))wallet.value=null;
      error.value=e instanceof Error?e.message:'钱包加载失败';
    }
  }finally{
    if(alive && revision===walletRevision)loading.value=false;
  }
}
function schedule(){clearTimeout(timer);if(alive)timer=setTimeout(async()=>{if(!sheet.value&&!busy.value&&!memberUnavailable.value)await load(true);schedule();},30000);}
async function submit(){
  const owner=identity.session?.userId, action=sheet.value;
  if(!alive || !owner || demoMode || !action || !canSubmit.value)return;
  const revision=++submitRevision;
  const current=()=>alive && revision===submitRevision && owner===identity.session?.userId && sheet.value===action;
  busy.value=true;
  error.value='';
  try{
    if(action==='bank'){
      const bank=await api.saveVerifiedBank({
        holder:holder.value.trim(),bankName:bankName.value.trim(),bankNumber:bankNumber.value.replace(/\s/g,''),
        password:password.value,consent:bankConsent.value,
      });
      if(bank?.verification!=='verified')throw new Error('银行卡核验尚未通过，请核对信息后重试。');
    }else{
      const value=amount.value.trim();
      if(!/^\d+(\.\d{1,2})?$/.test(value))throw new Error('请输入最多两位小数的提现金额');
      const cents=Math.round(Number(value)*100);
      if(!Number.isSafeInteger(cents)||cents<100||cents>5000000)throw new Error('单次提现范围为1至50000元');
      if(!wallet.value||cents>wallet.value.available)throw new Error('提现金额超过可提现余额');
      const channel=action==='withdraw-wechat'?'wechat_qr':'bank';
      const sig=channel+':'+cents;
      if(sig!==keySignature){key=requestKey();keySignature=sig;}
      await api.withdraw(cents,password.value,key,channel);
      if(!current())return;
      key=requestKey();keySignature='';
    }
    if(!current())return;
    close();
    uni.showToast({title:action==='bank'?'银行卡已绑定':'已提交',icon:'success'});
    await load(true);
  }catch(e){
    if(current())error.value=e instanceof Error?e.message:'操作失败，请重试';
  }finally{
    if(revision===submitRevision){password.value='';busy.value=false;}
  }
}
watch(()=>identity.session?.userId,(owner,previous)=>{
  close();wallet.value=null;memberUnavailable.value=false;error.value='';key=requestKey();keySignature='';
  // #ifdef MP-WEIXIN
  coinRevision++;coinBalance.value=null;coinHint.value=owner?'正在查询':'登录后可查看';
  // #endif
  if(alive && previous && owner)void load();
},{flush:'sync'});
onShow(()=>{alive=true;layout.value=getPlatformLayout();void load();schedule();});
onResize(()=>{layout.value=getPlatformLayout();});
onHide(()=>{alive=false;clearTimeout(timer);close();});onUnmounted(()=>{alive=false;clearTimeout(timer);close();});
</script>
<template>
  <view class="account-subpage" :style="pageStyle">
    <view class="account-subpage-nav" :style="headerStyle">
      <button hover-class="club-pressed" class="account-subpage-back" aria-label="返回我的" @tap="back">
        <UniIcons type="arrow-left" :size="22" color="#e9ebf1"/>
      </button>
      <view class="account-subpage-title">我的钱包</view>
    </view>

    <scroll-view class="account-subpage-scroll" :scroll-y="!sheet" :show-scrollbar="false">
      <view class="account-subpage-body">
        <view v-if="wallet||isWeixinMiniProgram" class="wallet-balances" :class="{'wallet-balances-member':!!wallet}">
          <view v-if="wallet" class="wallet-balance">
            <view class="wallet-balance-head">
              <text>余额</text>
              <button hover-class="club-pressed" class="wallet-refresh" aria-label="刷新钱包" :disabled="busy||loading" @tap="load()">
                <UniIcons type="refresh" :size="18" color="#c4cbb6"/>
              </button>
            </view>
            <view class="wallet-number"><text>{{money(cashBalance)}}</text><text class="wallet-unit">元</text></view>
            <view v-if="demoMode" class="wallet-balance-note">演示余额</view>
          </view>
          <!-- #ifdef MP-WEIXIN -->
          <view class="wallet-balance wallet-coins">
            <view class="wallet-balance-head"><text>金币</text></view>
            <view class="wallet-number"><text>{{coinBalance===null?'—':coinBalance}}</text><text class="wallet-unit">金币</text></view>
            <view v-if="coinHint" class="wallet-balance-note" role="status">{{coinHint}}</view>
          </view>
          <!-- #endif -->
        </view>
        <view v-if="wallet&&(!isWeixinMiniProgram||!demoMode||wallet.simulation)" class="account-subpage-group wallet-breakdown">
          <!-- #ifdef MP-WEIXIN -->
          <view class="account-subpage-heading wallet-breakdown-title">余额明细</view>
          <!-- #endif -->
          <view v-if="!demoMode" class="wallet-breakdown-row"><text>可提现</text><text>{{cashAmount(wallet.available)}}</text></view>
          <view v-if="!demoMode" class="wallet-breakdown-row">
            <view class="pending-label">
              <text>待解冻</text>
              <view
                class="pending-help"
                role="button"
                tabindex="0"
                aria-label="查看待解冻说明：微信核验耗时：虚拟支付3天，微信支付1天"
                @touchstart="holdTip=true"
                @touchend="holdTip=false"
                @touchcancel="holdTip=false"
                @mousedown="holdTip=true"
                @mouseup="holdTip=false"
                @mouseleave="holdTip=false"
                @focus="holdTip=true"
                @blur="holdTip=false"
              >
                <UniIcons type="help" :size="16" color="#9299aa"/>
              </view>
              <view v-if="holdTip" class="pending-bubble" role="tooltip">
                <text>微信核验耗时：虚拟支付3天，微信支付1天</text>
                <view class="pending-bubble-arrow"/>
              </view>
            </view>
            <text>{{cashAmount(pendingUnlock)}}</text>
          </view>
          <view v-if="wallet.simulation" class="wallet-breakdown-row">
            <text>模拟收入</text><text>{{cashAmount(wallet.simulation)}}</text>
          </view>
          <view v-if="wallet.simulation" class="account-subpage-note">模拟收入仅供验收。</view>
        </view>
        <view v-if="wallet||isWeixinMiniProgram" class="account-subpage-group wallet-actions">
          <button v-if="wallet" hover-class="club-pressed" class="wallet-bank" @tap="openBank">
            <view class="wallet-bank-icon"><UniIcons type="wallet" :size="21" color="#bdb5f5"/></view>
            <view class="wallet-bank-copy"><text>银行卡</text><text class="account-subpage-note">{{bankHint}}</text></view>
            <UniIcons type="arrow-right" :size="16" color="#9299aa"/>
          </button>
          <button v-if="wallet" hover-class="club-pressed" class="wallet-bank" @tap="openWithdraw">
            <view class="wallet-bank-icon wallet-income-icon"><UniIcons type="paperplane" :size="20" color="#d0e6a4"/></view>
            <view class="wallet-bank-copy"><text>余额提现</text><text class="account-subpage-note">提现至已核验的本人银行卡</text></view>
            <UniIcons type="arrow-right" :size="16" color="#9299aa"/>
          </button>
          <button v-if="wallet&&wallet.wechatQrConfigured" hover-class="club-pressed" class="wallet-bank" @tap="openWechatWithdraw">
            <view class="wallet-bank-icon wallet-wechat-icon"><UniIcons type="weixin" :size="20" color="#72e2a0"/></view>
            <view class="wallet-bank-copy"><text>提现到微信</text><text class="account-subpage-note">由平台财务转账至已登记收款码</text></view>
            <UniIcons type="arrow-right" :size="16" color="#9299aa"/>
          </button>
          <!-- #ifdef MP-WEIXIN -->
          <button hover-class="club-pressed" class="wallet-bank" @tap="openRecharge">
            <view class="wallet-bank-icon wallet-coin-icon"><UniIcons type="plusempty" :size="20" color="#f1cb83"/></view>
            <view class="wallet-bank-copy"><text>金币充值</text><text class="account-subpage-note">1 元兑换 1 金币</text></view>
            <UniIcons type="arrow-right" :size="16" color="#9299aa"/>
          </button>
          <!-- #endif -->
        </view>
        <!-- #ifdef MP-WEIXIN -->
        <view v-if="wallet" class="account-subpage-group history-links">
          <button class="wallet-link" hover-class="club-pressed" @tap="openHistory('withdrawals')">提现记录<UniIcons type="arrow-right" :size="16" color="#9299aa"/></button>
          <button class="wallet-link" hover-class="club-pressed" @tap="openHistory('entries')">收支明细<UniIcons type="arrow-right" :size="16" color="#9299aa"/></button>
        </view>
        <!-- #endif -->
        <!-- #ifdef H5 -->
        <view v-if="loading&&!wallet" class="account-subpage-feedback" role="status">正在查询钱包资格…</view>
        <view v-else-if="memberUnavailable" class="account-subpage-feedback" role="status">我的钱包仅对已取得服务资格的成员开放。</view>
        <!-- #endif -->
        <view v-if="error&&!sheet" class="account-subpage-feedback account-subpage-error" role="alert">
          {{error}}<button hover-class="club-pressed" v-if="!wallet" class="secondary small" @tap="load()">重新加载</button>
        </view>
      </view>
    </scroll-view>

    <view v-if="!demoMode&&sheet" class="wallet-mask">
      <view class="wallet-backdrop" @tap="!busy&&close()" @touchmove.stop.prevent/>
      <view class="wallet-sheet" :style="sheetStyle" role="dialog" :aria-label="sheet==='bank'?'收款银行卡':sheet==='withdraw-wechat'?'提现到微信':'申请提现'">
        <view class="wallet-sheet-handle"/>
        <view class="wallet-sheet-head">
          <text class="account-subpage-heading">{{sheet==='bank'?'收款银行卡':sheet==='withdraw-wechat'?'提现到微信':'申请提现'}}</text>
          <button hover-class="club-pressed" class="wallet-close" aria-label="关闭" :disabled="busy" @tap="close">×</button>
        </view>
        <scroll-view scroll-y class="wallet-form" :show-scrollbar="false">
          <view class="account-subpage-form wallet-fields">
            <template v-if="sheet==='bank' && bankFormAvailable">
              <view class="form-label">收款人姓名</view>
              <input v-model="holder" class="form-input" aria-label="收款人姓名" placeholder="与实名认证填写姓名一致" placeholder-class="field-placeholder" :maxlength="60" :disabled="busy"/>
              <view class="form-label">开户银行</view>
              <BankSelector v-model="bankName" :disabled="busy"/>
              <view class="form-label">银行卡号</view>
              <input v-model="bankNumber" class="form-input" aria-label="银行卡号" type="number" placeholder="本人银行卡号码" placeholder-class="field-placeholder" :maxlength="23" :disabled="busy"/>
              <view class="account-subpage-note">绑定后只显示卡号尾号。</view>
            </template>
            <view v-else-if="sheet==='bank'" class="account-subpage-feedback" role="status">
              {{bankCheck==='loading'?'正在查询银行卡核验服务…':bankCheck==='disabled'?'银行卡实名核验尚未开通，暂时无法绑定银行卡。':'银行卡核验服务状态暂时无法读取。'}}
              <button v-if="bankCheck==='error'" class="secondary small" hover-class="club-pressed" @tap="checkBankService">重新查询</button>
            </view>
            <template v-else>
              <view class="form-label">提现金额（元）</view>
              <input v-model="amount" class="form-input" aria-label="提现金额" type="digit" :maxlength="9" placeholder="最低1元，不超过可提现余额" placeholder-class="field-placeholder" :disabled="busy"/>
              <view class="account-subpage-note">{{sheet==='withdraw-wechat'?'可提现 '+cashAmount(wallet?.available||0)+'，提交后冻结相应金额，由平台财务核对后转账至微信。':'可提现 '+cashAmount(wallet?.available||0)+'，提交后冻结相应金额。状态不明时请勿重复发起不同金额的申请。'}}</view>
            </template>
            <template v-if="sheet!=='bank'||bankFormAvailable">
              <view class="form-label">登录密码</view>
              <input v-model="password" class="form-input" aria-label="登录密码" password :maxlength="72" :disabled="busy" placeholder="验证本人操作" placeholder-class="field-placeholder"/>
              <view class="account-subpage-note">尚未设置密码，请先前往我的 → 账号安全。</view>
            </template>
            <view v-if="sheet==='bank'&&bankFormAvailable" class="wallet-consent">
              <view id="wallet-consent-description" class="account-subpage-note">姓名、已登记的身份证号和银行卡号将提交至阿里云核验，核验通过的银行卡用于报酬结算。</view>
              <button hover-class="club-pressed" class="account-subpage-consent" tabindex="0" role="checkbox" :aria-checked="bankConsent" aria-describedby="wallet-consent-description" :disabled="busy" @tap="bankConsent=!bankConsent">
                <view aria-hidden="true" class="account-subpage-check" :class="{checked:bankConsent}">{{bankConsent?'✓':''}}</view>
                <text>我同意将本人姓名、身份证与本次填写的银行卡号进行校验</text>
              </button>
            </view>
          </view>
        </scroll-view>
        <view class="wallet-sheet-actions">
          <view v-if="error" class="account-subpage-note account-subpage-error wallet-submit-error" role="alert">{{error}}</view>
          <button hover-class="club-pressed" class="primary full" :disabled="!canSubmit" @tap="submit">{{busy?'正在提交…':sheet==='bank'?'核验并绑定银行卡':'提交提现申请'}}</button>
        </view>
      </view>
    </view>
  </view>
</template>
<style lang="scss">@import '../../styles/mobile.scss';</style>
<style scoped lang="scss">
@use "../../styles/account-layout";

.wallet-balances { display: grid; grid-template-columns: minmax(0, 1fr); gap: 10px; }
.wallet-balance { min-width: 0; padding: 14px 16px; border: 1px solid #627642; border-radius: var(--club-radius); background: linear-gradient(135deg, #2a3424, var(--club-surface)); }
.wallet-balance-head { position: relative; display: flex; align-items: center; height: 24px; color: #dce1d3; font-size: 14px; font-weight: 600; }
.wallet-refresh { position: absolute; top: -10px; right: -10px; display: flex; align-items: center; justify-content: center; width: 44px; height: 44px; }
.wallet-number { display: flex; align-items: baseline; flex-wrap: wrap; gap: 4px; margin: 8px 0 4px; color: var(--club-primary); font-size: clamp(25px, 6vw, 36px); font-weight: 700; line-height: 1.2; font-variant-numeric: tabular-nums; overflow-wrap: anywhere; }
.wallet-number text { min-width: 0; }
.wallet-number .wallet-unit { font-size: 13px; font-weight: 500; }
.wallet-balance-note { color: #bcc3b1; font-size: 11px; line-height: 1.5; }
.wallet-breakdown { overflow: visible; padding: 10px 16px; }
.wallet-breakdown-row { display: flex; justify-content: space-between; align-items: center; gap: 8px; padding: 5px 0; font-size: 13px; color: var(--club-text); }
.wallet-breakdown-row > text:last-child { font-variant-numeric: tabular-nums; white-space: nowrap; }
.wallet-breakdown > .account-subpage-note { margin-top: 4px; }
.pending-label { position: relative; display: inline-flex; align-items: center; gap: 4px; }
.pending-help { display: inline-flex; align-items: center; justify-content: center; padding: 6px; margin: -6px -4px; user-select: none; -webkit-user-select: none; cursor: pointer; }
.pending-bubble { position: absolute; left: -6px; bottom: calc(100% + 10px); z-index: 30; width: max-content; max-width: calc(100vw - 56px); padding: 8px 12px; border: 1px solid #48543a; border-radius: 10px; background: #232a20; box-shadow: 0 8px 20px rgba(0, 0, 0, 0.45); color: #eef2e6; font-size: 12px; line-height: 1.5; pointer-events: none; }
.pending-bubble-arrow { position: absolute; left: 53px; bottom: -5px; width: 9px; height: 9px; border-right: 1px solid #48543a; border-bottom: 1px solid #48543a; background: #232a20; transform: rotate(45deg); }
/* #ifdef MP-WEIXIN */
.wallet-balances-member { grid-template-columns: repeat(2, minmax(0, 1fr)); }
.wallet-breakdown { margin-top: 12px; padding: 12px 16px; }
.wallet-breakdown-title { margin-bottom: 4px; }
.wallet-coins { border-color: #6c5636; background: linear-gradient(135deg, #392f22, var(--club-surface)); }
.wallet-coins .wallet-number { color: #f4d493; }
.wallet-coins .wallet-balance-note { color: #c8bda9; }
.wallet-bank-icon.wallet-coin-icon { background: #433723; }
/* #endif */
.wallet-actions,.history-links { margin-top: 14px; }
.wallet-bank+.wallet-bank { border-top: 1px solid var(--club-border); }
.history-links { padding: 0 16px; }
.wallet-link { display:flex;align-items:center;justify-content:space-between;width:100%;min-height:48px;text-align:left;color:var(--club-text);font-size:14px; }
.wallet-link+.wallet-link { border-top:1px solid var(--club-border); }
.wallet-bank { display: flex; align-items: center; gap: 10px; width: 100%; padding: 14px 16px; text-align: left; }
.wallet-bank-icon { display: flex; flex: 0 0 36px; align-items: center; justify-content: center; height: 36px; border-radius: 9px; background: var(--club-purple-bg); }
.wallet-bank-icon.wallet-income-icon { background: #313c27; }
.wallet-bank-icon.wallet-wechat-icon { background: #1e382b; }
.wallet-bank-copy { display: flex; flex: 1; flex-direction: column; gap: 4px; min-width: 0; color: var(--club-text); font-size: 13px; overflow-wrap: anywhere; }
.wallet-simulation { margin-top: 14px; padding: 12px 14px; border-radius: var(--club-radius-sm); background: var(--club-purple-bg); color: var(--club-purple); }
.wallet-simulation > text { display: block; margin-top: 3px; }
.wallet-reconciliation { margin-top: 14px; }
.wallet-mask { position: fixed; top: 0; right: 0; bottom: 0; left: 0; z-index: 100; display: flex; justify-content: center; align-items: flex-end; background: #0009; }
.wallet-backdrop { position: absolute; top: 0; right: 0; bottom: 0; left: 0; }
.wallet-sheet { position: relative; display: flex; flex-direction: column; width: 100%; max-width: 480px; height: min(590px, 88vh); height: min(590px, 88dvh); max-height: 90vh; overflow: hidden; border: 1px solid var(--club-border); border-radius: 20px 20px 0 0; background: var(--club-surface); }
.wallet-sheet-handle { flex: 0 0 4px; width: 30px; margin: 7px auto 1px; border-radius: 999px; background: var(--club-border); }
.wallet-sheet-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; padding: 4px 16px 6px; border-bottom: 1px solid var(--club-border); }
.wallet-close { min-width: 44px; min-height: 44px; color: var(--club-secondary); font-size: 25px; line-height: 1; }
.wallet-form { flex: 1; min-height: 0; height: 0; }
.wallet-fields { padding: 16px; }
.wallet-consent { margin-top: 18px; padding-top: 14px; border-top: 1px solid var(--club-border); }
.wallet-consent .account-subpage-consent { align-items: center; min-height: 48px; margin-top: 4px; font-size: 14px; color: var(--club-text); }
.wallet-sheet-actions { flex: none; padding: 12px 16px calc(12px + var(--club-safe-bottom, env(safe-area-inset-bottom, 0px))); border-top: 1px solid var(--club-border); }
.wallet-sheet-actions > .primary { margin-top: 0; }
.wallet-sheet-actions > .primary[disabled] { background: var(--club-raised); color: var(--club-secondary); opacity: 1; }
.wallet-submit-error { max-height: 3.4em; margin-bottom: 8px; overflow: auto; }
</style>
