# 君茂竞技 · 后端维护手册

当前源码的品牌为「君茂竞技」（Junmao Esports）。品牌配置、官方商品展示、新用户默认欢迎语和新支付交易描述使用当前名称。

2026-11-27 本地代码已接入可选 Redis，阿里云部署尚未启用。见 [Redis 接入](../SERVER.md#接入-redis)。

2026-11-26 本地改名：`GET /v1/club`、新账户欢迎文案和微信收银台新交易描述使用「君茂部落」。旧官方商品由目录接口以新名称展示，新订单使用当前展示标题生成快照，历史快照保留。改名没有新增数据库迁移，云端验收环境仍运行原部署版本。

| 项目 | 当前基线 |
|---|---|
| 产品版本 | **1.0.1**，前后端共用起始版本 |
| 发布状态 | **未正式发布**；云端部署是内部验收 |
| 核对日期 / 初始源码基线 | 2026-11-28（品牌名称更正），Asia/Shanghai / `33695dc` |
| 数据库结构 | Flyway **V9**，2026-11-02云端已核验；迁移编号和产品版本独立 |
| 配套手册 | [前端：页面与入口](FRONTEND.md) · [数据库：表与字段](DATABASE.md) |

## 2026-12-04 备案后移除 VPN 与 Redis+Nginx+RDS 生产架构准备（1.0.1，未正式发布）

- 移除仓库中的 `deploy/vpn/` WireGuard 网关脚本及 [deploy/nginx.conf](../../deploy/nginx.conf) 中的后台/员工会话 404 拦截规则；管理后台统一由同源 HTTPS 路径 `/admin/home` 承载，继续由后端员工密码、会话闲置超时、CSRF、登录限流与 IP 封禁保护。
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
| `GET /v1/account/identity` | 本人脱敏身份填报状态，`adult/onboarded/canOrder`；永远不返回明文姓名和证件；当前`verification=not_verified` |
| `POST /v1/account/identity` | 姓名、18位证件、同意及说明版本；10次/用户/日；格式/校验码/严格日期检查；<14岁不保存；一次提交后只能联系客服处理修改 |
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

密码至少8位并含字母与数字，UTF-8最多72字节，使用现有Bcrypt12编码器。旧用户密码为NULL，不设置共享初始密码。对外用户目录/会话映射不包含密码Hash、身份密文或查重Hash。

按所有者确认，**下单/创建支付允许：平台已批准且有有效入驻资格，或者填报身份证年龄满18岁**。已知未成年但已入驻也适用所有者选择的豁免规则；这是产品准入规则，不是权威实名或法律合规结论。普通用户缺资料/未成年被403拒绝，浏览、查看旧订单、退款等既有权益不受此下单门槛影响。中国时区按出生日期动态计算，不持久化容易过期的成年标记。付款渠道回调不会因年龄状态改变而丢弃实际资金结果。

证件和真实姓名采用现有AES-GCM加密存入club_user，证件规范化（大写X）后用专用前缀HMAC-SHA256作唯一查重键。Bitmap采用固定2^22位（512KiB/进程）、4个位位置的Bloom预筛，首用从数据库分页重建，阳性再查精确Hash；数据库唯一索引是并发/其他实例/缓存滞后的最终保障。位图碰撞不直接拒绝，注销不清位避免影响其他用户，只留下可接受的假阳性；重启重建。没有匿名身份证存在性查询、免费验真接口或人脸采集。

注销将旧用户标记disabled及closed_at，撤销会话，解除登录身份，清密码/身份密文/Hash/同意记录，停用档案、商品及资格，结束待审申请；保留旧用户ID、历史订单/资金/审计关联。手机号与证件可由新账号重新登记。后台不能重新启用已注销账号。真实短信仍未配置，验收账号没有真实手机号，不能用演示身份绕过短信重置/注销。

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
| 部署 | 原阿里云轻量服务器已原地升为 2 核 4GB；API 和 Nginx 本机监听，通过 SSH 隧道验收 |
| 数据库 | 独立 RDS `norman_acceptance`；应用使用普通账号 `norman_service`，TLS 校验证书与主机名 |
| 数据库管理 | DMS 是查表和执行 SQL 的管理工具；RDS 才是数据库服务。旧同机 MySQL、Adminer 已移除 |
| Redis / 消息队列 | Redis 已在本地代码接入，可配置公共单 ID 缓存；云端仍使用进程缓存。限流、会话和任务继续存放在 MySQL，SSE 在进程内发送 |
| 用户登录 | 短信、密码和两端微信登录已实现，实际微信授权待配置。当前验收使用固定体验用户 |
| 管理登录 | 真实账号密码，当前使用 `norman_app_manager`；不需要验证器；旧三个员工演示账号已清理且不会自动重建 |
| 收款、退款 | 普通包已实现微信内网页 JSAPI 与退款适配，当前真实开关关闭。支付宝仍为预留，验收包使用独立模拟渠道 |
| 自动结算 | 订单确认后自动记账、生成转账待办；尚未完成真实向成员打款 |
| 正式发布 | 尚无正式发布版本；当前私有验收地址不是公网生产站点 |

应用 API 本机端口当前为 8091，Nginx 为 8088，本地隧道为 4190。普通本地开发默认 API 8080。环境部署细节见 [SERVER.md](../SERVER.md)、[RDS.md](../RDS.md)、[ACCEPTANCE.md](../ACCEPTANCE.md)。本文不保存密码、哈希、私钥、验证码或数据库连接凭据。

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
| PATCH 兼容 | 仅 `products/{id}`、`admin/players/{id}` 允许 POST 加 `X-HTTP-Method-Override: PATCH`；仍检查会话和原权限 |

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
| `POST /v1/admin/applications/{id}/review` | 管理员；`status,score?,note` | `assessment/approved/rejected`；说明 2～500 字；通过需先进入考核且成绩 60～100；只授予该游戏该类型；新成员接单需平台管理员在成员管理中开启 |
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
| `/finish` | 负责人；`note,taskCompleted?` | serving、非冻结；note 2～200；组队服务端计时须达到 quantity×copies 小时；护航需 taskCompleted=true；变 confirming |
| `/confirm` | 下单人；空体 | confirming、非冻结；变 completed，释放占单，同事务生成每位成员收入与转账待办；已完成重复确认不重复记账 |
| `/cancel` | 下单人/管理员/客服；空体 | 仅 unpaid，且没有 creating/pending/unknown 支付尝试；变 cancelled |
| `/refund` | 下单人/管理员/客服；`amount,reason?` | 已付款、未取消、无已记账份额，售后 none/rejected；金额 1～订单金额分；原因选填，空时“用户申请售后”；进入 pending |
| `/review-refund` | 管理员/财务；`approve,note` | 仅 pending；说明 2～500；同意进入 processing 并排退款任务；拒绝变 rejected |
| `/pay` | 不支持真实收款 | 普通包直接返回 503；不能靠客户端调用把订单改成已支付 |

平台商品付款后进入公共池，经抢单或后台派单确定负责人。历史定向订单保留指定人，已付款订单可继续履约和售后。旧个人商品订单不能创建新的支付尝试，已有支付尝试仍可查询、按快照处理渠道通知及退款。

### 状态及一致性

```mermaid
stateDiagram-v2
  [*] --> unpaid: 创建
  unpaid --> waiting: 服务端核验收款
  unpaid --> cancelled: 取消或超时关闭
  waiting --> accepted: 抢单 / 接受邀请 / 派单
  accepted --> serving: 负责人开始
  serving --> confirming: 提交完成
  confirming --> completed: 买家确认并记账
```

售后单独为 `none → pending → processing → refunded`，或 `pending → rejected`。pending/processing 冻结接单、开始、提交、确认和记账。渠道确认全额退款变 cancelled 并释放容量；部分退款保留履约状态，按原费率重算预计收入。已有收入记账后禁止新退款，尚无结算冲账流程。

订单用数据库行锁和 `version` 条件更新；成员容量用 `busy_slot.player_id` 主键约束。负责人和副手都占容量。完成后释放 busy_slot，若原 `available=true` 则显示恢复接单中；被平台设为 false 的成员不会被订单完成自动启用。成员没有修改 available 的权限，空闲和忙碌时调用旧状态写接口均返回403。

## 支付与退款接口

| 方法与路径 | 身份 / 参数 | 当前作用 |
|---|---|---|
| `GET /v1/payments/channels` | 匿名可读 | 返回 channel/enabled/message。普通包的微信渠道默认关闭，支付宝保留预留占位 |
| `POST /v1/orders/{id}/payment-attempts` | 下单人；`channel` + 幂等键 | 渠道接入后创建 creating 支付尝试；复核商品和入驻、禁止重复未决支付；未配置时 503 |
| `GET /v1/payments/{id}` | 支付人/员工 | 查询状态、金额和客户端调起参数 `clientParams` |
| `POST /v1/payments/notify/wechat` | 渠道；原始 body + 请求头 | 交给适配器验签；再校验商户、金额、币种、交易号、通知事件唯一性 |
| `POST /v1/payments/notify/alipay` | 同上 | 成功响应 `success`；微信成功响应 SUCCESS JSON；不是前端支付确认接口 |

`PaymentGateway` 定义 create/query/close/verify/refund。微信普通商户渠道由 `WechatGateway` 使用官方 APIv3 SDK 处理，支付宝使用 `PaymentPorts.Unconfigured`。微信实际收款还依赖商户权限、账号绑定、正式站点和凭证配置。

收款成功→waiting；已取消订单迟到收款记 `late_paid`，重复收款记 `duplicate_paid`，进入 `PAYMENT_EXCEPTION` 待人工/后续渠道补偿，不重新放入公共池。退款批准不等于渠道已退，须退款任务确认后才写 refunded。

## 接口目录：管理与安全

| 方法与路径 | 身份 / 参数 | 用途；当前 UI |
|---|---|---|
| `GET /v1/admin/users` | 任一员工 | 注册用户目录、档案和脱敏手机号；客户管理使用 |
| `PATCH /v1/admin/users/{id}` | 管理员；`disabled` | 停用/启用用户并撤销用户会话；当前无对应按钮 |
| `GET /v1/admin/dashboard` | 任一员工 | 实收、订单、成员、7 日趋势、游戏分布、动态；概览页 |
| `GET /v1/admin/settlements` | 管理员/财务 | 收入记账记录，只读；没有独立结算菜单 |
| `GET /v1/admin/audit` | 管理员 | 最近审计记录；操作日志页 |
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
| 订单/账号删除 | 没有业务 HTTP 删除入口；既往指定数据清理由人工核对后事务执行，不是公开产品能力 |
| 待接入 | 真实短信配置、微信收款及退款启用与联调、银行付款、对账、实时客服、图片上传、生产监控与正式验收 |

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

`GET /v1/auth/contact`：仅普通用户登录态，返回`{userId,phone}`，不接受目标用户ID，不提供员工代查。通过`login_identity`的本人phone身份解密注册号码，没有身份则返回空字符串。沿用API默认`Cache-Control: no-store`；登录/会话响应继续不携带完整手机号。订单的contactPhone依旧必须显式有效，用户可使用其他联系电话，不会因此修改登录身份。短信验证码登录/注册是当前正式登录方案；已有发送SDK、限流、验证码与注册实现，线上短信发送仍待签名、模板及凭据配置。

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

正式资金业务启用前仍须完成：渠道签约及真实支付/退款 SDK；支付、退款、重复/迟到回调和对账的沙箱及生产小额验收；异常退款补偿及退款冲账；管理员多因素/关键资金操作再次认证、商户密钥托管轮换和告警。目前没有管理员 MFA 绑定/登录验证路由，也没有真实转账或完整对账，不能将现有模拟支付和预留接口视为这些能力已完成。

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
