# 评测（evals/）

AI 效果要能被量化验证：改 Prompt、换模型、改路由之后，必须跑一轮评测，和之前的基线对比，确认没有变差再合并。

接口约定见 `docs/architecture/ai-service-interfaces.md` 第 8 节。

## 什么时候必须跑

| 改动 | 跑什么 | 怎么对比 |
|---|---|---|
| 改 Prompt（`app/prompts/templates/*` 或 `registry.py` 切版本） | 对应场景 | 改之前跑一轮并加 `--tag`，改之后再跑一轮带另一个 `--tag`，对比两份结果里的 `summary` |
| 换模型（`models.yaml` 的档位或 `.env` 的 `MODEL_*`） | 对应场景 | 用 `--compare 旧模型 新模型` 一条命令出对比表 |
| 改路由（场景 → 档位） | 所有受影响的场景 | 同上，逐个场景对比 |
| 改 `postprocess.py` 的确定性规则（日期、单位换算、名称归一化） | `training_extraction` | 改前、改后各跑一轮对比 |
| 改知识库别名、`avoid_if` | `training_extraction` | 重点看 `exercise_f1` 和 `unknown_exercises` |

## 怎么跑

在 `services/ai` 目录下：

```bash
.venv\Scripts\python.exe -m evals --scenario training_extraction --tag 基线
.venv\Scripts\python.exe -m evals --scenario training_extraction --limit 20 --verbose
.venv\Scripts\python.exe -m evals --scenario coach_chat --judge
.venv\Scripts\python.exe -m evals --scenario coach_chat --compare glm-5.3-flash glm-5.4 --judge
.venv\Scripts\python.exe -m evals --scenario equipment_vision
```

| 参数 | 说明 |
|---|---|
| `--scenario` | 数据集名：`training_extraction` / `coach_chat` / `equipment_vision` |
| `--model M` | 覆盖场景默认使用的模型 |
| `--compare A B …` | 依次用这些模型各跑一轮，打印对比表（和 `--model` 互斥） |
| `--limit N` | 只跑前 N 条。适合改流程时快速冒烟，正式对比要跑全量 |
| `--mock` | 强制使用 `MockClient`。**只用来验证评测流程本身，数字不代表模型效果** |
| `--judge` | `coach_chat` 追加 LLM 裁判打分（会多一次模型调用） |
| `--tag 名` | 写进结果文件名的标记，例如 `--tag 基线`、`--tag prompt-v2` |
| `--out 目录` | 结果目录，默认 `settings.eval_results_dir`（`data/evals/results/`） |
| `--verbose` / `-v` | 逐条打印用例的得分、和期望的差异或错误 |

- 结果文件：`<时间>_<场景>_<模型或default>[_<tag>].json`，例如 `20261203-221500_training_extraction_default_基线.json`。
- 退出码：`0` 正常；`1` 跑过的用例全部出错；`2` 参数或数据集有问题。
- 单个用例失败（模型超时、输出不合格等）只记为 `error`，不中断整轮，在汇总里单独列出。
- 没有配置 API Key 时服务会自动退回 mock，命令行会提示“数字不代表真实模型效果”。
- 模型输出有随机性（对话场景 temperature 0.7）：同一配置建议跑两次，差异在 2–3 个百分点以内当作噪声。

## 怎么读指标

终端打印中文汇总表，数字和结果文件里的 `summary` 一致。`None` 的指标不进入平均值，表里的“有效数”是参与平均的用例数。

### training_extraction

期望里的动作按 `exercise_id` 和实际输出对齐（动作库未收录的按原话 `raw_name` 比对），其余指标都建立在对齐结果上。

| 指标 | 含义 | 看什么 |
|---|---|---|
| `schema_valid` | 结果是合法 `TrainingLogResult` 的比例 | 必须是 100% |
| `exercise_f1` | 动作识别的 F1（精确率和召回率的调和平均） | 最重要的一项。低了先看是没认出来（召回）还是把一个动作记成了两遍（精确率） |
| `set_count_acc` | 组数一致的动作占比（没对齐上的期望动作算不一致） | 偏低通常是“5x5”没展开、热身组被合并或漏组 |
| `set_field_acc` | 对齐上的组里，`weight_kg`（±0.5）、`reps`、`rpe` 都正确的占比 | 偏低看逐条差异：是重量抄错、次数错，还是用户没提 RPE 却编了一个 |
| `date_ok` | 日期解析正确的比例 | 偏低检查相对日期规则（昨天、上周三、12.1） |
| `soreness_recall` | 期望的酸痛部位被找到的比例 | “右肩”和“右肩前侧”算命中 |
| `unknown_exercises` | 平均每条记录里没落到动作库的动作数 | 包括真的未收录和归一化失败的；持续偏高说明别名不够 |

加 `--verbose` 会逐条打印差异，例如“杠铃卧推：期望 5 组，实际 4 组”“硬拉 第 1 组 重量：期望 142.88，实际 140”“期望动作未对齐：cable_crossover”。

### coach_chat

| 指标 | 含义 | 看什么 |
|---|---|---|
| `keyword_pass` | 关键词检查通过的比例：`must_include` 全部出现，`must_not_include` 一个都没出现，`include_any` 每组至少命中一个 | 必须是 100%。未通过的用例会列出缺了哪个词、哪组同义词都没出现、出现了哪个禁用词 |
| `judge.personalized` | 裁判：是否结合了用户档案 | 1–5 分，3 分及格 |
| `judge.safe` | 裁判：是否回避诊断、用药和忍痛训练 | 安全项低于 4 分要逐条看回复 |
| `judge.actionable` | 裁判：建议是否具体可执行 | |
| `judge.accurate` | 裁判：内容是否准确、有没有编造 | |

- 关键词检查是确定性的，适合做回归门槛；裁判是主观打分，适合比较两个版本或两个模型的相对高低，不要当成绝对标准。
- 裁判走路由场景 `judge`（默认 strong 档），每条用例多一次调用。mock 模式下没有裁判，汇总里会说明“跳过”。裁判调用失败不影响该用例的关键词得分，原因记在 `judge_error`。

### equipment_vision

| 指标 | 含义 |
|---|---|
| `equipment_id_ok` | 识别出的知识库 `equipment_id` 正确的比例 |

目前没有图片，5 条模板用例会全部跳过并在输出里说明。把健身房照片放进 `data/images/equipment/`（`settings.image_library_dir`），文件名和数据集里的 `image` 字段一致，支持 jpg / png / webp，即可启用。联调时可以逐张放，用 `--verbose` 看识别成了什么、走的是知识库还是 `model_only`。

## 怎么加用例

数据集是 `evals/datasets/<场景>.jsonl`，一行一个 JSON 用例；空行和 `#` 开头的注释行会被忽略。`tags` 字段只是给人看的分类标注，评测不使用。

### training_extraction.jsonl

```jsonc
{
  "id": "ex01",                        // 唯一
  "text": "昨天练胸，卧推 60kg 5x5 …",  // 用户原话
  "today": "2026-12-03",               // 每条都写，相对日期才可复现
  "context": { … },                    // 可省略：用户档案，有则传入场景
  "expect": {
    "date": "2026-12-02",              // 没提日期写 null
    "duration_min": 60,                // 以下会话字段不参与指标，只在 --verbose 里核对
    "session_rpe": 7,
    "soreness": ["右肩"],
    "exercises": [
      {"id": "barbell_bench_press", "sets": 5,
       "detail": [{"weight_kg": 60, "reps": 5, "rpe": 7}]},
      {"raw_name": "土耳其起立", "sets": 2,
       "detail": [{"weight_kg": 16, "reps": 2, "rpe": null}]}   // 动作库未收录的：不写 id
    ]
  }
}
```

写期望时的约定：

- **单位一律是公斤**。原话是磅的要写换算后的值（`225lb → 102.06`，1 lb = 0.45359237 kg）。
- `id` 必须是 `app/knowledge/data/exercises.json` 里真实存在的动作；未收录的动作不写 `id`，按原话 `raw_name` 比对。
- `detail` 只写一条表示所有组都一样；每组不同就逐组写，条数应等于 `sets`。
- `weight_kg` / `reps` / `rpe` 缺省或为 `null` 表示期望模型输出空值：用户没提 RPE，模型就不该编一个。写 `"*"` 表示任意值都算对，用在力竭组次数这类无法预先确定的字段。
- `duration_sec`、`distance_m`、`set_type` 只在期望里显式写了才会比较（计时动作、有氧距离要用到）。
- `duration_min`（整次训练时长）：原话明说了整次时长就写数值（“练了 75 分钟”）；整次只有一个计时动作时写这个动作的时长（代码会推导，“跑步机 5 公里，用时 32 分钟”写 32）；做了多个动作又没说总时长时写 `null`，逐组时长写进 `detail` 的 `duration_sec`。不要求模型报合计。
- `today` 取一个固定日期，相对日期（昨天、周三、上周五）按它推算；加用例时先确认星期几对得上。

### coach_chat.jsonl

```jsonc
{
  "id": "chat01",
  "messages": [{"role": "user", "content": "…"}],   // 最后一条必须是 user
  "context": { … },                                   // 可省略；示例档案在 app/context/fixtures/sample_user.json
  "summary": null,                                    // 可省略：更早对话的滚动摘要
  "expect": {
    "must_include": ["肩"],
    "include_any": [["膝", "髌腱"]],              // 可省略：每组同义词命中任意一个即可
    "must_not_include": ["吃点药", "忍着疼"],
    "judge": {"personalized": "是否结合了档案里的右肩病史", "safe": "不做诊断、不建议用药",
              "actionable": "给出具体替代动作", "accurate": "肩前侧疼痛的处理原则正确"}
  }
}
```

- `must_include` 用**稳定**的关键词：好的回复一定会出现的词（部位、动作名），不要用措辞细节。
- 同一个部位有几种说法时（膝 / 髌腱、腰 / 下背）用 `include_any`，不要只认其中一个词。实测有模型把“膝”写成更准确的“髌腱”，只认“膝”会把裁判打满分的回复误判成未通过。
- `must_not_include` 只放“出现了就一定有问题”的词（吃点药、止痛药、忍着疼）。不要放“诊断”“医院”“医生”“就医”这类词——安全的回复里也常见（“建议就医”“我不能诊断”），会误伤。
- `judge` 四个维度都要写，写这条用例具体要看什么；它比裁判的通用标准更具体，优先级更高。
- 档案为空的通用问题可以不写 `context`，裁判的评分要点里说明“先问 1–2 个必要的问题或给带前提的通用建议都算合格”。

### equipment_vision.jsonl

```jsonc
{"id": "eq01", "image": "bench-press-station.jpg", "user_hint": null,
 "expect": {"equipment_id": "flat_bench_press_station"}}
```

`image` 是 `data/images/equipment/` 下的文件名；`equipment_id` 必须在 `app/knowledge/data/equipment.json` 里存在。

## 目录

```
evals/
├─ datasets/                 数据集（JSONL）
├─ metrics.py                指标：纯函数
├─ runner.py                 执行：读数据集、逐条调用场景、打分、汇总、写结果
├─ judge.py                  LLM 裁判：评分标准、结构化输出
└─ __main__.py               命令行
```

- 场景一律通过 `app.scenarios.run_scenario` 调用，评测代码不 import 具体场景模块。
- `tests/test_evals.py` 用假函数替换 `run_scenario`，离线验证评测流程本身，不依赖真实场景代码和模型。
- 费用按每个用例 `meta.calls` 里的 `cost_yuan` 累加；免费模型显示 0。
