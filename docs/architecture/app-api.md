# 业务后端接口约定（小程序 ↔ 业务后端）

小程序只和业务后端（Spring Boot，`services/backend`）通信；业务后端再通过内网调用 AI 服务。本文是两边的接口约定，字段名以这里为准。

## 通用约定

- 根路径：`/api/v1`。本地开发地址 `http://127.0.0.1:8080`。
- 请求和响应都是 JSON，字段名用小驼峰（`durationMin`）。日期 `YYYY-MM-DD`，时间戳是带时区的 ISO 8601，偏移量是服务器所在的时区（`2026-12-05T14:04:00.123456+08:00`）。
- 登录后每个请求带请求头 `Authorization: Bearer <accessToken>`（见「登录」）。
- 每个响应带请求头 `X-Request-Id`；客户端可以在请求里带同一个头，没带则后端生成。业务后端调用 AI 服务时用同一个 ID，两边日志能对上。
- 成功和失败用的是同一个外壳，四个字段一定有：`code`、`message`、`data`、`requestId`；`details` 只有 `validation_error` 带。成功时 HTTP 状态码是 2xx、`code` 固定是 `ok`，接口自己的数据放在 `data` 里：

```json
// 成功
{ "code": "ok", "message": "ok", "data": { "id": 1, "displayName": "小明" }, "requestId": "…" }
// 失败：HTTP 状态码 ≥ 400，data 为 null
{ "code": "validation_error", "message": "请选择训练日期", "data": null, "requestId": "…", "details": [ { "field": "date", "message": "请选择训练日期" } ] }
```

下文各接口写的「响应」都是外壳里的 `data`，不再重复外壳。

**每日限额**：调用 AI 的三个接口——训练记录抽取、给私教发消息、器械识别——每个用户每天有次数上限，默认 200 次，可用 `APP_AI_DAILY_LIMIT` 调整（0 表示不限）。每次请求算一次，不论 AI 服务最后成功与否；超过后返回 429 `rate_limited`，`message` 可以直接给用户看。每天零点（服务器时区）重新计数。不调用 AI 的接口（查记录、改档案等）不受影响。

| HTTP | code | 含义 |
|---|---|---|
| 400 | `validation_error` | 参数不合法，`details` 逐项说明（只有这个 code 带 `details`） |
| 401 | `unauthorized` | 没带 accessToken，或者它的签名不对、已过期 |
| 401 | `invalid_refresh_token` | 刷新令牌已过期、已被用过或已登出（只出现在 `POST /auth/refresh`；请求体里没带是 400） |
| 401 | `wx_login_failed` | 微信登录失败（code 无效或过期） |
| 403 | `dev_login_disabled` | 当前环境不允许开发者登录 |
| 404 | `not_found` | 资源不存在，**或不属于当前用户**（不泄露别人的数据是否存在） |
| 405 | `method_not_allowed` | 路径存在，但请求方法不对 |
| 429 | `rate_limited` | 这个用户今天调用 AI 的次数已到上限（见下面的「每日限额」） |
| 502 | `ai_service_error` | AI 服务返回错误或返回的内容不合格 |
| 504 | `ai_service_timeout` | AI 服务超时 |
| 500 | `internal_error` | 其他错误 |

三个例外，不带外壳：

- 请求头 `Accept` 不接受该接口返回的类型时是 406，没有响应体（这种请求连 JSON 错误体都发不出去）。
- 没有内容可返回的接口（`POST /auth/logout` 和两个 `DELETE`）是 204，没有响应体。
- 流式对话 `POST /coach/conversations/{id}/messages` 的响应体是 SSE 事件流，格式见「私教对话」；流开始之前出的错仍然是上面的失败外壳。

`GET /healthz` 不需要登录，也不带外壳，返回 `{ "status": "ok" }`。

## 登录

登录成功拿到一对令牌（双 token 机制）：

| 令牌 | 是什么 | 有效期 | 后端存不存 |
|---|---|---|---|
| `accessToken` | JWT（HS256）。每个请求放在 `Authorization: Bearer` 里 | 30 分钟 | 不存。每个请求只校验签名和过期时间 |
| `refreshToken` | 不可猜测的随机串。只用来换新的一对令牌 | 30 天，每次刷新都重新计时 | 存在 Redis 里（`refreshToken` → 用户 ID）。本地开发和测试没有 Redis，存在内存里 |

客户端拿到 401 `unauthorized` 时，用 `refreshToken` 调 `POST /auth/refresh` 换新的一对令牌，再重试一次；刷新也失败（401 `invalid_refresh_token`）就重新走一遍登录——小程序端的 `wx.login` 是静默的，用户无感。同一个 `refreshToken` 只能换一次，所以并发的刷新要合成一次，只发一个 `/auth/refresh`。

两个有效期都能配：`APP_ACCESS_TOKEN_TTL_SECONDS`、`APP_REFRESH_TOKEN_TTL_DAYS`。JWT 的签名密钥是 `JWT_SECRET`（服务器上在 `infra/.env` 里，至少 32 个字符；本地开发不设时用一个只适合本地的默认值）。

### `POST /auth/wx-login`

小程序先 `wx.login` 拿到 code，再调这里。

```json
// 请求
{ "code": "0a3XXXXXXXXXXXXXXXXXXXXXXXXXXXX" }
// 响应 200（data）
{
  "accessToken": "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiIxIiwiaWF0IjoxNzM1Njg5NjAwfQ.…",
  "refreshToken": "不能猜测的随机串",
  "expiresIn": 1800,
  "user": { "id": 1, "displayName": "微信用户", "nickname": null }
}
```

`expiresIn` 是 `accessToken` 的有效期（秒）。每次登录都发一对新的令牌，这个账号已有的 `refreshToken` 不受影响：同一个账号可以同时登录多台设备，互不干扰。

### `POST /auth/dev-login`

开发者登录，跳过微信。只在本地环境开启（`app.dev-login-enabled=true`），其他环境返回 403 `dev_login_disabled`。

```json
// 请求
{ "displayName": "小明" }
// 响应：同 wx-login
```

同名用户多次登录返回同一个账号。没有填 `displayName` 时用「开发者」。

### `POST /auth/refresh`

用 `refreshToken` 换新的一对令牌。不需要 `Authorization` 头。

```json
// 请求
{ "refreshToken": "…" }
// 响应 200（data）：同登录接口
```

每次刷新都会作废传进来的 `refreshToken`，所以同一个只能换一次。带了但无效（已过期、已经被用过，或者已经登出）是 401 `invalid_refresh_token`；请求体里没带是 400 `validation_error`。

### `POST /auth/logout`

```json
// 请求
{ "refreshToken": "…" }
// 响应 204
```

不需要 `Authorization` 头。这个 `refreshToken` 被作废；不论它原来是否有效都返回 204（请求体里没带是 400）。`accessToken` 是 JWT、后端不存，所以它在过期之前（最长 30 分钟）仍然可用——这是有意取舍，换来的是每个请求都不用查库。

## 我

### `GET /me`

```json
{
  "id": 1,
  "displayName": "小明",
  "nickname": "小明",
  "sex": "male",
  "birthDate": "1998-05-20",
  "goal": "增肌",
  "experienceLevel": "中级",
  "trainingDaysPerWeek": 4,
  "sessionLengthMin": 75,
  "availableEquipment": ["商业健身房：杠铃、哑铃、固定器械"],
  "preferences": ["不想在练腿日做有氧"],
  "injuries": [ { "area": "右肩", "description": "肩峰撞击", "status": "history", "medicalAdvice": "避免大幅外展" } ],
  "bodyMetrics": { "heightCm": 175.0, "weightKg": 68.50, "bodyFatPct": 16.2, "measuredOn": "2026-12-01" },
  "createdAt": "2026-12-04T14:30:00+08:00"
}
```

- `sex`：`male` / `female` / `other` / null。
- `goal`：增肌 / 减脂 / 力量 / 体能 / 体态改善 之一（字符串）。
- `experienceLevel`：新手 / 初级 / 中级 / 高级 之一。
- `bodyMetrics` 里的数字按数据库存的精度输出（身高一位小数、体重两位、体脂率一位），所以会是 `175.0`、`68.50` 这样的值。
- 伤病 `status`：`active`（当前存在）/ `history`（既往）。
- `bodyMetrics` 是最近一次身体指标，没有填过时为 null。
- 这些字段全部可以为 null 或空数组。

### `PUT /me/profile`

请求体是 `GET /me` 里的这些字段的任意子集，没出现的字段不变，显式传 null 表示清空：`nickname`、`sex`、`birthDate`、`goal`、`experienceLevel`、`trainingDaysPerWeek`、`sessionLengthMin`、`availableEquipment`、`preferences`。响应是更新后的 `GET /me`。

### `PUT /me/injuries`

整体替换伤病列表。响应是更新后的 `GET /me`。

```json
{ "injuries": [ { "area": "右肩", "description": "肩峰撞击", "status": "history", "medicalAdvice": "避免大幅外展" } ] }
```

### `PUT /me/body-metrics`

按测量日期记录身体指标。`measuredOn` 缺省为当天，不能晚于今天（400）。同一天只保留一条：再记一次视为更正，整条换成这次的值。`GET /me` 里的 `bodyMetrics` 是测量日期最新的一条，所以补录一条更早的记录后它不变——前端据此提示用户「档案显示的仍是最近一次」。响应是更新后的 `GET /me`。

```json
{ "heightCm": 175, "weightKg": 68.5, "bodyFatPct": 16.2, "measuredOn": "2026-12-01" }
```

## 训练记录

流程：`extract` 得到「确认卡片」→ 用户修改 → `sessions` 入库。确认卡片和入库后的数据结构相同，区别只是入库后多了 `id` 和时间戳。

### 训练记录的结构

```json
{
  "date": "2026-12-03",
  "dateText": "昨天",
  "name": "练胸",
  "durationMin": 70,
  "sessionRpe": 7,
  "bodyParts": ["胸"],
  "location": "健身房",
  "note": "状态不错",
  "exercises": [
    {
      "rawName": "卧推",
      "exerciseId": "barbell_bench_press",
      "name": "杠铃卧推",
      "match": { "id": "barbell_bench_press", "name": "杠铃卧推", "status": "alias", "score": 0.95, "candidates": [] },
      "muscles": ["胸", "肱三头肌", "三角肌前束"],
      "caution": "你的档案提到「肩峰撞击」，杠铃卧推对肩、腕有一定负荷，注意动作幅度；如有不适可换成哑铃卧推、坐姿推胸器。",
      "note": null,
      "sets": [
        { "weightKg": 60, "unitConverted": false, "reps": 5, "rpe": null, "setType": "normal", "durationSec": null, "distanceM": null, "note": null }
      ]
    }
  ],
  "feedback": {
    "soreness": [ { "area": "右肩", "severity": 2, "note": "练完有点酸" } ],
    "energy": 3,
    "sleepHours": 7,
    "sleepQuality": 3,
    "notes": null
  }
}
```

- `date`：训练日期，入库时必填；抽取时原话没提日期、或模型自己补的日期不被采用，就是 null，前端让用户选。
- `dateText`：用户原话里的日期说法，仅用于展示。
- `match.status`：`exact` / `alias` / `fuzzy` / `ambiguous` / `unknown`。`ambiguous` 时 `candidates` 给出候选，`exerciseId` 为 null，前端让用户选；`unknown` 表示动作库里没有，`name` 等于 `rawName`，照样可以入库。比如「划船」是 `ambiguous`，候选有坐姿绳索划船、杠铃划船、哑铃划船等。
- `candidates` 的每一项：`id`、`name`，以及**选了它之后该入库的** `muscles` 和 `caution`。用户选中某个候选后，前端把 `exerciseId` 设成它的 `id`、`name` 设成它的 `name`，`muscles` 和 `caution` 设成它带的值，入库时业务后端照此记录。`match` 里的 `status`、`score`、`candidates` 不用改（没有「用户已确认」这个状态），所以入库后仍能看到当时的候选列表。
- `setType`：`normal` / `warmup` / `bodyweight` / `dropset` / `failure` / `timed` / `distance`。
- `bodyParts`：原话里提到的训练部位（如「练背」的「背」），模型照抄，没提到就是 `[]`，不按动作推断。所以只说了动作、没说练哪的记录，在列表里显示「未标注部位」。
- `caution`：结合用户档案（伤病记录和近 14 天的酸痛记录）给出的提醒，没有命中就是 null。
- `feedback`：酸痛部位、精力（1–5）、睡眠时长与质量（1–5）、备注，都可能为 null。
- 重量、次数等每一项都可能为 null（例如自重、计时动作）。`unitConverted` 为 true 表示这一组原本是磅，已经换算成公斤。

### `POST /training/extract`

把一句自然语言变成确认卡片。

```json
// 请求
{ "text": "昨天练胸，卧推 60kg 5x5", "date": "2026-12-04" }
// 响应 200：训练记录的结构，外加下面几个字段
{
  "…": "训练记录的结构",
  "requestId": "和响应头 X-Request-Id 相同",
  "warnings": ["“壶铃风车”未收录，已按原话记录"],
  "unresolved": ["“飞鸟”可能是：哑铃飞鸟、绳索飞鸟，请选择"],
  "safetyFlags": [],
  "advisories": []
}
```

- `text`：必填，1–4000 字。
- `date`：可选，手机上的今天，用来解析「昨天」「周三」这类说法，默认取服务器当天。
- `warnings`：代码给出的提示（磅已换算、动作未收录、日期没解析出来）。`unresolved`：需要用户确认的事项，前端要逐条展示。`safetyFlags` / `advisories`：安全标记和就医提醒，`advisories` 非空时必须醒目展示。
- 这一步**不入库**，也不写训练数据。

### `POST /training/sessions`

把用户确认（可能修改过）的记录入库。请求体是训练记录的结构（去掉 `requestId`、`warnings` 等抽取信息，带了也忽略）。响应 200 是同一个结构加上 `id`、`createdAt`、`updatedAt`。

校验规则：

- `date` 必填：请选择训练日期。
- `dateText` 最长 30 字，`name`（训练名称）和 `location` 最长 100 字。
- `exercises` 至少一项：至少要有一个动作。
- 每个动作 `rawName` 必填，最长 100 字；`name` 最长 100 字，`exerciseId` 最长 64 字；`sets` 可以为空。
- 每组：`weightKg` 0–9999.99，`reps` ≥ 0，`rpe` 1–10，`durationSec` ≥ 0，`distanceM` ≥ 0。
- `sessionRpe` 1–10，`durationMin` ≥ 0。

长度和上限都对应数据库列的定义。小数位不校验：重量保留两位、RPE 和睡眠时长保留一位，多余的位数入库时四舍五入（前端会在提交前拦住）。万一有输入绕过了校验、被数据库拒绝，同样返回 400 `validation_error`（不带 `details`），不会是 500。

### `GET /training/sessions?from=2026-11-04&to=2026-12-04`

按日期区间列出训练，新的在前。`from` 默认 30 天前，`to` 默认今天；区间最长 366 天，最多返回 200 条。

```json
{
  "items": [
    { "id": 12, "date": "2026-12-03", "name": "练胸", "durationMin": 70, "sessionRpe": 7, "bodyParts": ["胸"], "exerciseCount": 2, "setCount": 8 }
  ]
}
```

### `GET /training/sessions/{id}`

单次训练的完整内容（训练记录的结构 + `id`、`createdAt`、`updatedAt`）。不是自己的记录返回 404。

### `DELETE /training/sessions/{id}`

删除一次训练，响应 204。不是自己的返回 404。

## 私教对话

AI 服务不保存对话，历史记录由业务后端保存：每次请求时，业务后端把用户档案快照、滚动摘要和最近若干条消息一起发给 AI 服务。

### `GET /coach/conversations`

当前用户的会话列表，最近用过的在前。

```json
{ "items": [ { "id": 3, "title": "练胸日怎么安排", "updatedAt": "2026-12-04T10:00:00+08:00", "messageCount": 12 } ] }
```

`title` 取第一条用户消息的前 20 个字，会话里还没有消息时为 null。

### `POST /coach/conversations`

新建一个空会话。响应 201：`{ "id": 4, "title": null, "updatedAt": null, "messageCount": 0 }`。

### `DELETE /coach/conversations/{id}`

删除整个会话，响应 204。不是自己的返回 404。

### `GET /coach/conversations/{id}/messages`

按时间正序返回这个会话的全部消息。

```json
{
  "items": [
    { "id": 88, "role": "user", "content": "卧推的时候肩膀有点疼，是怎么回事？", "createdAt": "2026-12-04T10:00:00+08:00", "safetyFlags": [], "disclaimer": null },
    { "id": 89, "role": "assistant", "content": "……", "createdAt": "2026-12-04T10:00:05+08:00", "safetyFlags": ["pain_or_injury_mentioned"], "disclaimer": "以上为一般性健身建议，不构成医疗诊断。如疼痛持续或加重，请及时就医。" }
  ]
}
```

`role` 是 `user` 或 `assistant`。助手消息的 `safetyFlags` 和 `disclaimer` 是那一次回复的标记；用户消息的这两项分别是 `[]` 和 null。`safetyFlags` 由 AI 服务按关键词判定，看的是**用户这一句和助手回复合起来**的文本，所以只有用户提到疼痛时，助手那条也会带上 `pain_or_injury_mentioned`；`disclaimer` 是命中任一标记时附上的固定文案。

### `POST /coach/conversations/{id}/messages`

发一句话，流式接收回复。请求体 `{ "content": "…" }`（1–4000 字）。响应是 `text/event-stream`，每个事件一行 `data: <json>`：

```json
{"type": "start", "requestId": "…", "advisories": ["…"]}
{"type": "delta", "text": "…"}
{"type": "meta", "requestId": "…", "userMessage": { "id": 88, "role": "user", "content": "…", "createdAt": "…", "safetyFlags": [], "disclaimer": null }, "assistantMessage": { "id": 89, "role": "assistant", "content": "…", "createdAt": "…", "safetyFlags": ["…"], "disclaimer": null }, "conversation": { "id": 3, "title": "…", "updatedAt": "…", "messageCount": 14 }, "summaryUpdated": false, "newPainAreas": ["右肩"]}
{"type": "error", "code": "ai_service_error", "message": "AI 服务暂时不可用，请稍后再试"}
```

- 事件顺序：`start` → 若干 `delta` → `meta`；出错时以 `error` 结束。
- `start` 里的 `advisories` 是就医提醒，非空时必须醒目展示。
- `meta` 表示这一轮结束：用户消息和助手消息都已入库，`conversation` 是更新后的会话信息。`newPainAreas` 非空时提示用户去档案里补充伤病。`summaryUpdated` 表示业务后端更新了滚动摘要，前端可以忽略。
- 用户消息在请求一开始就入库。回复失败时会话里只有这条用户消息、没有助手消息，前端把它显示成「没收到回复」，并允许重发。
- `error` 的 `code`：`ai_service_error`（AI 服务出错）、`ai_service_timeout`（超时）、`internal_error`。`message` 是可以直接给用户看的中文。
- 输出开始之前的错误（会话不存在、参数不合法）按普通 HTTP 错误返回（404、400），不进入流。
- 请求要带 `Authorization` 请求头，所以不能用浏览器自带的 EventSource，要用能自定义请求头的流式请求。

## 器械识别

### `POST /equipment/recognize`

请求是 `multipart/form-data`：

| 字段 | 说明 |
|---|---|
| `file` | 照片，JPEG / PNG / WebP，不超过 5 MB。前端上传前先压缩（长边不超过 1600 像素） |
| `hint` | 可选，用户的一句描述，如“坐姿划船的那个机器” |

响应 200：

```json
{
  "requestId": "…",
  "identification": { "name": "坐姿划船机", "category": "固定器械", "confidence": 0.92, "visibleParts": ["座垫", "把手", "配重片"], "candidates": [ { "name": "高位下拉", "confidence": 0.08 } ], "description": "……" },
  "equipmentId": "seated_row",
  "canonicalName": "坐姿划船机",
  "source": "knowledge_base",
  "match": { "id": "seated_row", "name": "坐姿划船机", "status": "exact", "score": 1.0, "candidates": [] },
  "category": "固定器械",
  "targetMuscles": ["背", "肱二头肌"],
  "guide": {
    "setup": ["……"],
    "steps": ["……"],
    "breathing": "……",
    "commonErrors": [ { "error": "……", "fix": "……", "shortTermRisk": "……", "longTermRisk": "……" } ],
    "alternatives": [ { "name": "……", "reason": "……" } ]
  },
  "personalization": { "suitable": true, "personalNotes": ["……"], "modifications": ["……"], "cautions": ["……"] },
  "warnings": [],
  "safetyFlags": [],
  "advisories": []
}
```

- `source` 有三种。`knowledge_base`：器械库里有这件器械，`guide` 有值。`model_only`：模型认出了，但器械库里没收录，`guide` 为 null，`warnings` 里会说明未经知识库核对。`unknown`：没认出（拍的不是器械，或者看不清），`equipmentId`、`guide`、`personalization` 都是 null，`canonicalName` 是模型给的名字（通常是「无法识别」），前端提示换个角度再拍。
- `guide.commonErrors` 说明错误动作、纠正方法以及短期和长期风险；`guide.alternatives` 是目的相近的替代器械。
- `personalization` 结合用户档案给出：`suitable` 为 false 或 `cautions` 非空时要醒目展示。
- `advisories` 非空时必须醒目展示。
- 上传失败、格式不支持、超过大小限制返回 400 `validation_error`；AI 服务出错返回 502 `ai_service_error`，超时返回 504 `ai_service_timeout`。
