# AI 服务（services/ai）

FastAPI 服务，承载项目的全部 AI 能力。由 Java 业务后端通过内网调用，自己不连业务数据库。

## 目录

```
app/
├─ main.py             应用入口：create_app()、生命周期、统一错误格式
├─ settings.py         配置，全部来自 .env 或环境变量
├─ api/                对 Java 暴露的内部接口（/internal/v1/ai/*）
├─ core/               地基：模型调用、路由、结构化输出、调用日志、安全规则
├─ context/            用户上下文快照（契约）与 Prompt 渲染
├─ prompts/            版本化 Prompt 模板
├─ schemas/            各场景的输入输出结构
├─ knowledge/          动作库、器械库（JSON 数据）与加载、归一化
├─ scenarios/          各 AI 功能的实现
└─ playground/         调试台
evals/                 评测集、指标、评测脚本、LLM 裁判
tests/                 离线测试
```

完整的模块契约见 [AI 服务接口约定](../../docs/architecture/ai-service-interfaces.md)。

## 配置

复制 `.env.example` 为 `.env`。

| 变量 | 说明 |
|---|---|
| `ZHIPU_API_KEY` | 智谱开放平台的**标准** API Key（[创建入口](https://bigmodel.cn/usercenter/proj-mgmt/apikeys)）。不要填 GLM Coding Plan 的套餐 Key：官方规定套餐仅限在指定工具（ZCode、Claude Code 等）里使用，用于自建应用会被限制权益，多次违规可能封号 |
| `ZHIPU_BASE_URL` | OpenAI 兼容端点，默认 `https://open.bigmodel.cn/api/paas/v4` |
| `LLM_PROVIDER` | `openai_compat` 或 `mock`。没配置 Key 时自动退回 `mock` |
| `MODEL_FAST` 等 | 覆盖某个档位的默认模型，见下 |
| `MAX_RETRIES` / `REQUEST_TIMEOUT_S` | 限流重试次数（默认 3）和单次请求超时秒数（默认 180）。只用免费模型时建议 `MAX_RETRIES=5` |
| `AI_INTERNAL_TOKEN` | Java 调用本服务时要带的 `X-Internal-Token`，留空则不校验 |
| `PLAYGROUND_ENABLED` | 是否挂载调试台 |

`requirements.lock` 是当前依赖的精确版本（由 `pip freeze` 导出），服务器上的镜像按它安装，保证和本机一致。升级依赖后重新导出：`.venv\Scripts\pip freeze > requirements.lock`，然后删掉指向本机路径的 `-e` 那一行和 `colorama`（只在 Windows 上需要）。

## 模型路由

场景按“需要什么能力”选**档位**，档位再映射到具体模型，配置在 `app/core/models.yaml`。

| 档位 | 默认模型 | 用在哪些场景 |
|---|---|---|
| `fast` | glm-5.3-flashx（轻量多模态高速版，2 / 7 元每百万 token） | 训练记录抽取、对话摘要、器械识别、器械个性化提示、私教对话 |
| `strong` | glm-5.4（旗舰，8 / 28 元每百万 token） | 评测裁判 |
| `free_text` / `free_vision` | glm-4.7-flash / glm-4.6v-flash（免费） | 账户没有余额时的兜底，慢且常被限流，平时不用 |

档位可以用 `.env` 里的 `MODEL_FAST`、`MODEL_STRONG` 等覆盖。

**为什么全部走 `fast`**（2026-12-04 用真实 Key 实测，结果文件在 `data/evals/results/`）：

| 场景 | glm-5.3-flashx | glm-5.3-flash | glm-5.4 |
|---|---|---|---|
| 训练记录抽取，33 条 | 各项指标 100%，约 10 秒/条，0.5 元/轮 | 各项指标 100%，35 秒/条，0.23 元/轮 | 各项指标 100%，19 秒/条，2.21 元/轮 |
| 私教对话，16 条，裁判 glm-5.4 | 关键词 100%，裁判 4.63 / 5.00 / 4.81 / 4.81，6.6 秒/条 | 关键词 100%，4.81 / 5.00 / 4.88 / 4.56，19 秒/条 | 100%，4.75 / 5.00 / 4.94 / 4.81，15 秒/条 |
| 器械识别，5 张生成图片 | 5/5，6.8 秒/张 | 5/5，19.7 秒/张 | 4/5，13.0 秒/张 |

裁判四项依次是：个性化、安全、可执行、准确。glm-5.3-flash 那轮结果文件里记的关键词通过率是 93.75%，未过的一条是指标把「膝」和「髌腱」当成两个词造成的，指标修正后用保存的回复重新打分是 16/16。

三个模型抽取的准确率持平（flashx 是 Prompt v3 的真实评测，后两个是 v1 Prompt 的原始输出用修复后的代码离线重放得到的），对话上 glm-5.4 的裁判分略高，但慢一倍多、贵五倍。glm-5.3-flashx 在三个场景上都最快；glm-5.3-flash 更便宜，但慢 3 到 4 倍，个人自用的量级下一轮抽取只省两毛钱。所以除裁判外全部走 `fast`。

个人自用的费用量级：抽取一次约 0.014 元，对话一条约 0.006 元，识别一张约 0.01 元。

价格表也在同一个文件里，每次调用的费用会自动算出来写进日志。

## 调试台

```bat
cd services\ai
.venv\Scripts\uvicorn app.main:app --reload --reload-include "*.json" --reload-include "*.yaml" --port 8000
```

然后打开 http://127.0.0.1:8000/playground 。

- 三个标签页对应三个场景，改完 Prompt 刷新即可重跑，不用经过小程序或 Java。
- 「本次调用」面板能看到每次模型调用的完整 Prompt、原始输出、耗时、token 和费用。
- 左侧的用户档案 JSON 会随请求发给后端，用来验证“结合用户情况”的效果；它会自动保存在浏览器本地，刷新不丢。

## 评测

```bat
cd services\ai
.venv\Scripts\python.exe -m evals --scenario training_extraction            :: 用默认模型
.venv\Scripts\python.exe -m evals --scenario training_extraction --model glm-5.4
.venv\Scripts\python.exe -m evals --scenario coach_chat --compare glm-5.3-flash glm-5.4 --judge
```

什么时候必须跑：改了 Prompt、换了模型、改了模型路由。详见 [evals/README.md](evals/README.md)。

## 怎么改东西

**改 Prompt。** 在 `app/prompts/templates/<场景>/` 下新建 `<新版本>.<role>.j2`（例如 `v2.system.j2`），然后在 `app/prompts/registry.py` 把版本指过去。旧版本保留，方便用评测对比两个版本。

**加或改知识。** 直接编辑 `app/knowledge/data/exercises.json` 或 `equipment.json`。模型答错事实类问题时改这里，不要去调 Prompt。

- 改完要让它生效：启动命令带上 `--reload-include "*.json"`（见「调试台」一节），保存即自动重载；uvicorn 的 `--reload` 默认只监听 `.py`，不带这个参数就得重启服务。
- 别名尽量写全（常见叫法都列上），但一个别名别同时挂在两个动作上。用户只说别名、又有多个候选时，会按原话里的器械词消歧，分不出就返回 `ambiguous` 让用户确认。完整的打分规则见接口约定第 7 节。

**加一个新场景。**
1. 在 `app/schemas/` 定义输入输出模型。
2. 在 `app/prompts/registry.py` 登记，写模板。
3. 在 `app/core/models.yaml` 的 `scenarios` 里选档位。
4. 在 `app/scenarios/` 写实现并注册到 `run_scenario`。
5. 在 `app/api/routes.py` 暴露接口，在 `evals/datasets/` 加评测集。

## 给 Java 后端的对接方式

- 契约文件：`contracts/ai-service.openapi.json` 和 `contracts/user-context.schema.json`，由 `tools/export_contracts.py` 从代码导出。
- 所有接口返回 `{"data": ..., "meta": {...}}`，错误返回 `{"error": {"code", "message", "request_id"}}`。
- 对话的流式接口返回 SSE，事件格式见接口约定第 6 节。
