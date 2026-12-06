package com.aifitcoach.backend.controller;

import com.aifitcoach.backend.client.AiServiceClient;
import com.aifitcoach.backend.client.AiStreamEvent;
import com.aifitcoach.backend.client.AiStreamMeta;
import com.aifitcoach.backend.client.model.EnvelopeEquipmentResult;
import com.aifitcoach.backend.client.model.EnvelopeTrainingLogResult;
import com.aifitcoach.backend.config.AppProperties;
import com.aifitcoach.backend.error.AiServiceException;
import com.aifitcoach.backend.support.Envelopes;
import com.aifitcoach.backend.support.Fixtures;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * 调用 AI 的三个接口的每日限额（app-api.md「每日限额」），走真实 HTTP（随机端口）：
 * 训练记录抽取、给私教发消息（SSE）、器械识别。AI 客户端用 @MockBean 打桩，不触达真实 AI 服务。
 * 限额直接改 AppProperties 里的值（每个用例结束后改回去），免得为它再起一个 Spring 上下文；
 * 每个用例各自 dev-login 一个新用户：限额按用户计数，互不影响。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class AiQuotaApiTest {

    private static final String API = "/api/v1";
    private static final String TEXT = "昨天练肩，哑铃肩推 20kg 3x12";
    private static final String QUESTION = "卧推的时候肩膀有点疼，是怎么回事？";
    /** 小程序 streamChat 实际发的 Accept 头：只有事件流，不含 JSON */
    private static final List<MediaType> MINIAPP_ACCEPT = List.of(MediaType.TEXT_EVENT_STREAM);

    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private ObjectMapper mapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private AppProperties props;
    /** AI 客户端打桩 */
    @MockBean
    private AiServiceClient aiServiceClient;

    private int originalLimit;

    private record User(long id, String accessToken) {
    }

    @BeforeEach
    void useJdkHttpClientAndRememberTheLimit() {
        // 和 TrainingFlowApiTest 同理：HttpURLConnection 带请求体遇到 401 会抛 HttpRetryException
        rest.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()));
        originalLimit = props.getAi().getDailyLimit();
    }

    @AfterEach
    void restoreTheLimit() {
        // Spring 上下文是几个控制器测试共用的：限额必须改回去，否则别的测试类会受影响
        props.getAi().setDailyLimit(originalLimit);
    }

    // ---------- 训练记录抽取 ----------

    @Test
    void extractIsCappedAtTheConfiguredDailyLimit() {
        setLimit(2);
        User user = devLogin();
        stubExtraction();

        assertThat(extract(user).getStatusCode().value()).isEqualTo(200);
        assertThat(extract(user).getStatusCode().value()).isEqualTo(200);

        // 第三次：在调 AI 服务之前就被拦下
        ResponseEntity<JsonNode> third = extract(user);
        assertRateLimited(third, 2);
        // 文案里的数字是实际配置的限额（2），不是写死的默认值 200
        assertThat(third.getBody().get("message").asText()).contains("（2 次）").doesNotContain("200");
        verify(aiServiceClient, times(2)).trainingExtraction(any());
    }

    @Test
    void requestsAreCountedWhetherOrNotTheAiServiceSucceeds() {
        setLimit(2);
        User user = devLogin();

        // AI 服务出错的那一次也算：限额按请求计，不看结果
        doThrow(new AiServiceException("模型调用失败", "llm_error")).when(aiServiceClient).trainingExtraction(any());
        assertError(extract(user), 502, "ai_service_error");

        stubExtraction();
        assertThat(extract(user).getStatusCode().value()).isEqualTo(200);
        assertRateLimited(extract(user), 2);
    }

    @Test
    void requestsRejectedBeforeReachingTheAiServiceDoNotUseUpTheLimit() {
        setLimit(1);
        User user = devLogin();

        // 参数不合法：400，在扣额度之前就返回了
        assertError(post("/training/extract", Map.of("text", "   "), user.accessToken()), 400, "validation_error");
        assertError(post("/training/extract", Map.of(), user.accessToken()), 400, "validation_error");
        assertError(post("/training/extract", Map.of("text", TEXT, "date", "2026-13-45"), user.accessToken()),
                400, "validation_error");
        verify(aiServiceClient, never()).trainingExtraction(any());

        // 额度没被占：合法的请求还能用一次，第二次才是 429
        stubExtraction();
        assertThat(extract(user).getStatusCode().value()).isEqualTo(200);
        assertRateLimited(extract(user), 1);
    }

    @Test
    void theLimitIsPerUser() {
        setLimit(1);
        User first = devLogin();
        User second = devLogin();
        stubExtraction();

        assertThat(extract(first).getStatusCode().value()).isEqualTo(200);
        assertRateLimited(extract(first), 1);

        // 另一个用户有自己的一份额度，不受影响
        assertThat(extract(second).getStatusCode().value()).isEqualTo(200);
        assertRateLimited(extract(second), 1);
    }

    @Test
    void endpointsThatDoNotCallTheAiServiceAreNotLimited() {
        setLimit(1);
        User user = devLogin();
        stubExtraction();
        assertThat(extract(user).getStatusCode().value()).isEqualTo(200);
        assertRateLimited(extract(user), 1);

        // 已经超限了，不调 AI 的接口照常
        assertThat(get("/me", user.accessToken()).getStatusCode().value()).isEqualTo(200);
        assertThat(get("/training/sessions", user.accessToken()).getStatusCode().value()).isEqualTo(200);
        assertThat(post("/coach/conversations", null, user.accessToken()).getStatusCode().value()).isEqualTo(201);
    }

    @Test
    void zeroMeansNoLimit() {
        setLimit(2);
        User user = devLogin();
        stubExtraction();
        assertThat(extract(user).getStatusCode().value()).isEqualTo(200);
        assertThat(extract(user).getStatusCode().value()).isEqualTo(200);
        assertRateLimited(extract(user), 2);

        // 改成 0：同一个用户已经超了的计数也不再拦他
        setLimit(0);
        for (int i = 0; i < 5; i++) {
            assertThat(extract(user).getStatusCode().value()).isEqualTo(200);
        }
        verify(aiServiceClient, times(7)).trainingExtraction(any());
    }

    // ---------- 给私教发消息（SSE） ----------

    @Test
    void coachMessagesOverTheLimitGetAJson429BeforeTheStreamStarts() {
        setLimit(1);
        User user = devLogin();
        long id = createConversation(user);
        stubReply(start(), delta("肩前侧疼痛很常见，先别急"), meta());

        // 第一次：正常的事件流
        ResponseEntity<String> first = sendMessage(id, QUESTION, user.accessToken());
        assertThat(first.getStatusCode().value()).isEqualTo(200);
        assertThat(first.getHeaders().getContentType().isCompatibleWith(MediaType.TEXT_EVENT_STREAM)).isTrue();
        assertThat(first.getBody()).startsWith("data: ").contains("\"type\":\"start\"");

        // 第二次：超限。客户端只带 Accept: text/event-stream，拿到的仍是普通的 JSON 错误体，不是流
        ResponseEntity<String> second = sendMessage(id, "那还能练什么", user.accessToken());
        assertRateLimitedBeforeStreaming(second, 1);
        assertThat(second.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        // 流没有开始：没有 SSE 的响应头，响应体里也没有事件
        assertThat(second.getHeaders().getFirst("Cache-Control")).isNull();
        assertThat(second.getHeaders().getFirst("X-Accel-Buffering")).isNull();
        assertThat(second.getBody()).doesNotContain("data:");

        // 被拒的那句话没有入库，AI 服务只被调用了一次
        assertThat(messageRoles(id)).containsExactly("user", "assistant");
        verify(aiServiceClient, times(1)).coachChatStream(any(), any());
    }

    @Test
    void coachRequestsRejectedBeforeStreamingDoNotUseUpTheLimit() {
        setLimit(1);
        User user = devLogin();
        User stranger = devLogin();
        long id = createConversation(user);

        // 会话不存在、不是自己的（404）、内容为空（400）：都在流开始之前返回，不扣任何人的额度
        assertErrorBeforeStreaming(sendMessage(id + 1_000_000, QUESTION, user.accessToken()), 404, "not_found");
        assertErrorBeforeStreaming(sendMessage(id, QUESTION, stranger.accessToken()), 404, "not_found");
        assertErrorBeforeStreaming(sendMessage(id, "   ", user.accessToken()), 400, "validation_error");
        verify(aiServiceClient, never()).coachChatStream(any(), any());

        stubReply(start(), delta("好的"), meta());
        assertThat(sendMessage(id, QUESTION, user.accessToken()).getStatusCode().value()).isEqualTo(200);
        assertRateLimitedBeforeStreaming(sendMessage(id, QUESTION, user.accessToken()), 1);

        // 陌生人刚才那次 404 也没占他的额度
        long strangersConversation = createConversation(stranger);
        assertThat(sendMessage(strangersConversation, QUESTION, stranger.accessToken()).getStatusCode().value())
                .isEqualTo(200);
    }

    // ---------- 器械识别 ----------

    @Test
    void equipmentRecognitionOverTheLimitIs429AndInvalidPhotosDoNotCount() {
        setLimit(1);
        User user = devLogin();

        // 照片不合法：400，不扣额度
        assertError(recognize(user.accessToken(), "这不是图片，只是改了扩展名的文本".getBytes(StandardCharsets.UTF_8)),
                400, "validation_error");
        verify(aiServiceClient, never()).equipmentRecognition(any());

        stubRecognition();
        assertThat(recognize(user.accessToken(), jpeg(16)).getStatusCode().value()).isEqualTo(200);
        assertRateLimited(recognize(user.accessToken(), jpeg(16)), 1);
        verify(aiServiceClient, times(1)).equipmentRecognition(any());
    }

    // ---------- 工具：打桩 ----------

    private void setLimit(int limit) {
        props.getAi().setDailyLimit(limit);
    }

    private void stubExtraction() {
        try {
            doReturn(mapper.readValue(Fixtures.read(Fixtures.AI_TRAINING_EXTRACTION), EnvelopeTrainingLogResult.class))
                    .when(aiServiceClient).trainingExtraction(any());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private void stubRecognition() {
        try {
            doReturn(mapper.readValue(Fixtures.read(Fixtures.AI_EQUIPMENT_RECOGNITION), EnvelopeEquipmentResult.class))
                    .when(aiServiceClient).equipmentRecognition(any());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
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

    private static AiStreamEvent start() {
        return new AiStreamEvent("start", List.of(), null, null, null, null);
    }

    private static AiStreamEvent delta(String text) {
        return new AiStreamEvent("delta", null, text, null, null, null);
    }

    private static AiStreamEvent meta() {
        return new AiStreamEvent("meta", null, null,
                new AiStreamMeta(null, false, List.of(), List.of(), null, List.of(), "up-rid-quota-test", "coach_chat"),
                null, null);
    }

    // ---------- 工具：断言 ----------

    private void assertRateLimited(ResponseEntity<JsonNode> res, int limit) {
        assertThat(res.getStatusCode().value()).as("HTTP 状态，响应体 %s", res.getBody()).isEqualTo(429);
        assertRateLimitedBody(res.getBody(), limit, res);
    }

    private void assertError(ResponseEntity<JsonNode> res, int status, String code) {
        assertThat(res.getStatusCode().value()).as("HTTP 状态，响应体 %s", res.getBody()).isEqualTo(status);
        assertThat(res.getBody().get("code").asText()).isEqualTo(code);
    }

    /** SSE 接口的响应：客户端只接受事件流，TestRestTemplate 拿到的是字符串。流开始之前的错误是普通的 JSON 错误体 */
    private void assertRateLimitedBeforeStreaming(ResponseEntity<String> res, int limit) {
        assertThat(res.getStatusCode().value()).as("HTTP 状态，响应体 %s", res.getBody()).isEqualTo(429);
        assertRateLimitedBody(read(res.getBody()), limit, res);
    }

    private void assertErrorBeforeStreaming(ResponseEntity<String> res, int status, String code) {
        assertThat(res.getStatusCode().value()).as("HTTP 状态，响应体 %s", res.getBody()).isEqualTo(status);
        assertThat(read(res.getBody()).get("code").asText()).isEqualTo(code);
    }

    /** 429 rate_limited：统一外壳、data 为 null、不带 details；文案里的次数是实际配置的限额 */
    private static void assertRateLimitedBody(JsonNode body, int limit, ResponseEntity<?> res) {
        assertThat(body.get("code").asText()).isEqualTo("rate_limited");
        assertThat(body.get("message").asText()).isEqualTo("今天的 AI 使用次数已到上限（" + limit + " 次），明天再来吧");
        assertThat(body.get("data").isNull()).as("失败时 data 为 null，响应体 %s", body).isTrue();
        assertThat(body.has("details")).as("只有 validation_error 带 details，响应体 %s", body).isFalse();
        assertThat(body.fieldNames()).toIterable().containsExactly("code", "message", "data", "requestId");
        assertThat(body.get("requestId").asText()).isEqualTo(res.getHeaders().getFirst("X-Request-Id"));
    }

    // ---------- 工具：请求 ----------

    private User devLogin() {
        JsonNode data = Envelopes.data(post("/auth/dev-login",
                Map.of("displayName", "限额测试-" + UUID.randomUUID().toString().substring(0, 8)), null));
        assertThat(data.get("accessToken").asText()).isNotBlank();
        return new User(data.get("user").get("id").asLong(), data.get("accessToken").asText());
    }

    private long createConversation(User user) {
        ResponseEntity<JsonNode> created = post("/coach/conversations", null, user.accessToken());
        assertThat(created.getStatusCode().value()).isEqualTo(201);
        return Envelopes.data(created).get("id").asLong();
    }

    private List<String> messageRoles(long conversationId) {
        return jdbcTemplate.queryForList(
                "select role from message where conversation_id = ? order by id", String.class, conversationId);
    }

    private ResponseEntity<JsonNode> extract(User user) {
        return post("/training/extract", Map.of("text", TEXT), user.accessToken());
    }

    /** 和小程序 streamChat 一样：Accept 只要事件流 */
    private ResponseEntity<String> sendMessage(long conversationId, String content, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setAccept(MINIAPP_ACCEPT);
        headers.setBearerAuth(token);
        return rest.exchange(API + "/coach/conversations/" + conversationId + "/messages",
                HttpMethod.POST, new HttpEntity<>(Map.of("content", content), headers), String.class);
    }

    /** 自己拼 multipart 请求体，走真实 HTTP */
    private ResponseEntity<JsonNode> recognize(String token, byte[] content) {
        String boundary = "----quota-test-" + UUID.randomUUID().toString().substring(0, 8);
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.writeBytes(("--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"a.jpg\"\r\n"
                + "Content-Type: image/jpeg\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        body.writeBytes(content);
        body.writeBytes(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(new MediaType("multipart", "form-data", Map.of("boundary", boundary)));
        headers.setBearerAuth(token);
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        return rest.exchange(API + "/equipment/recognize", HttpMethod.POST,
                new HttpEntity<>(body.toByteArray(), headers), JsonNode.class);
    }

    /** 文件头是真实格式，后面的内容随便填：业务后端只看文件头 */
    private static byte[] jpeg(int length) {
        byte[] bytes = new byte[length];
        bytes[0] = (byte) 0xFF;
        bytes[1] = (byte) 0xD8;
        bytes[2] = (byte) 0xFF;
        bytes[3] = (byte) 0xE0;
        return bytes;
    }

    private JsonNode read(String json) {
        try {
            return mapper.readTree(json);
        } catch (Exception e) {
            throw new IllegalStateException("不是合法 JSON：" + json, e);
        }
    }

    private ResponseEntity<JsonNode> get(String path, String token) {
        return send(HttpMethod.GET, path, null, token);
    }

    private ResponseEntity<JsonNode> post(String path, Object body, String token) {
        return send(HttpMethod.POST, path, body, token);
    }

    private ResponseEntity<JsonNode> send(HttpMethod method, String path, Object body, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        if (body != null) {
            headers.setContentType(MediaType.APPLICATION_JSON);
        }
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return rest.exchange(API + path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }
}
