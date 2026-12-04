# 业务后端（services/backend）

**P1 创建，目前为空。** AI 服务（`services/ai`）先行，这里随后接入。

## 计划内容

- 技术栈：Spring Boot 3.x、JDK 17、MyBatis-Plus、Flyway、Spring Validation、Lombok。
- 数据：MySQL 8.0 存业务数据，Redis 存会话。
- 职责：
  - 微信登录：`wx.login` 的 code 换 openid，签发会话。
  - 用户档案、训练日志、体态评估、饮食记录、训练计划、对话历史的接口与落库。
  - 组装用户上下文快照（按 `contracts/user-context.schema.json`），随每次 AI 请求传给 AI 服务。
  - 调用 AI 服务并落 `ai_call_log`（模型、Prompt 版本、token、费用）。
- 对接 AI 服务：
  - 按 `contracts/ai-service.openapi.json` 生成客户端。
  - 请求头带 `X-Internal-Token`，并透传 `X-Request-Id`，方便两边日志对得上。
- 核心表：`user`、`user_profile`、`body_metric`、`injury_record`、`exercise`、`training_session`、`training_set`、`diet_record`、`assessment`、`training_plan`、`plan_version`、`conversation`、`message`、`ai_call_log`、`async_task`。

## 开始之前

- 确认命令行 `java -version` 是 17（目前 PATH 里 Java 8 排在前面，见[本地开发手册](../../docs/runbooks/local-dev.md)）。
- 安装 Docker Desktop（需要 WSL2），用来启动 MySQL 和 Redis。
