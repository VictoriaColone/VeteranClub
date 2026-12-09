# 君茂竞技 · 数据库维护手册与字段字典

2026-11-26 本地品牌改名由应用展示层处理。Flyway V9 及之前的迁移、官方商品原始字段和历史订单快照均沿用原记录，新订单按当前官方商品展示标题生成快照。

| 项目 | 当前基线 |
|---|---|
| 对应产品版本 | **1.0.1**，前后端均未正式发布 |
| 结构版本 | 代码及公网均为 **Flyway V27**，和产品版本独立 |
| 核对日期 / 初始源码基线 | 2026-12-06，Asia/Shanghai / `33695dc` |
| 数据库 | MySQL 8.4；公网应用沿用原私有 RDS 业务库 `norman_acceptance` |
| 覆盖范围 | V17 共 **38 张业务表**及 **1 张 Flyway 迁移历史表**，记录字段、主键、唯一约束、外键、索引和用途 |
| 配套手册 | [前端](FRONTEND.md) · [后端](BACKEND.md) |

## 证件按账号独立填报

Flyway V11 原样保留。新填报保存姓名和证件密文、提交时间及同意版本，`id_number_hash` 留空。MySQL 和 H2 的唯一索引允许多行 `NULL`，原 `uk_user_id_number` 只约束历史非空摘要。旧密文、摘要、提交时间及同意版本原样保留。注销按账号主键清除本人填报和历史摘要。

发布时先切换 API，再发布对应前端，沿用原 RDS 读写账号和既有表结构。切换后核对旧记录、每账号一次及本人脱敏查询。旧版查重仅识别有摘要的记录。新版受理填报后，回退旧服务前须评估其查重盲区和已有同证的多账号记录。切换过程中保留这些账号的独立记录。

## V11 微信登录状态

小程序和公众号授权身份复用 `login_identity`，以 `wechat-mini`、`wechat-h5` 和各自 AppID 分域。OpenID 加密存储并按当前渠道计算 HMAC。首次绑定通过注册手机号短信验证，验证码用途 `bind-wechat`。旧账号无需回填，注销时删除登录身份及待完成的绑定状态。付款授权身份继续保存在独立的 `wechat_payment_identity`。

`wechat_login_state` 以 `state_hash` 为主键，同时保存非空的 `browser_hash`、可空的 `account_id` 和 `session_hash`，以及 `expires_at`。按过期时间和账号建索引。授权状态五分钟后失效，定时清理过期记录。沙箱只查微信侧测试记录，无业务账务迁移。

RDS 由 DBA 先执行 [V11 建表文件](../../server/src/main/resources/db/schema/wechat-login-v11.sql)，再让普通应用账号登记 Flyway V11。本地 H2 已验证常规迁移及 DBA 预建后的最小权限路径。

## V10 清理个人商品

迁移删除 `product.seller_type='member'` 的记录，保留所有平台商品及其当前价格和上下架设置。新增 `ck_product_official_only` 约束，目录只能存平台商品，`seller_type` 的默认值改为 `club`。历史 `club_order` 中的商品 ID、名称、指定成员和原金额是独立快照，支付、钱包、提现等数据照常保留。

RDS 上线顺序是备份目标库、停止旧应用写入、由数据库管理员在目标库执行 [V10 清理脚本](../../deploy/rds/remove-member-products-v10.sql)，然后部署新版后端登记 Flyway V10，再发布配套前端。已预建正确约束时普通应用账号可继续使用原 DML 权限。恢复旧个人商品需要迁移前备份。2026-12-04 已在原 RDS 完成迁移。

## 2026-11-02 V9 钱包与公众号支付身份（已云端部署）

新增7表，不导入任何真实用户或历史资金。管理员先执行 `deploy/rds/member-wallet-v9.sql`，再部署V9后端；普通应用账号保持DML权限。Java迁移存在完整表/索引时只验证并登记版本，缺列直接拒绝启动。迁移只增表，回退应用保留表与交易记录，已经存在真实钱包时不得直接回到旧结算逻辑。全部金额BIGINT整数分，时间BIGINT Unix毫秒；密文为AES-GCM，状态字符串由服务端状态机约束。

| 表 / 主键 | 每项字段及意义 | 约束 / 索引 / 关联 |
|---|---|---|
| member_bank_account / player_id | player_id VARCHAR48 成员；holder_cipher VARCHAR1024 收款姓名密文；number_cipher VARCHAR1024 卡号密文；bank_name VARCHAR80 银行；last_four VARCHAR4 尾号；updated_at BIGINT 更新时间 | 每成员一张当前卡；逻辑关联service_profile.id。仅格式和填报一致性检查，不代表银行卡实名核验 |
| wallet_income / income_id | income_id VARCHAR48 对应income_entry.id；order_id VARCHAR48 订单；player_id VARCHAR48 成员；fund_mode VARCHAR16 real/simulation；amount BIGINT 退款后收入；frozen BIGINT 提现冻结；paid BIGINT 累计已付款；release_at BIGINT 最早可提时间；blocked BOOLEAN 售后暂停 | CHECK amount/frozen/paid≥0且frozen+paid≤amount；索引(player_id,fund_mode,release_at)、order_id。仅新收入记账，历史不回填 |
| withdrawal_request / id | id VARCHAR48 提现号；user_id、player_id VARCHAR48 归属；player_name VARCHAR80 名称快照；request_key VARCHAR80 幂等键；amount BIGINT 申请分；status VARCHAR24 pending/approved/processing/paid/rejected/cancelled/failed；holder_cipher、number_cipher VARCHAR1024 付款账户快照密文；bank_name VARCHAR80、last_four VARCHAR4；review_note VARCHAR500 审核说明；payment_reference VARCHAR100 银行实际流水；payment_note VARCHAR500 付款核对说明；created_at、updated_at BIGINT；paid_at BIGINT可空 到账登记时间 | UK(user_id,request_key)、payment_reference（可空）；CHECK amount>0；索引(player_id,created_at)、(status,created_at)。终态不可再次支出，不因后来换卡改变快照 |
| withdrawal_allocation / (withdrawal_id,income_id) | withdrawal_id VARCHAR48 提现；income_id VARCHAR48 收入；amount BIGINT 本次分配分 | 联合PK防同一分配重复，CHECK amount>0；用于撤销解冻或付款核销；服务事务校验关联，不设物理FK |
| wallet_entry / id | id VARCHAR48 流水；player_id VARCHAR48；fund_mode VARCHAR16；kind VARCHAR24 credit收入/refund冲减/freeze冻结/unfreeze解冻/paid付款；reference_id VARCHAR48 关联收入或提现；amount BIGINT 变动金额（退款负数，其余按kind解释，冻结不减total）；created_at BIGINT | UK(kind,reference_id)防重复记账，索引(player_id,created_at)。余额以wallet_income聚合，不能直接把全部流水金额相加算余额 |
| wechat_payment_identity / (user_id,app_id) | user_id VARCHAR48 用户；app_id VARCHAR32 公众号；openid_cipher VARCHAR1024 公众号openid密文；created_at BIGINT 绑定/更新时间 | 联合PK；由同一登录会话的公众号OAuth生成，客户端不能直接上传openid；注销删除 |
| wechat_oauth_state / state_hash | state_hash VARCHAR64 SHA256一次性随机state；user_id VARCHAR48；session_hash VARCHAR64 会话摘要；order_id VARCHAR48 订单；expires_at BIGINT 5分钟过期；consumed BOOLEAN 已消费 | PK防碰撞，消费CAS并校验用户/会话/有效期；过期清理，注销删除；不保存OAuth code或AppSecret |

默认新收入等待24小时，模拟支付只进simulation，不参与可提/已付余额。真实退款和提现需锁同一成员档案，多成员按ID排序，阻止“已退又提”。完整付款账户只允许已审核申请在二次密码验证后短时展示。

## 版本与维护方式

未正式发布前，数据库对应的产品功能版本保持 **1.0.1**。数据库结构每次变更使用新的 Flyway 迁移编号，不能修改已执行迁移的历史含义，也不能把V5理解为产品5.0。新增字段或约束时在本文更新表结构，并在文末记录“日期、迁移编号、业务意义、历史数据处理、发布顺序”。正式发布时和前后端手册一起冻结到 `docs/releases/1.0.1/`；下一产品版本由所有者指定。

本文结构来自仓库 V1～V11 迁移、Mapper 与 Service。文档初建时云端为V5；2026-10-27已核验云端迁移到V7；V6增加联系方式密文，V7增加成员抽佣及订单快照标志。旧订单不重算，旧成员快照不回填。文档不导出业务数据或保存账号口令。行数、用户名称和某笔订单是否存在是运行数据，不作为产品版本快照。

## 2026-10-31 V8 身份登记与账号安全

V8 为 `club_user` 增加 7 个可空字段，为 `sms_code` 增加 `purpose`。旧用户的身份及密码为空，当前招募准入从保存的出生日期动态计算年龄。现有身份数据源为用户填报。

上线顺序：先运行 `deploy/rds/user-identity-v8.sql` 的新增字段/唯一索引DDL（数据库管理员权限），再部署V8后端登记Flyway历史，最后使用配套前端；应用普通账号不增加ALTER权限。Java迁移兼容管理员预建字段及索引。结构可向后兼容旧应用，回退应用不删除新字段或身份信息；旧应用不执行新增下单门槛，故功能回退前须评估准入影响。密钥变更须规划重新加密/重建HMAC索引，不能直接替换环境密钥。

## 先理解主键、唯一键和关联

| 名词 | 含义 | 本项目例子 |
|---|---|---|
| 主键 PK | 唯一标识一行，不重复、不为NULL；每张表一组主键 | `club_order.id` 标识一笔订单 |
| 联合主键 | 多个字段组合后才唯一，单独一个字段可以重复 | `service_qualification(player_id,service_type,game_id)` 允许同成员有六种独立授权 |
| 唯一约束 UK | 防止一项业务重复，不一定是主键；MySQL可空唯一字段允许多个NULL | `income_entry(order_id,player_id)` 防止同单同人重复记账 |
| 外键 FK | 数据库强制被关联的父行存在 | `order_member.order_id → club_order.id` |
| 逻辑关联 | 代码按ID连接，但数据库没有建立FK，不能把它误写成外键 | `club_order.product_id → product.id` |
| 普通索引 IDX | 加速特定查询，不限制重复，不是主键 | 订单的 `status,service_type,game_id,created_at` 索引 |
| CHECK | 数据库检查值范围/组合；不能替代服务端归属权限 | copies必须1～99；官方商品的user_id/player_id必须为空 |
| 快照 | 下单时复制的名称、价格、规则，不随原资料变化 | `boss_name/product_title/unit_price/commission_bps` |

表名是数据库用的 snake_case；HTTP和Java通常映射为camelCase，例如 `preferred_player_id → preferredPlayerId`。所有业务金额为整数**分**，费率为基点（2000=20%），业务时间为Unix毫秒；`flyway_schema_history.installed_on` 使用SQL时间戳。`VARCHAR`中的长度是字符数约束；更严格的业务限制在后端接口执行。类型按迁移中的声明记载，MySQL查看时可能将BOOLEAN显示为tinyint(1)。

以下“可空/默认”中：可空表示NULL有效；“未设默认”不代表自动填零。主键不为空。JSON数组/对象目前存为VARCHAR/TEXT，不是MySQL原生JSON列。密码哈希、身份密文、token哈希等只说明用途，不列真实值。

## 存储位置与账号体系

| 名称 | 是什么 |
|---|---|
| RDS | 独立数据库服务，保存业务数据；应用通过内网TLS连接 |
| DMS | 浏览器中的查表/SQL管理工具，不是另一个业务数据库 |
| `norman_acceptance` | 历史验收库，2026-12-04 起由公网普通构建使用；旧验收应用停用，历史数据保留 |
| `norman_service` | 应用连接RDS用的普通数据库账号，当前无ALTER权限，不是打手或后台账号 |
| `norman_app` | 数据库管理账号，不供网页业务登录，也不供应用日常连接 |
| `norman_app_manager` | `staff_account.username`，网页登录最高权限管理员，和前两者完全不同 |

旧应用服务器上的 MySQL 和 Adminer 已移除。公共接单池默认使用进程缓存，本地代码也支持 Redis 保存候选订单 ID。完整订单保存在 `club_order`；会话、限流和任务也在 RDS。接入缓存没有改变数据库结构。

## 迁移来源

| 迁移 | 结构/数据变化 | 当前维护关注点 |
|---|---|---|
| V1 `initial_schema.sql` | 创建24张业务表、基本索引与约束 | 基础字段和关系来源 |
| V2 `reporting_indexes.sql` | 新增订单创建/支付/游戏统计及成员收入索引 | 不修改金额或状态 |
| V3 `club_products.sql` | 商品user_id/player_id允许NULL；新增seller_type及组合约束；预置三个游戏×两种官方商品 | 官方没有虚构注册用户；初始组队6800分/小时、护航12800分/份，当前价格以实际行数据为准 |
| V4 `V4__Per_game_applications.java` | 拆分历史进行中的多游戏申请为单游戏申请，active_key按用户:类型:游戏 | 已处理历史和已授予权限保留；并未新增一张游戏表 |
| V5 `V5__Order_copies.java` | 订单新增copies默认1与1～99的CHECK；支持管理员预建DDL后应用登记迁移 | 不重算历史quantity、金额、收入或结算 |
| V6 `V6__Order_contacts.java` | 订单新增两个可空的加密联系方式字段，支持管理员预建DDL | 历史订单留空，不改金额/数量；先DDL、后服务端、再前端 |
| V7 `V7__Member_commission.java` | 成员默认抽佣、订单新旧模式标志、入队费率快照及范围约束 | 旧单FALSE、旧成员NULL；先管理员预建DDL，应用再登记V7；旧金额及结算不变 |
| V8 `V8__User_identity.java` | club_user身份密文/Hash/提交与同意/密码Hash/注销字段；sms_code用途 | 旧用户全部NULL，无默认成年/默认密码；证件 HMAC 的唯一索引约束历史非空值，旧验证码需重发 |
| V10 `V10__Remove_member_products.java` | 删除个人商品，平台商品设为默认及唯一支持类型 | 保留商品订单快照和钱包等账务数据，RDS 管理员先执行 V10 脚本 |
| V11 `V11__Wechat_login.java` | 创建公众号登录与绑定的一次性授权状态表 | RDS 管理员先执行 `db/schema/wechat-login-v11.sql`，应用核对并登记 |
| V12 `V12__Account_avatars.java` | 新增账号头像表 | 既有账号可继续显示默认头像。[V12 字段](#v12-个人与护航头像) |
| V13 `V13__Wechat_virtual_payments.java` | 新增金币扣款上下文表、充值单表及充值单索引 | DBA 预建后由应用核对并登记。[V13 字段与生产记录](#v13-小程序金币支付) |
| V14 `V14__Wechat_coin_wallet_recharge.java` | 新增微信金币独立充值表 | DBA 预建后由应用核对并登记。 |
| V15 `V15__Bank_verification.java` | 为成员银行卡新增可空核验来源字段 | DBA 预建后由应用核对并登记，保留旧卡。 |
| V16 `V16__Wechat_contact.java` | 为当前小程序微信绑定身份新增加密联系微信号列 | DBA 预建后由应用核对并登记，既有绑定记录的联系微信号为空。 |

SQL迁移位于 [resources/db/migration](../../server/src/main/resources/db/migration/)，Java迁移位于 [java/db/migration](../../server/src/main/java/db/migration/)。

## 业务表索引

| 模块 | 表 | 作用 | 主键 |
|---|---|---|---|
| 用户/认证 | [`club_user`](#club-user) | 注册用户 | `id` |
| 用户/认证 | [`login_identity`](#login-identity) | 用户登录身份 | `id` |
| 用户/认证 | [`staff_account`](#staff-account) | 后台员工账号 | `id` |
| 用户/认证 | [`auth_session`](#auth-session) | 登录会话 | `token_hash` |
| 用户/认证 | [`sms_code`](#sms-code) | 短信验证码 | `phone_hash` |
| 用户/认证 | [`auth_challenge`](#auth-challenge) | 历史员工认证挑战 | `token_hash` |
| 安全 | [`security_bucket`](#security-bucket) | 安全限流窗口 | `bucket_key` |
| 安全 | [`ip_ban`](#ip-ban) | IP 封禁 | `ip` |
| 服务/入驻 | [`service_profile`](#service-profile) | 用户服务档案 | `id` |
| 服务/入驻 | [`service_qualification`](#service-qualification) | 按游戏与服务类型的入驻授权 | `player_id, service_type, game_id` |
| 服务/入驻 | [`qualification_application`](#qualification-application) | 入驻申请与考核 | `id` |
| 商品 | [`product`](#product) | 服务商品 | `id` |
| 订单 | [`club_order`](#club-order) | 业务订单 | `id` |
| 订单 | [`order_member`](#order-member) | 订单协作成员 | `order_id, player_id` |
| 订单 | [`busy_slot`](#busy-slot) | 成员占单容量 | `player_id` |
| 订单 | [`order_event`](#order-event) | 订单时间线 | `id` |
| 资金 | [`payment_attempt`](#payment-attempt) | 支付尝试 | `id` |
| 资金 | [`payment_notification`](#payment-notification) | 已处理支付通知 | `event_key` |
| 资金 | [`refund_request`](#refund-request) | 退款申请 | `id` |
| 资金 | [`income_entry`](#income-entry) | 成员收入记账 | `id` |
| 资金 | [`payout`](#payout) | 成员转账记录 | `id` |
| 运维 | [`background_task`](#background-task) | 持久化后台任务 | `id` |
| 运维 | [`audit_log`](#audit-log) | 全局操作审计 | `id` |
| 订单 | [`idempotency_request`](#idempotency-request) | 订单创建幂等记录 | `owner_id, request_key` |

## 主要关系与读法

```mermaid
flowchart LR
  U[club_user] -->|一个用户最多一档案| S[service_profile]
  U -->|购买| O[club_order]
  S -->|游戏×类型授权| Q[service_qualification]
  S -->|申请| A[qualification_application]
  S -->|个人发布| P[product]
  O --> M[order_member]
  M --> S
  O --> B[busy_slot]
  O --> E[order_event]
  O --> PAY[payment_attempt]
  PAY --> R[refund_request]
  O --> INC[income_entry]
  INC --> OUT[payout]
```

图用于阅读业务流，不替代逐表FK清单。例如商品与订单、收入与成员在业务上有关联，但并非所有方向都声明数据库外键。下列“数据库约束”按迁移原文保留，便于直接对照SHOW CREATE TABLE。

## 字段字典

<a id="club-user"></a>

### 1. `club_user` — 注册用户

所有老板与服务成员共用的业务用户；登录方式另存在 login_identity。

主键：`(id)`。

| 字段 | 类型 | 可空 / 默认 | 键 | 业务意义 |
|---|---|---|---|---|
| `id` | `VARCHAR(48)` | 非空；未设默认 | PK | 内部用户 ID；订单买家等关联此 ID，不是手机号。 |
| `name` | `VARCHAR(60)` | 非空；未设默认 | — | 用户显示名称。 |
| `disabled` | `BOOLEAN` | 非空；默认`FALSE` | — | 账号是否停用；停用时撤销 user 会话。 |
| `created_at` | `BIGINT` | 非空；未设默认 | — | 用户创建时间。 |
| `real_name_cipher` | `TEXT` | 可空；NULL | — | AES-GCM加密的用户填报真实姓名，非展示昵称。V8新增。 |
| `id_number_cipher` | `TEXT` | 可空；NULL | — | AES-GCM加密的规范化居民身份证号；出生日期仅在服务端解密计算年龄。V8新增。 |
| `id_number_hash` | `VARCHAR(64)` | 可空；NULL | UK | V8 曾保存的证件 HMAC-SHA256。保留历史值，新填报留空，注销清空本人历史值。 |
| `identity_submitted_at` | `BIGINT` | 可空；NULL | — | 身份信息提交时间，不等于权威核验通过时间。V8新增。 |
| `identity_consent_version` | `VARCHAR(24)` | 可空；NULL | — | 用户主动同意的信息处理说明版本。2026-12-05 起新填报使用该日期版本，旧行保留原版本。V8新增。 |
| `password_hash` | `VARCHAR(200)` | 可空；NULL | — | 用户Bcrypt12密码Hash；旧号为空，通过短信设置，不与员工密码混用。V8新增。 |
| `closed_at` | `BIGINT` | 可空；NULL | — | 注销时间；与disabled配合，已注销不得后台重新启用。V8新增。 |

数据库约束与索引：

- `uk_user_id_number` 只约束历史非空值。应用按账号主键串行化并校验首次填报，注销按同一主键清理本人记录。
- 主键已单独列出；外键实现可能隐式建立支撑索引，实际索引名以 `SHOW INDEX` 为准。

<a id="login-identity"></a>

### 2. `login_identity` — 用户登录身份

将手机号身份与内部业务用户解耦；当前实际实现 provider=phone，微信身份尚未接入。

主键：`(id)`。

| 字段 | 类型 | 可空 / 默认 | 键 | 业务意义 |
|---|---|---|---|---|
| `id` | `VARCHAR(48)` | 非空；未设默认 | PK | 登录身份记录 ID。 |
| `user_id` | `VARCHAR(48)` | 非空；未设默认 | FK | 所属用户 ID。 |
| `provider` | `VARCHAR(24)` | 非空；未设默认 | — | 身份提供方；当前为 phone。 |
| `app_id` | `VARCHAR(80)` | 非空；默认`''` | — | 身份所属应用，手机号当前为空字符串；预留不同应用身份区分。 |
| `subject_hash` | `VARCHAR(64)` | 非空；未设默认 | — | 登录标识的 HMAC-SHA256，用于索引查找；不能当手机号明文。 |
| `subject_cipher` | `TEXT` | 非空；未设默认 | — | 登录标识的 AES-GCM 密文；当前加密手机号，依赖服务器密钥。 |
| `masked_value` | `VARCHAR(32)` | 非空；未设默认 | — | 可显示的脱敏值，例如手机号掩码。 |
| `contact_wechat_cipher` | `VARCHAR(512)` | 可空；默认 NULL | — | V16：小程序绑定时本人填写的联系微信号密文。2026-12-07 起不再写入，只保留历史值供管理员查看。 |
| `wechat_nickname_cipher` | `VARCHAR(512)` | 可空；默认 NULL | — | V22：小程序「绑定当前微信」时通过微信昵称组件选择的昵称，AES-GCM 加密。 |
| `wechat_avatar_jpeg` | `BLOB` | 可空；默认 NULL | — | V22：通过微信头像组件选择、裁剪后的方形 JPEG，最长边不超过 256 像素、不超过 20 KiB。 |
| `created_at` | `BIGINT` | 非空；未设默认 | — | 绑定/创建时间。 |

数据库约束与索引：

- `CONSTRAINT uk_identity UNIQUE(provider,app_id,subject_hash)`。
- `FOREIGN KEY(user_id) REFERENCES club_user(id)`。
- 主键已单独列出；外键实现可能隐式建立支撑索引，实际索引名以 `SHOW INDEX` 为准。

<a id="staff-account"></a>

### 3. `staff_account` — 后台员工账号

管理后台账号体系，与普通用户和 RDS 数据库账号分别独立。当前使用 norman_app_manager。

主键：`(id)`。

| 字段 | 类型 | 可空 / 默认 | 键 | 业务意义 |
|---|---|---|---|---|
| `id` | `VARCHAR(48)` | 非空；未设默认 | PK | 内部员工 ID；不是数据库账号 ID。 |
| `username` | `VARCHAR(64)` | 非空；未设默认 | UK | 唯一登录账号名，创建时转为小写。 |
| `name` | `VARCHAR(60)` | 非空；未设默认 | — | 员工显示名称。 |
| `password_hash` | `VARCHAR(200)` | 非空；未设默认 | — | BCrypt cost=12 密码哈希；不是可解密的密码，API 不返回。 |
| `role` | `VARCHAR(24)` | 非空；未设默认 | — | admin / customer_service / finance。 |
| `disabled` | `BOOLEAN` | 非空；默认`FALSE` | — | 是否停用；停用会撤销员工会话和认证挑战。 |
| `totp_cipher` | `TEXT` | 可空；未设默认 | — | 历史验证器密钥密文；当前密码登录不使用，保留兼容字段。 |
| `last_totp_step` | `BIGINT` | 非空；默认`-1` | — | 历史 TOTP 防重放时间步，默认 -1；当前登录流程不使用。 |
| `created_at` | `BIGINT` | 非空；未设默认 | — | 员工创建时间。 |

数据库约束与索引：

- `CONSTRAINT ck_staff_role CHECK(role IN ('admin','customer_service','finance'))`。
- `username` 单列唯一约束。
- 主键已单独列出；外键实现可能隐式建立支撑索引，实际索引名以 `SHOW INDEX` 为准。

<a id="auth-session"></a>

### 4. `auth_session` — 登录会话

同时保存用户与员工会话；audience 决定 account_id 指向哪一种账号，没有数据库跨表外键。

主键：`(token_hash)`。

| 字段 | 类型 | 可空 / 默认 | 键 | 业务意义 |
|---|---|---|---|---|
| `token_hash` | `VARCHAR(64)` | 非空；未设默认 | PK | 随机会话 token 的 SHA-256 哈希；原始 token 不落库。 |
| `account_id` | `VARCHAR(48)` | 非空；未设默认 | — | user 会话关联 club_user.id；staff 会话关联 staff_account.id，逻辑关联。 |
| `audience` | `VARCHAR(12)` | 非空；未设默认 | — | user 或 staff，隔离两端会话。 |
| `csrf_hash` | `VARCHAR(64)` | 非空；未设默认 | — | 当前会话 CSRF token 的 SHA-256 哈希。 |
| `bearer` | `BOOLEAN` | 非空；未设默认 | — | true 表示用户 Bearer 会话；false 表示 Cookie 会话；员工仅 Cookie。 |
| `expires_at` | `BIGINT` | 非空；未设默认 | — | 绝对到期时间；用户7天、员工最长8小时。 |
| `last_seen_at` | `BIGINT` | 非空；未设默认 | — | 最近活动时间，节流写入；用于员工30分钟无活动失效。 |
| `created_at` | `BIGINT` | 非空；未设默认 | — | 会话签发时间。 |

数据库约束与索引：

- 普通索引 `ix_session_account(account_id,audience)`。
- 普通索引 `ix_session_expiry(expires_at)`。
- 主键已单独列出；外键实现可能隐式建立支撑索引，实际索引名以 `SHOW INDEX` 为准。

<a id="sms-code"></a>

### 5. `sms_code` — 短信验证码

每个手机号索引保留当前一份验证码状态，不保留明文验证码。

主键：`(phone_hash)`。

| 字段 | 类型 | 可空 / 默认 | 键 | 业务意义 |
|---|---|---|---|---|
| `phone_hash` | `VARCHAR(64)` | 非空；未设默认 | PK | 手机号的 HMAC 索引，同时是该手机号验证码记录主键。 |
| `code_hash` | `VARCHAR(64)` | 非空；未设默认 | — | 与手机号绑定的验证码 HMAC。 |
| `attempts` | `INT` | 非空；默认`0` | — | 当前验证码校验错误次数；达到5次消耗失效。 |
| `sent_at` | `BIGINT` | 非空；未设默认 | — | 发送成功后的写入时间。 |
| `expires_at` | `BIGINT` | 非空；未设默认 | — | 验证码到期时间，发送后5分钟。 |
| `consumed` | `BOOLEAN` | 非空；默认`FALSE` | — | 是否已使用/失效；成功登录不能再次使用。 |

| `purpose` | `VARCHAR(16)` | 非空；默认`login` | — | V8新增，login/register/reset/close；验证码Hash绑定用途，不能跨流程使用。 |

数据库约束与索引：

- 主键已单独列出；外键实现可能隐式建立支撑索引，实际索引名以 `SHOW INDEX` 为准。

<a id="auth-challenge"></a>

### 6. `auth_challenge` — 历史员工认证挑战

为历史 TOTP/设置挑战保留的数据结构；当前没有对外绑定或验证接口，登录/停用会清理。

主键：`(token_hash)`。

| 字段 | 类型 | 可空 / 默认 | 键 | 业务意义 |
|---|---|---|---|---|
| `token_hash` | `VARCHAR(64)` | 非空；未设默认 | PK | 挑战随机 token 的哈希。 |
| `staff_id` | `VARCHAR(48)` | 非空；未设默认 | FK | 所属员工账号。 |
| `setup_cipher` | `TEXT` | 可空；未设默认 | — | 历史设置过程中的加密认证材料，可空。 |
| `attempts` | `INT` | 非空；默认`0` | — | 挑战尝试次数。 |
| `expires_at` | `BIGINT` | 非空；未设默认 | — | 挑战失效时间。 |
| `consumed` | `BOOLEAN` | 非空；默认`FALSE` | — | 挑战是否已被使用。 |

数据库约束与索引：

- `FOREIGN KEY(staff_id) REFERENCES staff_account(id)`。
- 主键已单独列出；外键实现可能隐式建立支撑索引，实际索引名以 `SHOW INDEX` 为准。

<a id="security-bucket"></a>

### 7. `security_bucket` — 安全限流窗口

承载 API、登录、短信等固定时间窗口的计数；独立事务更新，不随业务失败回滚。

主键：`(bucket_key)`。

| 字段 | 类型 | 可空 / 默认 | 键 | 业务意义 |
|---|---|---|---|---|
| `bucket_key` | `VARCHAR(120)` | 非空；未设默认 | PK | 用途前缀 + 身份 HMAC，例如按手机号/IP/账号的限流键。 |
| `hits` | `INT` | 非空；未设默认 | — | 窗口内命中次数，超过限制后仍以受限上限记录。 |
| `window_end` | `BIGINT` | 非空；未设默认 | — | 当前窗口结束时间；超过后下次请求重置。 |

数据库约束与索引：

- 普通索引 `ix_bucket_expiry(window_end)`。
- 主键已单独列出；外键实现可能隐式建立支撑索引，实际索引名以 `SHOW INDEX` 为准。

<a id="ip-ban"></a>

### 8. `ip_ban` — IP 封禁

同一规范化 IP 一条当前记录；可自动临时封禁、管理员封禁或解除，操作另记审计。

主键：`(ip)`。

| 字段 | 类型 | 可空 / 默认 | 键 | 业务意义 |
|---|---|---|---|---|
| `ip` | `VARCHAR(64)` | 非空；未设默认 | PK | 规范化 IPv4/IPv6 字面地址；不接受主机名。 |
| `reason` | `VARCHAR(200)` | 非空；未设默认 | — | 封禁原因。 |
| `expires_at` | `BIGINT` | 非空；未设默认 | — | 到此时间后不再拦截。 |
| `created_at` | `BIGINT` | 非空；未设默认 | — | 最近创建/更新该封禁的时间。 |
| `actor` | `VARCHAR(60)` | 非空；未设默认 | — | 操作人名称或系统标记，不是员工外键。 |
| `revoked` | `BOOLEAN` | 非空；默认`FALSE` | — | 是否提前解除；解除通常更新此标记，而非删除历史审计。 |

数据库约束与索引：

- 主键已单独列出；外键实现可能隐式建立支撑索引，实际索引名以 `SHOW INDEX` 为准。

<a id="service-profile"></a>

### 9. `service_profile` — 用户服务档案

一用户最多一份档案；新用户也有档案，但未通过入驻，不等于已经可以接单。

主键：`(id)`。

| 字段 | 类型 | 可空 / 默认 | 键 | 业务意义 |
|---|---|---|---|---|
| `id` | `VARCHAR(48)` | 非空；未设默认 | PK | 服务档案/成员 ID，订单中的 playerId 使用它。 |
| `user_id` | `VARCHAR(48)` | 非空；未设默认 | UK / FK | 所属业务用户 ID，唯一，建立一对一关系。 |
| `name` | `VARCHAR(60)` | 非空；未设默认 | — | 成员显示名称。 |
| `subtitle` | `VARCHAR(120)` | 非空；未设默认 | — | 短介绍/档案副标题。 |
| `game_ids` | `VARCHAR(500)` | 非空；未设默认 | — | 擅长游戏 ID 的 JSON 数组文本；不是实际授权列表。 |
| `tags` | `VARCHAR(500)` | 非空；未设默认 | — | 档案标签 JSON 数组文本。 |
| `rating` | `DECIMAL(4,2)` | 非空；默认`5` | — | 档案评分，当前没有完整评价提交/自动更新体系。 |
| `completed` | `INT` | 非空；默认`0` | — | 档案历史完成量，当前不是随每单自动维护的可信统计。 |
| `price` | `INT` | 非空；默认`6800` | — | 兼容的档案建议小时价，后台不再编辑；实际购买使用成员发布的product.price。 |
| `commission_bps` | `INT` | 非空；默认`2000` | CHECK | V7新增；管理员设置的成员平台抽佣，0～10000基点，2000=20%；加入订单时复制快照。 |
| `color` | `VARCHAR(12)` | 非空；未设默认 | — | 头像/档案颜色，例如十六进制色值。 |
| `avatar` | `VARCHAR(12)` | 非空；未设默认 | — | 头像字形/短标识，当前不是上传图片 URL。 |
| `available` | `BOOLEAN` | 非空；默认`FALSE` | — | 平台接单启用标志，仅管理员能设置。后台以「已禁止接单」表示 false，设备在线和订单占用另行判断。 |
| `approved` | `BOOLEAN` | 非空；默认`FALSE` | — | 是否启用认证档案；false 时已有授权不能用于新发布/接单。 |
| `bio` | `VARCHAR(500)` | 非空；未设默认 | — | 长介绍。 |
| `created_at` | `BIGINT` | 非空；未设默认 | — | 档案创建时间。 |

数据库约束与索引：

- `FOREIGN KEY(user_id) REFERENCES club_user(id)`。
- `CONSTRAINT ck_profile_price CHECK(price BETWEEN 100 AND 100000)`。
- `CONSTRAINT ck_profile_commission CHECK(commission_bps BETWEEN 0 AND 10000)`（V7）。
- `user_id` 单列唯一约束。
- 主键已单独列出；外键实现可能隐式建立支撑索引，实际索引名以 `SHOW INDEX` 为准。

<a id="service-qualification"></a>

### 10. `service_qualification` — 按游戏与服务类型的入驻授权

真正决定能发布/接取哪个游戏、哪类订单；同一成员可以有多个独立项目。

主键：`(player_id, service_type, game_id)`。

| 字段 | 类型 | 可空 / 默认 | 键 | 业务意义 |
|---|---|---|---|---|
| `player_id` | `VARCHAR(48)` | 非空；未设默认 | 联合PK / FK | 获授权的服务成员。 |
| `service_type` | `VARCHAR(12)` | 非空；未设默认 | 联合PK | hourly=组队；escort=护航。 |
| `game_id` | `VARCHAR(24)` | 非空；未设默认 | 联合PK | 该项授权的游戏 ID。 |
| `granted_at` | `BIGINT` | 非空；未设默认 | — | 考核通过并授予该项的时间。 |

数据库约束与索引：

- `PRIMARY KEY(player_id,service_type,game_id)`。
- `FOREIGN KEY(player_id) REFERENCES service_profile(id)`。
- `CONSTRAINT ck_qualification_type CHECK(service_type IN ('hourly','escort'))`。
- 主键已单独列出；外键实现可能隐式建立支撑索引，实际索引名以 `SHOW INDEX` 为准。

<a id="qualification-application"></a>

### 11. `qualification_application` — 入驻申请与考核

一行是某用户某游戏某类型的一次申请；拒绝后可重新申请，历史记录保留。

主键：`(id)`。

| 字段 | 类型 | 可空 / 默认 | 键 | 业务意义 |
|---|---|---|---|---|
| `id` | `VARCHAR(48)` | 非空；未设默认 | PK | 申请记录 ID。 |
| `user_id` | `VARCHAR(48)` | 非空；未设默认 | FK | 申请人的业务用户。 |
| `player_id` | `VARCHAR(48)` | 非空；未设默认 | FK | 对应服务档案。 |
| `name` | `VARCHAR(60)` | 非空；未设默认 | — | 申请时名称快照。 |
| `service_type` | `VARCHAR(12)` | 非空；未设默认 | — | 申请组队 hourly 或护航 escort。 |
| `game_ids` | `VARCHAR(500)` | 非空；未设默认 | — | JSON 数组文本；当前新申请严格一个游戏。 |
| `introduction` | `VARCHAR(500)` | 非空；未设默认 | — | 经验与说明，接口要求10～500字。 |
| `status` | `VARCHAR(16)` | 非空；未设默认 | — | pending资料待审 / assessment考核中 / approved通过 / rejected拒绝。 |
| `active_key` | `VARCHAR(120)` | 可空；未设默认 | UK | 进行中去重键“用户:类型:游戏”；处理中唯一，处理完成后置NULL。 |
| `score` | `INT` | 可空；未设默认 | — | 考核成绩，可空；通过要求60～100。 |
| `review_note` | `VARCHAR(500)` | 可空；未设默认 | — | 审核/考核反馈，可空。 |
| `created_at` | `BIGINT` | 非空；未设默认 | — | 提交时间。 |
| `reviewed_at` | `BIGINT` | 可空；未设默认 | — | 最近一次审核/考核处理时间，可空。 |

数据库约束与索引：

- `FOREIGN KEY(user_id) REFERENCES club_user(id)`。
- `FOREIGN KEY(player_id) REFERENCES service_profile(id)`。
- `active_key` 单列唯一约束。
- 普通索引 `ix_application_user(user_id,created_at)`。
- 主键已单独列出；外键实现可能隐式建立支撑索引，实际索引名以 `SHOW INDEX` 为准。

<a id="product"></a>

### 12. `product` — 服务商品

长期服务目录；上下架控制能否新下单，不因已有订单、忙碌或完成一单而自动消耗。

主键：`(id)`。

| 字段 | 类型 | 可空 / 默认 | 键 | 业务意义 |
|---|---|---|---|---|
| `id` | `VARCHAR(48)` | 非空；未设默认 | PK | 平台商品 ID。预置商品使用 club-类型-游戏格式。 |
| `user_id` | `VARCHAR(48)` | 可空；未设默认 | FK | 兼容历史结构，平台商品固定为 NULL。 |
| `player_id` | `VARCHAR(48)` | 可空；未设默认 | FK | 兼容历史结构，平台商品固定为 NULL。 |
| `seller_name` | `VARCHAR(60)` | 非空；未设默认 | — | 发布者名称快照。V3 写入的官方原始值为「诺曼部落」。官方目录读取时展示当前品牌「君茂竞技」。 |
| `game_id` | `VARCHAR(24)` | 非空；未设默认 | — | 商品游戏。 |
| `service_type` | `VARCHAR(12)` | 非空；未设默认 | — | hourly组队 / escort护航。 |
| `title` | `VARCHAR(40)` | 非空；未设默认 | — | 商品业务标题，2～40字；当前卡片主标题显示发布者，不等于不保存此字段。 |
| `description` | `VARCHAR(200)` | 非空；未设默认 | — | 服务说明，接口5～200字。 |
| `price` | `INT` | 非空；未设默认 | — | 商品单价，100～100000分；组队每小时/护航每份，买家不能改价。 |
| `task` | `VARCHAR(200)` | 非空；未设默认 | — | 护航任务，1～200字；组队固定空字符串。 |
| `active` | `BOOLEAN` | 非空；未设默认 | — | 是否在售；下架禁止新下单和未支付商品订单付款。 |
| `created_at` | `BIGINT` | 非空；未设默认 | — | 发布时间；V3预置官方商品为0。 |
| `seller_type` | `VARCHAR(12)` | 非空；默认`'club'` | — | V10 起仅支持平台商品类型 `club`。 |

数据库约束与索引：

- `FOREIGN KEY(user_id) REFERENCES club_user(id)`。
- `FOREIGN KEY(player_id) REFERENCES service_profile(id)`。
- `CONSTRAINT ck_product_price CHECK(price BETWEEN 100 AND 100000)`。
- `CONSTRAINT ck_product_type CHECK(service_type IN ('hourly','escort'))`。
- `CONSTRAINT ck_product_seller CHECK ((seller_type='club' AND user_id IS NULL AND player_id IS NULL) OR (seller_type='member' AND user_id IS NOT NULL AND player_id IS NOT NULL))`。
- `CONSTRAINT ck_product_official_only CHECK (seller_type='club')`。
- 普通索引 `ix_product_catalog(active,game_id,service_type,created_at)`。
- 主键已单独列出；外键实现可能隐式建立支撑索引，实际索引名以 `SHOW INDEX` 为准。

<a id="club-order"></a>

### 13. `club_order` — 业务订单

购买时保存商品、身份、价格和规则快照；一单可购买多份，历史金额不跟随商品变化。

主键：`(id)`。

| 字段 | 类型 | 可空 / 默认 | 键 | 业务意义 |
|---|---|---|---|---|
| `id` | `VARCHAR(48)` | 非空；未设默认 | PK | 订单号，主键，通常NC_前缀。 |
| `product_id` | `VARCHAR(48)` | 可空；未设默认 | — | 来源商品 ID，逻辑关联，无数据库外键；兼容早期订单可空。 |
| `product_title` | `VARCHAR(40)` | 可空；未设默认 | — | 下单时的商品标题快照，可空。 |
| `boss_id` | `VARCHAR(48)` | 非空；未设默认 | FK | 下单用户 ID；老板也是普通注册用户。 |
| `boss_name` | `VARCHAR(60)` | 非空；未设默认 | — | 下单时名称快照。 |
| `game_id` | `VARCHAR(24)` | 非空；未设默认 | — | 游戏 ID 快照。 |
| `game_name` | `VARCHAR(40)` | 非空；未设默认 | — | 游戏名称快照。 |
| `region` | `VARCHAR(40)` | 非空；未设默认 | — | 游戏区服快照。 |
| `service_type` | `VARCHAR(12)` | 非空；未设默认 | — | hourly组队 / escort护航，服务端检查。 |
| `task` | `VARCHAR(200)` | 非空；未设默认 | — | 每份护航任务快照；组队空字符串。 |
| `task_completed` | `BOOLEAN` | 非空；默认`FALSE` | — | 是否确认全部份数的护航任务完成，默认false。 |
| `preferred_player_id` | `VARCHAR(48)` | 可空；未设默认 | — | 下单指定的目标成员，逻辑关联service_profile；官方公共单为NULL。 |
| `preferred_player_name` | `VARCHAR(60)` | 可空；未设默认 | — | 指定成员名称快照。 |
| `player_id` | `VARCHAR(48)` | 可空；未设默认 | — | 实际接单负责人；等待接单时为NULL，不等同指定目标。 |
| `player_name` | `VARCHAR(60)` | 可空；未设默认 | — | 实际负责人名称快照。 |
| `unit_price` | `INT` | 非空；未设默认 | — | 商品单价快照，单位分。 |
| `quantity` | `INT` | 非空；未设默认 | — | 新组队总小时数1～8；护航固定1；旧组队仍需乘历史copies得到履约总时长。 |
| `amount` | `INT` | 非空；未设默认 | — | 订单总金额分=unit_price×quantity×copies；不是单份价格。 |
| `commission_bps` | `INT` | 非空；未设默认 | — | 旧订单整单服务费快照；新订单作为缺省预估20%，实际入队快照在order_member。 |
| `member_commission` | `BOOLEAN` | 非空；默认`FALSE` | — | V7新增；旧单FALSE保留旧算法；新单显式TRUE，先分服务金额再按成员分别扣佣。 |
| `earnings` | `INT` | 非空；未设默认 | — | 整单预计净收入分；确认退款后按净额和原费率重算，不等于单个人份额。 |
| `status` | `VARCHAR(16)` | 非空；未设默认 | — | unpaid/waiting/accepted/serving/confirming/completed/cancelled。 |
| `refund_status` | `VARCHAR(16)` | 非空；默认`'none'` | — | none/pending/processing/refunded/rejected；独立于履约状态。 |
| `refund_id` | `VARCHAR(48)` | 可空；未设默认 | — | 最近/当前退款申请ID，逻辑关联refund_request。 |
| `refund_reason` | `VARCHAR(200)` | 可空；未设默认 | — | 退款原因快照，可空；空提交时服务端使用默认说明。 |
| `refund_amount` | `INT` | 可空；未设默认 | — | 退款申请/已确认金额分，可空；仅refunded时计入确认退款扣减。 |
| `refund_review_note` | `VARCHAR(500)` | 可空；未设默认 | — | 退款审核说明快照，可空。 |
| `note` | `VARCHAR(200)` | 非空；未设默认 | — | 买家补充说明，最多200字，允许空字符串。 |
| `created_at` | `BIGINT` | 非空；未设默认 | — | 创建时间。 |
| `expires_at` | `BIGINT` | 非空；未设默认 | — | 待支付截止时间，创建后10分钟。 |
| `paid_at` | `BIGINT` | 可空；未设默认 | — | 服务端核验收款时间；NULL不能进入待接公共单。 |
| `started_at` | `BIGINT` | 可空；未设默认 | — | 服务开始时间，组队计时依据。 |
| `finished_at` | `BIGINT` | 可空；未设默认 | — | 买家确认完成时间；不是负责人提交验收的时间。 |
| `payment_id` | `VARCHAR(48)` | 可空；未设默认 | — | 确认成功的支付尝试ID，逻辑关联payment_attempt。 |
| `settlement_id` | `VARCHAR(48)` | 可空；未设默认 | — | 首个关联收入记录ID，逻辑关联income_entry；每人具体记录看order_member。 |
| `version` | `BIGINT` | 非空；默认`0` | — | 并发版本计数，更新时WHERE同时检查旧值并+1。 |
| `copies` | `INT` | 非空；默认`1` | — | V5新增；新组队只允许1，护航1～99；历史组队多份保持原值。 |
| `contact_phone_enc` | `VARCHAR(256)` | 可空；默认NULL | — | V6新增；订单预留电话AES-GCM密文。新订单必填，旧订单为空；仅应用解密给授权订单参与者。 |
| `contact_wechat_enc` | `VARCHAR(512)` | 可空；默认NULL | — | V6新增；选填微信AES-GCM密文，未填/旧单为NULL。不是微信登录身份。 |

数据库约束与索引：

- `FOREIGN KEY(boss_id) REFERENCES club_user(id)`。
- `CONSTRAINT ck_order_amount CHECK(amount>0 AND earnings>=0 AND earnings<=amount)`。
- `CONSTRAINT ck_order_quantity CHECK(quantity BETWEEN 1 AND 8)`。
- `CONSTRAINT ck_order_fee CHECK(commission_bps BETWEEN 0 AND 10000)`。
- `CONSTRAINT ck_order_status CHECK(status IN ('unpaid','waiting','accepted','serving','confirming','completed','cancelled'))`。
- `CONSTRAINT ck_order_copies CHECK(copies BETWEEN 1 AND 99)`。
- 普通索引 `ix_order_owner(boss_id,created_at)`。
- 普通索引 `ix_order_hall(status,service_type,game_id,created_at)`。
- 普通索引 `ix_order_invitation(preferred_player_id,status)`。
- 普通索引 `ix_order_expiry(status,expires_at)`。
- 普通索引 `ix_order_created(created_at)`。
- 普通索引 `ix_order_paid(paid_at)`。
- 普通索引 `ix_order_game_paid(game_id,paid_at)`。
- 主键已单独列出；外键实现可能隐式建立支撑索引，实际索引名以 `SHOW INDEX` 为准。

<a id="order-member"></a>

### 14. `order_member` — 订单协作成员

负责人和副手都记录在这里，是订单参与权及分账名单的依据。

主键：`(order_id, player_id)`。

| 字段 | 类型 | 可空 / 默认 | 键 | 业务意义 |
|---|---|---|---|---|
| `order_id` | `VARCHAR(48)` | 非空；未设默认 | 联合PK / FK | 所属订单。 |
| `player_id` | `VARCHAR(48)` | 非空；未设默认 | 联合PK / FK | 参与服务成员。 |
| `name` | `VARCHAR(60)` | 非空；未设默认 | — | 参与时的名称快照。 |
| `position` | `INT` | 非空；未设默认 | — | 名单顺序；0为负责人，副手按序；分账尾差也按该顺序。 |
| `commission_bps` | `INT` | 可空；默认NULL | CHECK | V7新增；新制订单成员加入时的抽佣快照，0～10000；旧订单NULL，不追溯填充。 |
| `settlement_id` | `VARCHAR(48)` | 可空；未设默认 | — | 该成员本订单的收入记录ID，逻辑关联income_entry，可空。 |

数据库约束与索引：

- `PRIMARY KEY(order_id,player_id)`。
- `CONSTRAINT uk_member_position UNIQUE(order_id,position)`。
- `CONSTRAINT ck_member_commission CHECK(commission_bps IS NULL OR commission_bps BETWEEN 0 AND 10000)`（V7）。
- `FOREIGN KEY(order_id) REFERENCES club_order(id)`。
- `FOREIGN KEY(player_id) REFERENCES service_profile(id)`。
- 普通索引 `ix_member_player(player_id,order_id)`。
- 主键已单独列出；外键实现可能隐式建立支撑索引，实际索引名以 `SHOW INDEX` 为准。

<a id="busy-slot"></a>

### 15. `busy_slot` — 成员占单容量

一位成员最多一行占单；负责人/副手均占用，防止并发接入多个未结束服务。

主键：`(player_id)`。

| 字段 | 类型 | 可空 / 默认 | 键 | 业务意义 |
|---|---|---|---|---|
| `player_id` | `VARCHAR(48)` | 非空；未设默认 | PK / FK | 被占用的成员；主键直接保证一人只有一个容量占位。 |
| `order_id` | `VARCHAR(48)` | 非空；未设默认 | FK | 占用其容量的订单；完成、全退、改派或移除副手时释放。 |

数据库约束与索引：

- `FOREIGN KEY(player_id) REFERENCES service_profile(id)`。
- `FOREIGN KEY(order_id) REFERENCES club_order(id)`。
- 主键已单独列出；外键实现可能隐式建立支撑索引，实际索引名以 `SHOW INDEX` 为准。

<a id="order-event"></a>

### 16. `order_event` — 订单时间线

用户和后台在订单详情看到的创建、支付、派单、履约、售后等动态。

主键：`(id)`。

| 字段 | 类型 | 可空 / 默认 | 键 | 业务意义 |
|---|---|---|---|---|
| `id` | `VARCHAR(48)` | 非空；未设默认 | PK | 事件ID。 |
| `order_id` | `VARCHAR(48)` | 非空；未设默认 | FK | 关联订单。 |
| `at` | `BIGINT` | 非空；未设默认 | — | 事件时间。 |
| `actor` | `VARCHAR(60)` | 非空；未设默认 | — | 操作人名称/系统，不是账号外键。 |
| `label` | `VARCHAR(120)` | 非空；未设默认 | — | 事件摘要。 |
| `note` | `VARCHAR(500)` | 可空；未设默认 | — | 补充说明，可空。 |

数据库约束与索引：

- `FOREIGN KEY(order_id) REFERENCES club_order(id)`。
- 普通索引 `ix_event_order(order_id,at)`。
- 主键已单独列出；外键实现可能隐式建立支撑索引，实际索引名以 `SHOW INDEX` 为准。

<a id="payment-attempt"></a>

### 17. `payment_attempt` — 支付尝试

支付与业务订单分表；一个订单可能有历史尝试，但只接受一个成功收款归属。

主键：`(id)`。

| 字段 | 类型 | 可空 / 默认 | 键 | 业务意义 |
|---|---|---|---|---|
| `id` | `VARCHAR(48)` | 非空；未设默认 | PK | 支付尝试ID，通常PAY_前缀。 |
| `order_id` | `VARCHAR(48)` | 非空；未设默认 | FK | 所属业务订单。 |
| `user_id` | `VARCHAR(48)` | 非空；未设默认 | — | 付款用户ID，逻辑关联club_user，无独立数据库外键。 |
| `channel` | `VARCHAR(24)` | 非空；未设默认 | — | wechat/alipay；acceptance只存在内部验收包。 |
| `request_key` | `VARCHAR(80)` | 非空；未设默认 | — | 创建支付的幂等键，与user_id联合唯一。 |
| `amount` | `INT` | 非空；未设默认 | — | 本次应付金额分，必须与订单金额一致。 |
| `currency` | `VARCHAR(8)` | 非空；未设默认 | — | 币种，当前CNY。 |
| `status` | `VARCHAR(24)` | 非空；未设默认 | — | creating/pending/paid/closed/late_paid/duplicate_paid；unknown是预留未决状态，现有代码也会据此保护取消。 |
| `transaction_id` | `VARCHAR(120)` | 可空；未设默认 | UK | 渠道交易号，唯一且可空，防重复渠道交易。 |
| `merchant_id` | `VARCHAR(120)` | 可空；未设默认 | — | 渠道确认的商户标识，可空。 |
| `client_params` | `TEXT` | 可空；未设默认 | — | JSON文本，客户端调起支付的参数；未创建时可空。 |
| `created_at` | `BIGINT` | 非空；未设默认 | — | 支付尝试创建时间。 |
| `updated_at` | `BIGINT` | 非空；未设默认 | — | 最近状态更新时间。 |

数据库约束与索引：

- `CONSTRAINT uk_payment_request UNIQUE(user_id,request_key)`。
- `FOREIGN KEY(order_id) REFERENCES club_order(id)`。
- `transaction_id` 单列唯一约束。
- 普通索引 `ix_payment_order(order_id,status)`。
- 主键已单独列出；外键实现可能隐式建立支撑索引，实际索引名以 `SHOW INDEX` 为准。

<a id="payment-notification"></a>

### 18. `payment_notification` — 已处理支付通知

用通知事件主键去重，避免重复回调多次记收款。

主键：`(event_key)`。

| 字段 | 类型 | 可空 / 默认 | 键 | 业务意义 |
|---|---|---|---|---|
| `event_key` | `VARCHAR(160)` | 非空；未设默认 | PK | 渠道名:通知事件ID，主键。 |
| `payment_id` | `VARCHAR(48)` | 非空；未设默认 | FK | 对应支付尝试。 |
| `received_at` | `BIGINT` | 非空；未设默认 | — | 服务端接受并记录该通知时间。 |

数据库约束与索引：

- `FOREIGN KEY(payment_id) REFERENCES payment_attempt(id)`。
- 主键已单独列出；外键实现可能隐式建立支撑索引，实际索引名以 `SHOW INDEX` 为准。

<a id="refund-request"></a>

### 19. `refund_request` — 退款申请

保留售后审核和渠道退款过程；订单上的refund字段是当前摘要。

主键：`(id)`。

| 字段 | 类型 | 可空 / 默认 | 键 | 业务意义 |
|---|---|---|---|---|
| `id` | `VARCHAR(48)` | 非空；未设默认 | PK | 退款申请ID，通常RF_前缀。 |
| `order_id` | `VARCHAR(48)` | 非空；未设默认 | FK | 所属订单。 |
| `payment_id` | `VARCHAR(48)` | 非空；未设默认 | FK | 原收款支付尝试，原路退款依据。 |
| `amount` | `INT` | 非空；未设默认 | — | 本次申请退款金额分，1～订单金额。 |
| `status` | `VARCHAR(24)` | 非空；未设默认 | — | pending待审 / processing渠道中 / rejected拒绝 / refunded已确认。 |
| `reason` | `VARCHAR(200)` | 非空；未设默认 | — | 原因；用户可不填，由服务端补默认文本后落库，所以字段本身非空。 |
| `review_note` | `VARCHAR(500)` | 可空；未设默认 | — | 审核说明，可空。 |
| `created_at` | `BIGINT` | 非空；未设默认 | — | 申请时间。 |
| `reviewed_at` | `BIGINT` | 可空；未设默认 | — | 审批处理时间，可空；不是渠道退款成功时间字段。 |
| `channel_refund_id` | `VARCHAR(120)` | 可空；未设默认 | UK | 渠道退款号，唯一且可空。 |

数据库约束与索引：

- `FOREIGN KEY(order_id) REFERENCES club_order(id)`。
- `FOREIGN KEY(payment_id) REFERENCES payment_attempt(id)`。
- `channel_refund_id` 单列唯一约束。
- 主键已单独列出；外键实现可能隐式建立支撑索引，实际索引名以 `SHOW INDEX` 为准。

<a id="income-entry"></a>

### 20. `income_entry` — 成员收入记账

每个订单每位成员最多一个收入份额；credited不代表真实款项已转到成员账户。

主键：`(id)`。

| 字段 | 类型 | 可空 / 默认 | 键 | 业务意义 |
|---|---|---|---|---|
| `id` | `VARCHAR(48)` | 非空；未设默认 | PK | 收入记录ID，通常INC_前缀；接口常称settlementId。 |
| `order_id` | `VARCHAR(48)` | 非空；未设默认 | FK | 来源订单。 |
| `player_id` | `VARCHAR(48)` | 非空；未设默认 | — | 收入所属成员ID，逻辑关联service_profile，无数据库外键。 |
| `player_name` | `VARCHAR(60)` | 非空；未设默认 | — | 记账时成员名称快照。 |
| `amount` | `INT` | 非空；未设默认 | — | 该成员分得金额分，不是全团队收入。 |
| `status` | `VARCHAR(16)` | 非空；未设默认 | — | 当前写credited已记账；paid为实际转账完成语义，当前正式转账尚未实现。 |
| `created_at` | `BIGINT` | 非空；未设默认 | — | 记账时间。 |
| `paid_at` | `BIGINT` | 可空；未设默认 | — | 真实转账确认时间，当前常为NULL。 |

数据库约束与索引：

- `CONSTRAINT uk_income_share UNIQUE(order_id,player_id)`。
- `FOREIGN KEY(order_id) REFERENCES club_order(id)`。
- `CONSTRAINT ck_income_amount CHECK(amount>=0)`。
- 普通索引 `ix_income_player(player_id,created_at)`。
- 主键已单独列出；外键实现可能隐式建立支撑索引，实际索引名以 `SHOW INDEX` 为准。

<a id="payout"></a>

### 21. `payout` — 成员转账记录

与收入一对一的真实打款待办；当前只创建awaiting_channel，不会真实转账。

主键：`(id)`。

| 字段 | 类型 | 可空 / 默认 | 键 | 业务意义 |
|---|---|---|---|---|
| `id` | `VARCHAR(48)` | 非空；未设默认 | PK | 转账待办ID，通常PO_前缀。 |
| `income_id` | `VARCHAR(48)` | 非空；未设默认 | UK / FK | 关联收入记录，唯一，避免同份收入重复创建转账。 |
| `amount` | `INT` | 非空；未设默认 | — | 待转账金额分，来源该成员收入份额。 |
| `status` | `VARCHAR(24)` | 非空；未设默认 | — | 当前awaiting_channel，表示等待转账渠道接入。 |
| `channel_reference` | `VARCHAR(120)` | 可空；未设默认 | UK | 渠道打款流水，唯一且可空。 |
| `created_at` | `BIGINT` | 非空；未设默认 | — | 转账待办创建时间。 |
| `updated_at` | `BIGINT` | 非空；未设默认 | — | 转账待办最近更新时间。 |

数据库约束与索引：

- `FOREIGN KEY(income_id) REFERENCES income_entry(id)`。
- `income_id` 单列唯一约束。
- `channel_reference` 单列唯一约束。
- 主键已单独列出；外键实现可能隐式建立支撑索引，实际索引名以 `SHOW INDEX` 为准。

<a id="background-task"></a>

### 22. `background_task` — 持久化后台任务

应用重启可继续处理任务；不是Redis队列。业务和入队在同一事务内完成。

主键：`(id)`。

| 字段 | 类型 | 可空 / 默认 | 键 | 业务意义 |
|---|---|---|---|---|
| `id` | `VARCHAR(48)` | 非空；未设默认 | PK | 任务ID，通常task_前缀。 |
| `type` | `VARCHAR(32)` | 非空；未设默认 | — | CLOSE_ORDER/PAYMENT_CREATE/PAYMENT_QUERY/REFUND/PAYOUT/PAYMENT_EXCEPTION。 |
| `aggregate_id` | `VARCHAR(48)` | 非空；未设默认 | — | 被处理对象ID，类型决定是订单、支付、退款或转账；逻辑关联，无多表外键。 |
| `state` | `VARCHAR(16)` | 非空；未设默认 | — | pending待执行/running租约中/done完成/blocked渠道未接/failed多次失败。 |
| `run_at` | `BIGINT` | 非空；未设默认 | — | 下次计划执行时间。 |
| `lease_until` | `BIGINT` | 可空；未设默认 | — | 当前执行租约截止时间，可空；超时可重新认领。 |
| `attempts` | `INT` | 非空；默认`0` | — | 已认领尝试次数；达到8次失败后不再普通重试。 |
| `last_error` | `VARCHAR(200)` | 可空；未设默认 | — | 脱敏的最近问题说明，可空，不存原始渠道异常或凭据。 |

数据库约束与索引：

- `CONSTRAINT uk_task_aggregate UNIQUE(type,aggregate_id)`。
- 普通索引 `ix_task_due(state,run_at,lease_until)`。
- 主键已单独列出；外键实现可能隐式建立支撑索引，实际索引名以 `SHOW INDEX` 为准。

<a id="audit-log"></a>

### 23. `audit_log` — 全局操作审计

内部操作审计，与订单详情时间线分开保存。管理后台自 2026-12-06 起移除审计查询和概览动态。

主键：`(id)`。

| 字段 | 类型 | 可空 / 默认 | 键 | 业务意义 |
|---|---|---|---|---|
| `id` | `VARCHAR(48)` | 非空；未设默认 | PK | 审计记录ID。 |
| `at` | `BIGINT` | 非空；未设默认 | — | 操作时间。 |
| `actor` | `VARCHAR(60)` | 非空；未设默认 | — | 名称/系统标记，不是员工ID外键。 |
| `action` | `VARCHAR(80)` | 非空；未设默认 | — | 登录、审核、派单、记账、封禁等动作。 |
| `target` | `VARCHAR(120)` | 非空；未设默认 | — | 关联业务对象ID或IP等文本，可能不是订单，无数据库外键。 |
| `detail` | `VARCHAR(500)` | 非空；未设默认 | — | 脱敏操作说明，不应保存口令、验证码、密钥或完整SQL参数。 |

数据库约束与索引：

- 普通索引 `ix_audit_date(at)`。
- 主键已单独列出；外键实现可能隐式建立支撑索引，实际索引名以 `SHOW INDEX` 为准。

<a id="idempotency-request"></a>

### 24. `idempotency_request` — 订单创建幂等记录

同一用户重复提交同一请求号时返回原订单，避免网络重试创建多单。

主键：`(owner_id, request_key)`。

| 字段 | 类型 | 可空 / 默认 | 键 | 业务意义 |
|---|---|---|---|---|
| `owner_id` | `VARCHAR(48)` | 非空；未设默认 | 联合PK | 创建订单的用户ID，逻辑关联club_user。 |
| `request_key` | `VARCHAR(80)` | 非空；未设默认 | 联合PK | 客户端幂等请求键；与owner_id联合主键。 |
| `request_hash` | `VARCHAR(64)` | 非空；未设默认 | — | 请求体规范化后的SHA-256；同键不同内容返回409。 |
| `order_id` | `VARCHAR(48)` | 非空；未设默认 | FK | 第一次成功创建的订单。 |
| `created_at` | `BIGINT` | 非空；未设默认 | — | 幂等记录写入时间。 |

数据库约束与索引：

- `PRIMARY KEY(owner_id,request_key)`。
- `FOREIGN KEY(order_id) REFERENCES club_order(id)`。
- 主键已单独列出；外键实现可能隐式建立支撑索引，实际索引名以 `SHOW INDEX` 为准。

## Flyway系统表：`flyway_schema_history`

这是第25张表，由Flyway维护，业务接口不直接编辑。以下字段核对本项目打包使用的Flyway 12.4.0 MySQL建表定义；真实实例仍可用SHOW CREATE TABLE确认。不要手工删除、篡改成功状态或编造checksum以跳过迁移。

主键：`installed_rank`。success有普通查询索引。

| 字段 | 类型 | 可空 / 默认 | 意义 |
|---|---|---|---|
| `installed_rank` | `INT` | 非空；PK | 迁移记录安装顺序；不等于产品版本 |
| `version` | `VARCHAR(50)` | 可空 | 版本迁移编号；可重复迁移等特殊记录可能为空 |
| `description` | `VARCHAR(200)` | 非空 | 迁移描述 |
| `type` | `VARCHAR(20)` | 非空 | 迁移类型，例如SQL/JDBC；Java迁移也是有记录的 |
| `script` | `VARCHAR(1000)` | 非空 | SQL文件名或Java迁移类标识 |
| `checksum` | `INT` | 可空 | 已执行内容校验和，用于发现历史迁移变动 |
| `installed_by` | `VARCHAR(100)` | 非空 | 执行迁移的数据库账号 |
| `installed_on` | `TIMESTAMP` | 非空，默认CURRENT_TIMESTAMP | 安装时间，区别于业务表毫秒时间 |
| `execution_time` | `INT` | 非空 | 执行耗时，毫秒 |
| `success` | `BOOL` | 非空 | 是否成功，不应手动改值伪装通过 |

## 状态字典与易混淆字段

| 位置 | 值与含义 |
|---|---|
| `club_order.status` | unpaid待付款；waiting待接单；accepted待开始；serving服务中；confirming待买家确认；completed已完成；cancelled已取消 |
| `club_order.refund_status` | none无售后；pending待审核；processing渠道退款中；refunded已确认退款；rejected申请被拒 |
| `qualification_application.status` | pending资料待审；assessment专项考核；approved通过；rejected未通过 |
| `income_entry.status` | credited已记账；paid已转账语义，当前正式渠道尚未实现 |
| `payout.status` | 当前只写awaiting_channel；不能据此声称已打款 |
| `background_task.state` | pending等待；running租约执行中；done完成；blocked渠道/补偿待接入；failed重试次数耗尽 |
| `payment_attempt.status` | creating准备中；pending等待支付；paid成功；closed已关单；late_paid已关订单迟到收款；duplicate_paid重复收款；unknown为受保护的预留未决状态 |

### 多份订单与金额

```text
新组队总小时数 = quantity（copies固定1）
护航购买份数   = copies
组队总履约小时 = quantity × copies
订单总价（分） = unit_price × quantity × copies
整单预计收入   = floor((amount − 已确认退款额) × (10000 − commission_bps) / 10000)
```

新组队示例：每小时6800分、选3小时，quantity=3、copies=1，amount=20400分、earnings=16320分。历史quantity=1、copies=3的同价订单保持原数据，总履约仍为3小时。护航quantity固定1，copies表示约定任务的购买份数，完成验收需覆盖全部份数。

多人协作的earnings先按人数整除，再按position顺序给尾差补1分；`income_entry.amount`才是每个人的实际记账份额。订单上的settlement_id不是另一个“结算批次表”；目前没有名叫settlement的业务表。

### 哪些数据不是独立列/表

| HTTP/UI数据 | 实际来源 |
|---|---|
| `busy`、接单中/服务中 | 结合service_profile.available和busy_slot计算；没有service_profile.busy列 |
| `qualificationGames/qualifications` | 聚合service_qualification，非service_profile里的两列 |
| `team/timeline` | order_member / order_event，不是club_order里的JSON字段 |
| `settlementStatus` | 聚合成员收入状态；不是club_order的持久化列 |
| 游戏目录/区服 | CatalogService.GAMES代码常量；没有game、region表 |
| 默认20%、10分钟、名称公告 | ClubController当前返回固定规则；没有club_settings表 |
| 公共池 | `PublicOrderPool` 进程缓存或可选 Redis ID 索引，订单以 `club_order` 为准 |
| 随机分配 | 官方卡片文案；付款后入公共池，不是数据库随机选人功能 |
| 电话明文、登录原始token、验证码 | 不在库中明文保存；文档也不保存真实值 |
| UI使用“1.0.1” | 功能/产品维护版本，不是数据库业务记录，不等于FlywayV5 |

## 在DMS里怎样核查（只读SQL）

先选中自己的业务库，不操作mysql、information_schema等系统表的数据。下列语句只查询结构/业务概览，不修改记录：

```sql
-- 看某张表的实际列、约束、字符集与索引。
SHOW CREATE TABLE club_order;
SHOW INDEX FROM club_order;

-- 核对当前迁移。
SELECT installed_rank, version, description, type, installed_on, success
FROM flyway_schema_history ORDER BY installed_rank;

-- 查业务列结构，不需要导出用户数据。
SELECT TABLE_NAME, COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE, COLUMN_DEFAULT, COLUMN_KEY
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE()
ORDER BY TABLE_NAME, ORDINAL_POSITION;

-- 订单概览；只用真实已知ID查询详情，避免SELECT *导出认证材料。
SELECT id, service_type, quantity, copies, amount, earnings, status, refund_status
FROM club_order ORDER BY created_at DESC LIMIT 50;

-- 授权项目和正在占用的订单。
SELECT player_id, game_id, service_type, granted_at FROM service_qualification;
SELECT player_id, order_id FROM busy_slot;
```

DMS结构信息里`COLUMN_KEY=MUL`可能是普通索引或组合键的一部分，不能只看这一列就推断外键/完整联合唯一键；应结合SHOW CREATE TABLE和SHOW INDEX。

## 修改数据库时需要同步什么

1. 增加新Flyway迁移；同时覆盖SQL和Java迁移目录检查，避免同版本SQL/Java重号。不要覆盖旧迁移。
2. 明确新字段对旧行的默认值、历史金额/时间是否保留，以及约束是否会被历史数据触发。
3. 更新Rows、MyBatis读写、Service计算、API类型、Mock、前端和三份手册中相关部分；字段snake_case/camelCase要一致。
4. 当前RDS应用账号不具备ALTER权限。由管理入口先执行审阅过的DDL，再发布能识别预建结构的迁移；不要给应用账号授予全局管理权限解决临时问题。
5. 验证唯一约束、并发接单、重复回调、记账去重和多份金额。自动化测试使用隔离测试库，不指向当前业务库。
6. 应用脚本回退只恢复旧程序，不会自动回退表结构。删除列、改字段含义等不兼容变更必须另定迁移/恢复方案。

一般不要直接改订单的status、paid_at、earnings或删除busy_slot来模拟业务操作，这会绕过权限、资金状态、任务、时间线和缓存失效。结构调整不等于业务状态调整。当前没有面向用户/后台的订单永久删除API；需要清理指定数据时应逐项核对关联记录并使用事务。

## 1.0.1 开发记录（未正式发布）

| 日期 | 结构与含义 | 历史数据 / 验证 |
|---|---|---|
| 2026-10-26 | 将V1～V5整理为24张业务表完整字段字典，附Flyway历史表 | V5的copies对旧单补1，保留金额/收入；已验证云端V5和健康；本次只生成文档，不改库 |
| 2026-10-26 | service_profile.available写权限仅由平台控制，用户端只读；旧用户写入口403 | 没有DDL和数据迁移，不改旧值；busy_slot占用和释放仍决定实时服务状态，产品版本仍1.0.1 |
| 2026-10-27 | V6增加订单联系方式密文字段 | 旧单NULL；先DDL后后端和前端；产品版本仍1.0.1 |
| 2026-10-27 | 本人注册号码作为招募电话默认值，读取已有login_identity加密身份 | 无DDL和数据回填，仍V6；43项后端及9项验收HTTP测试通过；云端新包健康UP，不修改历史订单或登录号码 |

以后记录格式：`日期｜V迁移编号｜表/字段/约束｜为什么改｜旧数据如何处理｜先后发布顺序｜验证结果`。不把人员、订单或测试数据增删记作新产品版本。


### 2026-10-27 V6 发布与回退

先由数据库管理员在norman_acceptance的club_order增加contact_phone_enc VARCHAR(256) NULL、contact_wechat_enc VARCHAR(512) NULL；再部署服务端自动登记V6，健康后切换新版H5。V6检查字段是否已存在，兼容应用普通读写账号。旧订单不回填联系方式，不变更quantity/copies/amount/earnings。回退应用可保留两个新增列，不删除联系人数据或回退Flyway历史；应用加密密钥必须与配置一并保留。数据库字典只描述字段，不保存真实联系方式。


2026-10-27 验证记录：96项TypeScript业务测试、类型检查、42项普通后端测试、9项验收HTTP测试通过，H5与小程序构建通过；云端已核验V6，用户端/后台HTTP 200、API健康UP。招募文案和独立路由为后续前端修订，已重新构建并通过云端界面检查。小程序仍仅编译校验，未做微信真机验收。产品版本保持1.0.1（未正式发布）。

2026-10-27 注册手机号默认值来源：按当前用户ID读取已有login_identity(provider=phone,app_id为空)的subject_cipher，由应用解密给本人招募表单；不新增字段或迁移，仍为V6。订单可另留电话，contact_phone_enc与登录subject_cipher分别保存，互不覆盖。无短信身份不做号码回填，不给体验账号伪造号码。

### 2026-10-27 V7 成员抽佣

service_profile新增commission_bps INT NOT NULL DEFAULT 2000及ck_profile_commission范围约束；club_order新增member_commission BOOLEAN NOT NULL DEFAULT FALSE；order_member新增commission_bps INT NULL及ck_member_commission范围约束。各主键、外键和成员顺序唯一约束不变。Java V7支持管理员预建列和同名CHECK后由普通应用账号登记迁移。DDL见deploy/rds/member-commission-v7.sql。

旧档案默认20%；旧订单标记FALSE，旧成员比例NULL，历史amount/commission_bps/earnings/income_entry不修改。新订单TRUE，各参与人在加入时复制档案比例，净收入按各自分得服务金额分别扣佣；该快照不随管理员之后改档案而变化。部署先DDL再应用和前端；新制订单产生后不可回退到旧算法应用，不能删除新增列或回退迁移记录。

V7交付验证：2026-10-27通过DMS预建三列及两个范围约束，部署应用登记Flyway V7；核对迁移前订单均保持旧模式，未重算历史金额或结算。48项后端及9项验收HTTP测试通过，API健康UP。相关字段、主键、约束与回退限制已同步本手册；产品版本仍1.0.1。


## 2026-10-28 支付通知归属校验（无迁移，仍V7）

`payment_notification.event_key` 仍为 `channel:eventId` 主键，`payment_id` 仍关联唯一通知所属支付尝试。服务端现在读取已有事件的 payment_id，只有同一支付单才按幂等成功处理，跨单复用事件返回409；已有 payment_attempt.transaction_id 也不能被同事件替换。通知与支付/订单状态在一个事务确认。未增删表、字段、索引或历史记录，Flyway仍V7，产品仍1.0.1未正式发布。

### 2026-10-31 开发记录

身份登记与加密存储、Bitmap预筛和唯一索引、成年或入驻下单规则、短信/密码登录注册分离、找回密码、注销账号；产品保持1.0.1未正式发布。验证通过：68项普通服务端测试（含独立迁移和密码重置并发回归）、9项验收HTTP测试、109项TypeScript测试及类型检查；普通HTTP/验收H5和小程序构建通过。DMS核验Flyway V8、7个用户新增字段、短信用途字段及证件唯一索引；云端实际验证未登记未入驻拦截、跳转实名页面和已入驻豁免，未提交真实证件或创建订单。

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

### 2026-11-27 公共接单池缓存

服务端可以在 Redis 缓存候选订单 ID。缓存命中后仍由 MySQL 查询 `club_order` 并按当前状态筛选。已用本地 H2 和 Redis 7.4.12 验证订单筛选与并发抢单，无新增迁移。

### 2026-11-27 V10 清理个人商品

V10 已在 H2 与隔离的 MySQL 8.4.11 验证。直接迁移和管理员预执行后由 DML 账户登记两条路径均通过。验证了个人商品清除、数据库拒绝新增私人记录，以及平台商品、订单、付款、钱包和提现记录完整保留。

### 2026-11-28 品牌显示

「君茂电竞」由应用展示层处理。旧官方商品字段和既有订单标题快照保留，新订单按当前官方商品展示标题创建快照。品牌更名无需新增 Flyway 迁移。

### 2026-11-28 品牌名称更正

当前目录展示名称为「君茂竞技」，新订单按当前官方商品标题生成快照。

### 2026-12-04 云端 V10/V11 迁移

确认目标 RDS 手动快照成功后，使用 DMS 预建 V11 状态表，暂停旧验收服务，再执行 V10 商品目录清理和约束变更。新版应用以原普通数据库账号成功登记 Flyway V10、V11。核验个人商品归零、平台商品保留，订单、协作记录、支付、退款和钱包等表的迁移前后计数一致。旧验收构建回退需先使用隔离环境验证 V9 的恢复方案。

### 2026-12-05 网页支付渠道扩展

沿用 Flyway V11。新支付尝试在 `payment_attempt.channel` 中写入 `wechat_h5` 或 `wechat_native`；已有 `wechat` 行仍表示 JSAPI。H5 的 `client_params` 在创建阶段保存服务端预下单所需的客户端 IP，用户接口仅向订单本人返回待付款阶段的调起参数。H5/Native 下单成功后改存带失效时间的动作，查单和退款使用原支付尝试号。原订单、账务和退款无需回填。先发布支持全部渠道的后端与前端，再启用已获批的商户渠道。

### 2026-12-05 身份填报按账号独立保存

本地 H2 回归验证 V11 原结构允许多个已填报账号的摘要均为 `NULL`，并继续拒绝重复的非空摘要；集成测试验证已有同证历史摘要时两新账号仍可提交，旧密文、摘要、提交时间和同意版本保留。RDS 沿用原读写权限及 Flyway V11。产品版本保持 1.0.1。

## V12 个人与护航头像

| `account_avatar` 字段 | 类型 | 用途 |
|---|---|---|
| `user_id` | VARCHAR(48) | 主键，外键关联 `club_user.id`。每个账号至多一行 |
| `user_jpeg` | BLOB，可空 | 本人在「我的」使用的头像 |
| `escort_jpeg` | BLOB，可空 | 通过考核的护航者公开头像，公开取图同时校验账号状态与专项资格 |

V12 新增独立表，现有账号无需回填，空值显示默认头像。昵称使用 `club_user.name`，同步到 `service_profile.name`。护航简介保存在现有 `service_profile.bio`。头像和简介在账号注销时清除，商品和历史订单继续使用现有表和快照。新指定订单写入已有的 `preferred_player_id`、`preferred_player_name`，商品上下架仍使用 `product.active`。

上线先备份目标库，由 DBA 执行 [V12 建表文件](../../server/src/main/resources/db/schema/account-avatars-v12.sql)。部署后端由普通应用账号登记 V12，验证账号资料及公开目录后发布两端前端。应用回退保留 V12 表及新头像数据。

在隔离 H2 验证了从 V11 自动升级，以及 DBA 预建后仅有 DML 权限的身份登记 V12。已有用户可直接保存头像，外键拒绝不存在的账号。

2026-12-05 生产部署 `d7e16fa` 前，对原 RDS 业务库完成逻辑备份并通过解密完整性校验。随后在 DMS 预建空头像表，核验字段、主键及账号外键。新版主服务启动后，核验 Flyway V12 登记成功。该迁移只新增头像表，既有账号、商品、订单和账务沿用原表及记录。

## V13 小程序金币支付

`wechat_virtual_payment_context` 以 `payment_id` 关联订单付款尝试，固定 `app_id`、`offer_id` 和加密的 `openid_cipher`。扣币、退币重试使用加密的请求 IP 快照、认领期限及稳定单号。微信会话密钥只在请求期间用于签名。

`wechat_virtual_recharge` 独立保存充值单号、关联付款尝试、人民币分金额、充值时记录的目标余额、状态、渠道单号、现金退款标识和创建时间。按付款尝试及充值状态索引。充值单状态与招募订单的扣币状态分别更新。

`payment_attempt.channel` 新增 `wechat_virtual`。虚拟支付成员收入以 `virtual_pending` 进入待渠道对账统计，不计入可提现余额。既有网页支付、Native、沙箱、钱包和提现记录无需回填。

2026-12-05 在隔离数据库验证 Flyway 登记 V13、充值单与付款尝试的关联、未确认扣币保留订单及钱包待对账状态。

同日 15:43（上海时间）核验了生产库 AES-GCM 加密备份，覆盖 V12 的 34 张表、511 行。随后 DBA 通过 DMS 在原 RDS 执行两条建表语句和一条建索引语句。服务端先在 Flyway 仍为 V12 时核对所需结构，再启动新版后端。15:53:30 已确认生产 Flyway 登记 V13，随后切换网页前端。小程序金币收款继续关闭。[V13 建表文件](../../server/src/main/resources/db/schema/wechat-virtual-payments-v13.sql)

### 2026-12-05 小程序钱包 V14 与 V15

- V14 使用 `server/src/main/resources/db/schema/wechat-coin-wallet-v14.sql` 新增 `wechat_coin_wallet_recharge`。主键 `id` 为微信商户充值单号。行存账号 ID、请求号哈希、小程序 AppID、OfferID、加密 OpenID、整数金币数、状态、微信交易号、现金退款单号和创建时间。唯一约束覆盖账号与请求哈希、AppID 与交易号，以及 AppID 与退款单号。按本人账号和创建时间索引。状态为 `pending`、`paid`、`closed`、`review`、`refunded`。不回填原差额充值、订单或钱包流水。
- V15 使用 `server/src/main/resources/db/schema/bank-verification-v15.sql` 在 `member_bank_account` 新增可空 `verification_provider VARCHAR(32)`。只在阿里云三要素核验成功后保存 `aliyun_bank_meta_3`，原银行卡以 NULL 保留，可从 H5 或小程序重新核验。两端新提现要求通过核验。历史提现卡快照和审核状态沿用现有记录。
- 发布顺序为 DBA 备份并预建 V14 表和索引、执行 V15 列变更，再部署应用，由 Flyway 校验并登记迁移。应用账号沿用 DML 权限。最后更新小程序构建。
- 2026-12-05 生产 RDS 手工快照 `3264714065` 成功后，在原库预建 V14/V15。核对新充值表为空、历史银行卡来源列为 NULL，并移除临时迁移账号。17:50（上海时间）主服务确认 Flyway 迁移至 V15。

### 2026-12-05 后台用户删除与接单禁用

- 复用 `club_user.closed_at` 与 `disabled` 实现账号关闭，已关闭账号从正常成员目录筛除。清理登录身份、授权状态、头像和收款银行卡等账号资料，保留账户主键以及订单、支付、钱包流水和提现历史中的关联。
- 禁止接单复用 `service_profile.available`，只影响新业务的成员选择。此项变更无需新增迁移，既有数据保持原接单状态。
- 公网切换前确认 RDS 快照 `3265040203` 完成，切换前后生产 Flyway 均为 V15。

### 2026-12-06 微信联系号 V16

- V16 为 `login_identity` 增加可空的 `contact_wechat_cipher VARCHAR(512)`。公开微信号由本人输入并加密，存入当前小程序绑定身份；旧记录为 NULL。订单继续在已有联系快照中保留下单时的联系方式。
- RDS 先由 DBA 预建可空列，再由新版后端校验并登记 Flyway V16。回滚应用保留新增列。历史订单与交易清理是单独的、由所有者授权的一次性操作。

### 2026-12-06 生产测试数据清理

RDS 手工快照 `3265555731` 成功后，在公网写入暂停期间执行单个事务，外键保持启用。清除 27 笔订单及其依赖记录、225 条历史操作日志和 5 个普通测试账号。提交前确认普通账号剩余 2 个且分别匹配所有者指定的保留对象，并复核商品及员工账号数量。线上普通的管理员删除流程继续按原有账户关闭规则运行。此操作仅清理应用数据库，微信侧交易记录仍由微信保存。

### 2026-12-06 新增商品与退款续办

- 新增商品复用 `product` 表，`seller_type='club'`、两个卖家关联字段为空、初始 `active=false`。上架再进入公共目录。
- 金币退款复用原退款单、支付上下文和后台任务表。处理状态覆盖等待渠道和等待微信会话续办，渠道结果未知时保留处理状态并记录财务核对任务。签名用的微信会话密钥仅在服务进程内加密缓存。
- 两项均无需数据回填或迁移，沿用 Flyway V16。

### 2026-12-06 订单自动确认与钱包余额

- 完成提交时间取 `order_event` 中本次「服务已结束，等待用户确认」事件的时间。后台使用 `background_task` 的 `AUTO_CONFIRM_ORDER` 类型及其原有唯一约束、到期时间和租约处理。未确认的旧订单取已有事件恢复，表结构无需变更。
- 买家确认和到期确认均更新 `club_order` 完成状态，在同一事务关联 `income_entry`、`wallet_income` 和 `wallet_entry`。钱包人民币余额是待结算与可提现之和，小程序支付记账的 `virtual_pending` 单独展示，不因此转为可提现。

### 2026-12-06 微信虚拟支付对账 V17

- `wechat_virtual_settlement_receipt` 保存来源充值单号、微信结算流水、小程序、OfferID、付款身份的带密钥摘要、微信支付及结算时间和可分配净额（整数分）。本地充值单号、微信流水分别唯一。累计分配不得超出已核验净额。`wechat_virtual_settlement_allocation` 以订单 ID、凭证 ID 为联合主键，保存每笔凭证分配金额、处理人及时间，关联原订单与凭证。
- 自动对账足额时，在同一事务更新凭证累计分配、插入分配和 `wallet_entry.kind='virtual_release'`，并切换对应原 `wallet_income.fund_mode`。原记账金额与 `release_at` 保持。迁移时仅建表和索引，旧金币收入由后台任务在有匹配现金凭证后结算。
- 部署顺序是先备份原库，再由 DBA 执行 [`wechat-virtual-settlement-v17.sql`](../../server/src/main/resources/db/schema/wechat-virtual-settlement-v17.sql)，最后由应用校验、登记 Flyway V17。应用账号沿用 DML 权限。回退应用保留两张表和所有凭证、分配与钱包流水。
- 本次以 RDS 快照 `3265621654` 作为迁移前恢复点。预建后的两张表均为空，原业务表未改写，临时迁移账号已撤销。10:49（上海时间）主服务完成 Flyway V17 校验和登记。后台沿用 `background_task` 存储对账任务的运行时间和租约。

### 2026-12-06 金币收入解冻期限 V18

- `wallet_income.release_at` 仍是最早可提现的时间。已完成且原始收款可追溯的金币订单收入，以 `club_order.finished_at + 259200000` 毫秒计算。渠道核验成功时保留该期限。历史记录包括渠道待核验和已归类为人民币钱包的金币报酬，已冻结及已付款金额、历史申请和流水保持原值。普通人民币与模拟收入沿用原记录。
- 发布时先完成数据库备份，再由应用账号通过 Flyway 执行 V18。迁移仅需 DML 权限。后续提现以更新后的期限和实际渠道资金状态为准。
- 21:13（上海时间），应用以 RDS 手工快照 `3266175929` 为迁移前恢复点，完成 Flyway V18。只读检查确认符合迁移条件的历史记录均使用原确认时间起算的新期限。

### 2026-12-06 普通微信订单提现期限 V19

- 通过原订单、实付记录、成员报酬及已核验支付证据关联历史普通微信报酬。V19 将满足条件且仍晚于确认完成时间的 `wallet_income.release_at` 调整为原订单的 `finished_at`。报酬额、售后状态、已冻结款项、提现申请与支付流水保持原值。金币与模拟收入沿用各自的原日期和分类。
- 部署顺序为完成生产备份、由应用以 DML 权限执行 V19、只读复核符合条件的历史期限，再开放新服务流量。版本号仍为 1.0.1。
- 21:53（上海时间），生产以 RDS 快照 `3266205735` 为迁移前恢复点完成 V19。只读校验确认符合条件的普通收款收入已应用新期限，并复核了 V18 的金币解冻日期。

### 2026-12-06 微信零钱提现 V20（已由 V21 移除）

- `wallet_wechat_authorization` 记录成员在指定小程序 AppID 和出款商户下的授权申请编号、微信授权编号、状态、收款和实名的带密钥摘要。`wallet_wechat_payout` 记录提现关联的出款身份、加密实名快照、已实际到账金额、任务时间和租约。`wallet_wechat_bill` 记录每个子转账的固定单号、金额、额度日期和微信单号。`wallet_wechat_merchant_quota` 提供每个出款商户的额度预占事务锁。
- `withdrawal_request` 的银行账户快照字段允许为空，供零钱申请使用。`withdrawal_allocation.settled_amount` 记录该分配中已确认的分笔到账金额。旧申请按照关联记录区分渠道，既有银行卡账户、金额、提现流水和历史结算不回填重算。
- RDS 先做快照，再由 DBA 执行 [`wechat-balance-withdrawals-v20.sql`](../../server/src/main/resources/db/schema/wechat-balance-withdrawals-v20.sql)。部署后由应用核验表、列和索引并登记 Flyway V20。应用账号沿用 DML 权限。核对出款商户、权限、AppID、凭据及限额后可开启 `CLUB_WECHAT_TRANSFER_ENABLED`，实际到账由微信转账查单确认。
- 生产通过 RDS 快照 `3266266802` 建立恢复点，预建后的新增表为空，原提现申请及流转数据保留，临时 DDL 账号已移除。23:09（上海时间）生产 Flyway 完成 V20 核验和登记。

### 2026-12-07 移除微信零钱提现 V21

- V21 删除 V20 新增的 `wallet_wechat_authorization`、`wallet_wechat_payout`、`wallet_wechat_bill`、`wallet_wechat_merchant_quota` 四张表和 `withdrawal_allocation.settled_amount` 列，并把 `withdrawal_request` 的 `holder_cipher`、`number_cipher`、`bank_name`、`last_four` 改回 NOT NULL。提现申请重新只保存银行卡快照。V20 迁移文件保留不动，避免已登记环境的校验和不一致。
- 旧数据：零钱收款授权申请记录随表删除。只要存在零钱出款单或转账子单、任一分配有已到账金额，或有提现申请缺少银行卡快照，V21 就中止，不删除任何数据。这种情况先人工核对零钱出款，再执行迁移。银行卡提现申请、分配、收入和流水不改写。
- 发布顺序：先做 RDS 快照，再只读确认 `wallet_wechat_payout` 和 `wallet_wechat_bill` 为空。由 DBA 执行 [`remove-wechat-balance-withdrawals-v21.sql`](../../server/src/main/resources/db/schema/remove-wechat-balance-withdrawals-v21.sql)，再部署新版后端，由应用核验结构并登记 Flyway V21。不要先部署新版后端：旧版服务仍会读写这些表。2026-12-07 14:48（上海时间）已在生产完成：以 RDS 手工快照 `3267120866` 建立恢复点，只读确认 4 张零钱表均为空、原银行卡提现 1 笔保留，停旧服务后由临时 DDL 账号执行 V21 并立即删除临时账号，新版应用完成 V21 登记。
- 验证：H2 迁移测试覆盖 V20→V21 删除表和列、保留银行卡申请、恢复 NOT NULL 约束、重复迁移幂等，以及存在零钱出款单时拒绝迁移。

### 2026-12-07 小程序微信头像昵称 V22

- V22 为 `login_identity` 增加可空的 `wechat_nickname_cipher VARCHAR(512)` 和 `wechat_avatar_jpeg BLOB`，只给 `wechat-mini` 绑定身份写入。账号注销删除登录身份时，这两列随记录删除。
- 旧数据：已有绑定的两列为 NULL，用户可以在账号安全页补充；`contact_wechat_cipher` 保留，但不再写入。历史订单的联系微信号快照不变。
- 发布顺序：先做 RDS 快照，由 DBA 执行 [`wechat-profile-v22.sql`](../../server/src/main/resources/db/schema/wechat-profile-v22.sql)，再部署新版后端，由应用核验两列并登记 V22（只有一列存在时迁移中止）。V21 和 V22 一起发布时，先执行 V21 的 DDL，再执行 V22 的 DDL。2026-12-07 14:48（上海时间）随 `20261207-bank-wechat-profile-4c92d17` 完成生产预建与 Flyway V22 登记（恢复点 RDS 快照 `3267120866`），临时 DDL 账号已移除。
- 验证：后端集成测试在 H2 上从空库迁移到 V22，覆盖昵称密文和头像读写。

### 2026-12-07 账号默认微信号 V23

- V23 为 `club_user` 新增可空的 `default_wechat_cipher VARCHAR(512) DEFAULT NULL`，用于加密保存用户在「编辑资料」中填写的默认联系微信号。账号注销时由 `AccountClosureMapper` 一并清空。
- 旧数据：对于未注销且 `default_wechat_cipher` 为空的账号，V23 自动将 `login_identity` 中最近一条 V16 留存的小程序 `contact_wechat_cipher` 回填到 `club_user.default_wechat_cipher`。
- 发布顺序：先做 RDS 快照，由 DBA 执行 [`default-contact-wechat-v23.sql`](../../server/src/main/resources/db/schema/default-contact-wechat-v23.sql)，再部署新版后端，由应用校验列并完成旧数据回填及 Flyway V23 登记。2026-12-07 15:42（上海时间）已在生产完成：以 RDS 手工快照 `3267165842` 建立恢复点，由临时 DDL 账号预建 `default_wechat_cipher` 列及回填并立即删除临时账号，新版应用完成 Flyway V23 登记。
- 验证：Java 21 集成测试在 H2 上迁移至 V23，并验证加密写入、下单默认带入及清空逻辑。

### 2026-12-07 打手微信收款二维码与提现快照 V24

- V24（[`member-wechat-payee-qr-v24.sql`](../../server/src/main/resources/db/schema/member-wechat-payee-qr-v24.sql)）包含三部分结构变更：
  1. `withdrawal_request` 新增非空列 `channel VARCHAR(16) NOT NULL DEFAULT 'bank'`（取值 `'bank'` 或 `'wechat_qr'`），并将银行卡快照列 `holder_cipher`、`number_cipher`、`bank_name`、`last_four` 改为可空（`wechat_qr` 渠道无需银行卡，`bank_name` 记为 `'微信收款码'`）。
  2. 新增 `member_wechat_payee_qr(player_id VARCHAR(48) PRIMARY KEY, qr_image BLOB NOT NULL, updated_by VARCHAR(60) NOT NULL, updated_at BIGINT NOT NULL)`，外键关联 `service_profile(id)`，保存管理员在后台成员详情中为打手配置的当前微信收款二维码（重编码后的干净 RGB JPEG）。账号注销或删除时随银行卡一并清理。
  3. 新增 `withdrawal_wechat_qr(withdrawal_id VARCHAR(48) PRIMARY KEY, qr_image BLOB NOT NULL)`，外键关联 `withdrawal_request(id)`，保存打手发起「提现到微信」时的收款码不可变快照，供财务审核与扫码转账核对；历史提现快照在账号注销后继续保留。
- 旧数据：既有 `withdrawal_request` 记录的 `channel` 自动默认赋值为 `'bank'`，原有银行卡密文、尾号、状态、分配和流水保持不变；所有打手初始无 `member_wechat_payee_qr` 记录（用户端不透出「提现到微信」），待管理员按需在后台配置后自动对应该打手生效。
- 发布顺序：先创建生产 RDS 手工快照，再由 DBA（或具备表变更权限的账号）执行 `member-wechat-payee-qr-v24.sql` 或由 Flyway 执行 V24 迁移并校验表/列约束，最后切换公网前端与小程序构建。2026-12-07 22:28（上海时间）已在生产完成：以 RDS 手工快照 `3267532123` 建立恢复点，新版应用完成 V24 结构迁移与校验登记（耗时 0.291s），既有银行卡提现记录自动标记为 `channel='bank'` 且数据完整保留。
- 验证：H2 迁移测试覆盖 V23→V24 预建与自动建表两种路径、历史银行卡提现 `channel='bank'` 默认值兼容及重复迁移幂等。


### 2026-12-07 提现状态三态精简 V25

- **V25**（[`V25__Simplify_withdrawal_states.java`](../../server/src/main/java/db/migration/V25__Simplify_withdrawal_states.java)）将 `withdrawal_request.status` 统一收敛为三种状态：`pending`（待付款）、`paid`（已付款）、`rejected`（已拒绝）：
  - 原 `approved`、`processing` 记录归并为 `pending`（其对应的 `wallet_income.frozen` 冻结分配保持不变）。
  - 原 `failed`、`cancelled` 记录归并为 `rejected`（其冻结余额已在当时状态变更时完成释放）。
- 发布顺序：先创建生产 RDS 手工快照，再部署 V25 后端完成数据状态归并与 Flyway 登记，最后切换公网前端与小程序构建。2026-12-08 09:57（上海时间）已在生产完成：以 RDS 手工快照 `3268163499` 建立恢复点，新版应用完成 V25 历史状态归并与登记（耗时 0.056s）。


### 2026-12-08 员工只读访客角色约束扩展 V26

- **V26**（[`V26__Staff_viewer_role.java`](../../server/src/main/java/db/migration/V26__Staff_viewer_role.java) / [`staff-viewer-role-v26.sql`](../../server/src/main/resources/db/schema/staff-viewer-role-v26.sql)）将 `staff_account.ck_staff_role` 检查约束扩展为 `('admin','customer_service','finance','viewer')`，既有员工账号数据不变。2026-12-08 14:40（上海时间）已在生产完成（恢复点 RDS 快照 `3268405029`，耗时 0.090s）。


### 2026-12-09 虚拟支付收入取消额外 3 天平台冻结 V27

- **V27**（[`V27__Release_verified_virtual_income.sql`](../../server/src/main/resources/db/migration/V27__Release_verified_virtual_income.sql)）将既有 `virtual_pending` 记录及已完成微信虚拟支付对账分配的 `real` 记录的 `release_at` 调整回 `club_order.finished_at`，不再在微信结算通过后额外等待满 72 小时。2026-12-09 15:50（上海时间）已在生产完成（恢复点 RDS 手工快照 `3269757250`，发布目录 `20261209-virtual-instant-225e656`，耗时 0.068s）。
