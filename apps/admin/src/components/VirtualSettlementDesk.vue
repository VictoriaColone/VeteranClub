<script setup lang="ts">
import {computed,onMounted,onUnmounted,ref,watch} from 'vue';
import {money,type VirtualSettlementOverview} from '@stellar/core';
import {api,httpMode,useStaff} from '../store';

const staff=useStaff();
const overview=ref<VirtualSettlementOverview|null>(null);
const loading=ref(false),loadError=ref('');
const amount=(fen:number)=>`¥${money(fen)}`;
const settlementTime=new Intl.DateTimeFormat('zh-CN',{
  timeZone:'Asia/Shanghai',year:'numeric',month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit',hourCycle:'h23',
});
const virtualHoldDays=computed(()=>overview.value?.virtualHoldDays??3);
const totalPending=computed(()=>overview.value?.pendingOrders.reduce((total,item)=>total+item.memberAmount,0)??0);
const remaining=computed(()=>overview.value?.receipts.reduce((total,item)=>total+item.remaining,0)??0);
let version=0,timer:ReturnType<typeof setInterval>|undefined;

async function load(){
  if(!httpMode||loading.value||(staff.session?.role!=='admin'&&staff.session?.role!=='finance'))return;
  const request=++version;
  loading.value=true;
  try{
    const result=await api.virtualSettlement();
    if(request===version){
      overview.value=result;
      loadError.value='';
    }
  }catch(e){
    if(request===version)loadError.value=e instanceof Error?e.message:'微信结算状态暂时无法加载。';
  }finally{
    if(request===version)loading.value=false;
  }
}
function loadWhenVisible(){
  if(!document.hidden)void load();
}
watch(()=>staff.session?.userId,()=>{
  version++;
  loading.value=false;
  overview.value=null;
  loadError.value='';
  void load();
});
onMounted(()=>{
  if(!httpMode)return;
  void load();
  document.addEventListener('visibilitychange',loadWhenVisible);
  timer=setInterval(loadWhenVisible,30_000);
});
onUnmounted(()=>{
  version++;
  clearInterval(timer);
  document.removeEventListener('visibilitychange',loadWhenVisible);
});
</script>

<template>
  <section v-if="!httpMode" class="panel settlement-unavailable" aria-label="虚拟支付对账">
    <h2>虚拟支付对账</h2>
    <p>微信结算状态只在已连接正式支付渠道的后台展示。</p>
  </section>
  <div v-else class="virtual-settlement">
    <p class="settlement-intro">微信虚拟支付有 T+3 结算期，系统自动核验已结算金额。订单确认完成满 {{virtualHoldDays}} 天且微信结算核验通过后，成员收入可解冻。</p>
    <div v-if="loadError" class="settlement-error settlement-feedback" role="alert">
      <span>{{loadError}}</span>
      <el-button :loading="loading" @click="load">重新加载</el-button>
    </div>
    <div v-if="overview" class="summary-strip">
      <div><span>待对账订单</span><strong>{{overview.pendingOrders.length}} <small>笔</small></strong></div>
      <div><span>待对账成员收入</span><strong>{{amount(totalPending)}}</strong></div>
      <div><span>微信结算单剩余额度</span><strong>{{amount(remaining)}}</strong></div>
    </div>
    <section class="panel settlement-panel" aria-labelledby="virtual-receipts-title" :aria-busy="loading">
      <div class="panel-heading">
        <h2 id="virtual-receipts-title">微信结算单</h2>
        <el-button class="settlement-refresh" :loading="loading" @click="load">刷新状态</el-button>
      </div>
      <ul v-if="overview?.receipts.length" class="settlement-rows">
        <li v-for="item in overview.receipts" :key="item.id" class="settlement-row">
          <div><strong>{{item.reference}}</strong><span class="settlement-meta">微信结算于 {{settlementTime.format(item.settledAt)}}</span></div>
          <dl class="settlement-values">
            <div><dt>结算净额</dt><dd>{{amount(item.amount)}}</dd></div>
            <div><dt>已对账</dt><dd>{{amount(item.allocated)}}</dd></div>
            <div><dt>剩余额度</dt><dd>{{amount(item.remaining)}}</dd></div>
          </dl>
        </li>
      </ul>
      <p v-else-if="loading&&!overview" class="settlement-empty" role="status">正在查询微信结算单…</p>
      <p v-else-if="overview" class="settlement-empty">暂无已确认的微信结算单。</p>
    </section>
    <section class="panel settlement-panel" aria-labelledby="virtual-orders-title" :aria-busy="loading">
      <div class="panel-heading"><h2 id="virtual-orders-title">待对账订单</h2></div>
      <ul v-if="overview?.pendingOrders.length" class="settlement-rows">
        <li v-for="item in overview.pendingOrders" :key="item.orderId" class="settlement-row">
          <div><strong>{{item.orderId}}</strong><span class="settlement-meta">完成于 {{settlementTime.format(item.finishedAt)}} · {{item.memberCount}} 位成员</span></div>
          <dl class="settlement-values">
            <div><dt>订单金额</dt><dd>{{amount(item.orderAmount)}}</dd></div>
            <div><dt>待对账成员收入</dt><dd>{{amount(item.memberAmount)}}</dd></div>
            <div><dt>最早可解冻时间</dt><dd>{{settlementTime.format(item.withdrawableAt)}}</dd></div>
          </dl>
        </li>
      </ul>
      <p v-else-if="loading&&!overview" class="settlement-empty" role="status">正在查询待对账订单…</p>
      <p v-else-if="overview" class="settlement-empty">暂无待对账订单。</p>
    </section>
  </div>
</template>

<style scoped>
.virtual-settlement{display:grid;gap:16px}
.settlement-intro,.settlement-unavailable{color:var(--el-text-color-regular);font-size:13px;line-height:1.6}
.settlement-unavailable,.settlement-feedback{padding:16px}
.settlement-feedback{display:flex;align-items:center;justify-content:space-between;gap:12px;border-radius:var(--el-border-radius-base);background:var(--el-color-danger-light-9)}
.settlement-error{color:var(--el-color-danger-dark-2)}
.summary-strip{margin:0}
.settlement-panel .panel-heading{flex-wrap:wrap}
.settlement-refresh,.settlement-feedback>.el-button{min-height:44px}
.settlement-rows{padding:0;margin:0;list-style:none}
.settlement-row{display:flex;flex-wrap:wrap;align-items:center;gap:12px 24px;padding:14px 20px;border-top:1px solid var(--el-border-color-light)}
.settlement-row>div:first-child{flex:1 1 160px;min-width:0;overflow-wrap:anywhere}
.settlement-meta{display:block;color:var(--el-text-color-regular);margin-top:4px}
.settlement-values{flex:2 1 250px;display:flex;flex-wrap:wrap;gap:10px 22px;margin:0}
.settlement-values div{min-width:76px}
.settlement-values dt{color:var(--el-text-color-regular);font-size:12px}
.settlement-values dd{margin:4px 0 0;font-weight:600;overflow-wrap:anywhere;font-variant-numeric:tabular-nums}
.settlement-empty{color:var(--el-text-color-regular);padding:20px;border-top:1px solid var(--el-border-color-light)}
</style>
