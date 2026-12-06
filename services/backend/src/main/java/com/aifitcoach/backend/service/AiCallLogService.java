package com.aifitcoach.backend.service;

import com.aifitcoach.backend.client.model.CallInfo1;
import com.aifitcoach.backend.client.model.RunMeta1;
import com.aifitcoach.backend.config.RequestContext;
import com.aifitcoach.backend.entity.AiCallLog;
import com.aifitcoach.backend.mapper.AiCallLogMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 把 AI 服务响应 meta.calls（每次模型调用的摘要）落进 ai_call_log。
 * 这是成本与效果复盘的数据来源；记录失败不能影响主流程，只打日志。
 */
@Service
public class AiCallLogService {

    private static final Logger log = LoggerFactory.getLogger(AiCallLogService.class);

    private final AiCallLogMapper mapper;

    public AiCallLogService(AiCallLogMapper mapper) {
        this.mapper = mapper;
    }

    public void record(Long userId, RunMeta1 meta) {
        if (meta == null) {
            return;
        }
        record(userId, meta.getRequestId(), meta.getScenario(), meta.getCalls());
    }

    /** 流式对话没有 RunMeta 对象，只有 meta 事件里解析出来的这几个字段 */
    public void record(Long userId, String requestId, String scenario, List<CallInfo1> calls) {
        if (calls == null || calls.isEmpty()) {
            return;
        }
        try {
            for (CallInfo1 call : calls) {
                AiCallLog row = new AiCallLog();
                // request_id 列非空；上游没带时退回本次请求的 ID，免得整条记账因为约束失败被丢掉
                row.setRequestId(requestId == null || requestId.isBlank() ? RequestContext.requestId() : requestId);
                row.setUserId(userId);
                row.setScenario(scenario);
                row.setStep(call.getStep());
                row.setModel(call.getModel());
                row.setTier(call.getTier());
                row.setPromptVersion(call.getPromptVersion());
                row.setAttempt(call.getAttempt());
                row.setStatus(call.getStatus());
                row.setLatencyMs(call.getLatencyMs());
                row.setPromptTokens(call.getPromptTokens());
                row.setCompletionTokens(call.getCompletionTokens());
                row.setCostYuan(call.getCostYuan());
                row.setError(call.getError());
                mapper.insert(row);
            }
        } catch (Exception e) {
            log.warn("ai_call_log 写入失败：{}", e.getMessage());
        }
    }
}
