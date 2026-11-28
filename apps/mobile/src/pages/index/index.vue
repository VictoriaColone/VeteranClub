<script setup lang="ts">
import {onShareAppMessage} from '@dcloudio/uni-app';
import ClientPage from '../../components/ClientPage.vue';
import {useClientPage} from '../../services/client-page';
const {clientPage,sharePage}=useClientPage();
onShareAppMessage(sharePage);
</script>

<template><ClientPage ref="clientPage"/></template>
