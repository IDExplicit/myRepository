# 业务后端（services/backend）

小程序只和这里通信；这里负责登录、校验、落库，再通过内网 HTTP 调用 AI 服务（`services/ai`）。

- 接口约定（路径、字段、错误码、校验规则以它为准）：[docs/architecture/app-api.md](../../docs/architecture/app-api.md)
- AI 服务接口：`contracts/ai-service.openapi.json`，客户端模型由它生成
- 用户档案快照：`contracts/user-context.schema.json`，每次调 AI 服务时随请求带上

技术栈：Spring Boot 3.3、Java 17、MyBatis-Plus、Flyway、H2（本地）/ MySQL 8（服务器）、Redis（存 refreshToken 和每日 AI 限额的计数，本地开发用内存实现）、jjwt（accessToken）、springdoc、Lombok。

## 环境（Spring profile）

| 环境 | 数据库 | 开发者登录 | H2 控制台 | CORS | 用在哪 |
|---|---|---|---|---|---|
| `local` | H2 文件库 `data/backend/dev.mv.db` | 开 | 开 | 开 | 本机开发（日常用这个） |
| `mysql` | MySQL 8.0 | 关 | 关 | 关 | 服务器部署；本机连虚拟机上的库 |
| 默认（不带环境） | H2 文件库（同 `local`） | 关 | 关 | 关 | 只作配置基线，别直接用 |
| `test` | H2 内存库 | 开 | 关 | 关 | 只给自动化测试用，见 `src/test/resources` |

## 启动

前置条件：JDK 17 和 Maven 3.8。本机 JDK 17 装在 `D:\Program Files\Java\jdk-17`，而 PATH 里 Java 8 排在前面，所以每开一个新终端都要先设 `JAVA_HOME`（Maven 用的是 `JAVA_HOME`）。依赖第一次需要联网下载，之后可以加 `-o` 离线运行。

所有命令都在 `services/backend` 目录下执行——H2 的数据库是相对路径，换目录会另建一个空库。

### Git Bash

```bash
export JAVA_HOME="$(cygpath -w '/d/Program Files/Java/jdk-17')"
cd /d/Projects/ai-fit-coach/services/backend
mvn -o spring-boot:run -Dspring-boot.run.profiles=local
```

Git Bash 的终端是 UTF-8，而 Java 默认按系统编码（GBK）输出，日志里的中文会乱码。加上这个参数让日志按 UTF-8 输出：

```bash
mvn -o spring-boot:run -Dspring-boot.run.profiles=local -Dspring-boot.run.jvmArguments="-Dfile.encoding=UTF-8"
```

### PowerShell

```powershell
$env:JAVA_HOME = 'D:\Program Files\Java\jdk-17'
cd D:\Projects\ai-fit-coach\services\backend
mvn -o spring-boot:run "-Dspring-boot.run.profiles=local"
```

PowerShell 的控制台是 GBK，和 Java 的默认输出一致，不用额外加参数。

### 用 jar 启动

`spring-boot:run` 每次都要经过 Maven；想单独起一个进程时先打包。注意 PATH 里的 `java` 是 Java 8，要显式用 JDK 17 的那个：

```bash
# Git Bash
mvn -o -DskipTests package
"/d/Program Files/Java/jdk-17/bin/java" -Dfile.encoding=UTF-8 -jar target/backend-0.1.0.jar --spring.profiles.active=local
```

```powershell
# PowerShell
mvn -o "-DskipTests" package
& "$env:JAVA_HOME\bin\java.exe" -jar target\backend-0.1.0.jar "--spring.profiles.active=local"
```

后端在运行时 jar 文件被占用，这时重新 `mvn package` 会失败，先停掉后端。

### 启动之后

| 地址 | 说明 |
|---|---|
| http://127.0.0.1:8080/healthz | 健康检查，不用登录，返回 `{"status":"ok"}` |
| http://127.0.0.1:8080/swagger-ui.html | Swagger UI，可以在这上面直接调接口 |
| http://127.0.0.1:8080/v3/api-docs | OpenAPI JSON |
| http://127.0.0.1:8080/h2-console | H2 控制台，只有 `local` 环境开 |

H2 控制台的登录信息（和 `application.yml` 里的数据源一致）：

- JDBC URL：`jdbc:h2:file:../../data/backend/dev;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE`
- User Name：`sa`，Password：留空
- 控制台跑在后端进程里，所以要后端正在运行时才能连

会调 AI 服务的只有三个接口：`POST /training/extract`、`POST /coach/conversations/{id}/messages`（流式）、`POST /equipment/recognize`，其余接口不依赖它。要用真实结果，先在 `services/ai` 里把 AI 服务起到 `http://127.0.0.1:8000`（启动方式见[本地开发手册](../../docs/runbooks/local-dev.md)）。这三个接口每个用户每天有次数上限，见下面「每日 AI 限额」。

## 调试接口

`local` 环境可以用开发者登录，跳过微信。响应是统一外壳，接口数据在 `data` 里（见下面「统一响应外壳」）：

```bash
# 1. 登录，拿到一对令牌：accessToken（默认 30 分钟）和 refreshToken
curl -s -X POST http://127.0.0.1:8080/api/v1/auth/dev-login \
  -H "Content-Type: application/json" -d '{"displayName":"dev"}'
# 2. 带上 accessToken 调接口（Authorization: Bearer <accessToken>）
curl -s http://127.0.0.1:8080/api/v1/me -H "Authorization: Bearer <accessToken>"
# 3. accessToken 过期后（401 unauthorized），用 refreshToken 换新的一对；旧的那张同时作废
curl -s -X POST http://127.0.0.1:8080/api/v1/auth/refresh \
  -H "Content-Type: application/json" -d '{"refreshToken":"<refreshToken>"}'
```

在 Git Bash 里，请求体含中文时 curl 会按 GBK 发送。先把请求体写进一个 UTF-8 文件，再用 `--data-binary @文件` 发；或者直接用 Swagger UI。`-F` 的字段值也一样，中文先写进文件再用 `-F "hint=<文件"`（开头的 `<` 表示从文件读）。

```bash
# 私教对话（流式）。-N 关掉 curl 的输出缓冲，才看得到逐字输出
curl -s -X POST http://127.0.0.1:8080/api/v1/coach/conversations -H "Authorization: Bearer <accessToken>"
curl -N -s http://127.0.0.1:8080/api/v1/coach/conversations/<id>/messages \
  -H "Authorization: Bearer <accessToken>" -H "Content-Type: application/json" --data-binary @message.json
# 器械识别：照片 + 一句描述
curl -s http://127.0.0.1:8080/api/v1/equipment/recognize \
  -H "Authorization: Bearer <accessToken>" -F "file=@photo.jpg" -F "hint=<hint.txt"
```

## 环境变量

密钥一律用环境变量传，不写进仓库。

| 变量 | 对应配置 | 默认值 | 说明 |
|---|---|---|---|
| `AI_BASE_URL` | `app.ai.base-url` | `http://127.0.0.1:8000` | AI 服务地址 |
| `AI_INTERNAL_TOKEN` | `app.ai.internal-token` | `dev-internal-token` | 调 AI 服务带的 `X-Internal-Token`，要和 AI 服务那边配的一致；服务器上必须换掉 |
| `APP_AI_DAILY_LIMIT` | `app.ai.daily-limit` | `200` | 每个用户每天能调用 AI 服务几次（抽取、私教对话、器械识别共用），`0` 表示不限，负数启动失败。见下面「每日 AI 限额」 |
| `WX_APPID` / `WX_SECRET` | `app.wx.app-id` / `app-secret` | 空 | 微信小程序凭据。没配时 `POST /auth/wx-login` 返回 401 `wx_login_failed` |
| `JWT_SECRET` | `app.auth.jwt-secret` | 本地是一个只适合本地的默认值；`mysql` 环境没有默认值 | 签 accessToken（JWT，HS256）用的密钥，按 UTF-8 至少 32 个字节，不够会启动失败。服务器上在 `infra/.env` 里设置。换了它，已签发的 accessToken 全部失效 |
| `APP_ACCESS_TOKEN_TTL_SECONDS` | `app.auth.access-token-ttl-seconds` | `1800` | accessToken 的有效期（秒），也是登录响应里的 `expiresIn` |
| `APP_REFRESH_TOKEN_TTL_DAYS` | `app.auth.refresh-token-ttl-days` | `30` | refreshToken 的有效期（天），每次刷新重新计时 |
| `APP_REFRESH_TOKEN_STORE` | `app.auth.refresh-token-store` | `memory` | refreshToken 存在哪：`memory` 或 `redis`，别的值启动失败。每日 AI 限额的计数跟着它走，用的是同一个选择。服务器上 compose 设成 `redis` |
| `REDIS_HOST` / `REDIS_PORT` / `REDIS_PASSWORD` | `spring.data.redis.*` | `127.0.0.1` / `6379` / 空 | 只在 `mysql` 环境读取；只有 `APP_REFRESH_TOKEN_STORE=redis` 时才会去连 |
| `DB_URL` / `DB_USER` / `DB_PASSWORD` | `spring.datasource.*` | 见 `application-mysql.yml` | 只在 `mysql` 环境读取 |
| `APP_DEV_LOGIN_ENABLED` | `app.dev-login-enabled` | `local` 为 `true`，其余为 `false` | 显式开关开发者登录，优先级高于 profile 配置文件 |
| `APP_STORAGE_EQUIPMENT_DIR` | `app.storage.equipment-dir` | `../../data/backend/equipment` | 器械识别上传的照片留档目录（相对 `services/backend`），见下面「器械识别」。设为空则不保存 |

此外是 Spring Boot 自带的几个：`SPRING_PROFILES_ACTIVE`（代替命令行里的 `--spring.profiles.active`）、`SERVER_PORT`（默认 8080）、`TZ`（服务器的「今天」按这个时区算，国内设 `Asia/Shanghai`）。

## 接口一览

根路径 `/api/v1`。除健康检查和 `/auth/**` 下的四个接口外，都要 `Authorization: Bearer <accessToken>`。每个响应都带 `X-Request-Id`，客户端可以自己带，后端会沿用它并透传给 AI 服务。

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/healthz` | 健康检查，不带响应外壳 |
| POST | `/api/v1/auth/wx-login` | 微信登录：code 换一对令牌（accessToken + refreshToken） |
| POST | `/api/v1/auth/dev-login` | 开发者登录（仅 `local`，其他环境 403），响应同微信登录 |
| POST | `/api/v1/auth/refresh` | 用 refreshToken 换新的一对令牌，旧的同时作废；不需要 `Authorization` |
| POST | `/api/v1/auth/logout` | 登出，作废 refreshToken，响应 204；不需要 `Authorization` |
| GET | `/api/v1/me` | 我的档案 |
| PUT | `/api/v1/me/profile` | 更新档案：只改出现的字段，传 `null` 表示清空 |
| PUT | `/api/v1/me/injuries` | 整体替换伤病列表 |
| PUT | `/api/v1/me/body-metrics` | 按测量日期记录身体指标（同一天只留一条，再记一次视为更正） |
| POST | `/api/v1/training/extract` | 自然语言 → 确认卡片（调 AI 服务，不入库；占每日限额） |
| POST | `/api/v1/training/sessions` | 确认后的训练记录入库 |
| GET | `/api/v1/training/sessions?from=&to=` | 按日期区间列出，新的在前 |
| GET | `/api/v1/training/sessions/{id}` | 单次训练详情 |
| DELETE | `/api/v1/training/sessions/{id}` | 删除 |
| GET | `/api/v1/coach/conversations` | 私教对话的会话列表，最近用过的在前 |
| POST | `/api/v1/coach/conversations` | 新建空会话，201 |
| DELETE | `/api/v1/coach/conversations/{id}` | 删除整个会话（连同消息） |
| GET | `/api/v1/coach/conversations/{id}/messages` | 会话的全部消息，按时间正序 |
| POST | `/api/v1/coach/conversations/{id}/messages` | 发一句话，SSE 流式返回回复（调 AI 服务；占每日限额） |
| POST | `/api/v1/equipment/recognize` | 器械识别：上传照片（调 AI 服务；占每日限额） |

几条容易踩的约定：

- **成功响应的数据在 `data` 里**，外面是统一外壳（见下一节）。写前端、调接口、看测试断言时都记得先取 `data`。
- 别人的训练记录、会话一律返回 404 `not_found`，不区分「不存在」和「不属于你」。
- 调用 AI 服务的三个接口受每日限额约束：超限是 429 `rate_limited`，`data` 为 null，`message` 可以直接给用户看（见下面「每日 AI 限额」）。
- 只有 `validation_error` 带 `details`，逐个字段说明；顶层 `message` 取第一条明细。
- AI 服务出错时对外只有两种结果：502 `ai_service_error` 和 504 `ai_service_timeout`。上游的错误码和原文只写在本服务的日志里（按 `X-Request-Id` 去搜 `AI 服务调用失败`），不返回给小程序。流式对话是例外：响应已经开始写了，改不了状态码，改用同名的 `error` 事件。
- 错误体一律是 JSON，不跟着请求的 `Accept` 走内容协商。小程序调流式接口时只带 `Accept: text/event-stream`，协商的话 404 / 400 会被抬成没有响应体的 500。
- 两个例外：路径存在但请求方法不对是 405 `method_not_allowed`；请求头 `Accept` 不接受该接口返回的类型时是 406，这时连 JSON 错误体都发不出去，只有状态码。
- 入库时被数据库拒绝（长度或取值范围超出了列的定义）按 400 `validation_error` 返回，不归到 500。正常情况校验已经把这些挡在前面，走到这里说明漏了规则，日志里有一条 `入库校验可能漏了规则` 的 WARN 可以对照。

## 统一响应外壳

`/api/` 下的 JSON 响应，成功和失败用的是同一个结构，四个字段一定有：

```json
// 成功：HTTP 2xx，接口自己的数据在 data 里
{ "code": "ok", "message": "ok", "data": { "id": 1, "displayName": "小明" }, "requestId": "…" }
// 失败：HTTP 状态码 ≥ 400，data 为 null；details 只有 validation_error 带
{ "code": "validation_error", "message": "请选择训练日期", "data": null, "requestId": "…", "details": [ { "field": "date", "message": "请选择训练日期" } ] }
```

- 成功时 `code` 和 `message` 固定都是 `ok`；失败时取错误码表里的值（见 app-api.md）。`requestId` 和响应头 `X-Request-Id` 相同。
- 控制器的方法只返回 `data` 那一部分，外壳由 `ResponseEnvelopeAdvice` 统一加上（结构是 `ApiResponse`）；失败的响应由 `GlobalExceptionHandler` 直接写成同一个结构。**写新的接口时不用也不该自己包一层。**
- OpenAPI 文档（`/v3/api-docs`、Swagger UI）里 `/api/` 下 2xx 响应的 schema 也带着这层外壳，和实际返回的一致。
- 不带外壳的有四种，各有原因：`/healthz`（就是 `{"status":"ok"}`，给探针用的，路径也不在 `/api/` 下）；`/v3/api-docs` 等文档接口；没有内容可返回的 204（`POST /auth/logout` 和两个 `DELETE`，压根没有响应体）；SSE 流式接口（`POST /coach/conversations/{id}/messages` 直接写响应流，不经过 JSON 转换器。流开始之前出的错仍然是上面的失败外壳）。

## 登录与鉴权（双 token）

登录成功拿到一对令牌，两个各管一半：

| 令牌 | 是什么 | 有效期 | 后端存不存 |
|---|---|---|---|
| `accessToken` | JWT（HS256）。payload 里是 `sub`（用户 ID）、`iss`、`typ`、`iat`、`exp`、`jti` | 默认 30 分钟（`APP_ACCESS_TOKEN_TTL_SECONDS`） | 不存。每个请求只验签名、签发者、类型和过期时间，不查库 |
| `refreshToken` | 32 字节安全随机数的 base64url，里面不含任何信息 | 默认 30 天（`APP_REFRESH_TOKEN_TTL_DAYS`），每次刷新重新计时 | 存在 `SessionStore` 里：`aifit:auth:refresh:<refreshToken>` → 用户 ID |

为什么拆成两张：如果只有一张长效的 token，要么每个请求都得查一次存储（看它有没有被登出），要么就没法登出。拆开之后，平时每个请求只做一次签名校验，不碰数据库和 Redis；「可以撤销」这件事交给用得很少的 refreshToken。

- 拦截器（`AuthInterceptor`）只认 `accessToken`：没带、签名不对、过期，都是 401 `unauthorized`，不细分原因（对客户端都是「刷新或重新登录」）。`refreshToken` 不是 JWT，拿它当 accessToken 用同样是 401。
- `POST /auth/refresh` 用 `refreshToken` 换**新的一对**，旧的当场作废（轮换）：同一个 `refreshToken` 只能换一次，再拿来是 401 `invalid_refresh_token`。所以客户端同时遇到多个 401 时，刷新要合成一次、只发一个请求。
- `POST /auth/logout` 只作废 `refreshToken`。accessToken 在过期之前（最长 30 分钟）仍然可用，这是有意的取舍，换来的是每个请求都不用查存储。
- 每次登录都发新的一对，这个账号已有的 `refreshToken` 不受影响：同一个账号可以同时登录多台设备。
- `refreshToken` 存在哪由 `APP_REFRESH_TOKEN_STORE` 决定：`memory`（默认，本地开发和测试）或 `redis`（服务器），在 `AuthStoreConfig` 里按配置装配。两个实现的语义一样，Redis 那个用的 `GETDEL` 把「取出」和「作废」合成一条命令（需要 Redis 6.2+）。每日 AI 限额的计数和它共用这一个选择，没有单独的开关。

## 每日 AI 限额

模型调用按 token 计费。小程序分享给别人之后，单个用户不能无限制地消耗模型调用，所以调用 AI 服务的三个接口——训练记录抽取、给私教发消息、器械识别——每个用户每天有次数上限（`APP_AI_DAILY_LIMIT`，默认 200，`0` 表示不限；负数多半是写错了，后端启动失败）。

- **算哪些接口**：只有上面三个。查记录、改档案、入库（`POST /training/sessions`）这些不调 AI 服务的接口不受影响，超限之后照常可用。
- **怎么计数**：按请求算，不按 token。一个请求就是一次，不论 AI 服务最后成功与否（返回 502、504 也算）；三个接口共用一个额度。器械识别在 AI 服务那边是识别、个性化两步，输出不合格时还有修复调用，这些内部调用不另外计。
- **哪些不计数**：在调 AI 服务之前就失败的请求——没登录（401）、参数不合法（400）、不是自己的会话（404）——不占额度。
- **什么时候判断**：参数校验、归属校验都通过之后，调 AI 服务之前。超过限额的那一次也计数，之后同一个用户当天的每次请求都返回 429 `rate_limited`，直到零点。
- **按用户、按天**：每个用户各数各的；「今天」按服务器时区的自然日算（容器里设 `TZ=Asia/Shanghai`），零点重新计数。
- **流式对话的 429**：限额在响应头定成 SSE 之前判断，所以超限返回的是普通的 JSON 错误体（HTTP 429），不是事件流，被拒的那句话也不会入库。
- **计数存在哪**：和 refreshToken 用同一个选择（`APP_REFRESH_TOKEN_STORE`）。内存实现后端一重启就清零，多个实例各数各的；Redis 实现的 key 是 `aifit:quota:<userId>:<yyyyMMdd>`，当天的第一次计数时设 36 小时过期。Redis 连不上时这三个接口返回 500，不会悄悄放行。

## 私教对话

AI 服务不保存对话，历史记录在业务后端（`conversation`、`message` 两张表，`V2__coach_conversation.sql`）。发一句话（`POST /coach/conversations/{id}/messages`）的流程：

1. 校验。会话不存在或不是自己的返回 404，内容为空或超过 4000 字返回 400；这两个都过了再看每日 AI 限额，超限返回 429。这几类错误在响应头定成 SSE **之前**就返回了，所以是普通的 JSON 错误体，不是流。限额放在归属校验之后扣，不是自己的会话不占额度。
2. 用户消息先入库。回复失败时它也留着：会话里只有这一条，没有助手消息，前端显示成「没收到回复」。
3. 调 AI 服务的 `POST /internal/v1/ai/coach-chat/stream`。请求体是最近 20 条历史加这条新消息、会话里保存的滚动摘要、用户档案快照。AI 服务只用最近 12 条历史生成回复，更早的内容靠摘要带过去。
4. 把 AI 服务的 `start`、`delta` 逐个转发给前端，每写一个事件就 flush。收到它的 `meta` 后：助手消息入库（内容是所有 delta 拼起来）、`summary_updated` 为 true 时更新会话的摘要、`meta.calls` 写 `ai_call_log`，最后发业务后端自己的 `meta` 事件。

几条实现上的约定：

- 事件格式、错误码见 app-api.md。AI 服务出错时以 `error` 事件结束，`code` 是 `ai_service_error` / `ai_service_timeout`；上游的错误码和原文只写日志。
- 超时分两层：等 AI 服务的响应头超过 `app.ai.timeout-seconds`，或者流中途这么久没有新内容。后者由 `AiServiceClient` 里的看门狗负责——JDK HttpClient 的请求超时只管到响应头，响应体是边读边到的。
- 没收到 `meta` 就断了的流不算成功：已经转发出去的半截回复不入库，以 `error` 事件结束。
- 回复是在请求线程上同步写的，一个进行中的回复占一个 Tomcat 线程。前端断开（用户退出页面）后，下一次写失败时这一轮就结束，同样不入库。
- 会话标题是第一条用户消息的前 20 个字（按码点算，不把 emoji 切成半个）。`updatedAt` 在收到消息时更新；回复失败的会话也算用过，列表里同样排在前面。没有消息的会话 `updatedAt` 为 null，排在最后。
- 历史里有空消息或超过 4000 字的回复时，发给 AI 服务前会跳过或截断——契约限制单条 4000 字，不处理的话那个会话就再也聊不下去。

## 器械识别

`POST /equipment/recognize` 收 `multipart/form-data`：`file`（照片）和可选的 `hint`（一句描述，最长 200 字）。

- 格式只看文件头（JPEG / PNG / WebP 的魔数），不看浏览器给的 Content-Type 和扩展名：发给 AI 服务的 `mime` 必须和真实内容一致。认不出、没传 `file`、超过大小都返回 400 `validation_error`，不会调到 AI 服务。
- 照片的各项校验通过后先扣一次每日 AI 限额，超限返回 429 `rate_limited`（这时照片还不留档）；限额为 0 时不限。
- 大小上限 5 MB，多一个字节就 400。`spring.servlet.multipart.max-file-size` 配的是 6 MB：超过它的文件在容器层就被拒收，`GlobalExceptionHandler` 同样转成 400。
- 通过后读成 base64，调 AI 服务的 `POST /internal/v1/ai/equipment-recognition`，结果按 app-api.md 转成小驼峰返回；`meta.calls`（识别、个性化两步）写 `ai_call_log`。
- 原图留档：保存到 `app.storage.equipment-dir`（默认 `data/backend/equipment`，相对 `services/backend`），文件名是请求 ID，如 `<X-Request-Id>.jpg`。目的是以后拿真实照片复核识别效果，和识别结果本身无关：存不下来只打一行日志，不影响接口。目录只增不减，要自己清理；服务器上把它指到挂载的卷上，或者设为空不保存。

## 目录结构

```
services/backend/
├─ pom.xml
├─ src/main/java/com/aifitcoach/backend/
│  ├─ BackendApplication.java
│  ├─ config/       X-Request-Id 过滤器、鉴权拦截器、请求上下文、CORS、配置项；统一响应外壳（ResponseEnvelopeAdvice）、
│  │                OpenAPI 文档里给 2xx 响应包外壳（OpenApiConfig）、refreshToken 存储和每日限额计数的装配（AuthStoreConfig）
│  ├─ controller/   HealthController、AuthController、MeController、TrainingController、
│  │                CoachController（含 SSE 的写出，每日限额也在这里扣）、EquipmentController
│  ├─ service/      AuthService、TokenService（accessToken 的签发和校验）、UserService、TrainingService、
│  │                CoachService、EquipmentService、UserContextService、AiCallLogService、
│  │                AiQuotaService（每日 AI 限额：扣一次额度，超限抛 RateLimitedException），
│  │                SessionStore（接口，存的是 refreshToken）+ InMemorySessionStore / RedisSessionStore，
│  │                DailyQuotaStore（接口，每日限额的计数）+ InMemoryDailyQuotaStore / RedisDailyQuotaStore
│  ├─ client/       AiServiceClient（调 AI 服务的门面，含流式对话的 SSE 解析）、WxApiClient（微信 jscode2session）、
│  │                AiStreamEvent / AiStreamMeta（流式对话的事件和 meta）
│  ├─ client/api/   ↓ openapi-generator 按 contracts/ai-service.openapi.json 生成，
│  ├─ client/model/ ↓  在 target/generated-sources 下，不要手改
│  ├─ dto/          接口的请求和响应结构（record），以及统一响应外壳 ApiResponse
│  ├─ entity/       表对应的类；mapper/ 是 MyBatis-Plus 的 BaseMapper
│  └─ error/        ApiException 及子类、GlobalExceptionHandler（失败响应也写成 ApiResponse）
├─ src/main/resources/
│  ├─ application.yml          配置基线（H2、multipart 上限、照片留档目录、登录鉴权 app.auth.*、每日 AI 限额 app.ai.daily-limit）
│  ├─ application-local.yml    本地开发：dev-login、CORS、H2 控制台、带请求 ID 的日志格式
│  ├─ application-mysql.yml    连 MySQL 和 Redis；JWT 密钥不给默认值
│  ├─ db/migration/            公共迁移脚本，H2 和 MySQL 都要能跑：V1__init.sql、V2__coach_conversation.sql、
│  │                           V3__column_comments.sql（给已有字段补注释）、V5__candidate_comments.sql
│  │                           （候选带上 muscles / caution 之后，更新 training_exercise 三列的注释）
│  ├─ db/migration-h2/         只对 H2 成立的脚本：V4__table_comments.sql（表注释）
│  └─ db/migration-mysql/      只对 MySQL 成立的脚本：V4__table_comments.sql（表注释，正文和 H2 那份相同）
└─ src/test/
   ├─ java/com/aifitcoach/backend/
   │  ├─ ApplicationStartupTest        上下文能启动、Flyway 建表、每张表和字段都有注释、healthz、OpenAPI 文档、
   │  │                                配置错了（密钥太短、存储类型不认识）启动失败
   │  ├─ controller/TrainingFlowApiTest 训练记录全流程（真实 HTTP，AI 客户端打桩；含候选的 muscles / caution 透传）
   │  ├─ controller/CoachFlowApiTest    私教对话全流程（SSE、落库、错误事件、流开始前的错误）
   │  ├─ controller/EquipmentApiTest    器械识别（MockMvc 上传、字段映射、各种 400）
   │  ├─ controller/AuthFlowApiTest     登录、鉴权、刷新、登出（双 token），以及统一响应外壳和它的例外
   │  ├─ controller/AiQuotaApiTest      每日 AI 限额：三个接口的 429、按用户分开、哪些请求不计数（真实 HTTP）
   │  ├─ service/UserContextServiceTest 快照符合 user-context.schema.json
   │  ├─ service/AuthServiceTest       登录、刷新、登出的分支
   │  ├─ service/TokenServiceTest      accessToken 的签发与校验（JWT 里带什么、哪些情况判为无效）
   │  ├─ service/RedisSessionStoreTest  refreshToken 的 Redis 实现（模拟模板，不连真实的 Redis）
   │  ├─ service/RedisDailyQuotaStoreTest 每日限额计数的 Redis 实现（同样用模拟模板）
   │  ├─ client/AiServiceClientTest    对假 AI 服务：请求头、请求体、错误和超时的映射、流式事件的转发
   │  ├─ client/WxApiClientTest        对假微信接口
   │  └─ support/                      FakeHttpServer（含流式应答）、SchemaSupport、Fixtures、
   │                                   Envelopes（从响应外壳里取 data）
   └─ resources/
      ├─ application-test.yml          测试用内存库，不碰本地开发数据；照片存到 target/test-equipment
      └─ fixtures/                     AI 服务的假响应
```

数据落在仓库根目录的 `data/backend/`（已被 git 忽略）：`dev.mv.db` 是 H2 库，`equipment/` 是器械识别留档的照片。

## 测试

```bash
# Git Bash
export JAVA_HOME="$(cygpath -w '/d/Program Files/Java/jdk-17')"
cd /d/Projects/ai-fit-coach/services/backend
mvn -o test                          # 全部
mvn -o test -Dtest=TrainingFlowApiTest   # 只跑一个类
```

```powershell
# PowerShell
$env:JAVA_HOME = 'D:\Program Files\Java\jdk-17'
cd D:\Projects\ai-fit-coach\services\backend
mvn -o test
mvn -o test "-Dtest=TrainingFlowApiTest"
```

- 14 个测试类、131 个用例，全部离线：不连真实的 AI 服务、微信、模型和 Redis。假服务用 JDK 自带的 `HttpServer` 起在随机端口上（`support/FakeHttpServer`），Redis 用 Mockito 模拟。
- 控制器测试走真实 HTTP（随机端口；器械识别的大部分用例用 MockMvc），流式对话的两条用例直接验证「事件在回复写完之前就到了客户端」和「客户端中途断开后不入库半截回复」。断言成功响应时用 `support/Envelopes.data(...)` 取外壳里的 `data`，它会顺带检查外壳本身对不对。
- `AiQuotaApiTest` 测每日 AI 限额时不为不同的限额另起 Spring 上下文：直接改 `AppProperties` 里的 `dailyLimit`，每个用例结束后改回去（上下文是几个控制器测试共用的）。每个用例用不同的 dev-login 昵称，天然是不同的用户，计数互不影响。因为改的是共享 bean 里的值，测试类不能并行跑（surefire 默认就是串行的）。计数规则本身（0 不限、负数启动失败、按用户分开）在不启动 Spring 的 `AiQuotaServiceTest` 里。
- `ApplicationStartupTest` 里有两条「配置错了要启动失败」的用例，会带着非法配置把整个应用再启动一次（test 环境、随机端口），各占几秒；跑测试时日志里那两段启动失败的异常是预期的。
- 每个用例的结果在 `target/surefire-reports/`。
- 测试用 `test` 环境的内存库，不会动 `data/backend` 下的开发数据。
- 契约校验读的是 `../../contracts/`，所以要在 `services/backend` 下跑。

## 切到 MySQL

`mysql` 环境连真实的 MySQL 8.0——服务器上由 Docker 跑的那个，或者任何本机能访问到的 MySQL。建库（utf8mb4）和一个账号，然后把地址传进去，表由 Flyway 启动时自动建：

```bash
# Git Bash
export JAVA_HOME="$(cygpath -w '/d/Program Files/Java/jdk-17')"
cd /d/Projects/ai-fit-coach/services/backend
export DB_URL='jdbc:mysql://192.168.1.50:3306/ai_fit_coach?useUnicode=true&characterEncoding=utf8&allowPublicKeyRetrieval=true&useSSL=false'
export DB_USER=ai_fit_coach
export DB_PASSWORD='数据库密码'
mvn -o spring-boot:run -Dspring-boot.run.profiles=mysql
```

```powershell
# PowerShell
$env:JAVA_HOME = 'D:\Program Files\Java\jdk-17'
cd D:\Projects\ai-fit-coach\services\backend
$env:DB_URL = 'jdbc:mysql://192.168.1.50:3306/ai_fit_coach?useUnicode=true&characterEncoding=utf8&allowPublicKeyRetrieval=true&useSSL=false'
$env:DB_USER = 'ai_fit_coach'
$env:DB_PASSWORD = '数据库密码'
mvn -o spring-boot:run "-Dspring-boot.run.profiles=mysql"
```

- 连接串里的 `allowPublicKeyRetrieval=true&useSSL=false` 是为不带 TLS 的内网连接准备的（MySQL 8 默认的 `caching_sha2_password` 在非加密连接上需要它）；库如果启用了 TLS 就把这两个参数去掉。
- `mysql` 环境不给 `JWT_SECRET` 默认值，没设就启动失败：本机连虚拟机上的库调试时也要设一个（至少 32 个字符）。
- refreshToken 默认仍存内存。要连 Redis，再设 `APP_REFRESH_TOKEN_STORE=redis` 和 `REDIS_HOST` / `REDIS_PORT` / `REDIS_PASSWORD`。
- `mysql` 环境默认关闭开发者登录。本机用 H5 调试需要登录时，加 `APP_DEV_LOGIN_ENABLED=true`。
- 迁移脚本的几条约定：
  - `db/migration` 是公共脚本，H2（MySQL 模式）和 MySQL 8 都要能跑。只对一种数据库成立的写法放 `db/migration-h2/` 或 `db/migration-mysql/`，两边的版本号要对应。Flyway 会把 `db/migration` 的子目录也当成迁移扫进来，所以这两个目录不能放在它里面。
  - 新表、新列直接在语句里写注释：列是 `列定义 COMMENT '…'`，表是 `) COMMENT '…'`，两种数据库都认。含义、单位、可选取值写清楚，在 Navicat 这类工具里才能直接看懂每个字段。
  - 改已有列的注释没有「只改注释」的语句，要把它的完整定义重写一遍，写法见 `V3__column_comments.sql`（一次补全部）和 `V5__candidate_comments.sql`（只改其中几列）。已经应用到服务器上的脚本（V1–V5）不要再改：Flyway 会校验它们的校验和，改了启动就失败；要调整就新增一版。
  - 服务器上的 MySQL 8.0 已经跑过全部迁移脚本。H2 的 MySQL 兼容模式毕竟不等于真的 MySQL，写了新的公共脚本后，服务器第一次启动时留意 Flyway 的输出。

## 部署

部署目标是 Ubuntu 虚拟机 + Docker（编排、镜像、反向代理的规划见 [infra/README.md](../../infra/README.md)）。Windows 本机不装 Docker，也不需要 WSL2：本地开发用 `local` 环境的 H2 就够了，容器相关的内容都在 `infra/` 下。

后端在服务器上的运行方式和本地一致，只是换成 jar 和环境变量：

1. `mvn -DskipTests package` 得到 `target/backend-0.1.0.jar`。
2. 容器里设 `SPRING_PROFILES_ACTIVE=mysql`，再用环境变量传入 `DB_URL`、`DB_USER`、`DB_PASSWORD`、`AI_INTERNAL_TOKEN`、`AI_BASE_URL`、`WX_APPID`、`WX_SECRET`、`TZ=Asia/Shanghai`，以及 `APP_STORAGE_EQUIPMENT_DIR`（指到挂载的卷上，或者留空不保存照片）。登录鉴权相关的是：`JWT_SECRET`（必填，留空会启动失败）、`APP_REFRESH_TOKEN_STORE=redis`、`REDIS_HOST` / `REDIS_PORT` / `REDIS_PASSWORD`；两个有效期有默认值，要调再设 `APP_ACCESS_TOKEN_TTL_SECONDS`、`APP_REFRESH_TOKEN_TTL_DAYS`。每日 AI 限额默认每个用户每天 200 次，要调再设 `APP_AI_DAILY_LIMIT`（`0` 表示不限）。
3. 密钥通过服务器上的环境变量文件注入，不写进镜像，也不进仓库。

## 常见问题

**`mvn` 报 `invalid target release: 17`，或者 `java -jar` 报 `UnsupportedClassVersionError`。** 用到的是 Java 8。设好 `JAVA_HOME` 再跑 Maven；`java -jar` 要用 JDK 17 的完整路径。

**第一次构建失败，提示解析不了依赖。** 去掉 `-o` 联网跑一次。测试依赖（surefire 的 provider、Mockito 等）要到跑测试时才下载，所以只 `compile` 过的机器第一次 `test` 也需要联网。

**启动报 8080 端口被占用。** 上一次的后端还在跑。找到进程并结束它：

```bat
netstat -ano | findstr :8080
taskkill /PID <PID> /F
```

**别的机器（手机、虚拟机）连不上本机的 `local` 后端。** 这是故意的：`local` 环境开着开发者登录，默认只监听 `127.0.0.1`（`application-local.yml` 的 `server.address`），局域网里访问不到。手机上要用的是部署到服务器的那一套（见 [infra/README.md](../../infra/README.md)）。确实要临时让局域网访问本机后端，启动时加 `--server.address=0.0.0.0`，用完去掉。

**`POST /training/extract` 返回 502。** AI 服务没起来，或者它返回了错误。在后端日志里按请求 ID 找 `AI 服务调用失败：upstreamCode=… message=…`，再到 AI 服务那边用同一个 `X-Request-Id` 查。对外只返回固定的「AI 服务出错了，请稍后重试」。

**`POST /training/extract` 返回 504。** AI 服务超过 180 秒没返回（`app.ai.timeout-seconds`）。模型的思考时间长时偶发，重试即可。`POST /equipment/recognize` 的 502 / 504 同理；这时照片已经留档在 `data/backend/equipment/` 下（文件名是请求 ID），可以拿它去 AI 服务的调试台复现。

**对话发出去后，流里直接是 `error` 事件。** AI 服务没起来、返回了错误，或者中途停住超过 `app.ai.timeout-seconds`。在后端日志里按请求 ID 找 `AI 服务调用失败：upstreamCode=… message=…`，超时是 `AI 服务超时`。这时用户消息已经入库，会话里只有这一条，重发即可。

**抽取、私教对话、器械识别返回 429 `rate_limited`。** 这个用户今天的次数用完了（默认 200 次，`APP_AI_DAILY_LIMIT`），零点重新计数。按请求计，AI 服务出错的那几次也算；本地开发嫌麻烦可以把限额设成 0。不调 AI 服务的接口不受影响，照常是 200。

**对话内容没问题，接口却返回 404 / 400。** 404 是会话不存在（或不是当前用户的）；400 是 `content` 为空或超过 4000 字。这两种错误在流开始之前返回，响应体是普通的 JSON 错误体，不是事件流。

**流式回复不是逐字出现，而是最后一次性出来。** 后端每写一个事件都会 flush，会缓冲的只有中间的反向代理：Nginx 要关掉代理缓冲（响应里的 `X-Accel-Buffering: no` 就是给它看的，前提是代理没把这个头去掉），自己加的代理还要关 `proxy_buffering`。

**`POST /equipment/recognize` 返回 400。** 看响应里的 `details`：`file` 是没传照片、空文件、不是 JPEG / PNG / WebP（按文件头判断，改扩展名没用）或超过 5 MB；`hint` 是描述超过 200 字。这些都不会调到 AI 服务。超过 multipart 上限（6 MB）的大文件也是同样的 400，联调时传过 30 MB 的文件，响应正常。

**启动失败，日志里提示 `app.auth.jwt-secret` 至少需要 32 个字节。** `JWT_SECRET` 没设或者太短。`local` 环境不设时会用配置里一个只适合本地的默认值；`mysql` 环境故意不给默认值，要在 `infra/.env` 里设置 `JWT_SECRET`（至少 32 个字符）。放在启动时就拦住，是因为等到第一次登录才失败的话，看上去是「所有登录都 500」，不好排查。

**启动失败，日志里提示 `app.auth.refresh-token-store` 只能是 memory 或 redis。** `APP_REFRESH_TOKEN_STORE` 的值不对，只认这两个。

**本地没有 Redis，能开发吗？** 能。`APP_REFRESH_TOKEN_STORE` 默认是 `memory`，refreshToken 存在后端进程的内存里，用不着 Redis。代价是后端一重启 refreshToken 就没了：accessToken 在过期前（默认 30 分钟）还能用，过期后刷新失败，小程序会静默重新登录，平时基本察觉不到。服务器上 compose 把它设成 `redis`。

**登录后重启了后端，过了一会儿要重新登录。** 就是上一条：本地用内存实现，重启即清空（`InMemorySessionStore`）。服务器上用 Redis，重启后端不影响。

**登录、刷新、登出返回 500，日志里有 `RedisConnectionFailureException`。** 后端配了 `APP_REFRESH_TOKEN_STORE=redis` 但连不上：Redis 没起来，或者 `REDIS_HOST` / `REDIS_PORT` / `REDIS_PASSWORD` 不对。Redis 出错时这些接口就是 500，不会悄悄当成「refreshToken 无效」——那会让一次 Redis 抖动变成所有人被登出。每日 AI 限额的计数也存在同一个 Redis 里，所以抽取、私教对话、器械识别这时同样返回 500，而不是不计数就放行。

**登出之后 accessToken 还能用。** 有意的：accessToken 是 JWT、后端不存，登出只作废 refreshToken，它最长再活 `APP_ACCESS_TOKEN_TTL_SECONDS` 秒。

**调接口拿到的数据外面多了一层 `code` / `message` / `data`。** 统一响应外壳，接口数据在 `data` 里，见上面「统一响应外壳」。

## 已知限制

- accessToken 登出之后到过期之前仍然有效（最长 `APP_ACCESS_TOKEN_TTL_SECONDS` 秒）。它是 JWT、后端不存，这是「每个请求不用查存储」换来的；以后要支持立刻踢下线（改密码、封号），得再加一个短有效期的黑名单。
- Redis 里存的是 refreshToken（`aifit:auth:refresh:*`）和每日 AI 限额的计数（`aifit:quota:*`），两者共用 `APP_REFRESH_TOKEN_STORE` 这一个选择。用内存实现时（本地、测试）后端一重启所有人都要重新登录，当天的限额也从零开始数，而且只适用于单个实例；服务器上用 Redis 实现，没有这些问题。
- Redis 连不上时登录、刷新、登出都返回 500，不会降级到内存实现。调用 AI 服务的三个接口同理：限额的计数写不进 Redis，就不放行。
- 每日 AI 限额按请求计，不按 token：一次器械识别在 AI 服务那边是识别、个性化两步，和一次抽取算同样的次数。它防的是单个用户无限制地调用，不是精确的用量控制；按 token 的账在 `ai_call_log`。
- `caution`、动作匹配这类抽取质量取决于 AI 服务和它的动作库，这里不重复校验，按确认卡片原样入库；候选里的 `muscles` / `caution` 也一样（只拦了候选 `caution` 超过 500 字）。对话也一样：滚动摘要、安全标记、免责声明都由 AI 服务给出，原样入库。
- 流式回复是在请求线程上同步写的，一个进行中的回复占一个 Tomcat 线程（默认 200 个）。并发上来之后要改成异步写（`SseEmitter` 加独立线程池）。
- 对话的滚动摘要和历史消息每轮都回传给 AI 服务，一次请求最多带最近 20 条历史；更早的内容只在摘要里。
- 候选动作带 ID 之前入库的训练记录，`candidates` 存的是字符串数组，现在读出来是空数组（`match.status` 仍是 `ambiguous`）。只影响本地开发库里的旧数据，重新抽取一次就好。
- 候选带 `muscles` / `caution` 是 2026-12-06 之后的事。之前入库的训练记录，`match.candidates` 的每一项只有 `id`、`name`，读出来 `muscles` 是 `[]`、`caution` 是 null，不报错；那时即使是选中候选入库的动作，本体的 `muscles` 也还是 `[]`（按当时的约定），统计各部位训练量时会漏掉它们。
- 器械识别响应里的 `guide.variations` 是 app-api.md 的示例里没列的字段：契约里有，小程序有值才展示，所以原样透传了。文档补上它，或者不想要就把 `EquipmentGuideDto.variations` 去掉。
- 器械识别留档的照片只增不减，需要定期清理 `data/backend/equipment/`。
