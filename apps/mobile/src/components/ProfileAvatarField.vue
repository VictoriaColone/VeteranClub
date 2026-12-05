<script setup lang="ts">
defineOptions({options:{styleIsolation:'apply-shared'}});
defineProps<{label:string;value:string;initial:string;disabled:boolean;processing:boolean}>();
const emit=defineEmits<{choose:[];remove:[]}>();
</script>

<template>
  <view class="avatar-field">
    <view class="avatar-preview" aria-hidden="true">
      <image v-if="value" :src="value" mode="aspectFill"/>
      <text v-else>{{initial}}</text>
    </view>
    <view class="avatar-options">
      <text class="avatar-title">{{label}}</text>
      <view class="avatar-actions">
        <button class="avatar-pick" hover-class="club-pressed" role="button" :tabindex="disabled?-1:0"
          :disabled="disabled" :aria-disabled="disabled" :aria-label="label+'，选择图片'" @tap="emit('choose')">
          {{processing?'正在处理…':value?'更换图片':'选择图片'}}
        </button>
        <button v-if="value" class="avatar-clear" hover-class="club-pressed" role="button" :tabindex="disabled?-1:0"
          :disabled="disabled" :aria-disabled="disabled" :aria-label="'移除'+label" @tap="emit('remove')">移除</button>
      </view>
    </view>
  </view>
</template>

<style scoped lang="scss">
@use "../styles/press-feedback";
.avatar-field { display:flex; align-items:center; gap:14px; padding:0 0 15px; }
.avatar-preview { display:flex; align-items:center; justify-content:center; flex:0 0 64px; height:64px; border-radius:16px; overflow:hidden; background:var(--club-green-bg); color:var(--club-primary); font-size:25px; font-weight:650; }
.avatar-preview image { display:block; width:100%; height:100%; }
.avatar-options { min-width:0; }
.avatar-title { color:var(--club-text); font-size:14px; font-weight:600; }
.avatar-actions { display:flex; align-items:center; flex-wrap:wrap; gap:8px; }
.avatar-actions button { display:inline-flex; align-items:center; justify-content:center; min-height:44px; min-width:44px; margin:0; padding:0 5px; color:var(--club-secondary); background:transparent; font-size:13px; line-height:1.4; }
.avatar-actions .avatar-pick { color:var(--club-purple); }
.avatar-actions button[disabled] { color:var(--club-muted); background:transparent; opacity:1; }
</style>
