import { createSeed, STORAGE_KEY, SUPPORTED_GAMES, DEFAULT_ESCORT_TASK, CATALOG_REVISION, DEFAULT_COMMISSION_BPS, UNPAID_TIMEOUT_MINUTES } from './seed';
import {parseMockPath,shanghaiDay} from './runtime';
import { CLUB_NAME, currentClubProduct, currentWelcomeSubtitle } from './brand';
import {createClubProducts,clubProductId} from './club-products';
import {isClubProduct} from './types';
import { canServe, qualifiedGames, orderMembers, participantEarnings, totalMemberEarnings, orderRevenue, totalOrderHours, MAX_ORDER_COPIES, validContactPhone, isStaff, type ApiResponse, type Audit, type Database, type Dashboard, type Order, type OrderInput, type Product, type Role, type Session, type StorageAdapter, type Transport, type Wallet } from './types';
export class ApiError extends Error { constructor(public code: number,message: string){super(message);this.name='ApiError';} }
export class MemoryStorage implements StorageAdapter { private data=new Map<string,string>(); getItem(k:string){return this.data.get(k)??null;} setItem(k:string,v:string){this.data.set(k,v);} }
const clone=<T>(data:T):T=>JSON.parse(JSON.stringify(data));
function check(condition: unknown,message: string,code=400): asserts condition { if(!condition)throw new ApiError(code,message); }
const can=(s:Session,...roles:Role[])=>check(roles.includes(s.role),'当前身份没有此操作权限',403);
const paid=(o:Order)=>!!o.paidAt;
const hasQualification=(player:Database['players'][number])=>
  player.approved&&player.qualifications.some(type=>qualifiedGames(player,type).length>0);
function mockAvatar(value:unknown){
  check(typeof value==='string'&&(value===''||value.length<=27331&&/^data:image\/jpeg;base64,\/9j\/[A-Za-z0-9+/]*={0,2}$/.test(value)),
    '请选择不超过 20 KiB 的 JPEG 头像');
  return value;
}
function mockText(input:unknown,max:number){
  check(typeof input==='string','文字字段必须为字符串');
  const value=input.trim();
  check(!value.includes('\u0000')&&value.length<=max,'文字长度不正确');
  return value;
}
function busyPlayer(db:Database,id:string){
  return db.orders.some(o=>orderMembers(o).some(member=>member.playerId===id)&&['accepted','serving','confirming'].includes(o.status));
}
function mockInvitee(db:Database,id:string,buyerId:string,type:Order['serviceType'],game:string){
  const player=db.players.find(item=>item.id===id);
  check(player&&player.available&&player.userId!==buyerId&&canServe(player,type,game),'该护航者当前无法接受此游戏和服务类型的邀请',409);
  return player;
}
const unsettled=(o:Order)=>o.status==='completed'&&o.refundStatus!=='pending'&&orderMembers(o).some(m=>!m.settlementId)&&o.earnings>0;
const unsettledAmount=(o:Order)=>orderMembers(o).filter(m=>!m.settlementId).reduce((n,m)=>n+participantEarnings(o,m.playerId),0);
const day=shanghaiDay;
const id=(prefix:string)=>`${prefix}${Date.now().toString(36)}${Math.random().toString(36).slice(2,7)}`;
const mockAutoConfirmDelay=60*60_000;
export function createMockServer(storage: StorageAdapter,clock=()=>Date.now()) {
  function read():Database {
    const raw=storage.getItem(STORAGE_KEY);
    if(raw){try{const db=JSON.parse(raw) as Database;
      let legacyUpgrade=false;
      if(db.schema===1){legacyUpgrade=true;const seed=createSeed(clock());db.schema=2;db.applications=[];
        db.players.forEach(p=>p.qualifications=p.approved?['hourly','escort']:[]);
        seed.players.filter(p=>!db.players.some(old=>old.id===p.id)).forEach(p=>db.players.push(p));
        db.orders.forEach(o=>{o.serviceType='hourly';o.task='';o.team=o.playerId?[{playerId:o.playerId,name:o.playerName||'',settlementId:o.settlementId}]:[];if(['serving','confirming','completed'].includes(o.status))o.startedAt=o.paidAt||o.createdAt;});
        const neutral=(v:string)=>v.replace(/\u8001\u677f/g,'用户').replace(/\u6253\u624b/g,'队友').replace(/\u966a\u73a9/g,'组队');
        db.audit.forEach(a=>{a.action=neutral(a.action);a.detail=neutral(a.detail);});db.settings.announcement=neutral(db.settings.announcement);db.orders.forEach(o=>{o.note=neutral(o.note);o.timeline.forEach(t=>{t.label=neutral(t.label);if(t.note)t.note=neutral(t.note);});});
      }
      if(db.schema===2){
        let changed=legacyUpgrade;for(const p of db.players)if(p.commissionBps===undefined){p.commissionBps=DEFAULT_COMMISSION_BPS;changed=true;}
        for(const order of db.orders)if(order.copies===undefined){order.copies=1;changed=true;}
        if(db.settings.name!==CLUB_NAME){db.settings.name=CLUB_NAME;changed=true;}
        for(const player of db.players){
          const subtitle=currentWelcomeSubtitle(player.subtitle);
          if(subtitle!==player.subtitle){player.subtitle=subtitle;changed=true;}
        }
        if(['p-hourly','p-escort'].some(id=>!db.players.some(p=>p.id===id))){const seed=createSeed(clock());seed.players.filter(p=>!db.players.some(old=>old.id===p.id)).forEach(p=>db.players.push(p));changed=true;}
        if(db.catalogRevision!==CATALOG_REVISION){
          const legacy:Record<string,string>={hok:'delta',pubg:'delta'};
          const mapIds=(ids:string[])=>[...new Set(ids.map(id=>legacy[id]||id))].filter(id=>SUPPORTED_GAMES.some(g=>g.id===id));
          db.games=SUPPORTED_GAMES.map(g=>({...g,regions:[...g.regions]}));
          db.players.forEach(p=>{p.gameIds=mapIds(p.gameIds);if(p.qualificationGames)for(const type of ['hourly','escort'] as const){if(p.qualificationGames[type])p.qualificationGames[type]=mapIds(p.qualificationGames[type]!);}p.subtitle=p.subtitle.replace(/王者荣耀.*|和平精英.*/g,'三角洲 · 战术协作');});
          db.applications.forEach(a=>a.gameIds=mapIds(a.gameIds));
          db.orders.forEach(o=>{if(legacy[o.gameId]){const old=o.gameName;o.gameId='delta';o.gameName='三角洲';o.region='国服';o.timeline.push({at:clock(),actor:'系统',label:'演示游戏配置已更新',note:old+' → 三角洲'});}if(o.serviceType==='escort'&&(!o.task||o.task==='完成指定地图任务并成功撤离'))o.task=DEFAULT_ESCORT_TASK;});
          db.catalogRevision=CATALOG_REVISION;changed=true;
        }
        // Materialize legacy grants once, before any later application can extend gameIds.
        for(const p of db.players){p.qualificationGames??={};for(const type of p.qualifications)if(!p.qualificationGames[type]){p.qualificationGames[type]=[...p.gameIds];changed=true;}}
        db.applications=db.applications.flatMap(a=>{
          if(!['pending','assessment'].includes(a.status)||a.gameIds.length<=1)return [a];
          changed=true;return a.gameIds.map((game,i)=>({...a,id:i===0?a.id:a.id.slice(0,32)+'-'+game,gameIds:[game]}));
        });
        if(!Array.isArray(db.products)){db.products=[];changed=true;}
        const platformProducts=db.products.filter(isClubProduct);
        if(platformProducts.length!==db.products.length){db.products=platformProducts;changed=true;}
        db.products=db.products.map(product=>{
          const current=currentClubProduct(product);
          if(current!==product)changed=true;
          return current;
        });
        for(const official of createClubProducts())if(!db.products.some(p=>p.id===official.id)){db.products.push(official);changed=true;}
        if(db.settings.commissionBps!==DEFAULT_COMMISSION_BPS||db.settings.unpaidTimeoutMinutes!==UNPAID_TIMEOUT_MINUTES){db.settings.commissionBps=DEFAULT_COMMISSION_BPS;db.settings.unpaidTimeoutMinutes=UNPAID_TIMEOUT_MINUTES;changed=true;}
        if(changed)storage.setItem(STORAGE_KEY,JSON.stringify(db));return db;
      }
    }catch{/* recreate corrupt demo data */}}
    const db=createSeed(clock());storage.setItem(STORAGE_KEY,JSON.stringify(db));return db;
  }
  function demoIdentity(db:Database,userId:string){
    const value=db.demoIdentityAdults?.[userId];
    const profile=db.players.find(p=>p.userId===userId);
    const onboarded=!!profile?.approved&&profile.qualifications.some(type=>qualifiedGames(profile,type).length>0);
    return {
      userId,status:value===undefined?'missing':'self_declared',adult:value===true,onboarded,canOrder:value===true,
      maskedName:value===undefined?'':'演示用户',maskedIdNumber:value===undefined?'':'模拟数据',
      submittedAt:value===undefined?null:clock(),consentVersion:'2026-12-05',verification:'not_verified'
    };
  }
  function requireDemoOrdering(db:Database,userId:string){
    const identity=demoIdentity(db,userId);
    check(identity.canOrder,identity.status==='missing'?'请先前往我的 → 实名认证填写身份信息，再下单或付款':'根据填写的证件信息，您未满18周岁，暂不能下单或付款',403);
  }
  function save(db:Database){db.revision++;storage.setItem(STORAGE_KEY,JSON.stringify(db));}
  function audit(db:Database,s:Pick<Session,'name'>,action:string,target:string,detail:string){const a:Audit={id:id('log-'),at:clock(),actor:s.name,action,target,detail};db.audit.unshift(a);db.audit=db.audit.slice(0,300);}
  function event(o:Order,s:Session,label:string,note?:string){o.timeline.push({at:clock(),actor:s.name,label,note});}
  function owner(o:Order,s:Session){check(o.bossId===s.userId,'只能操作自己的订单',403);}
  function playerOwner(o:Order,s:Session){check(!!s.playerId&&o.playerId===s.playerId,'只能操作分配给自己的订单',403);}
  function expire(db:Database){
    const now=clock();
    let changed=false;
    for(const order of db.orders){
      if(order.status==='unpaid'&&now-order.createdAt>=db.settings.unpaidTimeoutMinutes*60_000){
        order.status='cancelled';
        order.timeline.push({at:now,actor:'系统',label:'超时未支付，订单已关闭'});
        changed=true;
      }
      if(order.status!=='confirming')continue;
      if(order.autoConfirmAt===undefined){
        const lastFinish=[...order.timeline].reverse().find(item=>item.label==='服务已结束，等待用户确认');
        if(lastFinish){order.autoConfirmAt=lastFinish.at+mockAutoConfirmDelay;changed=true;}
      }
      if(!paid(order)||order.autoConfirmAt===undefined||order.autoConfirmAt>now
        ||['pending','processing'].includes(order.refundStatus))continue;
      order.status='completed';
      order.finishedAt=now;
      delete order.autoConfirmAt;
      order.timeline.push({at:now,actor:'系统',label:'验收超时，系统自动确认完成'});
      audit(db,{name:'系统'},'自动确认完成',order.id,'提交完成满 1 小时');
      changed=true;
    }
    if(changed)save(db);
  }
  function autoSettle(db:Database){
    let changed=false;
    // Resume legacy unpaid batches only after all of their orders leave after-sales review.
    for(const batch of db.settlements.filter(b=>b.status==='pending')){
      if(!batch.orderIds.length||!batch.orderIds.every(orderId=>db.orders.some(o=>o.id===orderId&&o.status==='completed'&&paid(o)&&o.refundStatus!=='pending'&&orderMembers(o).some(m=>m.playerId===batch.playerId))))continue;
      batch.status='paid';batch.paidAt=clock();changed=true;
      audit(db,{name:'系统'},'自动结算（模拟）',batch.id,`${batch.playerName} · ${(batch.amount/100).toFixed(2)} 元`);
    }
    for(const o of db.orders.filter(o=>o.status==='completed'&&paid(o)&&o.refundStatus!=='pending')){
      const members=orderMembers(o);if(!members.length)continue;
      o.team=members;
      for(const member of members){
        let batch=db.settlements.find(b=>b.playerId===member.playerId&&b.orderIds.includes(o.id));
        if(!batch){
          batch={id:id('JS-').toUpperCase(),playerId:member.playerId,playerName:member.name,orderIds:[o.id],amount:participantEarnings(o,member.playerId),status:'paid',createdAt:clock(),paidAt:clock()};
          db.settlements.unshift(batch);changed=true;
          audit(db,{name:'系统'},'自动结算（模拟）',batch.id,`${member.name} · 订单 ${o.id} · ${(batch.amount/100).toFixed(2)} 元`);
        }
        if(member.settlementId!==batch.id){member.settlementId=batch.id;changed=true;}
        if(!o.settlementId){o.settlementId=batch.id;changed=true;}
      }
      if(members.every(m=>db.settlements.some(b=>b.id===m.settlementId&&b.status==='paid'))&&!o.timeline.some(e=>e.label==='系统自动结算完成（模拟）')){
        o.timeline.push({at:clock(),actor:'系统',label:'系统自动结算完成（模拟）',note:'按订单服务费规则扣除费用后，按加入时锁定的规则分配成员报酬。'});changed=true;
      }
    }
    return changed;
  }
  function dispatch(method:string,path:string,body:any={},token?:string):ApiResponse<unknown>{
    const db=read();expire(db);if(autoSettle(db))save(db);const {route,query:q}=parseMockPath(path);let data:unknown;
    const closedAccounts=db.demoClosedAccounts??[];
    if(route==='/v1/auth/mock-login'&&method==='POST'){
      const roles:Role[]=['user','boss','player','admin','customer_service','finance','viewer'];check(roles.includes(body.role),'请选择有效的演示身份');
      const identities:Record<Role, Omit<Session,'token'|'role'>>={user:{userId:'u-boss',name:'林序',playerId:'p0'},boss:{userId:'u-boss',name:'林序'},player:{userId:'u-player',name:'岚',playerId:'p1'},admin:{userId:'u-admin',name:'陈安'},customer_service:{userId:'u-cs',name:'许知'},finance:{userId:'u-finance',name:'沈禾'},viewer:{userId:'u-viewer',name:'只读访客'}};
      let identity=identities[body.role as Role];if(body.role==='user'&&body.accountId){const p=db.players.find(p=>p.userId===body.accountId);check(p,'演示账号不存在');identity={userId:p.userId,name:p.name,playerId:p.id};}
      check(!closedAccounts.includes(identity.userId),'该账号已删除',403);
      const profile=db.players.find(p=>p.userId===identity.userId);const session:Session={token:id('mock-'),role:body.role,...identity,playerId:profile?.id};db.sessions.push(session);db.sessions=db.sessions.slice(-100);save(db);return {code:0,message:'模拟登录成功',data:session,requestId:id('req-')};
    }
    if(route==='/v1/catalog/games'&&method==='GET')return {code:0,message:'ok',data:db.games,requestId:id('req-')};
    if(route==='/v1/club'&&method==='GET')return {code:0,message:'ok',data:db.settings,requestId:id('req-')};
    if(route==='/v1/auth/wechat/customer-service'&&method==='GET')return {code:0,message:'ok',data:{name:'君茂竞技',qrCodeAvailable:false},requestId:id('req-')};
    if(route==='/v1/products'&&method==='GET'){
      const scope=q.get('scope');
      check(!scope||scope==='public','只支持查询平台商品');
      return {code:0,message:'ok',data:db.products!.filter(product=>product.active).sort((a,b)=>b.createdAt-a.createdAt),requestId:id('req-')};
    }
    const s=db.sessions.find(v=>v.token===token);
    const avatarDb=db.profileAvatars??(db.profileAvatars={});
    const defaultWechatDb=db.defaultWechats??(db.defaultWechats={});
    const payeeQrDb=db.payeeQrs??(db.payeeQrs={});
    if(method==='GET'&&(route==='/v1/catalog/escorts'||/^\/v1\/catalog\/escorts\/[\w-]+$/.test(route))){
      const requestedId=route.split('/')[4],game=q.get('gameId'),type=q.get('serviceType') as Order['serviceType']|null;
      check(!game||db.games.some(entry=>entry.id===game),'请选择有效游戏');
      check(!type||type==='hourly'||type==='escort','请选择组队或护航类型');
      const query=q.get('query')?.trim().toLowerCase()||'';
      check(query.length<=100,'搜索内容过长');
      const escorts=db.players.filter(p=>p.userId!==s?.userId&&hasQualification(p)&&p.name.toLowerCase().includes(query)
        &&(!requestedId||requestedId===p.id)&&p.qualifications.some(direction=>(!type||type===direction)
          &&qualifiedGames(p,direction).some(id=>!game||game===id))).map(p=>({
            id:p.id,name:p.name,gameIds:[...new Set(p.qualifications.flatMap(direction=>qualifiedGames(p,direction)))],
            qualifications:p.qualifications,qualificationGames:Object.fromEntries(p.qualifications.map(direction=>[direction,qualifiedGames(p,direction)])),
            available:p.available,busy:busyPlayer(db,p.id),bio:p.bio,avatarUrl:avatarDb[p.userId]?.escort||''
          }));
      if(requestedId)check(escorts.length,'该护航者资料暂不可用',404);
      return {code:0,message:'ok',data:requestedId?escorts[0]:escorts,requestId:id('req-')};
    }
    check(s,'请先登录演示账号',401);const profile=db.players.find(p=>p.userId===s.userId);if(!isStaff(s.role))s.playerId=profile?.id;
    if(route==='/v1/auth/logout'&&method==='POST'){db.sessions=db.sessions.filter(v=>v.token!==token);save(db);data=null;}
    else if(route==='/v1/auth/contact'&&method==='GET'){check(!isStaff(s.role),'请使用用户账号操作',403);data={userId:s.userId,phone:''};}
    else if(route==='/v1/account/identity'&&method==='GET'){check(!isStaff(s.role),'请使用用户账号操作',403);data=demoIdentity(db,s.userId);}
    else if(route==='/v1/account/identity'&&method==='POST'){throw new ApiError(403,'本地体验模式不接收真实证件，请在服务器用户端填写');}
    else if(route==='/v1/account/profile'&&(method==='GET'||method==='PATCH')){
      check(!isStaff(s.role)&&profile,'请使用用户账号操作',403);
      const eligible=hasQualification(profile),avatars={...avatarDb[s.userId]};
      if(method==='PATCH'){
        const keys=Object.keys(body);
        check(keys.length>=2&&keys.every(key=>['expectedUserId','nickname','avatar','defaultWechat','escort'].includes(key)),'请填写要修改的资料');
        check(body.expectedUserId===s.userId,'登录账号已变化，请重新打开资料',409);
        if('nickname' in body){
          check(typeof body.nickname==='string'&&body.nickname.trim().length>=1&&body.nickname.trim().length<=32
            &&!/[\u0000-\u001f\u007f-\u009f]/.test(body.nickname.trim()),'昵称长度应为 1～32 字');
          profile.name=body.nickname.trim();
          db.sessions.filter(session=>session.userId===s.userId).forEach(session=>session.name=profile.name);
        }
        if('avatar' in body)avatars.user=mockAvatar(body.avatar);
        if('defaultWechat' in body){
          check(typeof body.defaultWechat==='string'&&body.defaultWechat.trim().length<=64
            &&!/[\u0000-\u001f\u007f-\u009f]/.test(body.defaultWechat.trim()),'默认微信号不能超过 64 字');
          defaultWechatDb[s.userId]=body.defaultWechat.trim();
        }
        if('escort' in body){
          check(eligible,'取得接单资格后可编辑护航者资料',403);
          check(body.escort&&typeof body.escort==='object'&&!Array.isArray(body.escort),'护航者资料格式无效');
          const fields=Object.keys(body.escort);
          check(fields.length&&fields.every(key=>['avatar','bio'].includes(key)),'请填写要修改的护航者资料');
          if('avatar' in body.escort)avatars.escort=mockAvatar(body.escort.avatar);
          if('bio' in body.escort){
            check(typeof body.escort.bio==='string'&&body.escort.bio.trim().length<=200&&!body.escort.bio.includes('\u0000'),'个人简介不能超过 200 字');
            profile.bio=body.escort.bio.trim();
          }
        }
        avatarDb[s.userId]=avatars;
        save(db);
      }
      data={userId:s.userId,nickname:s.name,avatar:avatars.user||'',defaultWechat:defaultWechatDb[s.userId]||'',escort:eligible?{avatar:avatars.escort||'',bio:profile.bio}:null};
    }
    else if(route==='/v1/players'&&method==='GET'){data=db.players.filter(p=>!closedAccounts.includes(p.userId)&&(isStaff(s.role)||p.approved||p.userId===s.userId)&&(!q.get('gameId')||p.gameIds.includes(q.get('gameId')!))).map(p=>({...p,busy:db.orders.some(o=>orderMembers(o).some(m=>m.playerId===p.id)&&['accepted','serving','confirming'].includes(o.status))}));}
    else if(route==='/v1/admin/users'&&method==='GET'){
      check(isStaff(s.role),'无权查看用户资料',403);
      const users=new Map(db.players.map(p=>[p.userId,{id:p.userId,name:p.name,playerId:p.id}]));
      // Older demo orders may predate a separate user profile.
      for(const o of db.orders)if(!users.has(o.bossId))users.set(o.bossId,{id:o.bossId,name:o.bossName,playerId:''});
      data=Array.from(users.values()).filter(user=>!closedAccounts.includes(user.id));
    }
    else if(/^\/v1\/admin\/users\/[A-Za-z0-9_-]+\/details$/.test(route)&&method==='GET'){
      can(s,'admin');
      const userId=route.split('/')[4];
      const member=db.players.find(p=>p.userId===userId);
      check(!closedAccounts.includes(userId)&&(member||db.orders.some(o=>o.bossId===userId)),'用户不存在',404);
      const savedQr=member?payeeQrDb[member.id]:undefined;
      const isPlayer=!!member&&(hasQualification(member)||!!savedQr);
      data={id:userId,phone:null,bank:null,contactWechat:defaultWechatDb[userId]||null,isPlayer,wechatPayeeQr:savedQr?.qrCode||null,wechatPayeeQrUpdatedAt:savedQr?.updatedAt||null};
    }
    else if(/^\/v1\/admin\/users\/[A-Za-z0-9_-]+\/wechat-payee-qr$/.test(route)&&method==='POST'){
      can(s,'admin');
      const userId=route.split('/')[4];
      const member=db.players.find(p=>p.userId===userId);
      check(!closedAccounts.includes(userId)&&(member||db.orders.some(o=>o.bossId===userId)),'用户不存在',404);
      check(body&&typeof body==='object'&&!Array.isArray(body)&&typeof body.qrCode==='string','请提供有效的收款二维码图片');
      check(member,'仅已入驻的打手成员可配置收款二维码',409);
      if(body.qrCode===''){
        delete payeeQrDb[member.id];
        audit(db,s,'移除打手微信收款码',member.id,'成员详情移除微信收款二维码');
        save(db);
        data={wechatPayeeQr:null,wechatPayeeQrUpdatedAt:null};
      }else{
        check(hasQualification(member),'仅已入驻的打手成员可配置收款二维码',409);
        check(/^data:image\/(jpeg|png);base64,[A-Za-z0-9+/=]{16,60000}$/.test(body.qrCode),'收款二维码需使用不超过 44 KiB 的 JPG 或 PNG 图片');
        const updatedAt=clock();
        payeeQrDb[member.id]={qrCode:body.qrCode,updatedAt};
        audit(db,s,'配置打手微信收款码',member.id,'成员详情更新微信收款二维码');
        save(db);
        data={wechatPayeeQr:body.qrCode,wechatPayeeQrUpdatedAt:updatedAt};
      }
    }
    else if(/^\/v1\/admin\/users\/[A-Za-z0-9_-]+$/.test(route)&&method==='DELETE'){
      can(s,'admin');
      check(body?.confirm===true,'请确认删除用户');
      const userId=route.split('/')[4];
      const member=db.players.find(p=>p.userId===userId);
      check(member||db.orders.some(o=>o.bossId===userId),'用户不存在',404);
      if(!closedAccounts.includes(userId)){
        const affected=(o:Order)=>o.bossId===userId||!!member
          &&(o.preferredPlayerId===member.id||orderMembers(o).some(m=>m.playerId===member.id));
        const pending=db.orders.some(o=>affected(o)&&(!['completed','cancelled'].includes(o.status)
          ||['pending','processing'].includes(o.refundStatus)));
        check(!pending,'请先处理未完成订单、售后或待确认支付，再删除用户',409);
        check(!member||!db.settlements.some(item=>item.playerId===member.id&&item.status!=='paid'),'成员还有未结清收益',409);
        if(member){
          member.approved=false;
          member.available=false;
          member.qualifications=[];
          member.qualificationGames={};
          member.bio='';
        }
        for(const application of db.applications.filter(a=>a.userId===userId&&['pending','assessment'].includes(a.status))){
          application.status='rejected';
          application.reviewedAt=clock();
          application.reviewNote='账号已删除';
        }
        delete avatarDb[userId];
        if(member)delete payeeQrDb[member.id];
        if(db.demoIdentityAdults)delete db.demoIdentityAdults[userId];
        db.sessions=db.sessions.filter(session=>session.userId!==userId);
        db.demoClosedAccounts=[...closedAccounts,userId];
        audit(db,s,'删除用户',userId,'撤销用户会话，保留历史订单和账务');
        save(db);
      }
      data=null;
    }
    else if(route==='/v1/orders/grab'&&method==='POST'){
      check(profile&&!isStaff(s.role),'请使用用户账号抢单',403);check(['hourly','escort'].includes(body.serviceType),'请选择订单类型');check(profile.available,'平台暂未开启接单，请联系平台');check(profile.approved&&profile.qualifications.includes(body.serviceType),'请先通过对应类型考核',403);if(body.gameId)check(canServe(profile,body.serviceType,body.gameId),'尚未取得该游戏的接单资格',403);check(!db.orders.some(o=>orderMembers(o).some(m=>m.playerId===profile.id)&&['accepted','serving','confirming'].includes(o.status)),'你还有未完成订单，请先完成当前服务');
      const candidate=db.orders.filter(o=>o.status==='waiting'&&paid(o)&&!o.preferredPlayerId&&o.refundStatus!=='pending'&&o.bossId!==s.userId&&o.serviceType===body.serviceType&&(!body.gameId||o.gameId===body.gameId)&&canServe(profile,o.serviceType,o.gameId)).sort((a,b)=>a.createdAt-b.createdAt)[0];check(candidate,'当前筛选下暂无可抢公共单，请稍后再试',404);return dispatch('POST',`/v1/orders/${candidate.id}/accept`,{},token);
    }
    else if(route==='/v1/orders'&&method==='GET'){
      const scope=q.get('scope')||'mine';let list=db.orders;
      if(scope==='hall'){check(isStaff(s.role)||(profile?.approved&&profile.qualifications.length),'尚未取得接单资格',403);list=list.filter(o=>(isStaff(s.role)||!!profile&&canServe(profile,o.serviceType,o.gameId))&&o.status==='waiting'&&paid(o)&&!o.preferredPlayerId&&!['pending','processing'].includes(o.refundStatus));}
      if(!isStaff(s.role)){
        if(scope==='hall')list=list.filter(o=>o.bossId!==s.userId);
        else list=list.filter(o=>o.bossId===s.userId||orderMembers(o).some(m=>m.playerId===s.playerId)||(o.status==='waiting'&&o.preferredPlayerId===s.playerId));
      }
      if(q.get('serviceType'))list=list.filter(o=>o.serviceType===q.get('serviceType'));
      if(q.get('status')&&q.get('status')!=='all')list=list.filter(o=>o.status===q.get('status'));
      if(q.get('refund')&&q.get('refund')!=='all')list=list.filter(o=>o.refundStatus===q.get('refund'));
      if(q.get('gameId'))list=list.filter(o=>o.gameId===q.get('gameId'));
      const term=q.get('query')?.trim().toLowerCase();if(term)list=list.filter(o=>[o.id,o.bossName,o.playerName,o.gameName].join(' ').toLowerCase().includes(term));
      data=list.sort((a,b)=>b.createdAt-a.createdAt);
    }
    else if(route==='/v1/orders'&&method==='POST'){
      check(!isStaff(s.role),'员工账号请使用用户端下单',403);requireDemoOrdering(db,s.userId);const b={...body} as OrderInput;
      check(b.playerId===undefined||b.productId,'指定护航者需要选择平台商品');
      const serviceType=b.serviceType||'hourly';check(['hourly','escort'].includes(serviceType),'订单类型无效');
      const game=db.games.find(g=>g.id===b.gameId);check(game,'请选择游戏');check(game.regions.includes(b.region),'请选择有效的游戏区服');
      check(Number.isInteger(b.quantity)&&b.quantity>=1&&b.quantity<=8,'服务时长应为 1～8 小时');const copies=b.copies===undefined?1:b.copies;check(Number.isInteger(copies)&&copies>=1&&copies<=MAX_ORDER_COPIES,'购买份数应为 1～99 的整数');check((b.note||'').length<=200,'备注不能超过 200 字');
      if(b.task!==undefined)check(typeof b.task==='string'&&b.task.trim().length>0&&b.task.length<=200,'任务项必须为非空字符串，且不超过 200 字');
      const product=db.products!.find(p=>p.id===(b.productId||clubProductId(serviceType,game.id)));check(product?.active,'商品已下架或不存在',409);
      check(game.id===product.gameId&&serviceType===product.serviceType,'商品游戏或类型与订单不一致');
      const invitee=b.playerId===undefined?undefined:mockInvitee(db,b.playerId,s.userId,serviceType,game.id);
      if(serviceType==='escort')check(b.quantity===1,'每份护航按一次约定任务计价');
      if(serviceType==='hourly')check(copies===1,'组队订单只需选择服务时长，不支持购买份数');
      check(validContactPhone(b.contactPhone),'请填写有效联系电话（手机或座机）');check(b.contactWechat===undefined||typeof b.contactWechat==='string'&&b.contactWechat.trim().length<=64&&!b.contactWechat.includes('\u0000'),'微信号不能超过 64 字');
      b.task=product.task;const price=product.price,amount=price*b.quantity*copies;
      const resolvedWechat=b.contactWechat===undefined?(defaultWechatDb[s.userId]||''):b.contactWechat.trim();
      const o:Order={productId:product.id,productTitle:product.title,serviceType,task:serviceType==='escort'?b.task!.trim():'',team:[],id:`XY${new Date(clock()).toISOString().slice(2,10).replace(/-/g,'')}${db.sequence++}`,bossId:s.userId,bossName:s.name,gameId:game.id,gameName:game.name,region:b.region,unitPrice:price,quantity:b.quantity,copies,amount,commissionBps:DEFAULT_COMMISSION_BPS,memberCommission:true,earnings:Math.floor(amount*(10000-DEFAULT_COMMISSION_BPS)/10000),status:'unpaid',refundStatus:'none',note:b.note?.trim()||'',contactPhone:b.contactPhone.trim(),contactWechat:resolvedWechat||undefined,createdAt:clock(),timeline:[{at:clock(),actor:s.name,label:'订单已创建'}]};
      if(invitee){o.preferredPlayerId=invitee.id;o.preferredPlayerName=invitee.name;}
      db.orders.unshift(o);audit(db,s,'创建订单',o.id,`${game.name} · ${serviceType==='escort'?'护航任务':b.quantity+' 小时'}`);save(db);data=o;
    }
    else if(/^\/v1\/orders\/[^/]+(?:\/[^/]+)?$/.test(route)){
      const [, , ,orderId,action]=route.split('/');const o=db.orders.find(o=>o.id===orderId);check(o,'订单不存在',404);
      if(method==='GET'&&!action){check(isStaff(s.role)||o.bossId===s.userId||orderMembers(o).some(m=>m.playerId===s.playerId)||(o.status==='waiting'&&o.preferredPlayerId===s.playerId),'无权查看该订单',403);data=o;}
      else if(method==='POST'){
        if(action==='pay'){requireDemoOrdering(db,s.userId);
          owner(o,s);if(paid(o)){data=o;}else{
            check((!o.preferredPlayerId||o.productId)&&(!o.productId||db.products!.some(p=>p.id===o.productId&&p.active)),'商品已下架，无法付款',409);
            if(o.preferredPlayerId)mockInvitee(db,o.preferredPlayerId,s.userId,o.serviceType,o.gameId);
            check(o.status==='unpaid','订单已关闭，无法支付');o.status='waiting';o.paidAt=clock();o.paymentId=id('WXMOCK-');event(o,s,'模拟微信支付成功');audit(db,s,'模拟支付',o.id,`支付 ${(o.amount/100).toFixed(2)} 元`);data=o;
          }
        }else if(action==='accept'||action==='assign'){
          if(action==='accept')check(!isStaff(s.role),'员工账号不能接单',403);else can(s,'admin','customer_service');check(['waiting','accepted'].includes(o.status),'该订单当前不可接单或改派');check(o.refundStatus!=='pending','售后处理中，暂不可派单');
          const pid=action==='accept'?s.playerId:body.playerId;const p=db.players.find(p=>p.id===pid);check(p?.approved&&p.available&&canServe(p,o.serviceType,o.gameId),'队友未通过审核、已休息或不支持该游戏');
          check(p.userId!==o.bossId,'不能接取自己发布的订单');if(action==='accept'){check(o.status==='waiting','订单已被其他队友接走');check(!o.preferredPlayerId||o.preferredPlayerId===p.id,'这是其他队友的指定订单');}
          check(!db.orders.some(other=>other.id!==o.id&&orderMembers(other).some(m=>m.playerId===p.id)&&['accepted','serving','confirming'].includes(other.status)),'该队友还有未完成订单，请稍后再试');
          const prev=o.playerName;o.playerId=p.id;o.playerName=p.name;o.team=[{playerId:p.id,name:p.name,...(o.memberCommission?{commissionBps:p.commissionBps??DEFAULT_COMMISSION_BPS}:{})}];o.status='accepted';event(o,s,prev?'订单已改派':'队友已接单',`${prev?prev+' → ':''}${p.name}${body.reason?' · '+body.reason:''}`);audit(db,s,action==='accept'?'接单':'派单',o.id,`分配给 ${p.name}`);data=o;
        }else if(action==='add-assistant'){
          playerOwner(o,s);check(o.serviceType==='escort'&&o.status==='accepted'&&o.refundStatus!=='pending','仅待开始的护航订单可以添加副手');const p=db.players.find(p=>p.id===body.playerId);check(p?.approved&&p.available&&canServe(p,'escort',o.gameId),'副手需通过护航考核、在线且支持该游戏');check(p.userId!==o.bossId,'下单用户不能参与接取自己的订单');check(!orderMembers(o).some(m=>m.playerId===p.id),'该成员已在协作名单中');check(!db.orders.some(other=>other.id!==o.id&&orderMembers(other).some(m=>m.playerId===p.id)&&['accepted','serving','confirming'].includes(other.status)),'该成员还有未完成订单');o.team.push({playerId:p.id,name:p.name,...(o.memberCommission?{commissionBps:p.commissionBps??DEFAULT_COMMISSION_BPS}:{})});event(o,s,'已添加副手',p.name+(o.memberCommission?' · 服务金额均分后按各自比例抽佣':' · 沿用旧订单净报酬均分规则'));audit(db,s,'添加副手',o.id,p.name);data=o;
        }else if(action==='remove-assistant'){
          playerOwner(o,s);check(o.serviceType==='escort'&&o.status==='accepted'&&o.refundStatus!=='pending','当前不能变更协作成员');check(body.playerId!==o.playerId&&o.team.some(m=>m.playerId===body.playerId),'只能移除副手');o.team=o.team.filter(m=>m.playerId!==body.playerId);event(o,s,'已移除副手');data=o;
        }else if(action==='start'){playerOwner(o,s);check(o.status==='accepted'&&o.refundStatus!=='pending','订单当前无法开始服务');o.status='serving';o.startedAt=clock();o.demoElapsedMs=0;event(o,s,'服务已开始');audit(db,s,'开始服务',o.id,'队友确认开始服务');data=o;
        }else if(action==='demo-elapse'){playerOwner(o,s);check(o.serviceType==='hourly'&&o.status==='serving'&&o.refundStatus!=='pending','仅时长服务可模拟计时');o.demoElapsedMs=totalOrderHours(o)*3600000;event(o,s,'演示计时已走满','仅模拟环境使用');data=o;
        }else if(action==='finish'){
          playerOwner(o,s);
          check(o.status==='serving'&&!['pending','processing'].includes(o.refundStatus),'订单当前无法结束服务',409);
          if(o.serviceType==='escort')check(body.taskCompleted===true,'请确认指定任务已达成');
          else check(clock()-(o.startedAt??clock())+(o.demoElapsedMs||0)>=totalOrderHours(o)*3600000,'约定服务时长尚未完成',409);
          const legacyNote=body.note==null?'':mockText(body.note,200);
          o.taskCompleted=o.serviceType==='escort';
          o.status='confirming';
          o.autoConfirmAt=clock()+mockAutoConfirmDelay;
          event(o,s,'服务已结束，等待用户确认',legacyNote||undefined);
          audit(db,s,'提交完成',o.id,legacyNote);
          data=o;
        }else if(action==='confirm'){owner(o,s);check(o.status==='confirming'&&!['pending','processing'].includes(o.refundStatus),'订单尚未到确认阶段或正在售后');o.status='completed';o.finishedAt=clock();delete o.autoConfirmAt;event(o,s,'用户确认完成');audit(db,s,'确认完成',o.id,'系统自动结算成员净报酬（模拟）');data=o;
        }else if(action==='cancel'){if(!['admin','customer_service'].includes(s.role))owner(o,s);check(o.status==='unpaid','已付款订单请走售后退款');o.status='cancelled';event(o,s,'订单已取消');audit(db,s,'取消订单',o.id,'未支付订单已取消');data=o;
        }else if(action==='refund'){
          if(!['admin','customer_service'].includes(s.role))owner(o,s);check(paid(o)&&o.status!=='cancelled','该订单不可申请退款');check(o.refundStatus==='none'||o.refundStatus==='rejected','该订单已有退款申请');check(!o.settlementId,'订单已进入结算批次，请联系客服处理结算调整');
          check(body.reason==null||(typeof body.reason==='string'&&body.reason.length<=200),'退款原因不能超过 200 字');const amount=Number(body.amount);check(Number.isInteger(amount)&&amount>0&&amount<=o.amount,'退款金额必须大于零，且不能超过实付金额');o.refundStatus='pending';o.refundReason=String(body.reason||'').trim()||'用户申请售后';o.refundAmount=amount;event(o,s,'已申请退款',o.refundReason);audit(db,s,'申请退款',o.id,o.refundReason);data=o;
        }else if(action==='review-refund'){
          can(s,'admin','finance');check(o.refundStatus==='pending','该退款已被处理');check(body.approve===true||body.approve===false,'请选择审核结果');o.refundReviewNote=String(body.note||'').trim().slice(0,200);
          if(body.approve){o.refundStatus='refunded';const left=o.amount-o.refundAmount!;o.earnings=o.memberCommission?totalMemberEarnings(o):Math.floor(left*(10000-o.commissionBps)/10000);if(left===0)o.status='cancelled';event(o,s,'模拟原路退款成功',o.refundReviewNote||undefined);}else{o.refundStatus='rejected';event(o,s,'退款申请未通过',o.refundReviewNote||undefined);}audit(db,s,body.approve?'批准退款':'拒绝退款',o.id,o.refundReviewNote);data=o;
        }else throw new ApiError(404,'模拟接口不存在');if(o.memberCommission&&orderMembers(o).length)o.earnings=totalMemberEarnings(o);autoSettle(db);save(db);
      }else throw new ApiError(405,'请求方法不支持');
    }
    else if(route==='/v1/applications'&&method==='GET'){data=isStaff(s.role)?db.applications:db.applications.filter(a=>a.userId===s.userId);}
    else if(route==='/v1/applications'&&method==='POST'){
      check(profile&&!isStaff(s.role),'请使用用户账号申请',403);check(['hourly','escort'].includes(body.serviceType),'请选择申请方向');check(Array.isArray(body.gameIds)&&body.gameIds.length===1&&body.gameIds.every((g:unknown)=>db.games.some(game=>game.id===g)),'请每次选择一个有效游戏，分别申请考核');check(String(body.introduction||'').trim().length>=10&&String(body.introduction).length<=500,'请填写 10～500 字的经验及考核申请说明');check(!canServe(profile,body.serviceType,body.gameIds[0]),'该游戏的该类型已通过考核');check(!db.applications.some(a=>a.userId===s.userId&&a.serviceType===body.serviceType&&a.gameIds.includes(body.gameIds[0])&&['pending','assessment'].includes(a.status)),'已有申请正在审核或考核中');
      const application={id:id('AP-'),userId:s.userId,playerId:profile.id,name:s.name,serviceType:body.serviceType,gameIds:[...new Set<string>(body.gameIds)],introduction:String(body.introduction).trim(),status:'pending' as const,createdAt:clock()};db.applications.unshift(application);audit(db,s,'提交入驻申请',application.id,body.serviceType==='escort'?'护航资格':'组队资格');save(db);data=application;
    }
    else if(/^\/v1\/admin\/applications\/[^/]+\/review$/.test(route)&&method==='POST'){
      can(s,'admin');const a=db.applications.find(a=>a.id===route.split('/')[4]);check(a,'申请不存在',404);check(['pending','assessment'].includes(a.status),'该申请已处理');check(a.gameIds.length===1,'考核申请需按游戏分别处理');
      check(['assessment','approved','rejected'].includes(body.status),'审核操作无效');
      const approved=body.status==='approved';
      const note=body.note??'';
      check(typeof note==='string','审核说明必须为文本');
      const reviewNote=note.trim();
      check(reviewNote.length<=500&&!reviewNote.includes('\u0000'),'审核说明格式不正确');
      if(body.status==='assessment')check(a.status==='pending','已进入考核');
      if(approved){
        check(a.status==='assessment','需先通过资料审核并进入考核');
        check(Number.isInteger(body.score)&&body.score>=60&&body.score<=100,'考核通过需要 60～100 分的成绩');
        const p=db.players.find(p=>p.id===a.playerId)!;
        const previous=qualifiedGames(p,a.serviceType);
        p.qualifications=[...new Set([...p.qualifications,a.serviceType])];
        p.qualificationGames??={};
        p.qualificationGames[a.serviceType]=[...new Set([...previous,...a.gameIds])];
        p.gameIds=[...new Set([...p.gameIds,...a.gameIds])];
        p.approved=true;
      }
      a.status=body.status;a.score=body.score;a.reviewNote=reviewNote;a.reviewedAt=clock();
      const auditDetail=approved?`专项考核通过，成绩 ${a.score} 分`:body.status==='rejected'?'申请未通过':'资料审核通过，安排专项考核';
      audit(db,s,'审核入驻申请',a.id,reviewNote||auditDetail);
      save(db);data=a;
    }
    else if(route==='/v1/player/availability'&&method==='POST'){throw new ApiError(403,'接单状态由平台管理，用户不能修改');}
    else if(/^\/v1\/admin\/players\/[^/]+$/.test(route)&&method==='PATCH'){
      can(s,'admin');const p=db.players.find(p=>p.id===route.split('/').pop()&&!closedAccounts.includes(p.userId));check(p,'成员不存在',404);
      if(body.approved!==undefined){check(body.approved===false,'请通过入驻申请与考核流程授予资格');p.approved=false;p.qualifications=[];p.qualificationGames={};}if(body.available!==undefined){check(typeof body.available==='boolean','接单状态无效');p.available=body.available;}
      check(Object.keys(body).every(key=>['available','approved','commissionBps'].includes(key)),'成员设置字段无效');if(body.commissionBps!==undefined){check(Number.isInteger(body.commissionBps)&&body.commissionBps>=0&&body.commissionBps<=10000,'平台抽佣应为0%～100%，最多两位小数');p.commissionBps=body.commissionBps;}audit(db,s,'更新队友',p.name,`审核：${p.approved?'通过':'待审'}；可接单：${p.available?'是':'否'}；平台抽佣：${(p.commissionBps??DEFAULT_COMMISSION_BPS)/100}%`);save(db);data=p;
    }
    else if(route==='/v1/wallet'&&method==='GET'){check(profile,'用户资料不存在');data={total:0,balance:0,pending:0,available:0,frozen:0,settled:0,simulation:db.settlements.filter(v=>v.playerId===s.playerId).reduce((n,v)=>n+v.amount,0),holdHours:24,bank:null,withdrawals:[],entries:[]};}
    else if(route==='/v1/wallet/bank/verification'&&method==='GET'){data={enabled:false};}
    else if(route.startsWith('/v1/wallet/')&&method==='POST'){throw new ApiError(403,'交互演示不支持保存收款账户或真实提现');}
    else if(route==='/v1/admin/withdrawals'&&method==='GET'){can(s,'admin','finance','viewer');data=[];}
    else if(route==='/v1/player/wallet'&&method==='GET'){
      check(profile,'用户资料不存在');const orders=db.orders.filter(o=>orderMembers(o).some(m=>m.playerId===s.playerId)&&o.status==='completed');const batches=db.settlements.filter(v=>v.playerId===s.playerId);const settled=batches.filter(v=>v.status==='paid').reduce((n,v)=>n+v.amount,0);
      data={total:orders.reduce((n,o)=>n+participantEarnings(o,s.playerId),0),pending:orders.reduce((n,o)=>n+participantEarnings(o,s.playerId),0)-settled,settled,available:orders.filter(o=>unsettled(o)&&!orderMembers(o).find(m=>m.playerId===s.playerId)?.settlementId).reduce((n,o)=>n+participantEarnings(o,s.playerId),0),orders,settlements:batches.map(batch=>({...batch,fundMode:'simulation'}))} satisfies Wallet;
    }
    else if(route==='/v1/admin/settlements'&&method==='GET'){can(s,'admin','finance');data=db.settlements;}
    else if(route==='/v1/admin/settlements'&&method==='POST'){
      can(s,'admin','finance');throw new ApiError(410,'报酬由系统自动结算，无需手动生成批次');
    }
    else if(/^\/v1\/admin\/settlements\/[^/]+\/pay$/.test(route)&&method==='POST'){
      can(s,'admin','finance');throw new ApiError(410,'报酬由系统自动结算，无需手动付款');
    }
    else if(route==='/v1/admin/dashboard'&&method==='GET'){
      check(isStaff(s.role),'无权查看运营数据',403);const today=day(clock());const todayOrders=db.orders.filter(o=>day(o.createdAt)===today);
      const revenue=(list:Order[])=>list.filter(paid).reduce((n,o)=>n+o.amount-(o.refundStatus==='refunded'?o.refundAmount||0:0),0);
      data={todayRevenue:revenue(db.orders.filter(o=>o.paidAt&&day(o.paidAt)===today)),todayOrders:todayOrders.length,liveOrders:db.orders.filter(o=>['accepted','serving','confirming'].includes(o.status)).length,refundPending:db.orders.filter(o=>o.refundStatus==='pending').length,pendingApplications:db.applications.filter(a=>['pending','assessment'].includes(a.status)).length,pendingWithdrawals:0,onlinePlayers:db.players.filter(p=>p.approved&&p.available).length,totalPlayers:db.players.filter(p=>p.approved).length,availablePlayers:db.players.filter(p=>p.approved&&p.available&&!db.orders.some(o=>orderMembers(o).some(m=>m.playerId===p.id)&&['accepted','serving','confirming'].includes(o.status))).length,unassigned:db.orders.filter(o=>o.status==='waiting'&&o.refundStatus!=='pending').length,pendingPayout:db.orders.filter(unsettled).reduce((n,o)=>n+unsettledAmount(o),0),revenueTrend:Array.from({length:7},(_,i)=>{const d=day(clock()-(6-i)*86400000);const list=db.orders.filter(o=>day(o.createdAt)===d);return {label:d.slice(5).replace('-','/'),revenue:revenue(list),orders:list.length};}),gameDistribution:db.games.map(g=>({name:g.name,orders:db.orders.filter(o=>o.gameId===g.id&&paid(o)).length,color:g.color})),recentOrders:db.orders.slice().sort((a,b)=>b.createdAt-a.createdAt).slice(0,6),activity:db.audit.slice(0,6)} satisfies Dashboard;
    }
    else if(route==='/v1/admin/audit'&&method==='GET'){can(s,'admin');data=db.audit;}
    else if(route==='/v1/admin/products'&&method==='GET'){
      can(s,'admin','viewer');
      data=db.products!.filter(isClubProduct).sort((a,b)=>b.createdAt-a.createdAt||a.id.localeCompare(b.id));
    }
    else if(route==='/v1/admin/products'&&method==='POST'){
      can(s,'admin');
      check(body&&typeof body==='object'&&!Array.isArray(body),'商品资料格式不正确');
      check(Object.keys(body).every(k=>['gameId','serviceType','title','description','task','price','requestId'].includes(k)),'含有不支持的参数');
      const {gameId,serviceType,price}=body;
      check(db.games.some(game=>game.id===gameId),'请选择有效游戏');
      check(serviceType==='hourly'||serviceType==='escort','请选择组队或护航类型');
      check(Number.isInteger(price)&&price>=100&&price<=100000&&price%100===0,'新商品须使用整元单价，以支持小程序金币支付');
      const title=mockText(body.title,40);
      const description=mockText(body.description??'',200);
      const task=mockText(body.task??'',200);
      const requestId=mockText(body.requestId??'',80);
      check(title,'请填写商品名称');
      check(serviceType==='escort'?!!task:!task,'护航商品须填写约定任务，组队商品无需任务');
      check(!requestId||/^[A-Za-z0-9_-]{8,80}$/.test(requestId),'商品保存请求号无效');
      const productId=requestId?`product_${s.userId}_${requestId}`:id('product_');
      const existing=db.products!.find(item=>item.id===productId);
      if(existing){
        check(existing.gameId===gameId&&existing.serviceType===serviceType&&existing.title===title
          &&existing.description===description&&existing.price===price&&existing.task===task,'该保存请求已处理，请刷新商品列表',409);
        data=existing;
      }else{
        const product:Product={id:productId,userId:null,playerId:null,sellerType:'club',sellerName:CLUB_NAME,
          gameId,serviceType,title,description,price,task,active:false,createdAt:clock()};
        db.products!.push(product);
        audit(db,s,'新增官方商品',product.id,product.title);
        save(db);
        data=product;
      }
    }
    else if(/^\/v1\/admin\/products\/[A-Za-z0-9_-]+$/.test(route)&&method==='PATCH'){
      can(s,'admin');
      const product=db.products!.find(p=>p.id===route.split('/').pop()&&isClubProduct(p));
      check(product,'官方商品不存在',404);
      check(body&&typeof body==='object'&&!Array.isArray(body),'商品资料格式不正确');
      const fields=Object.keys(body);
      check(fields.length>0&&fields.every(k=>['title','description','price','task','active'].includes(k)),'请提供支持的商品字段');
      const next={...product},changes:string[]=[];
      for(const key of ['title','description','task'] as const){
        if(!(key in body))continue;
        const value=mockText(body[key],key==='title'?40:200);
        if(key==='title')check(value.length>0,'请填写商品名称');
        if(key==='task')check(product.serviceType==='escort'?value.length>0:value.length===0,'约定任务与服务类型不符');
        if(next[key]!==value)changes.push({title:'商品名称',description:'商品说明',task:'约定任务'}[key]);
        next[key]=value;
      }
      if('price' in body){
        check(Number.isInteger(body.price)&&body.price>=100&&body.price<=100000,'单价须为 100 至 100000 的整数分');
        if(body.price!==product.price)changes.push(`单价由 ${product.price} 分改为 ${body.price} 分`);
        next.price=body.price;
      }
      if('active' in body){
        check(typeof body.active==='boolean','上下架状态必须为布尔值');
        if(body.active!==product.active)changes.push(body.active?'上架':'下架');
        next.active=body.active;
      }
      if(changes.length){Object.assign(product,next);audit(db,s,'更新官方商品',product.id,changes.join('、'));save(db);}
      data=product;
    }
    else if(route==='/v1/admin/settings'&&method==='PATCH'){
      can(s,'admin');throw new ApiError(410,'交易规则默认平台抽佣20%，可在成员管理单独调整；待支付10分钟自动关闭，暂不支持修改全局规则');
    }
    else if(route==='/v1/demo/reset'&&method==='POST'){can(s,'admin');const fresh=createSeed(clock());fresh.sessions=db.sessions;save(fresh);data={reset:true};}
    else throw new ApiError(404,`模拟接口不存在：${method} ${route}`);
    if(method==='POST'&&/^\/v1\/orders\//.test(route)&&data&&typeof data==='object'&&'bossId' in data){const order=data as Order;if(order.memberCommission&&orderMembers(order).length)order.earnings=totalMemberEarnings(order);}
    const response=clone(data);
    const redact=(o:Order)=>{if(o.memberCommission&&!o.playerId&&!isStaff(s.role)&&o.bossId!==s.userId&&profile&&(!o.preferredPlayerId||o.preferredPlayerId===profile.id)){o.estimatedCommissionBps=profile.commissionBps??DEFAULT_COMMISSION_BPS;o.earnings=Math.floor(orderRevenue(o)*(10000-o.estimatedCommissionBps)/10000);}if(q.get('scope')==='hall'||!isStaff(s.role)&&o.bossId!==s.userId&&!orderMembers(o).some(m=>m.playerId===s.playerId)){delete o.contactPhone;delete o.contactWechat;}return o;};
    if(route==='/v1/orders'&&method==='GET'&&Array.isArray(response))response.forEach(redact);
    else if(/^\/v1\/orders\//.test(route)&&response&&typeof response==='object'&&'bossId' in response)redact(response as Order);
    return {code:0,message:'ok',data:response,requestId:id('req-')};
  }
  return {dispatch,read:()=>clone(read())};
}
let fallback:MemoryStorage|undefined;
function browserStorage():StorageAdapter {if(typeof localStorage!=='undefined')return localStorage;return fallback??=new MemoryStorage();}
export function createMockTransport(storage:StorageAdapter=browserStorage(),latency=160):Transport {
  const server=createMockServer(storage);
  return async<T>(method:string,path:string,body?:unknown,token?:string):Promise<T>=>{
    if(latency)await new Promise(r=>setTimeout(r,latency+Math.random()*100));
    const run=()=>server.dispatch(method,path,body,token).data as T;
    if(typeof window!=='undefined'&&window.navigator?.locks)return window.navigator.locks.request('stellar-club-mock-db',run);
    return run();
  };
}
