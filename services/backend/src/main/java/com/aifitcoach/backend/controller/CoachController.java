package com.aifitcoach.backend.controller;

import com.aifitcoach.backend.config.RequestContext;
import com.aifitcoach.backend.dto.CoachEvent;
import com.aifitcoach.backend.dto.ConversationDto;
import com.aifitcoach.backend.dto.ConversationListDto;
import com.aifitcoach.backend.dto.MessageListDto;
import com.aifitcoach.backend.dto.SendMessageRequest;
import com.aifitcoach.backend.service.AiQuotaService;
import com.aifitcoach.backend.service.CoachService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

@RestController
@RequestMapping("/api/v1/coach")
public class CoachController {

    private static final Logger log = LoggerFactory.getLogger(CoachController.class);

    private final CoachService coachService;
    private final AiQuotaService aiQuotaService;
    /** 和普通接口用同一个 mapper：SSE 里的时间格式要和 GET 接口一致 */
    private final ObjectMapper objectMapper;

    public CoachController(CoachService coachService, AiQuotaService aiQuotaService, ObjectMapper objectMapper) {
        this.coachService = coachService;
        this.aiQuotaService = aiQuotaService;
        this.objectMapper = objectMapper;
    }

    @GetMapping("/conversations")
    public ConversationListDto list() {
        return new ConversationListDto(coachService.list(RequestContext.requireUserId()));
    }

    @PostMapping("/conversations")
    public ResponseEntity<ConversationDto> create() {
        return ResponseEntity.status(HttpStatus.CREATED).body(coachService.create(RequestContext.requireUserId()));
    }

    /** 不是自己的会话返回 404 */
    @DeleteMapping("/conversations/{id}")
    // 没有返回值的方法 springdoc 默认写成 200；契约里是 204，显式标出来
    @ApiResponse(responseCode = "204", description = "已删除，没有响应体")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        coachService.delete(RequestContext.requireUserId(), id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/conversations/{id}/messages")
    public MessageListDto messages(@PathVariable Long id) {
        return new MessageListDto(coachService.messages(RequestContext.requireUserId(), id));
    }

    /**
     * 发一句话，流式接收回复（SSE）。
     * 会话不存在（404）、每日 AI 限额已到上限（429）这类错误要在响应头定成 text/event-stream 之前拦下来，
     * 才能按普通 HTTP 错误返回；之后响应已经开始写，剩下的失败只能用 error 事件表达。
     * 同步写在请求线程上，所以一个进行中的回复占一个连接线程（量小，够用；上异步要多一个线程和一套超时）。
     */
    @PostMapping("/conversations/{id}/messages")
    public void send(@PathVariable Long id,
                     @Valid @RequestBody SendMessageRequest request,
                     HttpServletResponse response) throws IOException {
        Long userId = RequestContext.requireUserId();
        coachService.requireOwned(userId, id);
        // 每日 AI 限额也要在流开始之前扣：CoachService.send 执行时响应头已经定成 SSE，到那时超限只能写成 error 事件。
        // 排在归属校验之后：不是自己的会话返回 404，不消耗这个用户的额度
        aiQuotaService.consume(userId);
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType("text/event-stream;charset=UTF-8");
        // no-cache 防止代理缓存；X-Accel-Buffering 关掉 Nginx 缓冲，否则前端收不到逐字输出
        response.setHeader("Cache-Control", "no-cache");
        response.setHeader("X-Accel-Buffering", "no");

        SseWriter sink = new SseWriter(response.getOutputStream(), objectMapper);
        try {
            coachService.send(userId, id, request.content(), sink);
        } catch (ClientDisconnectedException e) {
            // 用户已经关掉页面：回复不用再写了。上游连接在 sink 抛异常时已经断开
            log.debug("客户端在流式回复结束前断开：{}", e.getMessage());
        } catch (Exception e) {
            log.error("流式对话未处理异常", e);
            sink.writeQuietly(CoachEvent.error("internal_error", "服务器内部错误，请稍后再试"));
        }
    }

    /** 写不出去（客户端断开）时抛它：业务代码不需要知道这件事，控制器要 */
    static final class ClientDisconnectedException extends RuntimeException {
        ClientDisconnectedException(IOException cause) {
            super(cause.getMessage(), cause);
        }
    }

    /** 把一个事件写成一行 data: <json> 并立刻 flush，前端才能边生成边显示 */
    private static final class SseWriter implements Consumer<CoachEvent> {
        private final OutputStream out;
        private final ObjectMapper objectMapper;

        private SseWriter(OutputStream out, ObjectMapper objectMapper) {
            this.out = out;
            this.objectMapper = objectMapper;
        }

        @Override
        public void accept(CoachEvent event) {
            String json;
            try {
                json = objectMapper.writeValueAsString(event);
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("SSE 事件序列化失败", e);
            }
            try {
                // JSON 里的换行已经被转义，一个事件一定是单行，用空行分帧
                out.write(("data: " + json + "\n\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
            } catch (IOException e) {
                throw new ClientDisconnectedException(e);
            }
        }

        /** 收尾用：这时再写不出去也没有下一步了 */
        void writeQuietly(CoachEvent event) {
            try {
                accept(event);
            } catch (RuntimeException e) {
                log.debug("错误事件没能写给客户端：{}", e.getMessage());
            }
        }
    }
}
