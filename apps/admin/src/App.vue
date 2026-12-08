<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { ArrowRight, Bell, Search, Refresh, Download, TrendCharts, Fold, Expand, Grid, Goods, Tickets, User, UserFilled, Service, TopRight, Check, Close, CircleCheck, Clock, CreditCard } from '@element-plus/icons-vue';
import { api, useStaff, httpMode, acceptanceMode } from './store';
import StaffLogin from './components/StaffLogin.vue';
import WalletOverview from './components/WalletOverview.vue';
import ProductDesk from './components/ProductDesk.vue';
import MemberDetailsDialog from './components/MemberDetailsDialog.vue';
import { CLUB_NAME, CLUB_NAME_EN, ApiError, CATALOG_TTL_MS, adminRefreshResources, refreshDelay, canServe, serviceLabels, orderSummary, orderMembers, participantEarnings, money, compactMoney, statusLabels, roleLabels, time, type Application, type Order, type Player, type Game, type Dashboard, type ClubSettings, type ClubUser, type Product } from '@stellar/core';
const staff=useStaff();
const authReady=ref(false);
const nav=[{id:'dashboard',label:'概览看板',icon:Grid},{id:'orders',label:'订单工作台',icon:Tickets},{id:'products',label:'商品管理',icon:Goods},{id:'players',label:'成员管理',icon:UserFilled},{id:'refunds',label:'退款售后',icon:Service},{id:'withdrawals',label:'收益管理',icon:CreditCard}];
const legacyPages:Record<string,string>={customers:'players',users:'players',applications:'players',settlements:'orders',settings:'dashboard'};
const initialPage=location.hash.slice(1)||'dashboard';
const page=ref(legacyPages[initialPage]||initialPage);
const registeredUsers=ref<ClubUser[]>([]),memberFilter=ref('all'),acceptanceFilter=ref('all'),progressDrawer=ref(false),progressUserId=ref('');
const memberFilters=[{id:'all',label:'全部用户'},{id:'qualified',label:'已入驻'},{id:'onboarding',label:'入驻处理中'},{id:'ordinary',label:'普通用户'}];
let memberRevision=0;
const applicationLabels:Record<Application['status'],string>={pending:'资料待审核',assessment:'专项考核中',approved:'已通过',rejected:'未通过'};
const applications=ref<Application[]>([]);
const applicationDialog=ref(false),selectedApplication=ref<Application|null>(null),applicationAction=ref<'assessment'|'approved'|'rejected'>('assessment'),assessmentScore=ref(80);
const adminProducts=ref<Product[]>([]);
let productRevision=0;
function productSaved(product:Product) {
  productRevision++;
  adminProducts.value=adminProducts.value.some(p=>p.id===product.id)
    ?adminProducts.value.map(p=>p.id===product.id?product:p)
    :[product,...adminProducts.value];
}
const serviceFilter=ref('all');
const orders=ref<Order[]>([]),players=ref<Player[]>([]),games=ref<Game[]>([]),dashboard=ref<Dashboard|null>(null),settings=ref<ClubSettings|null>(null);
const loading=ref(true),refreshing=ref(false),busy=ref(false),loadError=ref(''),query=ref(''),globalSearch=ref(''),gameFilter=ref('all'),statusFilter=ref('all'),refundFilter=ref('pending'),currentPage=ref(1),pageSize=8,sidebarCollapsed=ref(false);
const sidebarViewport=window.matchMedia('(max-width: 800px)');
const isCompactViewport=ref(sidebarViewport.matches),mobileSidebarOpen=ref(false);
const sidebarExpanded=computed(()=>isCompactViewport.value?mobileSidebarOpen.value:!sidebarCollapsed.value);
const sidebarToggleLabel=computed(()=>isCompactViewport.value?(mobileSidebarOpen.value?'关闭菜单':'打开菜单'):(sidebarCollapsed.value?'展开侧边栏':'收起侧边栏'));
function toggleSidebar(){if(isCompactViewport.value)mobileSidebarOpen.value=!mobileSidebarOpen.value;else sidebarCollapsed.value=!sidebarCollapsed.value;}
function onSidebarViewportChange(event:MediaQueryListEvent){isCompactViewport.value=event.matches;mobileSidebarOpen.value=false;}
function onSidebarKeydown(event:KeyboardEvent){if(event.key==='Escape'&&mobileSidebarOpen.value){mobileSidebarOpen.value=false;document.querySelector<HTMLButtonElement>('.sidebar-toggle')?.focus();}}
const orderDrawer=ref(false),selectedOrder=ref<Order|null>(null),assignDialog=ref(false),assignPlayer=ref(''),refundDialog=ref(false),reviewApprove=ref(true),playerDialog=ref(false),selectedPlayer=ref<Player|null>(null),editCommission=ref(20),roleDialog=ref(false),customerDrawer=ref(false),customerId=ref('');
let refreshTimer:ReturnType<typeof setTimeout>;
const isAdmin=computed(()=>staff.session?.role==='admin');
const isViewer=computed(()=>staff.session?.role==='viewer');
const icpBeian=computed(()=>settings.value?.icpBeian||(import.meta.env.VITE_ICP_BEIAN||'').trim());
const canFinance=computed(()=>['admin','finance'].includes(staff.session?.role||''));
const canDispatch=computed(()=>['admin','customer_service'].includes(staff.session?.role||''));
const canBrowseProducts=computed(()=>isAdmin.value||isViewer.value);
const canBrowseFinance=computed(()=>canFinance.value||isViewer.value);
const availableNav=computed(()=>nav.filter(n=>(n.id!=='products'||canBrowseProducts.value)&&(n.id!=='withdrawals'||canBrowseFinance.value)));
const pageLabel=computed(()=>nav.find(n=>n.id===page.value)?.label||'概览看板');
const pendingRefunds=computed(()=>orders.value.filter(o=>o.refundStatus==='pending'));
const pendingWithdrawalsCount=ref(0);
const pendingUnassignedCount=computed(()=>orders.value.length?orders.value.filter(o=>o.status==='waiting'&&!refundFrozen(o)).length:(dashboard.value?.unassigned||0));
const pendingApplicationsCount=computed(()=>isAdmin.value?(applications.value.length?pendingApplications.value.length:(dashboard.value?.pendingApplications||0)):0);
const pendingRefundsCount=computed(()=>canFinance.value?(orders.value.length?pendingRefunds.value.length:(dashboard.value?.refundPending||0)):0);
const totalTodoCount=computed(()=>(canDispatch.value?pendingUnassignedCount.value:0)+pendingApplicationsCount.value+pendingRefundsCount.value+(canFinance.value?pendingWithdrawalsCount.value:0));
const filteredOrders=computed(()=>orders.value.filter(o=>(statusFilter.value==='all'||o.status===statusFilter.value)&&(serviceFilter.value==='all'||o.serviceType===serviceFilter.value)&&(gameFilter.value==='all'||o.gameId===gameFilter.value)&&[o.id,o.bossName,o.playerName,o.gameName].join(' ').toLowerCase().includes(query.value.trim().toLowerCase())));
const pagedOrders=computed(()=>filteredOrders.value.slice((currentPage.value-1)*pageSize,currentPage.value*pageSize));
const filteredRefunds=computed(()=>orders.value.filter(o=>o.refundStatus!=='none'&&(refundFilter.value==='all'||o.refundStatus===refundFilter.value)&&[o.id,o.bossName,o.playerName].join(' ').includes(query.value)));
const qualificationTags=(p?:Player)=>p?games.value.flatMap(g=>(['hourly','escort'] as const).filter(type=>canServe(p,type,g.id)).map(type=>g.name+' · '+(type==='escort'?'护航':'组队'))):[];
const allMembers=computed(()=>registeredUsers.value.map(user=>{
  const list=orders.value.filter(o=>o.bossId===user.id);
  const profile=players.value.find(p=>p.userId===user.id);
  const history=applications.value.filter(a=>a.userId===user.id).sort((a,b)=>b.createdAt-a.createdAt);
  return {
    ...user,
    profile:profile?.approved ? profile : undefined,
    count:list.length,
    total:list.filter(o=>o.paidAt).reduce((n,o)=>n+o.amount-(o.refundStatus==='refunded'?o.refundAmount||0:0),0),
    last:list.length?Math.max(...list.map(o=>o.createdAt)):null,
    qualificationTags:qualificationTags(profile),
    applications:history,
    pendingApplications:history.filter(a=>['pending','assessment'].includes(a.status)),
  };
}));
const filteredMembers=computed(()=>{
  const term=query.value.trim().toLowerCase();
  return allMembers.value.filter(member=>{
    const profile=member.profile;
    if(memberFilter.value==='onboarding'&&!member.pendingApplications.length)return false;
    if(memberFilter.value==='qualified'&&!profile)return false;
    if(memberFilter.value==='ordinary'&&(profile||member.pendingApplications.length))return false;
    if(acceptanceFilter.value!=='all'&&(!profile||profile.available!==(acceptanceFilter.value==='allowed')))return false;
    if(gameFilter.value!=='all'&&!profile?.gameIds.includes(gameFilter.value)
      &&!member.pendingApplications.some(a=>a.gameIds.includes(gameFilter.value)))return false;
    return [member.name,member.id,profile?.id,profile?.subtitle,...(profile?.tags||[]),...member.qualificationTags]
      .join(' ').toLowerCase().includes(term);
  });
});
const selectedCustomer=computed(()=>allMembers.value.find(member=>member.id===customerId.value));
const customerOrders=computed(()=>orders.value.filter(o=>o.bossId===customerId.value));
const memberDetailsFor=ref<ClubUser|null>(null);
function openCustomerOrders(user:ClubUser){customerId.value=user.id;customerDrawer.value=true;}
function openMemberDetails(user:ClubUser){
  if(!isAdmin.value){openCustomerOrders(user);return;}
  memberDetailsFor.value={id:user.id,name:user.name};
}
const progressUser=computed(()=>allMembers.value.find(member=>member.id===progressUserId.value));
const pendingApplications=computed(()=>applications.value.filter(a=>['pending','assessment'].includes(a.status)));
function openProgress(userId:string){progressUserId.value=userId;progressDrawer.value=true;}
const refundFrozen=(o:Order)=>['pending','processing'].includes(o.refundStatus);
const refundLabel=(status:Order['refundStatus'])=>({none:'无售后',pending:'待审核',processing:'渠道处理中',refunded:httpMode?'已原路退款':'已模拟退款',rejected:'未通过'})[status];
function settlementLabel(o:Order){if(['pending','processing'].includes(o.refundStatus))return '售后暂停结算';if(o.status==='cancelled')return '未产生报酬';if(o.status!=='completed')return '确认完成后自动结算';if(o.settlementStatus==='credited')return '收入已记账 · 待钱包提现';return o.settlementStatus==='paid'||o.timeline.some(e=>e.label==='系统自动结算完成（模拟）')?'报酬已付款':'收入待记账';}
const matchingPlayers=computed(()=>players.value.filter(p=>p.approved&&p.available&&p.userId!==selectedOrder.value?.bossId&&canServe(p,selectedOrder.value?.serviceType||'hourly',selectedOrder.value?.gameId||'')));
const gameBy=(id:string)=>games.value.find(g=>g.id===id);
const playerBusy=(id:string)=>orders.value.some(o=>orderMembers(o).some(m=>m.playerId===id)&&['accepted','serving','confirming'].includes(o.status)&&o.id!==selectedOrder.value?.id);
const formatDate=computed(()=>new Intl.DateTimeFormat('zh-CN',{timeZone:'Asia/Shanghai',month:'long',day:'numeric',weekday:'long'}).format(Date.now()));
const trendMax=computed(()=>Math.max(...(dashboard.value?.revenueTrend.map(d=>d.revenue)||[0]),10000));
const trendPoints=computed(()=>dashboard.value?.revenueTrend.map((d,i)=>`${55+i*90},${192-d.revenue/trendMax.value*150}`).join(' ')||'');
const chartArea=computed(()=>`M 55 200 L ${trendPoints.value.split(' ').join(' L ')} L 595 200 Z`);
const totalGameOrders=computed(()=>dashboard.value?.gameDistribution.reduce((n,g)=>n+g.orders,0)||0);
const ringStyle=computed(()=>{let start=0;const stops=dashboard.value?.gameDistribution.map(g=>{const end=start+g.orders/(totalGameOrders.value||1)*100;const v=`${g.color} ${start}% ${end}%`;start=end;return v;});return {background:`conic-gradient(${stops?.join(',')||'#eee 0% 100%'})`};});
watch([query,gameFilter,statusFilter,serviceFilter],()=>currentPage.value=1);
function normalizeAdminHomePath(){
  if(!httpMode&&!acceptanceMode)return;
  const base=import.meta.env.BASE_URL||'/admin/';
  const home=`${base}home`;
  if(location.pathname===base||location.pathname===base.replace(/\/$/,'')){
    history.replaceState(null,'',`${home}${location.search}${location.hash}`);
  }
}
function navigate(id:string){normalizeAdminHomePath();mobileSidebarOpen.value=false;page.value=id;location.hash=id;query.value='';gameFilter.value='all';statusFilter.value='all';serviceFilter.value='all';memberFilter.value='all';acceptanceFilter.value='all';currentPage.value=1;}
function onHash(){const raw=location.hash.slice(1)||'dashboard',id=legacyPages[raw]||raw;if(availableNav.value.some(n=>n.id===id)){if(id!==raw)navigate(id);else page.value=id;}else navigate('dashboard');}
let catalogLoadedAt=0,refreshAgain=false,refreshVisibleAgain=false,adminMounted=false;
async function load(silent=false,visibleOnly=false){
  if(refreshing.value){if(!visibleOnly)refreshAgain=true;else refreshVisibleAgain=true;return;}
  refreshing.value=true;if(!silent)loading.value=true;let requestSession:object|null=null;
  try{
    if(!staff.session)return;
    requestSession=staff.session;const resources=adminRefreshResources(page.value,!visibleOnly);
    if(orderDrawer.value||customerDrawer.value||progressDrawer.value){if(!resources.includes('orders'))resources.push('orders');if(progressDrawer.value){if(!resources.includes('applications'))resources.push('applications');if(!resources.includes('users'))resources.push('users');}}
    const updates:Promise<()=>void>[]=[];
    const request=<T,>(promise:Promise<T>,apply:(value:T)=>void)=>updates.push(promise.then(value=>()=>apply(value)));
    const refreshCatalog=!catalogLoadedAt||!silent||Date.now()-catalogLoadedAt>=CATALOG_TTL_MS;
    if(refreshCatalog){request(api.games(),value=>games.value=value);request(api.settings(),value=>settings.value=value);}
    if(resources.includes('orders'))request(api.orders({scope:'all'}),value=>orders.value=value);
    const rosterRevision=memberRevision;
    if(resources.includes('players'))request(api.players(),value=>{if(rosterRevision===memberRevision)players.value=value;});
    if(page.value==='products'&&canBrowseProducts.value){
      const revision=productRevision;
      request(api.adminProducts(),value=>{if(revision===productRevision)adminProducts.value=value;});
    }
    if(resources.includes('dashboard'))request(api.dashboard(),value=>{dashboard.value=value;if(typeof value.pendingWithdrawals==='number')pendingWithdrawalsCount.value=value.pendingWithdrawals;});
    if(resources.includes('users'))request(api.users(),value=>{if(rosterRevision===memberRevision)registeredUsers.value=value;});
    if(resources.includes('applications'))request(api.applications(),value=>applications.value=value);
    const apply=await Promise.all(updates);if(staff.session!==requestSession)return;
    apply.forEach(update=>update());if(refreshCatalog)catalogLoadedAt=Date.now();
    if(selectedOrder.value)selectedOrder.value=orders.value.find(o=>o.id===selectedOrder.value?.id)||selectedOrder.value;loadError.value='';
  }catch(e){if(requestSession&&staff.session!==requestSession)return;if(e instanceof ApiError&&e.code===401){clearWorkspace();return;}loadError.value=e instanceof Error?e.message:'数据加载失败';}
  finally{loading.value=false;refreshing.value=false;if(refreshAgain||refreshVisibleAgain){const visible=!refreshAgain;refreshAgain=false;refreshVisibleAgain=false;void load(true,visible);}}
}
function scheduleRefresh(){clearTimeout(refreshTimer);if(document.hidden||!adminMounted)return;refreshTimer=setTimeout(async()=>{try{await load(true,true);}finally{scheduleRefresh();}},refreshDelay('admin',page.value));}
function onVisibilityChange(){if(document.hidden)clearTimeout(refreshTimer);else{void load(true,true);scheduleRefresh();}}
watch(page,()=>{memberDetailsFor.value=null;if(adminMounted){void load(true,true);scheduleRefresh();}});
watch(()=>staff.session,session=>{
  memberDetailsFor.value=null;
  adminProducts.value=[]; productRevision++;
  if(session&&adminMounted){
    if(page.value==='products'&&!canBrowseProducts.value)navigate('dashboard');
    void load();
  }
});
async function run(job:()=>Promise<void>){if(busy.value)return;busy.value=true;try{await job();}catch(e){if(e instanceof ApiError&&e.code===401)clearWorkspace();if(e!=='cancel'&&e!=='close')ElMessage.error(e instanceof Error?e.message:'操作失败');}finally{busy.value=false;}}
function openOrder(o:Order){selectedOrder.value=o;orderDrawer.value=true;}
function openAssign(o:Order){selectedOrder.value=o;assignPlayer.value='';assignDialog.value=true;}
async function submitAssign(){await run(async()=>{if(!assignPlayer.value){ElMessage.warning('请选择成员');return;}await api.act(selectedOrder.value!.id,'assign',{playerId:assignPlayer.value});assignDialog.value=false;await load(true);ElMessage.success('派单成功，两端订单已同步');});}
function openReview(o:Order,approve:boolean){selectedOrder.value=o;reviewApprove.value=approve;refundDialog.value=true;}
async function submitReview(){await run(async()=>{await api.act(selectedOrder.value!.id,'review-refund',{approve:reviewApprove.value});refundDialog.value=false;await load(true);ElMessage.success(reviewApprove.value?((httpMode||acceptanceMode)?'审批已记录，退款等待渠道确认':'已模拟原路退款，报酬已调整'):'已拒绝退款申请');});}
async function requestRefund(o:Order){await run(async()=>{await ElMessageBox.confirm('确认对该订单发起全额退款申请？','发起退款申请',{confirmButtonText:'确认发起',cancelButtonText:'取消',type:'warning'});await api.act(o.id,'refund',{amount:o.amount});await load(true);ElMessage.success('已提交退款申请');});}
async function cancelOrder(o:Order){await run(async()=>{await ElMessageBox.confirm('确认关闭这笔未支付订单？','取消订单',{confirmButtonText:'确认取消',cancelButtonText:'返回'});await api.act(o.id,'cancel');await load(true);ElMessage.success('订单已取消');});}
function editPlayer(p:Player){selectedPlayer.value=p;editCommission.value=(p.commissionBps??2000)/100;playerDialog.value=true;}
async function savePlayer(){await run(async()=>{if(typeof editCommission.value!=='number'||!Number.isFinite(editCommission.value))throw new Error('请输入有效的抽佣比例');await api.updatePlayer(selectedPlayer.value!.id,{commissionBps:Math.round(editCommission.value*100)});playerDialog.value=false;await load(true);ElMessage.success('抽佣已更新，成员以后接单或加入协作时生效');});}
async function togglePlayer(player:Player){
  if(!isAdmin.value)return;
  await run(async()=>{
    const session=staff.session, available=!player.available;
    const label=available?'允许接单':'禁止接单';
    await ElMessageBox.confirm(
      available?`恢复「${player.name}」的接单权限？`:`禁止「${player.name}」接取新订单？已接订单可继续履约。`,
      label,{confirmButtonText:label,cancelButtonText:'取消',type:available?'info':'warning',closeOnClickModal:false},
    );
    if(!isAdmin.value||staff.session!==session)return;
    const saved=await api.updatePlayer(player.id,{available});
    if(staff.session!==session)return;
    memberRevision++;
    players.value=players.value.map(entry=>entry.id===saved.id?{...entry,...saved}:entry);
    await load(true);
    if(staff.session===session)ElMessage.success(available?'已允许接单':'已禁止接单');
  });
}
async function deleteMember(user:ClubUser){
  if(!isAdmin.value)return;
  await run(async()=>{
    const session=staff.session;
    await ElMessageBox.confirm(
      `删除「${user.name}」（${user.id}）？删除后会撤销其登录会话，历史订单和账务仍可查询。此操作无法撤销。`,
      '删除用户',{confirmButtonText:'确认删除',confirmButtonClass:'el-button--danger',cancelButtonText:'取消',type:'warning',closeOnClickModal:false},
    );
    if(!isAdmin.value||staff.session!==session)return;
    await api.deleteUser(user.id);
    if(staff.session!==session)return;
    memberRevision++;
    registeredUsers.value=registeredUsers.value.filter(entry=>entry.id!==user.id);
    players.value=players.value.filter(entry=>entry.userId!==user.id);
    if(customerId.value===user.id){customerDrawer.value=false;customerId.value='';}
    if(progressUserId.value===user.id){progressDrawer.value=false;progressUserId.value='';}
    await load(true);
    if(staff.session===session)ElMessage.success('用户已删除');
  });
}
function openApplication(a:Application,status:'assessment'|'approved'|'rejected'){selectedApplication.value=a;applicationAction.value=status;assessmentScore.value=80;applicationDialog.value=true;}
async function reviewApplication(){
  const application=selectedApplication.value,status=applicationAction.value;
  if(!application)return;
  await run(async()=>{
    if(status==='approved')await api.reviewApplication(application.id,{status,score:assessmentScore.value});
    else await api.reviewApplication(application.id,{status});
    await load(true);
    applicationDialog.value=false;
    ElMessage.success('申请状态已更新');
  });
}
function clearWorkspace(){staff.clear();roleDialog.value=false;orders.value=[];players.value=[];registeredUsers.value=[];applications.value=[];pendingWithdrawalsCount.value=0;memberDetailsFor.value=null;dashboard.value=null;selectedOrder.value=null;orderDrawer.value=false;progressDrawer.value=false;customerDrawer.value=false;assignDialog.value=false;refundDialog.value=false;playerDialog.value=false;applicationDialog.value=false;catalogLoadedAt=0;}
async function logout(){await run(async()=>{await staff.logout();clearWorkspace();query.value='';globalSearch.value='';ElMessage.success('已退出登录');});}
function exportCsv(){
  let rows:(string|number)[][];
  rows=[['订单号','下单用户','游戏','区服','成员','服务类型','履约要求','金额（元）','状态','售后状态','创建时间'],...filteredOrders.value.map(o=>[o.id,o.bossName,o.gameName,o.region,orderMembers(o).map(m=>m.name).join('、')||'待接单',serviceLabels[o.serviceType],orderSummary(o),money(o.amount),statusLabels[o.status],o.refundStatus,time(o.createdAt)])];
  const escape=(v:string|number)=>{const text=String(v).replace(/^[\s]*[=+\-@]/,"'$&");return '"'+text.replace(/"/g,'""')+'"';};
  const blob=new Blob(['\ufeff'+rows.map(row=>row.map(escape).join(',')).join('\r\n')],{type:'text/csv;charset=utf-8;'});const url=URL.createObjectURL(blob);const a=document.createElement('a');a.href=url;a.download=`${CLUB_NAME}-订单-${new Date().toISOString().slice(0,10)}.csv`;a.click();URL.revokeObjectURL(url);ElMessage.success('CSV 已导出');
}
function openMobile(){window.open(`${import.meta.env.BASE_URL}../mobile/#/pages/index/index`,'_blank');}
function doSearch(){navigate('orders');query.value=globalSearch.value;globalSearch.value='';}
onMounted(async()=>{normalizeAdminHomePath();sidebarViewport.addEventListener('change',onSidebarViewportChange);window.addEventListener('keydown',onSidebarKeydown);try{api.settings().then(v=>settings.value=v).catch(()=>{});await staff.restore();if(staff.session)await load();}catch(e){loadError.value=e instanceof Error?e.message:'服务暂时无法连接';}finally{authReady.value=true;}if(!availableNav.value.some(n=>n.id===page.value))navigate('dashboard');if(location.hash.slice(1)!==page.value)navigate(page.value);adminMounted=true;scheduleRefresh();document.addEventListener('visibilitychange',onVisibilityChange);window.addEventListener('hashchange',onHash);window.addEventListener('storage',onStorage);});
function onStorage(e:StorageEvent){if(e.key==='stellar-club:database:v1')load(true);}
onUnmounted(()=>{sidebarViewport.removeEventListener('change',onSidebarViewportChange);window.removeEventListener('keydown',onSidebarKeydown);adminMounted=false;clearTimeout(refreshTimer);document.removeEventListener('visibilitychange',onVisibilityChange);window.removeEventListener('hashchange',onHash);window.removeEventListener('storage',onStorage);});
</script>

<template>
  <div v-if="!authReady" class="auth-loading" role="status">正在连接管理后台…</div>
  <StaffLogin v-else-if="!staff.session" :icp-beian="icpBeian"/>
  <div v-else class="admin-app" :class="{'sidebar-collapsed':sidebarCollapsed}">
    <button v-if="mobileSidebarOpen" class="sidebar-backdrop" aria-label="关闭菜单遮罩" @click="mobileSidebarOpen=false"/>
    <aside id="admin-sidebar" class="sidebar" :class="{collapsed:sidebarCollapsed,open:mobileSidebarOpen}"><button class="sidebar-close" aria-label="关闭菜单" @click="mobileSidebarOpen=false"><el-icon><Close/></el-icon></button><div class="brand" :title="settings?.name||CLUB_NAME"><span class="brand-symbol">✳</span><div>{{settings?.name||CLUB_NAME}}<small>{{CLUB_NAME_EN}}</small></div></div><div class="nav-caption">运营管理 <span>WORKSPACE</span></div><nav><button v-for="n in availableNav" :key="n.id" :aria-label="n.label" :title="n.label" :class="{active:page===n.id}" @click="navigate(n.id)"><el-icon><component :is="n.icon"/></el-icon><span>{{n.label}}</span><span v-if="n.id==='orders'&&canDispatch&&pendingUnassignedCount" class="todo-badge">{{pendingUnassignedCount}}</span><span v-if="n.id==='players'&&pendingApplicationsCount" class="todo-badge">{{pendingApplicationsCount}}</span><span v-if="n.id==='refunds'&&pendingRefundsCount" class="todo-badge">{{pendingRefundsCount}}</span><span v-if="n.id==='withdrawals'&&canFinance&&pendingWithdrawalsCount" class="todo-badge">{{pendingWithdrawalsCount}}</span></button></nav><div class="sidebar-bottom"><div class="staff-card" title="当前管理账号"><div class="staff-avatar">{{staff.session?.name.slice(0,1)||'管'}}</div><div><strong>{{staff.session?.name}}<span>{{staff.session?roleLabels[staff.session.role]:''}}</span></strong></div></div></div></aside>
    <div class="main-shell"><header class="top-header"><div class="breadcrumb"><button class="sidebar-toggle" :aria-label="sidebarToggleLabel" :title="sidebarToggleLabel" :aria-expanded="sidebarExpanded" aria-controls="admin-sidebar" @click="toggleSidebar"><el-icon><Expand v-if="isCompactViewport||sidebarCollapsed"/><Fold v-else/></el-icon></button><span>运营管理</span><el-icon><ArrowRight/></el-icon><strong>{{pageLabel}}</strong></div><div class="header-actions"><div class="global-search"><el-icon><Search/></el-icon><input v-model="globalSearch" placeholder="搜索订单号、客户或成员" @keyup.enter="doSearch"/><kbd>↵</kbd></div><span class="environment"><i/> {{acceptanceMode?'内部验收':httpMode?'服务工作台':'模拟环境'}}</span><el-popover placement="bottom-end" :width="320" trigger="click"><template #reference><button class="notification-button" aria-label="查看待办提醒"><el-icon><Bell/></el-icon><span v-if="totalTodoCount" class="bell-todo-badge">{{totalTodoCount>99?'99+':totalTodoCount}}</span></button></template><div class="notification-panel"><strong>待办事项</strong><div class="notification-list"><button v-if="canDispatch" type="button" class="notification-item" @click="navigate('orders');statusFilter='waiting'"><span>待分配订单</span><span v-if="pendingUnassignedCount" class="todo-badge">{{pendingUnassignedCount}}</span><span v-else class="cell-muted">0</span></button><button v-if="isAdmin" type="button" class="notification-item" @click="navigate('players');memberFilter='onboarding'"><span>待审入驻申请</span><span v-if="pendingApplicationsCount" class="todo-badge">{{pendingApplicationsCount}}</span><span v-else class="cell-muted">0</span></button><button v-if="canFinance" type="button" class="notification-item" @click="navigate('refunds')"><span>待审核退款</span><span v-if="pendingRefundsCount" class="todo-badge">{{pendingRefundsCount}}</span><span v-else class="cell-muted">0</span></button><button v-if="canFinance" type="button" class="notification-item" @click="navigate('withdrawals')"><span>待付款提现</span><span v-if="pendingWithdrawalsCount" class="todo-badge">{{pendingWithdrawalsCount}}</span><span v-else class="cell-muted">0</span></button></div></div></el-popover><button class="header-avatar" aria-label="管理账号信息" title="管理账号信息" @click="roleDialog=true">{{staff.session?.name.slice(0,1)||'管'}}</button></div></header>
    <div v-if="!httpMode" class="demo-bar"><div><span class="demo-badge">DEMO</span> {{acceptanceMode?'内部验收：数据保存在服务器独立测试库，两端共享；收付款均为模拟。':'演示模式：所有收付款均为模拟，数据仅保存在当前浏览器。'}}</div><button @click="openMobile">打开 H5 联动体验 <el-icon><TopRight/></el-icon></button></div>
    <main class="main-content" v-loading="loading"><el-alert v-if="isViewer" title="只读浏览账号：当前仅拥有管理后台全部页面的查看权限，不支持执行任何编辑、审批或资金操作。" type="info" show-icon :closable="false" style="margin-bottom:16px"/><el-alert v-if="loadError" :title="loadError" type="error" show-icon :closable="false"><el-button link @click="load()">重新加载</el-button></el-alert>
      <div class="page-top"><div><div class="page-eyebrow">{{page==='dashboard'?'YOUR CLUB, AT A GLANCE':CLUB_NAME_EN+' / OPERATIONS'}}</div><h1>{{page==='dashboard'?'工作概览':pageLabel}}<span v-if="page==='dashboard'" class="greeting-sun">✳</span></h1><p>{{page==='dashboard'?`欢迎回来，${staff.session?.name||'管理员'}。这里是俱乐部今天的运营情况。`:({orders:'从下单到完成，让每一次服务都有迹可循。',products:'调整官方商品资料、售价和上架状态。',players:'管理注册用户、入驻审核、接单权限与平台抽佣。',refunds:'审核退款申请，核实服务记录并更新订单。'} as Record<string,string>)[page]}}</p></div><div class="page-top-actions"><span v-if="page==='dashboard'" class="today-date"><el-icon><Clock/></el-icon>{{formatDate}}</span><el-button v-if="page==='orders'" :icon="Download" @click="exportCsv()">导出订单</el-button><el-button v-if="page!=='withdrawals'" :icon="Refresh" :loading="refreshing" @click="load(true)">{{page==='dashboard'?'刷新数据':'刷新'}}</el-button></div></div>

      <template v-if="page==='dashboard' && dashboard">
        <div class="stats-grid"><div class="stat-card revenue-card"><div class="stat-head">今日实收（元）<div class="stat-icon green"><el-icon><CreditCard/></el-icon></div></div><div class="stat-value"><span>¥</span>{{compactMoney(dashboard.todayRevenue)}}</div><div class="stat-foot"><span class="stat-note">已扣除已完成退款</span><span class="tiny-chart">▁▂▁▃▂▅▄▆▅█</span></div></div><div class="stat-card"><div class="stat-head">今日新增订单<div class="stat-icon purple"><el-icon><Tickets/></el-icon></div></div><div class="stat-value">{{dashboard.todayOrders}}<small>笔</small></div><div class="stat-foot"><span class="stat-chip purple-chip">{{dashboard.liveOrders}} 笔服务流转中</span><button @click="navigate('orders')">查看订单 <el-icon><ArrowRight/></el-icon></button></div></div><div class="stat-card"><div class="stat-head">在线成员<div class="stat-icon blue"><el-icon><UserFilled/></el-icon></div></div><div class="stat-value">{{dashboard.onlinePlayers}}<small>/ {{dashboard.totalPlayers}} 人</small></div><div class="stat-foot"><span class="stat-chip green-chip"><i/> {{dashboard.availablePlayers}} 位可立即接单</span><button @click="navigate('players')"><el-icon><ArrowRight/></el-icon></button></div></div><div class="stat-card"><div class="stat-head">待处理售后<div class="stat-icon orange"><el-icon><Service/></el-icon></div></div><div class="stat-value">{{dashboard.refundPending}}<small>笔</small></div><div class="stat-foot"><span class="stat-note">及时回应，安心服务</span><button class="orange-link" @click="navigate('refunds')">去处理 <el-icon><ArrowRight/></el-icon></button></div></div></div>
        <div class="quick-actions"><button @click="navigate('orders');statusFilter='waiting'"><span class="quick-action-icon"><el-icon><Tickets/></el-icon></span><span>待分配订单<span class="quick-action-count-row"><strong>{{pendingUnassignedCount}} 笔</strong><span v-if="canDispatch&&pendingUnassignedCount" class="todo-badge">{{pendingUnassignedCount}}</span></span></span><el-icon><ArrowRight/></el-icon></button><button @click="navigate('refunds')"><span class="quick-action-icon purple-action"><el-icon><Service/></el-icon></span><span>待处理售后<span class="quick-action-count-row"><strong>{{dashboard.refundPending}} 笔</strong><span v-if="pendingRefundsCount" class="todo-badge">{{pendingRefundsCount}}</span></span></span><el-icon><ArrowRight/></el-icon></button><button @click="navigate('players');memberFilter='onboarding'"><span class="quick-action-icon"><el-icon><User/></el-icon></span><span>入驻处理中<span class="quick-action-count-row"><strong>{{pendingApplicationsCount}} 项申请</strong><span v-if="pendingApplicationsCount" class="todo-badge">{{pendingApplicationsCount}}</span></span></span><el-icon><ArrowRight/></el-icon></button><button v-if="canFinance" @click="navigate('withdrawals')"><span class="quick-action-icon purple-action"><el-icon><CreditCard/></el-icon></span><span>提现审批<span class="quick-action-count-row"><strong>{{pendingWithdrawalsCount}} 笔待付</strong><span v-if="pendingWithdrawalsCount" class="todo-badge">{{pendingWithdrawalsCount}}</span></span></span><el-icon><ArrowRight/></el-icon></button></div>
        <div class="dashboard-middle"><section class="panel revenue-panel"><div class="panel-heading"><div><h2>经营趋势 <span>REVENUE OVERVIEW</span></h2><p>最近 7 天订单净收款，按订单创建日归集</p></div><span class="date-range">最近 7 天</span></div><div class="chart-legend"><span><i class="legend-dot"/>订单净收款</span><strong>¥{{compactMoney(dashboard.revenueTrend.reduce((n,d)=>n+d.revenue,0))}}</strong><span class="legend-muted">合计</span></div><div class="line-chart"><svg viewBox="0 0 640 232" role="img" aria-label="最近七天订单净收款趋势"><defs><linearGradient id="areaFill" x1="0" x2="0" y1="0" y2="1"><stop offset="0%" stop-color="#8172de" stop-opacity=".23"/><stop offset="100%" stop-color="#8172de" stop-opacity=".01"/></linearGradient></defs><g v-for="i in 5" :key="i"><line x1="55" x2="610" :y1="200-(i-1)*40" :y2="200-(i-1)*40" stroke="#e9ebf0" stroke-dasharray="4 5"/><text x="0" :y="204-(i-1)*40" fill="#9b9eaa" font-size="10">{{compactMoney((i-1)*trendMax/4)}}</text></g><path :d="chartArea" fill="url(#areaFill)"/><polyline :points="trendPoints" fill="none" stroke="#8372df" stroke-width="2.8" stroke-linejoin="round" stroke-linecap="round"/><g v-for="(d,i) in dashboard.revenueTrend" :key="d.label"><circle :cx="55+i*90" :cy="192-d.revenue/trendMax*150" r="4" fill="#fff" stroke="#8372df" stroke-width="2"><title>{{d.label}}：¥{{money(d.revenue)}} / {{d.orders}} 笔</title></circle><text :x="55+i*90" y="226" text-anchor="middle" fill="#969aa7" font-size="10">{{d.label}}</text></g></svg></div></section><section class="panel distribution-panel"><div class="panel-heading"><div><h2>大家都在玩</h2><p>已付款订单的游戏分布</p></div><el-icon class="muted-icon"><TrendCharts/></el-icon></div><div class="donut-wrap"><div class="donut" :style="ringStyle"><div><strong>{{totalGameOrders}}</strong><span>已付款订单</span></div></div><span class="donut-decoration">✳</span></div><div class="game-legend"><div v-for="g in dashboard.gameDistribution" :key="g.name"><span class="legend-name"><i :style="{background:g.color}"/>{{g.name}}</span><strong>{{g.orders}} <small>笔</small></strong><span>{{Math.round(g.orders/(totalGameOrders||1)*100)}}%</span></div></div></section></div>
        <div class="dashboard-bottom"><section class="panel latest-panel"><div class="panel-heading"><div><h2>最新订单 <span class="count-soft">{{orders.length}}</span></h2><p>查看最新订单与处理进度</p></div><button class="panel-link" @click="navigate('orders')">全部订单 <el-icon><ArrowRight/></el-icon></button></div><el-table :data="dashboard.recentOrders" class="clean-table" @row-click="openOrder"><el-table-column label="订单 / 游戏" min-width="180"><template #default="{row}"><div class="table-game"><div class="game-tile" :style="{background:gameBy(row.gameId)?.color+'19',color:gameBy(row.gameId)?.color}">{{gameBy(row.gameId)?.short}}</div><div><strong>{{row.gameName}}</strong><small>{{row.id}}</small></div></div></template></el-table-column><el-table-column label="下单用户 / 成员" min-width="130"><template #default="{row}"><span class="table-person">{{row.bossName}}<span class="person-divider">/</span>{{row.playerName||'待接单'}}</span></template></el-table-column><el-table-column label="金额" width="92"><template #default="{row}"><strong class="table-money">¥{{money(row.amount)}}</strong></template></el-table-column><el-table-column label="状态" width="112"><template #default="{row}"><span class="status-badge" :class="row.refundStatus==='pending'?'refund':row.status"><i/>{{refundFrozen(row)?'售后处理中':statusLabels[row.status as keyof typeof statusLabels]}}</span></template></el-table-column><el-table-column label="" width="45"><template #default><el-icon class="muted-icon"><ArrowRight/></el-icon></template></el-table-column></el-table></section></div>
        <div class="dashboard-footer"><span><i/> {{acceptanceMode?'验收数据来自服务器测试库':httpMode?'服务数据由平台统一管理':'数据来自当前浏览器的模拟服务'}}</span><span><a v-if="icpBeian" href="https://beian.miit.gov.cn/" target="_blank" rel="noopener noreferrer" style="color:inherit;text-decoration:none;margin-right:12px">{{icpBeian}}</a>{{CLUB_NAME}} · 俱乐部工作台<span class="footer-star">✳</span></span></div>
      </template>

      <template v-else-if="page==='orders'">
        <div class="summary-strip"><div><span>全部订单</span><strong>{{orders.length}}</strong></div><div><span>待接单</span><strong class="purple-text">{{orders.filter(o=>o.status==='waiting').length}}</strong></div><div><span>服务流转中</span><strong>{{orders.filter(o=>['accepted','serving','confirming'].includes(o.status)).length}}</strong></div><div><span>已完成</span><strong>{{orders.filter(o=>o.status==='completed').length}}</strong></div></div>
        <section class="panel order-panel"><div class="table-tabs"><button v-for="f in [{id:'all',label:'全部订单'},...Object.entries(statusLabels).map(([id,label])=>({id,label}))]" :key="f.id" :class="{active:statusFilter===f.id}" @click="statusFilter=f.id">{{f.label}}<span v-if="f.id==='waiting'&&canDispatch&&pendingUnassignedCount" class="todo-badge">{{pendingUnassignedCount}}</span><span v-else>{{f.id==='all'?orders.length:orders.filter(o=>o.status===f.id).length}}</span></button></div><div class="table-toolbar"><el-input v-model="query" :prefix-icon="Search" placeholder="搜索订单号、下单用户、成员" clearable class="search-input"/><el-select v-model="serviceFilter" class="game-select" aria-label="订单类型" v-if="page==='orders'"><el-option label="全部类型" value="all"/><el-option label="护航订单" value="escort"/><el-option label="组队订单" value="hourly"/></el-select><el-select v-model="gameFilter" class="game-select"><el-option label="全部游戏" value="all"/><el-option v-for="g in games" :key="g.id" :label="g.name" :value="g.id"/></el-select><span class="result-count">共 {{filteredOrders.length}} 笔订单</span><el-button text :icon="Refresh" @click="query='';gameFilter='all';statusFilter='all';serviceFilter='all'">重置筛选</el-button></div><el-table :data="pagedOrders" empty-text="没有匹配的订单，请调整筛选条件"><el-table-column label="订单 / 创建时间" min-width="190"><template #default="{row}"><button class="order-id-link" @click="openOrder(row)">{{row.id}}</button><div class="cell-sub">{{time(row.createdAt)}}</div></template></el-table-column><el-table-column label="游戏 / 区服" min-width="160"><template #default="{row}"><div class="table-game"><div class="game-tile small-tile" :style="{background:gameBy(row.gameId)?.color+'19',color:gameBy(row.gameId)?.color}">{{gameBy(row.gameId)?.short}}</div><div><strong>{{row.gameName}}</strong><small>{{row.region}} · {{serviceLabels[row.serviceType as keyof typeof serviceLabels]}}</small></div></div></template></el-table-column><el-table-column label="下单用户" min-width="90" prop="bossName"/><el-table-column label="成员" min-width="90"><template #default="{row}"><span :class="{'cell-muted':!row.playerName}">{{row.playerName||'待接单'}}</span></template></el-table-column><el-table-column label="金额" width="100"><template #default="{row}"><strong class="table-money">¥{{money(row.amount)}}</strong></template></el-table-column><el-table-column label="状态" width="118"><template #default="{row}"><span class="status-badge" :class="row.status"><i/>{{statusLabels[row.status as keyof typeof statusLabels]}}</span><div v-if="refundFrozen(row)" class="refund-hint">售后处理中</div></template></el-table-column><el-table-column label="操作" min-width="150" fixed="right"><template #default="{row}"><el-button link type="primary" @click="openOrder(row)">详情</el-button><el-button v-if="canDispatch&&['waiting','accepted'].includes(row.status)&&!refundFrozen(row)" link type="primary" @click="openAssign(row)">{{row.playerId?'改派':'派单'}}</el-button><el-button v-if="canDispatch&&row.status==='unpaid'" link @click="cancelOrder(row)">取消</el-button></template></el-table-column></el-table><div class="table-pagination"><span>显示第 {{filteredOrders.length?((currentPage-1)*pageSize+1):0}}～{{Math.min(currentPage*pageSize,filteredOrders.length)}} 条，共 {{filteredOrders.length}} 条</span><el-pagination v-model:current-page="currentPage" :page-size="pageSize" :total="filteredOrders.length" layout="prev, pager, next" background/></div></section>
      </template>

      <ProductDesk v-else-if="page==='products'&&canBrowseProducts" :products="adminProducts" :games="games" :readonly="!isAdmin" @saved="productSaved"/>
      <WalletOverview v-else-if="page==='withdrawals'&&canBrowseFinance" :pending-withdrawals="pendingWithdrawalsCount" :readonly="!canFinance" @expired="clearWorkspace" @pending-count="pendingWithdrawalsCount=$event" />
      <template v-else-if="page==='players'">
        <div class="summary-strip">
          <div><span>注册用户</span><strong>{{allMembers.length}}</strong></div>
          <div><span>已入驻</span><strong>{{allMembers.filter(member=>member.profile).length}}</strong></div>
          <div><span>入驻待处理</span><strong class="orange-text">{{pendingApplications.length}}</strong></div>
          <div><span>可接单</span><strong class="purple-text">{{allMembers.filter(member=>member.profile?.available).length}}</strong></div>
        </div>
        <section class="panel">
          <div class="table-tabs">
            <button v-for="filter in memberFilters" :key="filter.id" type="button"
              :class="{active:memberFilter===filter.id}" :aria-pressed="memberFilter===filter.id"
              @click="memberFilter=filter.id">{{filter.label}}<span v-if="filter.id==='onboarding'&&pendingApplicationsCount" class="todo-badge">{{pendingApplicationsCount}}</span></button>
          </div>
          <div class="table-toolbar member-toolbar">
            <el-input v-model="query" :prefix-icon="Search" class="search-input" clearable
              aria-label="搜索成员" placeholder="搜索昵称、编号、游戏或标签"/>
            <el-select v-model="gameFilter" class="game-select" aria-label="筛选游戏">
              <el-option label="全部游戏" value="all"/>
              <el-option v-for="game in games" :key="game.id" :label="game.name" :value="game.id"/>
            </el-select>
            <el-select v-model="acceptanceFilter" class="game-select" aria-label="筛选接单状态">
              <el-option label="全部接单状态" value="all"/>
              <el-option label="可接单" value="allowed"/>
              <el-option label="已禁止接单" value="blocked"/>
            </el-select>
            <span class="result-count">共 {{filteredMembers.length}} 位用户</span>
          </div>
          <el-table :data="filteredMembers" row-key="id" class="member-table" empty-text="没有找到匹配的用户" @row-click="openMemberDetails">
            <el-table-column label="用户" min-width="170">
              <template #default="{row}">
                <div class="table-game">
                  <div class="customer-avatar">{{row.name.slice(0,1)}}</div>
                  <div>
                    <button type="button" class="member-name" aria-haspopup="dialog" @click.stop="openMemberDetails(row)">{{row.name}}</button>
                    <small>{{row.id}}</small>
                  </div>
                </div>
              </template>
            </el-table-column>
            <el-table-column label="入驻资格" min-width="160">
              <template #default="{row}">
                <div v-if="row.qualificationTags.length" class="game-tags">
                  <span v-for="label in row.qualificationTags" :key="label">{{label}}</span>
                </div>
                <span v-else class="cell-muted">未开通</span>
                <div v-for="a in row.pendingApplications" :key="a.id" class="cell-sub onboarding-status">
                  {{a.gameIds.map((id:string)=>gameBy(id)?.name||id).join('、')}} · {{a.serviceType==='escort'?'护航':'组队'}} · {{applicationLabels[a.status as Application['status']]}}
                </div>
              </template>
            </el-table-column>
            <el-table-column label="接单状态" min-width="130">
              <template #default="{row}">
                <template v-if="row.profile">
                  <span class="status-badge" :class="row.profile.available?'completed':'refund'"><i/>{{row.profile.available?'可接单':'已禁止接单'}}</span>
                  <div class="cell-sub">平台抽佣 {{(row.profile.commissionBps??2000)/100}}%</div>
                  <div class="cell-sub">评分 {{row.profile.rating}} · 服务 {{row.profile.completed}} 单</div>
                </template>
                <span v-else class="cell-muted">未入驻</span>
              </template>
            </el-table-column>
            <el-table-column label="消费记录" min-width="145">
              <template #default="{row}">
                <strong>{{row.count}} 单 · ¥{{money(row.total)}}</strong>
                <div class="cell-sub">{{row.last?time(row.last):'尚未下单'}}</div>
              </template>
            </el-table-column>
            <el-table-column label="操作" :width="isAdmin?205:156">
              <template #default="{row}">
                <div class="member-actions" @click.stop>
                  <el-button link type="primary" @click="openCustomerOrders(row)">查看订单</el-button>
                  <el-button v-if="row.applications.length" link type="primary" @click="openProgress(row.id)">
                    {{row.pendingApplications.length?'查看入驻进展':'入驻记录'}}
                    <span v-if="isAdmin&&row.pendingApplications.length" class="todo-badge inline-todo-badge">{{row.pendingApplications.length}}</span>
                  </el-button>
                  <template v-if="isAdmin&&row.profile">
                    <el-button link :type="row.profile.available?'danger':'primary'" :disabled="busy" @click="togglePlayer(row.profile)">
                      {{row.profile.available?'禁止接单':'允许接单'}}
                    </el-button>
                    <el-button link :disabled="busy" @click="editPlayer(row.profile)">调整抽佣</el-button>
                  </template>
                  <el-button v-if="isAdmin" link type="danger" :disabled="busy" @click="deleteMember(row)">删除用户</el-button>
                </div>
              </template>
            </el-table-column>
          </el-table>
        </section>
      </template>

      <template v-else-if="page==='refunds'"><div class="summary-strip"><div><span>待审核退款</span><strong class="orange-text">{{pendingRefunds.length}}</strong></div><div><span>待审核金额</span><strong>¥{{money(pendingRefunds.reduce((n,o)=>n+(o.refundAmount||0),0))}}</strong></div><div><span>{{httpMode?'已原路退款':'已模拟退款'}}</span><strong>{{orders.filter(o=>o.refundStatus==='refunded').length}} <small>笔</small></strong></div><div><span>已退款金额</span><strong>¥{{money(orders.filter(o=>o.refundStatus==='refunded').reduce((n,o)=>n+(o.refundAmount||0),0))}}</strong></div></div><section class="panel"><div class="table-tabs"><button v-for="f in [{id:'pending',label:'待审核'},{id:'processing',label:'渠道处理中'},{id:'refunded',label:'已退款'},{id:'rejected',label:'未通过'},{id:'all',label:'全部售后'}]" :key="f.id" :class="{active:refundFilter===f.id}" @click="refundFilter=f.id">{{f.label}}<span v-if="f.id==='pending'&&pendingRefundsCount" class="todo-badge">{{pendingRefundsCount}}</span></button></div><div class="table-toolbar"><el-input v-model="query" :prefix-icon="Search" class="search-input" clearable placeholder="搜索订单、下单用户或成员"/><span class="result-count">{{canFinance?'你可以审核退款':'当前为客服视角，可查看售后，财务或管理员可审核'}}</span></div><el-table :data="filteredRefunds" empty-text="当前没有这类售后申请"><el-table-column label="关联订单" min-width="185"><template #default="{row}"><button class="order-id-link" @click="openOrder(row)">{{row.id}}</button><div class="cell-sub">{{row.gameName}} · {{row.bossName}}</div></template></el-table-column><el-table-column label="申请金额" width="120"><template #default="{row}"><strong class="orange-text">¥{{money(row.refundAmount||0)}}</strong><div class="cell-sub">实付 ¥{{money(row.amount)}}</div></template></el-table-column><el-table-column label="退款原因" min-width="240"><template #default="{row}"><div class="reason-cell">{{row.refundReason}}</div><div v-if="row.refundReviewNote" class="cell-sub">审核：{{row.refundReviewNote}}</div></template></el-table-column><el-table-column label="状态" width="120"><template #default="{row}"><span class="status-badge" :class="row.refundStatus==='pending'?'unpaid':row.refundStatus==='refunded'?'completed':'cancelled'"><i/>{{refundLabel(row.refundStatus)}}</span></template></el-table-column><el-table-column label="操作" min-width="160"><template #default="{row}"><template v-if="row.refundStatus==='pending'&&canFinance"><el-button link type="primary" @click="openReview(row,true)">同意退款</el-button><el-button link type="danger" @click="openReview(row,false)">拒绝</el-button></template><el-button v-else link type="primary" @click="openOrder(row)">查看详情</el-button></template></el-table-column></el-table><div class="panel-footnote">退款通过原收款渠道退回；验收订单仅模拟。售后处理中暂停结算，已提现或提现中的订单须先核对资金。</div></section></template>


    </main>
    </div>

    <el-drawer v-model="orderDrawer" title="订单详情" size="500px" class="order-drawer"><template v-if="selectedOrder"><div class="drawer-status"><span class="status-badge" :class="selectedOrder.status"><i/>{{statusLabels[selectedOrder.status]}}</span><span v-if="refundFrozen(selectedOrder)" class="status-badge refund">售后处理中</span><h2>{{selectedOrder.gameName}} · {{serviceLabels[selectedOrder.serviceType]}}</h2><p>{{selectedOrder.id}}</p></div><div class="drawer-note"><strong>{{selectedOrder.serviceType==='escort'?'任务项':'服务时长'}}</strong><p>{{orderSummary(selectedOrder)}}</p></div><div class="drawer-note"><strong>{{selectedOrder.productId?'来源商品':'服务需求'}}</strong><p>{{selectedOrder.productTitle||'快速邀请'}} · {{selectedOrder.preferredPlayerId?'指定成员':'公共单'}}</p></div><div class="drawer-amount"><span>订单金额</span><strong>¥{{money(selectedOrder.amount)}}</strong></div><div class="detail-grid"><div><span>下单用户</span><strong>{{selectedOrder.bossName}}</strong></div><div><span>服务成员</span><strong>{{selectedOrder.playerName||selectedOrder.preferredPlayerName||'等待接单'}}</strong></div><div><span>游戏区服</span><strong>{{selectedOrder.region}}</strong></div><div><span>下单时间</span><strong>{{time(selectedOrder.createdAt)}}</strong></div><div><span>服务费比例</span><strong>{{selectedOrder.memberCommission?'按成员分别计算':selectedOrder.commissionBps/100+'%'}}</strong></div><div><span>成员净报酬</span><strong>¥{{money(selectedOrder.earnings)}}</strong></div></div><div v-if="selectedOrder.contactPhone" class="drawer-note"><strong>预留联系方式</strong><p>电话：{{selectedOrder.contactPhone}}</p><p v-if="selectedOrder.contactWechat">微信：{{selectedOrder.contactWechat}}</p></div><div v-if="selectedOrder.note" class="drawer-note"><strong>下单用户备注</strong><p>{{selectedOrder.note}}</p></div><div v-if="selectedOrder.refundStatus!=='none'" class="drawer-refund"><strong>售后申请 · {{refundLabel(selectedOrder.refundStatus)}}</strong><p>申请 ¥{{money(selectedOrder.refundAmount||0)}} · {{selectedOrder.refundReason}}</p><p v-if="selectedOrder.refundReviewNote">审核：{{selectedOrder.refundReviewNote}}</p></div><div v-if="orderMembers(selectedOrder).length" class="drawer-note"><strong>协作成员与净报酬分配</strong><div v-for="(m,i) in orderMembers(selectedOrder)" :key="m.playerId" class="allocation-row"><span>{{m.name}} · {{i===0?'负责人':'副手'}}<small v-if="selectedOrder.memberCommission">抽佣 {{(m.commissionBps??selectedOrder.commissionBps)/100}}%</small></span><strong>¥{{money(participantEarnings(selectedOrder,m.playerId))}}</strong><small>{{settlementLabel(selectedOrder)}}</small></div><p>{{selectedOrder.memberCommission?'服务金额先按人数均分，尾差按成员顺序补齐，再按每位成员加入时锁定的比例抽佣。':'旧订单沿用整单扣佣后净报酬均分。'}}用户确认完成后自动结算；待审核售后暂停结算。</p></div><div class="drawer-section-title">订单动态</div><el-timeline><el-timeline-item v-for="(e,i) in selectedOrder.timeline" :key="i" :timestamp="time(e.at)+' · '+e.actor" :color="i===selectedOrder.timeline.length-1?'#8d7adf':'#d6d3e4'"><strong>{{e.label}}</strong><p v-if="e.note" class="timeline-note">{{e.note}}</p></el-timeline-item></el-timeline><div class="drawer-actions"><el-button v-if="canDispatch&&['waiting','accepted'].includes(selectedOrder.status)&&!refundFrozen(selectedOrder)" type="primary" @click="openAssign(selectedOrder)">{{selectedOrder.playerId?'改派成员':'分配成员'}}</el-button><el-button v-if="canDispatch&&selectedOrder.paidAt&&!selectedOrder.settlementId&&['none','rejected'].includes(selectedOrder.refundStatus)&&selectedOrder.status!=='cancelled'" @click="requestRefund(selectedOrder)">发起退款申请</el-button><template v-if="canFinance&&selectedOrder.refundStatus==='pending'"><el-button type="primary" @click="openReview(selectedOrder,true)">同意退款</el-button><el-button @click="openReview(selectedOrder,false)">拒绝退款</el-button></template><el-button v-if="canDispatch&&selectedOrder.status==='unpaid'" @click="cancelOrder(selectedOrder)">取消未支付订单</el-button></div></template></el-drawer>
    <el-drawer v-model="progressDrawer" :title="(progressUser?.name||'用户')+' · 入驻进展'" size="680px" class="onboarding-drawer">
      <p class="dialog-description">每个游戏的组队与护航分别申请入驻、审核和考核。考核通过后仅开通该项服务，其他入驻项目独立处理。</p>
      <section v-for="a in progressUser?.applications||[]" :key="a.id" class="onboarding-card">
        <div class="onboarding-card-heading"><h3>{{a.gameIds.map((id:string)=>gameBy(id)?.name||id).join('、')}} · {{a.serviceType==='escort'?'护航入驻':'组队入驻'}}</h3><span class="status-badge" :class="a.status==='approved'?'completed':a.status==='rejected'?'cancelled':'unpaid'">{{applicationLabels[a.status]}}</span></div>
        <div class="onboarding-flow">提交申请 <el-icon><ArrowRight/></el-icon> 资料审核 <el-icon><ArrowRight/></el-icon> 专项考核</div>
        <dl class="onboarding-details"><div><dt>申请游戏</dt><dd>{{a.gameIds.map((id:string)=>gameBy(id)?.name||id).join('、')}}</dd></div><div><dt>申请时间</dt><dd>{{time(a.createdAt)}}</dd></div><div><dt>经验与说明</dt><dd>{{a.introduction}}</dd></div><div v-if="a.reviewNote"><dt>最新反馈</dt><dd>{{a.reviewNote}}</dd></div><div v-if="a.score!==undefined"><dt>考核成绩</dt><dd>{{a.score}} 分</dd></div><div v-if="a.reviewedAt"><dt>处理时间</dt><dd>{{time(a.reviewedAt)}}</dd></div></dl>
        <div v-if="isAdmin&&['pending','assessment'].includes(a.status)" class="onboarding-actions"><el-button v-if="a.status==='pending'" type="primary" :disabled="busy" @click="openApplication(a,'assessment')">审核资料并安排考核</el-button><el-button v-if="a.status==='assessment'" type="primary" :disabled="busy" @click="openApplication(a,'approved')">录入成绩并通过</el-button><el-button type="danger" plain :disabled="busy" @click="openApplication(a,'rejected')">不通过</el-button></div>
        <p v-else-if="['pending','assessment'].includes(a.status)" class="cell-sub">当前身份仅可查看进展，管理员可处理申请。</p>
      </section>
      <el-empty v-if="!progressUser?.applications.length" description="暂无入驻申请"/>
    </el-drawer>
    <el-dialog v-model="applicationDialog" :title="applicationAction==='assessment'?'资料审核与考核安排':applicationAction==='approved'?'录入专项考核结果':'确认申请不通过'" width="500px">
      <p class="dialog-description">{{selectedApplication?.name}} · {{selectedApplication?serviceLabels[selectedApplication.serviceType]:''}}</p>
      <el-form v-if="applicationAction==='approved'" label-position="top">
        <el-form-item label="考核成绩（60–100 分）" required>
          <el-input-number v-model="assessmentScore" :min="0" :max="100" :precision="0"/>
        </el-form-item>
      </el-form>
      <template #footer><el-button @click="applicationDialog=false">取消</el-button><el-button :type="applicationAction==='rejected'?'danger':'primary'" :loading="busy" @click="reviewApplication">确认提交</el-button></template>
    </el-dialog>
    <el-dialog v-model="assignDialog" :title="selectedOrder?.playerId?'改派服务成员':'为订单分配成员'" width="480px"><div class="dialog-order-summary"><span>{{selectedOrder?.gameName}} · {{selectedOrder?.region}}</span><strong>{{selectedOrder?.id}}</strong></div><el-form label-position="top"><el-form-item label="选择成员"><el-select v-model="assignPlayer" placeholder="选择支持该游戏且有空闲容量的成员" class="full-width"><el-option v-for="p in matchingPlayers" :key="p.id" :label="`${p.name} · ${p.subtitle}${playerBusy(p.id)?'（已有未完成订单）':''}`" :value="p.id" :disabled="playerBusy(p.id)"/></el-select></el-form-item></el-form><template #footer><el-button @click="assignDialog=false">取消</el-button><el-button type="primary" :loading="busy" @click="submitAssign">确认派单</el-button></template></el-dialog>
    <el-dialog v-model="refundDialog" :title="reviewApprove?'审核退款':'拒绝退款申请'" width="470px"><div class="refund-dialog-amount"><span>申请退款金额</span><strong>¥{{money(selectedOrder?.refundAmount||0)}}</strong><p>{{selectedOrder?.refundReason}}</p></div><el-alert v-if="reviewApprove&&httpMode" title="审批通过后由渠道任务处理；渠道未接入时保持处理中，不会显示退款完成。" type="info" :closable="false" show-icon/><template #footer><el-button @click="refundDialog=false">返回</el-button><el-button :type="reviewApprove?'primary':'danger'" :loading="busy" @click="submitReview">{{reviewApprove?(httpMode?'确认审批':'确认模拟退款'):'确认拒绝'}}</el-button></template></el-dialog>
    <el-dialog v-model="playerDialog" title="调整平台抽佣" width="420px"><p class="dialog-description">{{selectedPlayer?.name}} · {{selectedPlayer?.subtitle}}</p><el-form label-position="top"><el-form-item label="平台抽佣比例（%）"><el-input-number v-model="editCommission" :min="0" :max="100" :precision="2"/></el-form-item></el-form><el-alert title="默认20%。成员接单或加入协作时锁定比例；多人服务金额先均分，再按每位成员自己的比例抽佣。已接及历史订单不追溯修改。" :closable="false" type="info"/><template #footer><el-button @click="playerDialog=false">取消</el-button><el-button type="primary" :loading="busy" @click="savePlayer">保存抽佣</el-button></template></el-dialog>
    <el-dialog v-model="roleDialog" title="当前管理账号" width="420px"><p>{{staff.session?.name}} · {{staff.session?roleLabels[staff.session.role]:''}}</p><p class="dialog-description">使用账号密码登录。退出后立即撤销当前会话。</p><template #footer><el-button @click="roleDialog=false">返回</el-button><el-button type="primary" :loading="busy" @click="logout">退出登录</el-button></template></el-dialog>
    <MemberDetailsDialog v-if="isAdmin" :member="memberDetailsFor" @close="memberDetailsFor=null" @expired="clearWorkspace"/>
    <el-drawer v-model="customerDrawer" :title="selectedCustomer?.name+'的订单'" size="600px"><div class="customer-drawer-summary"><div>累计订单<strong>{{selectedCustomer?.count}}</strong></div><div>累计净支付<strong>¥{{money(selectedCustomer?.total||0)}}</strong></div></div><el-table :data="customerOrders"><el-table-column label="订单" min-width="190"><template #default="{row}"><button class="order-id-link" @click="openOrder(row)">{{row.id}}</button><div class="cell-sub">{{row.gameName}} · {{statusLabels[row.status as keyof typeof statusLabels]}}</div></template></el-table-column><el-table-column label="金额" width="110"><template #default="{row}">¥{{money(row.amount)}}</template></el-table-column><el-table-column label="下单时间" min-width="150"><template #default="{row}">{{time(row.createdAt)}}</template></el-table-column></el-table></el-drawer>
  </div>
</template>


<style scoped>
.dashboard-bottom { grid-template-columns: minmax(0, 1fr); }
.member-table :deep(.el-table__row) { cursor: pointer; }
.member-name { min-height: 24px; padding: 0; color: var(--club-purple); text-align: left; font-size: 13px; font-weight: 600; overflow-wrap: anywhere; }
.member-name:hover { text-decoration: underline; }
.member-toolbar { flex-wrap: wrap; }
.member-actions { display: flex; flex-wrap: wrap; column-gap: 10px; row-gap: 4px; }
.member-actions .el-button { min-height: 28px; margin: 0; }
</style>
