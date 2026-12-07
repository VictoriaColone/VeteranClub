import assert from 'node:assert/strict';
import test from 'node:test';
import {ApiError,ClubApi,type Session,type Transport} from '../packages/core/src';
import {readWechatCallback,requestWechatLoginCode,wechatLoginChannel,wechatOAuthUrl} from '../apps/mobile/src/services/wechat-login';

test('微信小程序和微信内 H5 分别选择各自渠道，外部浏览器继续用手机号登录',()=>{
  assert.equal(wechatLoginChannel(true,'Android MicroMessenger/8.0.4'),'miniProgram');
  assert.equal(wechatLoginChannel(false,'Mozilla/5.0 MicroMessenger/8.0.4'),'h5');
  assert.equal(wechatLoginChannel(false,'Mozilla/5.0 Chrome/138.0.0.0'),null);
  assert.equal(wechatLoginChannel(false,''),null);
});

test('小程序只从微信原生接口取得临时登录凭证',async()=>{
  const code=await requestWechatLoginCode(options=>{
    assert.equal(options.provider,'weixin');
    options.success?.({code:'test-one-time-code',authResult:'',errMsg:'login:ok'});
  });
  assert.equal(code,'test-one-time-code');
  await assert.rejects(requestWechatLoginCode(options=>options.success?.({code:'',authResult:'',errMsg:'login:ok'})),/无法获取微信登录凭证/);
  await assert.rejects(requestWechatLoginCode(options=>options.fail?.({errMsg:'login:fail platform error'})),/无法获取微信登录凭证/);
});

test('H5 仅导航到同源回跳的微信 OAuth 授权地址',()=>{
  const origin='https://club.example';
  const url=(host:string,redirectOrigin:string,scope='snsapi_base')=>{
    const query=new URLSearchParams({redirect_uri:redirectOrigin+'/api/v1/auth/wechat/h5/callback',response_type:'code',scope,state:'opaque-state'});
    return host+'/connect/oauth2/authorize?'+query+'#wechat_redirect';
  };
  const authorization=url('https://open.weixin.qq.com',origin);
  assert.equal(wechatOAuthUrl(authorization,origin),authorization);
  assert.throws(()=>wechatOAuthUrl(url('https://open.weixin.qq.com.example',origin),origin),/授权地址无效/);
  assert.throws(()=>wechatOAuthUrl(url('https://open.weixin.qq.com','https://unrelated.example'),origin),/授权地址无效/);
  assert.throws(()=>wechatOAuthUrl(url('https://tracking@open.weixin.qq.com',origin),origin),/授权地址无效/);
  assert.throws(()=>wechatOAuthUrl(url('https://open.weixin.qq.com',origin,'snsapi_userinfo'),origin),/授权地址无效/);
});

test('回跳提示只读取固定状态，重复或冲突标记不会被使用',()=>{
  const read=(params:string)=>readWechatCallback(new URL('https://club.example/mobile/?'+params+'#/'));
  assert.deepEqual(read('wechatLogin=unbound'),{kind:'login',result:'unbound'});
  assert.deepEqual(read('wechatBind=conflict'),{kind:'bind',result:'conflict'});
  assert.equal(read('wechatLogin=success&wechatLogin=unbound'),null);
  assert.equal(read('wechatLogin=success&wechatBind=success'),null);
  assert.equal(read('wechatLogin=arbitrary'),null);
});

test('微信登录与绑定复用平台会话，小程序提交所选手机号凭证和微信头像昵称',async()=>{
  const user:Session={userId:'u-same',name:'同一账号',role:'user',token:'native-token',playerId:'p-same'};
  const calls:{method:string;path:string;body:unknown;token?:string}[]=[];
  const transport:Transport=async <T>(method:string,path:string,body?:unknown,token?:string)=>{
    calls.push({method,path,body,token});
    if(path.endsWith('/mini-program')){
      if((body as {code:string}).code==='unbound')throw new ApiError(409,'请先绑定微信');
      return user as T;
    }
    return null as T;
  };
  const api=new ClubApi(transport,null);
  await assert.rejects(api.wechatMiniProgramLogin('unbound'),/先绑定微信/);
  assert.equal(api.session,null);
  assert.equal((await api.wechatMiniProgramLogin('native-code')).userId,user.userId);
  await api.wechatBindings();
  await api.sendSms('13800000000','bind-wechat');
  await api.bindWechatMiniProgram('bind-code','123456');
  await api.bindWechatMiniProgram('bind-sms','123456',{nickname:'队长'});
  await api.bindWechatMiniProgram('bind-phone',{phoneCode:'phone-proof'},{nickname:'队长',avatar:'data:image/jpeg;base64,AA=='});
  await api.bindWechatH5('654321');
  const browser=new ClubApi(transport,null);
  await browser.wechatLoginChannels();
  await browser.wechatH5Login();
  assert.deepEqual(calls,[
    {method:'POST',path:'/v1/auth/wechat/mini-program',body:{code:'unbound'},token:undefined},
    {method:'POST',path:'/v1/auth/wechat/mini-program',body:{code:'native-code'},token:undefined},
    {method:'GET',path:'/v1/auth/wechat/bindings',body:undefined,token:'native-token'},
    {method:'POST',path:'/v1/auth/sms/send',body:{phone:'13800000000',purpose:'bind-wechat'},token:'native-token'},
    {method:'POST',path:'/v1/auth/wechat/mini-program/bind',body:{code:'bind-code',smsCode:'123456'},token:'native-token'},
    {method:'POST',path:'/v1/auth/wechat/mini-program/bind',body:{smsCode:'123456',code:'bind-sms',nickname:'队长'},token:'native-token'},
    {method:'POST',path:'/v1/auth/wechat/mini-program/bind',body:{phoneCode:'phone-proof',code:'bind-phone',nickname:'队长',avatar:'data:image/jpeg;base64,AA=='},token:'native-token'},
    {method:'POST',path:'/v1/auth/wechat/h5/bind',body:{smsCode:'654321'},token:'native-token'},
    {method:'GET',path:'/v1/auth/wechat/channels',body:undefined,token:undefined},
    {method:'POST',path:'/v1/auth/wechat/h5/authorize',body:{},token:undefined}
  ]);
  assert.equal(browser.session,null);
});
