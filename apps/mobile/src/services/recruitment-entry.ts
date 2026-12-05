import { ref } from 'vue';
import { accountServiceAvailable, api, useIdentity } from '../store';
import { recruitmentUrl } from './club-flow';
import { recruitmentEligibility } from './recruitment-eligibility';

export function useRecruitmentEntry() {
  const identity=useIdentity();
  const checking=ref(false);

  async function enter(productId:string,memberId?:string) {
    if(checking.value)return;
    checking.value=true;
    try {
      if(!accountServiceAvailable)throw new Error('请在已连接服务的用户端发起招募。');
      if(!identity.session)await identity.restore();
      const owner=identity.session?.userId;
      if(!owner){
        await uni.navigateTo({url:recruitmentUrl(productId,memberId,true)});
        return;
      }
      const status=await api.userIdentity();
      if(owner!==identity.session?.userId)return;
      const result=recruitmentEligibility(status,owner);
      if(result==='eligible'){
        await uni.navigateTo({url:recruitmentUrl(productId,memberId)});
      }else if(result==='missing'){
        const answer=await uni.showModal({title:'请先完成实名认证',content:'完成实名且年满 18 周岁后可发起招募。',confirmText:'去实名'});
        if(answer.confirm&&owner===identity.session?.userId)await uni.navigateTo({url:'/pages/account/identity'});
      }else if(result==='underage'){
        await uni.showModal({title:'未满 18 周岁',content:'根据您填写的身份证信息，暂不能发起招募。',showCancel:false});
      }else{
        await identity.restore();
        throw new Error('登录账号已变化，请重新发起招募。');
      }
    }finally{
      checking.value=false;
    }
  }

  return {checking,enter};
}
