import {shallowRef} from 'vue';
import {onBackPress,onHide,onResize,onShow} from '@dcloudio/uni-app';
import {CLUB_NAME} from '@stellar/core';
import type ClientPage from '../components/ClientPage.vue';

// Register page lifecycle events on each native route, not on the reusable component.
export function useClientPage(){
  const clientPage=shallowRef<InstanceType<typeof ClientPage>>();
  onShow(()=>clientPage.value?.showPage());
  onHide(()=>clientPage.value?.hidePage());
  onResize(()=>clientPage.value?.resizePage());
  onBackPress(()=>clientPage.value?.handleBack()??false);
  function sharePage(){
    return clientPage.value?.sharePage()??{title:CLUB_NAME+' · 好游戏，一起出发',path:'/pages/index/index'};
  }
  return {clientPage,sharePage};
}
