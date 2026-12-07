<script setup lang="ts">
import {computed} from 'vue';
import {CLUB_NAME} from '@stellar/core';
import {useButtonKeys} from '../services/button-keys';
import UniIcons from '@club-ui/uni-icons/uni-icons.vue';

defineOptions({options:{styleIsolation:'apply-shared'}});
useButtonKeys('.club-account-role[role="button"], .club-account-edit[role="button"]');
type WorkRole='buyer'|'worker';

const props=withDefaults(defineProps<{
  name:string;
  avatar?:string;
  bio?:string;
  role:WorkRole;
  canWork:boolean;
  shortcuts:{status:string;label:string;count:number;icon:string}[];
  walletVisible:boolean;
  identityStatus:string;
  busy:boolean;
  logoutVisible?:boolean;
  securityVisible?:boolean;
}>(),{logoutVisible:true,securityVisible:true});

const emit=defineEmits<{
  'select-role':[role:WorkRole];
  'open-orders':[status?:string];
  'edit-profile':[];
  onboarding:[];
  wallet:[];
  identity:[];
  security:[];
  help:[];
  logout:[];
}>();

const roles=[{id:'buyer',label:'用户'},{id:'worker',label:'护航'}] as const;
const isWorker=computed(()=>props.role==='worker');
const initial=computed(()=>Array.from(props.name.trim())[0]||'✳');
const iconColor=computed(()=>isWorker.value?'#d9fd88':'#baa7f2');
</script>

<template>
  <view class="club-account" :class="{'club-account-worker':isWorker}">
    <view class="club-account-profile">
      <view class="club-account-profile-head">
        <view class="club-account-avatar" aria-hidden="true">
          <image v-if="avatar" class="club-account-picture" :src="avatar" mode="aspectFill"/>
          <text v-else>{{initial}}</text>
        </view>
        <view class="club-account-profile-copy">
          <view class="club-account-name">{{name}}</view>
          <view v-if="isWorker && bio" class="club-account-welcome club-account-bio">{{bio}}</view>
          <view v-else class="club-account-welcome">欢迎加入{{CLUB_NAME}}</view>
        </view>
        <button class="club-account-edit" role="button" :tabindex="busy?-1:0" :aria-disabled="busy" :disabled="busy"
          hover-class="club-pressed" @tap="emit('edit-profile')">编辑资料</button>
      </view>
      <view v-if="canWork" class="club-account-role-row">
        <text class="club-account-role-label">当前视图</text>
        <view class="club-account-roles" role="group" aria-label="身份切换">
          <button
            v-for="item in roles"
            :key="item.id"
            class="club-account-role"
            :class="{'club-account-role-selected':role===item.id}"
            role="button"
            :tabindex="busy?-1:0"
            :aria-pressed="role===item.id"
            :aria-disabled="busy"
            :disabled="busy"
            hover-class="club-pressed"
            @tap="emit('select-role',item.id)"
          >{{item.label}}</button>
        </view>
      </view>
    </view>

    <view class="club-account-section">
      <view class="club-account-section-head">
        <text class="club-account-section-title">{{isWorker?'我的接单':'我的订单'}}</text>
        <button class="club-account-all" hover-class="club-pressed" :disabled="busy" @tap="emit('open-orders')">
          <text>{{isWorker?'全部接单':'全部订单'}}</text>
          <UniIcons type="arrow-right" color="#8d98ad" :size="13"/>
        </button>
      </view>
      <view class="club-account-shortcuts">
        <button
          v-for="shortcut in shortcuts"
          :key="shortcut.status"
          class="club-account-shortcut"
          hover-class="club-pressed"
          :aria-label="shortcut.label+' '+shortcut.count+' 笔'"
          :disabled="busy"
          @tap="emit('open-orders',shortcut.status)"
        >
          <UniIcons :type="shortcut.icon" :color="iconColor" :size="21"/>
          <text class="club-account-shortcut-count">{{shortcut.count}}</text>
          <text class="club-account-shortcut-label">{{shortcut.label}}</text>
        </button>
      </view>
    </view>

    <view class="club-account-section">
      <view class="club-account-section-head"><text class="club-account-section-title">设置</text></view>
      <view class="club-account-menu">
        <button v-if="walletVisible" class="club-account-menu-row" hover-class="club-pressed" :disabled="busy" @tap="emit('wallet')">
          <UniIcons type="wallet" :color="iconColor" :size="20"/>
          <text class="club-account-menu-label">我的钱包</text>
          <UniIcons type="arrow-right" color="#8d98ad" :size="13"/>
        </button>
        <button class="club-account-menu-row" hover-class="club-pressed" :disabled="busy" @tap="emit('identity')">
          <UniIcons type="auth" :color="iconColor" :size="20"/>
          <text class="club-account-menu-label">实名认证</text>
          <text v-if="identityStatus" class="club-account-menu-value">{{identityStatus}}</text>
          <UniIcons type="arrow-right" color="#8d98ad" :size="13"/>
        </button>
        <button v-if="securityVisible" class="club-account-menu-row" hover-class="club-pressed" :disabled="busy" @tap="emit('security')">
          <UniIcons type="locked" :color="iconColor" :size="20"/>
          <text class="club-account-menu-label">账号安全</text>
          <text class="club-account-menu-value">密码与注销</text>
          <UniIcons type="arrow-right" color="#8d98ad" :size="13"/>
        </button>
      </view>
      <view class="club-account-menu">
        <button class="club-account-menu-row" hover-class="club-pressed" :disabled="busy" @tap="emit('onboarding')">
          <UniIcons type="personadd" :color="iconColor" :size="20"/>
          <text class="club-account-menu-label">{{canWork?'入驻与接单资格':'我要入驻'}}</text>
          <UniIcons type="arrow-right" color="#8d98ad" :size="13"/>
        </button>
        <!-- #ifdef MP-WEIXIN -->
        <button class="club-account-menu-row" open-type="contact" hover-class="club-pressed" :disabled="busy">
          <UniIcons type="headphones" :color="iconColor" :size="20"/>
          <text class="club-account-menu-label">联系客服</text>
          <UniIcons type="arrow-right" color="#8d98ad" :size="13"/>
        </button>
        <!-- #endif -->
        <!-- #ifndef MP-WEIXIN -->
        <button class="club-account-menu-row" hover-class="club-pressed" :disabled="busy" @tap="emit('help')">
          <UniIcons type="headphones" :color="iconColor" :size="20"/>
          <text class="club-account-menu-label">联系客服</text>
          <UniIcons type="arrow-right" color="#8d98ad" :size="13"/>
        </button>
        <!-- #endif -->
      </view>
    </view>

    <button
      v-if="logoutVisible"
      class="club-account-logout"
      hover-class="club-pressed"
      :disabled="busy"
      @tap="emit('logout')"
    >退出登录</button>
  </view>
</template>

<style scoped>
.club-account{
  --account-accent:var(--club-purple,#baa7f2);
  --account-tint:var(--club-purple-bg,#baa7f212);
  width:100%;
  min-width:0;
  color:var(--club-text,#eef0f6);
}
.club-account-worker{
  --account-accent:var(--club-primary,#d9fd88);
  --account-tint:var(--club-green-bg,#d9fd8810);
}
.club-account button{
  box-sizing:border-box;
  margin:0;
  padding:0;
  border:0;
  background:transparent;
  color:inherit;
  font:inherit;
}
.club-account button::after{border:0}
.club-account button[disabled]{opacity:.45}
.club-account-profile,.club-account-shortcuts,.club-account-menu{
  border:1px solid var(--club-border,#2c3341);
  border-radius:15px;
  background:var(--club-surface,#191d26);
}
.club-account-profile{
  background:linear-gradient(135deg,var(--account-tint),transparent 63%),var(--club-surface,#191d26);
}
.club-account-profile-head{display:flex;align-items:center;gap:14px;padding:17px 15px}
.club-account .club-account-edit{display:flex;flex:none;align-items:center;justify-content:center;min-height:44px;margin-left:auto;padding:0 6px;color:var(--account-accent);font-size:13px;font-weight:600}
.club-account-picture{display:block;width:100%;height:100%;border-radius:inherit}
.club-account-bio{display:-webkit-box;overflow:hidden;-webkit-box-orient:vertical;-webkit-line-clamp:2;overflow-wrap:anywhere}
.club-account-avatar{
  display:flex;
  flex:0 0 56px;
  align-items:center;
  justify-content:center;
  height:56px;
  border-radius:14px;
  background:var(--account-tint);
  color:var(--account-accent);
  font-size:25px;
  font-weight:700;
  line-height:1;
}
.club-account-profile-copy{min-width:0}
.club-account-name{font-size:19px;font-weight:700;line-height:1.4;overflow-wrap:anywhere}
.club-account-welcome{margin-top:5px;color:var(--club-secondary,#a2aaba);font-size:13px;line-height:1.5}
.club-account-role-row{display:flex;align-items:center;gap:12px;padding:0 15px 15px}
.club-account-role-label{flex:none;color:var(--club-secondary,#a2aaba);font-size:12px}
.club-account-roles{display:flex;flex:1;min-width:0;gap:4px;padding:3px;border-radius:10px;background:var(--club-bg,#101218)}
.club-account .club-account-role{
  display:flex;
  align-items:center;
  justify-content:center;
  flex:1;
  min-width:0;
  min-height:44px;
  padding:7px 8px;
  border-radius:7px;
  color:var(--club-secondary,#a2aaba);
  font-size:13px;
  font-weight:650;
  line-height:1.4;
}
.club-account-role:focus-visible{outline:2px solid var(--account-accent);outline-offset:-2px}
.club-account .club-account-role-selected{background:var(--account-tint);color:var(--account-accent)}
.club-account-section{margin-top:20px}
.club-account-section-head{display:flex;align-items:center;justify-content:space-between;gap:10px;min-height:44px;padding:0 2px}
.club-account-section-title{font-size:16px;font-weight:700;line-height:1.4}
.club-account .club-account-all{display:flex;align-items:center;gap:5px;min-height:44px;padding:5px 0 5px 9px;color:var(--club-secondary,#a2aaba);font-size:12px}
.club-account-shortcuts{display:flex;align-items:stretch;padding:8px 4px}
.club-account .club-account-shortcut{
  display:flex;
  flex:1;
  flex-direction:column;
  align-items:center;
  justify-content:center;
  gap:4px;
  min-width:0;
  min-height:78px;
  padding:8px 3px;
  border-radius:8px;
}
.club-account-shortcut-count{font-size:17px;line-height:1.2;font-weight:700}
.club-account-shortcut-label{color:var(--club-secondary,#a2aaba);font-size:11px;line-height:1.4;white-space:normal}
.club-account-menu+.club-account-menu{margin-top:10px}
.club-account-menu{overflow:hidden}
.club-account .club-account-menu-row{display:flex;align-items:center;gap:10px;width:100%;min-height:48px;padding:4px 14px;text-align:left}
.club-account .club-account-menu-row+.club-account-menu-row{border-top:1px solid var(--club-border,#2c3341)}
.club-account-menu-label{flex:1;min-width:0;font-size:13px;line-height:1.45;white-space:normal}
.club-account-menu-value{max-width:40%;color:var(--club-secondary,#a2aaba);font-size:11px;line-height:1.4;text-align:right;white-space:normal}
.club-account .club-account-logout{
  width:100%;
  min-height:46px;
  margin-top:20px;
  padding:7px 12px;
  border:1px solid var(--club-border,#2c3341);
  border-radius:12px;
  color:var(--club-danger,#e5a2a2);
  font-size:13px;
  font-weight:650;
}
</style>
