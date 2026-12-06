-- V5：更新 training_exercise 里三列的注释：candidates、muscles、caution。
-- 起因：AI 服务的动作匹配变了。有歧义（ambiguous）时，每个候选现在带着「选中它之后该入库的」muscles 和 caution，
-- 用户在小程序里选中候选后，前端把这两项填进动作本体再入库。V3 的注释是按旧行为写的
-- （候选只有 id 和 name、选了候选 muscles 也是空），不再准确。
-- V1–V4 已经应用在服务器的库上，Flyway 不允许修改已执行过的脚本（校验和会变），所以另起一版，不要回头改 V3。
--
-- 写法和 V3__column_comments.sql 相同：
-- - 每个字段一条 ALTER TABLE … MODIFY COLUMN：MySQL 没有「只改注释」的语句，要把列的完整定义重写一遍。
--   下面照抄 V1 里的定义（三列都是 TEXT），只改注释；要改类型、长度请另写迁移脚本。
-- - H2（MySQL 模式）也认这种写法，两个库跑的是同一份脚本。H2 的 ALTER TABLE 一次只接受一个改动，
--   不能像 MySQL 那样用逗号写一串。
-- - 注释正文里不要出现单引号、反斜杠，也不要出现 Flyway 的花括号占位符。

-- training_exercise
ALTER TABLE training_exercise
    MODIFY COLUMN candidates TEXT COMMENT '有歧义时的候选动作，JSON 数组文本，没有歧义为 []。每一项是 {id, name, muscles, caution}，如 [{"id":"dumbbell_flye","name":"哑铃飞鸟","muscles":["胸"],"caution":"你的档案提到「肩峰撞击」，哑铃飞鸟对肩有一定负荷，注意动作幅度；如有不适可换成坐姿推胸器。"}]。muscles 和 caution 是选中这个候选之后该入库的值（动作库里的部位、结合用户档案给出的伤病提醒），用户选中后由前端填进这个动作的 muscles 和 caution。2026-12-06 之前入库的旧记录里每一项只有 id 和 name，没有这两个字段';
ALTER TABLE training_exercise
    MODIFY COLUMN muscles TEXT COMMENT '这个动作练到的部位，JSON 数组文本，第一个是主部位，如 ["胸","肱三头肌","三角肌前束"]，取自动作库。未收录、有歧义但没选、改名、手动添加时为 []，统计各部位训练量时会漏掉这些动作';
ALTER TABLE training_exercise
    MODIFY COLUMN caution TEXT COMMENT '结合用户档案（伤病记录和近 14 天的酸痛记录）给出的伤病提醒，AI 服务生成，用户不能改；没有命中为 NULL。有歧义时每个候选各带一份（见 candidates），选了谁就用谁的';
