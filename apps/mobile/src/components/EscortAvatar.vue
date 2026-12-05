<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { apiRequestUrl, type EscortProfile } from '@stellar/core';
defineOptions({options:{styleIsolation:'apply-shared'}});
const props = defineProps<{ profile: EscortProfile }>();
const failed = ref(false);
const initial = computed(() => Array.from(props.profile.name.trim())[0] || '护');
const src = computed(() => {
  const url = props.profile.avatarUrl;
  if (!url) return '';
  if (/^data:image\/jpeg;base64,/i.test(url)) return url;
  if (url.split('?')[0] !== '/v1/catalog/escorts/' + props.profile.id + '/avatar') return '';
  try { return apiRequestUrl(import.meta.env.VITE_API_BASE_URL || '/api', url); }
  catch { return ''; }
});
watch(src, () => { failed.value = false; });
</script>

<template>
  <view class="escort-avatar" aria-hidden="true">
    <image v-if="src && !failed" :src="src" mode="aspectFill" lazy-load @error="failed = true"/>
    <text v-else>{{ initial }}</text>
  </view>
</template>

<style scoped>
.escort-avatar { display:flex; flex:none; align-items:center; justify-content:center; width:var(--escort-avatar-size,48px); height:var(--escort-avatar-size,48px); overflow:hidden; border-radius:14px; background:var(--club-purple-bg); color:var(--club-purple); font-size:var(--escort-avatar-font,21px); font-weight:700; }
.escort-avatar image { display:block; width:100%; height:100%; }
</style>
