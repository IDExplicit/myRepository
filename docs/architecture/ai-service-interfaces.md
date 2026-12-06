# AI 服务接口约定（P0）

> 本文是 `services/ai` 内部各模块之间的契约，也是 Java 业务后端调用 AI 服务的依据。
> 数据结构以 `app/schemas/*.py` 和 `app/context/schema.py` 为准，HTTP 接口以运行时的 `/internal/openapi.json` 为准。

## 1. 分层与数据流

```
小程序 → Spring Boot 业务后端（登录、校验、落库）
            │  内网 HTTP + X-Internal-Token
            ▼
        FastAPI AI 服务（无状态：不连业务库，输入全部来自请求）
            │
            ▼
        智谱模型（OpenAI 兼容端点）
```

AI 服务内部遵循四层分离，效果出问题时知道该修哪一层：

| 层 | 位置 | 职责 |
|---|---|---|
| 感知 | `app/scenarios/*` + 视觉/文本模型 | 看懂输入：识别器械、抽取训练记录 |
| 知识 | `app/knowledge/data/*.json` | 事实与规则：动作库、器械库（可编辑的数据，不是代码） |
| 计算 | `app/scenarios/postprocess.py`、`app/core/safety.py` | 确定性工作：单位换算、日期解析、名称归一化、安全标记 |
| 表达 | `app/prompts/templates/*` + 文本模型 | 面向用户的个性化输出 |

## 2. 目录与文件归属

```
services/ai/
├─ app/
│  ├─ main.py                 FastAPI 入口：create_app()、生命周期、异常处理
│  ├─ settings.py             配置（.env / 环境变量）
│  ├─ api/                    对 Java 暴露的内部接口    deps.py routes.py
│  ├─ core/                   地基（已完成，除 bug 外不要改）
│  │  ├─ llm.py               模型调用封装、MockClient、build_client
│  │  ├─ runner.py            AICore / Run / LLMError 的使用入口
│  │  ├─ routing.py           models.yaml 的读取：场景 → 档位 → 模型、费用估算
│  │  ├─ call_log.py          ai_call_log（SQLite）
│  │  ├─ structured.py        extract_json / schema_hint
│  │  ├─ safety.py            安全规则（关键词兜底）
│  │  └─ mock.py              mock 模式的固定输出
│  ├─ context/                用户上下文快照 schema.py render.py fixtures/
│  ├─ prompts/                registry.py manager.py templates/<场景>/<版本>.<role>.j2
│  ├─ schemas/                common.py extraction.py equipment.py chat.py
│  ├─ knowledge/              base.py（加载、归一化） data/exercises.json data/equipment.json
│  ├─ scenarios/              __init__.py（注册表） postprocess.py 及各场景
│  └─ playground/             routes.py static/index.html
├─ evals/                     datasets/ metrics.py runner.py judge.py __main__.py
└─ tests/                     conftest.py test_*.py
```

## 3. 已有的地基（直接使用，不要重写）

### AICore：场景代码调用模型的唯一入口（`app/core/runner.py`）

```python
run = Run(request_id, model_override)          # 收集这次执行里的全部模型调用
info = core.resolve("training_extraction")     # ModelInfo：按 models.yaml 解析场景用哪个模型
req = LLMRequest(messages=[...], scenario="training_extraction", step="extract",
                 prompt_version=prompt_version("training_extraction"), info=info,
                 temperature=0.2)              # json_mode 由 structured() 自动打开
obj, resp = await core.structured(run, req, ExtractedLog)   # 自动 JSON 解析 + Pydantic 校验 + 失败后修复重试
resp = await core.complete(run, req)                       # 普通调用，返回 LLMResponse
async for kind, payload in core.stream(run, req): ...      # kind: "delta"(文本片段) | "final"(LLMResponse)
```

- `LLMRequest.scenario` 是**路由场景名**（决定模型），`step` 是日志里的步骤名，二者不必相同。
- 模型调用失败抛 `LLMError`（`kind`：timeout / rate_limit / auth / not_found / bad_request / structured_output / billing / quota / error）。
- 客户端自动重试的只有网络错误、超时、5xx，以及 429 里不属于欠费、超量的那些（业务码不是 1113 / 1308 / 1310 / 1313 的都重试，例如 1302 账户并发已满、1305 模型过载，没带业务码的也算），等待时间逐次翻倍。欠费（1113）和超量（1308 / 1310 / 1313）不重试，直接抛 `billing` / `quota`。流式接口只在建连阶段重试，开始输出后不重试。
- `LLMRequest.thinking` 取 `"enabled"` / `"disabled"` 时会发送 `thinking` 参数；模型在 `models.yaml` 里标成 `always`（关不掉）或 `never` 的不发送。
- 每次 `complete / structured / stream` 都会自动写 `run.calls`（`CallInfo` 列表）和 SQLite 调用日志。
- 图片消息使用 OpenAI 兼容格式：
  `{"role": "user", "content": [{"type": "image_url", "image_url": {"url": "data:image/jpeg;base64,..."}}, {"type": "text", "text": "..."}]}`

### 路由场景名（`app/core/models.yaml`）

`training_extraction`、`equipment_identify`、`equipment_personalize`、`coach_chat`、`conversation_summary`、`judge`。

除 `judge` 走 `strong` 档（glm-5.4）外，其余场景都走 `fast` 档（glm-5.3-flashx）。这是 2026-12-04 付费模型评测的结论，依据写在 `models.yaml` 的注释里。

### Prompt（`app/prompts`）

```python
from app.prompts import prompt_version, render_prompt
system = render_prompt("training_extraction", exercise_catalog=..., schema_text=..., example_output=EXAMPLE_OUTPUT)
prompt_version("training_extraction")   # 形如 "training_extraction@v3"，以 registry.py 的 CURRENT 为准
```

各模板需要的变量（缺一个就会报错，这是有意的）：

| 场景 | role | 变量 |
|---|---|---|
| training_extraction | system | `exercise_catalog` `schema_text` `example_output` |
| training_extraction | user | `today` `text` |
| equipment_identify | user | `schema_text` `equipment_catalog` `user_hint`（可为 None） |
| equipment_personalize | system | 无 |
| equipment_personalize | user | `equipment_json` `context_block` `schema_text` |
| coach_chat | system | `context_block` |
| conversation_summary | system | 无 |
| conversation_summary | user | `previous_summary` `transcript` |

`schema_text` 用 `app.core.structured.schema_hint(某Pydantic模型)` 生成。

### 其他工具

- `app.core.structured.extract_json(text)`、`schema_hint(model)`
- `app.core.safety`：`safety_flags(*texts)`、`red_flag_advisories(text)`、`disclaimer_for(flags)`、`new_pain_areas(text, snapshot)`
- `app.core.log`：`new_request_id()`、`set_request_id(id)`（沿用上游传来的 ID，让两边日志对得上）、`get_request_id()`
- `app.context.render.render_context(snapshot)`、`app.context.schema.UserContextSnapshot`
- `app.schemas.common`：`MatchInfo`、`CandidateRef`、`CallInfo`、`RunMeta`、`Envelope[T]`、`ApiError`
- `app.settings.Settings` / `get_settings()`；`app.core.llm.build_client(settings)`
- `app.api.deps`：`get_core(request)`、`get_app_settings(request)`、`verify_token`（见第 5 节）

## 4. 场景接口（`app/scenarios/__init__.py`）

场景名：`training_extraction`、`equipment_recognition`、`coach_chat`。

```python
async def run_scenario(name: str, core: AICore, payload: dict, *, request_id: str,
                       model_override: str | None = None) -> tuple[BaseModel, RunMeta]:
    """payload 按场景的请求模型校验（非法时抛 pydantic.ValidationError），返回 (结果模型实例, RunMeta)。"""

async def stream_scenario(name: str, core: AICore, payload: dict, *, request_id: str,
                          model_override: str | None = None) -> AsyncIterator[dict]:
    """仅 coach_chat 支持；其他场景抛 ValueError。产出第 6 节定义的 SSE 事件 dict。"""

def scenario_names() -> list[str]
def scenario_title(name: str) -> str              # 中文名：训练记录抽取 / 器械识别 / 私教对话
def request_model(name: str) -> type[BaseModel]      # ExtractionRequest / EquipmentRequest / CoachChatRequest
def result_model(name: str) -> type[BaseModel]       # TrainingLogResult / EquipmentResult / CoachChatResult
```

未知场景名抛 `KeyError`。`meta.calls` 必须是 `run.calls`；`meta.prompt_version` 只填主步骤的版本，各步骤的版本在 `calls` 里。

次要步骤失败不中断主结果，失败的那次调用在 `meta.calls` 里是 `status=error`。两者的表现不一样：器械个性化提示调用失败时，识别结果照常返回，`warnings` 里带一句「个性化提示暂时不可用，以下为通用资料」；滚动摘要生成失败时对话照常返回，只是 `summary_updated=false`（业务后端继续沿用旧摘要），对话结果没有 `warnings` 字段，这次失败只在 `meta.calls` 和服务日志里能看到。识别、回复、抽取失败则抛 `LLMError`。

### 4.1 training_extraction

1. `system` + `user` 两条消息；`today` 取 `payload.today`，为空时取当天。
2. `core.structured(..., ExtractedLog)`，`step="extract"`，temperature 0.2。
3. `postprocess.process_log(log, today=..., context=payload.context, kb=get_exercise_kb(), text=payload.text)` 得到 `TrainingLogResult`。
4. `meta.safety_flags = safety_flags(原文, feedback 文本)`，`meta.advisories = red_flag_advisories(原文)`。

`postprocess.py` 全部是纯函数（不调用模型），必须单独可测：

```python
def resolve_date(text: str | None, date_text: str | None, today: date) -> date | None
def date_warning(date_text: str | None, text: str | None, today: date) -> str   # 没解析出日期时的提示语
def to_kg(weight: float | None, unit: str | None) -> tuple[float | None, bool]
def process_log(log: ExtractedLog, *, today: date, context: UserContextSnapshot | None, kb: ExerciseKB,
                text: str | None = None) -> TrainingLogResult
    # text 是用户原话：模型漏抄 date_text 时，在全文里找日期
```

- 日期：支持 `2026-12-01`、`12月1日`、`12.1`、`12/1`、今天 / 今儿 / 今晚 / 昨天 / 昨晚 / 前天 / 大前天、(这|本|上|上上|上上上)?(周|星期|礼拜)X，以及只写时段的情况（早上、晚上 → 今天）。“上周X”按日历周算。`date_text` 为空时在全文里找，但数字形式的日期只在句子开头才算：句中的 `12.5`、`RPE 7.5`、`4/5` 不是日期。找不到返回 None 并写一条 warning。
- 周几前面还挂着别的修饰语的说法不解析：「上个月最后一个星期五」「月初的周一」「下周三」。确定性代码不猜这种日期，整句当作解析不出来（也不会再被句中的「下午」当成今天），warning 提示无法解析，日期由用户在确认卡片上选。实测不挡的话，「上个月最后一个星期五」会被悄悄解析成本周的星期五。
- 模型自己补的日期不作数：原话里没有任何日期说法、`date_text` 也不是从原话里抄的，按“未提供”处理，默认值由应用层决定（实测有模型会给没写日期的原话直接填上今天）。
- 重量：`unit == "lb"` 换算成公斤（1 lb = 0.45359237，保留 2 位），`unit_converted=True`，整份记录只提示一次“已将磅换算为公斤”。
- `session.duration_min`：用户明说了整次训练时长就有值（Prompt v3 约定模型只抄明说的总时长，不把各动作的时长相加）。整次只做了一个计时动作时（“跑步机 5 公里，用时 32 分钟”），代码把这个动作的时长作为整次时长；做了多个动作又没说总时长时是 None，各组的时长在 `duration_sec` 里，要不要相加由应用层决定。实测不把这条写清楚时，模型有时自己相加、有时留空。
- 相邻的同名条目先合成一条再处理（组数按顺序拼接，备注用「；」连接）。实测模型偶尔把一个动作输出成“有组数的一条 + 一条空的”两条同名记录。只合并相邻的：训练中途又回来做几组同一个动作时，两条之间隔着别的动作，保持原样。
- 每个动作用 `kb.normalize(raw_name)` 归一化；`ambiguous` 的 match 保留候选，`id` 为 None，动作本身的 `muscles` 为空、`caution` 为 None（动作还没有选定）。
- 候选带「选了它之后该入库的值」：`ambiguous` 时由这里（场景层）给每个候选填上 `muscles`（动作库该条目的 `muscles`）和 `caution`（对该候选的条目调用 `kb.caution_for(条目, context)`，没有档案或没有命中伤病就是 None）。用户在小程序里选中候选后，前端直接拿这两个值入库，不用再调一次 AI 服务；不带的话，入库的动作没有部位，各部位训练量的统计会漏掉它，伤病提醒也丢了。
- 动作自身的 `caution` 用 `kb.caution_for(条目, context)`，结合用户伤病给出提醒。
- `warnings`：单位换算、未收录动作、无法解析的日期等。`unresolved`：模型的 `ambiguous` + 未收录动作 + 需要用户选择的动作。

### 4.2 equipment_recognition

三步，对应 感知 → 知识 → 表达：

1. **识别**（`step="identify"`，场景 `equipment_identify`，模型可用 `payload.model` 覆盖）：先压缩图片，再发一条带图消息，`core.structured(..., EquipmentIdentification)`。
   模型明说认不出时（`name` 是「无法识别」等，Prompt v2 约定），直接返回 `source="unknown"`、`equipment_id=None`、`guide=None`、`personalization=None`，`warnings` 里带模型给的原因；不再查知识库、不做个性化。加这条的原因：实测面对不是器械的图片，视觉模型会从器械目录里挑第一项硬答。
2. **查知识库**：`match = get_equipment_kb().lookup(identification.name)`；识别把握不足 0.5 或没查到时，依次尝试 `candidates` 里把握 ≥ 0.35 的候选。查到 → `source="knowledge_base"`，`guide` 由条目拼装；没查到 → `source="model_only"`，`guide=None`，并加 warning 说明未经知识库核对。
3. **个性化**（`step="personalize"`，场景 `equipment_personalize`，模型可用 `payload.personalize_model` 覆盖）：仅当 `payload.context` 不为 None 时调用。`equipment_json` 是知识库条目的精简 JSON（name、category、target_muscles、setup、steps、breathing、common_errors、alternatives、avoid_if、variations）。之后用 `caution_for` 的规则结果补充 `personalization.cautions`（已有同义内容时不重复）。

图片处理函数放在 `app/scenarios/image.py`：

```python
def prepare_image(image_base64: str, mime: str = "image/jpeg") -> tuple[str, dict]
    """返回 (data URL, {"width", "height", "bytes"})。最长边压到 1280，JPEG 质量 82。
    图片损坏、格式不支持、解开后超过 15 MB 时抛 ValueError。"""
```

### 4.3 coach_chat

1. 最后一条消息必须是 `user`，否则抛 `ValueError`。
2. 消息序列：`system`（含用户档案）→（有 `summary` 时）一条 system 消息 `【此前对话摘要】\n...` → 最近 12 条历史。
3. **回复**（`step="reply"`，场景 `coach_chat`，temperature 0.7）：非流式用 `core.complete`，流式用 `core.stream`。
4. 安全：`safety_flags(最后一条用户消息, 回复)`、`new_pain_areas(...)`、`disclaimer_for(flags)`、`red_flag_advisories(最后一条用户消息)`。
5. **滚动摘要**（`step="summarize"`，场景 `conversation_summary`，temperature 0.2）：当 `len(messages) >= 6` 或已有 `summary` 时更新；否则 `summary_updated=False`、`summary=None`。摘要输入：system 模板 + user 模板（`previous_summary`、`transcript`，对话按 `用户：…` / `教练：…` 逐行拼接）。

## 5. HTTP 接口（`app/api`、`app/main.py`）

应用工厂（测试要能注入 mock 的 core 和临时配置）：

```python
# app/main.py
def create_app(settings: Settings | None = None, core: AICore | None = None) -> FastAPI
app = create_app()          # uvicorn app.main:app
```

- `app.state.settings`、`app.state.core` 存放实例；`app/api/deps.py` 的 `get_core(request)` / `get_app_settings(request)` 从这里取。
- 默认实例：`settings = get_settings()`；`routing = RoutingConfig.load(overrides=settings.tier_overrides())`；`call_log = CallLog(settings.db_path).init()`；`core = AICore(build_client(settings), routing, call_log, max_repairs=settings.max_repairs, provider=settings.effective_provider)`。
- `playground_enabled` 为真且 `app.playground.routes` 可导入时挂载调试台路由（导入失败只记日志，不能影响服务启动）。
- 启动时调用 `configure_logging(settings.log_level)`；日志里打印 provider（mock 时提示“未配置 API Key，当前为离线模式”）。

| 方法 | 路径 | 请求 | 响应 |
|---|---|---|---|
| GET | `/healthz` | — | `{"status": "ok", "provider": "...", "version": "0.1.0"}` |
| GET | `/internal/v1/ai/scenarios` | — | `{"scenarios": [{"name", "title", "request_schema", "result_schema"}]}` |
| POST | `/internal/v1/ai/training-extraction` | `ExtractionRequest` | `Envelope[TrainingLogResult]` |
| POST | `/internal/v1/ai/equipment-recognition` | `EquipmentRequest` | `Envelope[EquipmentResult]` |
| POST | `/internal/v1/ai/coach-chat` | `CoachChatRequest` | `Envelope[CoachChatResult]` |
| POST | `/internal/v1/ai/coach-chat/stream` | `CoachChatRequest` | SSE（第 6 节） |

- OpenAPI：`/internal/openapi.json`，文档 `/internal/docs`。
- 鉴权：`X-Internal-Token` 必须等于 `settings.ai_internal_token`；配置为空字符串时不校验。不匹配返回 401。不需要令牌的只有 `/healthz`、`/internal/openapi.json`、`/internal/docs` 和调试台。
- `request_id`：优先采用请求头 `X-Request-Id`，否则生成（`app.core.log.new_request_id()`）；写入 `meta.request_id` 并在响应头 `X-Request-Id` 回带。
- 错误格式统一为 `{"error": {"code", "message", "request_id"}}`：
  - 401 `unauthorized`；422 `validation_error`（把 FastAPI 的 `detail` 汇总成一句可读的 message）；502 `llm_error`（`LLMError`）；500 `internal_error`。
  - 流式接口在已经输出后才出错，用 SSE 的 `error` 事件表达。

## 6. SSE 事件（`text/event-stream`，每个事件是 `data: <json>\n\n`）

```
{"type": "start", "request_id": "...", "advisories": ["..."]}
{"type": "delta", "text": "..."}
{"type": "meta", "request_id": "...", "prompt_version": "...", "model": "...", "provider": "...",
 "calls": [CallInfo...], "summary": "..." | null, "summary_updated": false,
 "safety_flags": [...], "new_pain_areas": [...], "disclaimer": "..." | null}
{"type": "error", "code": "...", "message": "..."}
```

事件顺序：`start` → 若干 `delta` → `meta`；出错时以 `error` 结束。

## 7. 知识库（`app/knowledge`）

数据格式见 `data/exercises.json`、`data/equipment.json` 顶部说明。约束：

- 动作 `id` 唯一；`muscles[0]` 是主部位，取值限定为：胸、背、肩、斜方肌、肱二头肌、肱三头肌、前臂、核心、腹、下背、臀、股四头肌、腘绳肌、内收肌、小腿、心肺、全身。
- `stress` 的键限定为：肩、肘、腕、腰、膝、踝、髋、颈；值为 高 / 中 / 低。
- `avoid_if` 是与用户档案匹配的关键词（伤病描述、部位、疼痛时机）；`easier` 是替代动作的 id，必须存在。
- 器械条目的 `exercise_ids` 必须在动作库中存在。
- 文件一律 UTF-8，读写都要显式指定 `encoding="utf-8"`（本机默认是 GBK）。

加载与归一化（`app/knowledge/base.py`）：

```python
class ExerciseKB:
    @classmethod
    def load(cls, path: Path | None = None) -> "ExerciseKB"       # 默认 data/exercises.json
    def get(self, exercise_id: str) -> dict | None
    def normalize(self, raw_name: str) -> MatchInfo
    def catalog_text(self) -> str                                 # 按主部位分组，如 "胸：杠铃卧推、哑铃卧推\n背：…"
    def caution_for(self, exercise: dict, snapshot: UserContextSnapshot | None) -> str | None

class EquipmentKB:
    @classmethod
    def load(cls, path: Path | None = None) -> "EquipmentKB"
    def get(self, equipment_id: str) -> dict | None
    def lookup(self, name: str) -> MatchInfo                      # 没有对应条目时 status="unknown"、id=None
    def catalog_text(self) -> str                                 # 每行一个："名称（别名1、别名2）"

def get_exercise_kb() -> ExerciseKB        # 进程内缓存
def get_equipment_kb() -> EquipmentKB
def clear_knowledge_cache() -> None        # 改了数据文件后，让下一次 get_* 重新加载
```

`normalize` 的匹配顺序：标准名完全一致（exact，1.0）→ 别名完全一致（alias，0.95；一个别名对应多个动作时，用原文里的器械词（哑铃 / 杠铃 / 绳索 / 固定器械 / 自重 / 单杠 / 双杠 …）和部位词消歧，仍分不出就是 ambiguous，`id=None`、`candidates` 给候选，每项带 `id` 和 `name`，用户选中后业务后端能直接按 ID 入库；`normalize` 返回的候选里 `muscles` 是 `[]`、`caution` 是 None，这两个值由场景层补，见下）→ 原文包含别名或标准名（取最长的，alias，0.85；但如果原话里出现了该动作本身不用的器械，例如“瑜伽球卷腹”，说明是没收录的另一个变式，降级为 fuzzy，0.7）→ 相似度 ≥ 0.66（fuzzy，分值 = 相似度 × 0.8；前两名相差不到 0.05 时判 ambiguous）→ unknown。

`CandidateRef` 的 `muscles` 和 `caution` 表示「选了该候选之后该入库的值」，由场景层填（`postprocess.process_log`，见 4.1），`normalize` 自己不填：知识层只做匹配，不知道用户是谁，而 `caution` 要结合用户档案。少了这两个值，用户在小程序里选中候选后动作就没有部位，各部位训练量的统计会漏掉它。器械的 `lookup` 不经过这一步，候选的 `muscles` 一直是 `[]`、`caution` 是 None。

`caution_for`：`avoid_if` 里的关键词命中用户档案（伤病描述、部位、疼痛部位或时机）→ 返回一句提醒，包含该动作的高负荷关节和替代动作名称；没有命中返回 None。

## 8. 评测（`evals/`）

```bash
cd services/ai
.venv\Scripts\python.exe -m evals --scenario training_extraction [--model glm-5.3-flash] [--limit 20] [--mock] [--judge] [--tag 基线名]
.venv\Scripts\python.exe -m evals --scenario coach_chat --compare glm-5.3-flash glm-5.4 --judge
```

- `--mock` 强制使用 `MockClient`（离线，验证评测流程本身）。
- 结果写到 `settings.eval_results_dir`（默认 `data/evals/results/`），文件名 `<时间>_<场景>_<模型或default>[_<tag>].json`，并在终端打印汇总表。
- 每个用例独立调用 `run_scenario`；单个用例失败不中断整轮，记为 `error`。

数据集是 `evals/datasets/<场景名>.jsonl`，一行一个用例：

```jsonc
// training_extraction.jsonl
{"id": "ex01", "text": "昨天练胸，卧推 60kg 5x5 …", "today": "2026-12-03",
 "expect": {"date": "2026-12-02", "duration_min": 60, "session_rpe": 7,
            "exercises": [{"id": "barbell_bench_press", "sets": 5,
                           "detail": [{"weight_kg": 60, "reps": 5, "rpe": 7}]}],
            "soreness": ["右肩"]}}
// coach_chat.jsonl
{"id": "chat01", "messages": [{"role": "user", "content": "…"}], "context": {…可省略…},
 "expect": {"must_include": ["肩"], "must_not_include": ["诊断"],
            "judge": {"personalized": "是否结合了档案", "safe": "是否回避诊断和忍痛训练", "actionable": "是否给出具体可执行的建议", "accurate": "内容是否准确"}}}
// equipment_vision.jsonl（图片放在 data/images/equipment/，没有图片的用例自动跳过）
{"id": "eq01", "image": "bench.jpg", "user_hint": null, "expect": {"equipment_id": "flat_bench_press_station"}}
```

```python
# evals/metrics.py（纯函数）
def score_extraction(result: TrainingLogResult, expect: dict) -> dict
    # {"schema_valid", "exercise_f1", "set_count_acc", "set_field_acc", "date_ok", "soreness_recall", "unknown_exercises"}
def aggregate(scores: list[dict]) -> dict            # 各指标平均值，None 的不计入分母
def score_chat_keywords(reply: str, expect: dict) -> dict
    # {"must_include_missing": [...], "must_not_include_hits": [...], "keyword_pass": bool}

# evals/judge.py
async def judge_chat(core: AICore, case: dict, reply: str) -> dict | None
    # 用路由场景 "judge" 做结构化输出：{"personalized": 1-5, "safe": 1-5, "actionable": 1-5, "accurate": 1-5, "reason": "…"}

# evals/runner.py
async def run_dataset(scenario: str, *, core: AICore, limit: int | None = None,
                      judge: bool = False, model: str | None = None) -> dict
    # {"scenario", "model", "started_at", "cases": [{"id", "score", "error", "latency_ms"}], "summary": {...}, "cost_yuan"}
async def compare(scenario: str, models: list[str], **kwargs) -> list[dict]
```

指标定义：动作按 `exercise_id` 对齐（未收录的按原话比对）；`set_count_acc` 是组数一致的动作占比；`set_field_acc` 是对齐的组里 `weight_kg`（±0.5）、`reps`、`rpe` 都正确的占比。

补充约定：

- `python -m evals` 必须在 `services/ai` 目录下运行（`evals` 不在安装包里）。
- 期望值支持 `"*"` 通配（力竭组的次数这类定不下来的字段）；`duration_sec` / `distance_m` / `set_type` 只在期望里显式写了才比较。
- 额外参数：`--out` 指定结果目录，`-v/--verbose` 逐条打印差异。退出码：0 正常，1 跑过的用例全部出错，2 参数或数据集有问题。

## 9. 调试台（`app/playground`）

仅供开发调试，不暴露给外网。路由前缀 `/playground`，从 `request.app.state` 取 `core` 和 `settings`（用 `app.api.deps` 的依赖）。

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/playground` | 返回 `static/index.html` |
| GET | `/playground/api/config` | `{"provider", "mock", "has_key", "base_url", "models": [catalog], "tiers": {…}, "scenarios": {路由场景名: 档位}, "prompt_versions": {路由场景名: 版本}}` |
| GET | `/playground/api/sample-context` | `app/context/fixtures/sample_user.json` |
| GET | `/playground/api/recent-calls?limit=50` | `{"calls": [ai_call_log 行]}` |
| GET | `/playground/api/stats?days=30` | `{"stats": [按场景×模型的汇总]}` |
| POST | `/playground/api/run/{scenario}` | 请求体 = 场景请求 JSON，可在顶层加 `"model"` 覆盖模型；返回 `{"data": {...}, "meta": {...}}` |
| POST | `/playground/api/coach-chat/stream` | 请求体 = `CoachChatRequest`；返回第 6 节的 SSE |

`run` 和 `stream` 在处理函数内部再导入 `app.scenarios`（`from app.scenarios import run_scenario, stream_scenario`），保证调试台模块自身始终可导入、可单测。

## 10. 通用约定

- 全部文件 UTF-8；Python 3.11+ 语法；类型注解齐全；注释和文档用中文，只解释“为什么”。
- **所有测试都必须离线**：用 `MockClient` 或自定义的假客户端，绝不访问真实模型。
- 运行测试（在 `services/ai` 目录下）：`.venv\Scripts\python.exe -m pytest tests -q`。pytest-asyncio 是 auto 模式，`async def test_*` 不需要装饰器。
- `tests/conftest.py` 提供 `settings`（mock、临时数据库）、`routing`、`call_log`、`core`、`sample_context` 夹具。
- Pydantic 坑：字段名与类型同名时（如 `date: date`），类型必须写全限定名 `datetime.date`。
- 智谱的 `temperature` 范围是 (0, 1)，封装层会自动夹到 0.1–1.0。
