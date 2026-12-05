<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue';
import { ApiError, type EscortProfile, type Product } from '@stellar/core';
import UniIcons from '@club-ui/uni-icons/uni-icons.vue';
import EscortAvatar from './EscortAvatar.vue';
import { api, useIdentity } from '../store';
import { useButtonKeys } from '../services/button-keys';
import { canRecruitMember, escortStatus } from '../services/escort-catalog';

defineOptions({options:{styleIsolation:'apply-shared'}});
const props = defineProps<{ product: Product; selected: EscortProfile | null; disabled: boolean }>();
const emit = defineEmits<{ select: [EscortProfile | null] }>();
const identity = useIdentity();
const expanded = ref(false);
const search = ref('');
const baseMembers = ref<EscortProfile[]>([]);
const results = ref<EscortProfile[]>([]);
const resultsFor = ref('');
const loading = ref(false);
const error = ref('');
const confirmed = ref<EscortProfile | null>(null);
const rejectedId = ref('');
let revision = 0;
let selectionRevision = 0;
let searchTimer: ReturnType<typeof setTimeout> | undefined;

const query = computed(() => search.value.trim());
const unavailable = computed(() => !!props.selected && rejectedId.value === props.selected.id);
const selectedProfile = computed(() => confirmed.value?.id === props.selected?.id ? confirmed.value : props.selected);
const matches = computed(() => {
  const source = resultsFor.value === query.value ? results.value : baseMembers.value;
  const selected = selectedProfile.value;
  const verified = confirmed.value;
  const choices = source.map(member => verified && member.id === verified.id ? verified : member);
  if (selected && !unavailable.value && !source.some(member => member.id === selected.id)) choices.unshift(selected);
  const name = query.value.toLowerCase();
  return choices.filter(member => member.id !== rejectedId.value
    && canRecruitMember(member, props.product, identity.session?.playerId)
    && member.name.toLowerCase().includes(name));
});
const selectedInResults = computed(() => matches.value.some(member => member.id === props.selected?.id));
const resultHeight = computed(() => Math.min(matches.value.length, 4) * 56 + 'px');

useButtonKeys('.checkout-member-picker uni-button[role="button"], .checkout-member-picker uni-button[role="radio"]');
defineExpose({unavailable});

async function refresh() {
  clearTimeout(searchTimer);
  const request = ++revision;
  const term = query.value;
  loading.value = true;
  error.value = '';
  try {
    const data = await api.escorts(props.product.gameId, props.product.serviceType, term || undefined);
    if (request !== revision) return;
    if (!term) baseMembers.value = data;
    results.value = data;
    resultsFor.value = term;
  } catch (cause) {
    if (request === revision) error.value = cause instanceof Error ? cause.message : '成员列表暂时无法加载';
  } finally {
    if (request === revision) loading.value = false;
  }
}

async function checkSelected() {
  const id = props.selected?.id;
  const request = ++selectionRevision;
  if (!id) return;
  try {
    const member = await api.escort(id);
    if (request !== selectionRevision || id !== props.selected?.id) return;
    confirmed.value = member.id === id ? member : null;
    rejectedId.value = member.id === id && canRecruitMember(member, props.product, identity.session?.playerId) ? '' : id;
  } catch (cause) {
    if (request === selectionRevision && id === props.selected?.id && cause instanceof ApiError
        && (cause.code === 403 || cause.code === 404)) rejectedId.value = id;
  }
}

function toggle() {
  if (props.disabled) return;
  expanded.value = !expanded.value;
  if (expanded.value) {
    void refresh();
    void checkSelected();
  } else {
    clearTimeout(searchTimer);
    revision++;
    search.value = '';
  }
}

watch(query, () => {
  if (!expanded.value) return;
  clearTimeout(searchTimer);
  revision++;
  loading.value = true;
  error.value = '';
  searchTimer = setTimeout(refresh, 250);
}, {flush:'sync'});

watch(() => props.selected?.id, () => {
  selectionRevision++;
  confirmed.value = null;
  rejectedId.value = '';
});

function select(member: EscortProfile | null) {
  if (!props.disabled) emit('select', member);
}

function moveRadio(event: KeyboardEvent) {
  // #ifdef H5
  const keys = ['ArrowDown', 'ArrowRight', 'ArrowUp', 'ArrowLeft', 'Home', 'End'];
  if (props.disabled || event.defaultPrevented || !keys.includes(event.key) || !(event.target instanceof HTMLElement)) return;
  const group = event.target.closest('.checkout-member-picker [role="radiogroup"]');
  if (!group) return;
  const buttons = Array.from(group.querySelectorAll<HTMLElement>('[role="radio"]'));
  const index = buttons.indexOf(event.target);
  if (index < 0) return;
  event.preventDefault();
  const step = event.key === 'ArrowUp' || event.key === 'ArrowLeft' ? -1 : 1;
  let next = (index + step + buttons.length) % buttons.length;
  if (event.key === 'Home') next = 0;
  if (event.key === 'End') next = buttons.length - 1;
  buttons[next].focus();
  buttons[next].click();
  // #endif
}

watch(() => [props.product.id, identity.session?.userId, identity.session?.playerId], () => {
  clearTimeout(searchTimer);
  revision++;
  selectionRevision++;
  baseMembers.value = [];
  results.value = [];
  confirmed.value = null;
  rejectedId.value = '';
  search.value = '';
  error.value = '';
  loading.value = false;
  if (expanded.value) {
    void refresh();
    void checkSelected();
  }
});
onMounted(() => {
  // #ifdef H5
  document.addEventListener('keydown', moveRadio, true);
  // #endif
});
onUnmounted(() => {
  clearTimeout(searchTimer);
  revision++;
  selectionRevision++;
  // #ifdef H5
  document.removeEventListener('keydown', moveRadio, true);
  // #endif
});
</script>

<template>
  <view class="checkout-member-picker">
    <button class="picker-trigger" role="button" :tabindex="disabled ? -1 : 0" :disabled="disabled"
      :aria-expanded="expanded" :aria-label="'选择成员，当前' + (selectedProfile?.name || '公开招募')"
      hover-class="club-pressed" @tap="toggle">
      <view class="trigger-summary">
        <text class="picker-title">指定成员</text>
        <text class="picker-value">{{ selectedProfile?.name || '不指定，公开招募' }}</text>
      </view>
      <view class="trigger-action"><text>{{ expanded ? '收起' : selected ? '更换成员' : '选择成员' }}</text>
        <UniIcons :type="expanded ? 'top' : 'bottom'" :size="15" color="currentColor"/>
      </view>
    </button>
    <view v-if="unavailable" class="picker-status" role="alert">所选成员当前不可选，请更换成员或选择公开招募。</view>
    <view v-else-if="!expanded && selectedProfile?.busy" class="picker-status">成员正在服务，预约时间由成员确认。</view>

    <view v-if="expanded" class="picker-panel">
      <view class="picker-search">
        <UniIcons type="search" :size="18" color="var(--club-secondary)"/>
        <input v-model="search" class="member-search-input" aria-label="搜索成员昵称" placeholder="搜索成员昵称"
          placeholder-class="field-placeholder" :maxlength="64" :disabled="disabled"/>
      </view>
      <view class="picker-options" role="radiogroup" aria-label="招募成员" :aria-busy="loading">
        <button class="picker-row public-row" role="radio" :aria-checked="!selected" :tabindex="selectedInResults ? -1 : 0"
          aria-label="公开招募，不指定成员" :disabled="disabled" hover-class="club-pressed" @tap="select(null)">
          <text class="row-name">公开招募</text>
          <text class="row-state">不指定成员</text>
          <view class="radio-mark" :class="{checked:!selected}" aria-hidden="true">{{ !selected ? '✓' : '' }}</view>
        </button>
        <view v-if="loading && !matches.length" class="picker-status" role="status">正在加载成员…</view>
        <view v-else-if="error" class="picker-status" role="status">{{ error }}
          <button class="picker-retry" role="button" tabindex="0" hover-class="club-pressed" :disabled="disabled" @tap="refresh">重新加载</button>
        </view>
        <view v-else-if="!matches.length" class="picker-status" role="status">
          {{ search.trim() ? '没有找到匹配的成员' : '该服务暂无可选成员' }}
        </view>
        <scroll-view v-if="matches.length" scroll-y class="candidate-scroll" :style="{height:resultHeight}">
          <button v-for="member in matches" :key="member.id" class="picker-row" role="radio" :disabled="disabled"
            :aria-checked="selected?.id===member.id" :tabindex="selected?.id===member.id ? 0 : -1"
            :aria-label="member.name+'，'+escortStatus(member)" hover-class="club-pressed" @tap="select(member)">
            <EscortAvatar :profile="member"/>
            <text class="row-name">{{ member.name }}</text>
            <text class="row-state">{{ escortStatus(member) }}</text>
            <view class="radio-mark" :class="{checked:selected?.id===member.id}" aria-hidden="true">{{ selected?.id===member.id ? '✓' : '' }}</view>
          </button>
        </scroll-view>
      </view>
    </view>
  </view>
</template>

<style scoped>
.checkout-member-picker { min-width:0; padding:3px 14px; border:1px solid var(--club-border); border-radius:var(--club-radius); background:var(--club-surface); }
.picker-trigger,.picker-row,.trigger-action,.picker-search { display:flex; align-items:center; gap:8px; }
.picker-trigger { width:100%; min-height:58px; justify-content:space-between; text-align:left; }
.trigger-summary { display:grid; gap:4px; min-width:0; }
.picker-title,.row-name { font-size:15px; font-weight:650; }
.picker-value,.picker-status,.row-state { color:var(--club-secondary); font-size:13px; }
.picker-value,.row-name { overflow:hidden; white-space:nowrap; text-overflow:ellipsis; }
.trigger-action { flex:none; color:var(--club-primary); font-size:13px; }
.picker-panel { padding:8px 0 6px; border-top:1px solid var(--club-border); }
.picker-search { min-height:44px; padding:0 10px; border:1px solid var(--club-border); border-radius:var(--club-radius-sm); background:var(--club-bg); }
.member-search-input { flex:1; min-width:0; color:var(--club-text); font-size:15px; }
.picker-options { margin-top:6px; }
.picker-row { width:100%; min-width:0; height:56px; padding:0 2px; border-top:1px solid var(--club-border); text-align:left; --escort-avatar-size:32px; --escort-avatar-font:15px; }
.public-row { height:48px; border-top:0; }
.row-name { flex:1; min-width:0; }
.row-state { flex:none; font-size:12px; }
.radio-mark { display:flex; align-items:center; justify-content:center; flex:none; width:19px; height:19px; border:1px solid var(--club-secondary); border-radius:50%; }
.radio-mark.checked { border-color:var(--club-primary); background:var(--club-primary); color:var(--club-bg); font-size:13px; font-weight:750; }
.picker-status { padding:5px 0 10px; line-height:1.5; }
.picker-retry { min-height:44px; padding:0 6px; color:var(--club-primary); }
.checkout-member-picker button:focus-visible,.picker-search:focus-within { outline:2px solid var(--club-primary); outline-offset:-2px; }
</style>
