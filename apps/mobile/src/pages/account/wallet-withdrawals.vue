<script setup lang="ts">
import {ref} from 'vue';
import {onHide,onResize,onShow} from '@dcloudio/uni-app';
import {getPlatformLayout} from '../../services/platform';
import MiniWalletHistory from '../../components/MiniWalletHistory.vue';
const visible=ref(false),layout=ref(getPlatformLayout());
onShow(()=>{layout.value=getPlatformLayout();visible.value=true;});
onResize(()=>{layout.value=getPlatformLayout();});
onHide(()=>{visible.value=false;});
</script>

<template><MiniWalletHistory kind="withdrawals" :visible="visible" :layout="layout"/></template>
