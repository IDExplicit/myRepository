# infra

部署与编排相关文件。

> **状态**：2026-12-05 已经在一台真实的 Ubuntu Server 24.04 虚拟机上部署并验证过（五个容器、MySQL 上的数据库迁移、经 nginx 的抽取 / 流式对话 / 器械识别完整流程）。

## 部署目标

一台 Ubuntu Server 虚拟机（VMware，NAT 模式），所有组件用 Docker 容器运行，用 Docker Compose 编排：

| 文件 | 用途 |
|---|---|
| `docker/ai.Dockerfile` | AI 服务镜像（Python 3.12，依赖按 `services/ai/requirements.lock` 精确安装） |
| `docker/backend.Dockerfile` | 业务后端镜像：先用 Maven 构建（会按契约生成 AI 客户端），再放进 JRE |
| `docker/web.Dockerfile` | 前端镜像：先构建 H5，再交给 nginx 托管 |
| `docker/nginx.conf` | 托管 H5，并把 `/api/` 转发给业务后端（对话的流式响应不做缓冲） |
| `docker/maven-settings.xml` | 镜像构建时用的 Maven 配置：中央仓库走阿里云镜像 |
| `compose/server.yml` | 服务器上的全部组件：MySQL 8.0、Redis、AI 服务、业务后端、nginx |
| `.env.example` | 服务器环境变量模板，复制成 `infra/.env` 后填写（`.env` 不进仓库） |
| `scripts/install-docker.sh` | 在服务器上一键安装 Docker：阿里云 apt 源、镜像加速、把当前用户加入 docker 组 |

五个容器的关系：

```
手机上的小程序 / 浏览器里的 H5
        │  http://<Windows 主机的局域网 IP>/      （VMware NAT 端口转发到虚拟机的 80）
        ▼
      nginx ─── 托管 H5（同源，接口用相对地址 /api/v1）
        │  /api/ → backend:8080
        ▼
   业务后端 ── MySQL（数据在卷里）
        │  ├─ 容器内网 http://ai:8000 + X-Internal-Token
        │  └─ redis:6379（登录的刷新令牌）
        ▼
    AI 服务 ── 智谱接口（外网）；调用日志在卷里
```

## 约定

- AI 服务和 Redis 只在容器内网被业务后端调用，不经 nginx 对外暴露，也不发布到宿主机。
- 调试台只在开发环境开启，服务器上关闭。
- 密钥一律通过 `infra/.env` 注入，不写进镜像，也不进仓库；漏填时 compose 会直接报错，不会带着空值启动。
- MySQL、Redis、AI 服务、业务后端的数据目录都挂了卷，重建容器不丢数据。
- 主机上不需要装 Docker、JDK 或 Node：构建都在多阶段镜像里完成。

## 部署步骤

### 0. 安装 Docker（只需要一次）

服务器上访问不了 `download.docker.com` 和 Docker Hub，所以 apt 源走阿里云、镜像走国内加速站。在服务器上用普通用户执行（会要一次 sudo 密码）：

```bash
bash infra/scripts/install-docker.sh
```

看到最后的「完成。」后重新登录一次 SSH（docker 组的权限才生效）。

### 1. 把代码放到服务器

服务器能访问外网即可。两种方式任选：

- 仓库有了远程地址之后，在服务器上 `git clone`。
- 或者从 Windows 主机直接同步过去（`<虚拟机 IP>` 是 NAT 网络里的地址）。在仓库根目录的 Git Bash 里执行；Git Bash 里没有 rsync，用 tar 打包经 SSH 传过去：

```bash
tar czf - --exclude=./.git --exclude=./data --exclude=node_modules --exclude=.venv \
  --exclude=target --exclude=dist --exclude=__pycache__ --exclude=.env --exclude='*.egg-info' . \
  | ssh <用户名>@<虚拟机 IP> 'mkdir -p ~/ai-fit-coach && tar xzf - -C ~/ai-fit-coach'
```

`--exclude=./data` 前面的 `./` 不能省：它表示只排除仓库根目录下的 `data/`（本地数据），不影响动作库所在的 `services/ai/app/knowledge/data/`。`.env` 一律不同步，服务器上的 `infra/.env` 在服务器上生成。

### 2. 填写环境变量

```bash
cd ai-fit-coach
cp infra/.env.example infra/.env
openssl rand -hex 24      # 每个密码、令牌各生成一次
vim infra/.env
```

必须填的六项：`MYSQL_ROOT_PASSWORD`、`MYSQL_PASSWORD`、`ZHIPU_API_KEY`（智谱标准 API Key）、`AI_INTERNAL_TOKEN`、`REDIS_PASSWORD`、`JWT_SECRET`（登录 accessToken 的签名密钥，至少 32 个字符，用 `openssl rand -hex 32` 生成）。微信小程序注册后再填 `WX_APPID`、`WX_SECRET`。

已经部署过的服务器要补上后来新增的项时同理：在 `infra/.env` 里加上缺的那几行，再执行一次 `up -d --build`（2026-12-05 新增的是 `REDIS_PASSWORD` 和 `JWT_SECRET`）。

### 3. 构建并启动

```bash
docker compose --env-file infra/.env -f infra/compose/server.yml up -d --build
```

第一次要构建三个镜像并下载依赖，几分钟到十几分钟。之后的更新重复这一条命令即可（代码变了才会重新构建）。

### 4. 验证

```bash
docker compose --env-file infra/.env -f infra/compose/server.yml ps     # 五个容器都是 Up（healthy）
curl http://127.0.0.1/healthz                                           # {"status":"ok"}
curl -I http://127.0.0.1/                                              # 200，H5 入口
```

在 Windows 主机的浏览器里打开 `http://<虚拟机 IP>/` 应该能看到 H5 页面。这一步也是第一次在真实的 MySQL 上跑数据库脚本，如果业务后端起不来，先看它的日志：

```bash
docker compose --env-file infra/.env -f infra/compose/server.yml logs backend
```

### 5. 让手机能访问（VMware NAT 端口转发）

1. VMware 的「虚拟网络编辑器 → VMnet8 → NAT 设置 → 添加端口转发」：主机端口 80 → 虚拟机 IP 的 80。
2. Windows 防火墙放行主机 80 端口的入站连接（专用网络）。
3. 小程序和 H5 用的服务器地址是 **Windows 主机在局域网里的 IP**，例如 `http://192.168.1.20`，不是虚拟机的地址。主机的局域网 IP 变了就要跟着改，最好在路由器上给主机绑定固定 IP。

微信小程序正式要求 HTTPS 和已配置的域名；个人自用走**体验版 + 打开调试模式**，可以直接请求上面的 http 地址。

### 6. 微信小程序

小程序不走 nginx 的同源地址，要用绝对地址。前端的默认值已经按平台区分好了（`apps/miniapp/src/config.ts`）：小程序默认连 `http://<Windows 主机的局域网 IP>/api/v1`，开发者工具的模拟器和手机用同一个包。所以直接构建即可：

```bat
cd apps\miniapp
npm run build:mp-weixin
```

然后用微信开发者工具导入 `apps/miniapp/dist/build/mp-weixin`。AppID 在 `apps/miniapp/src/manifest.json` 里。

主机的局域网 IP 变了，改 `config.ts` 里小程序那个地址再重新构建；只是临时连别的后端的话，不必改代码，构建时用环境变量覆盖：

```bat
cd apps\miniapp
set "VITE_API_BASE_URL=http://192.168.0.100/api/v1"
npm run build:mp-weixin
```

（`set` 要用引号包住值，并且单独占一行：写成 `set X=value && npm ...` 会把值后面的空格也算进地址里。）

**接口地址是构建时写进包里的。** 2026-12-05 踩过一次：小程序默认连的还是 `127.0.0.1` 时，重新构建后没有带地址，手机上所有接口都报网络异常（`127.0.0.1` 在手机上指向手机自己）。现在默认值已经按平台区分，正常构建不会再出这个问题；如果手动用环境变量覆盖过，注意别把 `127.0.0.1` 带进给手机用的包里。改完 UI 重新构建后接口突然全部报错，先在产物里搜一下接口地址对不对：

```bat
findstr /s "api/v1" apps\miniapp\dist\build\mp-weixin\config.js
```

一边改前端一边在手机上看效果，用监听构建：它会在代码改动后自动重新编译，产物在 `dist/dev/mp-weixin`，在开发者工具里导入这个目录（和 `build` 的产物目录不同，互不影响）：

```bat
cd apps\miniapp
npm run dev:mp-weixin
```

微信登录需要 `WX_APPID` 和 `WX_SECRET`（小程序后台 → 开发管理 → 开发设置 → AppSecret），都放在服务器的 `infra/.env` 里；`WX_SECRET` 不要发到聊天记录里，也不要提交到仓库。改完 `infra/.env` 后重新执行一次 `up -d`，业务后端才会读到新的值。

### 更新代码后重新部署

先按上面第 1 步同步代码，再执行（只有内容变了的服务才会重新构建，数据库里的数据不受影响）：

```bash
docker compose --env-file infra/.env -f infra/compose/server.yml up -d --build
```

### 用 Navicat 这类工具连数据库

MySQL 的 3306 端口开放在虚拟机的网卡上（`compose/server.yml` 里 mysql 的 `ports`）。虚拟机用的是 VMware 的 NAT 网络，这个端口只有这台主机能访问到：局域网里的其他设备、手机连不到（NAT 只把 80 端口转发到了主机）。

Navicat 新建一个 MySQL 连接，只填「常规」选项卡：

| 字段 | 填什么 |
|---|---|
| 主机 | `<虚拟机 IP>`（NAT 网段里的那个地址） |
| 端口 | `3306` |
| 用户名 | `ai_fit_coach` |
| 密码 | 服务器上 `infra/.env` 里的 `MYSQL_PASSWORD` |

SSH、HTTP、SSL 几个选项卡都不用勾。连上之后打开 `ai_fit_coach` 库。

- 主机不要填 `localhost`：自己电脑上如果也装了 MySQL，连上去的是本地那个库，里面没有 `ai_fit_coach`。
- `root` 账号也能登录，密码是 `MYSQL_ROOT_PASSWORD`，日常查看用 `ai_fit_coach` 就够了。
- 这是小程序正在使用的库：只读查看没有问题，要改数据之前先按下面「备份数据库」导出一份。
- 想收得更紧，可以把 `ports` 改成 `"127.0.0.1:3306:3306"` 并执行一次 `up -d mysql`，然后在 Navicat 的「SSH」选项卡里勾选「使用 SSH 通道」：主机填虚拟机 IP，端口 `22`，用户名填登录虚拟机的用户，验证方式选公钥（自己登录服务器用的私钥文件）。

### 日常操作

```bash
# 看日志（follow 模式）
docker compose --env-file infra/.env -f infra/compose/server.yml logs -f backend
# 停止（数据保留在卷里）
docker compose --env-file infra/.env -f infra/compose/server.yml down
# 备份数据库
docker compose --env-file infra/.env -f infra/compose/server.yml exec mysql \
  sh -c 'mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" ai_fit_coach' > backup-$(date +%F).sql
# 看 Redis 里有多少个键（目前只有登录的刷新令牌，前缀 aifit:auth:refresh:）
docker compose --env-file infra/.env -f infra/compose/server.yml exec redis \
  sh -c 'redis-cli --no-auth-warning -a "$REDIS_PASSWORD" --scan --pattern "aifit:*" | wc -l'
```

Redis 的数据在卷 `redis_data` 里（开了 AOF 持久化），里面只有刷新令牌：丢了也只是所有人要重新登录，不用备份。

## 和本地开发的关系

Windows 本机**不装 Docker**，也不需要 WSL2：

- 本地开发用 H2 文件库（业务后端的 `local` 环境），AI 服务直接用 Python 虚拟环境启动。
- 想连服务器上的 MySQL 做本地开发时，切到业务后端的 `mysql` 环境，把数据库地址指向虚拟机即可。
- H2 的 MySQL 兼容模式不等于真的 MySQL，Flyway 脚本在服务器上第一次启动时要留意（见上面第 4 步）。

## 前置条件（搭服务器时确认）

- 虚拟机：VMware，系统 Ubuntu Server 24.04.5 LTS（amd64），网络 NAT 模式。装好 Docker Engine 和 compose 插件（用 Docker 官方的 apt 仓库）。
- 虚拟机能访问外网（NAT 模式默认可以）：要拉 Docker 镜像和各种依赖，AI 服务还要调智谱的接口。国内网络下都走镜像站——Docker 镜像加速地址在 `/etc/docker/daemon.json` 里配；pip、Maven、npm 的镜像源已经写在构建文件里，可以用构建参数覆盖。
- 记下两个地址：虚拟机的 NAT 地址（本机开发连服务器组件时用）、Windows 主机的局域网 IP（小程序和 H5 用）。
