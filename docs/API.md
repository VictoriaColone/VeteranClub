# API 契约：Mock 与真实服务

当前 **1.0.1 未正式发布**的接口维护基线见[后端手册](maintenance/BACKEND.md)，页面入口见[前端手册](maintenance/FRONTEND.md)。本文下方保留较多 Mock 和历史接入说明，不能将其中的旧 UI 或模拟路由当作当前真实服务能力。

真实服务已实现，见 [服务端说明](SERVER.md) 与 [OpenAPI 3.1](../server/openapi.json)。下文原有表格主要描述独立 Mock；普通服务包禁用 mock-login、模拟支付、demo-elapse、demo/reset，使用短信登录及员工账号密码，当前不需要TOTP。独立验收包额外提供受限模拟接口。真实退款增加 `processing`，真实自动结算使用 `credited`（已记账、待转账），不把未接入支付视为付款成功。

客户端：`packages/core/src/api.ts`。默认由 `createMockTransport` 处理异步方法调用，**浏览器 Network 面板不会出现这些 HTTP 请求**。切换 HTTP Transport 后才请求真实后端。

通用响应：

```json
{"code":0,"message":"ok","data":{},"requestId":"req-example"}
```

错误由 Mock 抛出 `ApiError(code, message)`，HTTP 后端应返回相应 HTTP 状态和同结构错误体。约定 400 为业务校验，401 为未登录，403 为无权限，404 为不存在。当前模拟 HTTP 登录会话通过 `Authorization: Bearer <token>` 传递；生产 H5 也可改为 HttpOnly Cookie 并配置 CSRF 防护。

所有金额为整数「分」，所有时间为 Unix 毫秒，前端按 Asia/Shanghai 格式化。

| 方法 | 路径 | 参数 / 用途 | 允许身份 |
|---|---|---|---|
| POST | `/v1/auth/mock-login` | `{role,accountId?}`；用户统一传 `user`，旧身份别名仅兼容历史数据与测试 | 公开演示入口 |
| POST | `/v1/auth/logout` | 撤销当前会话 | 已登录 |
| GET | `/v1/auth/wechat/channels` | 返回 `{miniProgram,h5}` 开关 | 公开 |
| GET | `/v1/auth/wechat/bindings` | 返回本人在当前 AppID 下的绑定状态 | 用户 |
| POST | `/v1/auth/wechat/mini-program` | `{code}` 交换已绑定用户的 Bearer 会话 | 原生小程序 |
| POST | `/v1/auth/wechat/mini-program/bind` | `{code,smsCode}` 绑定当前用户 | 小程序 Bearer |
| POST | `/v1/auth/wechat/h5/authorize` | 返回服务号 OAuth 地址 | 同源微信内 H5 |
| POST | `/v1/auth/wechat/h5/bind` | `{smsCode}` 开始绑定并返回 OAuth 地址 | 同源用户 Cookie 和 CSRF |
| GET | `/v1/auth/wechat/h5/callback` | 校验单次 state 和浏览器 Cookie，回跳用户站点 | 微信 OAuth |
| GET | `/v1/club` | 俱乐部公开信息与固定规则：20% 服务费、待支付 10 分钟关闭 | 已登录 |
| GET | `/v1/catalog/games` | 游戏和区服列表 | 已登录 |
| GET | `/v1/players?gameId=` | 用户能看到认证成员与自己的档案 | 已登录 |
| GET | `/v1/products` | 平台在售目录，兼容 `scope=public` | 已登录 |
| POST | `/v1/orders/grab` | `{serviceType,gameId?}`，接取最早可接公共单 | 对应资格用户 |
| POST | `/v1/orders` | `{productId,serviceType,gameId,region,quantity,note?}`（旧参数兼容，不允许改价） | 所有用户（无需考核） |
| GET | `/v1/orders` | `scope,status,serviceType,gameId,query,refund` | 服务端自动限制数据归属 |
| GET | `/v1/orders/:id` | 订单、金额、服务动态 | 下单用户／全部协作成员／员工 |
| POST | `/v1/orders/:id/pay` | 模拟支付；重复调用幂等，商品订单付款前重新核验商品及发布者资格 | 订单下单用户 |
| POST | `/v1/orders/:id/accept` | 认领订单与占用接单容量 | 匹配成员 |
| POST | `/v1/orders/:id/assign` | `{playerId,reason?}` | 客服／管理员 |
| POST | `/v1/orders/:id/start` | 开始服务 | 接单负责人 |
| POST | `/v1/orders/:id/finish` | `{note,taskCompleted?}`；护航任务需验收，时长单需计时达标 | 接单负责人 |
| POST | `/v1/orders/:id/confirm` | 下单用户确认完成 | 订单下单用户 |
| POST | `/v1/orders/:id/cancel` | 取消未支付订单 | 订单下单用户／客服／管理员 |
| POST | `/v1/orders/:id/refund` | `{amount,reason?}`，原因选填，空白时进入售后审核 | 订单下单用户／客服／管理员 |
| POST | `/v1/orders/:id/review-refund` | `{approve,note}` | 财务／管理员 |
| POST | `/v1/player/availability` | 旧用户写入口已禁用，返回403；状态由平台管理 | 无用户写权限 |
| GET | `/v1/player/wallet` | 报酬明细及批次记录 | 当前成员 |
| GET | `/v1/admin/users` | 全部注册用户（含未下单用户），按 userId 关联订单与入驻申请 | 员工 |
| PATCH | `/v1/admin/players/:id` | `{price?,available?,approved:false?}`；资格授予必须通过考核接口 | 管理员 |
| GET | `/v1/applications` | 用户看本人、员工看申请列表 | 已登录 |
| POST | `/v1/applications` | `{serviceType,gameIds,introduction}` | 用户 |
| POST | `/v1/admin/applications/:id/review` | `{status,score?,note}`，pending → assessment → approved/rejected | 管理员 |
| POST | `/v1/orders/:id/add-assistant` | `{playerId}`；限已接取、未开始的护航单 | 负责人 |
| POST | `/v1/orders/:id/remove-assistant` | `{playerId}`；不能移除负责人 | 负责人 |
| POST | `/v1/orders/:id/demo-elapse` | **仅演示**：模拟走满约定时长；真实接口应移除 | 负责人 |
| GET | `/v1/admin/dashboard` | 指标、趋势、分布、动态 | 员工 |
| GET | `/v1/admin/settlements` | 自动结算记录，只读查询 | 财务／管理员 |
| GET | `/v1/admin/audit` | 最近 300 条模拟审计 | 管理员 |
| POST | `/v1/demo/reset` | 恢复样例，仅演示 | 管理员 |

## 用户端手机号入口

| 方法 | 路径 | 用途 |
|---|---|---|
| GET | `/v1/auth/phone/channels` | 查询各端可用的手机号验证方式 |
| POST | `/v1/auth/phone/wechat-mini` | 用微信一次性手机号凭证 `code` 兑换小程序会话 |
| POST | `/v1/auth/phone/h5/token` | 为站点发放阿里云 SDK 鉴权凭证 |
| POST | `/v1/auth/phone/h5/login` | 用运营商一次性 `spToken` 兑换 H5 会话 |
| POST | `/v1/auth/phone/sms` | 用 `phone` 和六位 `code` 校验并登录；发送接口使用 `purpose=login` |

两端以服务端验证后的手机号识别同一账号。首次验证自动创建账号。H5 签发 Cookie，小程序签发 Bearer；原账户安全接口和支付接口继续使用会话鉴权。

## 状态与约束

```text
unpaid → waiting → accepted → serving → confirming → completed
unpaid → cancelled
```

退款单独使用 `none → pending → refunded / rejected`；全额退款使订单变为 cancelled，部分退款保留履约状态并重算报酬。待审售后阻止接单、开始、提交完成、确认及结算。待支付订单满 10 分钟自动关闭；Mock 在请求时检查，真实服务应改为可靠定时任务。

新订单固定使用 2000 基点（20%）服务费。旧本地配置同步为 20% / 10 分钟，历史订单的费率与金额快照保持不变。下单时保存单价、总价、服务时长和 commissionBps 快照；10000 基点为 100%。报酬向下取整到分。用户确认完成后，同一次模拟订单操作自动为每位成员生成已结算记录。每个订单、成员份额只结算一次；待审售后暂停结算，审核结束且订单已完成后自动继续。旧版未付款批次在满足条件时自动完成，已有已付款记录不重复付款。本阶段不支持对已结算订单再次发起退款。

后台从客户管理中的用户行查看入驻进展，管理员可继续资料审核、录入考核成绩与拒绝申请；其他员工只读查看。独立入驻考核、报酬结算及俱乐部设置页面已移除。旧手动生成结算、手动付款和修改配置接口返回 410，客户端不再暴露这些写方法。所有结算仍为模拟记录，不进行真实微信或银行转账。

真实后端现已实现创建幂等、事务与唯一约束、会话与凭据保护、严格参数校验、持久化任务和备份脚本。支付／退款 SDK、实际转账、对账和线上运行验收仍待接入；当前浏览器 Mock 不替代真实后端。

## 两类订单与资格

`serviceType` 为 `escort`（护航）或 `hourly`（组队），与游戏独立。买家按 `productId` 购买商品，价格与护航任务来自服务端商品快照。护航 `quantity=1`，任务项最多 200 字，默认 `100w纯带出`；组队按商品单价和 1～8 小时时长计费。买家不能通过 `taskPrice` 或 `task` 改价、替换商品任务。开始时写入 `startedAt`；时长未满拒绝提交，护航提交需 `taskCompleted:true` 和完成记录。

新用户默认无组队、护航接单资格。接取订单按服务方向、考核游戏检查，未通过返回 403；普通用户下单和支付无需资格。不能接取自己的订单。每个“游戏 × 服务类型”是独立资格：每次申请的 `gameIds` 数组只能有一个游戏，同一类型的不同游戏可以同时申请。入驻流程：提交 → 资料审核 → 专项考核 → 录入成绩（60～100 分）后，仅开通这一项资格；通过后仍可申请其他游戏。拒绝后可重新申请。

`team` 包含负责人及副手，副手也必须通过护航与该游戏考核、在线且无未完成订单。开始后禁止添加和移除成员。团队全员能查看并在“我参与的”中看到订单；开始、完成及团队管理仅负责人执行。

`earnings` 为团队净报酬，`participantEarnings` 按人数均分；尾差按名单顺序每人补一分，保证金额守恒。成员份额分别记录 `team[].settlementId`，任一份额结算即禁止整单新退款。钱包和批次按本人份额统计。部分退款在结算前按原费率重算，再重新均分。

当前游戏目录：`delta`（三角洲，区服“国服”）、`valorant`（无畏契约）、`lol`（英雄联盟）。创建订单、申请考核只能使用目录中有效游戏；已移除的 `hok`、`pubg` 不再接受新订单。组队任务字段归为空字符串，仅按 `quantity` 小时履约；护航任务以商品约定为准。

## 商品下单和公共大厅

商品包含游戏、服务类型、标题、说明、价格与护航任务项。下单时服务端核验商品在售，从平台目录读取价格和任务，并写入订单快照。下架商品无法创建新订单或发起新支付。

目录只提供君茂电竞平台商品。官方商品初始组队价 ¥68/小时、护航价 ¥128/单，价格和上下架状态由数据库 `product` 表维护。平台订单付款后进入公共大厅，创建订单时不得传 `playerId` 指定成员。历史定向订单继续按原归属展示和处理。

公共大厅仅返回已付款、待接单、无指定成员且无待审售后的订单。抢单接口同步执行筛选和接取，排除本人订单，校验服务类型、游戏、在线状态及未完成订单容量。Mock 使用同源 Web Locks 串行化；真实后端使用数据库行锁、事务与占单唯一约束保证竞争下只有一个成功者。`PublicOrderPool` 保存单实例进程内索引，支付确认、抢单、售后申请与审核在事务提交后失效缓存；下次读取从 RDS 重建，最长 5 秒刷新。RDS 保存完整订单，应用重启不会丢单。扩展为多实例时应改为共享缓存／事件失效。


## 微信小程序传输适配

小程序默认通过原生存储适配器调用相同 Mock API，不发送网络请求。用户会话也保存在本小程序中，H5 与小程序数据相互独立。

将来切换 HTTP 模式时，微信 `uni.request` 不支持直接发送 PATCH：移动端适配器改发 POST，并带 `X-HTTP-Method-Override: PATCH`。**后端需要显式支持该约定**，在鉴权、权限校验与路由分发中按原业务 PATCH 处理，不能把覆盖头当作绕过授权的依据。H5 保留原 PATCH 请求。请求超时 15 秒，网络失败或不合法响应不会报告支付成功。参见 [uni.request 官方方法支持表](https://uniapp.dcloud.net.cn/api/request/request.html)。

微信认证和支付分别配置：小程序用临时 code 交换服务端会话，订单支付由服务端创建交易并返回客户端调起参数，最终以已验签回调及服务端查单为准。不能让生产小程序调用 mock-login 或通过客户端 `/pay` 改成已付款。详细边界与验收见 `WEIXIN.md`。

## 长期个人服务与邀约

商品在售状态与成员在线、忙碌状态分开。商品可被多次下单，创建与完成订单不消耗或自动下架商品；成员正在服务或离线时，仍允许创建并支付指定邀约（商品下单及快速下单指定成员）。GET /v1/players 的 available 与 busy 用于展示可立即服务状态；busy 根据已接取、服务中、待用户确认的参与订单计算。创建订单继续检查商品在售、对应类型及游戏资格和禁止自购；付款继续复核商品及资格。接取邀请必须在线且无未完成参与订单，成功后才占用服务容量；不会因为付款自动开始服务。发布者下架后禁止新下单及未支付商品订单付款，不影响已经付款的邀约履约。

## 售后申请

`POST /v1/orders/{id}/refund` 的 `reason` 为选填，最多 200 字；缺省或空白时记录“用户申请售后”，短文本也能提交。仍校验订单归属、实付金额、结算与售后状态，提交后进入 `pending` 人工审核，冻结抢单及履约，只有审核并完成渠道退款才改变资金状态。

## 按游戏独立考核

三个游戏各有组队、护航两个资格，共六项。客户端只使用明确的 `qualificationGames` 授权，不从“擅长游戏”或单一类型标记推导权限。服务器对公共池展示、抢单、后台派单和添加副手，均验证订单游戏及服务类型。

申请的 `active_key` 为 `用户:类型:游戏`，数据库唯一约束防止同一项重复待审；不同游戏可以同时申请。Flyway V4 将旧的进行中多游戏申请拆为单游戏记录，保留原审核阶段、时间及资料，后续分别录入成绩；已处理历史、既有资格与订单保留。
