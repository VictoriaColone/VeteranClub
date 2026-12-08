<script setup lang="ts">
import {computed,onMounted,onUnmounted,ref,watch} from 'vue';
import {ElMessage,ElMessageBox} from 'element-plus';
import {api,useStaff} from '../store';
import {money,time,withdrawalLabels,type Withdrawal,type WithdrawalPayeeDetails} from '@stellar/core';

const props=defineProps<{readonly?:boolean}>();
const emit=defineEmits<{updated:[],pendingCount:[count:number]}>();
const staff=useStaff(),rows=ref<Withdrawal[]>([]),loading=ref(false),busy=ref(false),error=ref(''),query=ref(''),status=ref('all'),detailsDialog=ref(false),selected=ref<Withdrawal|null>(null);
const bank=ref<WithdrawalPayeeDetails|null>(null);
const isWechatQr=(w:Withdrawal|null|undefined)=>w?.channel==='wechat_qr';
const filtered=computed(()=>rows.value.filter(w=>(status.value==='all'||w.status===status.value)&&[w.id,w.playerName,w.playerId,w.bankName,w.lastFour,w.paymentReference||''].join(' ').toLowerCase().includes(query.value.trim().toLowerCase())));
const totals=computed(()=>{
  const pendingRows=rows.value.filter(w=>w.status==='pending');
  const paidRows=rows.value.filter(w=>w.status==='paid');
  const rejectedRows=rows.value.filter(w=>w.status==='rejected');
  return {
    pendingCount:pendingRows.length,
    pendingAmount:pendingRows.reduce((n,w)=>n+w.amount,0),
    paidCount:paidRows.length,
    paidAmount:paidRows.reduce((n,w)=>n+w.amount,0),
    rejectedCount:rejectedRows.length,
  };
});
let timer:ReturnType<typeof setTimeout>|undefined,alive=true,version=0;

async function load(){
  if(loading.value)return;
  loading.value=true;
  const owner=staff.session;
  try{
    const value=await api.withdrawals();
    if(alive&&staff.session===owner){
      rows.value=value;
      error.value='';
      emit('pendingCount',value.filter(w=>w.status==='pending').length);
    }
  }catch(e){
    error.value=e instanceof Error?e.message:'提现记录加载失败';
  }finally{
    loading.value=false;
  }
}
function schedule(){clearTimeout(timer);if(alive)timer=setTimeout(async()=>{if(!document.hidden)await load();schedule();},30000);}
function clearDetails(){bank.value=null;selected.value=null;version++;}

async function openDetails(w:Withdrawal){
  if(busy.value)return;
  clearDetails();
  selected.value=w;
  detailsDialog.value=true;
  busy.value=true;
  const round=version,owner=staff.session;
  try{
    const value=await api.withdrawalBank(w.id);
    if(round===version&&staff.session===owner)bank.value=value;
  }catch(e){
    detailsDialog.value=false;
    ElMessage.error(e instanceof Error?e.message:'收款信息加载失败');
  }finally{
    busy.value=false;
  }
}

async function submitAction(w:Withdrawal,action:'paid'|'reject'){
  if(busy.value)return;
  const owner=staff.session;
  try{
    if(action==='paid'){
      await ElMessageBox.confirm(`确认已完成向「${w.playerName}」转账 ¥${money(w.amount)}？标记后不可撤回。`,'确认已付款',{confirmButtonText:'确认已付款',cancelButtonText:'取消',type:'primary',closeOnClickModal:false});
    }else{
      await ElMessageBox.confirm(`确认拒绝「${w.playerName}」的 ¥${money(w.amount)} 提现申请？拒绝后金额将立即退回打手可提现余额。`,'拒绝提现',{confirmButtonText:'确认拒绝',confirmButtonClass:'el-button--danger',cancelButtonText:'取消',type:'warning',closeOnClickModal:false});
    }
  }catch{
    return;
  }
  busy.value=true;
  try{
    await api.withdrawalAction(w.id,action,{});
    if(staff.session===owner){
      detailsDialog.value=false;
      clearDetails();
      ElMessage.success(action==='paid'?'已标记为已付款':'已拒绝提现并退回余额');
      emit('updated');
      await load();
    }
  }catch(e){
    ElMessage.error(e instanceof Error?e.message:'操作失败');
  }finally{
    busy.value=false;
  }
}

watch(detailsDialog,visible=>{if(!visible)clearDetails();});
watch(()=>staff.session,()=>{rows.value=[];detailsDialog.value=false;clearDetails();});
onMounted(()=>{void load();schedule();});
onUnmounted(()=>{alive=false;clearTimeout(timer);clearDetails();});
function beforeClose(done:()=>void){if(!busy.value)done();}
</script>
<template>
 <div class="withdrawal-desk">
  <div class="summary-strip">
   <div><span>待付款申请</span><strong class="orange-text">{{totals.pendingCount}} <small>笔 · ¥{{money(totals.pendingAmount)}}</small></strong></div>
   <div><span>累计已付款</span><strong>{{totals.paidCount}} <small>笔 · ¥{{money(totals.paidAmount)}}</small></strong></div>
   <div><span>已拒绝</span><strong>{{totals.rejectedCount}} <small>笔</small></strong></div>
  </div>
  <el-alert title="这里仅管理真实钱包提现。平台不会自动划款；请先点击查看收款码或账户完成人工转账，再点击「确认已付款」；如不予打款请点击「拒绝」退回余额。" type="info" :closable="false" show-icon/>
  <section class="panel">
   <div class="withdrawal-tools">
    <el-input v-model="query" clearable placeholder="搜索提现号、成员、收款方式或尾号" aria-label="搜索提现"/>
    <el-select v-model="status" aria-label="提现状态">
     <el-option label="全部状态" value="all"/>
     <el-option v-for="(label,id) in withdrawalLabels" :key="id" :label="label" :value="id"/>
    </el-select>
    <el-button :type="status==='pending'?'primary':'default'" plain @click="status=status==='pending'?'all':'pending'">
     待付款 <span v-if="totals.pendingCount" class="todo-badge inline-todo-badge">{{totals.pendingCount}}</span>
    </el-button>
    <el-button :loading="loading" @click="load">刷新</el-button>
   </div>
   <el-alert v-if="error" :title="error" type="error" :closable="false"/>
   <el-table :data="filtered" v-loading="loading" empty-text="暂无真实提现申请">
    <el-table-column label="提现申请" min-width="210">
     <template #default="{row}"><strong>{{row.playerName}}</strong><div class="cell-sub">{{row.id}}</div><div class="cell-sub">{{time(row.createdAt)}}</div></template>
    </el-table-column>
    <el-table-column label="申请金额" width="130">
     <template #default="{row}"><strong>¥{{money(row.amount)}}</strong></template>
    </el-table-column>
    <el-table-column label="收款账户" min-width="150">
     <template #default="{row}">
      <template v-if="isWechatQr(row)">微信收款码<div class="cell-sub">后台配置二维码</div></template>
      <template v-else>{{row.bankName}}<div class="cell-sub">{{row.maskedHolder}} · 尾号{{row.lastFour}}</div></template>
     </template>
    </el-table-column>
    <el-table-column label="状态" min-width="130">
     <template #default="{row}">
      <el-tag :type="row.status==='paid'?'success':row.status==='pending'?'warning':'info'">{{withdrawalLabels[row.status as Withdrawal['status']]}}</el-tag>
      <div v-if="row.paidAt" class="cell-sub">{{time(row.paidAt)}}</div>
     </template>
    </el-table-column>
    <el-table-column v-if="!props.readonly" label="操作" min-width="230" fixed="right">
     <template #default="{row}">
      <el-button v-if="row.status==='pending'||row.status==='paid'" link :disabled="busy" @click="openDetails(row)">{{isWechatQr(row)?'查看收款码':'查看账户'}}</el-button>
      <template v-if="row.status==='pending'">
       <el-button link type="primary" :disabled="busy" @click="submitAction(row,'paid')">确认已付款</el-button>
       <el-button link type="danger" :disabled="busy" @click="submitAction(row,'reject')">拒绝</el-button>
      </template>
     </template>
    </el-table-column>
   </el-table>
   <div class="panel-footnote">最近200笔申请。所有资金状态变更、敏感账户与收款码查看均记录审计日志。</div>
  </section>
  <el-dialog v-model="detailsDialog" :title="isWechatQr(selected)?'微信收款二维码':'核对收款银行卡'" width="460px" :close-on-click-modal="false" :before-close="beforeClose">
   <div class="withdrawal-amount">{{selected?.playerName}}<strong>¥{{money(selected?.amount||0)}}</strong></div>
   <div v-if="busy&&!bank" class="withdrawal-loading" role="status">正在加载收款信息…</div>
   <div v-else-if="bank&&bank.channel==='wechat_qr'&&bank.qrCode" class="withdrawal-bank withdrawal-qr-box">
    <p>打手：{{bank.playerName||selected?.playerName}}</p>
    <div class="withdrawal-qr-frame"><img :src="bank.qrCode" alt="打手微信收款二维码" class="withdrawal-qr-image"/></div>
    <small>请使用微信扫描上方收款二维码完成转账，关闭后不再保留画面。</small>
   </div>
   <div v-else-if="bank" class="withdrawal-bank">
    <p>收款人：{{bank.holder}}</p>
    <p>银行：{{bank.bankName}}</p>
    <p>账号：{{bank.bankNumber}}</p>
    <small>当前已通过本人实名与银行卡核验，打款前请人工复核。关闭后不再保留明文。</small>
   </div>
   <template #footer>
    <el-button :disabled="busy" @click="detailsDialog=false">关闭</el-button>
    <template v-if="selected?.status==='pending'">
     <el-button type="danger" plain :disabled="busy" @click="submitAction(selected,'reject')">拒绝</el-button>
     <el-button type="primary" :disabled="busy" @click="submitAction(selected,'paid')">确认已付款</el-button>
    </template>
   </template>
  </el-dialog>
 </div>
</template>
<style scoped>
.withdrawal-desk>.el-alert{margin-bottom:20px}.withdrawal-tools{display:flex;gap:12px;padding:20px;flex-wrap:wrap;align-items:center}.withdrawal-tools>.el-input{max-width:340px}.withdrawal-tools>.el-select{width:150px}.withdrawal-amount{display:flex;justify-content:space-between;align-items:center;margin-bottom:18px;font-size:16px}.withdrawal-amount strong{font-size:26px}.withdrawal-loading{padding:24px 0;text-align:center;color:#989eae}.withdrawal-bank{padding:16px;border:1px solid #41495c;border-radius:10px;margin:12px 0;overflow-wrap:anywhere}.withdrawal-bank small{color:#989eae;line-height:1.8}.withdrawal-qr-frame{display:flex;justify-content:center;margin:12px 0;padding:10px;border-radius:8px;background:#fff}.withdrawal-qr-image{display:block;max-width:100%;max-height:320px;object-fit:contain}
</style>
