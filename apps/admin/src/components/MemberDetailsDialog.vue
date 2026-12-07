<script setup lang="ts">
import { onBeforeUnmount, ref, shallowRef, watch } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { ApiError, time, type AdminMemberDetails, type ClubUser } from '@stellar/core';
import { api, useStaff } from '../store';
import { encodePayeeQrFile } from '../payee-qr';

const props=defineProps<{member:ClubUser|null}>();
const emit=defineEmits<{close:[]; expired:[]}>();
const staff=useStaff();
const details=shallowRef<AdminMemberDetails|null>(null);
const loading=ref(false),savingQr=ref(false),error=ref(''),previewOpen=ref(false);
const qrInput=ref<HTMLInputElement|null>(null);
let revision=0;

function clearDetails(){
  revision++;
  details.value=null;
  loading.value=false;
  savingQr.value=false;
  previewOpen.value=false;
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

function chooseQrFile(){
  if(savingQr.value||!details.value?.isPlayer)return;
  if(qrInput.value)qrInput.value.value='';
  qrInput.value?.click();
}

async function onQrSelected(event:Event){
  const input=event.target as HTMLInputElement|null;
  const file=input?.files?.[0];
  if(input)input.value='';
  if(!file)return;
  await updatePayeeQr(async()=>encodePayeeQrFile(file),'微信收款二维码已保存');
}

async function removePayeeQr(){
  if(savingQr.value||!details.value?.wechatPayeeQr)return;
  try{
    await ElMessageBox.confirm('移除后，该打手钱包将不再显示「提现到微信」入口（已提交的提现申请不受影响）。确认移除吗？','移除收款二维码',{
      confirmButtonText:'确认移除',cancelButtonText:'取消',type:'warning'
    });
  }catch{return;}
  await updatePayeeQr(async()=>'','已移除微信收款二维码');
}

async function updatePayeeQr(buildPayload:()=>Promise<string>,successText:string){
  const member=props.member,session=staff.session,currentDetails=details.value;
  if(!member||!currentDetails||session?.role!=='admin'||savingQr.value)return;
  const requested=revision;
  const active=()=>requested===revision&&member.id===props.member?.id&&staff.session===session;
  savingQr.value=true;
  try{
    const payload=await buildPayload();
    if(!active())return;
    const saved=await api.saveMemberWechatPayeeQr(member.id,payload);
    if(!active())return;
    details.value={...currentDetails,wechatPayeeQr:saved.wechatPayeeQr,wechatPayeeQrUpdatedAt:saved.wechatPayeeQrUpdatedAt};
    if(!saved.wechatPayeeQr)previewOpen.value=false;
    ElMessage.success(successText);
  }catch(cause){
    if(!active())return;
    if(cause instanceof ApiError&&cause.code===401){clearDetails();emit('expired');return;}
    ElMessage.error(cause instanceof Error?cause.message:'收款二维码保存失败');
  }finally{
    if(active())savingQr.value=false;
  }
}

watch(()=>props.member?.id,loadDetails,{immediate:true});
watch(()=>staff.session,close,{flush:'sync'});
onBeforeUnmount(clearDetails);
</script>

<template>
  <el-dialog :model-value="!!member" title="成员详情" width="min(480px, calc(100% - 32px))"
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
        <div><dt>默认微信号</dt><dd>{{details.contactWechat||'未填写'}}</dd></div>
        <div v-if="details.isPlayer">
          <dt>微信收款码</dt>
          <dd>
            <input ref="qrInput" type="file" accept="image/jpeg,image/png,image/webp" class="qr-file-input" @change="onQrSelected"/>
            <template v-if="details.wechatPayeeQr">
              <div class="payee-qr-preview">
                <button type="button" class="payee-qr-thumb-btn" title="点击放大查看收款码" @click="previewOpen=true">
                  <img :src="details.wechatPayeeQr" alt="打手微信收款二维码" class="payee-qr-thumb"/>
                </button>
                <div class="payee-qr-meta">
                  <span>已配置（打手端可发起提现到微信）</span>
                  <span v-if="details.wechatPayeeQrUpdatedAt" class="member-verification">更新于 {{time(details.wechatPayeeQrUpdatedAt)}}</span>
                  <div class="payee-qr-actions">
                    <el-button size="small" :loading="savingQr" @click="chooseQrFile">更换收款码</el-button>
                    <el-button size="small" type="danger" plain :disabled="savingQr" @click="removePayeeQr">移除</el-button>
                  </div>
                </div>
              </div>
            </template>
            <template v-else>
              <div class="payee-qr-empty">
                <span>未配置</span>
                <span class="member-verification">配置后打手钱包才会显示「提现到微信」</span>
                <div class="payee-qr-actions">
                  <el-button size="small" type="primary" :loading="savingQr" @click="chooseQrFile">上传收款码</el-button>
                </div>
              </div>
            </template>
          </dd>
        </div>
      </dl>
    </template>
    <template #footer><el-button :disabled="savingQr" @click="close">关闭</el-button></template>
  </el-dialog>

  <el-dialog v-model="previewOpen" title="微信收款二维码预览" width="min(380px, calc(100% - 32px))" append-to-body>
    <div v-if="details?.wechatPayeeQr" class="payee-qr-full-wrap">
      <img :src="details.wechatPayeeQr" alt="打手微信收款二维码大图" class="payee-qr-full"/>
    </div>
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
.qr-file-input { display: none; }
.payee-qr-preview { display: flex; align-items: flex-start; gap: 12px; flex-wrap: wrap; }
.payee-qr-thumb-btn { padding: 4px; border: 1px solid var(--club-border); border-radius: 8px; background: #fff; cursor: zoom-in; }
.payee-qr-thumb { display: block; width: 76px; height: 76px; object-fit: contain; }
.payee-qr-meta { flex: 1; min-width: 140px; }
.payee-qr-actions { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 8px; }
.payee-qr-full-wrap { display: flex; justify-content: center; padding: 8px; background: #fff; border-radius: 10px; }
.payee-qr-full { display: block; max-width: 100%; max-height: 440px; object-fit: contain; }
</style>
