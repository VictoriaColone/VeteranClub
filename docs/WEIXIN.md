# 微信小程序开发与预览

君茂竞技（Junmao Esports）用户端使用 uni-app、Vue 3 和 TypeScript，共用 H5 的页面与业务模型，微信版编译为原生小程序。首页和我的分别显示当前业务身份的内容，确认招募、订单、钱包、实名认证和账号安全使用独立页面。

小程序与 H5 使用同一份云端目录。首页可切换招募队员或招募护航，并按三角洲、无畏契约、英雄联盟筛选在售商品和可选成员。成员列表支持横滑、查看详情及指定招募。进入确认招募前核对实名登记和年满 18 周岁。接单大厅和入驻按对应游戏与服务资格展示，首页与接单大厅支持下拉刷新。

已备案公网后端的联调地址为 `https://www.veteranclub.icu/api`。HTTP 模式在原小程序项目中预览，使用原 AppID。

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

在 `apps/mobile/.env.local` 配置小程序的公开 `WEIXIN_APPID`。AppID 使用 wx 加 16 位十六进制字符，构建时自动写入 `project.config.json`。AppSecret、支付密钥和证书留在服务端。

开启 HTTP 联调需同时配置以下三项。

| 变量 | 值 |
| --- | --- |
| WEIXIN_APPID | 实际小程序 AppID |
| VITE_API_MODE | http |
| VITE_API_BASE_URL | `https://www.veteranclub.icu/api` |

将 `https://www.veteranclub.icu` 加入微信小程序「request 合法域名」，保持 `urlCheck=true`。小程序 AppID 为 `wxf997d50cf839e66d`。在仓库根目录构建并打开同一个项目：

~~~bash
VITE_API_MODE=http VITE_API_BASE_URL=https://www.veteranclub.icu/api npm run build:mp-weixin
/Applications/wechatwebdevtools.app/Contents/MacOS/cli open --project "$PWD/apps/mobile/dist/build/mp-weixin"
~~~

本地构建中的工程名、页面标题和分享文案使用「君茂竞技」。微信公众平台登记的小程序名称由该平台独立管理。继续使用现有 AppID 和微信开发者工具项目。

## 手机号登录联调

- 公网小程序可用短信验证码登录，首次验证后自动创建账号。已设置密码的账号也可以使用密码，两端使用同一个手机号账号。
- 微信原生手机号授权可独立配置。启用后，小程序发送一次性手机号凭证，由服务端向微信取号。当前生产渠道关闭。
- H5 通过阿里云运营商授权验证本机号码，授权页面按运营商要求补齐号码中间四位。短信验证是两个客户端的备用入口。
- 微信登录与「我的 → 账号安全」内的微信绑定由小程序专用开关控制，当前生产渠道关闭。凭据及开关见[服务端配置](SERVER.md#手机号登录配置)。

## 小程序虚拟支付沙箱

微信小程序开发版可测试道具直购、双签名、原生拉起及服务端查单。使用有权限的微信开发账号、虚拟支付 OfferID、沙箱 AppKey 和已发布的沙箱道具，价格与平台商品保持一致。在独立测试库启用，正式构建和 H5 不显示该入口。iOS 的 Apple 支付仅支持现网，沙箱从 Android、鸿蒙或 Windows 微信联调。沙箱不变更订单、钱包或提现记录。[微信虚拟支付说明](https://developers.weixin.qq.com/miniprogram/dev/platform-capabilities/business-capabilities/virtual-payment.html)

## 小程序正式虚拟支付

微信将电竞陪玩列入小程序虚拟支付场景。经营方已确认商户完成签约并开通「1 金币＝1 元」，现网物料的 AppID 已核对。服务端配置现网 OfferID 和 AppKey，启用原小程序 AppID 的微信登录及后台任务。推送地址为 `https://www.veteranclub.icu/api/v1/payments/wechat-virtual/push`，使用 JSON、安全模式及平台的 Token、EncodingAESKey。凭据通过受保护的文件挂载，配置项见[服务端环境变量示例](../server/.env.example)。[微信虚拟支付运营指南](https://developers.weixin.qq.com/community/minihome/doc/00002cf077cd4810fee42f4b865c01)

当前生产金币支付关闭。真机验收覆盖金币余额充足、差额充值、充值后中断再恢复、重复推送、扣币及退币。账号从收银台完成微信绑定后可继续原订单。Android、鸿蒙和 Windows 的现金充值走微信侧，iOS 充值受 Apple 支付开通条件约束。小程序订单退款退回金币，iOS 现金充值的退款由付款用户在 App Store 申请。[微信虚拟支付技术文档](https://developers.weixin.qq.com/miniprogram/dev/platform-capabilities/business-capabilities/virtual-payment.html)

暂停新交易时使用 `WECHAT_VIRTUAL_CHECKOUT_ENABLED=false`，保持 `WECHAT_VIRTUAL_ENABLED=true` 以继续处理已经受理的订单和退款。

## 验收

- 打开离线包，确认登录页显示服务连接状态。连接 HTTPS 后端后，用微信手机号授权或短信校验登录、会话恢复与退出。
- 使用有入驻资格的测试账号，从「我的」切换「用户」和「护航」，核对招募类型、游戏范围、公开及定向筛选、订单详情和钱包。检查「编辑资料」里头像、昵称及有资格成员的独立护航头像和简介。
- iOS 和 Android 真机上核对胶囊导航、底部安全区、软键盘、页面滚动与按钮按下态。返回前台时更新订单。
- 构建脚本检查小程序页面及组件引用、AppID、合法域名校验和包大小。支付在对应测试环境单独核验。

工程从锁定的 uni-ui 依赖暂存所需组件。微信和 DCloud 的 AppID 分开，现有预览项目使用 `wxf997d50cf839e66d`。
