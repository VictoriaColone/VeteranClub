import { createMockTransport, ApiError } from './mock';
import { currentClubName, currentClubProduct, currentWelcomeSubtitle } from './brand';
import { isClubProduct } from './types';
import type {AccountProfile,AccountProfileInput,EscortProfile} from './types';
import type {AdminWalletOverview,MemberWallet,ProductCreate,ProductUpdate,VirtualSettlementOverview,WalletBank,WalletBankInput,WechatLoginStatus,WechatSandboxPayment,WechatSandboxPaymentStatus,WechatWalletRecharge,WechatWithdrawalAuthorization,WechatWithdrawalCapability,Withdrawal} from './types';
import type { UserIdentity, UserIdentityInput, PaymentAttempt, ClubUser, AdminMemberDetails, Product, Application, ServiceType, ClubSettings, Dashboard, Game, Order, OrderFilters, OrderInput, Player, Role, Session, Settlement, Transport, Wallet, Audit } from './types';
export class ClubApi {
  constructor(private transport:Transport=createMockTransport(),public session:Session|null=null){}
  private pendingRequests=new Map<string,string>();
  private request<T>(method:string,path:string,body?:unknown,idempotencyKey?:string){return this.transport<T>(method,path,body,this.session?.token,idempotencyKey);}
  private async createIdempotent<T>(path:string,body:object):Promise<T>{
    const fingerprint=path+':'+JSON.stringify(body,Object.keys(body).sort());
    const key=this.pendingRequests.get(fingerprint)||requestKey();this.pendingRequests.set(fingerprint,key);
    try{const data=await this.request<T>('POST',path,body,key);this.pendingRequests.delete(fingerprint);return data;}
    catch(error){if(error instanceof ApiError&&error.code<500)this.pendingRequests.delete(fingerprint);throw error;}
  }
  async login(role:Role,accountId?:string){const s=await this.request<Session>('POST','/v1/auth/mock-login',{role,accountId});this.session=s;return s;}
  currentSession(){return this.request<Session>('GET','/v1/auth/session');}
  registrationContact(){return this.request<{userId:string;phone:string}>('GET','/v1/auth/contact');}
  userIdentity(){return this.request<UserIdentity>('GET','/v1/account/identity');}
  submitIdentity(input:UserIdentityInput){return this.request<UserIdentity>('POST','/v1/account/identity',input);}
  accountProfile(){return this.request<AccountProfile>('GET','/v1/account/profile');}
  updateAccountProfile(input:AccountProfileInput){return this.request<AccountProfile>('PATCH','/v1/account/profile',input);}
  sendSms(phone:string,purpose:'login'|'register'|'reset'|'close'|'bind-wechat'='login'){return this.request<{expiresIn:number;retryAfter:number;delivery:string}>('POST','/v1/auth/sms/send',{phone,purpose});}
  phoneLoginChannels(){return this.request<{wechatMini:boolean;h5:boolean;sms:boolean}>('GET','/v1/auth/phone/channels');}
  h5PhoneLoginToken(){return this.request<{accessToken:string;jwtToken:string}>('POST','/v1/auth/phone/h5/token',{});}
  phoneLoginWithSms(phone:string,code:string){return this.request<Session>('POST','/v1/auth/phone/sms',{phone,code});}
  phoneLoginWithWechat(code:string){return this.request<Session>('POST','/v1/auth/phone/wechat-mini',{code});}
  phoneLoginWithH5(spToken:string){return this.request<Session>('POST','/v1/auth/phone/h5/login',{spToken});}
  async smsLogin(phone:string,code:string){const session=await this.request<Session>('POST','/v1/auth/sms/login',{phone,code});this.session=session;return session;}
  async smsRegister(phone:string,code:string,password:string){const session=await this.request<Session>('POST','/v1/auth/sms/register',{phone,code,password});this.session=session;return session;}
  async passwordLogin(phone:string,password:string){const session=await this.request<Session>('POST','/v1/auth/password/login',{phone,password});this.session=session;return session;}
  wechatLoginChannels(){return this.request<WechatLoginStatus>('GET','/v1/auth/wechat/channels');}
  wechatBindings(){return this.request<WechatLoginStatus>('GET','/v1/auth/wechat/bindings');}
  wechatContact(){return this.request<{contactWechat:string|null}>('GET','/v1/account/wechat-contact');}
  saveWechatContact(contactWechat:string){return this.request<{contactWechat:string|null}>('POST','/v1/account/wechat-contact',{contactWechat});}
  async wechatMiniProgramLogin(code:string){
    const session=await this.request<Session>('POST','/v1/auth/wechat/mini-program',{code});
    this.session=session;
    return session;
  }
  bindWechatMiniProgram(code:string,verification:string|{phoneCode:string},contactWechat?:string){
    const proof=typeof verification==='string'?{smsCode:verification}:verification;
    return this.request<void>('POST','/v1/auth/wechat/mini-program/bind',
      {...proof,code,...(contactWechat===undefined?{}:{contactWechat})});
  }
  wechatH5Login(){return this.request<{url:string}>('POST','/v1/auth/wechat/h5/authorize',{});}
  bindWechatH5(smsCode:string){return this.request<{url:string}>('POST','/v1/auth/wechat/h5/bind',{smsCode});}
  resetUserPassword(phone:string,code:string,password:string){return this.request<void>('POST','/v1/auth/password/reset',{phone,code,password});}
  async closeAccount(code:string){await this.request<void>('POST','/v1/auth/account/close',{code,confirm:true});this.session=null;}
  async staffLogin(username:string,password:string){const session=await this.request<Session>('POST','/v1/auth/staff/login',{username,password});this.session=session;return session;}
  paymentChannels(){return this.request<{channel:string;enabled:boolean;message:string}[]>('GET','/v1/payments/channels');}
  createPayment(orderId:string,channel:string){return this.createIdempotent<PaymentAttempt>(`/v1/orders/${orderId}/payment-attempts`,{channel});}
  createWechatVirtualPayment(orderId:string,code:string,idempotencyKey:string){
    return this.request<PaymentAttempt>('POST',`/v1/orders/${orderId}/payment-attempts`,{channel:'wechat_virtual',code},idempotencyKey);
  }
  debitWechatCoins(paymentId:string,code:string){
    return this.request<PaymentAttempt>('POST',`/v1/payments/${paymentId}/wechat-virtual/debit`,{code});
  }
  wechatRefundSession(){
    return this.request<{refreshRequired:boolean}>('GET','/v1/payments/wechat-virtual/refund-session');
  }
  refreshWechatRefundSession(code:string){
    return this.request<{refreshRequired:boolean}>('POST','/v1/payments/wechat-virtual/refund-session',{code});
  }
  authorizeWechat(orderId:string){return this.request<{authorized:boolean;url?:string}>('POST','/v1/payments/wechat/authorize',{orderId});}
  paymentAttempts(orderId:string){return this.request<PaymentAttempt[]>('GET',`/v1/orders/${orderId}/payment-attempts`);}
  payment(id:string){return this.request<PaymentAttempt>('GET',`/v1/payments/${id}`);}
  closePayment(id:string){return this.request<PaymentAttempt>('POST',`/v1/payments/${id}/close`,{});}
  wechatSandboxPaymentCapability(){return this.request<{enabled:boolean}>('GET','/v1/payments/wechat-virtual-sandbox');}
  createWechatSandboxPayment(orderId:string,code:string,requestId:string){
    return this.request<WechatSandboxPayment>('POST',`/v1/orders/${orderId}/wechat-virtual-sandbox`,{code,requestId});
  }
  wechatSandboxPaymentStatus(orderId:string,requestId:string){
    return this.request<WechatSandboxPaymentStatus>('POST',`/v1/orders/${orderId}/wechat-virtual-sandbox/status`,{requestId});
  }
  async logout(){await this.request('POST','/v1/auth/logout');this.session=null;}
  games(){return this.request<Game[]>('GET','/v1/catalog/games');}
  escorts(gameId?:string,serviceType?:ServiceType,query?:string){
    const params=Object.entries({gameId,serviceType,query}).filter(([,value])=>value)
      .map(([key,value])=>key+'='+encodeURIComponent(value!)).join('&');
    return this.request<EscortProfile[]>('GET','/v1/catalog/escorts'+(params?'?'+params:''));
  }
  escort(id:string){return this.request<EscortProfile>('GET','/v1/catalog/escorts/'+encodeURIComponent(id));}
  async settings(){
    const settings=await this.request<ClubSettings>('GET','/v1/club');
    return {...settings,name:currentClubName(settings.name)};
  }
  async players(gameId?:string){
    const players=await this.request<Player[]>('GET',`/v1/players${gameId?'?gameId='+encodeURIComponent(gameId):''}`);
    return players.map(player=>{
      const subtitle=currentWelcomeSubtitle(player.subtitle);
      return subtitle===player.subtitle?player:{...player,subtitle};
    });
  }
  users(){return this.request<ClubUser[]>('GET','/v1/admin/users');}
  memberDetails(id:string){
    if(!/^[A-Za-z0-9_-]{1,48}$/.test(id))return Promise.reject(new ApiError(400,'用户编号无效'));
    return this.request<AdminMemberDetails>('GET',`/v1/admin/users/${id}/details`);
  }
  deleteUser(id:string){return this.request<null>('DELETE',`/v1/admin/users/${id}`,{confirm:true});}
  orders(filters:OrderFilters={}){const qs=Object.entries(filters).filter(([,v])=>v).map(([k,v])=>`${encodeURIComponent(k)}=${encodeURIComponent(v!)}`).join('&');return this.request<Order[]>('GET',`/v1/orders?${qs}`);}
  order(id:string){return this.request<Order>('GET',`/v1/orders/${id}`);}
  createOrder(input:OrderInput){return this.createIdempotent<Order>('/v1/orders',input);}
  act(id:string,action:string,body?:unknown){return this.request<Order>('POST',`/v1/orders/${id}/${action}`,body);}
  async products(scope:'public'='public'){
    const products=await this.request<Product[]>('GET',`/v1/products?scope=${scope}`);
    return products.filter(isClubProduct).map(currentClubProduct);
  }
  grab(input:{gameId?:string;serviceType:ServiceType}){return this.request<Order>('POST','/v1/orders/grab',input);}
  applications(){return this.request<Application[]>('GET','/v1/applications');}
  adminProducts(){return this.request<Product[]>('GET','/v1/admin/products');}
  createProduct(product:ProductCreate){return this.request<Product>('POST','/v1/admin/products',product);}
  updateProduct(id:string,changes:ProductUpdate){return this.request<Product>('PATCH',`/v1/admin/products/${encodeURIComponent(id)}`,changes);}
  apply(input:{serviceType:ServiceType;gameIds:string[];introduction:string}){return this.request<Application>('POST','/v1/applications',input);}
  reviewApplication(id:string,input:{status:'approved';score:number;note?:string}|{status:'assessment';score?:number;note?:string}|{status:'rejected';score?:number;note:string}){return this.request<Application>('POST',`/v1/admin/applications/${id}/review`,input);}
  /** @deprecated 接单状态仅由平台管理；旧用户写接口始终返回403。 */
  availability(available:boolean){return this.request<Player>('POST','/v1/player/availability',{available});}
  wallet(){return this.request<Wallet>('GET','/v1/player/wallet');}
  memberWallet(){return this.request<MemberWallet>('GET','/v1/wallet');}
  walletBankVerification(){return this.request<{enabled:boolean}>('GET','/v1/wallet/bank/verification');}
  saveVerifiedBank(input:WalletBankInput){return this.request<WalletBank>('POST','/v1/wallet/bank/verified',input);}
  wechatCoinWalletCapability(){return this.request<{enabled:boolean}>('GET','/v1/wallet/wechat-coins/capability');}
  wechatCoinWalletBalance(loginCode:string){return this.request<{balanceCoins:number}>('POST','/v1/wallet/wechat-coins/balance',{loginCode});}
  createWechatWalletRecharge(coins:number,loginCode:string,idempotencyKey:string){
    return this.request<WechatWalletRecharge>('POST','/v1/wallet/wechat-coins/recharges',{coins,loginCode},idempotencyKey);
  }
  wechatWalletRecharges(){return this.request<WechatWalletRecharge[]>('GET','/v1/wallet/wechat-coins/recharges');}
  wechatWalletRecharge(id:string){return this.request<WechatWalletRecharge>('GET',`/v1/wallet/wechat-coins/recharges/${id}`);}
  withdraw(amount:number,password:string,key:string){return this.request<Withdrawal>('POST','/v1/wallet/withdrawals',{amount,password},key);}
  wechatWithdrawalCapability(){return this.request<WechatWithdrawalCapability>('GET','/v1/wallet/wechat-withdrawal');}
  authorizeWechatWithdrawal(){return this.request<WechatWithdrawalAuthorization>('POST','/v1/wallet/wechat-withdrawal/authorize',{});}
  requestWechatWithdrawal(amount:number,password:string,key:string){
    return this.request<Withdrawal>('POST','/v1/wallet/wechat-withdrawal/requests',{amount,password},key);
  }
  cancelWithdrawal(id:string){return this.request<Withdrawal>('POST',`/v1/wallet/withdrawals/${id}/cancel`);}
  withdrawals(){return this.request<Withdrawal[]>('GET','/v1/admin/withdrawals');}
  adminWalletOverview(page=1){return this.request<AdminWalletOverview>('GET',`/v1/admin/wallet/overview?page=${page}`);}
  virtualSettlement(){
    return this.request<VirtualSettlementOverview>('GET','/v1/admin/wallet/virtual-settlement');
  }
  withdrawalAction(id:string,action:string,input:{note:string;password:string;reference?:string;confirm?:boolean}){return this.request<Withdrawal>('POST',`/v1/admin/withdrawals/${id}/${action}`,input);}
  withdrawalBank(id:string,password:string){return this.request<{holder:string;bankName:string;bankNumber:string;amount:number}>('POST',`/v1/admin/withdrawals/${id}/bank`,{password});}
  dashboard(){return this.request<Dashboard>('GET','/v1/admin/dashboard');}
  updatePlayer(id:string,data:Partial<Pick<Player,'available'|'approved'|'commissionBps'>>){return this.request<Player>('PATCH',`/v1/admin/players/${id}`,data);}
  settlements(){return this.request<Settlement[]>('GET','/v1/admin/settlements');}
  audit(){return this.request<Audit[]>('GET','/v1/admin/audit');}
  reset(){return this.request('POST','/v1/demo/reset');}
}
export function csrfToken(audience:'user'|'staff'){
  if(typeof document==='undefined')return '';
  const name=`norman-${audience}-csrf=`;return document.cookie.split(';').map(value=>value.trim()).find(value=>value.startsWith(name))?.slice(name.length)||'';
}
export function requestKey(){return `req_${Date.now().toString(36)}_${Math.random().toString(36).slice(2)}_${Math.random().toString(36).slice(2)}`;}
// Keep validation independent of URL: the mini-program runtime may not provide it.
export function apiRequestUrl(baseUrl:string,path:string){
  const base=baseUrl.replace(/\/$/,'');
  const invalid=()=>new ApiError(400,'接口地址配置无效，请使用 HTTPS 或本机测试地址');
  if(!/^\/v1\/[A-Za-z0-9_/-]+(?:\?[^#\r\n]*)?$/.test(path)||/[\\\u0000-\u0020\u007f]/.test(path))throw invalid();
  const safePath=(value:string)=>/^\/[A-Za-z0-9_/-]*$/.test(value);
  if(base&&!safePath(base)){
    const absolute=/^(https?):\/\/(\[[a-fA-F0-9:]+\]|[A-Za-z0-9.-]+)(?::([0-9]{1,5}))?(\/[A-Za-z0-9_/-]*)?$/.exec(base);
    if(!absolute||absolute[3]&&(Number(absolute[3])<1||Number(absolute[3])>65535))throw invalid();
    if(absolute[1]!=='https'&&!['localhost','127.0.0.1','[::1]'].includes(absolute[2]))throw invalid();
  }
  if(base.startsWith('//'))throw invalid();
  if(typeof location!=='undefined'&&location.protocol==='http:'&&!['localhost','127.0.0.1','[::1]'].includes(location.hostname))throw invalid();
  return base+path;
}
// An explicitly built private acceptance client; normal HTTP never rewrites auth/payment routes.
export function createAcceptanceTransport(baseUrl:string,audience:'user'|'staff'='user'):Transport {
  const http=createHttpTransport(baseUrl,audience);
  return <T>(method:string,path:string,body?:unknown,token?:string,idempotencyKey?:string)=>{
    if(path==='/v1/auth/mock-login'){if(audience==='staff')throw new ApiError(403,'管理后台请使用账号密码登录');path='/v1/auth/sms/login/acceptance';}
    else if(method==='POST'&&/^\/v1\/orders\/[A-Za-z0-9_-]+\/(pay|demo-elapse)$/.test(path))path=path.replace('/v1/orders/','/v1/acceptance/orders/');
    return http<T>(method,path,body,token,idempotencyKey);
  };
}
export function createHttpTransport(baseUrl:string,audience:'user'|'staff'='user'):Transport {
  return async<T>(method:string,path:string,body?:unknown,token?:string,idempotencyKey?:string):Promise<T>=>{
    const csrf=csrfToken(audience);const controller=new AbortController();const timer=setTimeout(()=>controller.abort(),15000);
    try{
      const response=await fetch(apiRequestUrl(baseUrl,path),{method,credentials:'include',redirect:'error',cache:'no-store',signal:controller.signal,headers:{'Content-Type':'application/json','X-Session-Audience':audience,'X-Client-Type':'h5',...(csrf?{'X-CSRF-Token':csrf}:{}),...(token?{Authorization:`Bearer ${token}`}:{}) ,...(method==='POST'&&(path==='/v1/orders'||path==='/v1/wallet/withdrawals'||path==='/v1/wallet/wechat-withdrawal/requests'||path.endsWith('/payment-attempts'))?{'Idempotency-Key':idempotencyKey||requestKey()}:{})},body:body===undefined?undefined:JSON.stringify(body)});
      const result=await response.json();if(!response.ok||result.code!==0)throw new ApiError(result.code||response.status,result.message||'请求失败');return result.data as T;
    }catch(error){if(error instanceof ApiError)throw error;throw new ApiError(503,'网络连接失败，请稍后重试');}finally{clearTimeout(timer);}
  };
}
