<script setup lang="ts">
import { computed, ref } from 'vue';

defineProps<{ modelValue: string; disabled?: boolean }>();
const emit = defineEmits<{ 'update:modelValue': [name: string] }>();
const banks = [
  ['中国工商银行', '工行 ICBC'], ['中国农业银行', '农行 ABC'], ['中国银行', '中行 BOC'],
  ['中国建设银行', '建行 CCB'], ['交通银行', '交行 BCM'], ['中国邮政储蓄银行', '邮储 PSBC'],
  ['招商银行', '招行 CMB'], ['中信银行', '中信 CITIC'], ['中国光大银行', '光大 CEB'],
  ['中国民生银行', '民生 CMBC'], ['兴业银行', '兴业 CIB'], ['上海浦东发展银行', '浦发银行 浦发 SPDB'],
  ['平安银行', '平安 PAB'], ['广发银行', '广发 CGB'], ['华夏银行', '华夏 HXB'],
  ['浙商银行', '浙商 CZB'], ['渤海银行', '渤海 CBHB'], ['恒丰银行', '恒丰 HFB'],
  ['北京银行', '北京 BOB'], ['上海银行', '上海 BOS'], ['江苏银行', '江苏 JSB'],
  ['宁波银行', '宁波 NBCB'], ['南京银行', '南京 NJCB'], ['杭州银行', '杭州 HZB'],
  ['北京农商银行', '北京农村商业银行'], ['上海农商银行', '上海农村商业银行'],
  ['广州农商银行', '广州农村商业银行'], ['深圳农村商业银行', '深圳农商银行'],
  ['江西银行', '江西 JXB'], ['九江银行', '九江 JJCCB'], ['赣州银行', '赣州 GZCB'],
  ['上饶银行', '上饶 SRB'], ['南昌农村商业银行', '南昌农商 江西农商'],
  ['广州银行', '广州 BOG'], ['东莞银行', '东莞 BOD'], ['长沙银行', '长沙 BCS'],
  ['徽商银行', '徽商 HSB'], ['福建海峡银行', '海峡银行 FJHB'], ['厦门银行', '厦门 XMB'],
  ['成都银行', '成都'], ['重庆银行', '重庆 CQCB'], ['重庆农村商业银行', '重庆农商'],
  ['天津银行', '天津 TJCB'], ['大连银行', '大连 BODL'], ['青岛银行', '青岛 QDCCB'],
].map(([name, alias]) => ({ name, alias }));
const open = ref(false);
const query = ref('');
const search = computed(() => query.value.trim().toLowerCase());
const choices = computed(() => banks.filter(({name, alias}) => (name + ' ' + alias).toLowerCase().includes(search.value)));
function toggle() {
  open.value = !open.value;
  query.value = '';
}
function select(name: string) {
  emit('update:modelValue', name);
  open.value = false;
  query.value = '';
}
</script>

<template>
  <view class="bank-selector">
    <button class="bank-trigger" hover-class="club-pressed" :disabled="disabled" :aria-expanded="open" @tap="toggle">
      <text>{{modelValue || '选择开户银行'}}</text><text>{{open?'收起':'选择'}}</text>
    </button>
    <view v-if="open" class="bank-options">
      <input v-model="query" class="form-input" placeholder="搜索银行名称或简称" aria-label="搜索开户银行" :disabled="disabled" :maxlength="40"/>
      <scroll-view v-if="choices.length" :key="search" :scroll-y="choices.length > 4" class="bank-list"
        :style="{height: Math.min(4, choices.length) * 48 + 'px'}">
        <button v-for="bank in choices" :key="bank.name" class="bank-option" hover-class="club-pressed"
          :disabled="disabled" @tap="select(bank.name)">
          <text>{{bank.name}}</text><text v-if="bank.name===modelValue">已选</text>
        </button>
      </scroll-view>
      <view v-else class="bank-empty" role="status">未找到可选银行，请核对名称或联系平台客服。</view>
    </view>
  </view>
</template>

<style scoped>
.bank-trigger,.bank-option { display:flex; align-items:center; justify-content:space-between; gap:8px; min-height:48px; width:100%; padding:8px 12px; text-align:left; font-size:14px; }
.bank-trigger text:first-child,.bank-option text:first-child { min-width:0; overflow-wrap:anywhere; }
.bank-trigger { color:var(--club-text); border:1px solid var(--club-border); border-radius:var(--club-radius-sm); }
.bank-trigger text+text,.bank-option text+text { flex:none; color:var(--club-primary); font-size:12px; }
.bank-trigger[disabled],.bank-option[disabled] { background:transparent; color:var(--club-secondary); opacity:1; }
.bank-options { padding:8px; margin-top:5px; border:1px solid var(--club-border); border-radius:var(--club-radius-sm); }
.bank-option+.bank-option { border-top:1px solid var(--club-border); }
.bank-empty { padding:14px 4px; font-size:13px; color:var(--club-secondary); }
</style>
