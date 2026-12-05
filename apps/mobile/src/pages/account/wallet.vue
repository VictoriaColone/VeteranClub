<script setup lang="ts">
import {computed,ref,onUnmounted,watch} from 'vue';
import {onShow,onHide,onResize} from '@dcloudio/uni-app';
import UniIcons from '@club-ui/uni-icons/uni-icons.vue';
import {api,httpMode,useIdentity} from '../../store';
import {accountHeaderStyle,accountPageStyle,getPlatformLayout,isWeixinMiniProgram} from '../../services/platform';
import {money,time,requestKey,withdrawalLabels,type MemberWallet} from '@stellar/core';
const identity=useIdentity(),layout=ref(getPlatformLayout()),wallet=ref<MemberWallet|null>(null),error=ref(''),busy=ref(false),loading=ref(true),sheet=ref<'bank'|'withdraw'|null>(null);
const pageStyle=computed(()=>accountPageStyle(layout.value)),headerStyle=computed(()=>accountHeaderStyle(layout.value));
const sheetStyle=computed(()=>layout.value?{height:layout.value.sheetHeight+'px'}:{});
const demoMode=isWeixinMiniProgram&&!httpMode;
const holder=ref(''),bankName=ref(''),bankNumber=ref(''),password=ref(''),amount=ref(''),consent=ref(false);
let timer:ReturnType<typeof setTimeout>|undefined,alive=false,key=requestKey(),keyAmount=0;
function clear(){holder.value='';bankName.value='';bankNumber.value='';password.value='';amount.value='';consent.value=false;}
function close(){sheet.value=null;clear();}
function back(){uni.navigateBack({fail:()=>uni.reLaunch({url:'/pages/index/index'})});}
async function load(silent=false){if(!silent)loading.value=true;try{if(!identity.session)await identity.restore();const owner=identity.session?.userId;if(!owner)throw new Error('请先返回首页登录');const value=await api.memberWallet();if(identity.session?.userId===owner){wallet.value=value;error.value='';}}catch(e){error.value=e instanceof Error?e.message:'钱包加载失败';}finally{loading.value=false;}}
function schedule(){clearTimeout(timer);if(alive)timer=setTimeout(async()=>{await load(true);schedule();},30000);}
async function submit(){
 if(demoMode||busy.value||!sheet.value)return;busy.value=true;error.value='';const owner=identity.session?.userId;
 try{if(sheet.value==='bank'){await api.saveBank({holder:holder.value.trim(),bankName:bankName.value.trim(),bankNumber:bankNumber.value.replace(/\s/g,''),password:password.value,consent:consent.value});}
 else {const value=amount.value.trim();if(!/^\d+(\.\d{1,2})?$/.test(value))throw new Error('请输入最多两位小数的提现金额');const cents=Math.round(Number(value)*100);if(!Number.isSafeInteger(cents)||cents<100||cents>5000000)throw new Error('单次提现范围为1至50000元');if(cents!==keyAmount){key=requestKey();keyAmount=cents;}await api.withdraw(cents,password.value,key);key=requestKey();keyAmount=0;}
 if(owner===identity.session?.userId){close();await load(true);uni.showToast({title:'已提交',icon:'success'});}
 }catch(e){error.value=e instanceof Error?e.message:'操作失败，请重试';}finally{password.value='';busy.value=false;}
}
async function cancel(id:string){if(demoMode||busy.value)return;uni.showModal({title:'撤销提现',content:'撤销后冻结金额将退回可提现余额。',success:async result=>{if(!result.confirm)return;busy.value=true;try{await api.cancelWithdrawal(id);await load(true);}catch(e){error.value=e instanceof Error?e.message:'撤销失败';}finally{busy.value=false;}}});}
watch(()=>identity.session?.userId,()=>{close();wallet.value=null;error.value='';key=requestKey();keyAmount=0;});
onShow(()=>{alive=true;layout.value=getPlatformLayout();void load();schedule();});
onResize(()=>{layout.value=getPlatformLayout();});
onHide(()=>{alive=false;clearTimeout(timer);close();});onUnmounted(()=>{alive=false;clearTimeout(timer);clear();});
const entryLabel:Record<string,string>={credit:'订单收入',refund:'退款调整',freeze:'申请提现',unfreeze:'提现解冻',paid:'提现已付款'};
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
        <view v-if="loading" class="account-subpage-group account-subpage-feedback" role="status">正在加载钱包…</view>
        <template v-else-if="wallet">
          <view class="wallet-balance">
            <view class="wallet-balance-head">
              <text>可提现余额</text>
              <button hover-class="club-pressed" class="wallet-refresh" aria-label="刷新钱包" :disabled="busy" @tap="load()">
                <UniIcons type="refresh" :size="20" color="#b8c494"/>
              </button>
            </view>
            <view class="wallet-number"><text>¥</text>{{money(wallet.available)}}</view>
            <view class="wallet-figures">
              <view><text>待结算</text><text>¥{{money(wallet.pending)}}</text></view>
              <view><text>提现中</text><text>¥{{money(wallet.frozen)}}</text></view>
              <view><text>累计已付款</text><text>¥{{money(wallet.settled)}}</text></view>
            </view>
          </view>

          <template v-if="!demoMode">
            <view class="account-subpage-action">
              <button hover-class="club-pressed" class="primary full" :disabled="busy||wallet.available<100" @tap="clear();sheet=wallet.bank?'withdraw':'bank'">申请提现</button>
            </view>
            <view class="account-subpage-note wallet-rule">订单完成{{wallet.holdHours?`满${wallet.holdHours}小时`:''}}后可提现，售后处理中暂停结算。提现由平台审核并人工转账，付款后更新记录。</view>
            <view class="account-subpage-group">
              <button hover-class="club-pressed" class="wallet-bank" @tap="clear();sheet='bank'">
                <view class="wallet-bank-icon"><UniIcons type="wallet" :size="21" color="#bdb5f5"/></view>
                <view class="wallet-bank-copy">
                  <text>{{wallet.bank?wallet.bank.bankName+' · 尾号'+wallet.bank.lastFour:'设置收款银行卡'}}</text>
                  <text class="account-subpage-note">{{wallet.bank?wallet.bank.maskedHolder+' · 本人账户，付款前人工核对':'仅支持本人银行卡'}}</text>
                </view>
                <UniIcons type="arrow-right" :size="16" color="#9299aa"/>
              </button>
            </view>
          </template>
          <view v-if="demoMode" class="account-subpage-note wallet-simulation">本地钱包只展示模拟数据，不会收集银行卡号或提交提现。<text v-if="wallet.simulation">模拟收入 ¥{{money(wallet.simulation)}}</text></view>
          <view v-else-if="wallet.simulation" class="account-subpage-note wallet-simulation">另有模拟收入 ¥{{money(wallet.simulation)}}，仅供内部验收，不计入真实余额，不可提现。</view>
          <view v-if="wallet.virtualPending" class="account-subpage-note wallet-reconciliation">小程序支付待渠道对账 ¥{{money(wallet.virtualPending)}}，对账期间不可提现。</view>

          <view class="wallet-section-title"><text>提现记录</text><text>最近200笔</text></view>
          <view class="account-subpage-group wallet-records">
            <view v-if="!wallet.withdrawals.length" class="account-subpage-feedback">暂无提现记录</view>
            <view v-for="w in wallet.withdrawals" :key="w.id" class="wallet-record">
              <view class="wallet-record-head">
                <text class="wallet-record-amount">¥{{money(w.amount)}}</text>
                <text class="wallet-record-status" :class="{'wallet-paid':w.status==='paid'}">{{withdrawalLabels[w.status]}}</text>
              </view>
              <view class="account-subpage-note">{{w.bankName}} · 尾号{{w.lastFour}} · {{time(w.createdAt)}}</view>
              <view v-if="w.reviewNote" class="account-subpage-note">审核：{{w.reviewNote}}</view>
              <view v-if="w.paymentNote" class="account-subpage-note">付款说明：{{w.paymentNote}}</view>
              <view v-if="w.paymentReference" class="account-subpage-note">流水：{{w.paymentReference}}</view>
              <view v-if="!demoMode&&w.status==='pending'" class="wallet-record-actions">
                <button hover-class="club-pressed" class="secondary small" :disabled="busy" @tap="cancel(w.id)">撤销申请</button>
              </view>
            </view>
          </view>

          <view class="wallet-section-title"><text>收支明细</text><text>最近100条</text></view>
          <view class="account-subpage-group wallet-records">
            <view v-if="!wallet.entries.length" class="account-subpage-feedback">暂无收支明细</view>
            <view v-for="e in wallet.entries" :key="e.id" class="wallet-record wallet-entry">
              <view>
                <view>{{entryLabel[e.kind]||e.kind}}<text v-if="e.fundMode==='simulation'" class="wallet-demo">模拟</text><text v-else-if="e.fundMode==='virtual_pending'" class="wallet-demo">待渠道对账</text></view>
                <view class="account-subpage-note">{{time(e.createdAt)}}</view>
              </view>
              <text class="wallet-record-amount" :class="{'wallet-amount-debit':e.amount<0}">{{e.amount<0?'−':''}}¥{{money(Math.abs(e.amount))}}</text>
            </view>
          </view>
        </template>
        <view v-if="error&&!sheet" class="account-subpage-feedback account-subpage-error" role="alert">
          {{error}}<button hover-class="club-pressed" v-if="!wallet" class="secondary small" @tap="load()">重新加载</button>
        </view>
      </view>
    </scroll-view>

    <view v-if="!demoMode&&sheet" class="wallet-mask">
      <view class="wallet-backdrop" @tap="!busy&&close()" @touchmove.stop.prevent/>
      <view class="wallet-sheet" :style="sheetStyle" role="dialog" :aria-label="sheet==='bank'?'收款银行卡':'申请提现'">
        <view class="wallet-sheet-handle"/>
        <view class="wallet-sheet-head">
          <text class="account-subpage-heading">{{sheet==='bank'?'收款银行卡':'申请提现'}}</text>
          <button hover-class="club-pressed" class="wallet-close" aria-label="关闭" :disabled="busy" @tap="close">×</button>
        </view>
        <scroll-view scroll-y class="wallet-form" :show-scrollbar="false">
          <view class="account-subpage-form wallet-fields">
            <template v-if="sheet==='bank'">
              <view class="form-label">收款人姓名</view>
              <input v-model="holder" class="form-input" aria-label="收款人姓名" placeholder="与实名认证填写姓名一致" placeholder-class="field-placeholder" :maxlength="60" :disabled="busy"/>
              <view class="form-label">开户银行</view>
              <input v-model="bankName" class="form-input" aria-label="开户银行" placeholder="例如：中国工商银行" placeholder-class="field-placeholder" :maxlength="80" :disabled="busy"/>
              <view class="form-label">银行卡号</view>
              <input v-model="bankNumber" class="form-input" aria-label="银行卡号" type="number" placeholder="本人银行卡号码" placeholder-class="field-placeholder" :maxlength="23" :disabled="busy"/>
              <view class="account-subpage-note">信息加密保存，仅用于报酬付款与核对。当前尚未接入银行卡实名核验，平台付款前人工核实。</view>
              <button hover-class="club-pressed" class="account-subpage-consent" role="checkbox" :aria-checked="consent" :disabled="busy" @tap="consent=!consent">
                <view class="account-subpage-check" :class="{checked:consent}">{{consent?'✓':''}}</view><text>我确认使用本人账户，并同意为报酬结算处理上述收款信息</text>
              </button>
            </template>
            <template v-else>
              <view class="form-label">提现金额（元）</view>
              <input v-model="amount" class="form-input" aria-label="提现金额" type="digit" :maxlength="9" placeholder="最低1元，不超过可提现余额" placeholder-class="field-placeholder" :disabled="busy"/>
              <view class="account-subpage-note">可提现 ¥{{money(wallet?.available||0)}}，提交后冻结相应金额。状态不明时请勿重复发起不同金额的申请。</view>
            </template>
            <view class="form-label">登录密码</view>
            <input v-model="password" class="form-input" aria-label="登录密码" password :maxlength="72" :disabled="busy" placeholder="验证本人操作" placeholder-class="field-placeholder"/>
            <view class="account-subpage-note">尚未设置密码，请先前往我的 → 账号安全。</view>
          </view>
        </scroll-view>
        <view class="wallet-sheet-actions">
          <view v-if="error" class="account-subpage-note account-subpage-error wallet-submit-error" role="alert">{{error}}</view>
          <button hover-class="club-pressed" class="primary full" :disabled="busy||!password||(sheet==='bank'&&!consent)" @tap="submit">{{busy?'正在提交…':sheet==='bank'?'保存收款账户':'提交提现申请'}}</button>
        </view>
      </view>
    </view>
  </view>
</template>
<style lang="scss">@import '../../styles/mobile.scss';</style>
<style scoped lang="scss">
@use "../../styles/account-layout";

.wallet-balance { padding: 15px 16px 19px; border: 1px solid #627642; border-radius: var(--club-radius); background: linear-gradient(135deg, #2a3424, var(--club-surface)); }
.wallet-balance-head { display: flex; align-items: center; justify-content: space-between; color: #c4cbb6; font-size: 13px; }
.wallet-refresh { display: flex; align-items: center; justify-content: center; min-width: 40px; min-height: 38px; border-radius: 8px; }
.wallet-number { margin: 2px 0 18px; color: var(--club-primary); font-size: 40px; font-weight: 720; line-height: 1.2; font-variant-numeric: tabular-nums; overflow-wrap: anywhere; }
.wallet-number > text { margin-right: 4px; font-size: 21px; font-weight: 550; }
.wallet-figures { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 8px; padding-top: 12px; border-top: 1px solid #d9fd8825; }
.wallet-figures > view { display: flex; flex-direction: column; gap: 5px; color: var(--club-secondary); font-size: 11px; }
.wallet-figures text + text { color: var(--club-text); font-size: 13px; font-weight: 600; overflow-wrap: anywhere; }
.wallet-rule { margin: 10px 2px 18px; }
.wallet-bank { display: flex; align-items: center; gap: 10px; width: 100%; padding: 14px 16px; text-align: left; }
.wallet-bank-icon { display: flex; flex: 0 0 36px; align-items: center; justify-content: center; height: 36px; border-radius: 9px; background: var(--club-purple-bg); }
.wallet-bank-copy { display: flex; flex: 1; flex-direction: column; gap: 4px; min-width: 0; color: var(--club-text); font-size: 13px; overflow-wrap: anywhere; }
.wallet-simulation { margin-top: 14px; padding: 12px 14px; border-radius: var(--club-radius-sm); background: var(--club-purple-bg); color: var(--club-purple); }
.wallet-simulation > text { display: block; margin-top: 3px; }
.wallet-reconciliation { margin-top: 14px; }
.wallet-section-title { display: flex; justify-content: space-between; align-items: center; gap: 8px; margin: 23px 2px 10px; font-size: 16px; font-weight: 650; }
.wallet-section-title > text + text { color: var(--club-secondary); font-size: 11px; font-weight: 400; }
.wallet-records { padding: 0 16px; }
.wallet-record { padding: 13px 0; }
.wallet-record + .wallet-record { border-top: 1px solid var(--club-border); }
.wallet-record-head, .wallet-entry { display: flex; justify-content: space-between; align-items: flex-start; gap: 12px; }
.wallet-record-head { margin-bottom: 6px; }
.wallet-record-amount { flex-shrink: 0; color: var(--club-text); font-size: 14px; font-weight: 650; font-variant-numeric: tabular-nums; }
.wallet-record-amount.wallet-amount-debit { color: var(--club-secondary); }
.wallet-record-status, .wallet-demo { padding: 3px 6px; border-radius: 5px; background: var(--club-purple-bg); color: var(--club-purple); font-size: 10px; white-space: nowrap; }
.wallet-record-status.wallet-paid { background: var(--club-green-bg); color: var(--club-primary); }
.wallet-demo { margin-left: 6px; }
.wallet-entry > view { min-width: 0; font-size: 13px; }
.wallet-entry > view > view + view { margin-top: 4px; }
.wallet-record-actions { display: flex; justify-content: flex-end; margin-top: 8px; }

.wallet-mask { position: fixed; top: 0; right: 0; bottom: 0; left: 0; z-index: 100; display: flex; justify-content: center; align-items: flex-end; background: #0009; }
.wallet-backdrop { position: absolute; top: 0; right: 0; bottom: 0; left: 0; }
.wallet-sheet { position: relative; display: flex; flex-direction: column; width: 100%; max-width: 480px; height: min(590px, 88vh); height: min(590px, 88dvh); max-height: 90vh; overflow: hidden; border: 1px solid var(--club-border); border-radius: 20px 20px 0 0; background: var(--club-surface); }
.wallet-sheet-handle { flex: 0 0 4px; width: 30px; margin: 7px auto 1px; border-radius: 999px; background: var(--club-border); }
.wallet-sheet-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; padding: 4px 16px 6px; border-bottom: 1px solid var(--club-border); }
.wallet-close { min-width: 40px; min-height: 40px; color: var(--club-secondary); font-size: 25px; line-height: 1; }
.wallet-form { flex: 1; min-height: 0; height: 0; }
.wallet-fields { padding: 16px; }
.wallet-sheet-actions { flex: none; padding: 12px 16px calc(12px + var(--club-safe-bottom, env(safe-area-inset-bottom, 0px))); border-top: 1px solid var(--club-border); }
.wallet-sheet-actions > .primary { margin-top: 0; }
.wallet-submit-error { max-height: 3.4em; margin-bottom: 8px; overflow: auto; }
</style>
