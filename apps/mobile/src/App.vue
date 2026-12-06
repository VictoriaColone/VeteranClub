<script lang="ts">
import { defineComponent } from 'vue';
// #ifdef MP-WEIXIN
import { httpMode, useIdentity } from './store';
// #endif

export default defineComponent({
  // #ifdef MP-WEIXIN
  onShow() {
    if (httpMode) useIdentity().refreshWechatRefundSession();
  },
  // #endif
});
</script>
<style src="../../../shared/theme.css"></style>
<style lang="scss">
@use "./styles/press-feedback";
</style>
<style>
page{height:100%;overflow:hidden;background:#101218;color:#f5f5f7;font-family:Inter,-apple-system,BlinkMacSystemFont,"PingFang SC","Microsoft YaHei",sans-serif;font-size:14px}button{margin:0;font:inherit;line-height:1.4;border:0;border-radius:0;padding:0;background:transparent;color:inherit}button:after{border:0}input,textarea{font:inherit}button[disabled]{opacity:.45}view,text,button,input,textarea,scroll-view{box-sizing:border-box}.field-placeholder{color:#768196}
/* #ifdef H5 */
html,body,#app,uni-app,uni-page,uni-page-wrapper,uni-page-body{height:100%;min-height:0;overflow:hidden;overscroll-behavior:none}*{box-sizing:border-box}::-webkit-scrollbar{width:4px;height:3px}::-webkit-scrollbar-thumb{background:#3b3e48;border-radius:4px}a{color:inherit;text-decoration:none}
/* #endif */
</style>
