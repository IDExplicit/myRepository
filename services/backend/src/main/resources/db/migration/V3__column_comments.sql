-- V3：给已有表的每个字段补上中文注释（表注释在 V4）。
-- 起因：建表时为了同时兼容 H2（MySQL 模式）和 MySQL 8 没有写注释，在 Navicat 这类工具里只能看到英文名。
--
-- 写法说明：
-- - MySQL 没有「只改注释」的语句，改注释要把列的完整定义重写一遍（MODIFY COLUMN），所以下面每一条都照抄
--   V1、V2 里的定义，只在末尾加 COMMENT。定义部分不要顺手改：要改类型、长度请另写迁移脚本。
-- - 这种写法 H2 也认（已实测：可空性、默认值、索引都不变），两个库跑的是同一份脚本。
-- - 每个字段一条语句：H2 的 ALTER TABLE 一次只接受一个改动，不能像 MySQL 那样用逗号写一串。
-- - 主键列不重复写 PRIMARY KEY（MySQL 会报重复定义）；user_profile.user_id 原来靠 PRIMARY KEY 隐含非空，
--   这里显式写上 NOT NULL。
-- - 注释正文里不要出现单引号、反斜杠，也不要出现 Flyway 的花括号占位符（写在注释行里也会被替换）。
-- - 表和表之间没有建外键，注释里说的「对应 xxx.id」都只是逻辑上的指向。
-- 以后新表、新列直接在 CREATE TABLE / ADD COLUMN 里写 COMMENT，不必再回来补。

-- app_user
ALTER TABLE app_user
    MODIFY COLUMN id BIGINT AUTO_INCREMENT COMMENT '主键，自增。user_profile、injury_record、body_metric 等表里的 user_id 都指向它';
ALTER TABLE app_user
    MODIFY COLUMN openid VARCHAR(64) COMMENT '微信登录返回的 openid，首次微信登录时写入，之后不变，有唯一约束；开发者登录建的账号为 NULL';
ALTER TABLE app_user
    MODIFY COLUMN display_name VARCHAR(100) NOT NULL COMMENT '登录名，建号后不再改：微信账号固定是「微信用户」，开发者账号是登录时填的名字（没填就是「开发者」）。用户自己改的昵称在 user_profile.nickname';
ALTER TABLE app_user
    MODIFY COLUMN created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '建号时间，数据库自动填';
ALTER TABLE app_user
    MODIFY COLUMN updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '建号时由应用写入，之后不再更新（账号信息目前没有修改接口），也没有代码读它';

-- user_profile
ALTER TABLE user_profile
    MODIFY COLUMN user_id BIGINT NOT NULL COMMENT '主键，同时是所属用户的 app_user.id；一人只有一行';
ALTER TABLE user_profile
    MODIFY COLUMN nickname VARCHAR(100) COMMENT '用户自己填的称呼，自由文本，最长 100 字；没填为 NULL';
ALTER TABLE user_profile
    MODIFY COLUMN sex VARCHAR(10) COMMENT '性别：male、female、other；没填为 NULL';
ALTER TABLE user_profile
    MODIFY COLUMN birth_date DATE COMMENT '出生日期，YYYY-MM-DD，发给 AI 服务时换算成年龄；没填为 NULL';
ALTER TABLE user_profile
    MODIFY COLUMN goal VARCHAR(20) COMMENT '训练目标：增肌、减脂、力量、体能、体态改善；没填为 NULL';
ALTER TABLE user_profile
    MODIFY COLUMN experience_level VARCHAR(20) COMMENT '训练经验：新手、初级、中级、高级；没填为 NULL';
ALTER TABLE user_profile
    MODIFY COLUMN training_days_per_week INT COMMENT '每周训练几次，1–7 的整数；没填为 NULL';
ALTER TABLE user_profile
    MODIFY COLUMN session_length_min INT COMMENT '单次训练时长，单位分钟，15–600 的整数；没填为 NULL';
ALTER TABLE user_profile
    MODIFY COLUMN available_equipment TEXT COMMENT '可用器械，JSON 数组文本，每一项是一段文字，如 ["杠铃","哑铃"]；没填时是 NULL 或 []，读取时都当作没有';
ALTER TABLE user_profile
    MODIFY COLUMN preferences TEXT COMMENT '训练、饮食方面的偏好和禁忌，JSON 数组文本，每一项是一段文字，如 ["不想在练腿日做有氧"]；没填时是 NULL 或 []，读取时都当作没有';
ALTER TABLE user_profile
    MODIFY COLUMN updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '最后一次成功保存基础信息（PUT /me/profile）的时间，保存伤病、身体指标不会改它；表里没有 created_at，第一次保存时它就是创建时间';

-- injury_record
ALTER TABLE injury_record
    MODIFY COLUMN id BIGINT AUTO_INCREMENT COMMENT '主键，自增。每次保存伤病都会删光重插，所以 id 会变，接口也不返回它';
ALTER TABLE injury_record
    MODIFY COLUMN user_id BIGINT NOT NULL COMMENT '所属用户，对应 app_user.id';
ALTER TABLE injury_record
    MODIFY COLUMN area VARCHAR(50) NOT NULL COMMENT '伤病部位，自由文本，如「右肩」，最长 50 字。AI 服务把它和 description、medical_advice 拼成一段文本，去匹配动作库的伤病提醒关键词（命中的动作会附一句提醒，不会被剔除）；对话里还用它判断新提到的疼痛部位是否已在档案里';
ALTER TABLE injury_record
    MODIFY COLUMN description VARCHAR(200) NOT NULL COMMENT '伤病名称或说明，自由文本，如「肩峰撞击」，最长 200 字。和 area、medical_advice 一起参与 AI 服务的伤病提醒关键词匹配，关键词大多就是伤病名';
ALTER TABLE injury_record
    MODIFY COLUMN status VARCHAR(20) NOT NULL DEFAULT 'history' COMMENT '伤病状态：active=当前存在，history=既往。没填按 history。AI 服务只把它翻译成提示词里的标签，没有按它区别处理';
ALTER TABLE injury_record
    MODIFY COLUMN medical_advice VARCHAR(500) COMMENT '医嘱或禁忌，自由文本，最长 500 字，如「避免大幅外展」；小程序里不填时存 NULL。和 area、description 一起参与伤病提醒关键词匹配，也会带进给 AI 的提示词';
ALTER TABLE injury_record
    MODIFY COLUMN created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '这一行最近一次写入的时间（即最近一次保存伤病的时间），数据库自动填；不是伤病首次登记的时间';

-- body_metric
ALTER TABLE body_metric
    MODIFY COLUMN id BIGINT AUTO_INCREMENT COMMENT '主键，自增。同一天更正时旧行会被删掉、换一行新的，所以 id 会变，接口也不返回它';
ALTER TABLE body_metric
    MODIFY COLUMN user_id BIGINT NOT NULL COMMENT '所属用户，对应 app_user.id';
ALTER TABLE body_metric
    MODIFY COLUMN height_cm DECIMAL(5, 1) COMMENT '身高，单位厘米，大于 0 且不超过 300；这次没填为 NULL';
ALTER TABLE body_metric
    MODIFY COLUMN weight_kg DECIMAL(5, 2) COMMENT '体重，单位公斤，大于 0 且不超过 500；这次没填为 NULL';
ALTER TABLE body_metric
    MODIFY COLUMN body_fat_pct DECIMAL(4, 1) COMMENT '体脂率，单位是百分数（16.2 表示 16.2%），大于 0 且不超过 100；这次没填为 NULL';
ALTER TABLE body_metric
    MODIFY COLUMN measured_on DATE NOT NULL COMMENT '测量日期，YYYY-MM-DD，不能晚于今天；请求不传时按当天。读取时按它取最新一条';
ALTER TABLE body_metric
    MODIFY COLUMN created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '入库时间，数据库自动填';

-- training_session
ALTER TABLE training_session
    MODIFY COLUMN id BIGINT AUTO_INCREMENT COMMENT '主键，自增，即接口里的 /training/sessions/{id}。training_exercise.session_id 指向它';
ALTER TABLE training_session
    MODIFY COLUMN user_id BIGINT NOT NULL COMMENT '所属用户，对应 app_user.id';
ALTER TABLE training_session
    MODIFY COLUMN training_date DATE NOT NULL COMMENT '训练日期，YYYY-MM-DD。由 AI 服务的代码根据原话解析，解析不出时由用户在确认页手选，也可以改；列表按它筛选和排序';
ALTER TABLE training_session
    MODIFY COLUMN date_text VARCHAR(30) COMMENT '原话里关于日期或时段的说法，模型被要求照抄，如「昨天」「上周五」「晚上」。原话没提时按要求填 NULL，但模型偶尔会自己补一个，所以不保证是 NULL。只是留档：training_date 是代码解析或用户手选的，两者不一定对得上；入库后界面不再显示，接口仍返回';
ALTER TABLE training_session
    MODIFY COLUMN name VARCHAR(100) COMMENT '训练名称，AI 先起名（如「腿日」），用户可在确认页改；没有名称时为 NULL，界面显示「未命名训练」';
ALTER TABLE training_session
    MODIFY COLUMN duration_min INT COMMENT '整次训练时长，单位分钟，不能为负；没说为 NULL。整次只有一个计时动作时，代码会用它的时长推算';
ALTER TABLE training_session
    MODIFY COLUMN session_rpe DECIMAL(4, 1) COMMENT '整次训练的整体 RPE，1–10，一位小数；没填为 NULL。和每组各自的 rpe 没有关系';
ALTER TABLE training_session
    MODIFY COLUMN body_parts TEXT COMMENT '练到的部位，JSON 数组文本，如 ["胸","肩","肱三头肌"]，没有就是 []。模型自由输出，不是固定的枚举；确认页只能看，不能改';
ALTER TABLE training_session
    MODIFY COLUMN location VARCHAR(100) COMMENT '训练地点，自由文本，如「健身房」；没提为 NULL';
ALTER TABLE training_session
    MODIFY COLUMN note TEXT COMMENT '整次训练的备注，只能由用户在确认页填，AI 不产出；没填为 NULL';
ALTER TABLE training_session
    MODIFY COLUMN soreness TEXT COMMENT '练后酸痛或疼痛的部位，JSON 数组文本，没有就是 []。每一项是 {area, severity, note}：area 部位，severity 1–5，note 说明';
ALTER TABLE training_session
    MODIFY COLUMN energy INT COMMENT '练后精力自评，1–5 的整数，1 最疲惫、5 最充沛；没填为 NULL';
ALTER TABLE training_session
    MODIFY COLUMN sleep_hours DECIMAL(4, 1) COMMENT '睡眠时长，单位小时，0–24，一位小数；没填为 NULL';
ALTER TABLE training_session
    MODIFY COLUMN sleep_quality INT COMMENT '睡眠质量自评，1–5 的整数；没填为 NULL';
ALTER TABLE training_session
    MODIFY COLUMN feedback_notes TEXT COMMENT '身体反馈的文字备注（练后感受等），AI 抽取，用户可改；没填为 NULL';
ALTER TABLE training_session
    MODIFY COLUMN created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '入库时间，数据库自动填';
ALTER TABLE training_session
    MODIFY COLUMN updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '入库时由应用写入。记录没有修改接口，之后不会再变';

-- training_exercise
ALTER TABLE training_exercise
    MODIFY COLUMN id BIGINT AUTO_INCREMENT COMMENT '主键，自增，接口不返回。training_set.exercise_id 指向它';
ALTER TABLE training_exercise
    MODIFY COLUMN session_id BIGINT NOT NULL COMMENT '所属的训练，对应 training_session.id';
ALTER TABLE training_exercise
    MODIFY COLUMN order_no INT NOT NULL COMMENT '动作在这次训练里的顺序，从 0 起；界面显示时加 1';
ALTER TABLE training_exercise
    MODIFY COLUMN raw_name VARCHAR(100) NOT NULL COMMENT '用户原话里的动作名称，如「卧推」，最长 100 字。改名或手动添加的动作，就是用户输入的名称';
ALTER TABLE training_exercise
    MODIFY COLUMN exercise_id VARCHAR(64) COMMENT '匹配到的动作库动作 ID，英文下划线写法，如 barbell_bench_press（动作库在 AI 服务的 exercises.json）。未收录、有歧义没选、改名或手动添加时为 NULL';
ALTER TABLE training_exercise
    MODIFY COLUMN name VARCHAR(100) COMMENT '动作名称：匹配到动作库时是库里的标准名（原话「卧推」对应「杠铃卧推」），否则等于 raw_name';
ALTER TABLE training_exercise
    MODIFY COLUMN match_id VARCHAR(64) COMMENT '匹配到的动作库条目 ID，取自入库请求里的 match.id（用户没改动时就是 AI 服务返回的值），一般和 exercise_id 相同；没匹配到为 NULL';
ALTER TABLE training_exercise
    MODIFY COLUMN match_status VARCHAR(20) COMMENT '匹配状态：exact=原话就是标准名，alias=等于别名，或原话包含某个标准名或别名，fuzzy=近似匹配，ambiguous=多个候选分不出，unknown=动作库里没有。用户选了候选后仍是 ambiguous（没有「已确认」这个值）；改名、手动添加或点「都不是」后是 unknown';
ALTER TABLE training_exercise
    MODIFY COLUMN match_score DECIMAL(4, 2) COMMENT '匹配置信度，0–1，由 AI 服务的代码给出：exact 1，alias 0.95 或 0.85，fuzzy 约 0.53–0.8。unknown 是 0；改名、手动添加、点「都不是」后是 NULL。ambiguous 既不是空值也不是 0，带的是候选共用的分值（0.95、0.85 或 fuzzy 分值）';
ALTER TABLE training_exercise
    MODIFY COLUMN candidates TEXT COMMENT '有歧义时的候选动作，JSON 数组文本，如 [{"id":"cable_crossover","name":"绳索夹胸"}]；没有歧义为 []';
ALTER TABLE training_exercise
    MODIFY COLUMN muscles TEXT COMMENT '这个动作练到的部位，JSON 数组文本，第一个是主部位，如 ["胸","肱三头肌","三角肌前束"]，取自动作库。未收录、有歧义（选了候选也是空）、改名、手动添加时为 []，统计各部位训练量时会漏掉这些动作';
ALTER TABLE training_exercise
    MODIFY COLUMN caution TEXT COMMENT '结合用户档案（伤病记录和近 14 天的酸痛记录）给出的伤病提醒，AI 服务生成，用户不能改；没有命中为 NULL';
ALTER TABLE training_exercise
    MODIFY COLUMN note TEXT COMMENT '动作备注，如「与卧推超级组」；没写为 NULL';

-- training_set
ALTER TABLE training_set
    MODIFY COLUMN id BIGINT AUTO_INCREMENT COMMENT '主键，自增，接口不返回';
ALTER TABLE training_set
    MODIFY COLUMN exercise_id BIGINT NOT NULL COMMENT '这一组属于哪个动作，对应 training_exercise.id。注意不是动作库的 ID';
ALTER TABLE training_set
    MODIFY COLUMN order_no INT NOT NULL COMMENT '组在动作里的顺序，从 0 起；界面显示时加 1';
ALTER TABLE training_set
    MODIFY COLUMN weight_kg DECIMAL(6, 2) COMMENT '这一组的重量，单位公斤，不超过 9999.99，最多两位小数；没有外加重量或没记为 NULL';
ALTER TABLE training_set
    MODIFY COLUMN unit_converted BOOLEAN NOT NULL DEFAULT FALSE COMMENT '重量原本是磅、已被 AI 服务换算成公斤时为 true';
ALTER TABLE training_set
    MODIFY COLUMN reps INT COMMENT '次数，非负整数；没记，或者是计时、有氧组时为 NULL';
ALTER TABLE training_set
    MODIFY COLUMN rpe DECIMAL(3, 1) COMMENT '这一组的 RPE，1–10，一位小数；没填为 NULL。力竭组没写时由 AI 服务补 10';
ALTER TABLE training_set
    MODIFY COLUMN set_type VARCHAR(20) NOT NULL DEFAULT 'normal' COMMENT '组类型：normal 正式组、warmup 热身组、bodyweight 自重、dropset 递减组、failure 力竭组、timed 计时、distance 有氧距离';
ALTER TABLE training_set
    MODIFY COLUMN duration_sec INT COMMENT '这一组的时长，单位秒。按小程序的流程只有计时动作和有氧的用时有值，其余为 NULL（后端不强制）';
ALTER TABLE training_set
    MODIFY COLUMN distance_m INT COMMENT '这一组的距离，单位米。按小程序的流程只有有氧距离有值，其余为 NULL（后端不强制）';
ALTER TABLE training_set
    MODIFY COLUMN note TEXT COMMENT '组备注，AI 抽取；没写为 NULL。确认页只能看，不能改';

-- ai_call_log
ALTER TABLE ai_call_log
    MODIFY COLUMN id BIGINT AUTO_INCREMENT COMMENT '主键，自增。同一请求的多条按调用顺序插入';
ALTER TABLE ai_call_log
    MODIFY COLUMN request_id VARCHAR(64) NOT NULL COMMENT 'AI 服务回传的请求 ID，正常就是业务后端那次请求的 X-Request-Id，和 message.request_id 相同';
ALTER TABLE ai_call_log
    MODIFY COLUMN user_id BIGINT COMMENT '发起请求的登录用户，对应 app_user.id';
ALTER TABLE ai_call_log
    MODIFY COLUMN scenario VARCHAR(50) COMMENT '接口级场景名：training_extraction=训练记录抽取，equipment_recognition=器械识别（识别和个性化两步都是它），coach_chat=私教对话（生成摘要的那次也是它）';
ALTER TABLE ai_call_log
    MODIFY COLUMN step VARCHAR(50) COMMENT '场景里的步骤名：extract（抽取）、identify（识别）、personalize（个性化）、reply（回复）、summarize（生成摘要）；输出不合格后的修复调用是「步骤.repair1」（默认只修一次）';
ALTER TABLE ai_call_log
    MODIFY COLUMN model VARCHAR(100) COMMENT '请求用的模型名，如 glm-5.3-flashx';
ALTER TABLE ai_call_log
    MODIFY COLUMN tier VARCHAR(20) COMMENT '场景配置的模型档位：fast、strong、free_text、free_vision、vision；目前所有场景都是 fast';
ALTER TABLE ai_call_log
    MODIFY COLUMN prompt_version VARCHAR(50) COMMENT '这次调用用的提示词版本，如 training_extraction@v3';
ALTER TABLE ai_call_log
    MODIFY COLUMN attempt INT COMMENT '第几次尝试才成功，从 1 起，1 表示没有重试；失败的记录恒为 0';
ALTER TABLE ai_call_log
    MODIFY COLUMN status VARCHAR(20) COMMENT '调用结果：ok 或 error。ok 只表示模型调用成功，不代表输出通过了校验。主步骤（抽取、识别、回复）失败时后端拿不到 meta、不会入表，所以 error 只会是次要步骤（个性化、生成摘要）';
ALTER TABLE ai_call_log
    MODIFY COLUMN latency_ms INT COMMENT 'AI 服务侧测得的单次调用耗时（毫秒），含重试等待；error 记录为 NULL';
ALTER TABLE ai_call_log
    MODIFY COLUMN prompt_tokens INT COMMENT '输入 token 数，取自供应商返回的用量；流式调用拿不到用量时是按文本长度估的（表里区分不了），非流式拿不到时为 NULL';
ALTER TABLE ai_call_log
    MODIFY COLUMN completion_tokens INT COMMENT '输出 token 数，来源和规则同 prompt_tokens；思考型模型的这个数包含推理 token，会比正文长很多';
ALTER TABLE ai_call_log
    MODIFY COLUMN cost_yuan DECIMAL(10, 6) COMMENT '估算费用，人民币元 = (输入 token × 输入单价 + 输出 token × 输出单价) ÷ 1000000，单价按 AI 服务 models.yaml 里写的元/百万 token；免费模型为 0，error 记录或算不出来时为 NULL';
ALTER TABLE ai_call_log
    MODIFY COLUMN error TEXT COMMENT '失败原因，只有 error 记录有值：模型调用失败（超时、限流等）、余额不足（智谱错误码 1113）、用量达到上限等';
ALTER TABLE ai_call_log
    MODIFY COLUMN created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '入库时间（收到 AI 服务响应之后），数据库自动填';

-- conversation
ALTER TABLE conversation
    MODIFY COLUMN id BIGINT AUTO_INCREMENT COMMENT '主键，自增';
ALTER TABLE conversation
    MODIFY COLUMN user_id BIGINT NOT NULL COMMENT '会话属于哪个用户，对应 app_user.id';
ALTER TABLE conversation
    MODIFY COLUMN title VARCHAR(100) COMMENT '会话标题：第一条用户消息的前 20 个字，写入后不再变；会话里还没有用户消息时为 NULL';
ALTER TABLE conversation
    MODIFY COLUMN summary TEXT COMMENT '更早对话的滚动摘要，由 AI 服务生成，提示词要求不超过 150 字但代码不校验长度；每次请求回传给 AI 服务，新会话或消息还少时为 NULL。接口不返回这一列';
ALTER TABLE conversation
    MODIFY COLUMN created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间，数据库自动填';
ALTER TABLE conversation
    MODIFY COLUMN updated_at DATETIME COMMENT '最近活动时间，会话列表按它倒序。发消息时先写成收到消息的时间，这一轮处理完（回复和摘要都生成完）后改成那个时间；NULL 表示新建后还没用过';

-- message
ALTER TABLE message
    MODIFY COLUMN id BIGINT AUTO_INCREMENT COMMENT '主键，自增。会话内按 id 升序就是时间顺序';
ALTER TABLE message
    MODIFY COLUMN conversation_id BIGINT NOT NULL COMMENT '属于哪个会话，对应 conversation.id；删除会话时消息一起删除';
ALTER TABLE message
    MODIFY COLUMN role VARCHAR(20) NOT NULL COMMENT '说话的一方：user（用户）或 assistant（AI 私教）';
ALTER TABLE message
    MODIFY COLUMN content TEXT NOT NULL COMMENT '消息正文。用户消息是原话，去掉首尾空白，最长 4000 字；助手消息是 Markdown，前端渲染后显示';
ALTER TABLE message
    MODIFY COLUMN safety_flags TEXT COMMENT '这一轮命中的安全标记，JSON 数组文本，如 ["pain_or_injury_mentioned","medical_topic"]：pain_or_injury_mentioned=提到疼痛或伤情，medical_topic=提到用药、就医等医疗话题。AI 服务把用户这一句和助手回复合起来按关键词判定，所以只有用户提到也会标记；用户消息恒为 []';
ALTER TABLE message
    MODIFY COLUMN disclaimer TEXT COMMENT '免责声明：这一轮命中安全标记时由 AI 服务附带在回复里的固定文案（一般性健身建议，不构成医疗诊断）；用户消息为 NULL';
ALTER TABLE message
    MODIFY COLUMN request_id VARCHAR(64) COMMENT '产生这条消息的那次请求的 X-Request-Id，同一轮的用户消息和助手消息相同，用它关联后端日志和 ai_call_log';
ALTER TABLE message
    MODIFY COLUMN created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '入库时间，数据库自动填';
