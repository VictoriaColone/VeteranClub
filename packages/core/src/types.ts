import {clubTime,formatCompactMoney} from './runtime';
export interface Product { id:string; userId:string|null; playerId:string|null; sellerType?:'club'|'member'; sellerName:string; gameId:string; serviceType:ServiceType; title:string; description:string; price:number; task:string; active:boolean; createdAt:number }
export type ProductCreate = Pick<Product,'gameId'|'serviceType'|'title'|'price'> & Partial<Pick<Product,'description'|'task'>> & {requestId?:string};
export type ProductUpdate = Partial<Pick<Product,'title'|'description'|'price'|'task'|'active'>>;
export const isClubProduct=(product:Product)=>product.sellerType==='club';
export type ServiceType = 'escort' | 'hourly';
export const serviceLabels: Record<ServiceType,string> = {escort:'护航订单',hourly:'组队订单'};
export interface Application { id:string; userId:string; playerId:string; name:string; serviceType:ServiceType; gameIds:string[]; introduction:string; status:'pending'|'assessment'|'approved'|'rejected'; createdAt:number; score?:number; reviewNote?:string; reviewedAt?:number }
export interface TeamMember { playerId:string; name:string; settlementId?:string; commissionBps?:number|null }
export type Role = 'user' | 'boss' | 'player' | 'admin' | 'customer_service' | 'finance';
export type OrderStatus = 'unpaid' | 'waiting' | 'accepted' | 'serving' | 'confirming' | 'completed' | 'cancelled';
export type RefundStatus = 'none' | 'pending' | 'processing' | 'refunded' | 'rejected';
export interface Session { token: string; role: Role; userId: string; name: string; playerId?: string; expiresAt?:number }
export interface WechatLoginStatus { miniProgram: boolean; h5: boolean }
export interface WechatCustomerService { name: string; miniUrlLink?: string; qrCodeAvailable: boolean }
export interface UserIdentity { userId:string; status:'missing'|'self_declared'; adult:boolean; onboarded:boolean; maskedName:string; maskedIdNumber:string; submittedAt:number|null; consentVersion:string; verification:'not_verified'; canOrder:boolean }
export interface UserIdentityInput { name:string; idNumber:string; consent:boolean; consentVersion:string; expectedUserId?:string }
export interface PaymentAttempt { id:string; orderId:string; channel:string; amount:number; currency:string; status:string; clientParams?:Record<string,unknown>; virtualRefundCoins?:number; virtualAction?:'debit_pending'|'debit_review' }
export interface WechatSandboxPayment { attemptId:string; mode:'short_series_goods'; signData:string; paySig:string; signature:string }
export interface WechatSandboxPaymentStatus { attemptId:string; status:'pending'|'paid'|'closed'|'refunded' }
export interface Game { id: string; name: string; short: string; color: string; tagline: string; regions: string[] }
export interface Player { id: string; userId: string; name: string; subtitle: string; gameIds: string[]; tags: string[]; rating: number; completed: number; price: number; commissionBps?:number; color: string; avatar: string; available: boolean; busy?:boolean; approved: boolean; qualifications: ServiceType[]; qualificationGames?: Partial<Record<ServiceType,string[]>>; bio: string }
export interface AccountProfile { userId: string; nickname: string; avatar: string; defaultWechat?: string; escort: { avatar: string; bio: string } | null }
export interface AccountProfileInput { expectedUserId: string; nickname?: string; avatar?: string; defaultWechat?: string; escort?: { avatar?: string; bio?: string } }
export type EscortProfile = Pick<Player,'id'|'name'|'gameIds'|'qualifications'|'qualificationGames'|'available'|'bio'> & { busy: boolean; avatarUrl: string };
export interface ClubUser { id:string; name:string; playerId?:string }
export interface AdminMemberDetails {
  id:string;
  phone:string|null;
  bank:Pick<WalletBank,'bankName'|'lastFour'|'verification'>|null;
  /** 用户设置的默认微信号（兼容 2026-12-07 前绑定时填写的历史微信号）。 */
  contactWechat:string|null;
  wechatBound?:boolean;
  wechatNickname?:string|null;
  isPlayer?:boolean;
  wechatPayeeQr?:string|null;
  wechatPayeeQrUpdatedAt?:number|null;
}
/** 小程序绑定微信时通过微信头像昵称组件选择的展示信息，同步设为平台头像和昵称。 */
export interface WechatProfile { nickname?:string|null; avatar?:string }
export interface WechatProfileInput { nickname?:string; avatar?:string }
export interface TimelineEvent { at: number; label: string; actor: string; note?: string }
export interface Order { productId?:string; productTitle?:string; serviceType:ServiceType; task:string; team:TeamMember[]; startedAt?:number; autoConfirmAt?:number; demoElapsedMs?:number; taskCompleted?:boolean; id: string; bossId: string; bossName: string; gameId: string; gameName: string; region: string; playerId?: string; playerName?: string; preferredPlayerId?: string; preferredPlayerName?: string; unitPrice: number; quantity: number; copies?:number; amount: number; commissionBps: number; memberCommission?:boolean; estimatedCommissionBps?:number; earnings: number; status: OrderStatus; refundStatus: RefundStatus; refundReason?: string; refundAmount?: number; refundReviewNote?: string; note: string; contactPhone?:string; contactWechat?:string; createdAt: number; paidAt?: number; finishedAt?: number; paymentId?: string; settlementId?: string; settlementStatus?:'credited'|'paid'; timeline: TimelineEvent[] }
export interface Settlement { id: string; playerId: string; playerName: string; orderIds: string[]; amount: number; status: 'pending' | 'credited' | 'paid'; fundMode?:'real'|'simulation'|'virtual_pending'; createdAt: number; paidAt?: number }
export interface Audit { id: string; at: number; actor: string; action: string; target: string; detail: string }
export interface ClubSettings { name: string; commissionBps: number; unpaidTimeoutMinutes: number; announcement: string; icpBeian?: string }
export interface Database { schema: number; products?:Product[]; catalogRevision?:number; demoIdentityAdults?:Record<string,boolean>; demoClosedAccounts?:string[]; profileAvatars?:Record<string,{user?:string;escort?:string}>; defaultWechats?:Record<string,string>; payeeQrs?:Record<string,{qrCode:string;updatedAt:number}>; applications:Application[]; revision: number; games: Game[]; players: Player[]; orders: Order[]; settlements: Settlement[]; audit: Audit[]; settings: ClubSettings; sessions: Session[]; sequence: number }
export interface OrderFilters { status?: string; gameId?: string; query?: string; scope?: 'mine' | 'hall' | 'all'; serviceType?:ServiceType; refund?: string }
export interface OrderInput { productId?:string; serviceType?:ServiceType; task?:string; taskPrice?:number; gameId: string; region: string; playerId?: string; quantity: number; copies?:number; contactPhone:string; contactWechat?:string; note?: string }
export interface Dashboard { todayRevenue: number; todayOrders: number; liveOrders: number; refundPending: number; onlinePlayers: number; totalPlayers: number; availablePlayers: number; unassigned: number; pendingPayout: number; revenueTrend: {label: string; revenue: number; orders: number}[]; gameDistribution: {name: string; orders: number; color: string}[]; recentOrders: Order[]; activity: Audit[] }
export interface Wallet { total: number; pending: number; settled: number; available: number; orders: Order[]; settlements: Settlement[] }
export type WithdrawalChannel='bank'|'wechat_qr';
export type WithdrawalStatus='pending'|'approved'|'processing'|'paid'|'rejected'|'cancelled'|'failed';
export interface Withdrawal {id:string;playerId:string;playerName:string;channel?:WithdrawalChannel;amount:number;status:WithdrawalStatus;bankName:string;lastFour:string;maskedHolder:string;reviewNote?:string;paymentReference?:string;paymentNote?:string;createdAt:number;updatedAt:number;paidAt?:number}
export interface WithdrawalPayeeDetails {channel?:WithdrawalChannel;holder?:string;bankName?:string;bankNumber?:string;playerName?:string;qrCode?:string;amount:number}
export const withdrawalLabels:Record<WithdrawalStatus,string>={pending:'待审核',approved:'待付款',processing:'付款处理中',paid:'已付款',rejected:'未通过',cancelled:'已撤销',failed:'确认未付款'};
export interface WalletBank {bankName:string;lastFour:string;maskedHolder:string;updatedAt:number;verification:'manual_required'|'verified'}
export interface WalletBankInput {holder:string;bankName:string;bankNumber:string;password:string;consent:boolean}
export interface MemberWallet {total:number;balance?:number;pending:number;available:number;frozen:number;settled:number;simulation:number;virtualPending?:number;virtualHolding?:number;virtualHoldDays?:number;holdHours:number;wechatQrConfigured?:boolean;bank?:WalletBank;withdrawals:Withdrawal[];entries:{id:string;fundMode:'real'|'simulation'|'virtual_pending';kind:string;referenceId:string;amount:number;createdAt:number}[]}
export interface WalletFunds { balance:number; withdrawing:number; withdrawn:number }
export interface WalletMemberFunds extends WalletFunds { playerId:string; name:string }
export interface AdminWalletOverview {
  platform:{ orderNet:number; memberCost:number; profit:number };
  members:WalletFunds & { items:WalletMemberFunds[]; totalCount:number; page:number; pageSize:number };
}
export interface VirtualSettlementReceipt {id:string;reference:string;amount:number;allocated:number;remaining:number;settledAt:number;recordedAt:number}
export interface VirtualSettlementOrder {orderId:string;orderAmount:number;memberAmount:number;memberCount:number;finishedAt:number;withdrawableAt:number}
export interface VirtualSettlementOverview {receipts:VirtualSettlementReceipt[];pendingOrders:VirtualSettlementOrder[];holdHours?:number;virtualHoldDays?:number}
export interface WechatWalletRecharge {
  id:string;
  coins:number;
  status:'pending'|'paid'|'closed'|'review'|'refunded';
  createdAt:number;
  clientParams?:{mode:'short_series_coin';signData:string;paySig:string;signature:string};
}
export interface StorageAdapter { getItem(key: string): string | null; setItem(key: string, value: string): void }
export interface ApiResponse<T> { code: number; message: string; data: T; requestId: string }
export type Transport = <T>(method: string, path: string, body?: unknown, token?: string, idempotencyKey?:string) => Promise<T>;
export const statusLabels: Record<OrderStatus, string> = {unpaid:'待付款',waiting:'待接单',accepted:'待开始',serving:'服务中',confirming:'待确认',completed:'已完成',cancelled:'已取消'};
export const roleLabels: Record<Role,string> = {user:'用户',boss:'用户',player:'用户',admin:'管理员',customer_service:'客服',finance:'财务'};
export const money = (cents: number) => (cents / 100).toFixed(2);
export const compactMoney = formatCompactMoney;
export const time = clubTime;
export const isStaff = (role: Role) => ['admin','customer_service','finance'].includes(role);

export const orderMembers=(o:Order):TeamMember[]=>o.team?.length?o.team:(o.playerId?[{playerId:o.playerId,name:o.playerName||''}]:[]);
export const orderRevenue=(o:Order)=>Math.max(0,o.amount-(o.refundStatus==='refunded'?(o.refundAmount||0):0));
export const participantEarnings=(o:Order,playerId?:string)=>{
  const team=orderMembers(o),index=team.findIndex(m=>m.playerId===playerId);if(index<0)return 0;
  if(!o.memberCommission)return Math.floor(o.earnings/team.length)+(index<o.earnings%team.length?1:0);
  const revenue=orderRevenue(o),gross=Math.floor(revenue/team.length)+(index<revenue%team.length?1:0);
  return Math.floor(gross*(10000-(team[index].commissionBps??o.commissionBps))/10000);
};
export const totalMemberEarnings=(o:Order)=>orderMembers(o).length?orderMembers(o).reduce((sum,member)=>sum+participantEarnings(o,member.playerId),0):Math.floor(orderRevenue(o)*(10000-o.commissionBps)/10000);
export const MAX_ORDER_COPIES=99;
export const validContactPhone=(value:unknown):value is string=>typeof value==='string'&&/^\+?[0-9][0-9 -]{5,23}$/.test(value.trim())&&value.replace(/\D/g,'').length>=7&&value.replace(/\D/g,'').length<=15;
export const orderCopies=(o:Pick<Order,'copies'>)=>o.copies??1;
export const totalOrderHours=(o:Pick<Order,'quantity'|'copies'>)=>o.quantity*orderCopies(o);
export const orderUnits=(o:Order)=>o.serviceType==='escort'?`${o.task} ×${orderCopies(o)}`:`${totalOrderHours(o)}小时`;
export const orderSummary=(o:Order)=>orderUnits(o);

export const qualifiedGames=(p:Pick<Player,'qualifications'|'qualificationGames'>,type:ServiceType):string[]=>p.qualifications.includes(type)?(p.qualificationGames?.[type]??[]):[];
export const canServe=(p:Player,type:ServiceType,gameId:string)=>p.approved&&qualifiedGames(p,type).includes(gameId);
