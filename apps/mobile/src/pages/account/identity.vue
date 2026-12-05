<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue';
import { onHide, onResize, onShow } from '@dcloudio/uni-app';
import UniIcons from '@club-ui/uni-icons/uni-icons.vue';
import { ApiError, type UserIdentity } from '@stellar/core';
import { accountServiceAvailable, api, useIdentity } from '../../store';
import { accountHeaderStyle, accountPageStyle, getPlatformLayout } from '../../services/platform';

const identity = useIdentity();
const layout = ref(getPlatformLayout());
const pageStyle = computed(() => accountPageStyle(layout.value));
const headerStyle = computed(() => accountHeaderStyle(layout.value));
const details = ref<UserIdentity | null>(null);
const name = ref('');
const idNumber = ref('');
const consent = ref(false);
const numberFocused = ref(false);
const loading = ref(true);
const checkingSession = ref(false);
const busy = ref(false);
const error = ref('');
const invalidField = ref<'name' | 'number' | 'consent' | null>(null);
const owner = computed(() => identity.session?.userId);
const demo = !accountServiceAvailable;
const submitted = computed(() => details.value?.status === 'self_declared');
const displayName = computed(() => {
  const masked = details.value?.maskedName;
  if (!masked || demo) return masked || '—';
  return Array.from(masked)[0] + '**';
});
const displayNumber = computed(() => {
  const masked = details.value?.maskedIdNumber || '';
  if (demo) return masked || '—';
  const tail = masked.match(/(\d{3}[\dX])$/i);
  return tail ? '•••• ' + tail[1] : '已隐藏';
});
let visible = false;
let revision = 0;
let visibilityCheck = 0;

function back() {
  uni.navigateBack({fail: () => uni.reLaunch({url: '/pages/index/index'})});
}
function clearDraft() {
  name.value = '';
  idNumber.value = '';
  consent.value = false;
  numberFocused.value = false;
  invalidField.value = null;
}
function reset() {
  revision++;
  details.value = null;
  loading.value = true;
  busy.value = false;
  error.value = '';
  clearDraft();
}
function checkOwner(value: UserIdentity, userId: string) {
  if (!demo && value.userId !== userId) throw new Error('账号信息已变化，请重新加载。');
}
async function load(restore = true) {
  if (!visible) return;
  reset();
  const request = revision;
  try {
    if (restore && accountServiceAvailable) await identity.restore();
    if (request !== revision) return;
    const userId = owner.value;
    if (!userId) throw new Error('请先返回首页登录，再查看身份资料。');
    const result = await api.userIdentity();
    if (request !== revision || owner.value !== userId) return;
    checkOwner(result, userId);
    details.value = result;
  } catch (cause) {
    if (request === revision) error.value = cause instanceof Error ? cause.message : '暂时无法加载资料，请重试。';
  } finally {
    if (request === revision) loading.value = false;
  }
}
async function submit() {
  const userId = owner.value;
  const current = details.value;
  if (demo || !visible || busy.value || loading.value || !userId || current?.userId !== userId || current.status !== 'missing') return;
  invalidField.value = null;
  error.value = '';
  if (name.value.trim().length < 2) {invalidField.value = 'name'; return;}
  if (!/^[1-9]\d{16}[\dX]$/i.test(idNumber.value.trim())) {invalidField.value = 'number'; return;}
  if (!consent.value) {
    invalidField.value = 'consent';
    // #ifdef H5
    document.getElementById('identity-consent')?.focus();
    // #endif
    return;
  }

  busy.value = true;
  const request = revision;
  try {
    const result = await api.submitIdentity({
      name: name.value.trim(), idNumber: idNumber.value.trim().toUpperCase(), consent: true,
      consentVersion: current.consentVersion, expectedUserId: userId,
    });
    if (request !== revision || owner.value !== userId) return;
    if (result.userId !== userId) { await load(); return; }
    clearDraft();
    details.value = result;
  } catch (cause) {
    if (request !== revision) return;
    if (cause instanceof ApiError && (cause.code === 401 || cause.code === 409)) {
      await load();
    } else {
      error.value = cause instanceof Error ? cause.message : '提交未完成，请重试。';
    }
  } finally {
    if (revision === request) busy.value = false;
  }
}

// Pinia can switch the active user while this page is still on screen. Invalidate
// the previous request before a delayed success, error or finally can update it.
watch(owner, () => {
  reset();
  const request = revision;
  void nextTick(() => { if (visible && revision === request) void load(false); });
}, {flush: 'sync'});

function hide() {
  visible = false;
  visibilityCheck++;
  checkingSession.value = false;
  reset();
}
onShow(() => {
  visible = true;
  layout.value = getPlatformLayout();
  void load();
});
onHide(hide);
onResize(() => { layout.value = getPlatformLayout(); });
onUnmounted(hide);

// #ifdef H5
async function recheckSession() {
  if (!visible || demo) return;
  const check = ++visibilityCheck;
  checkingSession.value = true;
  if (document.hidden) return;
  try {
    await identity.restore();
  } catch {
    if (visible && check === visibilityCheck) await load();
  } finally {
    if (visible && check === visibilityCheck) checkingSession.value = false;
  }
}
function activateButton(event: KeyboardEvent) {
  if (!visible || event.defaultPrevented || event.isComposing || (event.key !== 'Enter' && event.key !== ' ')) return;
  const target = event.target;
  if (!(target instanceof HTMLElement) || target !== document.activeElement || !target.matches('.identity-page uni-button[tabindex]')) return;
  event.preventDefault();
  if (!event.repeat && !target.hasAttribute('disabled')) target.click();
}
onMounted(() => {
  document.addEventListener('visibilitychange', recheckSession);
  document.addEventListener('keydown', activateButton, true);
});
onUnmounted(() => {
  document.removeEventListener('visibilitychange', recheckSession);
  document.removeEventListener('keydown', activateButton, true);
});
// #endif
</script>

<template>
  <view class="account-subpage identity-page" :style="pageStyle">
    <view class="account-subpage-nav" :style="headerStyle">
      <button hover-class="club-pressed" class="account-subpage-back" role="button" tabindex="0" aria-label="返回我的" @tap="back">
        <UniIcons type="arrow-left" :size="22" color="currentColor"/>
      </button>
      <view class="account-subpage-title" role="heading" aria-level="1">实名认证</view>
    </view>
    <scroll-view scroll-y class="account-subpage-scroll" :show-scrollbar="false">
      <view class="account-subpage-body">
        <view v-if="loading || checkingSession" class="identity-card notice" role="status">正在读取当前账号的身份资料…</view>
        <view v-else-if="!details" class="identity-card notice">
          <view role="alert">{{error}}</view>
          <button hover-class="club-pressed" class="secondary" role="button" tabindex="0" @tap="load()">重新加载</button>
        </view>
        <template v-else>
          <view class="identity-intro">
            <view class="identity-icon" aria-hidden="true"><UniIcons type="person" :size="24" color="currentColor"/></view>
            <view class="intro-text">
              <view class="identity-title" role="heading" aria-level="2">{{demo?'体验身份资料':submitted?'身份资料已登记':'登记本人身份资料'}}</view>
              <view class="identity-subtitle">{{demo?'仅展示模拟资料。':'当前为本人填报，尚未联网核验。'}}</view>
            </view>
          </view>
          <view v-if="submitted" class="identity-card">
            <view class="card-title">当前账号的登记资料</view>
            <view class="info-row"><text>姓名</text><text>{{displayName}}</text></view>
            <view class="info-row"><text>身份证号</text><text>{{displayNumber}}</text></view>
            <view class="info-row"><text>登记年龄</text><text class="age" :class="{minor:!details.adult}">{{details.adult?'已满18周岁':'未满18周岁'}}</text></view>
            <view v-if="!demo" class="card-footnote">年龄按填报的证件号码计算。如需更正，请联系平台客服。</view>
          </view>
          <view v-else-if="demo" class="identity-card notice">当前体验账号暂无模拟身份资料。</view>
          <template v-else>
            <view class="identity-card identity-form">
              <label for="declared-name" class="identity-label">真实姓名</label>
              <input id="declared-name" v-model="name" class="form-input" aria-label="真实姓名" :aria-invalid="invalidField==='name'" :aria-describedby="invalidField==='name'?'name-error':undefined" :focus="invalidField==='name'" :maxlength="60" placeholder="请输入身份证上的姓名" placeholder-class="field-placeholder" :cursor-spacing="24" :disabled="busy" @input="invalidField=null"/>
              <view id="name-error" v-if="invalidField==='name'" class="field-error" role="alert">请填写身份证上的完整姓名。</view>
              <label for="declared-number" class="identity-label">居民身份证号</label>
              <input id="declared-number" v-model="idNumber" class="form-input" aria-label="身份证号码" :aria-invalid="invalidField==='number'" :aria-describedby="invalidField==='number'?'number-error':undefined" :focus="invalidField==='number'" type="idcard" :password="!numberFocused" :maxlength="18" placeholder="请输入18位证件号码" placeholder-class="field-placeholder" :cursor-spacing="24" :disabled="busy" @focus="numberFocused=true" @blur="numberFocused=false" @input="invalidField=null"/>
              <view id="number-error" v-if="invalidField==='number'" class="field-error" role="alert">请填写18位证件号码，末位可以是 X。</view>
              <view class="consent-description">姓名和证件号用于身份登记与年龄判断，平台加密保存。暂不受理未满14周岁的用户登记。</view>
              <button id="identity-consent" hover-class="club-pressed" class="account-subpage-consent" :aria-describedby="invalidField==='consent'?'consent-error':undefined" tabindex="0" role="checkbox" :aria-checked="consent" :disabled="busy" @tap="consent=!consent;invalidField=null">
                <view aria-hidden="true" class="account-subpage-check" :class="{checked:consent}">{{consent?'✓':''}}</view>
                <text>我填报的是本人资料，并同意上述信息处理说明</text>
              </button>
              <view id="consent-error" v-if="invalidField==='consent'" class="field-error" role="alert">提交前请阅读并勾选本人填报和信息处理说明。</view>
              <view v-if="error" class="field-error" role="alert">{{error}}</view>
              <button hover-class="club-pressed" class="primary full identity-submit" role="button" tabindex="0" :disabled="busy" :aria-busy="busy" @tap="submit">{{busy?'正在提交…':'提交身份信息'}}</button>
            </view>
          </template>
          <view v-if="!demo" class="account-note"><view class="account-note-title">多个账号如何登记？</view>同一张身份证可以用于你本人的多个账号。每个账号需单独提交，只能查看本账号的登记资料。</view>
        </template>
      </view>
    </scroll-view>
  </view>
</template>

<style lang="scss">@import "../../styles/mobile.scss";</style>
<style scoped lang="scss">
@use "../../styles/account-layout";

.identity-page .account-subpage-back { min-height: 48px; flex-basis: 48px; }
.identity-page button:focus-visible, .identity-page input:focus-within { outline: 2px solid var(--club-primary); outline-offset: 2px; }
.identity-intro { display: flex; gap: 14px; align-items: center; margin: 4px 0 20px; }
.identity-icon { display: flex; align-items: center; justify-content: center; width: 48px; height: 48px; flex: none; color: var(--club-primary); background: var(--club-green-bg); border-radius: var(--club-radius); }
.intro-text { min-width: 0; }
.identity-title { font-size: 21px; line-height: 1.45; font-weight: 680; }
.identity-subtitle, .consent-description, .card-footnote, .account-note { color: var(--club-secondary); font-size: 14px; line-height: 1.7; }
.identity-subtitle { margin-top: 3px; }
.identity-card { padding: 20px; border: 1px solid var(--club-border); border-radius: var(--club-radius); background: var(--club-surface); }
.notice { color: var(--club-secondary); line-height: 1.6; }
.notice button { margin: 12px 0 0; min-height: 46px; }
.card-title, .identity-label, .account-note-title { color: var(--club-text); font-weight: 600; line-height: 1.5; }
.card-title { margin-bottom: 8px; font-size: 17px; }
.info-row { display: flex; align-items: baseline; justify-content: space-between; gap: 12px; padding: 13px 0; border-bottom: 1px solid var(--club-border); line-height: 1.5; }
.info-row>text:first-child { flex-shrink: 0; color: var(--club-secondary); }
.info-row>text:last-child { min-width: 0; overflow-wrap: anywhere; text-align: right; }
.age { color: var(--club-primary); }
.age.minor { color: var(--club-warning); }
.card-footnote { margin-top: 14px; }
.identity-label { display: block; margin: 18px 0 7px; font-size: 15px; }
.identity-label:first-child { margin-top: 0; }
.identity-form .form-input { box-sizing: border-box; width: 100%; min-height: 48px; font-size: 16px; }
.consent-description { margin-top: 20px; padding-top: 16px; border-top: 1px solid var(--club-border); }
.account-subpage-consent { align-items: center; min-height: 48px; margin: 4px 0; font-size: 14px; }
.field-error { margin: 8px 0; color: var(--club-danger); font-size: 14px; line-height: 1.55; }
.identity-submit { min-height: 48px; margin-top: 12px; }
.account-note { margin: 16px 4px 0; }
.account-note-title { margin-bottom: 3px; }
@media (max-width: 350px) { .identity-card { padding: 16px; } }
</style>
