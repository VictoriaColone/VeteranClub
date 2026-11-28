# 微信小程序开发与预览

君茂电竞（Junmao Esports）用户端使用 uni-app、Vue 3 和 TypeScript，共用 H5 的页面与业务模型，微信版编译为原生小程序。首页和我的分别显示当前业务身份的内容，确认招募、订单、钱包、实名认证和账号安全使用独立页面。

小程序的新招募、接单和入驻范围暂为**三角洲**，包含招募队员和招募护航。历史订单仍按原有游戏、身份和状态展示。接单入口按有效入驻资格显示。商品目录统一提供平台商品。

备案通过前继续在现有小程序项目编译并预览离线登录页。备案完成并配置好 HTTPS API 后，再切换到阿里云后端和数据库联调。

## 没有 AppID 时预览

在此工作树的根目录运行以下命令。

~~~bash
npm ci
npm run check
VITE_API_MODE=mock WEIXIN_APPID= npm run build:mp-weixin
~~~

在微信开发者工具选择「导入项目」，目录选择 `apps/mobile/dist/build/mp-weixin`。该目录直接包含 `app.json` 和 `project.config.json`。留空的 `WEIXIN_APPID` 会生成 `touristappid`。每次构建刷新同一目录。持续编译用 `npm run dev:mp-weixin`，输出目录为 `apps/mobile/dist/dev/mp-weixin`。

本机 macOS 开发者工具的普通命令行导入可能提示游客 AppID 不存在。用下面的命令可尝试打开临时模拟器窗口。即使自动化连接报告 AppID 错误，仍可在图形窗口操作本地页面。本次已在模拟器中用该方式打开构建目录。

~~~bash
/Applications/wechatwebdevtools.app/Contents/MacOS/cli auto --project "$PWD/apps/mobile/dist/build/mp-weixin" --auto-port 9478 --trust-project
~~~

离线构建启动显示登录服务未连接。登录、注册、退出、角色视图和订单均通过 HTTP 联调包验收。

## 取得物料后配置

复制 apps/mobile/.env.example 到 apps/mobile/.env.local，再填写小程序的公开 WEIXIN_APPID。保留 VITE_API_MODE=mock 可继续以正式 AppID 检查编译和离线登录页。AppID 使用 wx 加 16 位十六进制字母数字，构建时自动写入 project.config.json。AppSecret、支付密钥和证书留在服务端。

开启 HTTP 联调需同时配置以下三项。

| 变量 | 值 |
| --- | --- |
| WEIXIN_APPID | 实际小程序 AppID |
| VITE_API_MODE | http |
| VITE_API_BASE_URL | 后端的绝对 HTTPS 基础地址，例如 https://api.example.com/api |

将后端域名加入微信小程序「request 合法域名」，保持 `urlCheck=true`。小程序 AppID 为 `wxf997d50cf839e66d`。备案前构建继续预览离线登录页。备案及 HTTPS 配置就绪后，HTTP 模式才连接实际后端。

本地构建中的工程名、页面标题和分享文案使用「君茂电竞」。微信公众平台登记的小程序名称由该平台独立管理。继续使用现有 AppID 和微信开发者工具项目。

## 手机号登录联调

- 小程序点击「手机号一键登录」，同意微信授权后发送一次性手机号凭证。服务端向微信取号、校验 AppID，再按同一个手机号登录或建立平台账号。
- H5 通过阿里云运营商授权验证本机号码，授权页面按运营商要求补齐号码中间四位。短信验证是两个客户端的备用入口。
- 微信绑定仍在「我的 → 账号安全」，用于原有微信身份关联和小程序支付沙箱。手机授权和 OpenID 绑定可分别配置。凭据及开关见[服务端配置](SERVER.md#手机号登录配置)。

## 小程序虚拟支付沙箱

微信小程序开发版可测试道具直购、双签名、原生拉起及服务端查单。使用有权限的微信开发账号、虚拟支付 OfferID、沙箱 AppKey 和已发布的沙箱道具，价格与平台商品保持一致。在独立测试库启用，正式构建和 H5 不显示该入口。iOS 的 Apple 支付仅支持现网，沙箱从 Android、鸿蒙或 Windows 微信联调。沙箱不变更订单、钱包或提现记录。[微信虚拟支付说明](https://developers.weixin.qq.com/miniprogram/dev/platform-capabilities/business-capabilities/virtual-payment.html)

现网收款需要先确认实际业务类目和虚拟支付商户资质，并完成发货、退费和资金对账。当前沙箱不替代该环节。

## 验收

- 打开离线包，确认登录页显示服务连接状态。连接 HTTPS 后端后，用微信手机号授权或短信校验登录、会话恢复与退出。
- 使用有入驻资格的测试账号，从「我的」切换老板与打手视图，核对招募类型、游戏范围、公开/定向筛选、订单详情和钱包。
- iOS 和 Android 真机上核对胶囊导航、底部安全区、软键盘、页面滚动与按钮按下态。返回前台时更新订单。
- 构建脚本检查小程序页面及组件引用、AppID、合法域名校验和包大小。支付在对应测试环境单独核验。

工程从锁定的 uni-ui 依赖暂存所需组件。微信和 DCloud 的 AppID 分开，现有预览项目使用 `wxf997d50cf839e66d`。
