<script setup lang="ts">
import {ref} from 'vue';
import EscortDirectory from './EscortDirectory.vue';
import { money, type Game, type Product, type ServiceType } from '@stellar/core';
import UniIcons from '@club-ui/uni-icons/uni-icons.vue';
import GameIcon from './GameIcon.vue';
import {useButtonKeys} from '../services/button-keys';
import {miniOrderAmount} from '../services/mobile-amounts';

defineOptions({ options: { styleIsolation: 'apply-shared' } });
useButtonKeys('.catalog-account[role="button"]');

const props = defineProps<{
  serviceType: ServiceType;
  gameId: string;
  search: string;
  games: Game[];
  products: Product[];
  icpBeian?: string;
  guest?: boolean;
}>();

const emit = defineEmits<{
  service: [type: ServiceType];
  game: [id: string];
  search: [value: string];
  book: [product: Product];
  account: [];
}>();

const directory = ref<InstanceType<typeof EscortDirectory>>();
defineExpose({refreshEscorts: () => directory.value?.refresh()});

const services = [
  { id: 'hourly', title: '招募队员', detail: '按时长组队' },
  { id: 'escort', title: '招募护航', detail: '按约定任务护航' },
] as const;

const gameName = (id: string) => props.games.find((game) => game.id === id)?.name || id;

function updateSearch(event: { detail?: { value?: string } | number; target?: EventTarget | null }) {
  const value = typeof event.detail === 'object' ? event.detail?.value : undefined;
  const input = event.target as HTMLInputElement | null | undefined;
  emit('search', value ?? input?.value ?? '');
}
</script>

<template>
  <view class="club-catalog">
    <view class="catalog-hero">
      <view class="catalog-hero-head">
        <view class="catalog-title">发布招募</view>
        <button v-if="guest" class="catalog-account" hover-class="club-pressed" role="button" tabindex="0" @tap="emit('account')">登录</button>
      </view>
      <text class="catalog-intro">选定游戏和服务，下单后由符合资格的成员接单。</text>
    </view>

    <view class="recruit-switch" role="group" aria-label="招募服务类型">
      <button v-for="service in services" :key="service.id"
        class="recruit-option" :class="{ active: serviceType === service.id }"
        :aria-pressed="serviceType === service.id" hover-class="club-pressed"
        @tap="emit('service', service.id)">
        <text class="recruit-option-title">{{ service.title }}</text>
        <text class="recruit-option-detail">{{ service.detail }}</text>
      </button>
    </view>

    <view class="catalog-games" role="group" aria-label="按游戏筛选">
      <button class="catalog-game" :class="{ active: gameId === 'all' }"
        :aria-pressed="gameId === 'all'" hover-class="club-pressed" @tap="emit('game', 'all')">
        <view class="catalog-all-icon" aria-hidden="true"><view/><view/><view/><view/></view>
        <text>全部游戏</text>
      </button>
      <button v-for="game in games" :key="game.id" class="catalog-game"
        :class="{ active: gameId === game.id }" :aria-pressed="gameId === game.id"
        hover-class="club-pressed" @tap="emit('game', game.id)">
        <GameIcon :game-id="game.id" :size="27"/>
        <text>{{ game.name }}</text>
      </button>
    </view>

    <view class="catalog-section-heading">
      <view class="catalog-section-title">{{ serviceType === 'escort' ? '护航服务' : '组队服务' }}</view>
      <text class="catalog-meta">{{ products.length }} 件在售</text>
    </view>
    <view class="catalog-search">
      <UniIcons type="search" color="#a2aaba" :size="19"/>
      <input :value="search" placeholder="搜索商品或游戏" placeholder-class="catalog-placeholder"
        aria-label="搜索商品或游戏" @input="updateSearch"/>
    </view>

    <view class="catalog-list">
      <view v-for="product in products" :key="product.id" class="catalog-card" hover-class="club-pressed"
        :hover-stay-time="70" @tap="emit('book', product)">
        <view class="catalog-card-heading">
          <view class="catalog-card-service">
            <view class="catalog-service-game">
              <GameIcon :game-id="product.gameId" :size="15"/>
              <text>{{ gameName(product.gameId) }}</text>
            </view>
            <view class="catalog-card-title">{{ product.title }}</view>
          </view>
          <text class="catalog-official">官方</text>
        </view>
        <view v-if="product.description" class="catalog-description">{{ product.description }}</view>
        <view v-if="product.serviceType === 'escort' && product.task" class="catalog-task">任务 · {{ product.task }}</view>
        <view class="catalog-card-footer">
          <view class="catalog-price">
            <!-- #ifdef MP-WEIXIN -->
            <text>{{ miniOrderAmount(product.price) }}</text>
            <!-- #endif -->
            <!-- #ifndef MP-WEIXIN -->
            <text class="catalog-currency">¥</text>{{ money(product.price) }}
            <!-- #endif -->
            <text class="catalog-unit">/ {{ product.serviceType === 'hourly' ? '小时' : '份' }}</text>
          </view>
          <button class="catalog-book" hover-class="club-pressed" hover-stop-propagation @tap.stop="emit('book', product)">
            立即招募 <text class="catalog-arrow" aria-hidden="true">›</text>
          </button>
        </view>
      </view>
      <view v-if="!products.length" class="catalog-card catalog-empty">
        <view class="catalog-card-title">暂无符合条件的商品</view>
        <text class="catalog-meta">试试切换游戏、服务类型或搜索词。</text>
      </view>
    </view>
    <EscortDirectory ref="directory" :games="games" :game-id="gameId" :service-type="serviceType"/>
    <!-- #ifdef H5 -->
    <view v-if="icpBeian" class="catalog-icp">
      <a href="https://beian.miit.gov.cn/" target="_blank" rel="noopener noreferrer">{{ icpBeian }}</a>
    </view>
    <!-- #endif -->
  </view>
</template>

<style scoped lang="scss">
@use "../styles/press-feedback";

.club-catalog {
  color: var(--club-text);
}
.catalog-hero {
  position: relative;
  overflow: hidden;
  padding: 23px 20px 24px;
  border: 1px solid #44365f;
  border-radius: 16px;
  background: linear-gradient(123deg, #252034, #1b1e2b 71%, #26203a);
}
.catalog-hero::after {
  content: '';
  position: absolute;
  right: -53px;
  bottom: -86px;
  width: 190px;
  height: 190px;
  border: 1px solid #baa7f233;
  border-radius: 50%;
  box-shadow: 0 0 0 13px #baa7f20c, 0 0 0 30px #baa7f208;
  pointer-events: none;
}
.catalog-hero-head { position: relative; z-index: 1; display: flex; align-items: center; justify-content: space-between; gap: 8px; margin-bottom: 6px; flex-wrap: wrap; }
.catalog-account { display: inline-flex; flex: none; align-items: center; justify-content: center; min-width: 56px; min-height: 44px; margin: 0; padding: 8px 14px; border-radius: 8px; background: var(--club-primary); color: #1b2412; font-size: 13px; font-weight: 650; line-height: 1.4; text-align: center; }
.catalog-title {
  position: relative;
  z-index: 1;
  color: var(--club-primary);
  font-size: 29px;
  font-weight: 750;
  line-height: 1.18;
}
.catalog-intro {
  position: relative;
  z-index: 1;
  display: block;
  color: #c7bfd7;
  font-size: 13px;
  line-height: 1.55;
}
.recruit-switch {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 9px;
  margin: 14px 0 12px;
}
.recruit-option,
.catalog-game {
  min-width: 0;
  margin: 0;
  border: 1px solid var(--club-border);
  border-radius: var(--club-radius);
  background: var(--club-surface);
}
.recruit-option {
  min-height: 58px;
  padding: 8px;
  color: var(--club-text);
  line-height: 1.35;
}
.recruit-option.active,
.catalog-game.active {
  border-color: var(--club-primary);
  background: var(--club-green-bg);
  color: var(--club-primary);
}
.recruit-option-title,
.recruit-option-detail {
  display: block;
}
.recruit-option-title {
  font-size: 15px;
  font-weight: 700;
}
.recruit-option-detail {
  margin-top: 3px;
  color: var(--club-secondary);
  font-size: 11px;
}
.catalog-games {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 20px;
}
.catalog-game {
  display: flex;
  flex: 0 0 calc((100% - 24px) / 4);
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  min-height: 64px;
  padding: 7px 1px;
  color: var(--club-secondary);
  font-size: 11px;
  white-space: nowrap;
}
.catalog-all-icon {
  display: grid;
  grid-template-columns: repeat(2, 6px);
  grid-template-rows: repeat(2, 6px);
  align-content: center;
  gap: 3px;
  height: 27px;
}
.catalog-all-icon > view {
  border: 1px solid currentColor;
  border-radius: 1px;
}
.catalog-section-heading,
.catalog-card-heading,
.catalog-card-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}
.catalog-section-heading {
  margin-bottom: 10px;
}
.catalog-section-title {
  font-size: 19px;
  font-weight: 750;
}
.catalog-meta {
  color: var(--club-secondary);
  font-size: 12px;
}
.catalog-search {
  display: flex;
  align-items: center;
  gap: 9px;
  min-height: 43px;
  margin-bottom: 13px;
  padding: 0 12px;
  border: 1px solid var(--club-border);
  border-radius: var(--club-radius-sm);
  background: var(--club-surface);
}
.catalog-search input {
  flex: 1;
  min-width: 0;
  color: var(--club-text);
  font-size: 13px;
}
.catalog-placeholder {
  color: var(--club-secondary);
}
.catalog-list {
  display: grid;
  gap: 11px;
}
.catalog-card {
  min-width: 0;
  padding: 15px;
  border: 1px solid var(--club-border);
  border-radius: var(--club-radius);
  background: var(--club-surface);
}
.catalog-card-heading {
  align-items: flex-start;
}
.catalog-card-service {
  flex: 1;
  min-width: 0;
}
.catalog-service-game {
  display: flex;
  align-items: center;
  gap: 5px;
  margin-bottom: 5px;
  color: var(--club-purple);
  font-size: 12px;
}
.catalog-card-title {
  font-size: 16px;
  font-weight: 700;
  line-height: 1.35;
  overflow-wrap: anywhere;
}
.catalog-official {
  flex: none;
  padding: 3px 7px;
  border-radius: 5px;
  background: var(--club-purple-bg);
  color: var(--club-purple);
  font-size: 11px;
}
.catalog-description {
  margin-top: 6px;
  color: var(--club-secondary);
  font-size: 12px;
  line-height: 1.55;
  overflow-wrap: anywhere;
}
.catalog-task {
  margin-top: 6px;
  color: var(--club-text);
  font-size: 12px;
  line-height: 1.55;
  overflow-wrap: anywhere;
}
.catalog-card-footer {
  flex-wrap: wrap;
  margin-top: 12px;
  padding-top: 12px;
  border-top: 1px solid var(--club-border);
}
.catalog-price {
  min-width: 0;
  color: var(--club-primary);
  font-size: 23px;
  font-weight: 750;
  font-variant-numeric: tabular-nums;
}
.catalog-currency {
  padding-right: 2px;
  font-size: 14px;
}
.catalog-unit {
  padding-left: 3px;
  color: var(--club-secondary);
  font-size: 12px;
  font-weight: 400;
}
.catalog-book {
  display: flex;
  flex: none;
  align-items: center;
  justify-content: center;
  gap: 6px;
  min-height: 42px;
  margin: 0 0 0 auto;
  padding: 0 12px;
  border-radius: var(--club-radius-sm);
  background: var(--club-primary);
  color: var(--club-bg);
  font-size: 13px;
  font-weight: 750;
  white-space: nowrap;
}
.catalog-arrow {
  font-size: 20px;
  line-height: 1;
}
.catalog-empty {
  display: grid;
  gap: 6px;
  padding: 20px 14px;
  text-align: center;
}
.catalog-icp {
  margin-top: 22px;
  padding-bottom: 8px;
  text-align: center;
  font-size: 11px;
  color: var(--club-secondary);
}
.catalog-icp a {
  color: inherit;
  text-decoration: none;
}
</style>
