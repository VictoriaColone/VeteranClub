# 君茂竞技 · 后端维护手册

当前源码的品牌为「君茂竞技」（Junmao Esports）。品牌配置、官方商品展示、新用户默认欢迎语和新支付交易描述使用当前名称。

2026-11-27 本地代码已接入可选 Redis，阿里云部署尚未启用。见 [Redis 接入](../SERVER.md#接入-redis)。

2026-11-26 本地改名：`GET /v1/club`、新账户欢迎文案和微信收银台新交易描述使用「君茂部落」。旧官方商品由目录接口以新名称展示，新订单使用当前展示标题生成快照，历史快照保留。改名没有新增数据库迁移，云端验收环境仍运行原部署版本。

| 项目 | 当前基线 |
|---|---|
| 产品版本 | **1.0.1**，前后端共用起始版本 |
| 发布状态 | **未冻结正式发布快照**；公网部署已通过入口与健康检查 |
| 核对日期 / 初始源码基线 | 2026-12-06（公网部署 `444a723`），Asia/Shanghai / `33695dc` |
| 数据库结构 | 代码及公网均为 Flyway **V27**，迁移编号和产品版本独立 |
| 公网浏览器来源 | `https://www.veteranclub.icu`，H5 和管理后台共用同源 `/api/` |
| 配套手册 | [前端：页面与入口](FRONTEND.md) · [数据库：表与字段](DATABASE.md) |

## 2026-12-04 备案后移除 VPN 与 Redis+Nginx+RDS 生产架构准备（1.0.1，未正式发布）

- 首次公网部署移除了仓库中的 `deploy/vpn/` WireGuard 网关脚本及 [deploy/nginx.conf](../../deploy/nginx.conf) 中的后台/员工会话 404 拦截规则。当时的管理入口为同源 HTTPS 路径 `/admin/home`，员工密码、会话闲置超时、CSRF、登录限流与 IP 封禁由后端执行。
- 架构升级：
  - **Redis**：除共享公共接单候选索引（`RedisPublicOrderIndex`）外，新增 [RedisRateLimiter.java](../../server/src/main/java/cn/normanclub/security/RedisRateLimiter.java)，在启用 `CLUB_REDIS_ENABLED=true` 时由 Redis Lua 原子固定窗口处理全站 API 与登录限流（键只保存 HMAC 摘要），分担 RDS 高频限流写事务；Redis 不可达时自动熔断 5 秒并降级回 MySQL `security_bucket`。
  - **Nginx**：补齐上游 `keepalive` 与 `HTTP/1.1`，为 `/api/v1/players/events` SSE 单独配置关闭缓冲与 75 秒读取超时，启用 `gzip` 与静态资源缓存策略，并提供宿主机公网生产部署脚本 [setup-public.py](../../deploy/public/setup-public.py)（含服务器旧 VPN 服务与防火墙清理）。
  - **RDS**：`application.yml` 默认 Hikari 连接池上限调整为 `DB_POOL_MAX=16`、Tomcat 线程上限 `TOMCAT_MAX_THREADS=80`；[deploy/compose.yml](../../deploy/compose.yml) 改为直连阿里云 RDS（`sslMode=VERIFY_IDENTITY`）与阿里云 Redis。
- 接口与契约对齐：`GET /v1/products` 加入匿名可读白名单以支持公网首页免登录浏览官方商品；`GET /v1/club` 在配置 `CLUB_ICP_BEIAN` 时返回 `icpBeian` 备案号；[openapi.json](../../server/openapi.json) 移除已废弃的 `/v1/auth/staff/verify`，补充 `/v1/players/events` SSE 定义与公共只读接口匿名声明。

## 2026-11-03 后台内网隔离（历史记录，已于 2026-12-04 下线）

新增`deploy/vpn/admin_vpn.py`：在已核对的现有Ubuntu服务器安装独立WireGuard与后台HTTPS网关，按设备公钥分配唯一`/32`地址，支持立即撤销和状态检查。客户端只路由后台VPN地址；服务端只接受VPN接口到本机9443的流量并丢弃VPN转发，不授权SSH、RDS或其他内网资源。不修改业务API、数据库及既有账号角色。

公网模板拒绝后台静态资源、管理API、员工登录及携带staff会话头的请求，包含重复头合并情形。云端切换脚本在已授权设备真实握手后才允许关闭旧入口，校验Nginx和用户端健康，失败恢复原入口；原SSH转发的用户端不受影响。独立后台网关使用可信HTTPS、精确Host/Origin、Secure Cookie、去除查询参数的日志，并保留原后端会话/CSRF/角色验证。当前仍是验收后端，生产迁移另需正式配置，不把VPN实现当作真实支付或正式发布。

验证：10项隔离测试通过，含实际Nginx的编码路径/重复头拒绝、TLS和来源校验、Cookie及代理链验证、逐设备生命周期、网关证书复核、重载生效等待和失败回退；隔离测试未连接业务库。所有者授权后，云端已安装WireGuard、开放唯一UDP51820握手入口并登记当前Mac设备公钥；后台域名仅解析至VPN私网IP。独立HTTPS网关证书有效至2027-02-01，需人工DNS续签。所有者本人连接后已核对实际握手、Mac可信HTTPS及浏览器登录页，并完成cutover。旧8080/8088/preview:8443后台404，旧员工登录、管理API和staff会话请求404；VPN后台200、匿名管理API401，用户端云端页面/用户API200，公网TCP9443不可达。首次切换发现Nginx异步重载导致旧页面200误报，脚本已自动恢复旧入口；修复为最多10秒检查窗口后重新通过切换，未降低404/用户端健康要求。Windows尚待具体设备登记。原员工VPN手册已随 2026-12-04 公网备案上线移除。产品保持1.0.1未正式发布，数据库仍V9。

## 2026-11-02 钱包与微信收款技术准备（已同步云端内部验收，未开通真实渠道）

产品仍为 **1.0.1，未正式发布**。采用俱乐部统一销售、商户收款、向成员支付报酬的模型；不实现用户充值、钱包消费、用户互转、自动分账或自动转账。默认20%抽佣，按每位成员订单锁定比例计算，支付手续费暂由平台承担，不额外扣成员钱包。财税处理及支付机构对实际业务的准入尚需经营方完成。

### 余额和状态

确认完成的订单在同一事务生成旧income_entry及新wallet_income；仅**本次新生成的收入**进入新钱包，禁止历史回填。只有微信渠道的已确认收款标记real，其余（含验收模拟）为simulation。旧`GET /v1/player/wallet`保留订单/收入列表兼容，available返回0，真实余额改读新接口；后台pendingPayout只聚合新钱包real尚未付款金额，避免把模拟收益当实际应付款。

`total = pending + available + frozen + settled`（仅real，退款冲减后口径）；simulation另列。完成后默认等待24小时（`club.wallet-hold-hours`，0～720），无售后才可提现。待审核/退款处理中blocked，退款驳回解冻，实际退款成功按原成员抽佣快照重算并写冲账流水；已冻结提现/已付款收入不能直接发起自动退款，须先人工核对。全额退款收入归零。旧订单无新钱包记录不能绕过原结算后退款限制。

提现pending→approved→processing→paid；pending可撤销，pending/approved可拒绝；processing银行结果不明时必须保留冻结，人工确认银行未付款且显式confirm才可failed解冻。paid要求独立银行流水号、显式到账确认、重新验证密码；相同申请和相同流水重试幂等，流水全局唯一。付款只是平台核对登记，**接口本身不向银行转账**。后台拒绝/解冻不代表撤销已发生的银行付款。

资金事务显式READ_COMMITTED（包括订单售后、渠道退款入账及注销检查），避免MySQL默认REPEATABLE_READ在等待行锁后仍读旧快照；收入分配再作当前读加锁。所有资金写入先锁成员档案，多人订单按成员ID排序锁；提现按FIFO分配到收入，金额/冻结/已付款满足数据库CHECK，避免并发超提；提现请求号按用户唯一。收款账户快照和收入分配不随后续银行卡修改。银行卡AES-GCM加密，列表脱敏；全卡查看仅管理员/财务重新验证密码且已审核后允许，留审计。密码验证10次/5分钟，提现20次/天，沿用会话/CSRF/Origin/no-store。注销有真实欠款或处理中提现时拒绝，注销清除保存卡及微信身份/OAuth状态，交易凭据保留；模拟欠款不阻止注销。

### 新接口

金额整数分、时间Unix毫秒。用户接口仅本人，后台仅admin/finance，所有写请求沿用认证和CSRF规则。

| 接口 | 作用 / 关键输入 |
|---|---|
| GET /v1/wallet | 本人真实余额、模拟收入、脱敏银行卡、最近200笔提现及100条收支 |
| POST /v1/wallet/bank | holder、bankName、bankNumber、password、consent；需已有身份登记，无处理中提现 |
| POST /v1/wallet/withdrawals | amount整数100～5000000、password；Idempotency-Key 8～80字符必填，冻结余额 |
| POST /v1/wallet/withdrawals/{id}/cancel | 仅本人待审核申请，原子解冻 |
| GET /v1/admin/withdrawals | 最近200笔，前端搜索/筛选；不返回完整银行卡 |
| POST /v1/admin/withdrawals/{id}/bank | password；仅approved/processing，临时返回完整付款账户并审计 |
| POST /v1/admin/withdrawals/{id}/{action} | approve/reject/start/paid/not-paid；password、note必填；paid另需reference、confirm；not-paid需confirm |
| GET /v1/orders/{id}/payment-attempts | 仅下单本人恢复已有支付尝试，防止刷新后重复创建 |
| POST /v1/payments/wechat/authorize | 已登录网页用户传入 orderId。返回已授权状态，或返回微信授权地址并设置 5 分钟专用浏览器 Cookie |
| GET /v1/payments/wechat/oauth/callback | 微信顶层导航回跳。用专用 Cookie 和一次性 state 校验原会话与订单，服务端换取 OpenID，303 返回固定站内支付页 |

### 微信支付适配

官方Java SDK 0.2.17；公众号JSAPI预下单、支付通知验签解密、主动查单、关单及退款查询/申请已编码。32位支付尝试号作为out_trade_no；原支付金额/商户/app/币种/交易号全部服务端核验，客户端无权传金额或openid。回调仅验签成功后处理，校验时间戳±300秒及事件类型；去重、迟到付款、重复付款进入现有补偿任务，绝不凭前端结果把订单标记已付款。退款使用稳定out_refund_no，结果不明保持处理中。渠道正常返回PROCESSING时每分钟轮询、不消耗网络异常重试次数；连续8次异常后任务failed等待人工核对和恢复，钱包仍冻结，不自行认定失败或退款成功。渠道CLOSED/ABNORMAL也进入异常核对，禁止自动解冻。

`CLUB_WECHAT_ENABLED` 默认关闭，服务端通过 `application.yml` 将 `CLUB_WECHAT_*` 映射为 `club.wechat.*`。外置 Spring 配置仍可直接设置这些属性。启用时需要非开发环境、安全 Cookie、在允许来源列表中的正式 HTTPS 域名、已关联的认证服务号 AppID、商户号与证书序列，以及受保护的私钥、微信支付公钥与 ID、APIv3 密钥和服务号 AppSecret 文件。配置不完整时拒绝启动。主机配置参考 [server/.env.example](../../server/.env.example) 和 [钱包上线说明](../WALLET-PAYMENTS.md)。

支付 OAuth 的一次性 state 与 `norman-wechat-pay-browser` 专用 Cookie 共同生成数据库摘要，记录绑定至用户、原会话和订单。该 Cookie 使用 `Secure`、`HttpOnly`、`SameSite=Lax`，限定在回调路径，5 分钟失效。微信跨站顶层返回时即使请求未带普通 `SameSite=Strict` 登录 Cookie，也必须凭专用 Cookie 匹配 state，并核验原数据库会话仍有效。持久化加密 OpenID 前再次核对账号及会话。处理后的 303 回跳会清除专用 Cookie。

网页登录后从微信内置浏览器调起 `WeixinJSBridge` 的 `getBrandWCPayRequest`，客户端反馈用于刷新支付状态，正式收款由服务端查单与验签通知确认。经营方反馈个体工商户商户号已开立。经营类目、JSAPI 权限、认证服务号 AppID 及绑定仍待核验，支付凭证和正式 HTTPS 尚未就绪。验收部署保留模拟渠道，真实启用走普通生产构建。[JSAPI 开发准备](https://pay.wechatpay.cn/doc/v3/merchant/4015423216) · [JSAPI 开发指引](https://pay.wechatpay.cn/doc/v3/merchant/4012791870)


## 版本与文档维护约定

正式发布前所有修改继续记在 **1.0.1**，不能因提交代码、修改接口、增加迁移或部署验收而升版本。每次修改更新对应章节，并追加文末开发记录。项目所有者明确正式发布后，冻结三份手册到 `docs/releases/1.0.1/`，记录发布提交、日期、构建模式、迁移版本和未接入能力；下一产品版本由所有者指定。完整规则见[前端手册](FRONTEND.md#阅读与版本维护规则)。

当前 Maven 构建坐标仍为 `norman-server:1.0.0`，它是工程产物号；不代表已经正式发布，也不替代这里的 1.0.1 功能基线。本次文档整理不调整 JAR 名称或部署脚本。

## 2026-10-31 身份与用户账号接口

| 接口 | 作用 / 关键约束 |
|---|---|
| `GET /v1/account/identity` | 本人 `userId`、脱敏身份填报状态、`adult/onboarded/canOrder` 和当前处理说明版本；`verification=not_verified` |
| `POST /v1/account/identity` | 姓名、18位证件、同意及说明版本；可带 `expectedUserId` 核对登录账号；10次/用户/日；格式/校验码/严格日期检查；<14岁不保存；每个账号提交一次，修改需联系客服 |
| `POST /v1/auth/sms/send` | `purpose=login/register/reset/close`，默认login；验证码Hash绑定用途，沿用手机号/IP/全局限流；旧版未消耗验证码需重新发送 |
| `GET /v1/auth/phone/channels` | 匿名 | 查询手机号登录渠道开关 |
| `POST /v1/auth/phone/wechat-mini` | 小程序；`code` | 微信服务端取号并校验 AppID；返回小程序会话 |
| `POST /v1/auth/phone/h5/token` | 用户 H5；可信来源 | 获取阿里云 H5 SDK 短时授权凭证 |
| `POST /v1/auth/phone/h5/login` | 用户 H5；`spToken` | 阿里云服务端单次取号；设置 H5 会话 Cookie |
| `POST /v1/auth/phone/sms` | 用户 H5 / 小程序；`phone,code` | 消耗登录用途短信验证码并登录；首次验证自动建号 |
| `POST /v1/auth/sms/login` | 仅登录已注册号码；不自动注册 |
| `POST /v1/auth/sms/register` | 短信验证后创建新用户和未入驻档案，须设密码；已有号码409、无重复用户 |
| `POST /v1/auth/password/login` | 手机号+密码，失败统一401；账号10次/5分钟、IP20次/分钟；Bcrypt12；用户会话与员工隔离 |
| `POST /v1/auth/password/reset` | reset用途短信验证码+新密码；重置后撤销所有用户会话、清用户Cookie；旧用户可通过此接口设置密码 |
| `POST /v1/auth/account/close` | 已登录本人+close用途验证码+确认，禁止有未完成交易/售后/待确认或异常支付/未结清收益的账号注销 |

密码至少8位并含字母与数字，UTF-8最多72字节，使用现有Bcrypt12编码器。旧用户密码为NULL，不设置共享初始密码。身份密文和历史证件摘要均保留在数据库内部。

创建招募和发起新付款要求当前账号已经登记身份信息，且按中国时区计算身份证年龄已满 18 周岁。入驻资格不再豁免此要求。缺资料或未满 18 周岁返回 403。浏览、查看旧订单、接单、已发起支付的结果处理和退款仍按各自规则处理。

证件规范化为大写 `X` 后，与真实姓名分别用 AES-GCM 加密存入 `club_user`。同一身份证可以由不同注册账号独立填报。账号行锁和按用户主键、未提交状态执行的条件更新保证每个账号只成功提交一次。服务端按当前会话读取和写入本人数据，请求中的可选 `expectedUserId` 仅用于检测填写期间的登录切换。登录账号和预期账号不符时返回 409。新提交使用 2026-12-05 版处理说明。已提交账号保留原同意记录。

注销将旧用户标记disabled及closed_at，撤销会话，解除登录身份，清本账号密码/身份密文/历史证件摘要/同意记录，停用档案、商品及资格，结束待审申请；保留旧用户ID、历史订单/资金/审计关联。同证的其他账号及其注册手机号独立保留。已释放手机号可以注册新账号。后台不能重新启用已注销账号。

## 2026-10-30 私下 HTTPS 预览入口

新增仅监听服务器 `127.0.0.1:8443` 的 Nginx TLS 网关，映射原本机 `8088` 网站；`preview.veteranclub.icu` 解析为各访问设备的 `127.0.0.1`，必须使用各自已授权 SSH 通道。精确校验 Host/Origin 后，只将该私下域名来源翻译到原本机来源，后端认证、CSRF 和授权规则不变；新入口 Cookie 追加 Secure。已有预览公钥仅增加本机 8443 转发，仍无命令、sudo、SFTP、数据库及公网 Web 权限。没有修改业务 API、应用发布包、短信/支付状态或数据库结构，版本仍1.0.1未正式发布。电脑实际访问、证书校验、错误来源/Host 拒绝与旧入口健康检查通过；2026-10-30所有者确认安卓按本地8443转发配置并重连后成功打开用户端。证书手动续签与回退步骤见[验收说明](../ACCEPTANCE.md#私下域名-https-预览2026-10-30)。

## 实现、运行环境与能力边界

服务端位于 `server/`：Java 21、Spring Boot 4.1.2、Spring Security、MyBatis 4.1.0、MySQL 8.4、Flyway。一个应用同时服务用户和员工，两套会话分离。

```mermaid
flowchart LR
  U[用户 H5 / 小程序] --> N[Nginx /api 代理]
  A[PC 管理后台] --> N
  N --> S[Spring Boot 单应用]
  S --> AUTH[认证 / 权限 / 限流]
  S --> B[商品 / 入驻 / 订单 / 售后]
  B --> D[(独立 RDS MySQL)]
  AUTH --> D
  S --> T[持久化任务执行器]
  T --> D
  B --> C[进程内公共单缓存]
  B --> E[SSE 状态失效通知]
  T --> P[支付 / 退款 / 转账适配边界]
```

| 事项 | 当前状态 |
|---|---|
| 部署 | 阿里云轻量服务器 2 核 4GB，Nginx 公网 HTTPS，Java API 仅监听本机 8092 |
| 数据库 | 独立 RDS `norman_acceptance`；应用使用普通账号 `norman_service`，TLS 校验证书与主机名 |
| 数据库管理 | DMS 是查表和执行 SQL 的管理工具；RDS 才是数据库服务。旧同机 MySQL、Adminer 已移除 |
| Redis / 消息队列 | Redis 支持共享候选索引和限流；本次云端未配置 Redis，使用进程缓存和 MySQL 限流。主服务运行任务执行器，SSE 在进程内发送 |
| 用户登录 | 公网支持游客浏览和密码登录。PNVS 短信及 H5 本机号认证通道已启用，短信送达与真机取号待验。服务号 H5 的微信授权已启用，项目所有者已通过真机登录和绑定自测。小程序微信登录关闭 |
| 管理登录 | 真实账号密码，当前使用 `norman_app_manager`；不需要验证器；旧三个员工演示账号已清理且不会自动重建 |
| 收款、退款 | 公网已启用服务号 JSAPI 和微信 Native。微信外直连 H5、小程序虚拟支付及支付宝未启用。官方零资金回调验签解密已通过，真实收款、入账及退款待验 |
| 自动结算 | 订单确认后自动记账、生成转账待办；尚未完成真实向成员打款 |
| 正式发布 | 尚无冻结的正式发布快照，当前公网部署版本为 1.0.1 |

2026-12-05 在公网完成微信支付官方零资金回显，服务器验证了同步应答签名、异步通知签名、轮换后的 APIv3 密钥解密和随机回显值。移除临时回显地址后，开启主服务的 Native 渠道和单一任务执行器，公网渠道接口仅 `wechat_native` 返回可用。切换前后没有待处理支付或退款。真实订单及退款仍待验收。[账号与微信收银台](../ACCOUNT-CHECKOUT.md)

公网 API 由 Nginx 将 `/api/` 转发至本机 8092。旧验收服务使用 8091，已停用。普通本地开发默认 API 8080。环境部署细节见 [SERVER.md](../SERVER.md)、[RDS.md](../RDS.md)、[ACCEPTANCE.md](../ACCEPTANCE.md)。本文不保存密码、哈希、私钥、验证码或数据库连接凭据。

## 协议与权限基础

### 地址、响应与请求头

下面接口以 Java 路由 `/v1/...` 记载。通过网站访问通常加 `/api`，例如 `http://127.0.0.1:4190/api/v1/orders`；Nginx 转发后移除 `/api`。

一般接口返回：

```json
{"code":0,"message":"ok","data":{},"requestId":"请求追踪标识"}
```

异常使用相应 HTTP 状态和 `code`：400 参数错误，401 未登录/会话失效，403 越权，404 不存在，409 状态或唯一性冲突，413 请求过大，415 媒体类型错误，429 频率限制，503 渠道未接入/暂不可用。SSE、Actuator 健康和支付回调成功响应不使用上述通用包装。

| 项目 | 约定 |
|---|---|
| 金额 | 整数分；不要把前端显示的元直接写进金额字段 |
| 时间 | Unix 毫秒；报表按 Asia/Shanghai 日历日；Flyway `installed_on` 例外是 SQL TIMESTAMP |
| 请求体 | JSON；未知字段拒绝；普通请求体最大 64 KiB |
| 用户/员工区分 | `X-Session-Audience: user / staff`，省略按 user |
| H5 | `credentials: include`，用户/员工各自的 HttpOnly Cookie；修改请求带 `X-CSRF-Token` |
| 小程序用户 | `X-Client-Type: mini-program`，短信、密码和小程序微信登录签发 Bearer；员工使用独立 Cookie 会话 |
| Origin | 必须在明确白名单内；配置的受信代理才可提供 `X-Real-IP` |
| 幂等 | 创建订单、创建支付使用 `Idempotency-Key`，8～80 位字母、数字、下划线或连字符 |
| PATCH 兼容 | `account/profile`、`admin/players/{id}` 允许 POST 加 `X-HTTP-Method-Override: PATCH`，仍检查会话和原权限 |

### 身份与数据可见性

| 身份 | 范围 |
|---|---|
| 匿名 | 游戏、俱乐部规则、支付渠道、健康检查，以及登录/短信发送；支付通知走独立验签 |
| 普通用户 `user` | 购买、查看本人下单/参与/指定给本人待接的订单，提交入驻和售后 |
| 已入驻用户 | 仍是 `user`；额外按“游戏×组队/护航”授权发布、接单、协作，不是仅靠一个 player 角色 |
| 管理员 `admin` | 运营查询、审核、派单、退款、员工、封禁、安全与任务查询 |
| 客服 `customer_service` | 运营查询、派单/改派、取消未支付单、代客提交售后；不能审核入驻或批准退款 |
| 财务 `finance` | 运营查询、退款审核、记账查询；不能派单或审核入驻 |

后两种员工角色的后端能力仍保留，但当前没有演示账号或切换入口。`scope=all` 不是用户越权读全库的开关，最终仍按登录身份限制数据归属。

## 接口目录：登录与公共信息

| 方法与路径 | 身份 / 参数 | 作用与主要返回 |
|---|---|---|
| `POST /v1/auth/sms/send` | 匿名；`phone` | 发送六位短信验证码；返回 `expiresIn/retryAfter/delivery`；材料未配置不假装发送成功 |
| `POST /v1/auth/sms/login` | 匿名；`phone,code` | 只登录已注册手机号；新建用户请使用sms/register |
| `POST /v1/auth/staff/login` | 匿名；`username,password` | 员工密码登录；返回会话，设置 staff Cookie；没有 TOTP 第二步 |
| `GET /v1/auth/session` | 已登录 | 恢复当前身份、名称、角色、服务档案 ID |
| `GET /v1/auth/contact` | 普通用户本人 | 按短信身份返回本人注册手机号；无短信身份则为空，供招募表单默认填写；不支持跨用户查询 |
| `POST /v1/auth/logout` | 已登录 | 撤销当前会话，清空对应 Cookie |
| `GET /v1/club` | 匿名可读 | 名称、默认服务费 `commissionBps=2000`、待支付超时 10 分钟、公告；无设置写接口 |
| `GET /v1/catalog/games` | 匿名可读 | 游戏、短标识、色值、介绍和区服；目录来自代码常量，不在独立游戏表 |
| `GET /actuator/health` | 匿名可读 | 服务/数据库健康；通过网站访问 `/api/actuator/health`，不公开敏感详情 |

用户会话 7 天；员工最长 8 小时，连续 30 分钟无活动失效。数据库只保存 token/CSRF 的哈希。账号停用和退出后不能继续使用旧会话。员工密码恢复仍使用服务器本机维护命令；用户密码可通过reset用途短信验证码在公开找回接口重置，成功撤销所有用户会话。

## 接口目录：成员、商品、入驻

| 方法与路径 | 身份 / 参数 | 用途及关联数据 |
|---|---|---|
| `GET /v1/players` | 已登录；可选 `gameId` | 员工看档案列表；用户看已认证成员和本人；返回 `qualificationGames`、`available`、从占单计算的 `busy` 等 |
| `GET /v1/players/events` | 仅用户；SSE | 推送 `presence`/`heartbeat` 失效通知，让前端重读成员状态；不是聊天、订单完整推送或在线心跳系统 |
| `GET /v1/products` | 已登录；`scope` 仅支持 `public`，可省略 | 只返回平台在售商品 |
| `GET /v1/applications` | 已登录 | 用户看本人、员工看全部申请；返回审核进度和反馈 |
| `POST /v1/applications` | 用户；`serviceType,gameIds,introduction` | 单次 `gameIds` 只能一个游戏；介绍 10～500 字；同一项目有待审申请或已通过时拒绝重复 |
| `POST /v1/admin/applications/{id}/review` | 管理员；`status,score?,note?` | 安排考核和考核通过可省略说明；拒绝须提供 2～500 字原因。通过需先进入考核，成绩 60～100，只授予该游戏该类型。新成员接单需平台管理员在成员管理中开启 |
| `POST /v1/player/availability` | 旧兼容写入口，已禁用 | 已登录调用始终403；用户只可查询，不能自行改变接单状态；管理员使用下行接口 |
| `PATCH /v1/admin/players/{id}` | 管理员；`commissionBps?,available?,approved?` | 调整成员抽佣（0～10000基点，默认2000）/平台接单启用标志；`approved` 只能传 false，撤销全部入驻项目；不能通过 true 绕过考核 |
| `GET /v1/player/wallet` | 用户 | 本人报酬总额、待转账/已到账金额、完成订单和收入记录；API 存在，前端无独立钱包底部 tab |

游戏：`delta` 三角洲（国服）；`valorant` 无畏契约（国服·华东/华南/华北）；`lol` 英雄联盟（艾欧尼亚/峡谷之巅/黑色玫瑰）。组队 `hourly`，护航 `escort`。

当前共有六个可独立入驻项目。`service_profile.game_ids` 是档案擅长游戏，不能据此授予接单权；实际授权来自 `service_qualification(player_id,service_type,game_id)`。`approved=false` 会停用已有授权。

## 接口目录：订单

| 方法与路径 | 身份 / 参数 | 作用 |
|---|---|---|
| `GET /v1/orders` | 已登录；`scope,status,serviceType,gameId,query,refund` | 列表；scope 为 mine/all/hall；用户始终按归属授权，hall 再按入驻项目筛选；最多 500 条 |
| `GET /v1/orders/{id}` | 下单人、参与者、指定待接成员、员工 | 单笔订单、商品/金额快照、团队、时间线和记账状态 |
| `POST /v1/orders` | 用户；幂等键 + 下表字段 | 创建一个待支付订单和超时任务；价格与任务由服务端平台商品确定 |
| `POST /v1/orders/grab` | 已入驻用户；`serviceType,gameId?` | 从公共池找到最早可接订单并接单；行锁、意愿、入驻和容量检查 |

### 创建订单字段

| 字段 | 含义与校验 |
|---|---|
| `productId` | 当前客户端必带选中商品；旧请求缺省时按类型与游戏补齐对应平台商品 |
| `serviceType` | `hourly/escort`，必须与商品一致；旧请求缺省 hourly |
| `gameId,region` | 必填，必须在游戏/区服目录中且匹配商品 |
| `quantity` | 组队总时长1～8小时；护航固定1；整数 |
| `copies` | 护航1～99；组队固定1；省略默认1，显式null/小数/字符串不接受 |
| `contactPhone` / `contactWechat` | 电话必填（7～15位数字，可带+、空格/短横线）；微信选填，最长64字符；两项加密保存 |
| `playerId` | 新下单请求携带此字段会被拒绝。后台派单使用单独的订单操作接口 |
| `task,taskPrice` | 兼容旧字段名，不能用来替换商品任务或定价；当前前端不提供买家定价 |
| `note` | 选填，最多 200 字 |

返回包含 `copies,quantity,unitPrice,amount,commissionBps,earnings`。金额=`unitPrice × quantity × copies`；新订单memberCommission=true，待接时按接单成员本人费率预估；入队后按成员快照分别计算，详见成员抽佣规则。对已有已退款订单则使用扣除已确认退款后的净额。相同用户、相同幂等键和相同内容返回同一订单；相同键不同内容返回 409。

例如购买官方三角洲组队服务，总服务3小时的请求体（幂等键放请求头，不放JSON）：

```json
{
  "productId":"club-hourly-delta",
  "serviceType":"hourly",
  "gameId":"delta",
  "region":"国服",
  "quantity":3,
  "copies":1,
  "contactPhone":"13800000000",
  "note":"服务开始时间待确认"
}
```

按当前预置单价，响应data中的 `amount=20400`、`earnings=16320`、`quantity=3`、`copies=1`、`status=unpaid`。这是结构/计算示例，不是已经创建的新订单；若商品价格被维护过，应以服务端返回快照为准。

### 订单动作

控制器为 `POST /v1/orders/{id}/{action}`，只接受下面已实现动作。未知 action 返回 404；不存在通用管理员任意修改订单状态接口。

| 完整路径后缀 | 身份 / 请求体 | 前置条件与效果 |
|---|---|---|
| `/accept` | 用户；空体 | 已付款 waiting、非冻结、不能自接；有相应入驻、available=true、无 busy_slot；个人单仅指定本人可接受；变 accepted |
| `/assign` | 管理员/客服；`playerId,reason?` | waiting/accepted；目标入驻、可接、非买家且无其他占单；改派时原因至少 2 字；重建参与人和占单 |
| `/add-assistant` | 负责人；`playerId` | 护航 accepted、非冻结、开始前；副手按游戏与护航入驻、空闲且非买家；最多 8 人含负责人 |
| `/remove-assistant` | 负责人；`playerId` | 同上，只能移除已加入的副手，不能移除负责人 |
| `/start` | 负责人；空体 | accepted、非冻结；写 startedAt，变 serving，之后名单不能变动 |
| `/finish` | 负责人；护航提交 `taskCompleted:true`，组队提交空对象 | serving、非冻结；组队服务端计时须达到 quantity×copies 小时；护航确认任务达成；变 confirming。旧客户端可选附带说明。 |
| `/confirm` | 下单人；空对象 | 待确认且未被售后冻结时确认。与到期自动确认共用事务，释放占单并记入每位成员的钱包。同一订单只记账一次。 |
| `/cancel` | 下单人/管理员/客服；空体 | 仅 unpaid，且没有 creating/pending/unknown 支付尝试；变 cancelled |
| `/refund` | 下单人/管理员/客服；`amount,reason?` | 已付款、未取消、无已记账份额，售后 none/rejected；金额 1～订单金额分；原因选填，空时“用户申请售后”；进入 pending |
| `/review-refund` | 管理员/财务；`approve,note` | 仅 pending；说明 2～500；同意进入 processing 并排退款任务；拒绝变 rejected |
| `/pay` | 不支持真实收款 | 普通包直接返回 503；不能靠客户端调用把订单改成已支付 |

公开平台商品订单付款后进入公共池，经抢单或后台派单确定负责人。指定平台商品订单付款后进入所选成员的定向列表。历史定向订单保留指定人，已付款订单可继续履约和售后。旧个人商品订单不能创建新的支付尝试，已有支付尝试仍可查询、按快照处理渠道通知及退款。

### 状态及一致性

```mermaid
stateDiagram-v2
  [*] --> unpaid: 创建
  unpaid --> waiting: 服务端核验收款
  unpaid --> cancelled: 取消或超时关闭
  waiting --> accepted: 抢单 / 接受邀请 / 派单
  accepted --> serving: 负责人开始
  serving --> confirming: 提交完成
  confirming --> completed: 买家确认或满一小时自动确认并记账
```

售后单独为 `none → pending → processing → refunded`，或 `pending → rejected`。pending/processing 冻结接单、开始、提交、确认和记账。渠道确认全额退款变 cancelled 并释放容量；部分退款保留履约状态，按原费率重算预计收入。已有收入记账后禁止新退款，尚无结算冲账流程。

订单用数据库行锁和 `version` 条件更新；成员容量用 `busy_slot.player_id` 主键约束。负责人和副手都占容量。完成后释放 busy_slot，若原 `available=true` 则显示恢复接单中；被平台设为 false 的成员不会被订单完成自动启用。成员没有修改 available 的权限，空闲和忙碌时调用旧状态写接口均返回403。

## 支付与退款接口

| 方法与路径 | 身份 / 参数 | 当前作用 |
|---|---|---|
| `GET /v1/payments/channels` | 匿名可读 | 返回 channel/enabled/message。普通包的微信渠道默认关闭，支付宝保留预留占位 |
| `POST /v1/orders/{id}/payment-attempts` | 下单人；`channel` + 幂等键 | 渠道接入后创建 creating 支付尝试；复核商品和入驻、禁止重复未决支付；未配置时 503 |
| `GET /v1/payments/{id}` | 支付人/员工 | 查询状态、金额和客户端调起参数 `clientParams` |
| `POST /v1/payments/{id}/close` | 尝试所有者 | 查明原付款结果并请求关单，换渠道前须确认结果 |
| `POST /v1/payments/notify/wechat` | 渠道；原始 body + 请求头 | 交给适配器验签；再校验商户、金额、币种、交易号、通知事件唯一性 |
| `POST /v1/payments/notify/alipay` | 同上 | 成功响应 `success`；微信成功响应 SUCCESS JSON；不是前端支付确认接口 |

`PaymentGateway` 定义 create/query/close/verify/refund。微信普通商户渠道由 `WechatGateway` 使用官方 APIv3 SDK 处理，支付宝使用 `PaymentPorts.Unconfigured`。微信实际收款还依赖商户权限、账号绑定、正式站点和凭证配置。

收款成功→waiting；已取消订单迟到收款记 `late_paid`，重复收款记 `duplicate_paid`，进入 `PAYMENT_EXCEPTION` 待人工/后续渠道补偿，不重新放入公共池。退款批准不等于渠道已退，须退款任务确认后才写 refunded。

## 接口目录：管理与安全

| 方法与路径 | 身份 / 参数 | 用途；当前 UI |
|---|---|---|
| `GET /v1/admin/users` | 任一员工 | 注册用户目录、档案和脱敏手机号，供成员管理使用。已关闭账号不出现在目录中 |
| `DELETE /v1/admin/users/{id}` | 管理员 | `confirm:true`；关闭账号并清理资料，保留历史交易 |
| `PATCH /v1/admin/users/{id}` | 管理员；`disabled` | 停用/启用用户并撤销用户会话；当前无对应按钮 |
| `GET /v1/admin/users/{id}/details` | 管理员 | 注册手机号、核验银行卡尾号、小程序微信绑定状态与微信昵称（`wechatNickname`），以及默认微信号（兼容历史联系微信号）；成员详情弹窗 |
| `GET /v1/admin/dashboard` | 任一员工 | 实收、订单、成员、7 日趋势和游戏分布；概览页 |
| `GET /v1/admin/settlements` | 管理员/财务 | 收入记账记录，只读；没有独立结算菜单 |
| `GET /v1/admin/audit` | 管理员 | 旧后台兼容入口，返回空列表 |
| `GET /v1/admin/staff` | 管理员 | 员工目录，不返回密码哈希或 TOTP 密文；无员工管理页 |
| `POST /v1/admin/staff` | 管理员；`username,name,role,password` | 创建真实员工，角色 admin/customer_service/finance；无管理页 |
| `PATCH /v1/admin/staff/{id}` | 管理员；`disabled` | 停用/启用并撤销会话；不能停用自己或最后一个有效管理员；无管理页 |
| `GET /v1/admin/security/ip-bans` | 管理员 | 封禁列表；无独立 UI |
| `POST /v1/admin/security/ip-bans` | 管理员；`ip,reason,minutes` | IP 字面值、原因 2～200、时长 1～10080 分钟；不能封当前管理连接 IP |
| `DELETE /v1/admin/security/ip-bans?ip=...` | 管理员 | 解除指定 IP 封禁；无独立 UI |
| `GET /v1/admin/tasks/problems` | 管理员 | 最多 100 个 blocked/failed 任务；没有自动恢复任务的 HTTP 接口或页面 |

管理员初始化/密码恢复命令为 `npm run server:bootstrap -- <账号>`、`npm run server:reset-staff -- <账号>`，在服务器本机维护。私有 BCrypt 文件可首次初始化 `norman_app_manager`，重启不覆盖已有密码。数据库账号 `norman_app/norman_service` 与网页登录账号是不同体系。

## 内部验收与 Mock 专用能力

| 接口/能力 | 仅何处存在 | 作用 |
|---|---|---|
| `POST /v1/auth/sms/login/acceptance` | `-Pacceptance` JAR | `{role:user/player,accountId?}` 切换限定验收用户；拒绝员工角色 |
| `POST /v1/acceptance/orders/{id}/pay` | 验收 JAR，订单买家 | 通过 acceptance 渠道模拟付款，不是真钱 |
| `POST /v1/acceptance/orders/{id}/demo-elapse` | 验收 JAR，服务中组队负责人 | 将开始时间移至约定 quantity×copies 小时之前，模拟走满时长 |
| `/v1/auth/mock-login`、`/v1/demo/reset`、普通 `/orders/{id}/demo-elapse` | 浏览器 Mock | 内存/本地存储调用；普通服务 JAR 没有对应真实能力 |

验收 Transport 将用户 mock-login 和 pay/demo-elapse 重写到验收路径。验收包同时要求本机监听、开发模式、显式 ACCEPTANCE_MODE、独立 norman_acceptance、核准的 TLS RDS 主机、本机来源和代理、真实短信关闭；不用于公网生产。

验收种子仅在用户不存在时创建 5 个测试用户档案，包含普通老板、仅组队、仅护航、两类均入驻和副手。旧演示员工不自动重建；当前服务端只保留真实管理员登录。演示数据与产品能力分开记录，不把测试订单数当作版本内容。

## 缓存、任务、收入与安全实现

### 缓存和 SSE

`PublicOrderPool` 默认使用最长约 5 秒的进程缓存。启用 Redis 后，实例共用短时候选订单 ID，命中时由 MySQL 按 ID 重新过滤已付款、待接、未指派且未冻结的公开订单。缓存最多存 1000 个 ID，超过时直接查询完整候选集。事务内读取使用 MySQL，提交后才使快照失效。订单全部持久化在 RDS。

SSE 在实例内发送刷新信号，事务提交后每 300ms 合并，10 秒心跳，连接 55 秒到期重连；全局最多 512 连接、单用户 4 连接。

### 自动任务

| 类型 | aggregate_id 指向 | 做什么 |
|---|---|---|
| `CLOSE_ORDER` | 订单 ID | 创建后 10 分钟关闭未支付单；存在未决支付则等待查单，不盲目取消 |
| `PAYMENT_CREATE` | 支付尝试 ID | 向已配置渠道准备支付参数 |
| `PAYMENT_QUERY` | 支付尝试 ID | 查单及到期关单，发现已支付走服务端确认 |
| `REFUND` | 退款申请 ID | 发起/查询退款，核验结果后更新订单 |
| `PAYOUT` | 转账记录 ID | 当前 blocked；实际向成员转账待实现 |
| `PAYMENT_EXCEPTION` | 支付尝试 ID | 当前 blocked；迟到/重复收款的补偿待处理 |

每 5 秒扫描，每轮最多认领 20 个任务；`FOR UPDATE SKIP LOCKED`、60 秒租约、退避重试，尝试达到 8 次失败后标 failed；未配置渠道标 blocked。每分钟补充遗漏的超时订单任务；每小时清理过期会话和旧验证码/挑战/限流记录。没有自动清理业务订单的定时任务。

### 收入模型

买家确认完成时同事务写 `income_entry(status=credited)`、`payout(status=awaiting_channel)` 和 PAYOUT 任务，并关联每位成员的 settlementId。新订单服务金额先按人数均分，分的尾差按position顺序补齐，再按每位成员快照扣佣；旧订单整单净收入均分。`credited` 仅表示记账；正金额的`paid`才表示真实转账完成；零净收入直接标记无需转账，当前正式渠道未接入，不能把钱包 pending 当现金余额可提现。

### 安全措施

| 范围 | 当前实现 |
|---|---|
| SQL/输入 | MyBatis `#{}` 参数绑定、固定 SQL、转义 LIKE、字段白名单、整数和范围校验；无用户 SQL 执行接口 |
| 凭据 | BCrypt cost=12；手机号 AES-256-GCM 加密、HMAC 索引；token 仅存哈希；日志不输出密码/验证码 |
| 用户验证码 | 六位、5 分钟有效、单次使用、5 次错误失效；60 秒发送间隔、每手机号 5次/小时和10次/日、单 IP30次/小时；全站默认200条/日 |
| 登录与封禁 | 员工 IP20次/分钟、账号10次/5分钟；IP15分钟内超过20次验证失败封30分钟 |
| 通用请求 | IP1200次/分钟、账号300次/分钟；限流 MySQL 独立事务，失败业务不回滚安全计数 |
| 代理/来源 | 明确 Origin；只接受配置代理的 X-Real-IP，忽略 X-Forwarded-For；正式配置要求 HTTPS 与 Secure Cookie |
| 并发/幂等 | 事务、行锁、version、成员占单主键、订单/支付请求与记账唯一约束、通知去重 |

这是已有应用防护的清单，不代表完成正式上线安全验收。TOTP 辅助类和历史字段保留，但当前没有绑定/验证路由，不应把它列为已启用登录要求。

## 数据范围、已知限制与维护位置

| 范围 | 当前上限 / 限制 |
|---|---|
| 常规订单、商品、入驻申请列表 | 最多 500 条；不是游标分页接口 |
| 用户、服务档案、收入明细 | 最多 1000 条；钱包总额使用库内聚合，不受明细上限影响 |
| 审计 / 问题任务 | 审计最多 300 条；问题任务最多 100 条 |
| 经营趋势 | 按订单创建日归集当日订单净收款，不等于渠道到账对账单；今日实收按支付时间统计并扣已确认退款 |
| 配置 | 默认20%，支持管理员按成员调整；待支付10分钟；没有俱乐部设置写 API；游戏目录为代码常量 |
| 商品维护 | 平台目录通过数据库维护 |
| 订单/账号删除 | 管理员可关闭普通账号并保留历史交易。订单没有永久删除接口 |
| 待接入 | 短信送达及本机号真机验收、微信收款及退款启用与联调、银行付款、对账、实时客服、图片上传、生产监控与正式验收 |

| 修改目标 | 代码入口 |
|---|---|
| 路由 | `auth/AuthController`、`business/ClubController`、`admin/AdminController`、`payment/PaymentController` |
| 商品与入驻 | `business/CatalogService`、`CatalogMapper` |
| 订单规则与读模型 | `business/OrderService`、`OrderMapper`、`OrderViews` |
| 收款退款与收入 | `payment/PaymentService`、`PaymentGateway`、`PaymentPorts`、`business/LedgerService`、`LedgerMapper` |
| 会话与权限 | `auth/AuthService`、`security/ApiSecurityFilter`、`config/SecurityConfig` |
| 限流/封禁/任务 | `security/AbuseService`、`SecurityMapper`、`jobs/TaskRunner`、`TaskService` |
| DB 结构 | `server/src/main/resources/db/migration` 和 `server/src/main/java/db/migration` |

发布前按变更运行 `npm run server:test`，验收包运行 `npm run server:build:acceptance`；普通包运行 `npm run server:build`。不要将自动化测试指向实际业务库。

当前 RDS 应用账号无 ALTER 权限：新增迁移先由数据库管理入口准备 DDL，再发布应用登记/校验迁移；V5/V6/V7/V8 已支持管理员预建结构。V5 增加 copies 默认1，不改历史金额。应用更新脚本 `deploy/rds/update.sh` 创建新发布目录、切换 current、重启并检查健康，失败恢复旧应用；不是双实例零停机发布，也不会自动回滚数据库结构。不可兼容迁移需单独设计升级和回退步骤。

## 本人注册联系方式

`GET /v1/auth/contact`：仅普通用户登录态，返回`{userId,phone}`，不接受目标用户ID，不提供员工代查。通过`login_identity`的本人phone身份解密注册号码，没有身份则返回空字符串。沿用API默认`Cache-Control: no-store`；登录/会话响应继续不携带完整手机号。订单的contactPhone依旧必须显式有效，用户可使用其他联系电话，不会因此修改登录身份。短信验证码登录/注册是当前正式登录方案；已有发送SDK、限流、验证码与注册实现，当时线上短信发送仍待配置，后续 PNVS 配置见 2026-12-05 记录。

## 1.0.1 开发记录（未正式发布）

| 日期 | 内容 | 验证与部署 |
|---|---|---|
| 2026-10-26 | 建立接口与能力基线；含按游戏/类型入驻、公共/私有单、占单、协作、售后、自动记账、密码登录、SSE 和多份邀约 | `33695dc`；39项普通后端测试、8项验收 HTTP 测试通过；云端已迁移V5并部署 `uat-20261026-order-copies-02`，健康UP；真实资金与微信真机未验收 |
| 2026-10-26 | 用户接单状态写接口改为403；只允许平台管理员通过既有成员管理接口设置available，订单busy_slot机制保持 | 无数据库迁移；40项后端+9项验收HTTP测试通过；部署uat-20261026-platform-status-01健康UP，线上旧用户写入口403且原值不变；仍为1.0.1 |
| 2026-10-27 | 组队总时长/护航份数分离；联系方式加密持久化及归属可见性；独立个人页沿用现有列表接口 | 1.0.1未正式发布；迁移及校验见测试与交付记录 |
| 2026-10-27 | 新增本人注册手机号读取接口，复用加密短信身份；会话响应和缓存不保存完整号码 | 无新迁移；43项后端、9项验收HTTP测试通过；已部署uat-20261027-recruitment-simple-01，健康UP、未登录读取401 |

以后记录格式：`日期｜接口/规则变化｜权限和数据影响｜所需迁移｜测试及回退边界`。当前无已正式发布历史版本。


## 2026-10-27：下单时长与联系方式（1.0.1 开发中）

- `POST /v1/orders` 新增必填 `contactPhone`（最长24字符，支持手机/座机、开头+及空格/短横线，7～15位数字）、选填 `contactWechat`（最长64字符）。空电话或格式不正确返回400。联系方式参与原有创建幂等内容校验。
- 新组队订单 `quantity=1～8` 为服务总时长，`copies` 只能1；总价=商品单价×quantity。护航 `quantity=1`，`copies=1～99`，总价=商品单价×copies。服务端仍锁定商品价格，不采用客户端报价。
- 旧多份组队订单不改数量、金额、收入和时间；履约计时继续使用quantity×copies，前端汇总展示总小时数。
- 联系方式用现有Crypto/AES-GCM加密为`club_order.contact_phone_enc/contact_wechat_enc`。`OrderViews`默认移除密文及联系方式，只有带Actor的授权订单视图可解密给买家、已经接单的order_member和员工。公共池及待接指定邀请不返回联系方式；日志、时间线、默认CSV不记录联系方式。通用运营概览/钱包视图不携带联系方式。
- Flyway V6只加两个可空字段；历史订单为空，不回填。普通应用账号无ALTER权限时，管理员先建字段，再部署服务端登记V6，最后切换前端；旧服务端可继续读取新增可空列。


2026-10-27 验证记录：96项TypeScript业务测试、类型检查、42项普通后端测试、9项验收HTTP测试通过，H5与小程序构建通过；云端已核验V6，用户端/后台HTTP 200、API健康UP。招募文案和独立路由为后续前端修订，已重新构建并通过云端界面检查。小程序仍仅编译校验，未做微信真机验收。产品版本保持1.0.1（未正式发布）。

2026-10-27 接单状态说明：service_profile.available是平台控制的接单开关，busy由busy_slot占用推导，二者与按游戏/类型的入驻权限分别判断。平台关闭且无占单属于暂停接单，不能当作服务中；新前端修正展示与原因提示，服务端规则及接口不变。此次没有自动开启任何成员、不修改订单或数据库，也不重启API。

## 2026-10-27 成员抽佣规则（V7，产品仍1.0.1）

- PATCH /v1/admin/players/{id}仅管理员可写available、approved=false、commissionBps；旧price写入返回400。费率为0～10000整数基点，默认2000，商品价格仍来自product.price。
- 新订单memberCommission=true，接单/改派负责人或添加副手时，将该成员service_profile.commission_bps复制到order_member.commission_bps。已有快照不随档案配置变化；移除再加入视为新加入，重新锁定；开始服务后不能增减成员。
- gross=max(0,amount-已确认退款)，先按成员数均分，分的尾差按position顺序补齐；个人净收入=floor(个人gross×(10000-个人快照)/10000)。团队earnings是各人净收入之和；不能先算整单净收入再均分。例：¥100，两人分别抽10%/30%，收入¥45/¥35。净收入向下取整到分，各人舍入可能与整单统一扣佣相差数分。
- 公共池保留订单原始实体，视图按当前接单者费率单独计算待接earnings和estimatedCommissionBps，不污染共享缓存，也不泄露联系方式。待接预估不锁费率；真正加入时锁定。定向招募同样处理。
- 退款确认后按剩余服务金额及已锁定费率重算；记账、钱包和前端participantEarnings共用相同语义。零净收入直接记为无需转账的paid收入，不创建零金额payout/任务；正金额仍只credited，不声称真实转账成功。
- V7前全部订单memberCommission=false，order_member费率可空，继续使用原commissionBps/earnings及原净报酬均分，不回填或重算历史金额、收入和结算。
- 部署先管理员执行V7增量DDL，再更新服务端登记V7，最后使用新版前端。若已有memberCommission=true订单，不能回退到不认识成员费率的旧服务端/旧前端；应保留新算法修复或发布兼容版本。新增字段和Flyway记录不回删。

2026-10-27交付验证：104项前端、48项后端、9项验收HTTP测试通过；云端已部署uat-20261027-member-commission-01并登记V7，API健康UP，前后端页面200。已覆盖不同成员费率、加入快照、移除再加入、退款、记账去重、零金额不转账及旧订单沿用原规则。未在云端新建测试订单或修改现有成员费率；产品1.0.1未正式发布。


## 2026-10-28 接口安全基线（1.0.1，未正式发布）

本轮沿用现有服务端鉴权，不把页面隐藏或客户端参数作为授权依据。没有增加真实收款能力，没有修改数据库结构或用户权限。

| 边界 | 已实现与本次加固 |
|---|---|
| 登录与会话 | 用户采用短信验证码、员工采用密码；验证码限次/限时/单次使用，密码 BCrypt、统一失败提示与持久化限流；用户与员工会话隔离，H5 使用 HttpOnly/SameSite=Strict Cookie 与写请求 CSRF，员工会话8小时且闲置30分钟失效。退出/禁用撤销会话；不返回密码、哈希或完整注册号码到会话响应 |
| 浏览器请求 | Origin 如存在必须精确匹配白名单；声明 `X-Client-Type: h5` 的写请求必须有可信 Origin，涵盖尚未登录的短信/密码登录；`Sec-Fetch-Site: cross-site` 在缺少可信 Origin 时拒绝。无这些浏览器头的渠道通知/原生请求仍依靠自身验签或 Bearer，不凭 client-type 授权 |
| 正式配置 | 启动时校验 HTTPS、Secure Cookie、精确来源和两把不同的32字节加密/哈希密钥；来源不允许路径、用户信息、查询、片段、通配符和无效端口；生产禁止短信 outbox。不得直接轮换现有密钥，否则会破坏现有密文和身份查找，应另做迁移 |
| 资源权限 | 服务端复核订单归属、成员资格、后台角色；订单金额来自商品及数量，客户端不能指定抽佣、付款成功或结算金额。敏感读请求 no-store，联系方式按买家/已接单成员/员工授权返回 |
| 支付回调 | 只允许已配置渠道适配器返回验签结果；结果渠道必须与回调URL一致，再核对商户、支付单、订单金额和CNY。交易号、事件号、商户号必须非空且无控制字符；返回成功前在同一事务写通知与订单 |
| 查单/关单 | 渠道主动查询或关单返回 paid 时，必须与本次请求的 paymentId 和渠道一致，再走同一确认流程，不能用另一笔支付的成功响应更新订单 |
| 重放与异常 | 通知主键 `channel:eventId` 只能绑定原 payment_id；跨支付复用事件或更改已确认交易号返回409。同笔相同事件幂等成功；迟到/重复收款进入异常补偿，不重开已取消订单。退款确认需匹配退款单、金额及有效渠道退款号 |

真实支付接入的适配器契约：使用渠道官方 SDK/协议核验原始请求签名、证书/公钥、商户及应用身份、通知时间/重放规则、付款成功状态；主动查单同样验证响应来源与归属。`VerifiedPayment` 只能由该可信服务端适配器产生，不能由浏览器提交。浏览器返回页只触发查询，最终以服务端已核验状态为准；前端重试沿用幂等键。

该次验收列出的后续工作包括渠道签约及真实支付/退款 SDK；支付、退款、重复/迟到回调和对账的沙箱及生产小额验收；异常退款补偿及退款冲账；管理员多因素/关键资金操作再次认证、商户密钥托管轮换和告警。目前没有管理员 MFA 绑定/登录验证路由，也没有真实转账或完整对账，不能将现有模拟支付和预留接口视为这些能力已完成。

维护验证覆盖：篡改金额/商户/币种、回调渠道错配、查单/关单返回另一支付单、跨单复用事件、同事件更改交易号、重复通知、浏览器来源、Cookie/CSRF、原生 Bearer、员工权限与限流。测试使用隔离 H2，不连接业务 RDS。

参考：[OWASP支付网关集成](https://cheatsheetseries.owasp.org/cheatsheets/Third_Party_Payment_Gateway_Integration_Cheat_Sheet.html)、[认证](https://cheatsheetseries.owasp.org/cheatsheets/Authentication_Cheat_Sheet.html)、[CSRF](https://cheatsheetseries.owasp.org/cheatsheets/Cross-Site_Request_Forgery_Prevention_Cheat_Sheet.html)。

2026-10-28 验证记录：107项TypeScript测试、54项普通后端测试、9项验收HTTP测试及类型检查通过；普通HTTP/验收H5、小程序、普通/验收服务端构建通过。新增安全回归覆盖支付归属、事件重放、浏览器来源和请求地址。数据库仍V7、产品仍1.0.1未正式发布。本次仅完成本地代码及构建，Work设置禁用本地浏览器控制，无法进入现有阿里云Workbench上传，尚未同步云端；线上仍为上次已部署版本。


## 2026-10-28 电脑部署权限（已授权并验证）

按所有者要求开通电脑专用 `norman-deploy` SSH通道：独立电脑密钥，root持有的ForceCommand固定worker仅支持项目归档上传、部署及健康查询；无任意shell/SFTP/端口转发，不改变两台手机与 `norman-preview` 的只读预览权限。上传限制、哈希、归档安全检查、发布互斥、固定服务重启及失败恢复已经实现，并通过7项隔离测试和语法检查；所有者已通过Workbench执行首次授权，已完成SSH状态查询、上传与部署验证。运维文件与授权、撤销步骤见 [验收说明](../ACCEPTANCE.md)。应用代码部署本身具有应用数据访问能力，应保护本机私钥；新通道不提供数据库管理/迁移或OS配置权限。没有业务API或表结构变化，产品仍1.0.1未正式发布，数据库仍V7。


2026-10-28 云端交付：已通过电脑专用SSH通道部署 `uat-20261028-request-security-01`，取代 `uat-20261027-member-commission-01`。发布包SHA-256为 `22bee3dfe7821449b97c97dcfc20b1d45fe06c9f34ad6ba52085ef994fa51b70`；root worker确认上传哈希、current切换及健康UP。15项云端检查通过：用户端/后台200且入口JS及内容哈希匹配本地验收构建；API健康UP、no-store、匿名用户/员工会话401；H5登录缺少/伪造Origin均403，跨站元数据缺少可信Origin为403，可信Origin正常进入参数校验。真实微信/支付宝渠道仍disabled。没有创建测试订单、付款或注册用户。没有新增数据库迁移；产品仍1.0.1未正式发布。检查记录在 `artifacts/request-security-cloud-proof-20261028.json`；此前“尚未同步”的开发记录已由本次交付完成。

### 2026-10-31 开发记录

身份登记与加密存储、Bitmap预筛和唯一索引、成年或入驻下单规则、短信/密码登录注册分离、找回密码、注销账号；产品保持1.0.1未正式发布。验证通过：68项普通服务端测试（含独立迁移和密码重置并发回归）、9项验收HTTP测试、109项TypeScript测试及类型检查；普通HTTP/验收H5和小程序构建通过。DMS核验Flyway V8、7个用户新增字段、短信用途字段及证件唯一索引；云端实际验证未登记未入驻拦截、跳转实名页面和已入驻豁免，未提交真实证件或创建订单。

用户密码登录在Bcrypt验证后锁定用户，并用FOR UPDATE重新读取最新密码Hash；即使MySQL采用REPEATABLE READ，也不能在并发短信重置后凭旧密码签发新会话。对应并发回归已通过。

最终云端内部验收发布：`uat-20261031-user-identity-03`，2026-10-31 API健康UP；用户端/后台HTTPS均200，TLS校验通过，匿名身份资料接口401、恶意Origin403。产品仍1.0.1未正式发布。当前电脑4190/8443 SSH转发已恢复，安卓仍需保持原ConnectBot连接。

## 2026-11-02 本轮验证与交付记录

- 产品1.0.1，未正式发布；首次本地构建目标V9、当时云端V8；随后云端部署记录见下节，始终未执行真实收款、退款或银行转账。
- 前端113项测试、两端vue-tsc通过；HTTP H5、验收H5、小程序构建通过。小程序仅编译校验，不代表真机支付能力。
- 普通后端79项、验收后端9项测试通过；另6项钱包测试在H2连接池默认REPEATABLE_READ环境通过，业务资金事务显式READ_COMMITTED。不是已在RDS完成并发实测。
- 官方SDK临时RSA签名/AES-GCM通知测试通过，包括篡改、过期、错误AppID拒绝；真实商户联调尚未进行。
- 部署包 `artifacts/uat-20261102-wallet-01.tar.gz`（约44MiB）及SHA256已生成，含验收JAR及配套前端；机器可读验证记录 `artifacts/wallet-validation.json`。先执行V9管理员SQL再部署，未替换现有云端健康版本。
- 浏览器工具明确返回 `Local browser use is disabled in Work settings`，因此本轮未进行浏览器视觉验收，也未通过阿里云DMS执行DDL。

## 2026-11-02 云端钱包部署完成

- 内部验收部署 `uat-20261102-wallet-01`；产品版本仍为 **1.0.1，未正式发布**。本节更新此前“待部署/浏览器受阻”的状态。
- 原RDS实例的norman_acceptance库（MySQL 8.4.7）已新增7张InnoDB表，核验52个字段、10个唯一键、5个查询索引、3个资金CHECK；应用以原DML权限启动后Flyway登记到 **V9**。未回填历史收入，新钱包收入及提现表初始均为0行。
- 固定命令SSH部署上传SHA256与本地部署包一致，服务健康UP；已通过浏览器验证成员“我的钱包”、后台管理员登录及“钱包提现”工作台，页面无接口错误。
- 实际渠道查询确认wechat=false、alipay=false，仅内部acceptance模拟支付可用。没有产生真实收款、提现或银行转账；真实商户/服务号资料、短信及真实渠道联调仍待完成。
- 回归沿用同一已验证构建：前端113项、普通后端79项、验收后端9项通过，另6项H2可重复读连接池钱包用例通过。云端验收未伪造真实可提现资金；真实提现状态流转以隔离集成测试验证，未做银行实付联调。
- 验收截图：`artifacts/wallet-cloud-mobile.jpg`、`artifacts/wallet-cloud-admin.jpg`、`artifacts/wallet-cloud-schema.jpg`；部署与验证元数据见 `artifacts/wallet-validation.json`。
- 用户端 `http://127.0.0.1:4190/mobile/`、后台 `http://127.0.0.1:4190/admin/`；私下HTTPS预览仍使用已配置设备的SSH转发，不代表公网正式发布。两端维护文档与表字段字典已同步。

### 2026-11-27 Redis 接入

- 公共接单池可用 Redis 共享五秒候选订单 ID 缓存。支付、接单和售后事务提交后更新失效标记，较早的并发读取无法回填过期快照。服务端继续用 MySQL 校验接单资格和订单状态，缓存异常时回退到进程缓存和 MySQL。
- 默认关闭。验收与生产可通过环境变量分别配置私有地址和键前缀，数据库结构无需迁移。小程序在备案完成前仍用现有项目的 Mock 模式。
- 关闭 Redis 时，本地后端回归 86 项通过，另有 1 项 Redis 专用测试按条件跳过。开启 Redis 7.4.12 时，3 项集成测试通过，并确认了应用实际读取、写入和更新缓存。模拟 Redis 连接被拒绝时，2 项接单测试通过并记录了回退日志。验收版 9 项测试通过，JAR 构建完成。

### 2026-11-27 移除个人商品

商品目录仅提供平台在售商品。删除个人商品发布、上下架与本人目录接口；新订单只允许选择平台商品。历史订单、后台派单、原有支付尝试的回调和退款继续按原有快照处理。

服务端 89 项回归测试通过，按条件跳过 1 项 Redis 专用测试。验收版 9 项测试通过。旧接口拒绝写入、历史定向单保留以及已发起支付继续处理均已在本地验证。云端尚未部署。

### 2026-11-27 微信登录与虚拟支付沙箱

新增小程序 code 交换与微信内 H5 服务号 OAuth，独立配置 AppID。用户通过注册手机号短信授权绑定，按渠道和 AppID 查找身份。小程序签发用户 Bearer 会话，H5 签发既有用户 Cookie。H5 使用绑定浏览器且五分钟有效的一次性授权状态，回调固定跳回受信任站点，敏感凭据由服务端读取。

虚拟支付沙箱固定 `env=1`，用平台订单快照生成签名，查单核对单号、沙箱环境、渠道类型和金额。沙箱只签名和查询，正式交易与钱包的入账需要独立的现网接入。新增端点列在 [OpenAPI](../../server/openapi.json)。V11、真实微信登录和沙箱服务均未部署到云环境。

普通后端 100 项通过，按条件跳过 1 项 Redis 专用测试。验收后端 9 项通过。微信登录与虚拟支付专项使用模拟微信响应。

### 2026-11-27 手机号统一登录

小程序、H5 运营商认证及短信备用流程均在服务端验证号码归属，并按既有手机号 HMAC 唯一身份建立普通用户会话。首次成功创建普通用户，沿用已有手机号身份与加密规则，无数据库迁移。并发首次验证只保留一个用户。短信按用途、时效、尝试次数和消耗状态校验；微信与阿里云一次性凭证由对应渠道验证。H5 同源校验、速率限制、安全 Cookie 和已登录请求 CSRF 规则继续生效。

已有密码和微信绑定接口继续供账户安全与旧客户端使用。微信手机号和阿里云号码认证默认关闭，启用方式见[服务端配置](../SERVER.md#手机号登录配置)。产品版本保持 1.0.1。

后端构建共运行 109 项测试，108 项通过，1 项跳过。以本机 MySQL 和本地短信收件箱核验同账号登录、自动建号、验证码单次使用与跨来源拒绝。

### 2026-11-28 品牌更名

`GET /v1/club` 返回「君茂电竞」。目录在读取时统一此前使用的官方品牌名称，新订单按当前官方商品标题生成快照。历史订单快照保留。本记录覆盖 1.0.1 本地源码。

实际本机 API 返回新品牌和六款官方商品的新名称。后端测试 109 项通过，1 项 Redis 集成测试跳过。

### 2026-11-28 品牌名称更正

`GET /v1/club`、平台商品展示、新用户默认欢迎语和新支付描述使用「君茂竞技」。读取官方目录时兼容此前使用的品牌名称。

### 2026-11-30 微信内网页支付配置

增加普通商户 JSAPI 的环境变量映射，默认关闭。支付 OAuth 通过五分钟专用浏览器 Cookie 完成跨站返回，并保留数据库原会话的有效性校验。已有状态表继续保存摘要，无数据库迁移。本次准备未启用生产收款。

后端 114 项测试通过，1 项可选 Redis 集成测试跳过。测试覆盖无法携带原登录 Cookie 的授权回调、错浏览器、会话撤销、状态重放，以及已签名和篡改的通知。本机验证关闭渠道拒绝预支付，商户接口尚未联调。

### 2026-12-04 备案后移除 VPN 与 Redis+Nginx+RDS 架构准备

移除 `deploy/vpn/` 与公网 Nginx 中的员工后台 404 隔离段，管理后台统一迁移至同源路径 `/admin/home`；新增 `RedisRateLimiter` 原子固定窗口限流（Redis 不可达时自动熔断 5 秒回退至 MySQL `security_bucket`），调优 RDS HikariCP 连接池与 Tomcat 线程上限；放开 `GET /v1/products` 匿名只读以支持公网首页商品浏览，增加 `CLUB_ICP_BEIAN` 备案号配置并同步 `openapi.json`（移除历史 `/v1/auth/staff/verify`、补充 `/v1/players/events` SSE 定义）。产品版本保持 1.0.1，未正式发布。

### 2026-12-04 公网部署

- 部署号 `20261204-7838805`，使用 `7838805` 的普通 JAR 与 HTTP 模式 H5/后台，宿主机服务为 `norman-club.service`。Nginx 配置替换前保存维护站点副本，切换失败自动恢复该副本。首次部署时的公网主域为 `veteranclub.icu`，`www` 使用同一证书并跳转至该主域。旧 WireGuard 和员工网关已停用并备份配置。
- 沿用原私有 RDS，Flyway V10/V11 已成功登记。首次部署时 Redis、正式短信、微信登录与支付开关和后台任务执行器处于关闭状态。原验收服务已停用。
- 115 项后端测试通过，2 项按条件跳过。公网健康为 UP，匿名商品接口 200，匿名管理接口 401，外站 Origin 403，旧验收登录路径 404。后台真实账号未在本次验证中登录。

### 2026-12-04 公网来源切换至 www

公网 HTTPS 的 H5 路径为 `/`，管理后台路径为 `/home/admin`。这两个页面调用同域名下的 `/api/`，线上 `ALLOWED_ORIGINS` 已切换为 `https://www.veteranclub.icu`。用户和员工的会话 Cookie 仅发送给签发时的主机，原根域名登录的浏览器需在 `www` 重新登录。

网关和 API 已切换。原 Nginx 配置及后端环境文件备份于服务器的 `/etc/norman-club/before-www-VrqyqC/`。临时 API 在切换期间接流，现由 `norman-club.service` 在 `127.0.0.1:8092` 接流。公网健康检查返回 UP，新来源可读取 6 款商品，匿名管理接口返回 401，外站来源返回 403，验收登录接口返回 404。

### 2026-12-04 已验证手机号注册与支付渠道状态

用户网页恢复调用现有手机号注册接口。服务端通过手机号验证码或受信任的本机号码认证建号。未绑定微信的登录尝试引导回到手机号验证。绑定操作同时校验当前会话、本人注册手机验证码和微信授权身份；历史账号沿用原用户主键。

微信支付渠道列表中的 `enabled` 表示此时可以受理新付款。当商户凭据已配置而任务执行器暂停时，新的付款授权和支付尝试返回停用原因；已受理请求的幂等重试和已签名支付通知仍可按原流程处理。原有 JSAPI 实现、手机外部浏览器 H5 与电脑 Native 的接口、验收场景及各自开通状态见[账号与微信收银台设计](../ACCOUNT-CHECKOUT.md)。

同日部署 `20261204-account-entry`，主服务已切回 8092，Nginx 和应用服务运行正常。公网健康状态为 UP，匿名管理接口返回 401，外站来源返回 403，验收登录路径返回 404。该次部署时手机号和微信渠道接口均返回关闭状态，本次沿用 Flyway V11。后端测试 116 项通过、2 项按条件跳过。本次验证未产生真实短信、微信绑定或交易。

### 2026-12-05 号码认证短信赠送签名通道

`SMS_PROVIDER=aliyun-pnvs` 通过阿里云号码认证的 `SendSmsVerifyCode` 发送六位验证码。`ALIYUN_SMS_SIGN` 取当前账号的赠送签名，服务端按请求用途选取登录/注册、改密或验证绑定手机号模板。沿用原有验证码表、用途绑定、有效期、限额与行锁消费机制。专项后端测试 12 项通过，其中包括并发下同一码仅受理一次注册及跨用途拒绝。

生产服务已启用 `SMS_PROVIDER=aliyun-pnvs` 和 `ALIYUN_PHONE_H5_ENABLED=true`，短信采用赠送签名「恒创联众」。生产服务使用的 RAM 身份仅有 `dypns:SendSmsVerifyCode`、`dypns:GetAuthToken`、`dypns:GetPhoneWithToken` 三项权限。公网 `GET /api/v1/auth/phone/channels` 返回 `sms=true`、`h5=true`；通过公网 `POST /api/v1/auth/phone/h5/token` 已验证服务器向阿里云成功申请认证令牌。短信实际送达、运营商真机授权和取号仍待核验。H5 方案在中国移动网络最早于创建后的第二个工作日生效。

其他环境仍可使用短信服务自有签名通道或开发用本地收件箱。[服务端配置](../SERVER.md#短信配置)

公网 `GET /api/v1/auth/wechat/channels` 返回 H5 和小程序两项关闭。

### 2026-12-05 H5 与 Native 微信支付

微信支付 APIv3 普通商户收银台增加 `wechat_h5` 与 `wechat_native`，分别通过 `CLUB_WECHAT_H5_ENABLED`、`CLUB_WECHAT_NATIVE_ENABLED` 控制。两者均使用原订单金额、幂等键和签名通知路径，H5 下单从可信反向代理取得付款人 IP。仅 JSAPI 需要付款 OAuth。线上实单仍需逐渠道核准商户权限、配置公私钥并运行支付任务。

公网部署号为 `20261205-checkout`。共运行 127 项后端测试，125 项通过，2 项按条件跳过。三端微信支付代码已部署，商户配置仍关闭，未做真实收款。公网接口逐项返回三个微信支付渠道的关闭状态，健康为 UP，匿名管理接口返回 401。已在阿里云创建正式域名的 H5 号码认证方案并核对赠送短信签名。

### 2026-12-05 单独启用电脑 Native 扫码的条件

普通商户可用已认证的小程序 AppID 开通 Native。商户平台须显示 Native 已开通，并由商户和应用两侧完成该 AppID 的授权绑定。下单使用商户号与已绑定的 AppID，用户扫码时无需网页 OAuth、付款人 OpenID 或服务号 AppSecret。[微信支付接入准备](https://pay.weixin.qq.com/doc/v3/merchant/4015614538) · [Native 下单](https://pay.weixin.qq.com/doc/v3/merchant/4012791877)

使用公钥模式时，`CLUB_WECHAT_SERIAL` 与 `CLUB_WECHAT_PRIVATE_KEY_PATH` 对应商户 API 证书序列号及配套私钥，用于请求签名。`CLUB_WECHAT_PUBLIC_KEY_ID` 与 `CLUB_WECHAT_PUBLIC_KEY_PATH` 对应商户平台「账户中心 → API 安全 → 微信支付公钥」提供的 ID 及公钥，用于验签。启动校验要求 ID 以 `PUB_KEY_ID_` 开头、后接数字。`CLUB_WECHAT_API_KEY_FILE` 指向存放 32 字节 APIv3 密钥的文件，供通知解密。三个文件使用服务账号可读的绝对路径。[微信支付公钥验签](https://pay.weixin.qq.com/doc/v3/merchant/4013053249)

仅受理 Native 时，配置 `CLUB_WECHAT_NATIVE_ENABLED=true`、`CLUB_WECHAT_ENABLED=false`、`CLUB_WECHAT_H5_ENABLED=false`，填入 `CLUB_WECHAT_MERCHANT_ID` 与 `CLUB_WECHAT_APP_ID`，并将 `CLUB_WECHAT_ORIGIN` 和 `ALLOWED_ORIGINS` 对齐至公网 HTTPS 来源。网页微信登录开关独立配置。应用重启后从渠道列表查看 `wechat_native.enabled`；收款还要求任务执行器就绪。

启用 `JOBS_ENABLED=true` 会执行该库全部到期任务和租约到期的运行中任务。每分钟扫描全部已过期的未付款订单，每小时清理过期登录数据等记录。其他微信渠道的存量交易也可能被查单、关单或由已审核的退款任务发起退款。切换前可在业务库运行以下只读汇总，核对历史队列及订单范围。

```sql
SELECT type, state, COUNT(*) FROM background_task WHERE state IN ('pending', 'running', 'blocked', 'failed') GROUP BY type, state;
SELECT COUNT(*) AS expired_unpaid FROM club_order WHERE status = 'unpaid' AND expires_at <= UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3)) * 1000;
SELECT channel, status, COUNT(*) FROM payment_attempt WHERE status IN ('creating', 'pending', 'unknown') GROUP BY channel, status;
SELECT p.channel, COUNT(*) FROM refund_request r JOIN payment_attempt p ON p.id = r.payment_id WHERE r.status = 'processing' GROUP BY p.channel;
```

使用随机、符合格式且从未下单的商户订单号，向官方接口发起带商户签名的 `GET /v3/pay/transactions/out-trade-no/{out_trade_no}?mchid=...`，可检查连通性及请求鉴权返回，不会产生收款。该接口的入参没有 AppID，也不使用 APIv3 密钥。当前 Java SDK 0.2.17 对非 2xx 应答先抛业务异常；收到 `ORDER_NOT_EXIST` 后仍需独立验证微信响应签名，才能确认所配置公钥能验证该份报文。Native 权限和绑定关系分别核对商户平台，真实收款、通知解密及入账需单独验收。[商户订单号查单](https://pay.weixin.qq.com/doc/v3/merchant/4012791880)

本机支付网关、网页预支付和 OAuth 专项共 15 项通过，包含无服务号密钥的 Native 初始化、本地签名通知解密、公钥 ID 错配拒绝以及非法 ID 的启动拒绝。本次回归只使用临时生成的测试密钥。

### 2026-12-05 身份信息按账号独立填报

移除证件摘要和 Bitmap 查重。不同手机号账号可以各自填报同一身份证。姓名与证件仍加密，判龄、下单资格和本人脱敏读取沿用现有规则。接口加上 `userId` 及可选 `expectedUserId`，用于防止打开表单后切换登录账号时误写。新版同意说明仅适用于新提交。数据库沿用 Flyway V11，新记录的证件摘要留空。历史数据及部署顺序见[数据库手册](DATABASE.md#证件按账号独立填报)。产品继续使用 1.0.1。

Java 21 回归覆盖已有历史证件摘要时同证两新账号并发成功、同账号并发仅成功一次、跨账号读隔离、切换登录账号时无写入、旧版同意拒绝以及注销仅影响本人。

同日滚动部署至公网 `20261205-identity`，备用实例与主实例均完成健康检查，匿名访问身份接口返回 401。Flyway 沿用 V11。隔离的 Java 21 正式构建中 128 项测试通过、2 项按条件跳过，另有 9 项 HTTP 验收测试通过。线上验证未使用真实证件资料。

### 2026-12-05 服务号 JSAPI 与小程序 AppID 的电脑扫码支付

普通商户可为电脑 Native 单独设置 `CLUB_WECHAT_NATIVE_APP_ID`（Spring 配置 `club.wechat.native-app-id`）。留空时沿用原有 `CLUB_WECHAT_APP_ID`。JSAPI 网页 OAuth、付款 OpenID 和下单，以及手机外部浏览器 H5 下单，继续使用共享 AppID。Native 下单使用该渠道配置的 AppID。两个 AppID 均需完成与同一商户号的绑定。

收到签名通知后，服务端根据解密后的交易类型校验该渠道唯一的 AppID，再按商户订单号核对本地支付尝试、渠道、商户号和金额。主动查单按本地支付尝试的渠道判定 AppID。微信返回交易类型时也须与本地渠道一致。未付款查单可以缺少交易类型；成功入账要求交易类型明确。[Native 查单](https://pay.weixin.qq.com/doc/v3/merchant/4012791880) · [Native 支付成功通知](https://pay.weixin.qq.com/doc/v3/merchant/4012791882)

切换服务号时，先部署支持分渠道配置的后端，在共享 AppID 仍为原值时，将 **原 Native 下单 AppID** 填入 `CLUB_WECHAT_NATIVE_APP_ID` 并确认配置生效。再将 `CLUB_WECHAT_APP_ID` 和 JSAPI 对应的服务号密钥一起切到新服务号。若旧共享 AppID 曾受理 JSAPI 或 H5，应先核对这些渠道的未决交易。历史 Native 支付仍根据原渠道和已固定的 AppID 处理。此次只更新代码与配置示例，数据库沿用 Flyway V11。

隔离的 Java 21 构建中，普通后端 131 项测试通过、2 项按条件跳过，HTTP 验收测试 9 项通过。支付网关、网页预支付和 OAuth 的 18 项用例覆盖共享值回退、双 AppID 下单、跨渠道 AppID 拒绝、未付款查单省略交易类型及成功通知解密。

### 2026-12-05 商品管理、个人资料与指定招募

- 管理员通过 `GET /v1/admin/products` 查询平台商品（含下架），通过 `PATCH /v1/admin/products/{id}` 修改名称、说明、价格、护航任务或状态，实际变动写入审计。编辑与创建订单共用商品行锁。下架会停止该商品的新订单和待付订单的新付款尝试。已发起的付款、已付款订单和售后继续按原商品名、价格、任务和数量快照处理。
- `GET/PATCH /v1/account/profile` 按登录账号读取和写入。提交校验 `expectedUserId`，同步账号和成员的昵称。只有已批准且有专项资格的成员可编辑护航者介绍和独立头像。两类头像分别储存，输入限制为方形 JPEG、最长边 256px、原文件 20 KiB，服务端解码后重编码。账号关闭时清除头像与护航简介。
- `GET /v1/catalog/escorts` 按专项资格的游戏与服务类型筛选，详情和公开头像走独立只读路由。响应包含护航者活动所需公开字段。未批准、资格撤销或停用账号不再出现在公开目录。
- `POST /v1/orders` 可携带 `playerId` 与在售平台 `productId` 发起指定招募。创建和新发起付款均复核成员资格、接单开关以及非本人。忙碌成员可收到预约，仍须在有空时接单。已付指定招募进入该成员的定向列表。旧个人商品订单及已发起支付继续按快照查询与售后。
- 头像已纳入 Flyway V12。生产使用普通应用账号，先由 DBA 预建头像表，再部署后端并确认迁移登记，随后发布两端 UI。[数据库手册](DATABASE.md#v12-个人与护航头像)

### 2026-12-05 成年招募及成员搜索

身份接口的 `canOrder` 由已登记证件的成年状态决定，和入驻字段独立。创建订单、初次发起普通微信付款、微信网页支付授权及小程序测试付款均检查该资格。已受理的支付通知、查单和退款仍使用现有订单归属和快照。无需新增数据库迁移。

公开护航目录增加可选的 `query` 参数，最多 100 个字符，按昵称不区分大小写匹配，与游戏和招募类型过滤一并执行。成员资格和接单状态在创建指定订单与发起新付款时由服务端复核。

### 2026-12-05 公网部署 `d7e16fa`

- 备份原 RDS 业务库后预建头像表。生产主服务在 `8092` 接流并登记 Flyway V12，已核验头像表的主键和外键。`8093` 临时只读实例已退出，保留前一发布目录和网关配置副本。[数据库手册](DATABASE.md#v12-个人与护航头像)
- 使用 `20261205-d7e16fa` 的普通 JAR 和 HTTP 构建。公网健康为 UP，匿名商品和成员搜索返回 200，匿名管理及账号资料接口返回 401，外站来源返回 403，验收登录接口返回 404。
- 核验 Native 扫码、短信和本机号码认证仍为启用状态。微信网页登录、JSAPI、外部浏览器 H5 支付和支付宝仍为关闭状态。此次核对限于渠道状态与只读接口，未发起真实交易或短信。

### 2026-12-05 微信小程序原生请求

微信开发者工具可能给原生 `wx.request` 加上跨站 Fetch Metadata。配置 `WECHAT_LOGIN_MINI_APP_ID` 后，服务端识别来自该 AppID 的微信 Referer、原生客户端标记、用户会话范围及无浏览器 Origin 的组合。此通道只识别 Bearer 会话，后台接口、网页 Origin、CORS 和 Cookie CSRF 按原规则校验。AppID 是公开标识，配置此值无需开启微信授权登录或手机号授权。数据库沿用 Flyway V12。

- 发布包 `20261205-mini-domain` 已切换到公网。首次备用实例因发布目录权限不足未能启动，原主实例继续接流量。修正目录和 JAR 权限后完成切换。
- 验收时公网健康为 UP，小程序模拟器重新加载游戏、商品和可选成员。公网同时核验短信渠道可用，匿名会话、资料和实名接口返回 401，外站 Origin 返回 403，Native 扫码渠道已恢复启用。H5 与后台静态页面的校验摘要和切换前一致。此次未发送真实短信、创建订单或付款。

### 2026-12-05 服务号网页授权域名校验文件

- 将微信公众平台下载的原件部署到 `/var/www/junmao-wechat-verification`，生产 Nginx 为该文件单独提供 `www.veteranclub.icu` 根路径。HTTP 和 HTTPS 公网请求均直接返回 200 和 `text/plain`，响应与原件逐字节一致，API 健康为 UP。
- 文件已可供微信校验，公众号后台的网页授权域名保存结果和微信登录联调仍待确认。

### 2026-12-05 服务号网页微信登录与绑定配置上线

- 公网后端滚动启用服务号 H5 微信授权。AppSecret 由生产主机通过 systemd 加密保存并按服务挂载，网页登录与绑定共用服务号配置。部署使用现有 `20261205-mini-domain` JAR 和 Flyway V12。
- 公网验证微信授权入口返回 200，授权地址使用 `snsapi_base`、固定 HTTPS 回调和五分钟一次性状态。浏览器预授权 Cookie 设置 `Secure`、`HttpOnly` 和 `SameSite=Lax`。主实例已恢复接流量，API 健康为 UP，Native 渠道正常。需用微信真机验证平台授权回跳、首次手机号验证绑定和已绑定微信登录。JSAPI 和小程序支付保持待验状态。

### 2026-12-05 小程序金币支付（后端已部署，收款关闭）

- `wechat_virtual` 使用小程序微信身份、现网 OfferID 和 AppKey。服务端按订单人民币分金额及「1 金币＝1 元」核算整金币。发起及确认扣币需要本人小程序 Bearer 会话和新的 `wx.login` 凭据，OpenID 须与账号绑定一致。微信会话密钥只在请求期间用于签名。
- 微信金币余额由 `query_user_balance` 查询。余额不足时为差额生成独立充值单，用 `short_series_coin` 拉起微信充值。订单扣币由用户确认后调用 `currency_pay`。固定业务扣币单号用于重试，服务端确认扣币成功后更新招募订单。
- `GET/POST /v1/payments/wechat-virtual/push` 接收微信安全模式 JSON。校验签名、解密及核对 AppID 后，充值通知可触发现金充值查单。现金充值及现金退款和招募订单的扣币退款分别处理。金币订单支持整单退款，审核通过后由下单用户在小程序完成微信授权，后端通过 `cancel_currency_pay` 将金币退回余额。虚拟收入记为待渠道对账。
- 快到订单期限时暂停扣币重试。扣币仍待确认的订单保留原单号并进入财务核对，防止渠道已扣币的订单被自动关闭。
- 小程序现网渠道默认关闭。生产上线依次完成 V13、安全模式推送、使用现有 AppID 验证真机充值及扣币，以及核对订单和金币退款。[微信虚拟支付运营指南](https://developers.weixin.qq.com/community/minihome/doc/00002cf077cd4810fee42f4b865c01) · [微信虚拟支付技术文档](https://developers.weixin.qq.com/miniprogram/dev/platform-capabilities/business-capabilities/virtual-payment.html)
- Java 21 构建成功，160 项测试通过、2 项按条件跳过。本地覆盖金币签名、充值查单、扣币重试、整单退币限制、加密推送和待对账钱包。公网核对服务健康，JSAPI 和 Native 可用。首次从本地发起的小程序凭据预检返回微信错误码 `40164`。未执行真实资金交易。

### 2026-12-05 公网启用服务号 JSAPI 支付

经营方确认新服务号 AppID 已与商户号关联。公网后端沿用 `20261205-mini-domain` JAR，明确固定原 Native AppID，JSAPI 使用认证服务号 AppID 和已部署的加密凭据。滚动切换后 `wechat` 和 `wechat_native` 返回启用，API 健康为 UP。匿名支付授权返回 401，微信登录和号码认证读接口正常。真机付款、入账及退款待验收。

### 2026-12-05 公网部署 `8070915`

主服务已滚动切换至 `807091524ce79a0d5280f598154cb3b9fce9d021`。15:53:30（上海时间）的部署日志确认 Flyway V13 已登记，小程序金币收款关闭。公网 `/api/actuator/health` 返回 `UP`。备份与建表顺序见[数据库维护手册](DATABASE.md#v13-小程序金币支付)。

公网 `/api/v1/payments/channels` 显示，微信内 JSAPI（`wechat`）和电脑扫码（`wechat_native`）已启用，微信外直连 H5（`wechat_h5`）和小程序金币（`wechat_virtual`）均关闭。本次未执行真实付款、充值、扣币或退款。产品版本保持 **1.0.1，未正式发布**。

同日从生产服务器通过 TLS 调用微信 `stable_token` 接口成功，验证了该出口可使用现有小程序凭据取得令牌。生产应用尚未加载小程序 AppSecret，小程序支付回调与金币收款仍待配置和联调。

### 2026-12-05 小程序安全模式推送应答

充值通知 `xpay_coin_pay_notify` 和现金退款通知 `xpay_refund_notify` 在验签、解密和业务处理成功后返回 HTTP 200、`text/plain` 和正文 `success`。微信安全模式允许使用这个免加密的确认回包。签名错误、消息无效或业务处理失败时返回错误状态。[微信消息推送](https://developers.weixin.qq.com/miniprogram/dev/framework/server-ability/message-push.html) · [微信虚拟支付通知](https://developers.weixin.qq.com/miniprogram/dev/platform-capabilities/business-capabilities/virtual-payment.html)

### 2026-12-05 生产启用小程序登录和虚拟支付回调

16:32（上海时间），公网后端滚动切换至 `2a82dc3`，数据库沿用 Flyway V13。小程序 AppSecret、现网 AppKey 和两项消息推送凭据通过 systemd 加密保存并挂载到应用。小程序微信登录和绑定接口已启用，小程序手机号授权保持关闭。服务号网页授权、JSAPI 和 Native 扫码状态已复核。

微信公众平台供自建服务使用的入口为「开发 → 开发管理 → 消息推送」。生产地址为 `https://www.veteranclub.icu/api/v1/payments/wechat-virtual/push`，使用安全模式和 JSON。公网验证了正确签名的 GET 原样回显、错误签名返回 HTTP 403，以及加密 JSON 非交易通知返回 HTTP 200 和 `success`。微信后台提交结果及真实充值、扣币、退币待验收，生产金币收银仍关闭。配置值保存在项目所有者的私有配置文件中。[腾讯云开发自建回调说明](https://raw.githubusercontent.com/TencentCloudBase/CloudBase-AI-Toolkit/main/config/source/skills/cloudbase-wechat-integration/references/virtual-payment.md)

### 2026-12-05 公网开放小程序金币收银

项目所有者确认微信后台消息推送通过验证。16:41（上海时间），在同一后端构建 `2a82dc3` 上启用金币收银开关。公网按原小程序请求头验证 `wechat_virtual` 已启用，JSAPI、Native 和健康检查正常。匿名开单、扣币和退币请求均返回 HTTP 401，签名 GET 和加密非交易 POST 回调复测通过。

真机充值、扣币及退款仍待验收。需要暂停新收银时关闭 `WECHAT_VIRTUAL_CHECKOUT_ENABLED`，保留虚拟支付服务、回调和后台任务以处理已经发起的交易。此次沿用 Flyway V13，产品版本为 **1.0.1**。

### 2026-12-05 小程序钱包独立金币充值及银行卡核验

- `/v1/wallet/wechat-coins` 下提供 `GET /capability`、`POST /balance`、`GET/POST /recharges` 和 `GET /recharges/{id}`。要求本人小程序 Bearer 会话。查询真实余额及创建充值另需新的微信登录凭据，验证小程序 OpenID 与当前账号绑定一致。充值单使用显式请求号保证同一账号重试得到同一单号及金额。渠道开关沿用生产金币收银能力。
- `W` 单号标识钱包充值，由既有安全模式推送分流。现金充值和退款均向微信查证，确认状态记录于 V14，充值进入微信金币余额。独立充值没有招募订单、订单付款尝试或成员的可提现入账。发生需核对的退款时生成人工核对任务。
- H5 Cookie 会话和小程序 Bearer 会话共用 `GET /v1/wallet/bank/verification` 与 `POST /v1/wallet/bank/verified`。H5 写操作沿用现有来源及 CSRF 校验。确认账号密码、本人资料和用户明确同意后，将姓名、身份证号及银行卡号提交到阿里云 `BankMetaVerify`（`BANK_CARD_3_META`）。开户银行名称由用户选择。匹配后再次核对会话和原资料、加密保存并返回脱敏信息与 `verified`。渠道关闭、错误或不匹配时拒绝保存。
- 旧人工登记入口 `POST /v1/wallet/bank` 已停用。两端新提现统一要求已核验银行卡。历史提现按申请时的卡快照和原审核流程处理，旧请求可按原请求号重放。H5 订单继续走人民币微信支付，金币充值和扣币属于小程序链路。
- 阿里云银行卡核验默认关闭。部署时需开通三要素核验，使用获授 `yundun-cloudauth:BankMetaVerify` 的独立程序身份，配置 `ALIYUN_BANK_VERIFICATION_ENABLED` 和 `ALIYUN_BANK_VERIFICATION_CREDENTIALS_FILE`。后者指向由应用专用的 systemd 凭据文件，按 Java Properties 读取 `access_key_id` 和 `access_key_secret`。真实信息不进入日志或前端。[阿里云银行卡核验](https://help.aliyun.com/zh/id-verification/information-verification/developer-reference/bank-card-verification)

### 2026-12-05 公网启用钱包和银行卡三要素

17:50（上海时间），`20261205-wallet-bank-layout` 切流成功。备份后由临时数据库账号预建 V14/V15，主服务启动时登记两条 Flyway 迁移。阿里云专用 RAM 身份只获授 `yundun-cloudauth:BankMetaVerify`，应用通过 systemd 加密凭据加载，H5 与小程序共用核验能力。

生产发起格式校验探测，阿里云返回业务码 `401`（参数非法），与预期一致。公网健康正常，核验和小程序充值接口未经登录均返回 HTTP 401，原微信 JSAPI、Native、金币渠道及签名回调回显通过回归。真实持卡人核验、提现付款和钱包充值仍待业务验收。产品保持 **1.0.1，未正式发布**。

### 2026-12-05 成员目录、禁止接单和删除用户

- `GET /v1/admin/users` 提供有效普通用户目录，已关闭的账号从目录移除。管理员可通过 `PATCH /v1/admin/players/{id}` 设置 `available:false` 禁止成员再次接单，恢复时设为 `true`。抢单、加入协作以及直接分派沿用服务端的接单资格检查。
- `DELETE /v1/admin/users/{id}` 仅平台管理员可调用，要求工作人员会话、CSRF 和 `confirm:true`。关闭账号，撤销会话并解除登录及绑定身份，清理个人资料，保留历史订单、支付和账务。对还有未完成订单、售后、待确认交易、未结清收入或在途提现的账号拒绝删除。重复提交已删除的账号幂等成功。
- 新下单和用户发起退款与账号关闭按用户行锁协调。先完成的退款会阻止删除，先完成的删除会拦截尚在途的新退款申请。
- 23:58（上海时间），生产后端切换至 `20261205-members-admin-5cc7297`，数据库保持 V15。首次切换碰到只读阶段的删除探针预期错误，自动恢复旧版本。调整探针后重新切换并核验健康、微信 JSAPI/Native、微信推送回显以及删除和绑卡接口的匿名保护。Java 21 测试 178 项通过、2 项跳过，生产未删除用户或发起真实资金交易。

### 2026-12-06 小程序联系微信号及管理员成员详情

- `GET/POST /v1/account/wechat-contact` 要求本人小程序 Bearer 会话和当前 AppID 的真实微信绑定。微信公开账号由用户填写，联系微信号加密存入绑定身份，解绑或删除身份时随记录移除。小程序创建订单从该绑定记录读取联系微信号，未填或请求值与已存值不符时拒绝。H5 的选填联系方式和人民币支付逻辑保持原有流程。
- `GET /v1/admin/users/{id}/details` 仅管理员可调用，返回注册手机号、已保存的联系微信号及银行卡名称、尾号和核验状态。手机号和微信号仅展示于按需读取的弹窗，响应拒绝缓存，资料读取记内部审计。
- 旧 `/v1/admin/audit` 路径留给缓存中的旧后台，仅返回空列表。新后台也不展示概览动态。内部审计继续记录管理操作。
- 成员钱包的管理资格使用当前服务资格，已有真实收入或提现义务的账号沿用服务端资金处理检查。小程序金币接口独立于成员资格。
- 09:06（上海时间），生产服务切换至 `20261206-wechat-contact-df5f7d7`，确认 Flyway V16 成功，无失败迁移。Java 21 测试 181 项通过、2 项跳过。公网核对健康、微信 JSAPI 和 Native 渠道、签名回显及新资料接口的匿名访问限制。本次未发起支付或退款。

### 2026-12-06 小程序绑定时保存联系微信号

- `POST /v1/auth/wechat/mini-program/bind` 支持填写联系微信号并与登录绑定在同一事务保存。旧客户端可以省略微信号。已绑定用户可通过 `GET/POST /v1/account/wechat-contact` 查看和更新联系微信号。
- 首次绑定接受微信手机号授权凭证或注册手机短信验证码，两种凭证只提交一种。微信授权凭证由服务端兑换，并在绑定事务内核对授权手机号与当前账号注册手机号一致。不匹配或授权渠道不可用时可走短信。微信登录使用 OpenID，联系微信号由用户自行填写。
- 管理员成员详情接口新增 `wechatBound`，用于区分当前小程序未绑定和已绑定但未填写联系微信号的账号。

### 2026-12-06 订单列表数据库查询与状态事件流

- 订单列表对本次返回的最多 500 笔订单批量读取成员和时间线。只有含结算记录的列表才再查一批已付款分账。接单大厅复用已读取的成员档案和游戏资格。500 条未结算列表的关联查询从至少 1000 次降到 2 次。按原顺序生成订单、成员和时间线，联系方式仍仅向有权限的对象返回。
- `GET /v1/players/events` 的初次连接需要通过现有用户鉴权。服务端把鉴权结果保存在此次 Servlet 请求内，供 SSE 异步完成时读取。服务保持无状态，后续请求各自鉴权。

### 2026-12-06 运行诊断与容量基线

- 当前应用机为 2 vCPU、4 GiB，JVM 最大堆 768 MiB，systemd 进程内存上限 1400 MiB。应用默认数据库连接池上限 16，Tomcat 线程上限 80。独立 RDS MySQL 8.4 基础版为 2 vCPU、4 GiB，Redis 未启用。
- 过去 24 小时的核对中，未观察到 OOM、数据库连接池等待超时或锁等待超时。应用机五分钟平均 CPU 的 P95 为 5.48%，RDS CPU 峰值 0.85%。Nginx 在 08:49 记录两次状态事件流提前关闭，两次都与 Tomcat 的异步鉴权异常对应。旧代码用相同测试可复现，修复后真实 Tomcat 测试正常结束事件流。
- 2026-10-25 私有验收报告记录 100 个模拟前台访客，每 30 秒访问 3 个接口，65.05 秒内完成 651 次请求，10.01 QPS，P95 为 111.14 ms，零错误。现有小程序还包含每 5 秒的状态回退查询及页面轮询，100 个前台设备的轮询量估计约 26–46 API QPS，另加用户操作。RDS SQL QPS、单 IP 的网关限流和整站业务 API QPS 分开计算。生产最大持续 QPS 尚未经过混合场景压测。
- 本地隔离 H2 搭配新版 JAR，首页四个公开读接口在 240 QPS 档位运行 10 秒，2400 次请求全部成功，P95 为 1.72 ms。该测试未经过公网、RDS、已登录订单及真实支付。
- 09:36（上海时间），新版服务 `20261206-wechat-contact-performance-5b2e176` 已切换公网，Flyway 为 V16。微信手机号授权渠道已启用，短信仍可用。确认服务健康、匿名访问保护及原微信支付渠道和签名回显。Java 21 全量测试 185 项通过、2 项跳过，微信真机授权待实测。

### 2026-12-06 自动处理已审核退款与新增商品

- 审核同意后，金币和普通微信退款均进入服务端退款任务。金币退回原付款微信账户，需满足原单身份、金额与微信会话签名。原付款会话凭据最多保留 24 小时，只加密缓存于当前服务进程，由微信判断实际有效期。凭据缺失、过期或进程重启后，小程序正常恢复时静默补充。通过 `GET/POST /v1/payments/wechat-virtual/refund-session` 检查和恢复，仅接受本人小程序 Bearer 会话。
- 服务端核对金额与原单一致，并在微信确认成功且返回匹配退款单号后入账。渠道结果不明时保留处理中，并写入已有 `VIRTUAL_REFUND_REVIEW` 任务供财务核对。微信明确允许重试时保持原退款单号和参数。该流程与小程序金币充值现金退款独立。[微信代币支付退款](https://developers.weixin.qq.com/miniprogram/dev/server/API/VirtualPayment/api_cancel_currency_pay)
- 管理员可通过 `POST /v1/admin/products` 创建平台商品。游戏和服务类型来自目录，单价按整数分传输，新商品须为整元。护航商品必填任务，组队商品不填写任务。服务端默认下架。同一管理员重试同一保存请求返回同一商品，写入一次新增审计。
- 10:06（上海时间），生产切换至 `20261206-refund-products-630dcb5`，沿用 Flyway V16。Java 21 测试 190 项通过、2 项跳过。公网核对服务与渠道状态、新接口的匿名访问保护及微信签名回显。本次退款验收使用模拟渠道。

### 2026-12-06 一小时自动确认与钱包入账

- 提交服务完成时写入订单事件，并在同一事务创建 `AUTO_CONFIRM_ORDER` 任务，到期时间为提交时间加 1 小时。订单响应在待确认时提供 `autoConfirmAt`。旧待确认订单从已有完成事件恢复，缺少事件的历史订单不自动确认。待审核售后、退款处理中暂停，解冻后按原截止时间恢复。
- 手动和自动确认均锁定订单行，在同一事务更新完成状态、释放占单并记账。统一使用原订单的成员与费率快照。售后冻结及已确认退款仍按原规则调整收益。
- 钱包返回的 `balance` 是 `pending + available`，表示已入账的人民币余额。钱包查询的锁定提现金额和已付款金额有独立字段。小程序金币付款的成员报酬首次记为 `virtualPending`，待渠道对账时不可提现。
- 10:18（上海时间），生产切换至 `20261206-auto-confirm-wallet-7107c45`，沿用 Flyway V16。Java 21 测试 193 项通过、2 项跳过。核对公网健康、支付渠道及 H5 与后台构建资源。

### 2026-12-06 微信虚拟支付到账核验与成员收入解锁

- 订单完成后后台执行 `VIRTUAL_SETTLEMENT`，自动向微信现网查询原付款人可匹配的现金充值单。仅采用微信明确返回结算成功、身份、金额和原充值流水均匹配的记录。可分配额为微信剩余实收扣除渠道费用后的人民币金额。待渠道结算、资金不足或凭证缺失时保留待对账状态并重新核对。[微信虚拟支付现金查单](https://developers.weixin.qq.com/miniprogram/dev/server/API/VirtualPayment/api_query_order)
- 独立任务队列使用数据库租约，未取得足额结算凭证时大约每 30 分钟重查。历史订单缺少同付款身份的本地充值来源时，按付款日前 30 天至当日查询微信普通虚拟支付导出，只提取付款身份完全匹配的充值单号。每笔仍需单独向微信确认结算及净额。原单已在本地登记退款或待复核时不能通过历史导出释放。导出仅在内存处理。[微信下载支付订单](https://developers.weixin.qq.com/miniprogram/dev/server/API/VirtualPayment/api_start_download_order)
- 管理员和财务通过 `GET /v1/admin/wallet/virtual-settlement` 查看只读结算凭证与待对账订单。放款资格由原订单、会员钱包和渠道资金状态决定，凭证必须与原小程序、OfferID 和付款微信身份相符，且充值早于金币扣减。
- 足额且无在途售后时，在同一事务登记整笔订单的资金分配、将已存在的成员收入从 `virtual_pending` 转为 `real`，并记录对账明细。允许同一订单由多笔凭证覆盖，各凭证累计分配不超过实收净额。沿用订单原先默认 24 小时的提现等待期及绑卡、提现审核流程。后续退款冲减已归类收入并保留分配历史。自动对账调用微信现金查单接口，H5 人民币收款和小程序金币余额维持各自的支付链路。
- 10:49（上海时间），公网切换至 `20261206-virtual-settlement-c24286e`，Flyway V17 校验成功。核对公网健康、前端构建资源、微信支付渠道及对账页面鉴权。Java 21 回归 209 项通过、2 项跳过。生产历史现金充值的微信查单验证了待结算分支，待处理订单已进入自动重查队列。足额释放和并发分配在隔离环境验证。

### 2026-12-06 管理后台钱包收益总览

- `GET /v1/admin/wallet/overview?page=1` 仅供管理员和财务读取。每页最多 20 条打手资金明细，汇总金额涵盖所有匹配记录。接口返回金额单位为整数分。
- 平台收益从已完成订单的实际微信收款扣除确认退款和已确认的打手报酬，只统计订单关联的正式支付单。平台收益金额采用扣除支付手续费前的计算口径。模拟记录独立。
- 打手余额汇总人民币未提现及待渠道对账的已记账报酬。提现中和已提现取钱包实际冻结和已付款金额。查询保留有收入记录的历史成员，返回会员标识和展示名。原提现审批、付款及渠道对账接口沿用，数据库结构保持 Flyway V17。
- Java 21 回归 210 项通过、2 项跳过。资金总览集成测试覆盖权限、重复付款、部分退款、待对账收入、提现状态和分页汇总。
- 14:47（上海时间），生产切换至 `20261206-wallet-finance-444a723`，以保护写入的方式切换，Flyway V17 校验通过。核对公网服务健康、支付渠道和收益总览鉴权。

### 2026-12-06 金币订单 T+3 与模拟提现自动验收

- 买家确认或系统到期确认完成时，金币订单以服务端记录的 `finishedAt` 起算 3 天（72 小时）。服务端从订单完成即开始自动对账。实际微信结算核验足额、期限届满且没有售后暂停时，对应报酬才可提现。普通 H5 微信支付订单沿用 `club.wallet-hold-hours` 配置，默认 24 小时。[微信虚拟支付结算说明](https://developers.weixin.qq.com/miniprogram/dev/platform-capabilities/business-capabilities/virtual-payment.html)
- `GET /v1/wallet` 通过 `virtualHoldDays` 返回金币订单的等待规则，`holdHours` 继续表示普通微信支付时长。`virtualHolding` 是 `pending` 中已核验渠道资金但仍待解冻的金币报酬。对账管理接口的 `withdrawableAt` 是最早可提现时间，并受后续结算结果约束。Flyway V18 针对原始收款可追溯的历史金币收入调整最早可提现时间。
- 模拟提现由隔离集成测试通过现有接口自动完成审核、进入付款处理和登记模拟到账，复核重复登记的幂等性。生产提现登记需要实际银行流水和到账确认。
- Java 21 回归 212 项通过、2 项跳过。测试覆盖微信凭证先到、时限先到、恰好满 72 小时、提现冻结和重复登记。21:13（上海时间）公网切换至 `20261206-wallet-t3-cc24452`，服务健康、支付渠道和后台接口鉴权验证通过。

### 2026-12-06 普通微信订单确认后可提现

- 已核验实付的普通微信订单（JSAPI、H5、Native），由买家确认或系统到期确认完成后，报酬立即进入可提现余额。成员提交服务完成后，仍须等待买家确认或一小时自动确认。售后处理中继续暂停提现，发起提现仍须核验绑定银行卡并通过原有金额和身份校验。
- `GET /v1/wallet` 的 `holdHours` 保留兼容字段并返回 0，代替此前的普通支付等待期配置 `club.wallet-hold-hours`。金币订单继续独立执行满 3 天及微信结算核验条件。V19 调整既有正式普通微信收入的最早提现时间。提现审核与实际银行到账登记沿用原流程。
- Java 21 回归 215 项通过、2 项跳过，覆盖买家确认、到期自动确认、售后暂停、银行卡核验和金币订单解冻条件。21:53（上海时间）公网切换至 `20261206-wallet-direct-2659189`，健康、支付渠道及后台鉴权均通过。以只读方式复核既有普通微信收入按确认时间可提现。

### 2026-12-06 微信零钱提现与额度内拆单（已于 2026-12-07 移除）

- `GET /v1/wallet/wechat-withdrawal` 提供出款开关、本人小程序微信绑定、收款授权和分单位限额。`POST /v1/wallet/wechat-withdrawal/authorize` 仅小程序 Bearer 成员可发起原生收款授权，授权通知经服务端验签解密并匹配 AppID、收款人和原单。`POST /v1/wallet/wechat-withdrawal/requests` 接受 H5 或小程序的已授权成员，使用原有可提现金额、密码、幂等请求号和入账分配约束。
- 独立的 `CLUB_WECHAT_TRANSFER_*` 出款配置默认关闭。出款商户、商户已绑定的小程序 AppID、凭据和运营账户额度独立指定。普通微信收款和小程序虚拟支付按自己的入款配置结算。零钱出款须获批「佣金报酬」场景（1005），配好可信 HTTPS 授权通知，并验证实际授权、查单和到账。[微信商家转账接入](https://pay.wechatpay.cn/doc/v3/merchant/4013740645) · [佣金报酬场景](https://pay.wechatpay.cn/doc/v3/merchant/4013774590)
- 财务审核后，任务按北京时间核算单笔限额、收款人累计日限额及本系统的商户累计日限额。默认分别为 200 元、200 元和 5,000 元，调整值须符合微信实际批准的额度。余额超过当日可付额度时余款顺延。每次转账使用持久化的商户单号，状态未知先查原单，累计确认到账后才把整笔申请标为已付款。明确失败时只退回未付款项，已到账部分继续记账。[微信转账额度](https://pay.wechatpay.cn/doc/v3/merchant/4013747667)
- 变更出款商户或 AppID 前应核对尚在处理的原出款单。出款申请保存原商户及收款授权，任务按该身份执行。开发和回归在隔离环境完成，生产开通和真实付款验收单独进行。
- Java 21 回归 225 项通过、2 项按条件跳过。专项覆盖商户凭据隔离、授权通知、实名加密、不同申请共用日限额、部分失败和未知状态按原单查验。账号关闭清除零钱收款授权申请资料，保留已完成的出款关联记录。
- 23:09（上海时间），服务端切换至 `20261206-wallet-cashout-4dbedab`，Flyway V20 登记成功。根据所有者确认的商家转账权限配置专用出款商户，核对了生效的 AppID 和限额、授权通知验签入口、普通微信 JSAPI 与 Native 状态、虚拟支付状态。部署期间无已创建的零钱出款申请，真实授权及到账仍待首笔业务核验。

### 2026-12-07 移除微信零钱提现与商家转账出款

- 所有者决定不通过微信商家转账向成员付报酬、实现平台抽佣，移除 2026-12-06 加入的微信零钱提现。删除了 `GET /v1/wallet/wechat-withdrawal`、`POST /v1/wallet/wechat-withdrawal/authorize`、`POST /v1/wallet/wechat-withdrawal/requests` 和收款授权通知入口，以及商家转账客户端、凭据、网关、出款任务、零钱提现服务和 Mapper。`CLUB_WECHAT_TRANSFER_*` 配置项不再读取，生产环境文件里的对应变量和出款商户凭据可以在部署后移除。`server/openapi.json` 已同步。
- 提现恢复为只走银行卡：申请时保存银行卡快照，按 pending→approved→processing→paid 由财务人工办理。银行卡核验开关不再受零钱出款开关影响。成员抽佣比例、收入记账和金币订单、普通微信订单的解冻规则不变。账号关闭不再处理零钱授权记录。
- 数据库对应 Flyway V21（见数据库手册）。发布时必须先确认生产没有零钱出款单，再执行 V21 DDL，最后部署新版后端。2026-12-07 14:48（上海时间），生产切换至 `20261207-bank-wechat-profile-4c92d17`（drop-in `99-zg-bank-wechat-profile.conf`，已去掉全部 `--club.wechat-transfer.*` 参数，保持 `--club.bank-verification.enabled=true`），Flyway V21 与 V22 登记成功。公网核验健康 UP、微信支付渠道（JSAPI/Native/虚拟支付）、手机号/微信登录渠道、银行卡核验与微信资料接口鉴权均正常。
- 验证：Java 21 回归 221 项通过、2 项按条件跳过，包含 V21 迁移专项测试。前端类型检查和 151 项测试通过。

### 2026-12-07 小程序绑定当前微信改为头像昵称

- `POST /v1/auth/wechat/mini-program/bind` 不再接受 `contactWechat`，改为可选的 `nickname`（1～32 字）和 `avatar`（与个人头像同规则的方形 JPEG data URL，不超过 20 KiB）。昵称加密、头像原样存入当前小程序绑定身份，和绑定在同一事务提交。手机号验证仍二选一：微信手机号授权，或注册手机号的 `bind-wechat` 短信。微信不提供微信号的接口，服务端只通过一次性 code 取得 OpenID。
- `GET/POST /v1/account/wechat-contact` 换成 `GET/POST /v1/account/wechat-profile`，要求本人小程序 Bearer 会话和当前 AppID 的真实绑定。GET 返回 `nickname` 和 `avatar`；POST 接受 `nickname` 和可选的 `avatar`，省略头像时保留原头像。
- 下单（`POST /v1/orders`）不再要求小程序账号先保存联系微信号，也不再改用绑定时保存的号码。小程序和 H5 一样，`contactWechat` 选填，最长 64 字符，加密存入订单联系快照。已有订单的联系快照不变。
- 管理员成员详情新增 `wechatNickname`；`contactWechat` 只用于显示 2026-12-07 前填写的历史微信号。`OrderService` 不再依赖 `WechatLoginService`。
- 数据库对应 Flyway V22（见数据库手册），需要先于新版后端执行。
- 验证：Java 21 回归 221 项通过、2 项按条件跳过。专项覆盖绑定时保存和加密昵称、头像格式校验、未绑定返回 409、H5 会话返回 403、只改昵称时保留头像、小程序不带微信号也能下单。

### 2026-12-07 微信绑定同步平台头像昵称与账号默认微信号（V23）

- 小程序绑定（`POST /v1/auth/wechat/mini-program/bind`）和更新微信资料（`POST /v1/account/wechat-profile`）提交的 `nickname`（1～32 字）和 `avatar`（方形 JPEG）除了写入微信绑定记录，同时在同一事务写入平台账号资料（`club_user.name`、`account_avatar.user_jpeg`，若为入驻护航者则同步 `service_profile.name` 并刷新在线目录缓存）；`wechat-profile` 允许只更新其中一项。
- 微信内 H5 绑定（`POST /v1/auth/wechat/h5/bind`）改为请求 `snsapi_userinfo` 作用域；授权回调（`GET /v1/auth/wechat/h5/callback`）通过微信 `/sns/userinfo` 拉取昵称和头像（仅允许 `thirdwx.qlogo.cn`/`wx.qlogo.cn`，并裁剪缩放为 192px 方形 JPEG），同步写入绑定记录与平台账号资料。拉取失败不阻断绑定。
- 个人资料接口（`GET/PATCH /v1/account/profile`）新增 `defaultWechat`（0～64 字，AES-GCM 加密存于 `club_user.default_wechat_cipher`，空字符串清空；注销账号时清空）。下单接口（`POST /v1/orders`）在未传入 `contactWechat` 字段时自动回落使用用户的 `defaultWechat`。
- 数据库对应 Flyway V23（见数据库手册）。`server/openapi.json` 已同步。
- 验证：Java 21 回归 221 项通过、2 项按条件跳过（含小程序/H5 绑定同步平台头像昵称、默认微信号加密存储与下单默认值/覆盖用例）。2026-12-07 15:42（上海时间），生产切换至 `20261207-wechat-bind-profile-e47ba68`（drop-in `99-zh-wechat-bind-profile.conf`），Flyway V23 登记成功。公网核验健康 UP，支付、登录渠道以及 `/v1/account/profile`、`/v1/account/wechat-profile`、`/v1/wallet/bank/verification` 鉴权均正常。

### 2026-12-07 小程序客服引导接口与打手微信收款码提现（V24）

- **小程序官方客服引导接口**：匿名只读接口 `GET /v1/auth/wechat/customer-service` 与 `GET /v1/auth/wechat/customer-service/qrcode`（按 IP 各限流 30 次/分钟）改为引导至「君茂竞技」微信小程序客服承接页（`pages/flow/index?kind=help`，小程序内通过原生 `open-type="contact"` 打开官方客服会话）。启用 `club.wechat-login.mini-enabled` 且小程序已有线上正式版时，每次请求生成单用户 `miniUrlLink`（`/wxa/generate_urllink`）并缓存小程序码（`/wxa/getwxacodeunlimit`，`scene=help`，缓存 6 小时、负缓存 5 分钟）；小程序未发布正式版前优雅降级返回 `qrCodeAvailable=false`。
- **后台配置打手微信收款二维码与提现到微信**：
  - `GET /v1/admin/users/{id}/details`（仅 `admin`）新增 `isPlayer`、`wechatPayeeQr`、`wechatPayeeQrUpdatedAt`；新增 `POST /v1/admin/users/{id}/wechat-payee-qr`（仅 `admin`），仅允许为已入驻打手上传或移除收款二维码。`PayeeQrImage` 校验 JPG/PNG（原始不超过 44 KiB、宽高 32～960 像素），保持原图长宽比重新编码为无元数据的 RGB JPEG（不超过 48 KiB）存入 `member_wechat_payee_qr`。账号注销或删除时自动清理 `member_wechat_payee_qr`。
  - `GET /v1/wallet` 新增布尔字段 `wechatQrConfigured`（不向用户端下发二维码图片字节，也不提供任何用户端上传/开通接口）。
  - `POST /v1/wallet/withdrawals` 新增可选 `channel`（默认 `bank`，可选 `wechat_qr`）。当 `channel='wechat_qr'` 时无需绑定银行卡，校验该打手已在后台配置收款二维码（未配置返回 409），原子冻结可提现余额并将当前收款码字节快照写入 `withdrawal_wechat_qr`，后续后台更换或移除打手收款码不影响已提交提现单。
  - `POST /v1/admin/withdrawals/{id}/bank`（`admin`/`finance` 验证登录密码并记录审计）在 `channel='wechat_qr'` 时返回该笔提现的 `qrCode` 快照供财务扫码人工转账，转账完成后沿用 `paid` 动作登记唯一微信转账单号。
- 数据库对应 Flyway V24（见数据库手册），`server/openapi.json` 已同步。
- 验证：Java 21 回归 223 项通过、2 项按条件跳过（含 V24 迁移兼容、后台打手收款码长宽比保持重编码、打手无银行卡提现到微信、收款码快照锁定与财务核对结清用例）。2026-12-07 22:28（上海时间），生产在 RDS 手工快照 `3267532123` 完成后切换至 `20261207-wechat-payee-qr-c8e92f1`（drop-in `99-zj-wechat-payee-qr.conf`），Flyway V24 迁移登记成功。公网核验健康 UP、登录与支付渠道、客服接口与管理后台收款码接口鉴权均正常。


### 2026-12-07 管理后台免二次账密/说明、仪表盘待办聚合与提现三态精简（V25）

- **三态提现状态机与免密码/免说明**：
  - `WalletService` 将提现状态机精简为 `pending`（待付款）→ `paid`（已付款）或 `rejected`（已拒绝）；移除 `approve`、`start`、`not-paid` 与用户端 `cancel`（`POST /v1/wallet/withdrawals/{id}/cancel` 返回 409）。
  - 管理员/财务调用 `POST /v1/admin/withdrawals/{id}/bank` 查看银行卡或微信收款码快照、调用 `POST /v1/admin/withdrawals/{id}/paid` 或 `reject` 时，已由后台员工会话 Cookie + CSRF 鉴权并保留审计日志，不再要求请求体提供管理员密码、`note`、`reference` 或 `confirm`。
- **后台其余操作取消必填说明**：
  - `OrderService` 改派（`assign`）与退款审核（`review-refund`）、`CatalogService` 入驻审核不通过（`rejected`）不再强制要求 `reason`/`note`（保留可选透传）。
- **仪表盘待办聚合**：
  - `GET /v1/admin/dashboard` 新增返回 `pendingApplications`（待审入驻申请数）与 `pendingWithdrawals`（待付款提现数），供管理后台轮询刷新全站待办红点气泡。
- 数据库对应 Flyway **V25**（见数据库手册），`server/openapi.json` 已同步。
- 验证：Java 21 回归 226 项通过、2 项按条件跳过（含 V25 状态归并幂等迁移与免密免说明三态提现用例）。2026-12-08 09:57（上海时间），生产在 RDS 手工快照 `3268163499` 完成后切换至 `20261208-admin-withdrawals-323e4a6`（drop-in `99-zk-admin-withdrawals.conf`），Flyway V25 迁移登记成功（耗时 0.056s），公网健康检查与接口鉴权均正常。


### 2026-12-08 管理后台只读访客角色 `viewer`（V26）

- `StaffService` 与数据库 `ck_staff_role` 约束新增 `viewer` 角色。
- `viewer` 仅允许调用管理后台只读查询接口（`GET /v1/admin/dashboard`、`GET /v1/orders?scope=all`、`GET /v1/admin/products`、`GET /v1/admin/users`、`GET /v1/applications`、`GET /v1/admin/wallet/overview`、`GET /v1/admin/wallet/virtual-settlement`、`GET /v1/admin/withdrawals`）；所有写操作及敏感详情接口（`GET /v1/admin/users/{id}/details`、`POST /v1/admin/withdrawals/{id}/bank`、提现付款/拒绝、派单/退款/入驻审核/商品与成员修改/员工管理等）均返回 `403`。
- 数据库对应 Flyway **V26**。2026-12-08 14:40（上海时间），生产在 RDS 手工快照 `3268405029` 完成后切换至 `20261208-viewer-role-1ee3acf`（drop-in `99-zl-viewer-role.conf`），Flyway V26 迁移登记成功（耗时 0.090s），Java 21 回归 227 项通过、2 项按条件跳过，线上只读账号浏览接口（200）与写操作拒绝（403）核验通过。


### 2026-12-09 微信虚拟支付结算核验通过即解冻可提现（V27）

- 移除虚拟支付订单确认完成后的额外 `72 小时（T+3）` 平台冻结期：
  - `WalletService.credit` 将虚拟支付收入的 `release_at` 直接设为 `order.finishedAt`（此前为 `finishedAt + 3 天`），收入在微信结算核验通过前仍停留在 `fund_mode='virtual_pending'`（不可提现）。
  - `WalletMapper.releaseVirtualIncome` 在微信虚拟支付接口确认结算（`status=4, sett_state=2`）并将 `fund_mode` 切换为 `'real'` 时，同步将 `release_at` 收敛至 `LEAST(release_at, now)`，使报酬**对账通过后立即变为可提现（`available`）**。
- 数据库对应 Flyway **V27**（[`V27__Release_verified_virtual_income.sql`](../../server/src/main/resources/db/migration/V27__Release_verified_virtual_income.sql)），同步清理既有虚拟支付记录的额外 3 天延后时间。
- 验证与部署：Java 21 回归 227 项通过、2 项按条件跳过，前端 155 项单测与两端类型检查通过。2026-12-09 15:50（上海时间），生产在 RDS 手工快照 `3269757250` 完成后切换至 `20261209-virtual-instant-225e656`（drop-in `99-zm-virtual-instant.conf`），Flyway V27 迁移登记成功（耗时 0.068s），Nginx 静态资源同步切换并通过公网 SHA-256 与 `/api/v1/admin/wallet/virtual-settlement` 核验（返回 `holdHours=0`、`virtualHoldDays=0`）。产品版本仍为 **1.0.1，未正式发布**。
