import type { WechatLoginStatus } from '@stellar/core';

export function wechatLoginChannel(miniProgram:boolean,userAgent:string):keyof WechatLoginStatus|null {
  if(miniProgram)return 'miniProgram';
  return /\bMicroMessenger\//i.test(userAgent)?'h5':null;
}

export function currentWechatLoginChannel(miniProgram:boolean){
  return wechatLoginChannel(miniProgram,typeof navigator==='undefined'?'':navigator.userAgent);
}

export function requestWechatLoginCode(login:(options:UniNamespace.LoginOptions)=>void=options=>uni.login(options)):Promise<string>{
  return new Promise((resolve,reject)=>{
    const failed=()=>reject(new Error('无法获取微信登录凭证，请重试'));
    login({
      provider:'weixin',
      timeout:10_000,
      success:result=>{if(result.code)resolve(result.code);else failed();},
      fail:failed
    });
  });
}

export function wechatOAuthUrl(value:string,siteOrigin:string){
  // #ifdef H5
  try{
    const url=new URL(value);
    const callback=new URL(url.searchParams.get('redirect_uri')||'');
    if(url.origin==='https://open.weixin.qq.com'&&url.pathname==='/connect/oauth2/authorize'&&!url.username&&!url.password
      &&url.searchParams.get('response_type')==='code'&&url.searchParams.get('scope')==='snsapi_base'&&url.searchParams.get('state')
      &&callback.origin===siteOrigin&&!callback.username&&!callback.password)return url.href;
  }catch{/* Treat an invalid OAuth or callback URL as an unavailable login. */}
  // #endif
  throw new Error('微信授权地址无效，请联系平台');
}

export function openWechatOAuth(value:string){
  // #ifdef H5
  window.location.assign(wechatOAuthUrl(value,window.location.origin));
  // #endif
}

export type WechatCallback =
  | {kind:'login';result:'success'|'unbound'|'error'}
  | {kind:'bind';result:'success'|'conflict'|'error'};

export function readWechatCallback(url:URL):WechatCallback|null{
  const login=url.searchParams.getAll('wechatLogin'),bind=url.searchParams.getAll('wechatBind');
  if(!bind.length&&login.length===1){
    const result=login[0];
    if(result==='success'||result==='unbound'||result==='error')return {kind:'login',result};
  }
  if(!login.length&&bind.length===1){
    const result=bind[0];
    if(result==='success'||result==='conflict'||result==='error')return {kind:'bind',result};
  }
  return null;
}

export function takeWechatCallback():WechatCallback|null{
  // #ifdef H5
  const url=new URL(window.location.href);
  const callback=readWechatCallback(url);
  if(url.searchParams.has('wechatLogin')||url.searchParams.has('wechatBind')){
    url.searchParams.delete('wechatLogin');
    url.searchParams.delete('wechatBind');
    window.history.replaceState(window.history.state,'',url.href);
  }
  return callback;
  // #endif
  return null;
}

export const WECHAT_UNBOUND='请先用手机号登录，再到「我的 → 账号安全」绑定微信';
