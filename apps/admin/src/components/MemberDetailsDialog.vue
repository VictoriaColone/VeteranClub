<script setup lang="ts">
import { onBeforeUnmount, ref, shallowRef, watch } from 'vue';
import { ApiError, type AdminMemberDetails, type ClubUser } from '@stellar/core';
import { api, useStaff } from '../store';

const props=defineProps<{member:ClubUser|null}>();
const emit=defineEmits<{close:[]; expired:[]}>();
const staff=useStaff();
const details=shallowRef<AdminMemberDetails|null>(null);
const loading=ref(false),error=ref('');
let revision=0;

function clearDetails(){
  revision++;
  details.value=null;
  loading.value=false;
  error.value='';
}

function close(){
  clearDetails();
  emit('close');
}

function onVisibilityChange(open:boolean){
  if(!open)close();
}

async function loadDetails(){
  clearDetails();
  const member=props.member,session=staff.session;
  if(!member||session?.role!=='admin')return;
  const requested=revision;
  const current=()=>requested===revision&&member.id===props.member?.id&&staff.session===session;
  loading.value=true;
  try{
    const result=await api.memberDetails(member.id);
    if(!current())return;
    if(result?.id!==member.id)throw new Error();
    details.value=result;
  }catch(cause){
    if(!current())return;
    if(cause instanceof ApiError&&cause.code===401){clearDetails();emit('expired');return;}
    error.value=cause instanceof ApiError&&cause.code===404?'该用户资料已不可用。':'暂时无法加载成员资料，请重试。';
  }finally{
    if(current())loading.value=false;
  }
}

watch(()=>props.member?.id,loadDetails,{immediate:true});
watch(()=>staff.session,close,{flush:'sync'});
onBeforeUnmount(clearDetails);
</script>

<template>
  <el-dialog :model-value="!!member" title="成员详情" width="min(460px, calc(100% - 32px))"
    destroy-on-close @close="clearDetails" @update:model-value="onVisibilityChange">
    <template v-if="member">
      <div class="member-heading">
        <strong>{{member.name}}</strong>
        <p>{{member.id}}</p>
      </div>
      <div v-if="loading" class="member-feedback" role="status">正在加载成员资料…</div>
      <div v-else-if="error" class="member-feedback" role="alert">
        <p>{{error}}</p>
        <el-button link type="primary" @click="loadDetails">重试</el-button>
      </div>
      <dl v-else-if="details" class="member-fields">
        <div><dt>注册手机号</dt><dd>{{details.phone||'未登记'}}</dd></div>
        <div>
          <dt>收款银行卡</dt>
          <dd v-if="details.bank">
            {{details.bank.bankName}} · 尾号 {{details.bank.lastFour}}
            <span class="member-verification">{{details.bank.verification==='verified'?'已实名核验':'待实名核验'}}</span>
          </dd>
          <dd v-else>未绑定</dd>
        </div>
        <div><dt>小程序微信</dt><dd>{{details.wechatBound?(details.wechatNickname||'已绑定'):details.wechatBound===false?'未绑定':'—'}}</dd></div>
        <div v-if="details.contactWechat"><dt>历史微信号</dt><dd>{{details.contactWechat}}</dd></div>
      </dl>
    </template>
    <template #footer><el-button @click="close">关闭</el-button></template>
  </el-dialog>
</template>

<style scoped>
.member-heading { margin-bottom: 18px; }
.member-heading strong { color: var(--club-text); font-size: 16px; line-height: 1.5; overflow-wrap: anywhere; }
.member-heading p { margin-top: 4px; color: var(--club-secondary); font-size: 12px; overflow-wrap: anywhere; }
.member-feedback { min-height: 76px; display: flex; flex-wrap: wrap; align-items: center; gap: 10px; line-height: 1.6; }
.member-fields { margin: 0; border-top: 1px solid var(--club-border); }
.member-fields > div { display: grid; grid-template-columns: minmax(76px, .4fr) minmax(0, 1fr); gap: 12px; padding: 12px 0; border-bottom: 1px solid var(--club-border); }
.member-fields dt, .member-fields dd { margin: 0; line-height: 1.65; overflow-wrap: anywhere; }
.member-fields dt, .member-verification { color: var(--club-secondary); }
.member-fields dd { color: var(--club-text); }
.member-verification { display: block; font-size: 12px; margin-top: 2px; }
</style>
