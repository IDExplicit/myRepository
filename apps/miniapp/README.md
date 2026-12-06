# 前端（apps/miniapp）

uni-app 工程（Vue 3 + TypeScript + Vite）。同一套代码编译出两个产物：

- **微信小程序**：日常入口。
- **H5 网页**：直接在浏览器里打开，用来调试和回归。

接口按 [app-api.md](../../docs/architecture/app-api.md) 的约定调用业务后端。`package.json` 里只保留了这两个平台的依赖和脚本（模板自带的支付宝、百度、quickapp 等都已删掉）；以后要加别的平台，把对应的 `@dcloudio/uni-mp-*` 包和脚本加回来即可。

## 本地开发

需要 Node 22 和 npm 10。

```bat
cd apps\miniapp
npm install                      :: 首次
npm run dev:h5                   :: H5 开发服务器，终端会打印访问地址
npm run build:h5                 :: 产物在 dist/build/h5
npm run build:mp-weixin          :: 产物在 dist/build/mp-weixin
npm run type-check               :: vue-tsc --noEmit
```

后端地址在 `src/config.ts` 里，默认值按平台区分：

- **微信小程序**连局域网里的服务器：`http://192.168.0.100/api/v1`（Windows 主机在局域网里的 IP，经 VMware 的端口转发转到虚拟机）。小程序跑在手机上，`127.0.0.1` 指向手机自己，不能用。主机 IP 变了就改这里再重新构建。
- **H5** 连本机后端：`http://127.0.0.1:8080/api/v1`。

接口地址是构建时写进包里的，所以直接 `npm run build:mp-weixin` 出来的包就能在手机上用。要让小程序临时连别的后端，用环境变量覆盖：`VITE_API_BASE_URL`，写在 `.env.local` 里（不进仓库），或者构建时直接带在命令前面。部署时同样用这个环境变量：

- 服务器上的 H5 用相对地址 `/api/v1`（和接口同源，由 nginx 转发），`infra/docker/web.Dockerfile` 里已经写好。
- 部署步骤见 [infra/README.md](../../infra/README.md)。

在 Git Bash 里直接用 `VITE_API_BASE_URL=/api/v1 npm run build:h5` 这种写法要加 `MSYS_NO_PATHCONV=1`，否则 `/api/v1` 会被 Git Bash 转成一个 Windows 路径。

界面有三套可以随时切换的视觉风格（晨光 / 夜训 / 蓝图），在「我的档案 → 外观」里换。设计原型、样式表的组织方式、怎么调颜色和加风格，见 [设计说明](../../design/README.md)。

## 微信小程序

1. 执行 `npm run build:mp-weixin`（开发时用 `npm run dev:mp-weixin`，会监听改动并重新编译）。
2. 打开微信开发者工具，导入目录 `apps/miniapp/dist/build/mp-weixin`（`dev` 模式的产物在 `dist/dev/mp-weixin`）。
3. 产物里的 `project.config.json` 已经带了 `urlCheck: false`。如果是重新导入或者想手动确认，位置在「详情 → 本地设置 → 不校验合法域名…」：小程序连的是 http 地址，校验开着就发不出请求。手机上预览、体验版同理，要打开调试模式。
4. AppID 在 `src/manifest.json` 的 `mp-weixin.appid`，已经填好。换别的小程序时改这里，重新构建。微信登录用的 AppSecret 不在前端，放在服务器的 `infra/.env` 里（`WX_SECRET`）。

## 调试：怎么看接口

- **开发者工具的模拟器**：调试器里的「Network」面板列出每个请求的地址、状态码、耗时、请求头和响应体，用法和浏览器的网络面板一样。对话是流式接口，回复结束前它一直显示进行中。
- **手机真机**：开发版、体验版打开调试模式后，小程序右下角有 vConsole。它的 Log 面板里每个接口都有一行以 `[API]` 开头的日志：方法、路径、状态码、耗时、请求 ID，失败时带错误码和提示。在下面的过滤框里输入 `API` 就只剩这些。请求头（里面有 accessToken）和请求体不打，正式版里也不打（`utils/request.ts` 的 `logApi`）。
- **登录态出问题时**：找 `[API] POST /auth/refresh` 那一行。accessToken 过期后，请求会先 401，接着是这一行刷新，然后才是重试成功的接口（401 之后重试成功的请求不打失败日志，所以看不到那行 401）。它是 401 `invalid_refresh_token` 说明刷新令牌过期或已经用过，之后会回落到静默登录（紧跟着一行 `POST /auth/wx-login` 或 `POST /auth/dev-login`）。
- **要看完整的请求和响应**：用开发者工具的「真机调试」。手机上操作，开发者工具的 Network 面板同步显示手机发出的请求。
- **服务器这边**：`[API]` 日志里的请求 ID（`rid=`）和后端日志、AI 服务日志里的是同一个，拿它在服务器上查：

```bash
docker logs --since 30m ai-fit-coach-web-1 2>&1 | grep "/api/"        # nginx：每个请求的方法、路径、状态码
docker logs --since 30m ai-fit-coach-backend-1 2>&1 | grep "<请求 ID>"  # 业务后端
docker logs --since 30m ai-fit-coach-ai-1 2>&1 | grep "<请求 ID>"       # AI 服务（抽取、对话、器械识别）
```

## 目录

```
src/
├─ api/            接口类型（types.ts）和接口函数，按 app-api.md 编写
│  └─ equipment.ts 拍照识别器械：multipart 上传走不了 request()，自己带登录态、解外壳
├─ config.ts       后端地址、请求超时、本地存储的 key
├─ utils/
│  ├─ request.ts   uni.request 封装：带 accessToken 和 X-Request-Id，解响应外壳，统一抛 ApiError，401 时刷新登录态后重试
│  ├─ auth.ts      登录态：一对令牌的保存与刷新，小程序端微信登录，H5 端开发者登录
│  ├─ sse.ts       对话的流式传输，按平台分开实现，对上层是同一个 streamChat()
│  ├─ sseParser.ts SSE 事件解析（把数据块拼成完整的事件）
│  ├─ markdown.ts  把回复里的 Markdown 转成 rich-text 能渲染的 HTML
│  ├─ image.ts     选图、拍照、压缩
│  ├─ trainingDraft.ts  确认卡片的纯逻辑：识别结果 → 可编辑表单 → 入库 payload → 校验
│  └─ trainingStats.ts  训练统计：本周概览、连续训练的周数、热力图、按月分组
├─ stores/         Pinia：用户（user）、待确认的训练记录（draft）、对话（coach）
├─ components/     通用组件（easycom，按文件夹名直接用）
│  ├─ Scale/              量表（1–5、1–10），精力、睡眠质量、RPE 都用它
│  ├─ SessionItem/        训练记录条目，首页和记录列表共用
│  ├─ EmptyState/         空状态、加载失败
│  └─ ProcessingOverlay/  等 AI 处理时的遮罩
├─ styles/         样式表，和设计原型（design/prototypes）共用同一份
│  ├─ tokens.css          设计令牌：三套风格各一块，加上共用的字号、间距
│  ├─ base.css            页面根、排版、按钮、输入框
│  ├─ components.css      卡片、标签、提示条、量表、统计格……
│  ├─ pages.css           各页面自己的布局
│  └─ icons.css           图标（由 design/tools/icons.mjs 生成，不要手改）
├─ theme/          视觉风格
│  ├─ themes.ts           风格清单，导航栏和 tabBar 的配色也在这里
│  ├─ tabIcons.ts         tabBar 图标，每套风格一组
│  └─ useTheme.ts         读取、切换风格，并把原生导航栏和 tabBar 刷成当前风格
└─ pages/
   ├─ login/          登录
   ├─ home/           首页（tab）
   ├─ log-input/      自然语言输入
   ├─ confirm/        确认卡片，修改后才入库
   ├─ history/        训练记录列表（tab）
   ├─ detail/         训练详情
   ├─ coach/          私教对话（流式显示）
   ├─ coach-history/  会话历史：切换、新建、删除
   ├─ equipment/      拍照识别器械
   └─ profile/        我的档案（tab）
```

## 几个约定

- 所有 `/api/v1` 接口的响应都包在同一个外壳里：`{ code, message, data, requestId, details? }`。成功时 HTTP 2xx、`code` 是 `ok`，接口自己的数据在 `data` 里；失败时 HTTP 状态码 ≥ 400、`data` 是 null。`utils/request.ts` 的 `request()` 已经把外壳解掉了，接口函数和页面拿到的直接是 `data`（204 是 null），失败一律抛 `ApiError`。不带外壳的只有三种：204 没有响应体、流式对话的 SSE 事件流、`GET /healthz`。
- 登录后拿到一对令牌，都存在本地存储里（`af_token`、`af_refresh_token`）。`accessToken` 是 JWT，放在每个请求的 `Authorization: Bearer` 里，默认 30 分钟过期；`refreshToken` 只用来调 `POST /auth/refresh` 换新的一对令牌，默认 30 天有效，每次刷新重新计时。同一个 `refreshToken` 只能换一次：后端每次刷新都会作废传进来的那个。`POST /auth/logout` 带 `refreshToken`、不需要 `Authorization`，响应 204。
- 登录方式按平台区分：微信小程序端用 `uni.login` 取 code 调 `/auth/wx-login`；H5 端调 `/auth/dev-login`（后端只在本地环境开启）。
- 接口返回 401 `unauthorized`（accessToken 过期）时的处理在 `utils/auth.ts` 的 `ensureLogin(true)` 里。`request()`、`utils/sse.ts`、`api/equipment.ts` 收到 401 都走这里，之后各自重试一次：
  1. 用 `refreshToken` 调 `POST /auth/refresh`，成功就保存新的一对令牌；
  2. 刷新失败（401 `invalid_refresh_token`、网络不通都算）就清掉本地令牌，回落到静默登录：小程序端 `uni.login`；H5 端用之前记过的昵称做开发者登录（昵称存在 `af_auth_hint` 里，清令牌时不清它）；
  3. 登录也失败才跳登录页。

  同时有多个请求 401 时只走一轮（`auth.ts` 里用模块级的 Promise 去重），否则同一个 `refreshToken` 会被用第二次。
- 从老版本（单 token）升级：本地只有旧的 `af_token`、没有 `refreshToken`，第一次请求会 401，没有可刷新的就直接走静默登录，存下新的一对令牌，用户无感。每个请求最多重试一次，不会循环。
- `utils/request.ts` 不 import `utils/auth.ts`，而是由 `auth.ts` 加载时把登录函数注册进去，避免两个文件循环引用。
- 对话是 SSE 流式接口，请求要带 `Authorization` 头，所以不能用 EventSource：H5 用 `fetch` 逐块读；微信小程序用 `wx.request` 的 `enableChunked`，并把按字节到达的数据块正确拼成文字（一个中文字可能被拆在两块里）。离开对话页不中断回复，状态存在 store 里。
- 模型回复是 Markdown，对话页用 `rich-text` 渲染（只处理段落、标题、列表、加粗、行内代码）。
- 动作有多个候选时必须让用户处理：选一个候选、点「都不是」、或者改名，然后才能入库。选中候选后 `exerciseId`、`name` 取该候选的，原话保留在 `rawName`；候选还带着「选了它之后该入库的」`muscles` 和 `caution`（AI 服务按动作库和用户档案算好的），也一并取用，卡片上的部位标签和伤病提醒选完就显示。改选另一个候选会跟着换，点「都不是」或改名之后是空的。旧后端返回的候选没有这两项，按空的（`[]` / `null`）处理。
- 器械照片上传前压缩到长边 1600 像素以内，再以 multipart 上传。
- 界面没有引入 UI 组件库，样式是自己写的。三套风格共用同一套页面结构，只靠设计令牌（`tokens.css` 里的 CSS 变量）切换，所以页面只写一遍。几条写样式时要守的：
  - 每个页面的最外层是 `<view :class="themeClass">`，它来自 `useTheme()`（同时会在页面 `onShow` 时刷新原生导航栏和 tabBar）。令牌从这个节点继承下去，颜色一律写 `var(--xxx)`，不写死色值。
  - 单位用 px（按 375 宽设计），不用 rpx。这份样式表要原样给设计原型用。
  - 选择器只用类名。`p`、`span`、`b` 这类标签选择器在小程序端不生效，构建时会报警告。
  - 自己写的组件要声明 `styleIsolation: 'apply-shared'`（全局样式才能作用到组件内部）和 `virtualHost: true`（组件根节点直接参与父级布局）。
  - 导航栏和 tabBar 是原生组件，CSS 管不到，配色写在 `theme/themes.ts` 里，要和 `tokens.css` 保持一致。

### 小程序端的几条约束

同一套代码在 H5 和小程序上大部分表现一致，下面这些是小程序端特有的，写界面时要留意：

- 页面级的配置（下拉刷新露出的底色、加载点的颜色）不跟着风格走，要用 `<page-meta>` 设，而且它必须是页面的第一个节点（训练记录页是一个例子，用 `#ifdef MP-WEIXIN` 包住）。
- 带成功 / 失败 / 加载图标的 `showToast` 最多显示 7 个字，更长的文案用 `icon: 'none'`（项目里的 `toast()` 就是）。
- `<text>` 里只嵌套 `<text>`，要放图标就用 `<view>`。
- 输入框里打出来的字不继承数字字体（基础库把 `input` 的 `font-family` 写死了），`textarea` 的行距也比 H5 紧。纯观感差异，没有干净的修法。
- 冷启动时 tabBar 先显示 `pages.json` 里配置的晨光图标，第一个页面 `onShow` 之后才换成当前风格。
- 不要在 `manifest.json` 里开 `"style": "v2"`：基础库会给按钮加上 `width: 184px` 的规则，`.btn-block` 的全宽会失效。也不要开 Skyline 渲染，这套样式（伪元素分隔线、data URI 的 mask 图标）是按 WebView 渲染写的。
- `rich-text` 行内样式里的 `var()` 不一定能继承到页面的令牌，回退值要选深浅底都看得清的颜色。

## 已知限制

- 改版后的界面在小程序端还没有实际看过，目前只做到：构建通过，加上一次对照产物和基础库内置样式的静态审查（没发现会坏的地方）。第一次在开发者工具和真机上打开时，重点看这几处：图标（CSS mask）在三套风格下是否都显示、tabBar 图标是否随风格切换、有两条以上记录时列表条目之间的分隔线、空状态卡片里的按钮间距、夜训风格下对话里的行内代码底色。
- 选完候选后 `match.status` 仍然是 `ambiguous`（枚举里没有「用户已确认」这个值），不影响入库。
- 每组的备注只能查看，不能编辑；练到的部位（`bodyParts`）只读。
