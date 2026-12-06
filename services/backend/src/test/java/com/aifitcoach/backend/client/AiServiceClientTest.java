package com.aifitcoach.backend.client;

import com.aifitcoach.backend.client.model.ChatMessage1;
import com.aifitcoach.backend.client.model.CoachChatRequest;
import com.aifitcoach.backend.client.model.EnvelopeEquipmentResult;
import com.aifitcoach.backend.client.model.EnvelopeTrainingLogResult;
import com.aifitcoach.backend.client.model.EquipmentRequest;
import com.aifitcoach.backend.client.model.EquipmentResult1;
import com.aifitcoach.backend.client.model.ExtractionRequest;
import com.aifitcoach.backend.client.model.UserContextSnapshot1;
import com.aifitcoach.backend.config.RequestContext;
import com.aifitcoach.backend.error.AiServiceException;
import com.aifitcoach.backend.error.AiServiceTimeoutException;
import com.aifitcoach.backend.support.FakeHttpServer;
import com.aifitcoach.backend.support.Fixtures;
import com.aifitcoach.backend.support.SchemaSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * AiServiceClient 对假服务（FakeHttpServer）的行为：请求头、请求体是否符合契约，上游的错误怎么映射。
 * 不启动 Spring，直接用构造器指向假服务地址。
 */
class AiServiceClientTest {

    private static final String TOKEN = "test-internal-token";
    private static final String SUCCESS_BODY;
    private static final JsonSchema EXTRACTION_REQUEST_SCHEMA;
    private static final JsonSchema CHAT_REQUEST_SCHEMA;
    private static final JsonSchema EQUIPMENT_REQUEST_SCHEMA;
    /** 故意只注册模块、不调日期配置：客户端自己要保证日期是字符串 */
    private static final ObjectMapper MAPPER = new ObjectMapper().findAndRegisterModules();

    /** 流式对话的 start 事件：advisories 是就医提醒 */
    private static final String STREAM_START =
            "{\"type\": \"start\", \"request_id\": \"up-stream-1\", \"advisories\": [\"你描述的情况可能需要及时就医评估\"]}";
    /** 流式对话的 meta 事件：比 RunMeta 多了 summary、summary_updated、new_pain_areas、disclaimer */
    private static final String STREAM_META =
            "{\"type\": \"meta\", \"request_id\": \"up-stream-1\", \"scenario\": \"coach_chat\","
                    + "\"prompt_version\": \"coach_chat@v2\", \"model\": \"glm-5.3-flashx\", \"provider\": \"openai_compat\","
                    + "\"calls\": [{\"step\": \"reply\", \"model\": \"glm-5.3-flashx\", \"tier\": \"fast\", \"status\": \"ok\", \"latency_ms\": 1200},"
                    + "{\"step\": \"summarize\", \"model\": \"glm-5.3-flashx\", \"tier\": \"fast\", \"status\": \"error\", \"error\": \"超时\"}],"
                    + "\"summary\": \"用户卧推时右肩前侧疼痛\", \"summary_updated\": true,"
                    + "\"safety_flags\": [\"pain_or_injury_mentioned\"], \"new_pain_areas\": [\"肩\"],"
                    + "\"disclaimer\": \"以上为一般性健身建议，不构成医疗诊断。\"}";
    private static final String STREAM_ERROR =
            "{\"type\": \"error\", \"code\": \"llm_error\", \"message\": \"模型调用失败：timeout\"}";

    static {
        try {
            SUCCESS_BODY = Fixtures.read(Fixtures.AI_TRAINING_EXTRACTION);
            EXTRACTION_REQUEST_SCHEMA = SchemaSupport.openApiComponent("ExtractionRequest");
            CHAT_REQUEST_SCHEMA = SchemaSupport.openApiComponent("CoachChatRequest");
            EQUIPMENT_REQUEST_SCHEMA = SchemaSupport.openApiComponent("EquipmentRequest");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterEach
    void clearRequestContext() {
        RequestContext.clear();
    }

    @Test
    void sendsInternalTokenAndRequestIdAndParsesEnvelope() throws Exception {
        try (FakeHttpServer server = FakeHttpServer.start(FakeHttpServer.Response.json(200, SUCCESS_BODY))) {
            setRequestId("rid-from-miniapp-1");

            EnvelopeTrainingLogResult envelope = clientFor(server, 5_000).trainingExtraction(request());

            FakeHttpServer.Request sent = server.lastRequest();
            assertThat(sent.method()).isEqualTo("POST");
            assertThat(sent.path()).isEqualTo("/internal/v1/ai/training-extraction");
            assertThat(sent.headers().getFirst("X-Internal-Token")).isEqualTo(TOKEN);
            assertThat(sent.headers().getFirst("X-Request-Id")).isEqualTo("rid-from-miniapp-1");
            assertThat(sent.headers().getFirst("Content-Type")).startsWith("application/json");
            // JDK HttpClient 默认会带「Upgrade: h2c」尝试升级 HTTP/2，AI 服务（uvicorn）在这种请求上读不到请求体
            // （联调实测回 422「请求体: Field required」）。这里用的 JDK 自带 HttpServer 不介意升级头，
            // 所以要直接断言请求形态：不升级。请求体本身仍是 chunked 传输，AI 服务读得到（联调实测）
            assertThat(sent.headers().getFirst("Upgrade")).isNull();

            JsonNode body = MAPPER.readTree(sent.body());
            assertThat(body.get("today").isTextual()).as("today 应是 YYYY-MM-DD 字符串").isTrue();
            assertThat(body.get("today").textValue()).isEqualTo("2026-12-04");
            assertThat(body.at("/context/nickname").textValue()).isEqualTo("小明");
            assertThat(body.at("/context/available_equipment").isArray()).isTrue();
            SchemaSupport.assertValid(EXTRACTION_REQUEST_SCHEMA, body, "发给 AI 服务的请求应符合 ai-service.openapi.json");

            assertThat(envelope.getData().getSession().getDate()).isEqualTo(LocalDate.of(2026, 12, 3));
            assertThat(envelope.getData().getExercises()).hasSize(3);
            assertThat(envelope.getMeta().getCalls()).hasSize(1);
            assertThat(envelope.getMeta().getCalls().get(0).getCostYuan()).isEqualByComparingTo("0.000123");
        }
    }

    @Test
    void generatesRequestIdWhenCalledOutsideHttpRequest() throws Exception {
        try (FakeHttpServer server = FakeHttpServer.start(FakeHttpServer.Response.json(200, SUCCESS_BODY))) {
            clientFor(server, 5_000).trainingExtraction(request());

            String sent = server.lastRequest().headers().getFirst("X-Request-Id");
            assertThat(sent).isNotBlank().doesNotContain("-");
        }
    }

    @Test
    void mapsUpstreamErrorEnvelopeToAiServiceExceptionKeepingCodeAndMessageForLogs() throws Exception {
        try (FakeHttpServer server = FakeHttpServer.start(FakeHttpServer.Response.json(502,
                "{\"error\":{\"code\":\"llm_error\",\"message\":\"模型调用失败：timeout\",\"request_id\":\"up-1\"}}"))) {
            assertThatThrownBy(() -> clientFor(server, 5_000).trainingExtraction(request()))
                    .isInstanceOf(AiServiceException.class)
                    .satisfies(e -> {
                        assertThat(((AiServiceException) e).getUpstreamCode()).isEqualTo("llm_error");
                        // 上游原文保留在异常里给服务端日志用；对外不外泄由 GlobalExceptionHandler 负责
                        assertThat(e.getMessage()).contains("模型调用失败：timeout");
                    });
        }
    }

    @Test
    void mapsUnauthorizedAndValidationErrorsFromUpstream() throws Exception {
        try (FakeHttpServer server = FakeHttpServer.start(FakeHttpServer.Response.json(401,
                "{\"error\":{\"code\":\"unauthorized\",\"message\":\"invalid token\",\"request_id\":\"up-2\"}}"))) {
            assertThatThrownBy(() -> clientFor(server, 5_000).trainingExtraction(request()))
                    .isInstanceOf(AiServiceException.class)
                    .satisfies(e -> assertThat(((AiServiceException) e).getUpstreamCode()).isEqualTo("unauthorized"));
        }
        try (FakeHttpServer server = FakeHttpServer.start(FakeHttpServer.Response.json(422,
                "{\"error\":{\"code\":\"validation_error\",\"message\":\"context: age must be >= 0\",\"request_id\":\"up-3\"}}"))) {
            assertThatThrownBy(() -> clientFor(server, 5_000).trainingExtraction(request()))
                    .isInstanceOf(AiServiceException.class)
                    .satisfies(e -> assertThat(((AiServiceException) e).getUpstreamCode()).isEqualTo("validation_error"));
        }
    }

    @Test
    void nonJsonErrorBodyFallsBackToStatusCode() throws Exception {
        try (FakeHttpServer server = FakeHttpServer.start(new FakeHttpServer.Response(502, "<html>Bad Gateway</html>"))) {
            assertThatThrownBy(() -> clientFor(server, 5_000).trainingExtraction(request()))
                    .isInstanceOf(AiServiceException.class)
                    .hasMessageContaining("502")
                    .satisfies(e -> assertThat(((AiServiceException) e).getUpstreamCode()).isNull());
        }
    }

    @Test
    void readTimeoutBecomesAiServiceTimeoutException() throws Exception {
        try (FakeHttpServer server = FakeHttpServer.start(() -> {
            Thread.sleep(1500);
            return FakeHttpServer.Response.json(200, SUCCESS_BODY);
        })) {
            assertThatThrownBy(() -> clientFor(server, 300).trainingExtraction(request()))
                    .isInstanceOf(AiServiceTimeoutException.class);
        }
    }

    @Test
    void unreachableServiceBecomesServiceErrorNotTimeout() throws Exception {
        AiServiceClient client = new AiServiceClient(FakeHttpServer.closedPortUrl(), TOKEN, 5_000, MAPPER);

        assertThatThrownBy(() -> client.trainingExtraction(request()))
                .isInstanceOf(AiServiceException.class)
                .isNotInstanceOf(AiServiceTimeoutException.class);
    }

    @Test
    void successStatusWithUnusableBodyBecomesServiceError() throws Exception {
        // 不是 JSON、缺 data、缺 meta：HTTP 200 但信封不完整，也算「返回的内容不合格」，不能留 null 给业务层
        for (String body : List.of("not json at all", "{}", "{\"data\":{}}", "{\"meta\":{}}")) {
            try (FakeHttpServer server = FakeHttpServer.start(FakeHttpServer.Response.json(200, body))) {
                assertThatThrownBy(() -> clientFor(server, 5_000).trainingExtraction(request()))
                        .as("响应体 %s", body)
                        .isInstanceOf(AiServiceException.class)
                        .isNotInstanceOf(AiServiceTimeoutException.class);
            }
        }
    }

    // ---------- 流式对话 ----------

    @Test
    void coachChatStreamSendsTokenAndRequestIdAndDeliversEventsAsTheyArrive() throws Exception {
        // 假服务写出 start 后停住，等客户端真的把 start 交出来（countDown）再写后面的。
        // 如果客户端是等全部到齐才处理，这里会一直等到超时，releasedInTime 就是 false
        CountDownLatch startDelivered = new CountDownLatch(1);
        AtomicBoolean releasedInTime = new AtomicBoolean();
        try (FakeHttpServer server = FakeHttpServer.startStream(out -> {
            // 冒号开头的是 SSE 注释行（心跳），不算事件
            out.write(": ping\n\n".getBytes(StandardCharsets.UTF_8));
            FakeHttpServer.sse(out, STREAM_START);
            releasedInTime.set(startDelivered.await(10, TimeUnit.SECONDS));
            FakeHttpServer.sse(out, "{\"type\": \"delta\", \"text\": \"肩前侧\"}");
            FakeHttpServer.sse(out, "{\"type\": \"delta\", \"text\": \"疼痛\"}");
            FakeHttpServer.sse(out, STREAM_META);
        })) {
            setRequestId("rid-chat-1");
            List<AiStreamEvent> events = new ArrayList<>();
            AtomicReference<String> typeSeenWhenStartArrived = new AtomicReference<>();

            clientFor(server, 5_000).coachChatStream(chatRequest(), event -> {
                if (events.isEmpty()) {
                    typeSeenWhenStartArrived.set(event.type());
                }
                events.add(event);
                startDelivered.countDown();
            });

            assertThat(releasedInTime.get()).as("start 要在后面的内容写出之前就交给调用方").isTrue();
            assertThat(typeSeenWhenStartArrived.get()).isEqualTo("start");

            FakeHttpServer.Request sent = server.lastRequest();
            assertThat(sent.method()).isEqualTo("POST");
            assertThat(sent.path()).isEqualTo("/internal/v1/ai/coach-chat/stream");
            assertThat(sent.headers().getFirst("X-Internal-Token")).isEqualTo(TOKEN);
            assertThat(sent.headers().getFirst("X-Request-Id")).isEqualTo("rid-chat-1");
            assertThat(sent.headers().getFirst("Content-Type")).startsWith("application/json");
            assertThat(sent.headers().getFirst("Upgrade")).isNull();
            JsonNode body = MAPPER.readTree(sent.body());
            SchemaSupport.assertValid(CHAT_REQUEST_SCHEMA, body, "发给 AI 服务的对话请求应符合 ai-service.openapi.json");
            assertThat(body.at("/messages/2/role").textValue()).as("最后一条必须是 user").isEqualTo("user");
            assertThat(body.get("summary").textValue()).isEqualTo("用户练胸时右肩不适");
            assertThat(body.at("/context/nickname").textValue()).isEqualTo("小明");

            assertThat(events).extracting(AiStreamEvent::type).containsExactly("start", "delta", "delta", "meta");
            assertThat(events.get(0).advisories()).containsExactly("你描述的情况可能需要及时就医评估");
            assertThat(events.get(1).text()).isEqualTo("肩前侧");
            assertThat(events.get(2).text()).isEqualTo("疼痛");
            assertThat(events.get(3).meta().summary()).isEqualTo("用户卧推时右肩前侧疼痛");
            assertThat(events.get(3).meta().summaryUpdated()).isTrue();
            assertThat(events.get(3).meta().safetyFlags()).containsExactly("pain_or_injury_mentioned");
            assertThat(events.get(3).meta().newPainAreas()).containsExactly("肩");
            assertThat(events.get(3).meta().disclaimer()).startsWith("以上为一般性健身建议");
            assertThat(events.get(3).meta().requestId()).isEqualTo("up-stream-1");
            assertThat(events.get(3).meta().scenario()).isEqualTo("coach_chat");
            assertThat(events.get(3).meta().calls()).hasSize(2);
            assertThat(events.get(3).meta().calls().get(1).getStatus()).isEqualTo("error");
        }
    }

    @Test
    void coachChatStreamPassesUpstreamErrorEventToTheCaller() throws Exception {
        try (FakeHttpServer server = FakeHttpServer.startStream(out -> {
            FakeHttpServer.sse(out, STREAM_START);
            FakeHttpServer.sse(out, STREAM_ERROR);
        })) {
            List<AiStreamEvent> events = new ArrayList<>();

            clientFor(server, 5_000).coachChatStream(chatRequest(), events::add);

            assertThat(events).extracting(AiStreamEvent::type).containsExactly("start", "error");
            assertThat(events.get(1).code()).isEqualTo("llm_error");
            assertThat(events.get(1).message()).isEqualTo("模型调用失败：timeout");
        }
    }

    @Test
    void coachChatStreamMapsHttpErrorsBeforeTheStreamStarts() throws Exception {
        try (FakeHttpServer server = FakeHttpServer.start(FakeHttpServer.Response.json(401,
                "{\"error\":{\"code\":\"unauthorized\",\"message\":\"invalid token\",\"request_id\":\"up-9\"}}"))) {
            assertThatThrownBy(() -> clientFor(server, 5_000).coachChatStream(chatRequest(), event -> { }))
                    .isInstanceOf(AiServiceException.class)
                    .satisfies(e -> assertThat(((AiServiceException) e).getUpstreamCode()).isEqualTo("unauthorized"));
        }
        try (FakeHttpServer server = FakeHttpServer.start(FakeHttpServer.Response.json(422,
                "{\"error\":{\"code\":\"validation_error\",\"message\":\"messages: 最后一条消息必须是 user\",\"request_id\":\"up-10\"}}"))) {
            assertThatThrownBy(() -> clientFor(server, 5_000).coachChatStream(chatRequest(), event -> { }))
                    .isInstanceOf(AiServiceException.class)
                    .satisfies(e -> assertThat(((AiServiceException) e).getUpstreamCode()).isEqualTo("validation_error"));
        }
    }

    @Test
    void coachChatStreamTimesOutWhileWaitingForTheResponseHeaders() throws Exception {
        try (FakeHttpServer server = FakeHttpServer.start(() -> {
            Thread.sleep(1500);
            return new FakeHttpServer.Response(200, "data: " + STREAM_START + "\n\n");
        })) {
            assertThatThrownBy(() -> clientFor(server, 300).coachChatStream(chatRequest(), event -> { }))
                    .isInstanceOf(AiServiceTimeoutException.class);
        }
    }

    @Test
    void coachChatStreamTimesOutWhenNoEventEverArrives() throws Exception {
        // 响应头已经到了，但一个事件都没有：JDK HttpClient 的请求超时管不到这里，靠客户端自己的看门狗
        try (FakeHttpServer server = FakeHttpServer.startStream(out -> Thread.sleep(1_500))) {
            // 计时只包住调用本身：假服务的线程要睡满才会结束，close() 会等它
            long started = System.nanoTime();

            assertThatThrownBy(() -> clientFor(server, 300).coachChatStream(chatRequest(), event -> { }))
                    .isInstanceOf(AiServiceTimeoutException.class);

            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(1));
        }
    }

    @Test
    void coachChatStreamTimesOutWhenTheUpstreamStallsMidStream() throws Exception {
        try (FakeHttpServer server = FakeHttpServer.startStream(out -> {
            FakeHttpServer.sse(out, STREAM_START);
            FakeHttpServer.sse(out, "{\"type\": \"delta\", \"text\": \"肩前侧\"}");
            Thread.sleep(1_500);
            FakeHttpServer.sse(out, STREAM_META);
        })) {
            List<String> types = new ArrayList<>();
            long started = System.nanoTime();

            assertThatThrownBy(() -> clientFor(server, 500).coachChatStream(chatRequest(), event -> types.add(event.type())))
                    .isInstanceOf(AiServiceTimeoutException.class);

            // 停住之前的事件已经交出去了；停住之后要马上失败，而不是等上游自己结束
            assertThat(types).containsExactly("start", "delta");
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(1));
        }
    }

    @Test
    void coachChatStreamKeepsGoingWhenEventsKeepComing() throws Exception {
        // 总时长超过超时没关系：看门狗量的是「多久没有新内容」
        try (FakeHttpServer server = FakeHttpServer.startStream(out -> {
            FakeHttpServer.sse(out, STREAM_START);
            for (int i = 0; i < 3; i++) {
                Thread.sleep(400);
                FakeHttpServer.sse(out, "{\"type\": \"delta\", \"text\": \"一段\"}");
            }
            FakeHttpServer.sse(out, STREAM_META);
        })) {
            List<AiStreamEvent> events = new ArrayList<>();

            clientFor(server, 1_000).coachChatStream(chatRequest(), events::add);

            assertThat(events).extracting(AiStreamEvent::type).containsExactly("start", "delta", "delta", "delta", "meta");
        }
    }

    @Test
    void coachChatStreamPropagatesCallbackExceptionsUnchangedAndStopsReading() throws Exception {
        // 回调里抛异常（业务后端这边客户端断开了）：要原样交给调用方，不能被包装成「AI 服务出错」
        IllegalStateException boom = new IllegalStateException("客户端断开");
        try (FakeHttpServer server = FakeHttpServer.startStream(out -> {
            FakeHttpServer.sse(out, STREAM_START);
            Thread.sleep(300);
            FakeHttpServer.sse(out, STREAM_META);
        })) {
            List<String> types = new ArrayList<>();

            assertThatThrownBy(() -> clientFor(server, 5_000).coachChatStream(chatRequest(), event -> {
                types.add(event.type());
                throw boom;
            })).isSameAs(boom);

            assertThat(types).containsExactly("start");
        }
    }

    @Test
    void coachChatStreamTreatsUnparsableEventsAsServiceError() throws Exception {
        try (FakeHttpServer server = FakeHttpServer.startStream(out -> FakeHttpServer.sse(out, "{not json"))) {
            assertThatThrownBy(() -> clientFor(server, 5_000).coachChatStream(chatRequest(), event -> { }))
                    .isInstanceOf(AiServiceException.class)
                    .hasMessageContaining("SSE");
        }
    }

    @Test
    void unreachableServiceBecomesServiceErrorForStreamToo() throws Exception {
        AiServiceClient client = new AiServiceClient(FakeHttpServer.closedPortUrl(), TOKEN, 5_000, MAPPER);

        assertThatThrownBy(() -> client.coachChatStream(chatRequest(), event -> { }))
                .isInstanceOf(AiServiceException.class);
    }

    // ---------- 器械识别 ----------

    @Test
    void equipmentRecognitionSendsBase64ImageWithTokenAndParsesEnvelope() throws Exception {
        try (FakeHttpServer server = FakeHttpServer.start(FakeHttpServer.Response.json(200,
                Fixtures.read(Fixtures.AI_EQUIPMENT_RECOGNITION)))) {
            setRequestId("rid-eq-1");

            EnvelopeEquipmentResult envelope = clientFor(server, 5_000).equipmentRecognition(equipmentRequest());

            FakeHttpServer.Request sent = server.lastRequest();
            assertThat(sent.method()).isEqualTo("POST");
            assertThat(sent.path()).isEqualTo("/internal/v1/ai/equipment-recognition");
            assertThat(sent.headers().getFirst("X-Internal-Token")).isEqualTo(TOKEN);
            assertThat(sent.headers().getFirst("X-Request-Id")).isEqualTo("rid-eq-1");
            assertThat(sent.headers().getFirst("Content-Type")).startsWith("application/json");
            assertThat(sent.headers().getFirst("Upgrade")).isNull();
            JsonNode body = MAPPER.readTree(sent.body());
            SchemaSupport.assertValid(EQUIPMENT_REQUEST_SCHEMA, body, "发给 AI 服务的器械识别请求应符合 ai-service.openapi.json");
            assertThat(body.get("image_base64").textValue())
                    .isEqualTo(Base64.getEncoder().encodeToString(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 1, 2}));
            assertThat(body.get("mime").textValue()).isEqualTo("image/jpeg");
            assertThat(body.get("user_hint").textValue()).isEqualTo("坐姿划船的那个机器");
            assertThat(body.at("/context/nickname").textValue()).isEqualTo("小明");

            assertThat(envelope.getData().getEquipmentId()).isEqualTo("machine_row_station");
            assertThat(envelope.getData().getSource()).isEqualTo(EquipmentResult1.SourceEnum.KNOWLEDGE_BASE);
            assertThat(envelope.getData().getGuide().getSetup()).hasSize(3);
            assertThat(envelope.getData().getPersonalization().getSuitable()).isTrue();
            assertThat(envelope.getMeta().getCalls()).hasSize(2);
            assertThat(envelope.getMeta().getCalls().get(1).getStep()).isEqualTo("personalize");
        }
    }

    @Test
    void equipmentRecognitionMapsUpstreamErrorsAndUnusableEnvelope() throws Exception {
        try (FakeHttpServer server = FakeHttpServer.start(FakeHttpServer.Response.json(502,
                "{\"error\":{\"code\":\"llm_error\",\"message\":\"视觉模型调用失败\",\"request_id\":\"up-11\"}}"))) {
            assertThatThrownBy(() -> clientFor(server, 5_000).equipmentRecognition(equipmentRequest()))
                    .isInstanceOf(AiServiceException.class)
                    .satisfies(e -> assertThat(((AiServiceException) e).getUpstreamCode()).isEqualTo("llm_error"));
        }
        try (FakeHttpServer server = FakeHttpServer.start(FakeHttpServer.Response.json(200, "{\"meta\":{}}"))) {
            assertThatThrownBy(() -> clientFor(server, 5_000).equipmentRecognition(equipmentRequest()))
                    .isInstanceOf(AiServiceException.class);
        }
    }

    private static AiServiceClient clientFor(FakeHttpServer server, int timeoutMillis) {
        return new AiServiceClient(server.baseUrl(), TOKEN, timeoutMillis, MAPPER);
    }

    private static CoachChatRequest chatRequest() {
        return new CoachChatRequest()
                .messages(List.of(
                        new ChatMessage1().role(ChatMessage1.RoleEnum.USER).content("我卧推的时候右肩前面有点疼"),
                        new ChatMessage1().role(ChatMessage1.RoleEnum.ASSISTANT).content("先停下来，做一组肩部热身"),
                        new ChatMessage1().role(ChatMessage1.RoleEnum.USER).content("那还能继续练吗")))
                .summary("用户练胸时右肩不适")
                .context(new UserContextSnapshot1().nickname("小明").age(28).availableEquipment(List.of("哑铃")));
    }

    private static EquipmentRequest equipmentRequest() {
        return new EquipmentRequest()
                .imageBase64(Base64.getEncoder().encodeToString(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 1, 2}))
                .mime(EquipmentRequest.MimeEnum.JPEG)
                .userHint("坐姿划船的那个机器")
                .context(new UserContextSnapshot1().nickname("小明").availableEquipment(List.of("固定器械")));
    }

    private static ExtractionRequest request() {
        return new ExtractionRequest()
                .text("昨天练肩，哑铃肩推 20kg 3x12")
                .today(LocalDate.of(2026, 12, 4))
                .context(new UserContextSnapshot1()
                        .nickname("小明")
                        .age(28)
                        .availableEquipment(List.of("哑铃")));
    }

    private static void setRequestId(String requestId) {
        RequestContext.Context ctx = new RequestContext.Context();
        ctx.setRequestId(requestId);
        RequestContext.set(ctx);
    }
}
