<script setup lang="ts">
import { computed, getCurrentInstance, nextTick, onMounted, onUnmounted, ref, watch } from 'vue';
import { qualifiedGames, type EscortProfile, type Game, type ServiceType } from '@stellar/core';
import UniIcons from '@club-ui/uni-icons/uni-icons.vue';
import EscortAvatar from './EscortAvatar.vue';
import { api, useIdentity } from '../store';
import { escortStatus } from '../services/escort-catalog';
import { useButtonKeys } from '../services/button-keys';

defineOptions({options:{styleIsolation:'apply-shared'}});
const props = defineProps<{ gameId:string; serviceType:ServiceType; games:Game[] }>();
useButtonKeys('.escort-directory uni-button[role="button"]');
const identity=useIdentity();
const members=ref<EscortProfile[]>([]);
const loading=ref(true), error=ref('');
let request=0;
const position=ref(0);
const scrollTarget=ref('');
const anchor=(id:string)=>'escort-card-'+id;
const instance=getCurrentInstance();
let moveVersion=0;
let keyboardRoot:HTMLElement|undefined;
const visible = computed(() => members.value.filter(member => member.id !== identity.session?.playerId
  && props.games.some(game => (props.gameId === 'all' || game.id === props.gameId)
    && qualifiedGames(member,props.serviceType).includes(game.id))));
function gameNames(member:EscortProfile) {
  const ids=qualifiedGames(member,props.serviceType);
  return props.games.filter(game=>ids.includes(game.id)).map(game=>game.name).join(' · ');
}
async function refresh() {
  const revision=++request;
  loading.value=true; error.value='';
  try {
    const data=await api.escorts(props.gameId==='all'?undefined:props.gameId,props.serviceType);
    if(revision===request) members.value=data;
  } catch (e) {
    if(revision===request) error.value=e instanceof Error?e.message:'护航者列表暂时无法加载';
  } finally {
    if(revision===request) loading.value=false;
  }
}
watch(()=>[props.gameId,props.serviceType,identity.session?.userId,identity.session?.playerId],()=>{
  members.value=[]; void refresh();
},{immediate:true});
function scrollToCard(index:number) {
  const member=visible.value[index];
  if(!member)return;
  const version=++moveVersion;
  position.value=index;
  scrollTarget.value='';
  void nextTick(()=>{
    if(version===moveVersion)scrollTarget.value=anchor(member.id);
  });
}

function trackScroll(event:{detail:{scrollLeft:number;scrollWidth:number}}) {
  const count=visible.value.length;
  if(count<2 || !event.detail.scrollWidth)return;
  // The strip has a 12px gap between equal-width cards and no trailing gap.
  const stride=(event.detail.scrollWidth+12)/count;
  position.value=Math.min(count-1,Math.max(0,Math.round(event.detail.scrollLeft/stride)));
}

watch(()=>visible.value.map(member=>member.id),(ids,previous)=>{
  if(!ids.length){
    moveVersion++;
    position.value=0;
    scrollTarget.value='';
    return;
  }
  if(previous?.length===ids.length && ids.every((id,index)=>id===previous[index]))return;
  const oldId=previous?.[position.value];
  scrollToCard(oldId?Math.max(0,ids.indexOf(oldId)):0);
});

function moveFocus(event:KeyboardEvent) {
  // #ifdef H5
  if(event.defaultPrevented || event.altKey || event.metaKey || event.ctrlKey ||
      !(event.target instanceof HTMLElement) || !event.target.matches('.directory-member'))return;
  const keys=['ArrowLeft','ArrowRight','Home','End'];
  if(!keys.includes(event.key) || !keyboardRoot)return;
  const buttons=Array.from(keyboardRoot.querySelectorAll<HTMLElement>('.directory-member'));
  const index=buttons.indexOf(event.target);
  if(index<0)return;
  event.preventDefault();
  let next=event.key==='ArrowLeft'?Math.max(0,index-1):Math.min(buttons.length-1,index+1);
  if(event.key==='Home')next=0;
  if(event.key==='End')next=buttons.length-1;
  buttons[next].focus({preventScroll:true});
  scrollToCard(next);
  // #endif
}
onMounted(()=>{
  // #ifdef H5
  keyboardRoot=instance?.proxy?.$el;
  keyboardRoot?.addEventListener('keydown',moveFocus);
  // #endif
});
onUnmounted(()=>{
  request++;
  moveVersion++;
  // #ifdef H5
  keyboardRoot?.removeEventListener('keydown',moveFocus);
  // #endif
});
defineExpose({refresh});
function detail(member:EscortProfile) {
  const url='/pages/catalog/escort?id='+encodeURIComponent(member.id)+'&game='+encodeURIComponent(props.gameId)+'&type='+props.serviceType;
  uni.navigateTo({url});
}
</script>

<template>
  <view class="escort-directory" role="region" aria-label="可选成员">
    <view class="directory-heading">
      <view class="directory-title" role="heading" aria-level="2">可选成员</view>
      <text v-if="!error && (!loading || visible.length)" class="directory-count">{{visible.length}} 位</text>
      <view v-if="visible.length>1 && !error" class="rail-controls" role="group" aria-label="浏览成员卡片">
        <button class="rail-control" role="button" tabindex="0" aria-label="上一张成员卡片"
          :aria-disabled="position===0" :class="{muted:position===0}" hover-class="club-pressed" @tap="scrollToCard(position-1)">
          <UniIcons type="arrow-left" :size="17" color="currentColor"/>
        </button>
        <button class="rail-control" role="button" tabindex="0" aria-label="下一张成员卡片"
          :aria-disabled="position>=visible.length-1" :class="{muted:position>=visible.length-1}"
          hover-class="club-pressed" @tap="scrollToCard(position+1)">
          <UniIcons type="arrow-right" :size="17" color="currentColor"/>
        </button>
      </view>
    </view>
    <view v-if="error" class="directory-state" role="status">
      <text>{{error}}</text>
      <button class="directory-retry" hover-class="club-pressed" role="button" tabindex="0" @tap="refresh">重新加载</button>
    </view>
    <view v-else-if="loading && !visible.length" class="directory-state" role="status">正在加载成员…</view>
    <view v-else-if="!visible.length" class="directory-state">当前游戏和招募类型下暂无可选成员</view>
    <scroll-view v-else class="directory-rail" scroll-x :show-scrollbar="false"
      :scroll-into-view="scrollTarget" @scroll="trackScroll">
      <view class="directory-track" :class="{single:visible.length===1}">
        <button v-for="member in visible" :id="anchor(member.id)" :key="member.id" class="directory-member"
          role="button" tabindex="0" hover-class="club-pressed"
          :aria-label="'查看'+member.name+'的成员详情，'+escortStatus(member)+'，'+gameNames(member)" @tap="detail(member)">
          <view class="member-top">
            <EscortAvatar :profile="member"/>
            <view class="member-identity">
              <text class="directory-name">{{member.name}}</text>
              <text class="directory-status" :class="{available:member.available&&!member.busy}">{{escortStatus(member)}}</text>
            </view>
          </view>
          <view class="member-info">
            <text class="directory-games">{{gameNames(member)}}</text>
            <text v-if="member.bio" class="directory-bio">{{member.bio}}</text>
          </view>
          <view class="member-detail"><text>查看详情</text><UniIcons type="arrow-right" :size="14" color="currentColor"/></view>
        </button>
      </view>
    </scroll-view>
  </view>
</template>

<style scoped>
.escort-directory { width:100%; min-width:0; max-width:100%; margin-top:22px; color:var(--club-text); }
.directory-heading,.rail-controls,.rail-control,.member-top,.member-detail { display:flex; align-items:center; }
.directory-heading { gap:8px; min-height:44px; margin-bottom:6px; }
.directory-title { font-size:19px; font-weight:750; }
.directory-count,.directory-games,.directory-status,.directory-state { color:var(--club-secondary); }
.directory-count,.directory-games,.directory-bio { font-size:13px; }
.rail-controls { margin-left:auto; }
.rail-control { flex:none; justify-content:center; width:44px; height:44px; border-radius:var(--club-radius-sm); color:var(--club-text); }
.rail-control.muted { color:var(--club-muted); opacity:.56; }
.directory-rail { display:block; width:100%; min-width:0; max-width:100%; }
.directory-track { display:flex; align-items:stretch; gap:12px; width:100%; min-width:0; }
.directory-member { display:flex; flex:0 0 80%; flex-direction:column; align-items:flex-start; width:80%; min-width:0; min-height:155px; gap:13px; padding:15px; border:1px solid var(--club-border); border-radius:var(--club-radius); background:var(--club-surface); color:var(--club-text); text-align:left; white-space:normal; }
.single .directory-member { width:100%; flex-basis:100%; }
.member-top { width:100%; gap:10px; --escort-avatar-size:44px; --escort-avatar-font:20px; }
.member-identity,.member-info { min-width:0; }
.member-identity { flex:1; }
.directory-name,.directory-status,.directory-games,.directory-bio { display:block; }
.directory-name,.directory-games { overflow:hidden; text-overflow:ellipsis; white-space:nowrap; }
.directory-name { font-size:17px; font-weight:700; }
.directory-status { margin-top:3px; font-size:12px; }
.directory-status.available { color:var(--club-primary); }
.member-info { flex:1; width:100%; }
.directory-bio { display:-webkit-box; overflow:hidden; -webkit-line-clamp:2; -webkit-box-orient:vertical; margin-top:4px; overflow-wrap:anywhere; line-height:1.45; }
.member-detail { gap:3px; color:var(--club-primary); font-size:13px; font-weight:600; }
.directory-state { padding:17px 14px; border:1px solid var(--club-border); border-radius:var(--club-radius); line-height:1.55; background:var(--club-surface); }
.directory-retry { display:block; min-height:44px; padding:0 10px; color:var(--club-primary); }
.escort-directory button:focus-visible { outline:2px solid var(--club-primary); outline-offset:-3px; }
</style>
