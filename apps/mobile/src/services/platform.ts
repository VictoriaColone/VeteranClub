import {miniProgramLayout} from './layout';
export let isWeixinMiniProgram=false;
// #ifdef MP-WEIXIN
isWeixinMiniProgram=true;
// #endif
export const deviceDataLabel=isWeixinMiniProgram?'当前小程序':'当前浏览器';
export function getPlatformLayout(){
  if(!isWeixinMiniProgram)return null;
  const info=typeof uni.getWindowInfo==='function'?uni.getWindowInfo():uni.getSystemInfoSync();
  let menu;
  try{menu=uni.getMenuButtonBoundingClientRect();}catch{/* Devtools can omit capsule metrics. */}
  return miniProgramLayout(info,menu);
}

type PlatformLayout=ReturnType<typeof getPlatformLayout>;
export function accountPageStyle(layout:PlatformLayout){
  return layout?{height:layout.windowHeight+'px','--club-safe-bottom':layout.safeBottom+'px'}:{};
}
export function accountHeaderStyle(layout:PlatformLayout){
  return layout?{height:layout.navHeight+'px',paddingTop:layout.topPadding+'px',paddingRight:layout.rightPadding+'px'}:{};
}
