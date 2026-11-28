<script setup lang="ts">
import {ref} from 'vue';
import {onLoad,onShareAppMessage} from '@dcloudio/uni-app';
import ClientPage from '../../components/ClientPage.vue';
import {useClientPage} from '../../services/client-page';
const {clientPage,sharePage}=useClientPage();
const initialStatus=ref('all');
onLoad(options=>{initialStatus.value=options?.status||'all';});
onShareAppMessage(sharePage);
</script>

<template><ClientPage ref="clientPage" personal-view="orders" :initial-status="initialStatus"/></template>
