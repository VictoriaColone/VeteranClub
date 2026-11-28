<script setup lang="ts">
import {shallowRef} from 'vue';
import {onLoad,onShareAppMessage} from '@dcloudio/uni-app';
import ClientPage from '../../components/ClientPage.vue';
import {useClientPage} from '../../services/client-page';
import {readClubFlow,type ClubFlow} from '../../services/club-flow';

const flow=shallowRef<ClubFlow|null>(null);
const {clientPage,sharePage}=useClientPage();
onLoad(options=>{
  flow.value=readClubFlow(options);
  if(!flow.value)uni.reLaunch({url:'/pages/index/index'});
});
onShareAppMessage(sharePage);
</script>

<template><ClientPage v-if="flow" ref="clientPage" :flow="flow"/></template>
