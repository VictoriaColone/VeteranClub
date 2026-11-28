<script setup lang="ts">
import {computed,ref,onUnmounted,watch} from 'vue';
import {onLoad,onShow,onHide,onResize} from '@dcloudio/uni-app';
import UniIcons from '@club-ui/uni-icons/uni-icons.vue';
import {api,httpMode,useIdentity} from '../../store';
import {accountHeaderStyle,accountPageStyle,getPlatformLayout,isWeixinMiniProgram} from '../../services/platform';
import {CLUB_NAME,money,type Order,type PaymentAttempt} from '@stellar/core';
const identity=useIdentity(),layout=ref(getPlatformLayout()),order=ref<Order|null>(null);
const pageStyle=computed(()=>accountPageStyle(layout.value)),headerStyle=computed(()=>accountHeaderStyle(layout.value));
const message=ref(isWeixinMiniProgram?'小程序微信支付尚未开通，当前不会扣款。':'正在检查支付状态…');
const enabled=ref(false),busy=ref(false),wechat=ref(false);
let orderId='',active=false,revision=0,timer:ReturnType<typeof setTimeout>|undefined;
function back(){uni.navigateBack({fail:()=>uni.reLaunch({url:'/pages/index/index'})});}
function stop(){active=false;revision++;clearTimeout(timer);}
async function load(){
 // #ifdef H5
 const version=++revision;try{if(httpMode)await identity.restore();if(!identity.session)throw new Error('请先返回首页登录');
 const [value,channels]=await Promise.all([api.order(orderId),api.paymentChannels()]);if(version!==revision||!active)return;order.value=value;enabled.value=httpMode&&channels.some(c=>c.channel==='wechat'&&c.enabled);
 message.value=value.status!=='unpaid'?(value.status==='cancelled'?'订单已关闭':'服务端已确认收款'):!enabled.value?'微信支付尚未开通，当前不会收款。订单超时后自动关闭。':!wechat.value?'请在微信中打开用户端后付款。':'收款方：'+CLUB_NAME+'所属经营主体，付款金额以当前订单为准。';
 }catch(e){if(version===revision)message.value=e instanceof Error?e.message:'支付状态查询失败';}
 // #endif
}
async function pay(){
 // #ifdef H5
 if(busy.value||!order.value||!wechat.value||!enabled.value)return;busy.value=true;const owner=identity.session?.userId;
 try{const authorization=await api.authorizeWechat(orderId);
 if(!authorization.authorized){const url=new URL(authorization.url||'');if(url.origin!=='https://open.weixin.qq.com'||url.pathname!=='/connect/oauth2/authorize')throw new Error('微信授权地址无效');window.location.assign(url.href);return;}
 let attempt=(await api.paymentAttempts(orderId)).find(p=>['creating','pending','unknown'].includes(p.status));
 if(!attempt)attempt=await api.createPayment(orderId,'wechat');
 for(let i=0;i<20&&active&&owner===identity.session?.userId&&attempt.status==='creating';i++){message.value='正在准备微信支付…';await new Promise(resolve=>setTimeout(resolve,1000));attempt=await api.payment(attempt.id);}
 if(!active||owner!==identity.session?.userId)return;
 if(attempt.status==='paid'){await load();return;}if(attempt.status!=='pending'||!attempt.clientParams)throw new Error('支付结果仍在确认，请稍后查询，勿重复付款');
 await invoke(attempt);message.value='正在等待服务端确认支付结果…';await load();
 }catch(e){if(owner===identity.session?.userId)message.value=e instanceof Error?e.message:'微信支付暂不可用';}finally{busy.value=false;}
 // #endif
}
async function invoke(attempt:PaymentAttempt){
 // #ifdef H5
 const bridge=(window as any).WeixinJSBridge;if(!bridge?.invoke)throw new Error('微信支付环境尚未就绪，请稍后重试');
 const p=attempt.clientParams!;if(p.signType!=='RSA'||typeof p.package!=='string'||!p.package.startsWith('prepay_id='))throw new Error('支付参数无效');
 await new Promise<void>((resolve,reject)=>{const timeout=setTimeout(()=>reject(new Error('支付结果未确认，请查询订单状态')),120000);bridge.invoke('getBrandWCPayRequest',p,(result:{err_msg?:string})=>{clearTimeout(timeout);result.err_msg==='get_brand_wcpay_request:ok'?resolve():reject(new Error(result.err_msg==='get_brand_wcpay_request:cancel'?'已取消支付，可稍后继续':'支付结果未确认，请查询订单状态'));});});
 // #endif
}
function schedule(){clearTimeout(timer);if(active)timer=setTimeout(async()=>{if(!busy.value)await load();schedule();},5000);}
onLoad(options=>{orderId=options?.orderId||'';});
onShow(()=>{
 layout.value=getPlatformLayout();
 // #ifdef H5
 active=true;
 wechat.value=/MicroMessenger/i.test(navigator.userAgent);
 void load();schedule();
 // #endif
});
onResize(()=>{layout.value=getPlatformLayout();});
onHide(stop);onUnmounted(stop);watch(()=>identity.session?.userId,()=>{order.value=null;});
</script>
<template>
  <view class="account-subpage" :style="pageStyle">
    <view class="account-subpage-nav" :style="headerStyle">
      <button hover-class="club-pressed" class="account-subpage-back" aria-label="返回订单" @tap="back">
        <UniIcons type="arrow-left" :size="22" color="#e9ebf1"/>
      </button>
      <view class="account-subpage-title">订单支付</view>
    </view>
    <scroll-view scroll-y class="account-subpage-scroll" :show-scrollbar="false">
      <view class="account-subpage-body">
        <view class="account-subpage-group payment-summary">
          <view v-if="order&&!isWeixinMiniProgram" class="payment-amount">
            <text class="account-subpage-note">{{order.gameName}} · 订单金额</text>
            <view class="payment-total">¥{{money(order.amount)}}</view>
          </view>
          <view class="account-subpage-feedback" role="status">{{message}}</view>
        </view>
        <view class="account-subpage-action payment-actions" v-if="!isWeixinMiniProgram">
          <button hover-class="club-pressed" v-if="order?.status==='unpaid'" class="primary full" :disabled="busy||!enabled||!wechat" @tap="pay">{{busy?'请稍候…':'微信支付'}}</button>
          <button hover-class="club-pressed" class="secondary full" :disabled="busy" @tap="load">查询支付结果</button>
        </view>
      </view>
    </scroll-view>
  </view>
</template>
<style lang="scss">@import '../../styles/mobile.scss';</style>
<style scoped lang="scss">
@use "../../styles/account-layout";

.payment-amount { padding: 24px 16px 0; text-align: center; }
.payment-total { margin-top: 6px; color: var(--club-primary); font-size: 36px; font-weight: 700; }
.payment-actions { display: flex; flex-direction: column; gap: 10px; }
.payment-actions .full { margin-top: 0; }
</style>
