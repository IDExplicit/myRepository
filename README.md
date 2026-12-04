# AI Fit Coach · AI 私教健身

面向健身人群的 AI 私教：用自然语言记录训练、拍图识别器械、评估负荷与风险、生成并调整训练计划，所有建议都结合用户自己的身体情况给出。

微信小程序是入口，Spring Boot 负责业务与数据，FastAPI 承载全部 AI 能力。

## 当前状态

- **P0 AI 内核：完成，真实模型验证通过。** 模型路由、结构化输出、调用日志、知识库、调试台、评测体系，以及三个首批场景：训练记录抽取、器械识别、私教对话。离线测试和 ruff 全部通过。
- **付费模型评测做完，默认型号已定。** 除评测裁判用 glm-5.4 外，所有场景都用 glm-5.3-flashx：在三个场景上它都最快，准确率和旗舰 glm-5.4 持平，费用约为旗舰的 1/5。训练记录抽取在 33 条评测集上各项指标 100%，私教对话关键词 100%、裁判四项都在 4.6 分以上（满分 5），器械识别 5 张生成图片全对。真实健身房的照片还没测。
- **评测中暴露的问题都已修复**：欠费和限流不分、模型的思考内容混进正文、器械识别对看不懂的图片硬答、日期的几种口语写法、重复的动作条目、整次时长不稳定。
- **P1 及以后**：Java 业务后端、小程序、训练计划、营养、负荷评估、RAG、体态评估。

现状数据：动作库 102 条（580 个别名）、器械库 33 条；评测集 33 / 16 / 5 条（训练抽取 / 私教对话 / 器械识别）。选型依据和数据见 [AI 服务 README](services/ai/README.md#模型路由)。

## 目录

```
ai-fit-coach/
├─ apps/
│  └─ miniapp/               微信小程序（原生 + TypeScript）
├─ services/
│  ├─ ai/                    AI 服务（FastAPI）：模型调用、Prompt、知识库、评测、调试台
│  └─ backend/               业务后端（Spring Boot 3 / JDK 17）：登录、业务数据、调用 AI 服务
├─ contracts/                服务间契约：AI 服务 OpenAPI、用户上下文快照 JSON Schema
├─ infra/
│  ├─ docker/                Dockerfile、nginx 配置
│  └─ compose/               docker-compose（MySQL、Redis 等）
├─ docs/
│  ├─ architecture/          架构说明、AI 服务接口约定
│  └─ runbooks/              本地开发手册
├─ tools/                    辅助脚本（导出契约等）
└─ data/                     本地运行数据，不入库（SQLite 调用日志、评测结果、测试图片）
```

## 快速开始：AI 服务

前置：Python 3.11 及以上。以下命令在项目根目录执行。

```bat
cd services\ai
python -m venv .venv
.venv\Scripts\pip install -e ".[dev]"
copy .env.example .env
.venv\Scripts\uvicorn app.main:app --reload --reload-include "*.json" --reload-include "*.yaml" --port 8000
```

在 `.env` 里填入智谱开放平台的 API Key。没有 Key 时服务会自动进入离线 mock 模式，调试台和测试都能照常使用。

两个 `--reload-include` 别省：uvicorn 的热重载默认只监听 `.py` 文件，带上它们，改动作库、器械库（JSON）和模型路由（`models.yaml`）才会自动生效，否则要重启服务。

| 地址 | 用途 |
|---|---|
| http://127.0.0.1:8000/playground | AI 调试台：改 Prompt、对比模型、查看每次调用的耗时和费用 |
| http://127.0.0.1:8000/internal/docs | AI 服务接口文档（给 Java 后端对接用） |
| http://127.0.0.1:8000/healthz | 健康检查 |

```bat
.venv\Scripts\python.exe -m pytest tests -q          :: 全部测试，离线运行
.venv\Scripts\python.exe -m evals --scenario training_extraction --mock   :: 评测（mock）
```

细节见 [services/ai/README.md](services/ai/README.md) 和 [本地开发手册](docs/runbooks/local-dev.md)。

## 设计原则

**四层分离**，效果出问题时知道该修哪一层：

| 层 | 负责什么 | 放在哪里 |
|---|---|---|
| 感知 | 看懂输入 | 模型 + 场景代码 |
| 知识 | 事实与规则 | 可编辑的 JSON 数据（动作库、器械库） |
| 计算 | 数字与规则 | 确定性代码（换算、日期、评分、安全标记） |
| 表达 | 面向用户的输出 | 版本化 Prompt + 模型 |

配套的三条规矩：

1. **AI 服务无状态**。所有输入由 Java 后端随请求传入，两边的契约是一份 JSON Schema。
2. **效果必须能被量化**。每个 AI 场景都有评测集；改 Prompt、换模型、改路由后要跑评测对比。
3. **安全规则写在代码里**。疼痛、伤病、医疗话题由关键词规则兜底，不依赖模型自觉。

## 路线图

| 阶段 | 内容 | 状态 |
|---|---|---|
| P0 | AI 内核：调用封装、上下文、Prompt、知识库、调试台、评测；训练抽取、器械识别、私教对话 | 代码完成，待真实模型基线 |
| P1 | Spring Boot 业务后端、小程序主线（档案、训练日志、对话）、开始自用 | 未开始 |
| P2 | 训练计划生成、热身与动作替代、训练复盘、餐盘识别与营养目标 | 未开始 |
| P3 | 计划自适应、负荷与风险时序评估、RAG 知识库、月度报告、体态评估 | 未开始 |

## 文档

- [架构说明](docs/architecture/overview.md)
- [AI 服务接口约定](docs/architecture/ai-service-interfaces.md)
- [本地开发手册](docs/runbooks/local-dev.md)
