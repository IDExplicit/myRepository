-- V4（H2 版）：给已有的表补上表注释。字段注释在 V3。
--
-- 表注释的写法两种数据库不一样：MySQL 是 ALTER TABLE … COMMENT，H2 是 COMMENT ON TABLE，
-- 而 db/migration 里的公共脚本必须两边都能跑，所以拆成两份：这一份给 H2，
-- db/migration-mysql/V4__table_comments.sql 给 MySQL，正文相同，改的时候两份一起改。
-- 哪个环境用哪一份，见 application.yml 和 application-mysql.yml 里的 spring.flyway.locations。
-- 以后新表直接在建表语句末尾写 COMMENT（两种数据库都认），不必再来补。
-- 注释正文里不要出现单引号、反斜杠，也不要出现 Flyway 的花括号占位符。

COMMENT ON TABLE app_user IS '登录身份，一行一个账号。微信账号按 openid 区分；开发者登录建的账号 openid 为空，按 display_name 复用。用户自己填的档案在 user_profile';
COMMENT ON TABLE user_profile IS '用户的训练档案，和 app_user 一对一，在第一次保存基础信息（PUT /me/profile）时创建，只保存伤病或身体指标不会创建这一行。每次调 AI 服务都会把它组装成快照带过去';
COMMENT ON TABLE injury_record IS '伤病记录，一个用户多条。每次保存都是整体替换：先删掉该用户的全部记录，再按提交的顺序重新插入';
COMMENT ON TABLE body_metric IS '身体指标，一次测量一条，一个用户多条。读取时只取测量日期最新的一条；同一天再记会整条替换，保存时身高、体重、体脂率至少填一项';
COMMENT ON TABLE training_session IS '一次训练：日期、名称、时长、整体 RPE、练到的部位和练后感受。里面的动作在 training_exercise，每个动作的组在 training_set。只能整条删除，没有修改接口';
COMMENT ON TABLE training_exercise IS '一次训练里的一个动作：原话名称、匹配到的动作库动作和匹配信息，以及抽取时的部位和伤病提醒。它的组在 training_set';
COMMENT ON TABLE training_set IS '一个动作里的一组：重量、次数、RPE、组类型，以及计时或有氧的时长、距离';
COMMENT ON TABLE ai_call_log IS '模型调用记账。每次请求调完 AI 服务，把响应里 meta.calls 的每一次模型调用记成一行。没有任何接口或业务代码读这张表，只用来人工查用量和费用';
COMMENT ON TABLE conversation IS '私教对话的会话。只存归属、标题、滚动摘要和时间，消息正文在 message 表';
COMMENT ON TABLE message IS '私教对话会话里的一条消息（用户说的，或 AI 私教回复的）';
