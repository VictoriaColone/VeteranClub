<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue';
import { ArrowDown, ArrowUp, Refresh } from '@element-plus/icons-vue';
import { ApiError, money, type AdminWalletOverview } from '@stellar/core';
import { api, useStaff } from '../store';
import VirtualSettlementDesk from './VirtualSettlementDesk.vue';
import WithdrawalDesk from './WithdrawalDesk.vue';

const props = defineProps<{ pendingWithdrawals?: number; readonly?: boolean }>();
const emit = defineEmits<{ expired: []; pendingCount: [count: number] }>();
const staff = useStaff();
const sections = [
  { id: 'platform', label: '平台收益' },
  { id: 'members', label: '打手收益' },
] as const;
const statuses = [
  { key: 'balance', label: '余额' },
  { key: 'withdrawing', label: '提现中' },
  { key: 'withdrawn', label: '已提现' },
] as const;
const active = ref<(typeof sections)[number]['id']>('platform');
const overview = ref<AdminWalletOverview | null>(null);
const loading = ref(false);
const loadError = ref('');
const settlementOpen = ref(false);
const withdrawalsOpen = ref(false);
const sectionLabel = computed(() => active.value === 'platform' ? '平台收益' : '打手收益');
const deskPendingCount = ref<number | null>(null);
const pendingCount = computed(() => deskPendingCount.value ?? props.pendingWithdrawals ?? 0);
function onPendingCount(count: number) {
  deskPendingCount.value = count;
  emit('pendingCount', count);
}
const amount = (fen: number) => `¥${money(fen)}`;
let version = 0;
let refreshTimer: ReturnType<typeof setInterval> | undefined;

async function load(page = overview.value?.members.page ?? 1) {
  const owner = staff.session;
  if (!['admin', 'finance', 'viewer'].includes(owner?.role || '')) return;
  const request = ++version;
  const current = () => request === version && staff.session === owner;
  loading.value = true;
  loadError.value = '';
  try {
    const result = await api.adminWalletOverview(page);
    if (current()) overview.value = result;
  } catch (error) {
    if (!current()) return;
    if (error instanceof ApiError && error.code === 401) emit('expired');
    else loadError.value = error instanceof Error ? error.message : '收益暂时无法加载';
  } finally {
    if (current()) loading.value = false;
  }
}

function refreshWhenVisible() {
  if (!document.hidden && !loading.value) void load();
}

watch(() => staff.session, () => {
  version++;
  overview.value = null;
  active.value = 'platform';
  loadError.value = '';
  loading.value = false;
  settlementOpen.value = false;
  withdrawalsOpen.value = false;
  void load(1);
});

onMounted(() => {
  void load(1);
  document.addEventListener('visibilitychange', refreshWhenVisible);
  refreshTimer = setInterval(refreshWhenVisible, 30_000);
});

onUnmounted(() => {
  version++;
  document.removeEventListener('visibilitychange', refreshWhenVisible);
  clearInterval(refreshTimer);
});
</script>

<template>
  <div class="wallet-overview">
    <div class="panel wallet-toolbar">
      <nav class="table-tabs wallet-sections" aria-label="钱包分类">
        <button v-for="section in sections" :key="section.id" type="button"
          :class="{active:active===section.id}" :aria-pressed="active===section.id"
          aria-controls="wallet-overview-pane" @click="active=section.id">
          {{section.label}}
          <span v-if="section.id==='members'&&pendingCount" class="todo-badge">{{pendingCount}}</span>
        </button>
      </nav>
      <el-button :icon="Refresh" :loading="loading" @click="load()">刷新收益</el-button>
    </div>

    <el-alert v-if="loadError" :title="loadError" type="error" :closable="false" show-icon />
    <p v-if="loading&&!overview" class="panel wallet-loading" role="status">正在查询钱包收益…</p>

    <section id="wallet-overview-pane" class="wallet-overview-pane" :aria-label="sectionLabel" :aria-busy="loading">
      <template v-if="active==='platform'">
        <div v-if="overview" class="panel wallet-platform">
          <dl class="wallet-metrics">
            <div class="wallet-primary"><dt>平台收益</dt><dd>{{amount(overview.platform.profit)}}</dd></div>
            <div><dt>订单净额</dt><dd>{{amount(overview.platform.orderNet)}}</dd></div>
            <div><dt>打手报酬</dt><dd>{{amount(overview.platform.memberCost)}}</dd></div>
          </dl>
          <p class="wallet-note">按已完成订单的实付金额扣除已确认退款和打手报酬计算，展示扣除支付手续费前的收益。</p>
        </div>

        <div class="panel wallet-disclosure">
          <button type="button" :aria-expanded="settlementOpen" aria-controls="wallet-channel-progress"
            @click="settlementOpen=!settlementOpen">
            渠道对账进度 <el-icon><component :is="settlementOpen?ArrowUp:ArrowDown"/></el-icon>
          </button>
          <div v-show="settlementOpen" id="wallet-channel-progress" class="wallet-disclosure-body">
            <VirtualSettlementDesk v-if="settlementOpen" />
          </div>
        </div>
      </template>

      <template v-else>
        <template v-if="overview">
          <div class="panel wallet-platform">
            <dl class="wallet-metrics">
              <div v-for="{key,label} in statuses" :key="key" :class="{'wallet-primary':key==='balance'}">
                <dt>{{label}}</dt><dd>{{amount(overview.members[key])}}</dd>
              </div>
            </dl>
            <p class="wallet-note">余额包含待解冻报酬。提交后的提现金额计入提现中，确认付款后计入已提现。</p>
          </div>

          <section class="panel wallet-member-table" aria-labelledby="wallet-member-heading">
            <div class="panel-heading"><h2 id="wallet-member-heading">打手资金明细</h2></div>
            <table v-if="overview.members.items.length">
              <thead><tr><th scope="col">打手</th><th v-for="{key,label} in statuses" :key="key" scope="col">{{label}}</th></tr></thead>
              <tbody>
                <tr v-for="member in overview.members.items" :key="member.playerId">
                  <th scope="row">{{member.name}}</th>
                  <td v-for="{key} in statuses" :key="key">{{amount(member[key])}}</td>
                </tr>
              </tbody>
            </table>
            <p v-else class="wallet-empty">暂无打手资金记录。</p>
            <div v-if="overview.members.totalCount>overview.members.pageSize" class="table-pagination">
              <el-pagination aria-label="打手资金明细分页" :current-page="overview.members.page" :disabled="loading"
                :page-size="overview.members.pageSize" :total="overview.members.totalCount" :pager-count="5"
                layout="prev, pager, next" background @current-change="load" />
            </div>
          </section>
        </template>

        <div class="panel wallet-disclosure">
          <button type="button" :aria-expanded="withdrawalsOpen" aria-controls="wallet-withdrawal-desk"
            @click="withdrawalsOpen=!withdrawalsOpen">
            <span class="wallet-disclosure-title">提现审批 <span v-if="pendingCount" class="todo-badge">{{pendingCount}}</span></span>
            <el-icon><component :is="withdrawalsOpen?ArrowUp:ArrowDown"/></el-icon>
          </button>
          <div v-show="withdrawalsOpen" id="wallet-withdrawal-desk" class="wallet-disclosure-body">
            <WithdrawalDesk v-if="withdrawalsOpen" :readonly="props.readonly" @updated="load()" @pending-count="onPendingCount" />
          </div>
        </div>
      </template>
    </section>
  </div>
</template>

<style scoped>
.wallet-overview,.wallet-overview-pane{display:grid;min-width:0;gap:16px}
.wallet-toolbar{display:flex;align-items:center;justify-content:space-between;flex-wrap:wrap;gap:8px 16px;padding:0 16px 0 0}
.wallet-toolbar>.el-button,.wallet-sections>button{min-height:44px}
.wallet-sections{flex:1 1 auto;border-bottom:0}
.wallet-sections>button{margin:0}
.wallet-loading,.wallet-empty{margin:0;padding:20px;color:var(--el-text-color-regular)}
.wallet-platform{padding:20px}
.wallet-metrics{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:12px;margin:0}
.wallet-metrics>div{display:grid;align-content:center;gap:7px;padding:14px;border:1px solid var(--el-border-color-lighter);border-radius:10px}
.wallet-metrics dt{color:var(--el-text-color-regular);font-size:13px;line-height:1.5}
.wallet-metrics dd{margin:0;color:var(--el-text-color-primary);font-size:clamp(17px,2vw,26px);font-variant-numeric:tabular-nums;font-weight:700;overflow-wrap:anywhere}
.wallet-metrics>.wallet-primary{background:var(--el-color-primary-light-9);border-color:var(--el-color-primary-light-7)}
.wallet-note{margin:12px 0 0;color:var(--el-text-color-regular);font-size:13px;line-height:1.6}
.wallet-member-table table{width:100%;table-layout:fixed;border-collapse:collapse;font-size:13px}
.wallet-member-table th,.wallet-member-table td{padding:12px 16px;border-top:1px solid var(--el-border-color-lighter);line-height:1.5;text-align:right;overflow-wrap:anywhere}
.wallet-member-table th:first-child{width:28%;text-align:left}
.wallet-member-table thead th{color:var(--el-text-color-regular);font-weight:600;background:var(--el-fill-color-lighter)}
.wallet-member-table td{font-variant-numeric:tabular-nums}
.wallet-member-table .table-pagination{justify-content:flex-end}
.wallet-disclosure>button{display:flex;align-items:center;justify-content:space-between;gap:12px;width:100%;min-height:52px;padding:12px 20px;text-align:left;font-size:14px;font-weight:600;color:var(--el-text-color-primary)}
.wallet-disclosure-title{display:inline-flex;align-items:center;gap:8px}
.wallet-disclosure>button:hover{background:var(--el-fill-color-lighter)}
.wallet-disclosure>button:focus-visible,.wallet-sections>button:focus-visible{outline:2px solid var(--el-color-primary);outline-offset:-3px}
.wallet-disclosure-body{min-width:0;padding:0 16px 16px}
@media(max-width:560px){
  .wallet-toolbar{padding-right:10px}
  .wallet-sections{gap:8px;padding-inline:10px}
  .wallet-platform{padding:12px}
  .wallet-metrics{gap:6px}
  .wallet-metrics>div{padding:8px}
  .wallet-member-table th,.wallet-member-table td{padding-inline:6px;font-size:12px}
  .wallet-disclosure-body{padding-inline:8px}
}
</style>
