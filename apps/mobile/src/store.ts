import { defineStore } from 'pinia';
import { ref } from 'vue';
import { ApiError, ClubApi, type AccountProfile, type Session } from '@stellar/core';
import { getMobileTransport } from './services/transport';
import { isWeixinMiniProgram } from './services/platform';
import { requestWechatLoginCode } from './services/wechat-login';
export const httpMode=import.meta.env.VITE_API_MODE==='http';
export const acceptanceMode=import.meta.env.VITE_API_MODE==='acceptance';
export const accountServiceAvailable=httpMode||acceptanceMode;
export type ClubWorkspace='buyer'|'worker';
export const api=new ClubApi(getMobileTransport());
export const useIdentity=defineStore('identity',()=>{
  const key='norman-mobile-session';
  const persistSession=isWeixinMiniProgram&&httpMode;
  const saved=persistSession?uni.getStorageSync(key):null;
  const session=ref<Session|null>(saved||null);api.session=session.value;
  const profile=ref<AccountProfile|null>(null);
  let profileRevision=0;
  const workspace=ref<ClubWorkspace>('buyer');
  let revision=0;
  let loginPending=false;
  let refundSessionCheck:Promise<void>|undefined;
  let refundSessionCheckedAt=0;
  function save(value:Session|null){
    revision++;
    if(value?.token!==session.value?.token){
      refundSessionCheck=undefined;
      refundSessionCheckedAt=0;
    }
    if(value?.userId!==session.value?.userId){
      workspace.value='buyer';
      profileRevision++;
      profile.value=null;
    }
    session.value=value;
    api.session=value;
    if(persistSession){
      if(value)uni.setStorageSync(key,value);
      else uni.removeStorageSync(key);
    }
  }
  async function refreshProfile(){
    const userId=session.value?.userId;
    if(!userId)return null;
    const request=profileRevision;
    let result:AccountProfile;
    try{result=await api.accountProfile();}
    catch(cause){
      if(userId===session.value?.userId&&request===profileRevision&&cause instanceof ApiError&&cause.code===401)save(null);
      throw cause;
    }
    if(userId!==session.value?.userId||request!==profileRevision)return profile.value;
    if(result.userId!==userId){
      profile.value=null;
      await restore();
      throw new Error('账号已变化，请重新加载资料。');
    }
    profile.value=result;
    return result;
  }
  function applySavedProfile(result:AccountProfile){
    const current=session.value;
    if(!current||current.userId!==result.userId)return false;
    profileRevision++;
    profile.value=result;
    save({...current,name:result.nickname});
    return true;
  }
  async function restore(){
    if(!accountServiceAvailable)return null;
    if(loginPending)return session.value;
    const before=revision;
    try{
      const current=await api.currentSession();
      if(revision===before)save({...current,token:session.value?.token||current.token});
    }catch(error){
      if(revision!==before)return session.value;
      if(!(error instanceof ApiError&&error.code===401))throw error;
      save(null);
    }
    return session.value;
  }
  async function phoneLogin(request:Promise<Session>){
    const before=++revision;
    loginPending=true;
    try{
      const current=await request;
      if(revision===before){
        save(current);
        refreshWechatRefundSession();
      }
      return session.value;
    }finally{loginPending=false;}
  }
  function refreshWechatRefundSession(){
    const token=session.value?.token;
    const current=()=>session.value?.token===token&&api.session?.token===token;
    if(!persistSession||!token||!current()||refundSessionCheck||Date.now()-refundSessionCheckedAt<10_000)return;
    refundSessionCheckedAt=Date.now();
    const check=(async()=>{
      const state=await api.wechatRefundSession();
      if(!state.refreshRequired||!current())return;
      const code=await requestWechatLoginCode();
      if(current())await api.refreshWechatRefundSession(code);
    })().catch(()=>{}); // A later foreground check can recover while the refund remains pending.
    refundSessionCheck=check;
    void check.finally(()=>{if(refundSessionCheck===check)refundSessionCheck=undefined;});
  }
  async function logout(){try{await api.logout();}catch(error){if(!(error instanceof ApiError&&error.code===401))throw error;}save(null);}
  function clear(){save(null);}
  return {session,profile,workspace,phoneLogin,restore,logout,clear,refreshProfile,applySavedProfile,refreshWechatRefundSession};
});
