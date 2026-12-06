package com.aifitcoach.backend.client;

import com.aifitcoach.backend.client.model.CoachChatRequest;
import com.aifitcoach.backend.client.model.EnvelopeEquipmentResult;
import com.aifitcoach.backend.client.model.EnvelopeTrainingLogResult;
import com.aifitcoach.backend.client.model.EquipmentRequest;
import com.aifitcoach.backend.client.model.ExtractionRequest;
import com.aifitcoach.backend.config.AppProperties;
import com.aifitcoach.backend.config.RequestContext;
import com.aifitcoach.backend.error.AiServiceException;
import com.aifitcoach.backend.error.AiServiceTimeoutException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.SocketTimeoutException;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.stream.StreamSupport;

/**
 * AI 服务门面：请求模型和响应模型直接用 openapi-generator 按
 * contracts/ai-service.openapi.json 生成的类（client.model 包，snake_case JSON）。
 *
 * 这里负责三件事：
 * 1. 带上 X-Internal-Token，并透传和本次 HTTP 请求相同的 X-Request-Id（两边日志对得上）；
 * 2. 把 AI 服务的错误响应 {error:{code,message,request_id}} 转成 AiServiceException（对外 502 ai_service_error）；
 * 3. 超时转成 AiServiceTimeoutException（对外 504 ai_service_timeout）。
 * 流式对话没有信封：上游的 SSE 事件逐个回调给调用方，出错时的异常和上面两种一致。
 */
@Component
public class AiServiceClient {

    private final RestClient restClient;
    private final String internalToken;
    private final ObjectMapper mapper;
    private final int timeoutMillis;
    /** 流式对话的看门狗：上游停住太久时关掉输入流。守护线程，不挡 JVM 退出 */
    private final ScheduledExecutorService stallGuard;

    // 有两个构造器时 Spring 不会自己挑，必须指明这个是给容器用的
    @Autowired
    public AiServiceClient(AppProperties props, ObjectMapper mapper) {
        this(props.getAi().getBaseUrl(), props.getAi().getInternalToken(),
                props.getAi().getTimeoutSeconds() * 1000, mapper);
    }

    /** 测试用构造器：可以指到假服务、给更短的超时 */
    public AiServiceClient(String baseUrl, String internalToken, int timeoutMillis, ObjectMapper mapper) {
        this.internalToken = internalToken;
        this.timeoutMillis = timeoutMillis;
        // 契约里的日期是 YYYY-MM-DD 字符串。Jackson 默认把 LocalDate 写成 [2026,12,4] 数组，AI 服务会 422；
        // 容器里的 ObjectMapper 已经关了这个写法，这里再关一次，免得换一个 mapper 传进来就悄悄坏掉
        this.mapper = mapper.copy()
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                // 同理：上游以后多给一个字段不算解析失败（容器的 mapper 默认忽略未知字段，这里不依赖调用方的配置）
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        // 不用 SimpleClientHttpRequestFactory（HttpURLConnection）：它以流式发请求体，上游回 401 时 JDK 会抛
        // HttpRetryException（cannot retry due to server authentication），AI 服务的错误体反而读不到，
        // 日志里会被错记成「连不上」。JDK 自带的 HttpClient 把 401 当普通响应，还能分别设置连接和读取超时。
        // 必须固定 HTTP/1.1：JDK HttpClient 默认会先发带「Upgrade: h2c」的 HTTP/1.1 请求尝试升级 HTTP/2，
        // 而 AI 服务（uvicorn）在这种请求上读不到请求体，直接回 422「请求体: Field required」（联调实测）。
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder()
                        .version(HttpClient.Version.HTTP_1_1)
                        .connectTimeout(Duration.ofSeconds(5))
                        .build());
        factory.setReadTimeout(Duration.ofMillis(timeoutMillis));
        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(factory)
                // RestClient 自建的 ObjectMapper 没有 Spring 的日期配置；统一用上面这一个
                .messageConverters(converters -> {
                    converters.removeIf(c -> c instanceof MappingJackson2HttpMessageConverter);
                    converters.add(new MappingJackson2HttpMessageConverter(this.mapper));
                })
                .build();
        this.stallGuard = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "ai-stream-stall-guard");
            thread.setDaemon(true);
            return thread;
        });
    }

    @PreDestroy
    void shutdown() {
        stallGuard.shutdownNow();
    }

    /** 训练记录抽取：POST /internal/v1/ai/training-extraction */
    public EnvelopeTrainingLogResult trainingExtraction(ExtractionRequest request) {
        EnvelopeTrainingLogResult envelope =
                post("/internal/v1/ai/training-extraction", request, EnvelopeTrainingLogResult.class);
        // HTTP 200 但结构不对也算上游出错：留成 null 的话业务层会 NPE，对外变成 500
        if (envelope == null || envelope.getData() == null || envelope.getMeta() == null) {
            throw new AiServiceException("AI 服务响应缺少 data 或 meta", null);
        }
        return envelope;
    }

    /** 器械识别：POST /internal/v1/ai/equipment-recognition */
    public EnvelopeEquipmentResult equipmentRecognition(EquipmentRequest request) {
        EnvelopeEquipmentResult envelope =
                post("/internal/v1/ai/equipment-recognition", request, EnvelopeEquipmentResult.class);
        if (envelope == null || envelope.getData() == null || envelope.getMeta() == null) {
            throw new AiServiceException("AI 服务响应缺少 data 或 meta", null);
        }
        return envelope;
    }

    /**
     * 私教对话（流式）：POST /internal/v1/ai/coach-chat/stream。
     * 上游的每个 SSE 事件按到达顺序交给 onEvent；返回时上游连接已经关闭。
     * 回调抛出的异常原样交给调用方（比如客户端断开），这时上游连接同样会被关掉。
     */
    public void coachChatStream(CoachChatRequest request, Consumer<AiStreamEvent> onEvent) {
        // 看门狗在 lambda 里置位、在 catch 里读
        AtomicBoolean stalled = new AtomicBoolean();
        try {
            restClient.post()
                    .uri("/internal/v1/ai/coach-chat/stream")
                    .header("X-Internal-Token", internalToken)
                    .header("X-Request-Id", currentRequestId())
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.TEXT_EVENT_STREAM)
                    .body(request)
                    .exchange((req, res) -> {
                        if (res.getStatusCode().isError()) {
                            throw toServiceException(res);
                        }
                        readEventStream(res.getBody(), stalled, onEvent);
                        return null;
                    });
        } catch (AiServiceException | AiServiceTimeoutException e) {
            throw e;
        } catch (RestClientException e) {
            // 流开始之后停住（超过 timeout 没有新内容）由看门狗发现：JDK HttpClient 的请求超时只管到响应头
            if (stalled.get() || isTimeout(e)) {
                throw new AiServiceTimeoutException();
            }
            throw serviceError(e, "连不上 AI 服务，或者流中途断开：");
        }
    }

    /** 发 JSON POST 并把信封解析成 type；上游的错误响应、超时、连不上都在这里转成异常 */
    private <T> T post(String path, Object request, Class<T> type) {
        try {
            return restClient.post()
                    .uri(path)
                    .header("X-Internal-Token", internalToken)
                    .header("X-Request-Id", currentRequestId())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .onStatus(status -> status.isError(), (req, res) -> {
                        throw toServiceException(res);
                    })
                    .body(type);
        } catch (AiServiceException | AiServiceTimeoutException e) {
            throw e;
        } catch (RestClientException e) {
            throw serviceError(e, "无法连接 AI 服务：");
        }
    }

    private String currentRequestId() {
        String requestId = RequestContext.requestId();
        return requestId == null || requestId.isBlank()
                ? UUID.randomUUID().toString().replace("-", "")
                : requestId;
    }

    /** 解析 AI 服务的统一错误格式 {error:{code,message,request_id}} */
    private AiServiceException toServiceException(ClientHttpResponse res) throws IOException {
        int status = res.getStatusCode().value();
        String upstreamCode = null;
        String message = null;
        try {
            JsonNode node = mapper.readTree(new String(res.getBody().readAllBytes(), StandardCharsets.UTF_8));
            JsonNode error = node == null ? null : node.get("error");
            if (error != null && error.isObject()) {
                upstreamCode = error.path("code").asText(null);
                message = error.path("message").asText(null);
            }
        } catch (IOException ignored) {
            // 错误体解析不出来就用兜底文案
        }
        if (message == null) {
            message = "AI 服务返回错误（HTTP " + status + "）";
        }
        return new AiServiceException(message, upstreamCode);
    }

    /** RestClientException → 对外的两种 AI 服务异常。ioMessage 用在连接类失败的前面，按调用场景写 */
    private static RuntimeException serviceError(RestClientException e, String ioMessage) {
        // 超时可能出现在两个阶段：等响应头时是 ResourceAccessException；响应头到了、读响应体时才超时，
        // 会被 RestClient 包成 UnknownContentTypeException。所以先按原因链里有没有超时来判断
        if (isTimeout(e)) {
            return new AiServiceTimeoutException();
        }
        if (e instanceof ResourceAccessException) {
            return new AiServiceException(ioMessage + e.getMessage(), null);
        }
        // 响应不是合法 JSON 之类的失败
        return new AiServiceException("AI 服务响应无法解析：" + e.getMessage(), null);
    }

    private static boolean isTimeout(Throwable e) {
        while (e != null) {
            // JDK HttpClient 的超时在 Spring 6.1 里被包成 IOException，原因链末端是 TimeoutException
            // （新版 Spring 才是 HttpTimeoutException）；SocketTimeoutException 来自 HttpURLConnection
            if (e instanceof SocketTimeoutException || e instanceof HttpTimeoutException
                    || e instanceof TimeoutException) {
                return true;
            }
            e = e.getCause();
        }
        return false;
    }

    /**
     * 按行读上游的 SSE：空行分帧，只取 data 字段（一个事件一行 data: <json>）。
     * JDK HttpClient 的请求超时只管到响应头为止，响应体是边读边到的，所以流中途停住要自己计时：
     * 超过 timeout 没读到新的一行，看门狗就关掉输入流，阻塞中的 read 随即抛异常。
     */
    private void readEventStream(InputStream body, AtomicBoolean stalled, Consumer<AiStreamEvent> onEvent)
            throws IOException {
        ScheduledFuture<?> watchdog = armStallGuard(body, stalled);
        StringBuilder data = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                watchdog.cancel(false);
                watchdog = armStallGuard(body, stalled);
                if (line.isEmpty()) {
                    dispatch(data, onEvent);
                } else if (line.startsWith("data:")) {
                    // 冒号后面的一个空格属于分隔符，不属于内容
                    String payload = line.substring(5);
                    if (payload.startsWith(" ")) {
                        payload = payload.substring(1);
                    }
                    data.append(payload).append('\n');
                }
                // event / id / retry 字段和注释行（以冒号开头）用不到，忽略
            }
        } finally {
            watchdog.cancel(false);
        }
    }

    /** 一个事件结束了：data 是多行时用换行拼回一个 JSON 文本 */
    private void dispatch(StringBuilder data, Consumer<AiStreamEvent> onEvent) {
        if (data.isEmpty()) {
            return;
        }
        String json = data.substring(0, data.length() - 1);
        data.setLength(0);
        JsonNode node;
        try {
            node = mapper.readTree(json);
        } catch (JsonProcessingException e) {
            throw new AiServiceException("AI 服务的 SSE 事件不是合法 JSON：" + json, null);
        }
        AiStreamEvent event;
        try {
            event = parseEvent(node);
        } catch (JsonProcessingException e) {
            throw new AiServiceException("AI 服务的 SSE 事件解析失败：" + json, null);
        }
        // 回调的异常要原样交给调用方，不能和上面两种上游出错混在一起
        onEvent.accept(event);
    }

    /** 事件格式见 ai-service-interfaces.md 第 6 节。不在约定里的 type 原样交给调用方决定要不要转发 */
    private AiStreamEvent parseEvent(JsonNode node) throws JsonProcessingException {
        String type = node.path("type").asText("");
        return switch (type) {
            case "start" -> new AiStreamEvent("start", strings(node.get("advisories")), null, null, null, null);
            case "delta" -> new AiStreamEvent("delta", null, node.path("text").asText(""), null, null, null);
            case "meta" -> new AiStreamEvent("meta", null, null, mapper.treeToValue(node, AiStreamMeta.class), null, null);
            case "error" -> new AiStreamEvent("error", null, null, null,
                    node.path("code").asText(null), node.path("message").asText(null));
            default -> new AiStreamEvent(type, null, null, null, null, null);
        };
    }

    private ScheduledFuture<?> armStallGuard(InputStream body, AtomicBoolean stalled) {
        return stallGuard.schedule(() -> {
            stalled.set(true);
            try {
                body.close();
            } catch (IOException ignored) {
                // 关不掉也无妨，最多是读线程多等一会儿
            }
        }, timeoutMillis, TimeUnit.MILLISECONDS);
    }

    private static List<String> strings(JsonNode array) {
        return array == null || !array.isArray()
                ? List.of()
                : StreamSupport.stream(array.spliterator(), false).map(JsonNode::asText).toList();
    }
}
