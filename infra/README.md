# infra

部署与编排相关文件，**P1 创建**。

计划内容：

| 文件 | 用途 |
|---|---|
| `docker/ai.Dockerfile` | AI 服务镜像 |
| `docker/backend.Dockerfile` | 业务后端镜像 |
| `docker/nginx.conf` | 反向代理，只把小程序的请求转发到业务后端 |
| `compose/dev.yml` | 本地开发：MySQL 8.0、Redis 7 |
| `compose/prod.yml` | 部署：MySQL、Redis、后端、AI 服务、nginx |

## 约定

- AI 服务只在容器内网被业务后端调用，不经 nginx 对外暴露。
- 调试台默认只在开发环境开启。
- 密钥一律通过环境变量注入，不写进镜像。

## 前置条件

本机目前没有安装 Docker。Docker Desktop 依赖 WSL2，安装步骤见[本地开发手册](../docs/runbooks/local-dev.md)。
