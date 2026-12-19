# I01-00 首轮账号与会话公共契约

> 本页定义账号与会话的公共事务边界、HTTP 接口和双端消费约定。

维护人袁尚峰。输入为 Issue #43 验收的 `main@0c457d3`、[账号与身份接口](../../detailed-design/interfaces/账号与身份.md)、[共享接口约定](../../detailed-design/02-共享接口约定.md)及[账号资格与身份接入](../../detailed-design/key-designs/账号资格与身份接入.md)。I01 同批交付完整账户生命周期。下方登录与会话章节说明 A-00、A-02～A-04 的事务与交互规则；共同输入覆盖 A-00～A-28，实现归属见 01～04 任务卡。

## 提供方与消费方

| 边界 | 提供方 | 消费方 |
| --- | --- | --- |
| 凭据校验、账号身份读取 | I01-01，[AccountSessionIdentity](../../../../backend/account/src/main/java/io/github/iy88/project2/account/kernel/AccountSessionIdentity.java) | I01-02 会话实现 |
| Session、入口上下文、CSRF 及 HTTP 映射 | I01-02，实现现有 `SessionAccess` 并接入 `ApiAccess` | 服务端受保护接口、I01-03／04 |
| HTTP 类型、客户端与测试样例 | 袁尚峰维护 OpenAPI、`@project2/contracts`、`@project2/api-client` 及本契约 | I01-02／03／04 |
| 双端开发与浏览器测试工具 | I01-00 维护人统一提交 TanStack Router／Query、Playwright、workspace 测试入口和锁文件 | I01-03／04，只在本端写实现和用例 |

## 账号模块边界

| 操作 | 类型与语义 |
| --- | --- |
| `normalizeEmail(email: String) → String` | 使用账号模块同一规范化规则，输出供数据库唯一约束、凭据查找和入口限流使用。调用方先完成输入校验。 |
| `verifyForSession(email: String, password: String) → CredentialCheck` | 在调用方已有的 PostgreSQL 读写事务中按规范化邮箱定位并锁定账号行，读取一致的凭据与身份；返回 `Verified(AccountIdentity)`、`Rejected.INVALID_CREDENTIALS` 或 `Rejected.DISABLED`。密码不裁剪、不改变大小写。未知邮箱、错误密码或未完成验证统一为 `Rejected.INVALID_CREDENTIALS`；仅凭据正确且邮箱已验证的停用账号返回 `Rejected.DISABLED`。存储异常抛 `AccountSessionIdentity.Unavailable`，由会话层映射 HTTP，事务回滚。 |
| `findIdentity(accountId: UUID) → Optional<AccountIdentity>` | 读取当前账号身份，缺失返回空；停用仍返回当前状态供会话层拒绝。存储失败抛 `AccountSessionIdentity.Unavailable`。 |
| `AccountIdentity` | `accountId: UUID`、`email/displayName: String`、`role/teacherQualificationStatus/accountStatus/accessLevel` 为枚举、`revision/credentialVersion: long` 为正整数。停用快照的能力不得进入公开会话响应。凭据版本仅用于服务端比对。 |

I01-01 使用 I01-00 交付的账号表，实现邮箱规范化与密码校验；同一模块的写入、查找与限流使用同一邮箱规范化规则。复用账号模块的 `AccountEmail.normalize`（去除首尾空白，以 `Locale.ROOT` 转小写）；会话层使用账号模块公开接口获取规范化值，不重复实现。邮箱大小写变体共享唯一约束与限流桶。密码散列、盐和原始密码只留在校验边界。密码读写使用账号模块的 `AccountPasswordHash`：沿用 Project1 的 `pbkdf2-sha256$210000$<base64url 盐>$<base64url 摘要>`，随机盐 16 字节、摘要 32 字节，无 Base64 填充。I01-01 登录校验直接复用该实现。测试用例可另行创建停用账号；真实浏览器冒烟可用隔离库经 `db seed` 创建的学生和管理员。`db init` 与迁移不创建账号，正式管理员使用独立受控 `account create-admin`。

I01-02 负责会话侧迁移和仓储（`session_guard`、`session_revocation`），应用通过公开接口访问账号；数据库外键指向账号 UUID。两者使用同一个 PostgreSQL 事务管理器，登录在账号行锁持有期间写入 guard。提交后才写 Redis 和发送成功 Cookie；Redis 写入失败则在后续事务撤销 guard 并返回 503。账号服务的独立测试使用接口替身；数据库结构只执行下表约定的正式迁移，不使用测试专用账号表。

### 正式 Flyway 迁移边界

统一目录为 `backend/database-migrations/src/main/resources/db/migration/`，默认 schema 为 `public`。

| 顺序 | 归属 | 文件和跨任务约束 |
| --- | --- | --- |
| 1 | I01-00 | [`V3__account_create_identity_tables.sql`](../../../../backend/database-migrations/src/main/resources/db/migration/V3__account_create_identity_tables.sql) 是正式账号表迁移，创建 `public.account`，主键为 `id uuid PRIMARY KEY`，不插入账号。 |
| 2 | I01-02 | 同一份 `V3__account_create_identity_tables.sql` 创建 `public.session_guard`、`public.session_revocation`；会话外键为 `session_guard.account_id uuid NOT NULL REFERENCES public.account(id)`。 |

两项使用同一份 I01-00 正式账号表。会话 SQL 版本排在账号表后是 Flyway 的执行顺序，不是两个子任务的合入顺序。I01-02 在隔离空库执行正式迁移，再从测试代码插入本用例所需账号数据；不依赖 I01-01 的实现，也不创建替代账号表。默认迁移、`db init` 和应用启动均不装载测试对象或数据；演示账号只由 `db seed` 创建，本地真实测试和教学部署的手动演示准备使用同一入口，流水线不自动运行；每个账号的密码只写入私有 manifest。

I01-01 在 `backend/account/` 提供唯一可被 Spring 注入的正式 `AccountSessionIdentity` Bean，由账号模块自行装配仓储和数据库访问。I01-02 通过 [AccountSessionIdentity](../../../../backend/account/src/main/java/io/github/iy88/project2/account/kernel/AccountSessionIdentity.java) 按请求取得接口，不在启动或构造阶段强制解析，也不依赖具体类。A-02 和 A-03 在实际需要账号身份但 Bean 缺席或账号存储故障时返回 503 `DEPENDENCY_UNAVAILABLE`，不签发 Cookie、不返回身份；不依赖账号的入口／注销路径仍照各自规则执行。测试替身仅用于测试。两项合入并重新构建启动后由 Spring 自动装配，不需要第三个对接 PR。

跨边界的状态字段写明对象：数据库 `teacher_qualification_status`／`account_status` 对应 Java 和 JSON 的 `teacherQualificationStatus`／`accountStatus`；前者是该账号的教师资格，后者是账号启停。独立的教师申请状态用 `applicationStatus`，不与账号的教师资格复用字段。同一字段在接口、样例和测试中不使用裸 `status` 代称。

## HTTP 契约

前缀 `/api/v1`。成功 JSON 直接返回对象，错误为 `{code,message,details?,traceId?}`。四个端点及其失败响应均使用 `Cache-Control: no-store`。状态和稳定错误码驱动客户端分支；取消请求不转换为业务错误。

| 操作 | 请求与权限 | 成功 | 拒绝／故障 |
| --- | --- | --- | --- |
| A-00 `GET /account/entry-context` | 公开入口，无请求体 | 200 `{csrfToken,expiresAt,limits:{passwordMinLength,passwordMaxLength,displayNameMaxLength}}`，设置入口 Cookie | 429 `ACCOUNT_ENTRY_RATE_LIMITED`；503 `DEPENDENCY_UNAVAILABLE` |
| A-02 `POST /account/session` | JSON `{email,password}`、入口 Cookie、匹配的 Origin 与 `X-CSRF-Token` | 200 `IdentityView`，设置 Session、CSRF Cookie，清除入口 Cookie | 400 `INVALID_REQUEST`（JSON 语法错误）；401 `INVALID_CREDENTIALS`；403 `CSRF_INVALID`／`ACCOUNT_DISABLED`；422 `INPUT_INVALID`；429 `ACCOUNT_ENTRY_RATE_LIMITED`；503 `AUTHENTICATION_UNAVAILABLE`（Redis）／`DEPENDENCY_UNAVAILABLE`（PostgreSQL 或账号服务未接入） |
| A-03 `GET /account/session` | 有效 Session，无请求体 | 200 `IdentityView`，可按续期间隔更新空闲到期 | 401 `AUTHENTICATION_REQUIRED`；503 `AUTHENTICATION_UNAVAILABLE`（Redis）／`DEPENDENCY_UNAVAILABLE`（PostgreSQL 或账号服务未接入） |
| A-04 `DELETE /account/session` | 匿名或已登录，无请求体，校验 Origin | 204 空响应并清除 Session、CSRF Cookie；无会话或重复注销同样返回 204 | 403 `CSRF_INVALID`；无法确认持久撤销时 503 `DEPENDENCY_UNAVAILABLE` |

入口签发默认每 IP 每分钟 60 次；登录默认每 10 分钟 IP 60 次、规范化邮箱及签名入口各 10 次，两端与实例共享 Redis 配额。A-02 先验证入口，语义校验和限流均须在凭据检查前完成；请求被限流时不会建立会话。429 返回整数秒 `Retry-After`，取触发限制中最晚解除的时间。共享客户端在 429 时将合法正整数秒数映射到 `ApiError.retryAfterSeconds`。响应头缺失或不合法时字段为 `undefined`，客户端只提示稍后手动重试，不估算等待时间或自动重放登录。

`IdentityView` 的公共字段为 `accountId`（UUID 字符串）、`displayName`、`email`、`accessLevel`、`role`（`STUDENT/TEACHER/ADMIN`）、`teacherQualificationStatus`（`NONE/PENDING/APPROVED/REJECTED`）、`accountStatus`（成功仅 `ENABLED`）、`revision`（正整数，依现有 OpenAPI）及 `session:{issuedAt,absoluteExpiresAt,idleExpiresAt}`（带时区时间戳）。响应排除凭据版本、内部会话 ID 和令牌。

## 全生命周期共同输入

- [OpenAPI](../../../../backend/backend-app/src/main/resources/static/openapi.json) 定义 A-00～A-28 及拆分出的 A-12A／A-12B、A-19A／A-19B 等 32 个 HTTP 操作；A-17 为进程内交接。各任务按分工交付本轮操作。共同字段和请求规则包括角色、修订号、分页、错误、`Retry-After`、`Idempotency-Key` 和 `If-Match`。
- 双端共用 `@project2/contracts`、`@project2/api-client` 的 `account`／`adminAccounts`；合成样例只保存在 API client 测试目录，不从正式 contracts 包导出。入口 CSRF 与会话 CSRF 分别使用；同一操作重试复用幂等键；头像使用签名 URL 直传。
- A-13／A-14 交付账户基础视图与稳定分页，LLM 额度字段、筛选与排序随 A-29～A-32 交付。正式管理员由 `account create-admin` 登记邀请，并通过管理端激活；演示账号由 seed 提供。
- [账号任务](01-account-persistence.md)拥有账号写入与锁，[安全任务](02-session-api.md)拥有邮件凭证、投递与会话撤销。注册在原账号事务消费验证码；邀请激活在该事务消费一次性 `token`；改密／重置／换绑在账号锁下同时更新凭据及撤销 guard；身份写入与 A-17 Outbox 同事务。各模块写入自己负责的表，端口随分工交付。

## 双端邀请激活

| 受邀对象 | 邮件入口（History 路由） | A-19 固定字段 |
| --- | --- | --- |
| 教师 | 业务端 `/activate?token=<token>` | `inviteRole: "TEACHER"` |
| 管理员 | 管理端 `/activate?token=<token>` | `inviteRole: "ADMIN"` |

两端用各自配置的站点地址生成邮件链接，浏览器直达 `/activate` 由该 SPA 接管。URL 的参数只有 `token`，激活页保留原始带 token 链接，不主动清除 query；刷新后仍可从 URL 恢复尚有效的凭证。页面只收昵称、密码与确认密码；密码一致后提交。成功后进入本站登录页。

A-19 `POST /api/v1/account/invitations/activate` 接收 `{token, inviteRole, displayName, password}` 及 A-00 入口 CSRF。后端以有效邀请中的邮箱与角色创建账号，要求请求的 `inviteRole` 与邀请角色相同；角色不一致返回 422 `EMAIL_VERIFICATION_INVALID`，凭证仍可在对应端使用。入口 Origin 与 CSRF 沿用共享 HTTP 约定，授权依据是有效邀请。激活成功返回 201 `AccountSummary`，下一步由用户登录。

A-12A 由管理端分页查看教师邀请，默认覆盖 `PENDING`、`ACCEPTED`、`CANCELLED`、`EXPIRED` 全部状态，并可按状态筛选；已超过有效期但仍为 `PENDING` 的记录按 `EXPIRED` 返回。A-12B 登记教师邀请，受控 CLI 登记管理员邀请。两端激活页都必须携带邀请 token：`ACTIVE` 时只显示激活表单；`EXPIRED` 时使用原 token 和受邀邮箱调用 A-19B 补发；无效、已消费或角色不匹配时不显示匿名恢复表单。激活页不以 A-18 的邮箱加用途方式重发邀请。凭证生成、有效期、事务与投递见[邮箱验证与账号资料](../../detailed-design/key-designs/邮箱验证与账号资料.md#邀请链接与凭证)。

交付顺序：公共契约维护人同步 OpenAPI、生成类型、共享客户端和替身样例；I01-01 负责邀请事务、账号写入及角色匹配，I01-02 负责凭证、投递和重发，I01-03／04 按固定角色实现各端页面和独立用例，I01-05 汇合后验收真实邮件链路。

## Cookie、续期及撤销

| Cookie | 属性与用途 |
| --- | --- |
| `__Host-p2_entry` | `Secure; HttpOnly; SameSite=Lax; Path=/`；带版本的签名入口上下文，默认 30 分钟。前端从 A-00 响应体取得配对 CSRF 值。 |
| `__Host-p2_session` | 同入口 Cookie 属性；随机、不透明的服务端会话凭据。 |
| `__Host-p2_csrf` | `Secure; SameSite=Lax; Path=/`；可由共享 Axios 读取。用于已登录写请求。 |

三个 Cookie 均省略 `Domain`；清除使用同名、同路径及主机范围并立即过期。两端各自 HTTPS、本域反代 `/api/v1`，浏览器不会把另一端 Cookie 发给当前入口。写请求要求唯一 Origin 并与可信外部请求的 scheme、host、port 一致；A-02 用入口 CSRF，普通已登录写操作用 Session CSRF，A-04 只查 Origin。客户端依赖浏览器自动生成 Origin。

认证先按令牌摘要查 Redis，再从 PostgreSQL 复核 guard、账号状态和凭据版本。默认绝对 30 天、空闲 7 天、超过 60 秒才续期；TTL 不超过两种期限的剩余时间。失效、过期或已撤销返回 401；存储故障拒绝授权并返回 503。A-04 可按令牌摘要定位 guard 并持久化撤销，Redis 删除失败仍可返回 204，由撤销记录和原 TTL 兜底。Redis 中残留的记录不得使旧会话恢复。注销作用于本次会话，无账号身份变更事件。

## 双端消费

调用共享客户端 `account.entryContext()`、`account.signIn(body, csrfToken)`、`account.session()`、`account.signOut()`。使用生成类型、同源 Cookie 和 `ApiError.status/code`。每端各自维护 `['identity']`；检查当前身份期间不渲染受保护内容。业务请求 401 清除该端身份及受保护缓存并引导登录，登录 401 直接展示凭据错误；身份恢复 503 保留可重试状态并阻止放行。A-04 成功后清除身份及受保护缓存，再回到本端公开入口。失败时显示可重试状态并等待服务端确认。

| `accessLevel` | 业务端 | 管理端 |
| --- | --- | --- |
| `STUDENT` | 学生能力 | 拒绝管理入口 |
| `PENDING_TEACHER` | 学生能力（资格审核中） | 拒绝管理入口 |
| `TEACHER` | 学生、教师能力 | 拒绝管理入口 |
| `ADMIN` | 学生、教师能力 | 管理员能力 |

一级公开页可匿名展示；调用业务服务或进入受保护深链时检查会话。登录后只恢复经本端路由器校验且身份有权访问的站内目标，否则进入本端可访问入口。成功登录的非管理员仍不得显示管理内容；服务端管理端点以当前身份独立拒绝，返回 403 `FORBIDDEN`。角色、密码、Cookie 凭据均不写入浏览器持久应用存储。

## 双端共享工具的交付边界

I01-00 负责人统一锁定两端使用的 TanStack Router／Query 版本及 Playwright，更新 workspace、两端依赖声明和 `frontend/pnpm-lock.yaml`。在公共基线提供根 `test:e2e` 及可分别运行两端的入口、两端的 Playwright 项目与本地启动配置，默认走同源假 API，不依赖 Java 后端、PG 或 Redis。已提供 `pnpm --dir frontend test:e2e` 和 `pnpm --dir frontend --filter <user-web|admin-web> test:e2e`。I01-03／04 各自在本端目录写用例；共享依赖升级或工具调整由维护人单独修改并同步，不在两个业务 PR 中分别处理。

### 双端浮层通知

`@project2/ui/notifications` 提供 `NotificationHost` 和 `toast`。业务端与管理端分别在各自 SPA 根部挂载一个 `NotificationHost`，用 `toast.success`、`toast.error` 或 `toast.info` 提示操作结果和限流。通知显示在页面上方，可手动关闭并自动消失；表单位置和输入保持原样。字段校验就地显示，身份恢复 503 由页面内的重试状态呈现。

I01-03 把业务端现有的 Sonner 入口与调用迁到共享模块；I01-04 用共享模块接入管理端，统一通知外观与行为。共享依赖及锁文件由 I01-00 维护。

## 公用样例与独立验收

```json
{
  "accountId": "00000000-0000-4000-8000-000000000001",
  "displayName": "示例学生",
  "email": "student@example.test",
  "accessLevel": "STUDENT",
  "role": "STUDENT",
  "teacherQualificationStatus": "NONE",
  "accountStatus": "ENABLED",
  "revision": 1,
  "session": {
    "issuedAt": "2026-12-07T02:00:00Z",
    "absoluteExpiresAt": "2027-01-06T02:00:00Z",
    "idleExpiresAt": "2026-12-14T02:00:00Z"
  }
}
```

管理员样例使用不同账号 UUID 和邮箱，同时将 `role/accessLevel` 改为 `ADMIN`、`teacherQualificationStatus` 改为 `APPROVED`。入口替身返回字符串 CSRF 值、带时区到期时间及限制 `12/256/64`。错误替身返回对应 HTTP 状态及顶层 JSON，例如 `{"code":"AUTHENTICATION_UNAVAILABLE","message":"身份服务暂不可用，请重试。"}`。对 SPA 使用同源拦截或本地假 API，按端隔离会话状态；每个用例重置状态，登录成功后探测返回同一身份，退出后返回 401，可单独注入 503。真实 Cookie 和 CSRF 属性由 I01-02 的后端测试验证。SPA 各自用假 API 验收，管理端仍须验证非管理员被拒绝。账号和会话服务就绪后，本地真实浏览器冒烟从 `db init`、`db seed` 和私有 manifest 开始，任选一端验证登录、刷新恢复身份、退出。切换另一端前清除本地主机的站点 Cookie，或使用隔离的浏览器会话；不要求搭建双本地 HTTPS 主机名或验收双端 Cookie 隔离。这不改变生产的独立 HTTPS 主机、Cookie 及 Origin／CSRF 约定。

| 验收方 | 执行与通过条件 |
| --- | --- |
| I01-01 | 隔离 PG 验证迁移、邮箱唯一性及正常／错误／停用／故障分支；两连接验证邮箱唯一性和账号行锁语义。 |
| I01-02 | 账号替身覆盖各结果及 PostgreSQL 故障；HTTP 用例断言请求、状态、错误体、Cookie、缓存、权限。隔离 PostgreSQL／Redis 验证 guard、续期边界、Redis 写入失败后的撤销、旧令牌与重复退出。 |
| I01-03／04 | 同一套公开样例覆盖匿名深链、登录、刷新、权限不足、503、退出后回退。管理端追加非管理员有效会话拒绝；业务端验证待批入口及教师／管理员的继承能力。 |
| 公共契约维护人 | 比对 [OpenAPI](../../../../backend/backend-app/src/main/resources/static/openapi.json) 与上表，校验生成类型与共享客户端。以 `pnpm --dir frontend check:contracts` 校验生成类型和 OpenAPI 一致。 |

每方记录输入提交、实际命令、真实依赖与替身的范围、未执行项；公用样例是对接输入，测试通过须有实际运行结果。
