<script setup lang="ts">
import {computed,ref,onUnmounted,watch} from 'vue';
import {onShow,onHide,onResize} from '@dcloudio/uni-app';
import UniIcons from '@club-ui/uni-icons/uni-icons.vue';
import {accountServiceAvailable,api,useIdentity} from '../../store';
import {accountHeaderStyle,accountPageStyle,getPlatformLayout,isWeixinMiniProgram} from '../../services/platform';
import {cashAmount} from '../../services/mobile-amounts';
// #ifdef H5
import {virtualIncomeHoldNotice} from '../../services/order-income';
import {wechatMiniProgramHandoff} from '../../services/wechat-withdrawal';
// #endif
// #ifdef MP-WEIXIN
import {httpMode} from '../../store';
import {requestWechatLoginCode} from '../../services/wechat-login';
import {miniWechatWithdrawalReceiver,requestMiniWechatWithdrawalConsent} from '../../services/wechat-withdrawal';
// #endif
import {ApiError,money,requestKey,type MemberWallet,type WechatWithdrawalCapability} from '@stellar/core';

const identity=useIdentity(),layout=ref(getPlatformLayout()),wallet=ref<MemberWallet|null>(null),error=ref(''),busy=ref(false),loading=ref(true),sheet=ref(false);
const pageStyle=computed(()=>accountPageStyle(layout.value)),headerStyle=computed(()=>accountHeaderStyle(layout.value));
const sheetStyle=computed(()=>layout.value?{height:layout.value.sheetHeight+'px'}:{});
const demoMode=!accountServiceAvailable;
const password=ref(''),amount=ref('');
const payout=ref<WechatWithdrawalCapability|null>(null),payoutLoading=ref(false),payoutError=ref(''),authorizing=ref(false);
const memberUnavailable=ref(false);
const pendingUnlock=computed(()=>(wallet.value?.pending??0)+(wallet.value?.virtualPending??0));
const cashBalance=computed(()=>(wallet.value?.available??0)+pendingUnlock.value);
// #ifdef H5
const showVirtualHold=computed(()=>(wallet.value?.virtualPending??0)+(wallet.value?.virtualHolding??0)>0);
// #endif
const showDirectHold=computed(()=>{
  const summary=wallet.value;
  return !!summary&&summary.holdHours>0&&(!isWeixinMiniProgram||
    (summary.virtualHolding!==undefined&&summary.pending>summary.virtualHolding));
});
const payoutAvailable=computed(()=>payout.value?.enabled===true);
const payoutReady=computed(()=>payoutAvailable.value&&payout.value?.wechatBound===true&&payout.value.authorized===true);
const payoutLimits=computed(()=>{
  const capability=payout.value;
  if(!capability?.enabled)return '';
  return `单笔最多 ${cashAmount(capability.singleLimit)}，每人每日最多 ${cashAmount(capability.dailyLimit)}。超过当天额度的款项将顺延。`;
});
const payoutActionLabel=computed(()=>{
  if(payoutReady.value)return '提现到微信零钱';
  if(!isWeixinMiniProgram)return '前往微信完成收款设置';
  return payout.value?.wechatBound?'授权微信零钱收款':'绑定微信';
});
const canSubmit=computed(()=>!busy.value&&!!password.value&&sheet.value&&payoutReady.value);
let payoutRevision=0, authorizationRevision=0, walletRevision=0, submitRevision=0;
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
function openHistory(kind:'withdrawals'|'entries'){
  if(canAccessWallet())uni.navigateTo({url:'/pages/account/wallet-'+kind});
}
async function loadWithdrawal(owner:string){
  const revision=++payoutRevision;
  const current=()=>alive&&revision===payoutRevision&&identity.session?.userId===owner;
  if(demoMode)return;
  payoutLoading.value=!payout.value;
  try{
    const capability=await api.wechatWithdrawalCapability();
    if(!current())return;
    if(capability?.enabled&&(!Number.isSafeInteger(capability.singleLimit)||capability.singleLimit<=0
      ||!Number.isSafeInteger(capability.dailyLimit)||capability.dailyLimit<=0)){
      throw new Error('提现限额暂时无法核实');
    }
    payout.value=capability;
    payoutError.value='';
  }catch(cause){
    if(!current())return;
    payout.value=null;
    // Older servers expose the wallet without the WeChat withdrawal route.
    payoutError.value=cause instanceof ApiError&&cause.code===404?'':'提现方式暂时无法核实，请刷新重试。';
  }finally{
    if(current())payoutLoading.value=false;
  }
}

// #ifdef MP-WEIXIN
async function authorizeWithdrawal(owner:string){
  if(authorizing.value)return;
  const receiver=miniWechatWithdrawalReceiver();
  if(!receiver){uni.showToast({title:'请更新微信后再授权',icon:'none'});return;}
  const revision=++authorizationRevision;
  const sameSession=()=>revision===authorizationRevision&&identity.session?.userId===owner;
  authorizing.value=true;
  try{
    const authorization=await api.authorizeWechatWithdrawal();
    if(!sameSession()||!alive)return;
    if(!authorization.authorized)await requestMiniWechatWithdrawalConsent(authorization,receiver);
    if(sameSession()&&alive)await loadWithdrawal(owner);
  }catch(cause){
    if(sameSession()&&alive)uni.showToast({title:cause instanceof Error?cause.message:'暂时无法获取收款授权',icon:'none'});
  }finally{
    if(sameSession())authorizing.value=false;
  }
}
// #endif

function openWithdraw(){
  const owner=identity.session?.userId;
  if(!owner||busy.value||authorizing.value||!payoutAvailable.value||!canAccessWallet())return;
  if(!payoutReady.value){
    // #ifdef MP-WEIXIN
    if(!payout.value?.wechatBound)uni.navigateTo({url:'/pages/account/security?mode=bind-wechat'});
    else void authorizeWithdrawal(owner);
    // #endif
    // #ifdef H5
    const link=wechatMiniProgramHandoff(payout.value?.handoffUrl);
    if(link)window.location.assign(link);
    else uni.showModal({title:'前往微信小程序',content:'请在微信中打开君茂竞技小程序，在我的钱包完成微信绑定和收款授权，然后返回本页刷新。',showCancel:false});
    // #endif
    return;
  }
  if((wallet.value?.available??0)<100){uni.showToast({title:'可提现金额不足 1 元',icon:'none'});return;}
  clear();
  error.value='';
  sheet.value=true;
}
let timer:ReturnType<typeof setTimeout>|undefined,alive=false,key=requestKey(),keyAmount=0;
function clear(){password.value='';amount.value='';}
function close(){
  submitRevision++;
  sheet.value=false;busy.value=false;clear();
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
      payoutRevision++;payout.value=null;wallet.value=null;memberUnavailable.value=true;error.value='';close();return;
    }
    const value=await api.memberWallet();
    if(alive && revision===walletRevision && identity.session?.userId===owner){
      wallet.value=value;memberUnavailable.value=false;error.value='';
      void loadWithdrawal(owner);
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
  const owner=identity.session?.userId;
  if(!alive || !owner || demoMode || !canSubmit.value)return;
  const revision=++submitRevision;
  const current=()=>alive && revision===submitRevision && owner===identity.session?.userId && sheet.value;
  busy.value=true;
  error.value='';
  try{
    const value=amount.value.trim();
    if(!/^\d+(\.\d{1,2})?$/.test(value))throw new Error('请输入最多两位小数的提现金额');
    const cents=Math.round(Number(value)*100);
    if(!Number.isSafeInteger(cents)||cents<100||cents>5000000)throw new Error('单次提现范围为1至50000元');
    if(!wallet.value||cents>wallet.value.available)throw new Error('提现金额超过可提现余额');
    if(cents!==keyAmount){key=requestKey();keyAmount=cents;}
    await api.requestWechatWithdrawal(cents,password.value,key);
    if(!current())return;
    key=requestKey();keyAmount=0;
    close();
    uni.showToast({title:'已提交提现申请',icon:'success'});
    await load(true);
  }catch(e){
    if(current())error.value=e instanceof Error?e.message:'操作失败，请重试';
  }finally{
    if(revision===submitRevision){password.value='';busy.value=false;}
  }
}
watch(()=>identity.session?.userId,(owner,previous)=>{
  close();wallet.value=null;memberUnavailable.value=false;error.value='';key=requestKey();keyAmount=0;
  payoutRevision++;authorizationRevision++;payout.value=null;payoutLoading.value=false;payoutError.value='';authorizing.value=false;
  // #ifdef MP-WEIXIN
  coinRevision++;coinBalance.value=null;coinHint.value=owner?'正在查询':'登录后可查看';
  // #endif
  if(alive && previous && owner)void load();
},{flush:'sync'});
onShow(()=>{alive=true;layout.value=getPlatformLayout();void load();schedule();});
onResize(()=>{layout.value=getPlatformLayout();});
onHide(()=>{alive=false;payoutRevision++;clearTimeout(timer);close();});onUnmounted(()=>{alive=false;payoutRevision++;authorizationRevision++;clearTimeout(timer);close();});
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
          <view v-if="!demoMode" class="wallet-breakdown-row"><text>待解冻</text><text>{{cashAmount(pendingUnlock)}}</text></view>
          <!-- #ifdef H5 -->
          <view v-if="!demoMode" class="account-subpage-note">
            <text v-if="showVirtualHold">{{virtualIncomeHoldNotice(wallet.virtualHoldDays)}}</text>
            <text v-if="showDirectHold">微信直付订单完成满 {{wallet.holdHours}} 小时后可解冻。</text>
            <text v-else>普通微信支付订单确认完成后可提现。</text>
            <text>售后处理中暂停提现。</text>
          </view>
          <!-- #endif -->
          <view v-if="wallet.simulation" class="wallet-breakdown-row">
            <text>模拟收入</text><text>{{cashAmount(wallet.simulation)}}</text>
          </view>
          <view v-if="wallet.simulation" class="account-subpage-note">模拟收入仅供验收。</view>
          <!-- #ifdef MP-WEIXIN -->
          <view v-if="!demoMode" class="account-subpage-note wallet-breakdown-note">
            <view v-if="showDirectHold">微信直付订单完成满 {{wallet.holdHours}} 小时后可解冻。</view>
            <view>订单完成3天后，微信平台进行结算核验并解冻。</view>
          </view>
          <!-- #endif -->
        </view>
        <view v-if="wallet||isWeixinMiniProgram" class="account-subpage-group wallet-actions">
          <template v-if="wallet">
            <button v-if="payoutAvailable" :disabled="busy||authorizing" hover-class="club-pressed" class="wallet-action" @tap="openWithdraw">
              <view class="wallet-action-icon wallet-income-icon"><UniIcons type="paperplane" :size="20" color="#d0e6a4"/></view>
              <view class="wallet-action-copy">
                <text>{{authorizing?'正在核实收款授权…':payoutActionLabel}}</text>
                <text class="account-subpage-note">{{payoutReady?payoutLimits:'完成本人微信绑定和收款授权后可提现。'}}</text>
              </view>
              <UniIcons type="arrow-right" :size="16" color="#9299aa"/>
            </button>
            <view v-else class="wallet-action" role="status">
              <view class="wallet-action-icon wallet-income-icon"><UniIcons type="paperplane" :size="20" color="#d0e6a4"/></view>
              <view class="wallet-action-copy">{{payoutLoading?'正在查询提现方式…':payoutError||'微信零钱提现暂未开放'}}</view>
            </view>
          </template>
          <!-- #ifdef MP-WEIXIN -->
          <button hover-class="club-pressed" class="wallet-action" @tap="openRecharge">
            <view class="wallet-action-icon wallet-coin-icon"><UniIcons type="plusempty" :size="20" color="#f1cb83"/></view>
            <view class="wallet-action-copy"><text>金币充值</text><text class="account-subpage-note">1 元兑换 1 金币</text></view>
            <UniIcons type="arrow-right" :size="16" color="#9299aa"/>
          </button>
          <!-- #endif -->
        </view>
        <view v-if="wallet&&(isWeixinMiniProgram||payoutAvailable||wallet.withdrawals.length)" class="account-subpage-group history-links">
          <button class="wallet-link" hover-class="club-pressed" @tap="openHistory('withdrawals')">提现记录<UniIcons type="arrow-right" :size="16" color="#9299aa"/></button>
          <!-- #ifdef MP-WEIXIN -->
          <button class="wallet-link" hover-class="club-pressed" @tap="openHistory('entries')">收支明细<UniIcons type="arrow-right" :size="16" color="#9299aa"/></button>
          <!-- #endif -->
        </view>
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
      <view class="wallet-sheet" :style="sheetStyle" role="dialog" aria-label="提现到微信零钱">
        <view class="wallet-sheet-handle"/>
        <view class="wallet-sheet-head">
          <text class="account-subpage-heading">提现到微信零钱</text>
          <button hover-class="club-pressed" class="wallet-close" aria-label="关闭" :disabled="busy" @tap="close">×</button>
        </view>
        <scroll-view scroll-y class="wallet-form" :show-scrollbar="false">
          <view class="account-subpage-form wallet-fields">
            <view class="form-label">提现金额（元）</view>
            <input v-model="amount" class="form-input" aria-label="提现金额" type="digit" :maxlength="9" placeholder="最低1元，不超过可提现余额" placeholder-class="field-placeholder" :disabled="busy"/>
            <view class="account-subpage-note">可提现 {{cashAmount(wallet?.available||0)}}。审核通过后转入已授权的微信零钱，超出单笔额度时分笔转账。{{payoutLimits}}</view>
            <view class="form-label">登录密码</view>
            <input v-model="password" class="form-input" aria-label="登录密码" password :maxlength="72" :disabled="busy" placeholder="验证本人操作" placeholder-class="field-placeholder"/>
            <view class="account-subpage-note">尚未设置密码，请先前往我的 → 账号安全。</view>
          </view>
        </scroll-view>
        <view class="wallet-sheet-actions">
          <view v-if="error" class="account-subpage-note account-subpage-error wallet-submit-error" role="alert">{{error}}</view>
          <button hover-class="club-pressed" class="primary full" :disabled="!canSubmit" @tap="submit">{{busy?'正在提交…':'提交提现申请'}}</button>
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
.wallet-breakdown { padding: 10px 16px; }
.wallet-breakdown-row { display: flex; justify-content: space-between; align-items: baseline; gap: 8px; padding: 5px 0; font-size: 13px; color: var(--club-text); }
.wallet-breakdown-row > text:last-child { font-variant-numeric: tabular-nums; white-space: nowrap; }
.wallet-breakdown > .account-subpage-note { margin-top: 4px; }
/* #ifdef MP-WEIXIN */
.wallet-balances-member { grid-template-columns: repeat(2, minmax(0, 1fr)); }
.wallet-breakdown { margin-top: 12px; padding: 12px 16px; }
.wallet-breakdown-title { margin-bottom: 4px; }
.wallet-breakdown > .wallet-breakdown-note { margin-top: 8px; padding-top: 8px; border-top: 1px solid var(--club-border); }
.wallet-coins { border-color: #6c5636; background: linear-gradient(135deg, #392f22, var(--club-surface)); }
.wallet-coins .wallet-number { color: #f4d493; }
.wallet-coins .wallet-balance-note { color: #c8bda9; }
.wallet-action-icon.wallet-coin-icon { background: #433723; }
/* #endif */
.wallet-actions,.history-links { margin-top: 14px; }
.wallet-action+.wallet-action { border-top: 1px solid var(--club-border); }
.history-links { padding: 0 16px; }
.wallet-link { display:flex;align-items:center;justify-content:space-between;width:100%;min-height:48px;text-align:left;color:var(--club-text);font-size:14px; }
.wallet-link+.wallet-link { border-top:1px solid var(--club-border); }
.wallet-action { display: flex; align-items: center; gap: 10px; width: 100%; padding: 14px 16px; text-align: left; }
.wallet-action-icon { display: flex; flex: 0 0 36px; align-items: center; justify-content: center; height: 36px; border-radius: 9px; background: var(--club-purple-bg); }
.wallet-action-icon.wallet-income-icon { background: #313c27; }
.wallet-action-copy { display: flex; flex: 1; flex-direction: column; gap: 4px; min-width: 0; color: var(--club-text); font-size: 13px; overflow-wrap: anywhere; }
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
.wallet-sheet-actions { flex: none; padding: 12px 16px calc(12px + var(--club-safe-bottom, env(safe-area-inset-bottom, 0px))); border-top: 1px solid var(--club-border); }
.wallet-sheet-actions > .primary { margin-top: 0; }
.wallet-sheet-actions > .primary[disabled] { background: var(--club-raised); color: var(--club-secondary); opacity: 1; }
.wallet-submit-error { max-height: 3.4em; margin-bottom: 8px; overflow: auto; }
</style>
