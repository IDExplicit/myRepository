# contracts

服务间契约。这里的文件都由 `tools/export_contracts.py` 从代码导出，不要手工修改。

| 文件 | 内容 | 使用方 |
|---|---|---|
| `ai-service.openapi.json` | AI 服务的内部接口（`/internal/v1/ai/*`、`/healthz`） | Java 业务后端，用它生成 HTTP 客户端 |
| `user-context.schema.json` | 用户上下文快照的结构 | Java 按它组装每次 AI 请求里的 `context` 字段 |

## 重新导出

在项目根目录执行：

```bat
services\ai\.venv\Scripts\python.exe tools\export_contracts.py
```

接口或数据结构有变化时，先导出、再提交，保证契约和代码一致。
