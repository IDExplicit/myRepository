package com.aifitcoach.backend.service;

import com.aifitcoach.backend.client.AiServiceClient;
import com.aifitcoach.backend.client.AiStreamEvent;
import com.aifitcoach.backend.client.AiStreamMeta;
import com.aifitcoach.backend.client.model.ChatMessage1;
import com.aifitcoach.backend.client.model.CoachChatRequest;
import com.aifitcoach.backend.config.Json;
import com.aifitcoach.backend.config.RequestContext;
import com.aifitcoach.backend.dto.CoachEvent;
import com.aifitcoach.backend.dto.ConversationDto;
import com.aifitcoach.backend.dto.MessageDto;
import com.aifitcoach.backend.entity.Conversation;
import com.aifitcoach.backend.entity.ConversationMessage;
import com.aifitcoach.backend.error.AiServiceException;
import com.aifitcoach.backend.error.AiServiceTimeoutException;
import com.aifitcoach.backend.error.NotFoundException;
import com.aifitcoach.backend.mapper.ConversationMapper;
import com.aifitcoach.backend.mapper.ConversationMessageMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * 私教对话。AI 服务不保存对话：每次请求由这里把档案快照、滚动摘要和最近若干条消息一起发给它，
 * 回复和历史记录都落在业务后端。
 * send 在请求线程里边读上游的流边往 sink 推事件：校验失败（404）在写出任何事件之前抛出；
 * 之后上游怎么失败都只转成 error 事件，已经入库的用户消息不动（见 app-api.md）。
 */
@Service
public class CoachService {

    private static final Logger log = LoggerFactory.getLogger(CoachService.class);

    static final String ROLE_USER = "user";
    static final String ROLE_ASSISTANT = "assistant";
    /** 标题取第一条用户消息的前几个字 */
    private static final int TITLE_CHARS = 20;
    /**
     * 带给 AI 服务的历史条数（不含这次的新消息）。AI 服务只用最近 12 条生成回复，
     * 多带的只进入滚动摘要的原文；摘要每轮都会覆盖最近这么多条，所以早于窗口的对话不会丢
     */
    static final int HISTORY_MESSAGES = 20;
    /** AI 服务的契约限制单条消息最多 4000 字 */
    private static final int MAX_MESSAGE_CHARS = 4000;

    private final ConversationMapper conversationMapper;
    private final ConversationMessageMapper messageMapper;
    private final UserContextService contextService;
    private final AiServiceClient aiServiceClient;
    private final AiCallLogService aiCallLogService;

    public CoachService(ConversationMapper conversationMapper, ConversationMessageMapper messageMapper,
                        UserContextService contextService, AiServiceClient aiServiceClient,
                        AiCallLogService aiCallLogService) {
        this.conversationMapper = conversationMapper;
        this.messageMapper = messageMapper;
        this.contextService = contextService;
        this.aiServiceClient = aiServiceClient;
        this.aiCallLogService = aiCallLogService;
    }

    /** 当前用户的会话，最近用过的在前 */
    public List<ConversationDto> list(Long userId) {
        // 空会话的 updated_at 是 NULL。显式把它排到最后，不依赖两种数据库各自的 NULL 排序规则
        List<Conversation> conversations = conversationMapper.selectList(new LambdaQueryWrapper<Conversation>()
                .eq(Conversation::getUserId, userId)
                .last("ORDER BY updated_at IS NULL, updated_at DESC, id DESC LIMIT 200"));
        if (conversations.isEmpty()) {
            return List.of();
        }
        Map<Long, Long> counts = messageMapper.selectList(new LambdaQueryWrapper<ConversationMessage>()
                        .select(ConversationMessage::getConversationId)
                        .in(ConversationMessage::getConversationId,
                                conversations.stream().map(Conversation::getId).toList()))
                .stream()
                .collect(Collectors.groupingBy(ConversationMessage::getConversationId, Collectors.counting()));
        return conversations.stream()
                .map(c -> toDto(c, counts.getOrDefault(c.getId(), 0L).intValue()))
                .toList();
    }

    @Transactional
    public ConversationDto create(Long userId) {
        Conversation conversation = new Conversation();
        conversation.setUserId(userId);
        conversationMapper.insert(conversation);
        return toDto(conversation, 0);
    }

    /** 按时间正序返回会话的全部消息 */
    public List<MessageDto> messages(Long userId, Long conversationId) {
        Conversation conversation = requireOwned(userId, conversationId);
        return messageMapper.selectList(new LambdaQueryWrapper<ConversationMessage>()
                        .eq(ConversationMessage::getConversationId, conversation.getId())
                        .orderByAsc(ConversationMessage::getId))
                .stream().map(CoachService::toDto)
                .toList();
    }

    /** 删除整个会话（连同消息） */
    @Transactional
    public void delete(Long userId, Long conversationId) {
        Conversation conversation = requireOwned(userId, conversationId);
        messageMapper.delete(new LambdaQueryWrapper<ConversationMessage>()
                .eq(ConversationMessage::getConversationId, conversation.getId()));
        conversationMapper.deleteById(conversation.getId());
    }

    /** 会话不存在或不属于当前用户都是 404，不泄露别人的会话是否存在。流式接口在开始写响应之前先调它 */
    public Conversation requireOwned(Long userId, Long conversationId) {
        Conversation conversation = conversationMapper.selectById(conversationId);
        if (conversation == null || !conversation.getUserId().equals(userId)) {
            throw new NotFoundException();
        }
        return conversation;
    }

    /**
     * 发一句话，回复通过 sink 逐个事件推出去（start → delta… → meta，出错时以 error 结束）。
     * 用户消息在请求一开始就入库，所以回复失败时会话里只有它。
     * 故意不加 @Transactional：整轮对话要等上游几十秒，事务不能拖这么长，而且失败时用户消息也要留下。
     * 每日 AI 限额不在这里扣：走到这里时响应头已经定成 SSE，超限只能写成 error 事件。
     * 它由控制器在流开始之前扣（见 CoachController.send），所以调这个方法之前要先扣过额度。
     */
    public void send(Long userId, Long conversationId, String content, Consumer<CoachEvent> sink) {
        Conversation conversation = requireOwned(userId, conversationId);
        String requestId = RequestContext.requestId();
        String text = content.strip();

        // 历史要在落库之前取，这时取到的才是「这条新消息之前」的最近若干条；倒序取再翻回正序
        List<ConversationMessage> history = messageMapper.selectList(new LambdaQueryWrapper<ConversationMessage>()
                .eq(ConversationMessage::getConversationId, conversationId)
                .orderByDesc(ConversationMessage::getId)
                .last("LIMIT " + HISTORY_MESSAGES));
        Collections.reverse(history);

        ConversationMessage userMessage = insertMessage(conversationId, ROLE_USER, text, List.of(), null, requestId);
        // 第一条消息决定标题。updated_at 也在这里就动一次：回复失败时会话同样算用过
        Conversation touch = new Conversation();
        touch.setId(conversation.getId());
        if (conversation.getTitle() == null) {
            conversation.setTitle(truncate(text, TITLE_CHARS));
            touch.setTitle(conversation.getTitle());
        }
        touch.setUpdatedAt(LocalDateTime.now());
        conversationMapper.updateById(touch);

        Turn turn = new Turn();
        try {
            aiServiceClient.coachChatStream(buildRequest(userId, history, text, conversation.getSummary()),
                    event -> onUpstreamEvent(event, turn, sink));
            finish(userId, conversation, userMessage, turn, sink);
        } catch (AiServiceTimeoutException e) {
            log.warn("AI 服务超时");
            sink.accept(CoachEvent.error("ai_service_timeout", "AI 服务响应超时，请稍后再试"));
        } catch (AiServiceException e) {
            // 上游的 code 和原文只进日志，给用户看的是固定文案
            log.warn("AI 服务调用失败：upstreamCode={} message={}", e.getUpstreamCode(), e.getMessage());
            sink.accept(CoachEvent.error("ai_service_error", "AI 服务暂时不可用，请稍后再试"));
        }
    }

    private void onUpstreamEvent(AiStreamEvent event, Turn turn, Consumer<CoachEvent> sink) {
        switch (event.type()) {
            case "start" -> sink.accept(CoachEvent.start(RequestContext.requestId(), event.advisories()));
            case "delta" -> {
                turn.reply.append(event.text());
                sink.accept(CoachEvent.delta(event.text()));
            }
            case "meta" -> turn.meta = event.meta();
            case "error" -> throw new AiServiceException(event.message(), event.code());
            default -> log.debug("忽略 AI 服务的未知事件类型：{}", event.type());
        }
    }

    /** 上游正常结束：助手消息入库、更新会话，最后推业务后端自己的 meta */
    private void finish(Long userId, Conversation conversation, ConversationMessage userMessage, Turn turn,
                        Consumer<CoachEvent> sink) {
        AiStreamMeta meta = turn.meta;
        String reply = turn.reply.toString();
        // 上游没给 meta 就断了，或者一个字都没输出：都按「返回的内容不合格」处理，不留一条空的助手消息
        if (meta == null || reply.isBlank()) {
            throw new AiServiceException(meta == null ? "AI 服务的流在 meta 之前结束" : "AI 服务返回了空回复", null);
        }
        String requestId = RequestContext.requestId();
        ConversationMessage assistantMessage = insertMessage(conversation.getId(), ROLE_ASSISTANT, reply,
                meta.safetyFlags(), meta.disclaimer(), requestId);

        boolean summaryUpdated = meta.summaryUpdated() && meta.summary() != null && !meta.summary().isBlank();
        Conversation update = new Conversation();
        update.setId(conversation.getId());
        update.setUpdatedAt(LocalDateTime.now());
        if (summaryUpdated) {
            update.setSummary(meta.summary());
        }
        conversationMapper.updateById(update);
        aiCallLogService.record(userId, meta.requestId(), meta.scenario(), meta.calls());

        // 回读一次：时间戳以库里存的为准，meta 里的会话和之后 GET 到的才是同一个值（数据库的小数精度和内存里的不一样）
        Conversation saved = conversationMapper.selectById(conversation.getId());
        long count = messageMapper.selectCount(new LambdaQueryWrapper<ConversationMessage>()
                .eq(ConversationMessage::getConversationId, conversation.getId()));
        sink.accept(CoachEvent.meta(requestId, toDto(userMessage), toDto(assistantMessage),
                toDto(saved, (int) count), summaryUpdated, meta.newPainAreas()));
    }

    private CoachChatRequest buildRequest(Long userId, List<ConversationMessage> history, String newText, String summary) {
        List<ChatMessage1> messages = new ArrayList<>();
        for (ConversationMessage m : history) {
            // 契约限制单条消息 1–4000 字：历史里有空消息或超长回复时截一下，
            // 否则上游按 422 拒收，这个会话就再也聊不下去
            if (m.getContent() == null || m.getContent().isBlank()) {
                continue;
            }
            messages.add(new ChatMessage1()
                    .role(ROLE_ASSISTANT.equals(m.getRole()) ? ChatMessage1.RoleEnum.ASSISTANT : ChatMessage1.RoleEnum.USER)
                    .content(truncate(m.getContent(), MAX_MESSAGE_CHARS)));
        }
        // 契约要求最后一条是这次的用户消息
        messages.add(new ChatMessage1().role(ChatMessage1.RoleEnum.USER).content(newText));
        return new CoachChatRequest()
                .messages(messages)
                .summary(summary == null || summary.isBlank() ? null : summary)
                .context(contextService.snapshot(userId));
    }

    private ConversationMessage insertMessage(Long conversationId, String role, String content,
                                              List<String> safetyFlags, String disclaimer, String requestId) {
        ConversationMessage message = new ConversationMessage();
        message.setConversationId(conversationId);
        message.setRole(role);
        message.setContent(content);
        message.setSafetyFlags(Json.toJson(safetyFlags));
        message.setDisclaimer(disclaimer);
        message.setRequestId(requestId);
        messageMapper.insert(message);
        // created_at 由数据库生成，回读一次才有
        return messageMapper.selectById(message.getId());
    }

    /** 截到前 max 个字（按码点算，不把 emoji 之类切成半个）；不够长就原样返回 */
    private static String truncate(String text, int max) {
        if (text.codePointCount(0, text.length()) <= max) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, max));
    }

    private static MessageDto toDto(ConversationMessage m) {
        return new MessageDto(m.getId(), m.getRole(), m.getContent(), toOffset(m.getCreatedAt()),
                Json.fromJsonList(m.getSafetyFlags(), String.class), m.getDisclaimer());
    }

    private static ConversationDto toDto(Conversation c, int messageCount) {
        return new ConversationDto(c.getId(), c.getTitle(), toOffset(c.getUpdatedAt()), messageCount);
    }

    private static OffsetDateTime toOffset(LocalDateTime time) {
        return time == null ? null : time.atZone(ZoneId.systemDefault()).toOffsetDateTime();
    }

    /** 一轮对话进行中的状态：到目前为止收到的回复文本，以及上游的 meta */
    private static final class Turn {
        private final StringBuilder reply = new StringBuilder();
        private AiStreamMeta meta;
    }
}
