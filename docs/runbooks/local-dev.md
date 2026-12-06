# 本地开发手册

## 环境现状（2026-12 核对）

| 组件 | 状态 | 说明 |
|---|---|---|
| Python 3.12.8 | 可用 | pip 已配置清华镜像 |
| Node 22 / npm 10 | 可用 | 小程序阶段使用 |
| Git 2.40 | 可用 | |
| JDK 17.0.6 | 可用 | 位于 `D:\Program Files\Java\jdk-17`，Maven 已在使用 |
| Maven 3.8.8 | 可用 | |
| Docker / WSL | **本机不装** | 部署目标是 Ubuntu 虚拟机 + Docker（见 `infra/README.md`）；本机开发用 H2，用不到 Docker |

### 命令行里 `java` 指向旧版本的问题

PATH 里 Oracle Java 8（`C:\ProgramData\Oracle\Java\javapath`）排在 JDK 17 前面，所以直接敲 `java -version` 会看到 1.8。JDK 17 本身没有问题，Maven 通过 `JAVA_HOME` 使用的就是它。

修复方式（任选其一）：

- 把 `%JAVA_HOME%\bin` 移到 PATH 中 `C:\ProgramData\Oracle\Java\javapath` **之前**。
- 或者卸载不再使用的 Oracle Java 8。

改完后新开一个终端，`java -version` 应显示 17.0.6。

### 服务器

服务器是一台 Ubuntu 虚拟机，MySQL、AI 服务、业务后端、nginx 都用 Docker 容器运行，规划和前置条件见 [infra/README.md](../../infra/README.md)。在那之前，本机开发不需要 Docker：业务后端用 H2 文件库，AI 服务直接用 Python 虚拟环境启动。

## AI 服务

在 `services/ai` 目录下执行。

```bat
python -m venv .venv                                   :: 首次
.venv\Scripts\pip install -e ".[dev]"                  :: 首次
copy .env.example .env                                 :: 首次，然后填入 API Key
.venv\Scripts\uvicorn app.main:app --reload --reload-include "*.json" --reload-include "*.yaml" --port 8000
.venv\Scripts\python.exe -m pytest tests -q
.venv\Scripts\python.exe -m evals --scenario training_extraction --mock
.venv\Scripts\python.exe -m ruff check app tests evals
```

启动后：

- 调试台：http://127.0.0.1:8000/playground
- 接口文档：http://127.0.0.1:8000/internal/docs

## 更新契约文件

改了 AI 服务的接口或数据结构后：

```bat
services\ai\.venv\Scripts\python.exe tools\export_contracts.py
```

会重新生成 `contracts/ai-service.openapi.json` 和 `contracts/user-context.schema.json`。

## 常见问题

**控制台打印中文报错或乱码。** 本机默认编码是 GBK。Python 脚本里打印中文前执行 `sys.stdout.reconfigure(encoding="utf-8")`；读写文件一律显式 `encoding="utf-8"`。

**启动日志提示“未配置 API Key，当前为离线模式”。** 说明 `.env` 里没有 Key，服务在用 mock 数据。调试台能跑通流程，但看不到真实的模型效果。

**改了 `exercises.json`、`equipment.json` 或 `models.yaml`，服务没有跟着变。** uvicorn 的 `--reload` 默认只监听 `.py` 文件，JSON 和 YAML 的改动不会触发重载。按上面的启动命令带上 `--reload-include "*.json" --reload-include "*.yaml"`（已实测有效），或者重启服务。

**模型调用返回 401。** 检查 Key 是否来自智谱开放平台（不是 Coding Plan 的 Key），以及 `.env` 是否在 `services/ai` 目录下。

**模型调用返回 429。** 看响应体里的业务码：

- `1113`：账户余额不足或没有资源包，所有按量付费的模型都用不了。充值，或在 `.env` 里用 `MODEL_FAST` 等把档位改到免费模型。客户端不会重试这种错误。
- `1302`：账户并发已满。通常是上一次超时的请求还在服务端生成，等它结束即可。
- `1305`：该模型平台过载，免费模型高峰期很常见。客户端会自动按 3、6、12、15… 秒退避重试，调大 `MAX_RETRIES` 能减少失败。

**能不能用 GLM Coding Plan 的 Key 或端点？** 把 `ZHIPU_BASE_URL` 换成 `https://open.bigmodel.cn/api/coding/paas/v4`、填上套餐 Key，技术上可以调通。但官方使用须知写明「仅限在指定工具与产品环境中使用，用于非支持工具将被限制权益」「3 次以上违规可能会被封禁账号」，所以本项目只走标准端点。想零成本验证，在 `.env` 里用 `MODEL_FAST` 把默认档位覆盖成免费模型（`models.yaml` 里标了「免费」的型号；器械识别要选带视觉的），能跑起来，但慢、常被限流，效果也没有在评测集上验证过。

**调用很慢。** 先分清是哪一种慢：

- 模型在思考：思考型模型（glm-5.4、glm-5.3-flash、glm-5.3-flashx，以及免费的 glm-4.7-flash）每次都先推理再作答，调用日志里 `completion_tokens` 远大于正文长度就是这个原因。`thinking: disabled` 对它们无效（2026-12-04 实测）。差别在快慢：默认的 glm-5.3-flashx 单次抽取约 10 秒，glm-5.3-flash 约 35 秒，glm-5.4 约 19 秒。先在调试台「本次调用」里确认用的是哪个型号。
- 在等限流：日志里出现「秒后重试」就是在等 429，见上一条。

**用 Python 的 httpx 测本机接口，拿到一个空的 502。** 本机开着系统代理。系统设置里 `127.*` 不走代理，但 httpx 不认这条例外，请求被送进了代理，代理连不上就回一个空的 502。测试时用 `httpx.Client(trust_env=False)`，或者设置环境变量 `NO_PROXY=127.0.0.1,localhost`。curl 和浏览器不受影响。

**在 ZCode 的后台任务里启动服务，不要加 `--reload`。** 在后台任务里遇到过重载卡住、旧进程带着旧代码继续服务的情况（Windows）。改完代码手动重启即可；在自己的终端窗口里用 `--reload` 不受影响。
