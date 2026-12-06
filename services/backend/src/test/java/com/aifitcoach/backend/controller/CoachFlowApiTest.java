package com.aifitcoach.backend.controller;

import com.aifitcoach.backend.client.AiServiceClient;
import com.aifitcoach.backend.client.AiStreamEvent;
import com.aifitcoach.backend.client.AiStreamMeta;
import com.aifitcoach.backend.client.model.CallInfo1;
import com.aifitcoach.backend.client.model.ChatMessage1;
import com.aifitcoach.backend.client.model.CoachChatRequest;
import com.aifitcoach.backend.error.AiServiceException;
import com.aifitcoach.backend.error.AiServiceTimeoutException;
import com.aifitcoach.backend.support.Envelopes;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * 私教对话全流程，走真实 HTTP（随机端口）：SSE 响应头、事件顺序、落库、错误事件、流开始之前的普通 HTTP 错误。
 * AI 客户端用 @MockBean 打桩，由每个用例决定它吐出哪些事件，不触达真实 AI 服务。
 * 每个用例各自 dev-login 一个新用户，互不依赖。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class CoachFlowApiTest {

    private static final String API = "/api/v1";
    private static final String QUESTION = "卧推的时候肩膀有点疼，是怎么回事？";
    private static final String ADVISORY = "你描述的情况可能需要及时就医评估：请先停止引起症状的运动，如症状持续或加重，请尽快就医。";
    private static final String DISCLAIMER = "以上为一般性健身建议，不构成医疗诊断。如疼痛持续或加重，请及时就医。";
    /** 打桩时上游 meta 里的 request_id */
    private static final String UPSTREAM_REQUEST_ID = "up-rid-coach-test";
    /** 小程序 streamChat 实际发的 Accept 头（apps/miniapp/src/utils/sse.ts）：只有事件流，不含 JSON */
    private static final List<MediaType> MINIAPP_ACCEPT = List.of(MediaType.TEXT_EVENT_STREAM);

    @LocalServerPort
    private int port;
    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private ObjectMapper mapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    /** AI 客户端打桩 */
    @MockBean
    private AiServiceClient aiServiceClient;

    private record User(long id, String accessToken) {
    }

    @BeforeEach
    void useJdkHttpClient() {
        // 和 TrainingFlowApiTest 同理：HttpURLConnection 带请求体遇到 401 会抛 HttpRetryException
        rest.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()));
    }

    // ---------- 主流程 ----------

    @Test
    void fullFlow_createStreamListMessagesDelete() {
        User user = devLogin();

        ResponseEntity<JsonNode> created = post("/coach/conversations", null, user.accessToken(), "rid-create-1");

        assertThat(created.getStatusCode().value()).isEqualTo(201);
        assertThat(created.getHeaders().getFirst("X-Request-Id")).isEqualTo("rid-create-1");
        assertThat(Envelopes.data(created).get("id").asLong()).isPositive();
        long id = Envelopes.data(created).get("id").asLong();
        // 新会话还没有消息：标题和「最近使用时间」都是 null
        assertThat(Envelopes.data(created).get("title").isNull()).isTrue();
        assertThat(Envelopes.data(created).get("updatedAt").isNull()).isTrue();
        assertThat(Envelopes.data(created).get("messageCount").asInt()).isZero();
        assertThat(Envelopes.data(get("/coach/conversations", user.accessToken())).get("items")).hasSize(1);
        assertThat(Envelopes.data(get("/coach/conversations/" + id + "/messages", user.accessToken())).get("items")).isEmpty();

        stubReply(start(ADVISORY), delta("肩前侧疼痛"), delta("很常见，先别急"),
                meta(true, "用户卧推时右肩前侧疼痛", List.of("pain_or_injury_mentioned"), DISCLAIMER, List.of("肩")));
        int logsBefore = aiCallLogs(user.id());

        ResponseEntity<String> res = send(id, QUESTION, user.accessToken(), "rid-chat-1");

        List<JsonNode> events = frames(res);
        assertThat(res.getHeaders().getFirst("X-Request-Id")).isEqualTo("rid-chat-1");
        assertThat(events).extracting(e -> e.get("type").asText())
                .containsExactly("start", "delta", "delta", "meta");

        JsonNode start = events.get(0);
        assertThat(start.get("requestId").asText()).isEqualTo("rid-chat-1");
        assertThat(start.get("advisories")).extracting(JsonNode::asText).containsExactly(ADVISORY);
        assertThat(events.get(1).get("text").asText()).isEqualTo("肩前侧疼痛");
        assertThat(events.get(1).fieldNames()).toIterable().containsExactlyInAnyOrder("type", "text");
        assertThat(events.get(2).get("text").asText()).isEqualTo("很常见，先别急");

        JsonNode meta = events.get(3);
        assertThat(meta.get("requestId").asText()).isEqualTo("rid-chat-1");
        JsonNode userMessage = meta.get("userMessage");
        assertThat(userMessage.get("id").asLong()).isPositive();
        assertThat(userMessage.get("role").asText()).isEqualTo("user");
        assertThat(userMessage.get("content").asText()).isEqualTo(QUESTION);
        assertThat(userMessage.get("createdAt").isTextual()).as("createdAt").isTrue();
        assertThat(userMessage.get("safetyFlags")).isEmpty();
        assertThat(userMessage.get("disclaimer").isNull()).isTrue();
        JsonNode assistantMessage = meta.get("assistantMessage");
        assertThat(assistantMessage.get("id").asLong()).isGreaterThan(userMessage.get("id").asLong());
        assertThat(assistantMessage.get("role").asText()).isEqualTo("assistant");
        // 助手消息的内容是所有 delta 拼起来
        assertThat(assistantMessage.get("content").asText()).isEqualTo("肩前侧疼痛很常见，先别急");
        assertThat(assistantMessage.get("safetyFlags")).extracting(JsonNode::asText)
                .containsExactly("pain_or_injury_mentioned");
        assertThat(assistantMessage.get("disclaimer").asText()).isEqualTo(DISCLAIMER);
        JsonNode conversation = meta.get("conversation");
        assertThat(conversation.get("id").asLong()).isEqualTo(id);
        assertThat(conversation.get("title").asText()).isEqualTo(QUESTION);
        assertThat(conversation.get("updatedAt").isTextual()).as("updatedAt").isTrue();
        assertThat(conversation.get("messageCount").asInt()).isEqualTo(2);
        assertThat(meta.get("summaryUpdated").asBoolean()).isTrue();
        assertThat(meta.get("newPainAreas")).extracting(JsonNode::asText).containsExactly("肩");
        // 上游 meta 里的其余字段（calls、summary、scenario…）不外泄
        assertThat(meta.fieldNames()).toIterable()
                .containsExactlyInAnyOrder("type", "requestId", "userMessage", "assistantMessage", "conversation",
                        "summaryUpdated", "newPainAreas");

        // 发给 AI 服务的请求：这条新消息在最后，是 user；首轮还没有摘要；带档案快照
        ArgumentCaptor<CoachChatRequest> toAi = ArgumentCaptor.forClass(CoachChatRequest.class);
        verify(aiServiceClient).coachChatStream(toAi.capture(), any());
        assertThat(toAi.getValue().getMessages()).extracting(m -> m.getRole().getValue() + ":" + m.getContent())
                .containsExactly("user:" + QUESTION);
        assertThat(toAi.getValue().getSummary()).isNull();
        assertThat(toAi.getValue().getContext()).isNotNull();
        // meta.calls 逐条落 ai_call_log
        assertThat(aiCallLogs(user.id())).isEqualTo(logsBefore + 1);
        assertThat(jdbcTemplate.queryForList(
                "select scenario, step, model, status from ai_call_log where request_id = ? and user_id = ?",
                UPSTREAM_REQUEST_ID, user.id()))
                .containsExactly(Map.of("scenario", "coach_chat", "step", "reply", "model", "glm-5.3-flashx", "status", "ok"));
        // 滚动摘要存进了会话，下一轮会回传
        assertThat(jdbcTemplate.queryForObject("select summary from conversation where id = ?", String.class, id))
                .isEqualTo("用户卧推时右肩前侧疼痛");

        // 两条消息都已入库，内容和 meta 里的一致
        JsonNode messages = Envelopes.data(get("/coach/conversations/" + id + "/messages", user.accessToken()));
        assertThat(messages.get("items")).hasSize(2);
        assertThat(messages.get("items").get(0)).isEqualTo(userMessage);
        assertThat(messages.get("items").get(1)).isEqualTo(assistantMessage);

        JsonNode list = Envelopes.data(get("/coach/conversations", user.accessToken()));
        assertThat(list.get("items")).hasSize(1);
        JsonNode item = list.get("items").get(0);
        assertThat(item.get("id").asLong()).isEqualTo(id);
        assertThat(item.get("title").asText()).isEqualTo(QUESTION);
        assertThat(item.get("updatedAt").asText()).isEqualTo(conversation.get("updatedAt").asText());
        assertThat(item.get("messageCount").asInt()).isEqualTo(2);

        // delete
        assertThat(delete("/coach/conversations/" + id, user.accessToken()).getStatusCode().value()).isEqualTo(204);

        assertJsonError(get("/coach/conversations/" + id + "/messages", user.accessToken()), 404, "not_found");
        assertThat(delete("/coach/conversations/" + id, user.accessToken()).getStatusCode().value()).isEqualTo(404);
        assertThat(Envelopes.data(get("/coach/conversations", user.accessToken())).get("items")).isEmpty();
        assertThat(messageRows(id)).isZero();
    }

    @Test
    void eventsReachTheClientBeforeTheReplyIsComplete() throws Exception {
        User user = devLogin();
        long id = createConversation(user);
        CountDownLatch startReceived = new CountDownLatch(1);
        AtomicBoolean releasedInTime = new AtomicBoolean();
        doAnswer(invocation -> {
            Consumer<AiStreamEvent> sink = invocation.getArgument(1);
            sink.accept(start());
            // 等客户端真的读到 start 再发后面的：后端如果把整个流攒到最后一次写出，这里会等到超时
            releasedInTime.set(startReceived.await(10, TimeUnit.SECONDS));
            sink.accept(delta("肩前侧疼痛"));
            sink.accept(meta(false, null, List.of(), null, List.of()));
            return null;
        }).when(aiServiceClient).coachChatStream(any(), any());

        HttpResponse<InputStream> res = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build().send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + API + "/coach/conversations/" + id + "/messages"))
                        .header("Authorization", "Bearer " + user.accessToken())
                        .header("Content-Type", "application/json")
                        .header("Accept", "text/event-stream")
                        .POST(HttpRequest.BodyPublishers.ofByteArray(json(Map.of("content", QUESTION)).getBytes(StandardCharsets.UTF_8)))
                        .build(),
                HttpResponse.BodyHandlers.ofInputStream());

        List<String> frames = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(res.body(), StandardCharsets.UTF_8))) {
            StringBuilder frame = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty()) {
                    frames.add(frame.toString());
                    frame.setLength(0);
                    // 第一帧读到了才放行，让打桩的 AI 客户端继续发后面的
                    startReceived.countDown();
                } else {
                    frame.append(line);
                }
            }
        }

        assertThat(releasedInTime.get()).as("start 要在回复写完之前到达客户端").isTrue();
        assertThat(res.statusCode()).isEqualTo(200);
        assertThat(res.headers().firstValue("Content-Type").orElse("")).startsWith("text/event-stream");
        assertThat(frames).hasSize(3);
        assertThat(read(frames.get(0).substring("data: ".length())).get("type").asText()).isEqualTo("start");
        assertThat(read(frames.get(2).substring("data: ".length())).get("type").asText()).isEqualTo("meta");
    }

    @Test
    void clientDisconnectingMidReplyEndsTheTurnWithoutSavingAPartialReply() throws Exception {
        User user = devLogin();
        long id = createConversation(user);
        CountDownLatch sinkFailed = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        doAnswer(invocation -> {
            Consumer<AiStreamEvent> sink = invocation.getArgument(1);
            sink.accept(start());
            // 一直发，直到后端那边写不出去（客户端已经断开）为止
            try {
                for (int i = 0; i < 400; i++) {
                    sink.accept(delta("一段"));
                    Thread.sleep(25);
                }
            } catch (RuntimeException e) {
                failure.set(e);
            } finally {
                sinkFailed.countDown();
            }
            return null;
        }).when(aiServiceClient).coachChatStream(any(), any());

        HttpResponse<InputStream> res = openStream(user, id);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(res.body(), StandardCharsets.UTF_8))) {
            // 读到第一帧就不再读了，然后关掉连接：相当于用户退出了页面
            String line;
            while ((line = reader.readLine()) != null && !line.isEmpty()) {
                // 跳过 start 那一帧的行
            }
        }
        res.body().close();

        assertThat(sinkFailed.await(10, TimeUnit.SECONDS)).as("客户端断开后后端应该很快发现写不出去").isTrue();
        // 是「写不出去」而不是别的失败：根因是 IOException（Tomcat 的 ClientAbortException）
        assertThat(failure.get()).isNotNull();
        assertThat(rootCause(failure.get())).isInstanceOf(IOException.class);
        // 没有半截回复入库，会话里只有用户消息
        assertThat(Envelopes.data(get("/coach/conversations/" + id + "/messages", user.accessToken())).get("items"))
                .extracting(m -> m.get("role").asText()).containsExactly("user");
    }

    private HttpResponse<InputStream> openStream(User user, long conversationId) throws Exception {
        return HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build().send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + API + "/coach/conversations/" + conversationId + "/messages"))
                        .header("Authorization", "Bearer " + user.accessToken())
                        .header("Content-Type", "application/json")
                        .header("Accept", "text/event-stream")
                        .POST(HttpRequest.BodyPublishers.ofByteArray(
                                json(Map.of("content", QUESTION)).getBytes(StandardCharsets.UTF_8)))
                        .build(),
                HttpResponse.BodyHandlers.ofInputStream());
    }

    private static Throwable rootCause(Throwable t) {
        Throwable cause = t;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }

    @Test
    void laterTurnsSendRecentHistoryRollingSummaryAndProfileToTheAiService() {
        User user = devLogin();
        put("/me/profile", Map.of("nickname", "小明"), user.accessToken());
        long id = createConversation(user);

        stubReply(start(), delta("先停下来做一组肩部热身"), meta(true, "用户练胸时右肩不适", List.of(), null, List.of()));
        send(id, QUESTION, user.accessToken(), null);
        // 这一轮上游没有更新摘要
        stubReply(start(), delta("今天可以练背"), meta(false, null, List.of(), null, List.of()));
        send(id, "那今天还能练什么", user.accessToken(), null);
        stubReply(start(), delta("高位下拉就可以"), meta(true, "用户练胸时右肩不适；后来改问练背", List.of(), null, List.of()));
        send(id, "练背哪个动作好", user.accessToken(), null);

        ArgumentCaptor<CoachChatRequest> toAi = ArgumentCaptor.forClass(CoachChatRequest.class);
        verify(aiServiceClient, times(3)).coachChatStream(toAi.capture(), any());
        List<CoachChatRequest> requests = toAi.getAllValues();

        assertThat(requests.get(0).getMessages()).extracting(m -> m.getRole().getValue() + ":" + m.getContent())
                .containsExactly("user:" + QUESTION);
        assertThat(requests.get(0).getSummary()).isNull();
        // 第二轮：第一轮的一问一答在前面，新消息在最后；带上一轮存下的摘要和档案
        assertThat(requests.get(1).getMessages()).extracting(m -> m.getRole().getValue() + ":" + m.getContent())
                .containsExactly("user:" + QUESTION, "assistant:先停下来做一组肩部热身", "user:那今天还能练什么");
        assertThat(requests.get(1).getSummary()).isEqualTo("用户练胸时右肩不适");
        assertThat(requests.get(1).getContext().getNickname()).isEqualTo("小明");
        assertThat(requests.get(2).getMessages()).extracting(ChatMessage1::getContent)
                .containsExactly(QUESTION, "先停下来做一组肩部热身", "那今天还能练什么", "今天可以练背", "练背哪个动作好");
        // 第二轮 summary_updated=false：已有的摘要原样保留，原样回传
        assertThat(requests.get(2).getSummary()).isEqualTo("用户练胸时右肩不适");

        JsonNode conversation = Envelopes.data(get("/coach/conversations", user.accessToken())).get("items").get(0);
        // 标题始终是第一条用户消息
        assertThat(conversation.get("title").asText()).isEqualTo(QUESTION);
        assertThat(conversation.get("messageCount").asInt()).isEqualTo(6);
        assertThat(Envelopes.data(get("/coach/conversations/" + id + "/messages", user.accessToken())).get("items"))
                .extracting(m -> m.get("role").asText())
                .containsExactly("user", "assistant", "user", "assistant", "user", "assistant");
    }

    @Test
    void historyIsCappedToRecentMessagesAndMadeSafeForTheAiContract() {
        User user = devLogin();
        long id = createConversation(user);
        // 直接写库造一段长历史：30 句 + 一条 5000 字的回复 + 一条空消息
        for (int i = 1; i <= 30; i++) {
            jdbcTemplate.update("insert into message (conversation_id, role, content) values (?, ?, ?)",
                    id, i % 2 == 0 ? "assistant" : "user", "第" + i + "句");
        }
        jdbcTemplate.update("insert into message (conversation_id, role, content) values (?, 'assistant', ?)",
                id, "长".repeat(5000));
        jdbcTemplate.update("insert into message (conversation_id, role, content) values (?, 'assistant', '   ')", id);
        stubReply(start(), delta("好的"), meta(false, null, List.of(), null, List.of()));

        send(id, "新问题", user.accessToken(), null);

        ArgumentCaptor<CoachChatRequest> toAi = ArgumentCaptor.forClass(CoachChatRequest.class);
        verify(aiServiceClient).coachChatStream(toAi.capture(), any());
        List<ChatMessage1> messages = toAi.getValue().getMessages();
        // 最近 20 条是 #13–#32：#32 是空的被跳过，#31 超长被截到契约的上限，最后再加上新消息
        assertThat(messages).hasSize(20);
        assertThat(messages.get(0).getRole().getValue()).isEqualTo("user");
        assertThat(messages.get(0).getContent()).isEqualTo("第13句");
        assertThat(messages.get(17).getContent()).isEqualTo("第30句");
        assertThat(messages.get(18).getRole().getValue()).isEqualTo("assistant");
        assertThat(messages.get(18).getContent()).hasSize(4000);
        assertThat(messages.get(19).getRole().getValue()).isEqualTo("user");
        assertThat(messages.get(19).getContent()).isEqualTo("新问题");
    }

    // ---------- AI 服务出错 ----------

    @Test
    void upstreamErrorEventEndsTheStreamWithErrorAndKeepsTheUserMessage() {
        User user = devLogin();
        long id = createConversation(user);
        stubReply(start(ADVISORY), delta("肩前侧疼痛"),
                new AiStreamEvent("error", null, null, null, "llm_error", "模型调用失败：timeout SECRET-UPSTREAM-DETAIL"));

        ResponseEntity<String> res = send(id, QUESTION, user.accessToken(), "rid-chat-err-1");

        List<JsonNode> events = frames(res);
        // 出错前的 start 和 delta 照常转发，最后以 error 结束，没有 meta
        assertThat(events).extracting(e -> e.get("type").asText()).containsExactly("start", "delta", "error");
        JsonNode error = events.get(2);
        assertThat(error.get("code").asText()).isEqualTo("ai_service_error");
        assertThat(error.get("message").asText()).isEqualTo("AI 服务暂时不可用，请稍后再试");
        assertThat(res.getBody()).doesNotContain("SECRET-UPSTREAM-DETAIL").doesNotContain("llm_error");

        // 会话里只有这条用户消息，没有助手消息
        JsonNode items = Envelopes.data(get("/coach/conversations/" + id + "/messages", user.accessToken())).get("items");
        assertThat(items).hasSize(1);
        assertThat(items.get(0).get("role").asText()).isEqualTo("user");
        assertThat(items.get(0).get("content").asText()).isEqualTo(QUESTION);
        // 会话本身算用过了：标题、最近使用时间都有
        JsonNode conversation = Envelopes.data(get("/coach/conversations", user.accessToken())).get("items").get(0);
        assertThat(conversation.get("title").asText()).isEqualTo(QUESTION);
        assertThat(conversation.get("updatedAt").isTextual()).isTrue();
        assertThat(conversation.get("messageCount").asInt()).isEqualTo(1);
        assertThat(aiCallLogs(user.id())).isZero();
    }

    @Test
    void unreachableTimedOutAndUnexpectedFailuresEndWithAnErrorEvent() {
        User user = devLogin();
        long id = createConversation(user);

        // 连不上：还没开始输出就失败，流里只有一个 error
        doThrow(new AiServiceException("无法连接 AI 服务：Connection refused SECRET-HOST", null))
                .when(aiServiceClient).coachChatStream(any(), any());
        List<JsonNode> events = frames(send(id, "第一句", user.accessToken(), null));
        assertThat(events).hasSize(1);
        assertThat(events.get(0).get("type").asText()).isEqualTo("error");
        assertThat(events.get(0).get("code").asText()).isEqualTo("ai_service_error");
        assertThat(events.get(0).get("message").asText()).isEqualTo("AI 服务暂时不可用，请稍后再试");

        // 超时
        doThrow(new AiServiceTimeoutException()).when(aiServiceClient).coachChatStream(any(), any());
        events = frames(send(id, "第二句", user.accessToken(), null));
        assertThat(events).hasSize(1);
        assertThat(events.get(0).get("code").asText()).isEqualTo("ai_service_timeout");
        assertThat(events.get(0).get("message").asText()).isEqualTo("AI 服务响应超时，请稍后再试");

        // 没预料到的异常：对用户只说内部错误，细节留在日志里
        doThrow(new IllegalStateException("boom SECRET-STACK")).when(aiServiceClient).coachChatStream(any(), any());
        ResponseEntity<String> res = send(id, "第三句", user.accessToken(), "rid-internal-1");
        assertThat(res.getStatusCode().value()).isEqualTo(200);
        assertThat(res.getBody()).doesNotContain("SECRET-STACK");
        events = frames(res);
        assertThat(events).hasSize(1);
        assertThat(events.get(0).get("code").asText()).isEqualTo("internal_error");
        assertThat(events.get(0).get("message").asText()).isEqualTo("服务器内部错误，请稍后再试");

        // 三句用户消息都留着，没有助手消息
        assertThat(Envelopes.data(get("/coach/conversations/" + id + "/messages", user.accessToken())).get("items"))
                .extracting(m -> m.get("role").asText()).containsExactly("user", "user", "user");
    }

    @Test
    void streamThatEndsWithoutAMetaOrWithoutAnyTextIsAnError() {
        User user = devLogin();
        long id = createConversation(user);

        // 输出到一半连接断了：没有 meta，半截回复不入库
        stubReply(start(), delta("肩前侧疼"));
        List<JsonNode> events = frames(send(id, "第一句", user.accessToken(), null));
        assertThat(events).extracting(e -> e.get("type").asText()).containsExactly("start", "delta", "error");
        assertThat(events.get(2).get("code").asText()).isEqualTo("ai_service_error");

        // 一个字都没输出
        stubReply(start(), meta(false, null, List.of(), null, List.of()));
        events = frames(send(id, "第二句", user.accessToken(), null));
        assertThat(events).extracting(e -> e.get("type").asText()).containsExactly("start", "error");

        assertThat(Envelopes.data(get("/coach/conversations/" + id + "/messages", user.accessToken())).get("items"))
                .extracting(m -> m.get("role").asText()).containsExactly("user", "user");
    }

    // ---------- 流开始之前的错误：普通 HTTP 错误 ----------

    @Test
    void errorsBeforeStreamingArePlainHttpErrorsEvenWhenTheClientOnlyAcceptsEventStream() {
        User user = devLogin();
        long id = createConversation(user);

        // 会话不存在 / 参数不合法：不进入流，是带 JSON 体的普通错误，没有 SSE 响应头
        ResponseEntity<String> missing = send(id + 1_000_000, QUESTION, user.accessToken(), "rid-404-1");
        assertError(missing, 404, "not_found");
        assertThat(missing.getHeaders().getFirst("X-Request-Id")).isEqualTo("rid-404-1");
        assertThat(missing.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(missing.getHeaders().getFirst("Cache-Control")).isNull();

        ResponseEntity<String> blank = send(id, "   ", user.accessToken(), "rid-400-1");
        assertError(blank, 400, "validation_error");
        assertThat(fieldErrors(blank.getBody())).containsEntry("content", "content 不能为空");
        assertError(send(id, "句".repeat(4001), user.accessToken(), null), 400, "validation_error");
        assertError(sendRaw(id, "{not json", user.accessToken(), null), 400, "validation_error");
        assertError(send(id, QUESTION, null, null), 401, "unauthorized");

        // 被拒的请求不留下任何消息，AI 服务也没被调用
        assertThat(messageRows(id)).isZero();
        verify(aiServiceClient, times(0)).coachChatStream(any(), any());
    }

    @Test
    void someoneElsesConversationIs404ForMessagesStreamAndDelete() {
        User owner = devLogin();
        User stranger = devLogin();
        long id = createConversation(owner);

        assertThat(get("/coach/conversations/" + id + "/messages", stranger.accessToken()).getStatusCode().value()).isEqualTo(404);
        assertError(send(id, QUESTION, stranger.accessToken(), null), 404, "not_found");
        assertThat(delete("/coach/conversations/" + id, stranger.accessToken()).getStatusCode().value()).isEqualTo(404);
        // 不存在和不是自己的长得一样
        assertError(send(id + 1_000_000, QUESTION, owner.accessToken(), null), 404, "not_found");
        assertError(send(id + 1_000_000, QUESTION, stranger.accessToken(), null), 404, "not_found");

        assertThat(Envelopes.data(get("/coach/conversations", owner.accessToken())).get("items")).hasSize(1);
        assertThat(Envelopes.data(get("/coach/conversations", stranger.accessToken())).get("items")).isEmpty();
        assertThat(messageRows(id)).isZero();
        verify(aiServiceClient, times(0)).coachChatStream(any(), any());
    }

    @Test
    void allCoachEndpointsRequireLogin() {
        assertJsonError(get("/coach/conversations", null), 401, "unauthorized");
        assertThat(post("/coach/conversations", null, null, null).getStatusCode().value()).isEqualTo(401);
        assertThat(delete("/coach/conversations/1", null).getStatusCode().value()).isEqualTo(401);
        assertJsonError(get("/coach/conversations/1/messages", null), 401, "unauthorized");
        assertError(send(1, QUESTION, null, null), 401, "unauthorized");
    }

    // ---------- 标题与列表 ----------

    @Test
    void titleIsTheFirstTwentyCodePointsOfTheFirstUserMessage() {
        User user = devLogin();
        long id = createConversation(user);
        String longQuestion = "我卧推的时候右肩前面有点疼，还能继续练吗？";
        assertThat(longQuestion.codePointCount(0, longQuestion.length())).isEqualTo(21);
        stubReply(start(), delta("先停下来"), meta(false, null, List.of(), null, List.of()));

        send(id, "  " + longQuestion + "  ", user.accessToken(), null);

        // 首尾空白去掉后取前 20 个字（最后的问号被截掉）；内容本身存的是去掉首尾空白的全文
        JsonNode item = Envelopes.data(get("/coach/conversations", user.accessToken())).get("items").get(0);
        assertThat(item.get("title").asText()).isEqualTo(longQuestion.substring(0, longQuestion.offsetByCodePoints(0, 20)));
        assertThat(Envelopes.data(get("/coach/conversations/" + id + "/messages", user.accessToken())).at("/items/0/content").asText())
                .isEqualTo(longQuestion);

        // 按码点截，不把 emoji（UTF-16 里占两个 char）切成半个
        long emojiConversation = createConversation(user);
        send(emojiConversation, "💪".repeat(25), user.accessToken(), null);

        JsonNode emojiTitle = Envelopes.data(get("/coach/conversations", user.accessToken())).get("items").get(0).get("title");
        assertThat(emojiTitle.asText()).isEqualTo("💪".repeat(20));
    }

    @Test
    void listPutsRecentlyUsedConversationsFirstAndEmptyOnesLast() {
        User user = devLogin();
        long first = createConversation(user);
        stubReply(start(), delta("回复"), meta(false, null, List.of(), null, List.of()));
        send(first, "第一次提问", user.accessToken(), null);
        long empty = createConversation(user);
        long second = createConversation(user);
        send(second, "第二次提问", user.accessToken(), null);
        long anotherEmpty = createConversation(user);

        assertThat(ids(Envelopes.data(get("/coach/conversations", user.accessToken()))))
                .containsExactly(second, first, anotherEmpty, empty);
        // 别人的会话不会混进来
        assertThat(Envelopes.data(get("/coach/conversations", devLogin().accessToken())).get("items")).isEmpty();
    }

    // ---------- 工具 ----------

    private User devLogin() {
        JsonNode data = Envelopes.data(post("/auth/dev-login", Map.of("displayName", uniqueName()), null, null));
        assertThat(data.get("accessToken").asText()).isNotBlank();
        return new User(data.get("user").get("id").asLong(), data.get("accessToken").asText());
    }

    private long createConversation(User user) {
        ResponseEntity<JsonNode> created = post("/coach/conversations", null, user.accessToken(), null);
        assertThat(created.getStatusCode().value()).isEqualTo(201);
        return Envelopes.data(created).get("id").asLong();
    }

    private static String uniqueName() {
        return "对话测试-" + UUID.randomUUID().toString().substring(0, 8);
    }

    /** 让打桩的 AI 客户端按顺序吐出这些事件 */
    private void stubReply(AiStreamEvent... events) {
        doAnswer(invocation -> {
            Consumer<AiStreamEvent> sink = invocation.getArgument(1);
            for (AiStreamEvent event : events) {
                sink.accept(event);
            }
            return null;
        }).when(aiServiceClient).coachChatStream(any(), any());
    }

    private static AiStreamEvent start(String... advisories) {
        return new AiStreamEvent("start", List.of(advisories), null, null, null, null);
    }

    private static AiStreamEvent delta(String text) {
        return new AiStreamEvent("delta", null, text, null, null, null);
    }

    private static AiStreamEvent meta(boolean summaryUpdated, String summary, List<String> safetyFlags,
                                      String disclaimer, List<String> newPainAreas) {
        return new AiStreamEvent("meta", null, null, new AiStreamMeta(summary, summaryUpdated, safetyFlags,
                newPainAreas, disclaimer,
                List.of(new CallInfo1().step("reply").model("glm-5.3-flashx").tier("fast").status("ok")),
                UPSTREAM_REQUEST_ID, "coach_chat"), null, null);
    }

    /** 流正常结束（服务端关连接）后整个读出来，按空行切成一个个事件。顺带校验 SSE 响应头 */
    private List<JsonNode> frames(ResponseEntity<String> res) {
        assertThat(res.getStatusCode().value()).as("HTTP 状态，响应体 %s", res.getBody()).isEqualTo(200);
        assertThat(res.getHeaders().getContentType()).isNotNull();
        assertThat(res.getHeaders().getContentType().isCompatibleWith(MediaType.TEXT_EVENT_STREAM)).as("Content-Type").isTrue();
        assertThat(res.getHeaders().getFirst("Cache-Control")).isEqualTo("no-cache");
        assertThat(res.getHeaders().getFirst("X-Accel-Buffering")).isEqualTo("no");
        List<JsonNode> events = new ArrayList<>();
        for (String frame : Objects.requireNonNull(res.getBody()).split("\n\n")) {
            assertThat(frame).startsWith("data: ");
            events.add(read(frame.substring("data: ".length())));
        }
        return events;
    }

    private JsonNode read(String json) {
        try {
            return mapper.readTree(json);
        } catch (Exception e) {
            throw new IllegalStateException("不是合法 JSON：" + json, e);
        }
    }

    private int aiCallLogs(long userId) {
        Integer count = jdbcTemplate.queryForObject("select count(*) from ai_call_log where user_id = ?", Integer.class, userId);
        return count == null ? 0 : count;
    }

    private int messageRows(long conversationId) {
        Integer count = jdbcTemplate.queryForObject(
                "select count(*) from message where conversation_id = ?", Integer.class, conversationId);
        return count == null ? 0 : count;
    }

    private static List<Long> ids(JsonNode listBody) {
        List<Long> ids = new ArrayList<>();
        listBody.get("items").forEach(item -> ids.add(item.get("id").asLong()));
        return ids;
    }

    private static Map<String, String> fieldErrors(String errorBody) {
        Map<String, String> errors = new java.util.LinkedHashMap<>();
        JsonNode details = readStatic(errorBody).get("details");
        assertThat(details != null && details.isArray()).as("validation_error 应带 details").isTrue();
        details.forEach(detail -> errors.put(detail.get("field").asText(), detail.get("message").asText()));
        return errors;
    }

    private static JsonNode readStatic(String json) {
        try {
            return new ObjectMapper().readTree(json);
        } catch (Exception e) {
            throw new IllegalStateException("不是合法 JSON：" + json, e);
        }
    }

    /** 流开始之前的错误是普通错误体（统一外壳，data 为 null）：{code, message, data, requestId, details?} */
    private static void assertError(ResponseEntity<String> res, int status, String code) {
        assertThat(res.getStatusCode().value()).as("HTTP 状态，响应体 %s", res.getBody()).isEqualTo(status);
        JsonNode body = readStatic(res.getBody());
        assertThat(body.get("code").asText()).isEqualTo(code);
        assertThat(body.get("message").asText()).isNotBlank();
        assertThat(body.get("requestId").asText()).isEqualTo(res.getHeaders().getFirst("X-Request-Id"));
    }

    private void assertJsonError(ResponseEntity<JsonNode> res, int status, String code) {
        assertThat(res.getStatusCode().value()).as("HTTP 状态，响应体 %s", res.getBody()).isEqualTo(status);
        assertThat(res.getBody().get("code").asText()).isEqualTo(code);
        assertThat(res.getBody().get("message").asText()).isNotBlank();
        assertThat(res.getBody().get("requestId").asText()).isEqualTo(res.getHeaders().getFirst("X-Request-Id"));
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** 和小程序 streamChat 一样：Accept 只要事件流 */
    private ResponseEntity<String> send(long conversationId, String content, String token, String requestId) {
        return sendRaw(conversationId, json(Map.of("content", content)), token, requestId);
    }

    private ResponseEntity<String> sendRaw(long conversationId, String body, String token, String requestId) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setAccept(MINIAPP_ACCEPT);
        if (token != null) {
            headers.setBearerAuth(token);
        }
        if (requestId != null) {
            headers.set("X-Request-Id", requestId);
        }
        return rest.exchange(API + "/coach/conversations/" + conversationId + "/messages",
                HttpMethod.POST, new HttpEntity<>(body, headers), String.class);
    }

    private ResponseEntity<JsonNode> get(String path, String token) {
        return sendJson(HttpMethod.GET, path, null, token, null);
    }

    private ResponseEntity<JsonNode> post(String path, Object body, String token, String requestId) {
        return sendJson(HttpMethod.POST, path, body, token, requestId);
    }

    private ResponseEntity<JsonNode> put(String path, Object body, String token) {
        return sendJson(HttpMethod.PUT, path, body, token, null);
    }

    private ResponseEntity<JsonNode> delete(String path, String token) {
        return sendJson(HttpMethod.DELETE, path, null, token, null);
    }

    private ResponseEntity<JsonNode> sendJson(HttpMethod method, String path, Object body, String token, String requestId) {
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        if (body != null) {
            headers.setContentType(MediaType.APPLICATION_JSON);
        }
        if (token != null) {
            headers.setBearerAuth(token);
        }
        if (requestId != null) {
            headers.set("X-Request-Id", requestId);
        }
        return rest.exchange(API + path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }
}
