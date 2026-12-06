<script setup lang="ts">
import {computed} from 'vue';
import {orderUnits, serviceLabels, statusLabels, time, type Order} from '@stellar/core';
import {cashAmount, orderAmount} from '../services/mobile-amounts';
import type {orderIncome} from '../services/order-income';
import {orderConfirmation} from '../services/order-confirmation';
import {matchesPersonalOrderScope} from '../services/order-scope';

defineOptions({options: {styleIsolation: 'apply-shared'}});

const props = defineProps<{
  orders: Order[];
  filters: {value: string; label: string}[];
  status: string;
  worker: boolean;
  incomeById: Record<string, ReturnType<typeof orderIncome>>;
  ownerId: string;
  playerId?: string;
  busy: boolean;
  now: number;
  paymentLabel: string;
  nativeCheckout?: boolean;
}>();

const emit = defineEmits<{
  filter: [status: string];
  open: [order: Order];
  pay: [order: Order];
  assistants: [order: Order];
  browse: [];
}>();

const cards = computed(() => props.orders
  .filter(order => matchesPersonalOrderScope(order, props.worker ? 'assigned' : 'created', props.ownerId, props.playerId))
  .map(order => {
    const frozen = order.refundStatus === 'pending' || order.refundStatus === 'processing';
    return {
      order,
      frozen,
      income: props.worker ? props.incomeById[order.id] : null,
      canPay: !props.worker && order.status === 'unpaid' && !frozen,
      canReviewRefund: !!props.nativeCheckout && !props.worker && order.refundStatus === 'processing' && !!order.paymentId,
      canAddAssistant: props.worker && !!props.playerId && order.playerId === props.playerId
        && order.serviceType === 'escort' && order.status === 'accepted' && !frozen,
    };
  }));

const emptyTitle = computed(() => {
  const filter = props.filters.find(item => item.value === props.status);
  if (filter && props.status !== 'all') return `暂无${filter.label}订单`;
  return props.worker ? '暂无接单记录' : '还没有下单记录';
});
const confirmationById = computed(() => Object.fromEntries(cards.value
  .filter(({order}) => order.status === 'confirming')
  .map(({order}) => [order.id, orderConfirmation(order, props.now)])));
</script>

<template>
  <view class="order-list" :class="{'is-worker': props.worker}">
    <scroll-view v-if="props.filters.length" class="order-filters" scroll-x :show-scrollbar="false">
      <view class="order-filter-row">
        <button
          v-for="item in props.filters"
          :key="item.value"
          class="order-filter"
          :class="{'is-selected': item.value === props.status}"
          hover-class="club-pressed"
          @tap="emit('filter', item.value)"
        >{{ item.label }}</button>
      </view>
    </scroll-view>

    <view v-for="card in cards" :key="card.order.id" class="order-list-card" @tap="emit('open', card.order)">
      <view class="order-card-head">
        <view class="order-card-heading">
          <view class="order-card-title">{{ card.order.productTitle || `${card.order.gameName} · ${serviceLabels[card.order.serviceType]}` }}</view>
          <view class="order-card-units">{{ orderUnits(card.order) }}<text v-if="!props.worker && card.order.serviceType === 'hourly'"> · {{ orderAmount(card.order.unitPrice) }} / 小时</text></view>
        </view>
        <text class="order-card-status" :class="card.frozen ? 'is-hold' : `is-${card.order.status}`">
          {{ card.frozen ? '售后处理中' : statusLabels[card.order.status] }}
        </text>
      </view>

      <view class="order-card-meta">
        <view class="order-card-row"><text>游戏区服</text><text>{{ card.order.gameName }} · {{ card.order.region }}</text></view>
        <view class="order-card-row"><text>下单时间</text><text>{{ time(card.order.createdAt) }}</text></view>
        <view v-if="card.order.preferredPlayerId" class="order-card-row">
          <text>服务安排</text><text class="order-card-invitation">定向邀请</text>
        </view>
        <view v-if="confirmationById[card.order.id]" class="order-card-row">
          <text>验收进度</text><text>{{ confirmationById[card.order.id]?.label }}</text>
        </view>
      </view>

      <view class="order-card-foot">
        <view v-if="!props.worker || card.income" class="order-card-total">
          <text class="order-card-total-label">{{ props.worker ? card.income?.amountLabel : '订单金额' }}</text>
          <text class="order-card-amount">{{ props.worker ? cashAmount(card.income?.amount ?? 0) : orderAmount(card.order.amount) }}</text>
          <text v-if="card.income" class="order-card-income" :class="{'is-hold': card.income.status === 'frozen'}">{{ card.income.label }}</text>
        </view>
        <view class="order-card-actions">
          <button class="order-details" hover-class="club-pressed" @tap.stop="emit('open', card.order)">
            查看详情 <text class="order-details-arrow">›</text>
          </button>
          <button
            v-if="card.canPay"
            class="order-action"
            hover-class="club-pressed"
            :disabled="props.busy"
            @tap.stop="emit('pay', card.order)"
          >{{ props.paymentLabel }}</button>
          <button v-if="card.canReviewRefund" class="order-action" hover-class="club-pressed" :disabled="props.busy"
            @tap.stop="emit('pay', card.order)">查看退款进度</button>
          <button
            v-if="card.canAddAssistant"
            class="order-action"
            hover-class="club-pressed"
            :disabled="props.busy"
            @tap.stop="emit('assistants', card.order)"
          >添加副手</button>
        </view>
      </view>
    </view>

    <view v-if="!cards.length" class="order-empty">
      <view class="order-empty-title">{{ emptyTitle }}</view>
      <button v-if="!props.worker" class="order-action" hover-class="club-pressed" @tap="emit('browse')">选择服务</button>
    </view>
  </view>
</template>

<style scoped lang="scss">
@use "../styles/press-feedback";

.order-list { min-width: 0; }
.order-filters {
  width: 100%;
  margin-bottom: 16px;
  border-bottom: 1px solid var(--club-border);
  white-space: nowrap;
}
.order-filter-row { display: inline-flex; align-items: stretch; min-width: 100%; gap: 6px; }
.order-filter {
  flex: 1 0 auto;
  min-height: 44px;
  padding: 8px 10px;
  border-bottom: 2px solid transparent;
  color: var(--club-secondary);
  font-size: 12px;
  white-space: nowrap;
}
.order-filter.is-selected { border-bottom-color: var(--club-primary); color: var(--club-primary); font-weight: 650; }
.is-worker .order-filter.is-selected { border-bottom-color: var(--club-purple); color: var(--club-purple); }
.order-list-card, .order-empty {
  margin: 0 0 12px;
  padding: 16px;
  border: 1px solid var(--club-border);
  border-radius: var(--club-radius);
  background: var(--club-surface);
}
.order-card-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 10px; }
.order-card-heading { flex: 1; min-width: 0; }
.order-card-title { color: var(--club-text); font-size: 16px; font-weight: 650; line-height: 1.45; overflow-wrap: anywhere; }
.order-card-units { margin-top: 5px; color: var(--club-secondary); font-size: 12px; line-height: 1.6; overflow-wrap: anywhere; }
.order-card-status {
  flex: 0 0 auto;
  padding: 3px 8px;
  border-radius: 5px;
  background: var(--club-purple-bg);
  color: var(--club-purple);
  font-size: 11px;
  font-weight: 600;
  line-height: 1.5;
  white-space: nowrap;
}
.order-card-status.is-unpaid, .order-card-status.is-serving, .order-card-status.is-completed {
  background: var(--club-green-bg);
  color: var(--club-primary);
}
.order-card-status.is-cancelled { background: var(--club-bg); color: var(--club-secondary); }
.order-card-status.is-hold { background: var(--club-bg); color: var(--club-warning); }
.order-card-meta { display: flex; flex-direction: column; gap: 6px; margin: 14px 0; }
.order-card-row { display: flex; gap: 8px; font-size: 12px; line-height: 1.55; }
.order-card-row > text:first-child { flex: 0 0 66px; color: var(--club-secondary); }
.order-card-row > text:last-child { flex: 1; min-width: 0; color: var(--club-text); overflow-wrap: anywhere; }
.order-card-row > .order-card-invitation:last-child { color: var(--club-purple); }
.order-card-foot { display: flex; flex-wrap: wrap; align-items: flex-end; gap: 6px; padding-top: 12px; border-top: 1px solid var(--club-border); }
.order-card-total { display: flex; flex: 1 1 100px; min-width: 0; flex-direction: column; align-items: flex-start; gap: 2px; }
.order-card-total-label, .order-card-income { color: var(--club-secondary); font-size: 11px; line-height: 1.5; }
.order-card-amount { color: var(--club-primary); font-size: 20px; font-weight: 650; line-height: 1.35; white-space: nowrap; }
.order-card-income.is-hold { color: var(--club-warning); }
.order-card-actions { display: flex; flex-wrap: wrap; align-items: center; gap: 6px; margin-left: auto; }
.order-details, .order-action {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: 40px;
  padding: 7px 8px;
  border-radius: var(--club-radius-sm);
  font-size: 12px;
  font-weight: 600;
  white-space: nowrap;
}
.order-details { gap: 3px; color: var(--club-purple); }
.order-details-arrow { font-size: 17px; line-height: 1; }
.order-action { padding-right: 12px; padding-left: 12px; background: var(--club-primary); color: #1b2412; }
.order-empty { padding: 28px 16px; text-align: center; }
.order-empty-title { color: var(--club-secondary); font-size: 14px; }
.order-empty > .order-action { margin-top: 14px; }
</style>
