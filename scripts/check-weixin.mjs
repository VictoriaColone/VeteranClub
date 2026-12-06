import assert from 'node:assert/strict';
import {readFileSync,readdirSync,statSync,existsSync} from 'node:fs';
import path from 'node:path';
const root=path.resolve('apps/mobile/dist/build/mp-weixin');
function files(dir){return readdirSync(dir).flatMap(name=>{const p=path.join(dir,name);return statSync(p).isDirectory()?files(p):[p];});}
const all=files(root);
const project=JSON.parse(readFileSync(path.join(root,'project.config.json'),'utf8'));
const app=JSON.parse(readFileSync(path.join(root,'app.json'),'utf8'));
assert.equal(project.compileType,'miniprogram');
assert.match(project.appid,/^(wx[0-9a-f]{16}|touristappid)$/);
assert.equal(project.setting.urlCheck,true,'保留合法域名校验');
const entry = 'pages/index/index';
const accountPages = ['orders','profile','wallet','identity','security','wechat-pay','coin-recharge','wallet-withdrawals','wallet-entries'];
assert.equal(app.pages[0],entry,'首页需为默认启动页');
assert.ok(!app.pages.includes('pages/account/products'),'小程序不应注册个人商品页面');
for(const page of [entry,'pages/catalog/escort','pages/flow/index',...accountPages.map(name=>`pages/account/${name}`)]){
  assert.ok(app.pages.includes(page),`缺少原生页面：${page}`);
  for(const ext of ['.js','.json','.wxml']){
    assert.ok(existsSync(path.join(root,page+ext)),`缺少页面文件：${page+ext}`);
  }
}
for(const wxml of all.filter(file=>file.endsWith('.wxml'))){
  assert.doesNotMatch(readFileSync(wxml,'utf8'),/<web-view(?:\s|>)/,'小程序页面应为原生构建');
}
for(const json of all.filter(p=>p.endsWith('.json'))){
  const config=JSON.parse(readFileSync(json,'utf8'));
  for(const reference of Object.values(config.usingComponents||{})){
    const target=path.resolve(reference.startsWith('/')?root:path.dirname(json),reference.replace(/^\//,''));
    assert.ok(target.startsWith(root+path.sep),'组件不可引用构建目录以外文件');
    for(const ext of ['.js','.json','.wxml'])assert.ok(existsSync(target+ext),`缺少组件文件: ${target+ext}`);
    const component=JSON.parse(readFileSync(target+'.json','utf8'));
    assert.equal(component.component,true,`组件引用必须指向原生组件，不能引用页面：${target}`);
  }
}
const js=all.filter(p=>p.endsWith('.js')).map(p=>readFileSync(p,'utf8')).join('\n');
if(process.argv.includes('--check-api')){
  const apiBase=process.env.VITE_API_BASE_URL;
  assert.equal(process.env.VITE_API_MODE,'http','公网预览须使用 HTTP 模式');
  assert.notEqual(project.appid,'touristappid','公网预览须使用项目 AppID');
  const transport=readFileSync(path.join(root,'services/transport.js'),'utf8');
  assert.ok(apiBase?.startsWith('https://')&&transport.includes(JSON.stringify(apiBase)),'产物未接入指定的公网 API');
  console.log('小程序公网 API 地址校验通过。');
}
assert.ok(!/new (?:URL|Intl\.DateTimeFormat)\(/.test(js),'模拟服务不能依赖浏览器 URL / Intl');
assert.ok(!/\.\.\/\.\.\/node-modules/.test(js),'不允许残留工作区外部组件路径');
const paymentPage=readFileSync(path.join(root,'pages/account/wechat-pay.js'),'utf8');
assert.doesNotMatch(paymentPage,/WeixinJSBridge|\/connect\/oauth2\/authorize/,'小程序不得包含公众号 H5 收银台');
assert.ok(all.some(file=>file.endsWith('.wxss')&&readFileSync(file,'utf8').includes('.is-weixin')),'缺少微信小程序布局适配');
const appStyle=readFileSync(path.join(root,'app.wxss'),'utf8');
assert.ok(!appStyle.includes(':root'),'小程序样式不应包含浏览器根选择器');
assert.ok(appStyle.includes('--club-primary'),'缺少共享主题');
const bytes=all.reduce((n,p)=>n+statSync(p).size,0);
assert.ok(bytes<2*1024*1024,'主包大于 2 MiB，需要分包');
console.log(`WeChat build checked: ${all.length} files, ${(bytes/1024).toFixed(0)} KiB, ${project.appid==='touristappid'?'游客模拟项目':'已配置 AppID'}。`);
console.log('编译产物校验通过；开发者工具、真机、微信登录及支付尚需独立验收。');
