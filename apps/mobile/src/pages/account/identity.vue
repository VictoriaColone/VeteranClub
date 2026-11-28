<script setup lang="ts">
import {computed,onUnmounted,ref} from 'vue';
import {onShow,onHide,onResize} from '@dcloudio/uni-app';
import UniIcons from '@club-ui/uni-icons/uni-icons.vue';
import {type UserIdentity} from '@stellar/core';
import {api,useIdentity,httpMode} from '../../store';
import {accountHeaderStyle,accountPageStyle,getPlatformLayout,isWeixinMiniProgram} from '../../services/platform';
const identity=useIdentity(),layout=ref(getPlatformLayout());
const pageStyle=computed(()=>accountPageStyle(layout.value)),headerStyle=computed(()=>accountHeaderStyle(layout.value));
const demoMode=isWeixinMiniProgram&&!httpMode;
const details=ref<UserIdentity|null>(null),name=ref(''),idNumber=ref(''),consent=ref(false),busy=ref(false),loading=ref(true),error=ref('');
function back(){uni.navigateBack({fail:()=>uni.reLaunch({url:'/pages/index/index'})});}
function clear(){name.value='';idNumber.value='';consent.value=false;}
async function load(){
  loading.value=true;error.value='';details.value=null;
  try{if(!identity.session)await identity.restore();const user=identity.session?.userId;if(!user)throw new Error('请先返回首页登录');const result=await api.userIdentity();if(identity.session?.userId===user)details.value=result;}
  catch(e){error.value=e instanceof Error?e.message:'信息加载失败';}finally{loading.value=false;}
}
async function submit(){
  if(demoMode||busy.value||!details.value)return;
  if(!consent.value){error.value='请先阅读并同意身份信息处理说明';return;}
  busy.value=true;error.value='';const user=identity.session?.userId;
  try{const result=await api.submitIdentity({name:name.value.trim(),idNumber:idNumber.value.trim().toUpperCase(),consent:true,consentVersion:details.value.consentVersion});clear();if(identity.session?.userId===user)details.value=result;}
  catch(e){error.value=e instanceof Error?e.message:'提交失败，请重试';}finally{busy.value=false;}
}
onShow(()=>{layout.value=getPlatformLayout();void load();});
onResize(()=>{layout.value=getPlatformLayout();});
onHide(clear);onUnmounted(clear);
</script>

<template>
  <view class="account-subpage" :style="pageStyle">
    <view class="account-subpage-nav" :style="headerStyle">
      <button hover-class="club-pressed" class="account-subpage-back" aria-label="返回我的" @tap="back">
        <UniIcons type="arrow-left" :size="22" color="#e9ebf1"/>
      </button>
      <view class="account-subpage-title">实名认证</view>
    </view>
    <scroll-view scroll-y class="account-subpage-scroll" :show-scrollbar="false">
      <view class="account-subpage-body">
        <view class="account-subpage-summary">
          <view class="account-subpage-icon"><UniIcons type="person" :size="23" color="#d9fd88"/></view>
          <view>
            <view class="account-subpage-heading">{{demoMode?'体验身份信息':'身份登记'}}</view>
            <view class="account-subpage-note">{{demoMode?'仅展示模拟资料，请勿填写真实证件。':'用于身份登记与年龄判断，信息加密保存。'}}</view>
          </view>
        </view>
        <view v-if="loading" class="account-subpage-group account-subpage-feedback" role="status">正在加载…</view>
        <template v-else-if="details">
          <view v-if="details.status==='self_declared'" class="account-subpage-group">
            <view class="account-subpage-row identity-status">
              <text class="account-subpage-heading">{{demoMode?'模拟身份资料':'身份信息已提交'}}</text>
              <text class="identity-age" :class="{minor:!details.adult}">{{details.adult?'已满18周岁':'未满18周岁'}}</text>
            </view>
            <view class="account-subpage-row">
              <text class="account-subpage-row-label">姓名</text><text class="account-subpage-row-value">{{details.maskedName}}</text>
            </view>
            <view class="account-subpage-row">
              <text class="account-subpage-row-label">身份证号</text><text class="account-subpage-row-value">{{details.maskedIdNumber}}</text>
            </view>
            <view v-if="!demoMode" class="account-subpage-note identity-footnote">年龄根据填写的证件信息计算。修改身份信息请联系平台客服。</view>
          </view>
          <template v-else-if="!demoMode">
            <view class="account-subpage-group account-subpage-form">
              <view class="form-label">真实姓名</view>
              <input v-model="name" class="form-input" aria-label="真实姓名" :maxlength="60" placeholder="与身份证一致的姓名" placeholder-class="field-placeholder" :cursor-spacing="24" :disabled="busy"/>
              <view class="form-label">身份证号码</view>
              <input v-model="idNumber" class="form-input" aria-label="身份证号码" type="idcard" :maxlength="18" placeholder="18位居民身份证号码" placeholder-class="field-placeholder" :cursor-spacing="24" :disabled="busy"/>
              <view class="account-subpage-note">平台仅为身份登记、年龄判断及账号去重处理姓名和身份证号码。身份证不会展示给其他用户，提交后仅展示脱敏信息。暂不受理未满14周岁用户的身份信息。</view>
              <button hover-class="club-pressed" class="account-subpage-consent" role="checkbox" :aria-checked="consent" :disabled="busy" @tap="consent=!consent">
                <view class="account-subpage-check" :class="{checked:consent}">{{consent?'✓':''}}</view><text>我已阅读并同意上述身份信息处理说明</text>
              </button>
            </view>
            <view class="account-subpage-action">
              <button hover-class="club-pressed" class="primary full" :disabled="busy||!consent||name.trim().length<2||idNumber.trim().length!==18" @tap="submit">{{busy?'正在提交…':'提交身份信息'}}</button>
            </view>
          </template>
          <view v-if="!demoMode" class="account-subpage-note identity-disclosure">
            <UniIcons type="info" :size="16" color="#aaaebe"/><text>当前为用户填报，尚未接入权威身份核验，不代表证件已验真或本人认证通过。</text>
          </view>
        </template>
        <view v-if="error" class="account-subpage-feedback account-subpage-error" role="alert">
          {{error}}<button hover-class="club-pressed" v-if="!details" class="secondary small" @tap="load">重新加载</button>
        </view>
      </view>
    </scroll-view>
  </view>
</template>

<style lang="scss">@import "../../styles/mobile.scss";</style>
<style scoped lang="scss">
@use "../../styles/account-layout";

.identity-status { align-items: center; flex-wrap: wrap; }
.identity-age { padding: 4px 8px; border-radius: 6px; background: var(--club-green-bg); color: var(--club-primary); font-size: 11px; }
.identity-age.minor { background: var(--club-raised); color: var(--club-warning); }
.identity-footnote { margin: 0 16px; padding: 12px 0 15px; border-top: 1px solid var(--club-border); }
.identity-disclosure { display: flex; align-items: flex-start; gap: 8px; margin: 16px 2px 0; }
</style>
