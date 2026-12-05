# 君茂竞技服务端

当前 **1.0.1 未正式发布**的完整接口、权限和能力清单见[后端维护手册](maintenance/BACKEND.md)，逐表字段见[数据库维护手册](maintenance/DATABASE.md)。本文继续保留启动、配置与部署指引。

管理后台使用账号密码登录，当前最高权限账号为 `norman_app_manager`。账号初始化仅在服务器本地读取私有 BCrypt 哈希文件，源码不包含默认密码。用户端仍可使用免登录体验身份，短信及支付继续保留接口。后台已经移除员工演示身份和切换入口。

服务端使用 **Java 21、Spring Boot 4.1.2、Spring Security、MyBatis 4.1.0、MySQL 8.4、Flyway**。一个应用处理用户端和员工后台。会话、验证码、限流与后台任务使用 MySQL。Redis 可选，用于共享公共接单候选索引。

代码在 `server/`，所有 `v1` 接口均来自真实数据库。前端 `mock` 模式保留独立的浏览器演示；`http` 模式使用真实认证和数据库，禁止演示身份切换、模拟支付、模拟走满时长及重置数据库接口。浏览器 Demo 记录不会自动导入真实库。

## 已保留的真实接口联调环境

当前电脑有单独的 MySQL 8.4 实例，**只监听 `127.0.0.1:3307`**；项目数据库为 `norman_club`，集成测试使用 `norman_test`。数据目录为被 Git 忽略的 `artifacts/mysql-data/`，开发配置保存在权限 600 的 `.local/server.env`。本机联调库与服务器内部验收库独立；云端流程、私人访问和数据库查看见[内部验收说明](ACCEPTANCE.md)。

```bash
npm run server:dev          # API：127.0.0.1:8080
npm run server:start        # 或直接运行已构建的 JAR
npm run build:http          # 独立生成 dist-http/，保留原来的 dist/ Demo
npm run preview:http        # 用户端和后台：http://127.0.0.1:4180/
```

- 用户端：`http://127.0.0.1:4180/mobile/`
- 员工后台：`http://127.0.0.1:4180/admin/`
- 健康检查：`http://127.0.0.1:8080/actuator/health`
- 当前云端管理账号：`norman_app_manager`；管理员密码不在公开仓库中。登录只需要账号和密码，无身份验证器步骤。
- 本地短信收件箱在 `.local/sms-outbox.jsonl`，权限 600。`delivery=development-outbox` **不发送真实短信**；填写测试手机号、点击获取验证码后读取此文件，再填写六位码登录。
- 新手机号自动创建普通用户，无组队／护航资格。先从“我的”提交申请，再由后台客户管理审核和录入考核成绩。
- 新数据库会初始化平台商品目录。虚构订单和付款记录仅用于演示环境。

这些链接是本机联调地址，无法直接供外地访问。此交付没有改变阿里云公网开放、域名或备案状态。

如果本机 MySQL 进程已停止，可使用安装好的二进制启动同一个隔离实例（不要启动第二个同端口实例）：

```bash
/opt/homebrew/opt/mysql@8.4/bin/mysqld --no-defaults \
  --datadir="$PWD/artifacts/mysql-data" --bind-address=127.0.0.1 --port=3307 \
  --socket="$PWD/artifacts/mysql.sock" --mysqlx=0 \
  --pid-file="$PWD/artifacts/mysql.pid" --log-error="$PWD/artifacts/mysql.log" \
  --innodb-buffer-pool-size=128M
```

## 在其他电脑初始化

安装 JDK 21、MySQL 8.4；`server/mvnw` 会下载已固定版本的 Maven。创建 UTF-8 数据库和独立应用账号，不给应用全局管理权限。将 `server/.env.example` 的配置写入根目录 `.local/server.env`，或者通过部署环境注入。正式环境无需 `.local` 文件。

分别执行两次 `openssl rand -base64 32`，配置不同的 `CLUB_ENCRYPTION_KEY` 与 `CLUB_HASH_KEY`；这些密钥需要稳定保存，不能每次启动重新生成。应用启动时通过 Flyway 自动创建和校验表结构，禁止生产 `clean`。SQL 位于 `server/src/main/resources/db/migration/`。

没有默认员工密码，也没有公开的管理员注册接口。首次初始化与密码恢复均是服务器本地维护操作：

```bash
npm run server:bootstrap -- norman_app_manager
npm run server:reset-staff -- norman_app_manager
```

命令会在交互终端询问新密码。自动化初始化可用权限 **600** 的 `CLUB_PASSWORD_FILE` 提供一次性密码文件；不要把密码放在命令行参数中。`reset-staff` 重置密码，并撤销旧会话，必须由有服务器管理权限的人执行。

也可通过 `CLUB_MANAGER_PASSWORD_HASH_FILE` 指定仅文件所有者可读的 BCrypt cost=12 哈希文件，用于首次创建 `norman_app_manager`（admin 权限）。初始化对已有账号不覆盖密码，应用重启也不会恢复旧密码。不要把密码或哈希放进公开仓库、构建后的前端或命令行参数。云端配置脚本见 `deploy/rds/enable-manager.sh`。密码规则为至少 8 位、包含字母和数字、最多 72 UTF-8 字节。

管理员也可调用 `POST /v1/admin/staff` 创建客服、财务或其他管理员，`PATCH /v1/admin/staff/{id}` 停用员工。员工停用立即撤销会话，且不能停用最后一位管理员。当前 PC 页面提供登录、认证、退出；员工创建和停用接口供运维/API 工具使用，尚未新增员工管理页面。

## 数据与业务边界

```mermaid
flowchart LR
  H[用户 H5 / 微信小程序] --> A[Spring Boot API]
  P[员工后台] --> A
  A --> U[用户身份 / 员工 / 会话 / 验证码]
  A --> C[资格申请 / 专项考核 / 长期服务商品]
  A --> O[订单 / 协作成员 / 接单占位]
  O --> F[支付尝试 / 退款 / 报酬明细 / 转账记录]
  A --> T[MySQL 持久化任务与审计]
  T --> S[定时任务：认领 / 租约 / 重试]
  A --> SMS[阿里云短信适配器]
  S --> PORT[预留微信 / 支付宝渠道适配器]
```

| 模块 | 实现 |
|---|---|
| 用户登录 | 内部用户 ID 与手机号身份分离；验证码单次使用、五分钟有效、五次错误失效；新用户没有任何接单资格 |
| 员工登录 | 独立员工表，BCrypt 12，账号密码登录；没有免密员工入口；员工权限每个请求从库读取 |
| 会话 | H5 使用 HttpOnly Cookie＋CSRF；小程序使用随机 Bearer，数据库只保存 token 哈希；退出、停用立即撤销 |
| 商品 | 两类资格按游戏分别授权；长期可重复预约；离线、忙碌仍可预约；价格、任务与成员采用服务端快照 |
| 订单 | 整数分；固定 20% 服务费；按单保存费率和价格；创建请求号幂等；待支付 10 分钟关闭 |
| 抢单 | 订单行锁与状态检查；`busy_slot` 主键限制同一成员只能有一笔未结束的参与订单 |
| 护航协作 | 负责人在开始前添加副手；副手需匹配资格、在线、空闲；开始后名单锁定；按人数均分到分 |
| 履约 | 组队使用服务端时钟校验时长；护航要求任务达成和完成记录；没有真实接口可跳过服务时长 |
| 售后 | 审核中和渠道处理中冻结履约及结算；渠道确认退款后重算净报酬；已记账订单暂不接受新退款，避免不完整的冲账 |
| 自动结算 | 用户确认后事务内生成唯一报酬份额与待转账记录；`credited` 表示记账，`paid` 才表示渠道转账完成 |
| 后台任务 | 和业务同事务入库；每五秒认领，60 秒租约；失败指数退避，最多八次，失败／渠道未配置保留问题状态 |
| 审计 | 登录、资格审核、派单、服务、退款、记账、账号禁用和 IP 封禁均留痕；不记录口令或验证码 |

任务不依赖浏览器保持打开。普通未支付订单在到期后下一次任务扫描（通常五秒内）关闭；若渠道结果未知，先查单／关单，不能把未知结果当作未付款。已关闭订单收到延迟收款会记录异常补偿任务，不重新进入接单大厅。

当前列表为有上限的轻量接口：订单／商品／申请最多 500 条，用户／服务档案最多 1000 条，明细超过该规模前需要改为分页。报酬总额、已到账总额及经营金额使用数据库聚合，不受明细列表上限截断；经营趋势按订单创建日归集，不能替代渠道账单对账。

## 多份邀约

`POST /v1/orders` 新增可选整数 `copies`（1～99，默认 1）。`quantity` 保留原含义：组队每份 1～8 小时，护航每份固定为 1 次约定任务。一次提交只创建一个订单，单价取服务端商品快照，总金额为 `unitPrice × quantity × copies`，服务费及预计收入按总金额计算。组队履约计时为 `quantity × copies` 小时；护航提交完成表示全部份数的任务均已达成。

Flyway V5 只为现有订单补充 `copies=1`，不重算历史金额、时长、收入或结算记录。客户端未提供份数时保持一份的行为。订单列表、明细及后台导出均可看到份数，接单卡展示总预计收入。

RDS 普通应用账号没有 `ALTER` 权限时，先由数据库管理入口在业务库执行下面两条 DDL，再发布新版服务。V5 会检查已有列和约束并登记迁移，应用账号不需要增加权限。

```sql
ALTER TABLE club_order ADD COLUMN copies INT NOT NULL DEFAULT 1;
ALTER TABLE club_order ADD CONSTRAINT ck_order_copies CHECK(copies BETWEEN 1 AND 99);
```

## 接入 Redis

默认使用进程内接单缓存。使用独立的 Redis 内网实例时，只需给服务端配置以下变量。小程序继续使用本地 Mock，备案后再配置 HTTPS API。

| 变量 | 含义 |
|---|---|
| `CLUB_REDIS_ENABLED` | 默认 `false`，设为 `true` 启用共享候选索引 |
| `CLUB_REDIS_URL` | 服务端可达的私有 Redis 地址。使用 TLS 时填 `rediss://` 地址，认证信息通过服务端私有环境注入 |
| `CLUB_REDIS_KEY_PREFIX` | 启用时必填。长度 1–64，允许 ASCII 字母、数字、冒号、下划线和连字符，首字符为字母或数字。验收和生产使用不同值 |

本机 Redis 如果已经启动，可以用 `redis://127.0.0.1:6379`。用 Docker Compose 部署应用时，`127.0.0.1` 指容器自身，需填 API 容器能访问的内网地址。

Redis 保存公共招募候选订单 ID，缓存有效期为 5 秒。缓存命中后仍通过 MySQL 按编号读取并检查订单资格及状态，抢单仍由数据库事务和行锁处理。Redis 连接或命令失败时会暂停使用 Redis 5 秒，期间走进程缓存和 MySQL。应用健康检查以服务自身状态为准，Redis 故障可从应用日志查看。

## 手机号登录配置

2026-12-05，公网已启用 PNVS 短信和 H5 本机号认证。短信使用赠送签名「恒创联众」。生产服务的 RAM 身份具备 `dypns:SendSmsVerifyCode`、`dypns:GetAuthToken` 和 `dypns:GetPhoneWithToken` 三项权限。已通过公网入口验证服务器成功向阿里云申请 H5 认证令牌；短信真实送达和用户真机授权取号另行验收。中国移动网络最早于 H5 方案创建后的第二个工作日生效。

生产实例用 systemd 主机密钥加密保存 RAM 凭据。服务启动时通过 `LoadCredentialEncrypted` 挂载只读的 `aliyun-pnvs.ini`，阿里云 SDK 从 `ALIBABA_CLOUD_CREDENTIALS_FILE` 指定的位置读取。已验证重启后真实令牌签发成功，`api.env` 与 Java 进程的环境变量中均无明文 AccessKey。部署临时备用服务时，应一并加载主服务的 `90-pnvs-credential.conf`。迁移到新主机时需为目标主机重新加密配置。

用户端先读取 `GET /v1/auth/phone/channels`。电话归属验证成功后，服务端按手机号查找或创建平台账号。H5 使用会话 Cookie，小程序使用 Bearer。使用运营商本机号首次建号时无需设置登录密码。短信注册需设置密码，已登录成员可在「我的 → 账号安全」通过短信设置或修改密码。

- 小程序手机号认证使用 `WECHAT_PHONE_MINI_ENABLED=true`、`WECHAT_LOGIN_MINI_APP_ID` 和 `WECHAT_LOGIN_MINI_APP_SECRET_FILE`。授权码由微信原生按钮发出，服务端调用微信取号。启用前需开通小程序手机号能力并配置合法 HTTPS API 域名。
- H5 本机号码登录使用 `ALIYUN_PHONE_H5_ENABLED=true`、`ALIYUN_PHONE_H5_ORIGIN`（精确站点 HTTPS origin）和 `ALIYUN_PHONE_H5_SCENE_CODE`（阿里云 H5 一键登录方案号）。本机号认证所需的 RAM 权限是 `dypns:GetAuthToken` 与 `dypns:GetPhoneWithToken`，并把站点 origin 加入 `ALLOWED_ORIGINS`。运营商授权页会要求补充手机号中间四位。见[阿里云 H5 一键登录](https://help.aliyun.com/zh/pnvs/developer-reference/h5-client-access)。
- H5 和小程序可使用短信验证码，真实短信支持下文两种阿里云通道。本机隔离后端使用 `CLUB_DEVELOPMENT=true` 与 `SMS_PROVIDER=outbox`，验证码仅写入私有收件箱。
- 微信 OpenID 绑定仍可在「账号安全」管理，单独使用下文配置。外部认证凭据与商户密钥仅由后端保存。

## 微信登录配置

2026-12-05 公网渠道接口显示服务号网页微信登录已启用，小程序微信登录仍关闭。公网数据库已登记 V12。新环境至少需要 V11 的微信绑定表。RDS 应用账号若只有数据读写权限，由 DBA 预建该表，再启动应用登记迁移。[V11 建表 SQL](../server/src/main/resources/db/schema/wechat-login-v11.sql)

| 环境变量 | 配置 |
|---|---|
| `WECHAT_LOGIN_MINI_ENABLED` | 默认 `false`。小程序 HTTPS API 和 request 合法域名配置后设为 `true` |
| `WECHAT_LOGIN_MINI_APP_ID` | 与构建一致，当前为 `wxf997d50cf839e66d` |
| `WECHAT_LOGIN_MINI_APP_SECRET_FILE` | 小程序 AppSecret 的服务端私有文件路径 |
| `WECHAT_LOGIN_H5_ENABLED` | 默认 `false`。服务号网页授权就绪后启用 |
| `WECHAT_LOGIN_H5_APP_ID` / `WECHAT_LOGIN_H5_APP_SECRET_FILE` | 服务号 AppID 与 AppSecret 文件路径 |
| `WECHAT_LOGIN_H5_ORIGIN` | 用户平台的固定 HTTPS 来源，与 `ALLOWED_ORIGINS` 中的值一致 |

服务号的网页授权域名应与 H5 域名一致。对外回调为 `/api/v1/auth/wechat/h5/callback`，经 Nginx 转发到 `/v1/auth/wechat/h5/callback`。开启前核对代理访问日志使用 `$uri` 等无查询参数的格式，避免记录授权 code 和 state。若使用 Docker，AppSecret 文件须通过部署覆盖配置只读挂载给 API 容器。

#### 公网宿主机的服务号域名校验文件

2026-12-05，宿主机 Nginx 配置生成器加入了独立目录 `/var/www/junmao-wechat-verification/`。应用这版配置后，`www.veteranclub.icu` 的 HTTP 和 HTTPS 根路径支持直接 GET 或 HEAD 读取 `MP_verify_<字母数字串>.txt`。缺少文件时返回 404。该目录由 root 管理，前端构建、整站换版和应用回滚均可复用同一份文件。

在微信公众平台为服务号设置网页授权域名 `www.veteranclub.icu`，下载页面给出的原文件。将其传到宿主机后，在服务器 Bash 中设置 `verification_file` 为下载原件的路径，并安装到上述独立目录。Nginx 配置须已生效。

```bash
name=$(basename -- "${verification_file:?请先指定微信原文件路径}")
[[ $name =~ ^MP_verify_[A-Za-z0-9]+[.]txt$ ]] || exit 1
sudo install -d -o root -g root -m 0755 /var/www/junmao-wechat-verification
sudo install -o root -g root -m 0644 -- "$verification_file" "/var/www/junmao-wechat-verification/$name"
set -o pipefail
curl --fail --silent --show-error "https://www.veteranclub.icu/$name" | cmp - "$verification_file"
```

确认公网响应与下载原件逐字节一致后，在公众平台提交域名验证。平台的验证结果与生产网页授权开关各自登记。

### 虚拟支付沙箱配置

仅在独立测试库和 `CLUB_DEVELOPMENT=true` 环境启用，且要求小程序微信登录和账号绑定可用。配置 `WECHAT_VIRTUAL_SANDBOX_ENABLED=true`、`WECHAT_VIRTUAL_SANDBOX_OFFER_ID`、`WECHAT_VIRTUAL_SANDBOX_APP_KEY_FILE` 和 `WECHAT_VIRTUAL_SANDBOX_GOODS`。商品映射格式为 `平台商品ID=沙箱道具ID`，多项以逗号分隔。道具沙箱单价必须与平台订单快照一致。

服务端固定签发 `env=1`，金额、数量和归属来自本人订单服务端快照。同一个请求编号可恢复签名或重查。服务端仅通过微信官方查询接口确认沙箱结果。沙箱不提交发货或退款，不写入业务订单、正式支付尝试和钱包。

### 小程序现网金币支付配置

复用小程序微信登录配置。配置 `WECHAT_VIRTUAL_OFFER_ID`、`WECHAT_VIRTUAL_APP_KEY_FILE`、`WECHAT_VIRTUAL_PUSH_TOKEN_FILE` 和 `WECHAT_VIRTUAL_PUSH_AES_KEY_FILE`。使用同一小程序的现网物料和消息推送凭据。宿主机通过 systemd 加密凭据挂载密钥文件。从生产服务的出口核对能否获取微信稳定版接口调用凭据，收到 `40164` 时核对小程序的服务器 IP 白名单。

V13 就绪后可先配置 `WECHAT_VIRTUAL_CHECKOUT_ENABLED=false`，启用 `WECHAT_VIRTUAL_ENABLED=true` 接收安全模式 JSON 推送。核对推送握手、充值及扣币和退币真机流程后，再开放新交易。详见[微信小程序联调](WEIXIN.md#小程序正式虚拟支付)与[数据库维护手册](maintenance/DATABASE.md#v13-小程序金币支付)。

## 短信配置

本地 `CLUB_DEVELOPMENT=true` 且 `SMS_PROVIDER=outbox` 才允许写收件箱；正式环境检测到此组合会拒绝启动。生产缺少配置或发送失败，返回 503，不创建可登录的验证码。

| 发送通道 | 配置 | 服务端所需 RAM 权限 |
|---|---|---|
| 号码认证（PNVS）赠送签名 | 设置 `SMS_PROVIDER=aliyun-pnvs`，在号码认证控制台开通「短信认证」，将当前赠送签名写入 `ALIYUN_SMS_SIGN`。模板按用途自动选择。 | `dypns:SendSmsVerifyCode` |
| 短信服务（Dysms）自有签名 | 设置 `SMS_PROVIDER=aliyun`、审核并完成报备的 `ALIYUN_SMS_SIGN`、审核通过的验证码模板 `ALIYUN_SMS_TEMPLATE`，模板变量为 `code`。 | `dysms:SendSms` |

PNVS 仅用于中国内地手机号。注册与登录使用赠送模板 `100001`，重置密码使用 `100003`，验证本人绑定手机以绑定微信或注销账号使用 `100005`。签名以当前账号号码认证控制台为准。接口接收本平台生成的六位码；有效期为五分钟，数据库按手机号和操作用途校验并一次性消费。生产应用无需远程核验权限。[阿里云短信认证与模板](https://help.aliyun.com/zh/pnvs/user-guide/sms-authentication-service/) · [发送接口](https://help.aliyun.com/zh/pnvs/developer-reference/api-dypnsapi-2017-05-25-sendsmsverifycode)

两种通道均通过官方 Java SDK 的服务端凭据链鉴权。使用实例 RAM 角色或受保护的服务端凭据；在宿主机进程启用所选通道后，请核对 `GET /api/v1/auth/phone/channels`，使用经授权的测试手机验证真实送达。此接口中的 `sms` 表示本地发信配置已就绪，实际送达取决于服务开通、云端授权及运营商。通过 `SMS_DAILY_LIMIT` 配置每日总量，默认 200 条。外发请求连接超时三秒、读取超时五秒。[阿里云自有签名短信接入](https://help.aliyun.com/zh/sms/getting-started/use-sms-api/)

## 支付接口与公网渠道状态

2026-12-05，微信 JSAPI、H5、Native 三种支付适配已部署。公网已启用 `wechat` 和 `wechat_native`，手机外部浏览器的 `wechat_h5` 关闭。已使用微信官方零资金回显验证商户请求、微信应答与异步通知的签名及新 APIv3 密钥解密。真实收款、入账和原路退款待验收。

- `GET /v1/payments/channels`：渠道状态。
- `POST /v1/orders/{id}/payment-attempts`：创建幂等支付尝试；渠道停用时返回 503，订单仍为待支付。
- `GET /v1/payments/{id}`：本人或员工查询支付尝试及调起参数。
- `POST /v1/payments/notify/wechat`、`/alipay`：原始通知交给对应适配器验签；未配置时拒绝，不接受客户端声明已付款。
- `PaymentGateway` 定义创建、查单、关单、验签、退款方法，三个微信收款场景共用该接口。`VerifiedPayment` 只能由可信服务端适配器生成。
- 后端再核对渠道、商户、订单、币种、金额、渠道交易号，并用回调事件唯一键防重。
- 退款审批只进入 `processing`；渠道确认后才写 `refunded`，不在点击审批时假定退款完成。
- 自动结算当前自动 **记账**，`payout` 留在 `awaiting_channel`；实际转账 SDK、收款人绑定、验签回执、查单和对账属于后续接入内容。

正式接口没有 `/v1/auth/mock-login`、`/v1/demo/reset`、`/demo-elapse`，旧 `/orders/{id}/pay` 也不能修改收款状态。集成测试的支付替身仅在 `src/test/`，不进入发布 JAR。

## 构建与测试

```bash
npm run server:test       # H2 MySQL 模式：快速业务/HTTP/安全集成测试
npm run server:build      # 测试并构建 JAR
npm run check
npm test
npm run build:all         # Demo H5 / 后台 / 小程序
npm run build:http        # 真实 API 的 H5 / 后台
```

同一套服务端测试可使用实际 MySQL：通过 `TEST_DB_URL`、`TEST_DB_USERNAME`、`TEST_DB_PASSWORD` 指向独立测试数据库，再运行 `npm run server:test`。**禁止将测试指向生产库**；测试会创建账号、订单与资金替身记录，不会清理或回滚整套测试数据。当前已在 H2 与本机实际 MySQL 8.4 验证核心流程。

## 部署

`deploy/compose.yml` 提供 MySQL、Java API、Nginx HTTPS，数据库和 API 不发布公网端口。先配置 `deploy/.env`（参照示例）、TLS 证书和生产来源域名，生成 `dist-http/`，再执行：

```bash
docker compose --env-file deploy/.env -f deploy/compose.yml up -d --build
```

容器部署后的首次管理员初始化使用现有应用镜像，不需要在服务器安装 Maven 或 JDK：

```bash
docker compose --env-file deploy/.env -f deploy/compose.yml run --rm -it --no-deps api \
  --spring.main.web-application-type=none --club.command=bootstrap-admin --club.username=owner
```

在交互终端本人输入新密码。忘记密码时可将命令改为 `--club.command=reset-staff`，会撤销原会话并要求重新登录。

配置证书放在 `deploy/certs/fullchain.pem`、`privkey.pem`；证书不在仓库中。Nginx 将 `/api/` 转发给 API，并覆盖真实 IP 头。只信任 Nginx 的固定容器地址；如果调整子网，必须同步调整 `TRUSTED_PROXIES`。当前电脑没有 Docker，Compose 文件和镜像构建尚未在本机运行验证；JAR、实际 MySQL 和本机代理已独立验证。

内存上限为 API 768MiB、MySQL 512MiB、Nginx 96MiB；实际容量仍要在购买的 2GB 服务器上验证。每日备份需保存在服务器之外，并保存独立的加密密钥备份；脚本见 `deploy/backup.sh`。公网宿主机已完成 HTTPS、备案和短信通道配置。短信送达与真机取号仍待验证；正式发布前还需核验监控、备份恢复及商户收款。
