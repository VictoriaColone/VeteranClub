# 钱包与商户收款上线说明

产品1.0.1，未正式发布。2026-11-02已部署云端内部验收版本uat-20261102-wallet-01，数据库V9。微信支付适配默认关闭，不把技术适配写成渠道已开通。

当前提现规则见[后端维护手册](maintenance/BACKEND.md#2026-12-06-普通微信订单确认后可提现)。普通微信实付订单确认完成且无售后暂停时可提现。金币订单须达到确认后 3 天并通过微信结算核验。下文记载早期验收和接入过程。

2026-12-05 · 公网已部署 JSAPI、H5 和 Native 三种微信支付适配，商户开关均关闭，未做真实收款。当前账号入口、网页收款场景和验收步骤见[账号与微信收银台设计](ACCOUNT-CHECKOUT.md)。

## 本版边界

客户付100元给俱乐部支付商户；订单完成、等待结算且无售后后，按成员订单快照计报酬。默认成员80元、平台20元，支付手续费暂由平台承担。成员钱包记录平台应付报酬，提现审批后由经营方通过经营结算账户人工付给本人银行卡；管理后台仅登记经核对的实际银行付款，不自动划款。不是持牌支付钱包，不支持充值、消费、转账或赚取利息。

```mermaid
flowchart LR
  A[微信内客户付款] --> B[商户账户统一收款]
  B --> C[渠道验签与查单确认]
  C --> D[服务完成及确认]
  D --> E[成员待结算收入]
  E -->|满24小时且无售后| F[可提现余额]
  F -->|申请时原子冻结| G[平台审核]
  G --> H[经营方人工银行付款]
  H -->|核对流水后登记| I[已付款]
```

每人抽佣可独立设置，订单参与时锁定快照。多成员订单在同一笔订单内分配收入；本版不向支付机构提交分账。模拟收入另列，历史income_entry不回填真实钱包。

## 部署步骤

1. 先运行完整源码测试与前后端构建。使用隔离测试库，不在业务库导入模拟真实收入。
2. 在阿里云DMS用数据库管理员身份执行 [member-wallet-v9.sql](../deploy/rds/member-wallet-v9.sql)。新增7表和索引，不修改旧交易；普通norman_service账号维持SELECT/INSERT/UPDATE/DELETE权限。
3. 部署配套V9后端，启动时Flyway核验预建表、登记版本；确认健康后部署配套前端。固定命令部署通道只有上传/部署权限，不能自行获得数据库DDL权限。表未预建时不得推送替换健康的V8实例。
4. 验收环境保持微信配置关闭。新模拟完成订单只进入simulation；确认wallet.total/available均为0、不能提现。核对两端入口和后台角色边界。
5. 若实际产生真实资金，回退前必须停止资金写入并核对所有处理中提现/退款，不能直接回旧版自动结算。回退应用不删新增表，不移除交易凭据。

## 真实微信收款所需资料

由经营方申请并获批：个体工商户微信支付普通商户号、适合实际业务的类目、同主体认证服务号及关联AppID、公众号网页授权权限、正式域名ICP备案/HTTPS及可公开接收通知的服务。不得假定预览SSH域名可用于正式回调。

### 2026-11-30 商户准备进度

经营方反馈已开立个体工商户微信支付商户号。当前仍待核验获批经营类目、JSAPI 支付权限、认证服务号 AppID 和商户号绑定。APIv3 密钥等支付凭证文件尚未注入，公网 HTTPS 已在 2026-12-04 验证，真实商户通知尚待核验。真实收款开关仍为关闭，尚未执行实单收款或退款。

1. 在微信商户平台“账户中心 → 商户信息”查看商户号；确认主体与实际经营主体一致。
2. 在微信公众平台注册同主体服务号并完成微信认证；认证后在“设置与开发 → 开发接口管理 → 基本配置”查看开发者ID（AppID）。这是服务号AppID，不是小程序AppID或DCloud AppID。
3. 已有商户在“产品中心 → JSAPI支付 → 申请开通”提交实际经营场景、同主体认证服务号AppID及商品/服务页面材料，按页面要求完成AppID绑定及审批。具体类目和资质以渠道审核为准。
4. 备案通过后准备正式公网HTTPS域名和普通HTTP生产构建，配置网页授权域名、JSAPI支付授权目录及通知路由。现有SSH预览入口和acceptance构建继续用于隔离模拟验收，不能直接启用真实支付。
5. 通过服务器受保护文件配置APIv3密钥、服务号AppSecret、商户私钥及微信支付公钥；不通过聊天或Git交付秘密值。配置就绪后再进行真实渠道小额支付、退款及到账核对；本轮未执行真实交易。

官方路径依据：[开发必要参数](https://pay.wechatpay.cn/doc/v3/merchant/4013070756)、[已有商户申请JSAPI权限](https://pay.wechatpay.cn/doc/v3/merchant/4012791854)、[JSAPI开发准备](https://pay.wechatpay.cn/doc/v3/merchant/4015423216)。

普通个体工商户可以申请微信内浏览器的公众号 JSAPI 支付权限。君茂竞技的这一适配使用微信支付 APIv3。网页授权域名在微信公众平台配置，支付页目录在微信支付商户平台配置，两项都须通过审核或配置校验。[普通商户接入权限](https://pay.wechatpay.cn/doc/v3/merchant/4015459054) · [JSAPI 开发指引](https://pay.wechatpay.cn/doc/v3/merchant/4012791870)

微信把电竞陪玩列为小程序虚拟支付场景。按「1 金币＝1 元」计算服务订单需要的金币。余额不足时用户可先充值差额，之后确认扣币完成该订单。招募订单退款审核通过后将金币退回用户余额。现金充值单独记录、查单及对账。当前生产金币渠道关闭。虚拟支付收入在钱包显示为待渠道对账，对账期间不可提现。真机联调和商户结算核对完成后再对公众开放。[虚拟支付业务运营指南](https://developers.weixin.qq.com/community/minihome/doc/00002cf077cd4810fee42f4b865c01) · [虚拟支付产品文档](https://developers.weixin.qq.com/miniprogram/dev/platform-capabilities/business-capabilities/virtual-payment.html)

主机部署可通过 systemd `EnvironmentFile` 或服务进程环境注入 [server/.env.example](../server/.env.example) 中的 `CLUB_WECHAT_*` 变量。本机启动脚本默认读取项目根目录下的 `.local/server.env`，也可通过 `CLUB_ENV_FILE` 指定受保护的独立配置文件。`CLUB_WECHAT_ENABLED` 默认 `false`。把支付凭证存放在服务账号可读的绝对路径文件中，限制权限（例如 `0600`）。支付私钥、APIv3 密钥、服务号 AppSecret 均通过文件路径配置。

已有外置 Spring 配置的部署可以继续使用下面的 `club.wechat.*` 属性名。

```properties
club.wechat.enabled=false
club.wechat.merchant-id=<获批商户号>
club.wechat.app-id=<同主体服务号AppID>
# Native 原先使用小程序 AppID 时，切换服务号前在此固定原值。留空沿用 app-id。
club.wechat.native-app-id=
club.wechat.serial=<商户API证书序列号>
club.wechat.private-key-path=/etc/norman-pay/merchant-private.pem
club.wechat.public-key-path=/etc/norman-pay/wechatpay-public.pem
club.wechat.public-key-id=<微信支付公钥ID>
club.wechat.api-key-file=/etc/norman-pay/api-v3-key
club.wechat.app-secret-file=/etc/norman-pay/service-account-secret
club.wechat.origin=https://<正式域名>
club.wallet-hold-hours=24
```

启用时必须非development、cookieSecure、标准HTTPS443域名且在club.allowed-origins。AppSecret文件为公众号密钥，APIv3密钥32字节；支付公钥与商户私钥不能混用。启用缺项直接拒绝启动。配置轮换需保留已在途交易可验证性，不能随意替换商户或AppID。

支付通知使用 `POST /api/v1/payments/notify/wechat`，支付网页授权回调使用 `GET /api/v1/payments/wechat/oauth/callback`。正式 H5 的页面路由位于 URL 的片段中，商户平台的 JSAPI 支付授权目录应填写 `https://www.veteranclub.icu/`。通知路由独立校验微信签名、加密数据和交易归属。[微信支付授权目录配置](https://pay.wechatpay.cn/doc/v3/merchant/4013287088)

已登录的网页用户发起支付授权时，服务端设置 5 分钟专用的 `norman-wechat-pay-browser` Cookie，带 `Secure`、`HttpOnly`、`SameSite=Lax`，仅对支付授权回调路径发送。微信跨站顶层回跳时，即使普通 `SameSite=Strict` 登录 Cookie 未随请求发送，服务端也会验证一次性 state 与专用 Cookie、原数据库登录会话和订单的绑定，重新核对会话有效性后才保存加密 OpenID。回调完成后通过 303 返回本站支付页，并清除专用 Cookie。

付款页在微信内使用 `WeixinJSBridge.invoke('getBrandWCPayRequest', ...)` 调起收银台。页面恢复已有支付尝试，微信客户端回调只用于界面反馈。订单支付结果由服务端查单和已验签的支付通知确认。[JSAPI 开发指引](https://pay.wechatpay.cn/doc/v3/merchant/4012791870)

反向代理针对OAuth回调关闭access_log，或仅记录不含查询参数的`$uri`，不要记录`$request_uri`中的code/state。服务端不记录OAuth响应、签名原文、openid、银行卡号、API密钥或密码。禁止把支付页面/授权回调做CDN公共缓存。Webhook不要经过登录跳转或验证码页。

## 启用前联调

渠道开通后，使用获批测试条件验证 OAuth 顶层返回缺少普通 Strict Cookie、专用 Cookie 缺失或不匹配、原会话撤销、过期及重放。联调覆盖预下单金额、微信拉起和取消、通知验签失败、重复通知、主动查单、10 分钟关单、迟到或重复收款补偿、全额/部分退款及重试。继续核对多人报酬舍入、24 小时释放、并发提现、驳回/撤销、银行结果不明保持冻结、银行流水唯一性、付款登记重复提交及敏感账户查看审计。

收款银行账户当前只有格式及填报姓名一致性检查，付款前需通过可靠业务流程核实本人账户；本次未接银行四要素。生产财税、劳务协议、代扣代缴及银行付款凭据由经营方落实，本版未实现自动税务申报。所有支付结果均以服务端核验为准；前端WeixinJSBridge成功不直接记收款。

## 验证及状态

自动化覆盖隔离H2的真实/模拟分离、历史不导入、银行卡加密与越权、24小时等待、幂等与并发提现、审核/付款状态约束、重复流水、退款冲账；官方SDK测试用临时RSA密钥/AES-GCM密文验证通知，无真实交易。前端覆盖请求号及HTTP头、Mock拒绝真实银行卡/提现。完整构建记录见artifacts/wallet-*日志。

2026-11-02 钱包内部验收通过 DMS 执行新增表及索引、部署配套前后端并完成浏览器验收。该次验收未产生真实收款或银行转账。

本轮最终结果：前端113项、普通后端79项、验收后端9项通过；另6项钱包用例在H2默认REPEATABLE_READ连接池下通过。源码类型检查和三个前端构建通过。部署包为`artifacts/uat-20261102-wallet-01.tar.gz`，校验值见同目录`.sha256`；结构迁移成功后使用现有固定命令部署客户端：

```sh
artifacts/ops-venv/bin/python deploy/rds/ssh-deploy.py --bundle artifacts/uat-20261102-wallet-01.tar.gz --release uat-20261102-wallet-01
```

该命令本轮**已执行成功**；此前已在原norman_acceptance库执行7表DDL并核验索引与约束。后端启动后Flyway版本9，固定命令通道与健康接口均确认服务正常，用户钱包及后台提现页面可打开。真实微信开关保持false。

部署包SHA256：`068e3ae742593677e756b97553dc8fd2e5c2e689a7d82362e0ee859e205774b7`。云端结构核验：7张InnoDB表、52字段、10唯一键、5查询索引、3资金CHECK；未回填历史模拟收入。验收截图和机器可读元数据见`artifacts/wallet-cloud-*.jpg`与`artifacts/wallet-validation.json`。

## 2026-12-05 H5 和 Native 接入

手机外部浏览器和电脑扫码已分别接入官方 H5 和 Native 下单。两种渠道独立启用，共用订单、查单、签名回调、关单与退款。收银台切换付款方式前须核对并关闭原尝试。负责运营的商户需分别核验 H5 和 Native 产品权限、H5 支付域名和微信签名通知，验证实单及退款后方可开放收款。[各端流程与验收](ACCOUNT-CHECKOUT.md)
