import { defineStore } from 'pinia';
import { ref } from 'vue';
import { ApiError, ClubApi, type Session } from '@stellar/core';
import { getMobileTransport } from './services/transport';
import { isWeixinMiniProgram } from './services/platform';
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
  const workspace=ref<ClubWorkspace>('buyer');
  let revision=0;
  let loginPending=false;
  function save(value:Session|null){
    revision++;
    if(value?.userId!==session.value?.userId)workspace.value='buyer';
    session.value=value;
    api.session=value;
    if(persistSession){
      if(value)uni.setStorageSync(key,value);
      else uni.removeStorageSync(key);
    }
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
      if(revision===before)save(current);
      return session.value;
    }finally{loginPending=false;}
  }
  async function logout(){try{await api.logout();}catch(error){if(!(error instanceof ApiError&&error.code===401))throw error;}save(null);}
  function clear(){save(null);}
  return {session,workspace,phoneLogin,restore,logout,clear};
});
