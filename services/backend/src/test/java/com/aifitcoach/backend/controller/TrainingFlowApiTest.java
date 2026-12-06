package com.aifitcoach.backend.controller;

import com.aifitcoach.backend.client.AiServiceClient;
import com.aifitcoach.backend.client.model.EnvelopeTrainingLogResult;
import com.aifitcoach.backend.client.model.ExtractionRequest;
import com.aifitcoach.backend.client.model.RunMeta1;
import com.aifitcoach.backend.client.model.TrainingLogResult1;
import com.aifitcoach.backend.error.AiServiceException;
import com.aifitcoach.backend.error.AiServiceTimeoutException;
import com.aifitcoach.backend.support.Envelopes;
import com.aifitcoach.backend.support.Fixtures;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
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

import java.io.IOException;
import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

/**
 * 控制器全流程，走真实 HTTP（随机端口）：过滤器的 X-Request-Id、拦截器的 401、错误体格式、入库与查询。
 * AI 客户端用 @MockBean 打桩，响应内容取自 fixtures/ai-training-extraction.json，不触达真实 AI 服务。
 * 每个用例各自 dev-login 一个新用户，互不依赖，也不假设库是空的。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class TrainingFlowApiTest {

    private static final String API = "/api/v1";
    private static final String TEXT = "昨天练肩，哑铃肩推 20kg 3x12";

    private static final String AI_SUCCESS_RESPONSE = loadFixture();

    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private ObjectMapper mapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    /** AI 客户端打桩 */
    @MockBean
    private AiServiceClient aiServiceClient;

    private record User(long id, String accessToken, String refreshToken) {
    }

    @BeforeEach
    void useJdkHttpClient() {
        // TestRestTemplate 默认走 HttpURLConnection：带请求体的 POST/PUT 遇到 401 时 JDK 会抛
        // HttpRetryException（cannot retry due to server authentication, in streaming mode），就没法测「未登录 401」。
        // 小程序和浏览器没有这个问题，只影响 Java 这边的测试客户端。HTTP/1.1 和生产用的 AiServiceClient 保持一致。
        rest.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()));
    }

    private static String loadFixture() {
        try {
            return Fixtures.read(Fixtures.AI_TRAINING_EXTRACTION);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------- 训练记录主流程 ----------

    @Test
    void fullFlow_extractSaveListGetDelete() {
        User user = devLogin();
        stubAi(AI_SUCCESS_RESPONSE);
        int logsBefore = aiCallLogs("fixture-request-id");

        // extract：把卡片原样拿回来
        ResponseEntity<JsonNode> extract = send(HttpMethod.POST, "/training/extract",
                Map.of("text", TEXT, "date", "2026-12-04"), user.accessToken(), "rid-flow-1");

        assertThat(extract.getStatusCode().value()).isEqualTo(200);
        assertThat(extract.getHeaders().getFirst("X-Request-Id")).isEqualTo("rid-flow-1");
        JsonNode card = Envelopes.data(extract);
        assertThat(card.get("requestId").asText()).isEqualTo("rid-flow-1");
        assertThat(card.get("date").asText()).isEqualTo("2026-12-03");
        assertThat(card.get("dateText").asText()).isEqualTo("昨天");
        assertThat(card.get("name").asText()).isEqualTo("练肩");
        assertThat(card.get("durationMin").asInt()).isEqualTo(50);
        assertThat(card.get("sessionRpe").decimalValue()).isEqualByComparingTo("7");
        assertThat(card.get("bodyParts")).extracting(JsonNode::asText).containsExactly("肩");
        assertThat(card.get("exercises")).hasSize(3);
        assertThat(card.at("/exercises/0/match/status").asText()).isEqualTo("alias");
        assertThat(card.at("/exercises/0/sets")).hasSize(4);
        assertThat(card.at("/exercises/0/sets/0/weightKg").decimalValue()).isEqualByComparingTo("20");
        assertThat(card.at("/exercises/0/sets/0/rpe").isNull()).isTrue();
        assertThat(card.at("/exercises/0/sets/3/weightKg").decimalValue()).isEqualByComparingTo("45.36");
        assertThat(card.at("/exercises/0/sets/3/unitConverted").asBoolean()).isTrue();
        // ambiguous：exerciseId 为 null，candidates 给出带 id 的候选
        assertThat(card.at("/exercises/1/match/status").asText()).isEqualTo("ambiguous");
        assertThat(card.at("/exercises/1/exerciseId").isNull()).isTrue();
        assertThat(card.at("/exercises/1/match/candidates")).extracting(c -> c.get("name").asText())
                .containsExactly("哑铃飞鸟", "绳索夹胸");
        assertThat(card.at("/exercises/1/match/candidates")).extracting(c -> c.get("id").asText())
                .containsExactly("dumbbell_flye", "cable_crossover");
        assertThat(card.at("/feedback/soreness/0/area").asText()).isEqualTo("右肩");
        assertThat(card.get("warnings")).hasSize(2);
        assertThat(card.get("unresolved")).hasSize(1);
        assertThat(card.get("safetyFlags").isArray()).isTrue();
        assertThat(card.get("advisories")).isEmpty();
        // 抽取不入库
        assertThat(Envelopes.data(get("/training/sessions", user.accessToken())).get("items")).isEmpty();

        // 发给 AI 服务的请求：原话、手机上的今天、用户上下文
        ArgumentCaptor<ExtractionRequest> toAi = ArgumentCaptor.forClass(ExtractionRequest.class);
        verify(aiServiceClient).trainingExtraction(toAi.capture());
        assertThat(toAi.getValue().getText()).isEqualTo(TEXT);
        assertThat(toAi.getValue().getToday()).isEqualTo(LocalDate.of(2026, 12, 4));
        assertThat(toAi.getValue().getContext().getAvailableEquipment()).isEmpty();
        // meta.calls 逐条落 ai_call_log
        assertThat(aiCallLogs("fixture-request-id")).isEqualTo(logsBefore + 1);

        // save：前端把卡片原样回传（带着 requestId、warnings 等抽取信息，后端忽略）
        ResponseEntity<JsonNode> saved = post("/training/sessions", card, user.accessToken());

        assertThat(saved.getStatusCode().value()).isEqualTo(200);
        JsonNode detail = Envelopes.data(saved);
        long id = detail.get("id").asLong();
        assertThat(id).isPositive();
        assertThat(detail.get("createdAt").isTextual()).as("createdAt").isTrue();
        assertThat(detail.get("updatedAt").isTextual()).as("updatedAt").isTrue();
        assertThat(detail.get("date").asText()).isEqualTo("2026-12-03");
        assertThat(detail.get("exercises")).hasSize(3);
        assertThat(detail.at("/exercises/0/sets")).hasSize(4);
        assertThat(detail.at("/exercises/0/sets/0/weightKg").decimalValue()).isEqualByComparingTo("20");
        assertThat(detail.at("/exercises/0/sets/0/unitConverted").asBoolean()).isFalse();
        assertThat(detail.at("/exercises/0/sets/3/unitConverted").asBoolean()).isTrue();
        assertThat(detail.at("/exercises/0/sets/2/note").asText()).isEqualTo("最后一组力竭");
        assertThat(detail.at("/exercises/0/caution").asText()).contains("肩峰撞击");
        assertThat(detail.at("/exercises/1/sets/0/durationSec").asInt()).isEqualTo(60);
        assertThat(detail.at("/exercises/1/sets/1/distanceM").asInt()).isEqualTo(2000);
        assertThat(detail.at("/exercises/1/match/candidates")).hasSize(2);
        assertThat(detail.at("/exercises/1/match/candidates/1/id").asText()).isEqualTo("cable_crossover");
        assertThat(detail.at("/exercises/2/sets")).isEmpty();
        assertThat(detail.at("/feedback/soreness/0/severity").asInt()).isEqualTo(2);
        assertThat(detail.at("/feedback/energy").asInt()).isEqualTo(3);
        assertThat(detail.at("/feedback/sleepHours").decimalValue()).isEqualByComparingTo("7");
        assertThat(detail.at("/feedback/notes").isNull()).isTrue();
        assertThat(detail.has("requestId")).isFalse();
        assertThat(detail.has("warnings")).isFalse();

        // list
        ResponseEntity<JsonNode> list = get("/training/sessions?from=2026-12-01&to=2026-12-31", user.accessToken());

        assertThat(list.getStatusCode().value()).isEqualTo(200);
        JsonNode item = itemOf(Envelopes.data(list), id);
        assertThat(item.get("exerciseCount").asInt()).isEqualTo(3);
        assertThat(item.get("setCount").asInt()).isEqualTo(6);
        assertThat(item.get("name").asText()).isEqualTo("练肩");
        assertThat(item.has("exercises")).isFalse();
        assertThat(Envelopes.data(get("/training/sessions?from=2026-01-01&to=2026-01-31", user.accessToken())).get("items")).isEmpty();

        // get
        ResponseEntity<JsonNode> fetched = get("/training/sessions/" + id, user.accessToken());

        assertThat(fetched.getStatusCode().value()).isEqualTo(200);
        assertThat(Envelopes.data(fetched)).isEqualTo(detail);

        // delete
        assertThat(delete("/training/sessions/" + id, user.accessToken()).getStatusCode().value()).isEqualTo(204);
        assertError(get("/training/sessions/" + id, user.accessToken()), 404, "not_found");
        assertError(delete("/training/sessions/" + id, user.accessToken()), 404, "not_found");
        assertThat(Envelopes.data(get("/training/sessions", user.accessToken())).get("items")).isEmpty();
    }

    @Test
    void listReturnsNewestFirstAndDefaultsToLastThirtyDays() {
        User user = devLogin();
        stubAi(AI_SUCCESS_RESPONSE);
        JsonNode card = extractCard(user);
        LocalDate today = LocalDate.now();
        long older = save(user, card, today.minusDays(3).toString());
        long newest = save(user, card, today.toString());
        long outside = save(user, card, today.minusDays(31).toString());

        assertThat(ids(Envelopes.data(get("/training/sessions", user.accessToken())))).containsExactly(newest, older);
        assertThat(ids(Envelopes.data(get("/training/sessions?from=" + today.minusDays(40) + "&to=" + today, user.accessToken()))))
                .containsExactly(newest, older, outside);
    }

    @Test
    void cardWithoutDateIsRejectedUntilUserPicksOne() throws IOException {
        User user = devLogin();
        // 模拟原话里没有日期：AI 返回 date = null 和一条提示
        ObjectNode noDate = (ObjectNode) mapper.readTree(AI_SUCCESS_RESPONSE);
        ((ObjectNode) noDate.at("/data/session")).putNull("date");
        stubAi(mapper.treeToValue(noDate, EnvelopeTrainingLogResult.class));

        JsonNode card = extractCard(user);

        assertThat(card.get("date").isNull()).isTrue();

        ResponseEntity<JsonNode> rejected = post("/training/sessions", card, user.accessToken());

        assertError(rejected, 400, "validation_error");
        assertThat(rejected.getBody().get("message").asText()).isEqualTo("请选择训练日期");
        assertThat(fieldErrors(rejected.getBody())).containsEntry("date", "请选择训练日期");

        ObjectNode dated = card.deepCopy();
        dated.put("date", LocalDate.now().toString());
        assertThat(post("/training/sessions", dated, user.accessToken()).getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void saveReportsEveryInvalidFieldWithDetails() {
        User user = devLogin();
        stubAi(AI_SUCCESS_RESPONSE);
        ObjectNode body = extractCard(user).deepCopy();

        body.put("sessionRpe", 11);
        body.put("durationMin", -5);
        body.put("name", "名".repeat(101));
        ((ObjectNode) body.at("/exercises/0")).put("rawName", "动".repeat(101));
        ((ObjectNode) body.at("/exercises/0/sets/0")).put("weightKg", -1);
        ((ObjectNode) body.at("/exercises/0/sets/0")).put("rpe", 0);
        ((ObjectNode) body.at("/exercises/0/sets/1")).put("reps", -3);
        ((ObjectNode) body.at("/exercises/1/sets/0")).put("durationSec", -1);
        ((ObjectNode) body.at("/exercises/1/sets/1")).put("distanceM", -1);
        ((ObjectNode) body.at("/exercises/1/sets/1")).put("setType", "rest");
        ((ObjectNode) body.at("/feedback")).put("energy", 9);
        ((ObjectNode) body.at("/feedback/soreness/0")).put("severity", 7);

        ResponseEntity<JsonNode> res = post("/training/sessions", body, user.accessToken());

        assertError(res, 400, "validation_error");
        assertThat(fieldErrors(res.getBody())).containsKeys(
                "sessionRpe", "durationMin", "name",
                "exercises[0].rawName", "exercises[0].sets[0].weightKg", "exercises[0].sets[0].rpe",
                "exercises[0].sets[1].reps", "exercises[1].sets[0].durationSec", "exercises[1].sets[1].distanceM",
                "exercises[1].sets[1].setType", "feedback.energy", "feedback.soreness[0].severity");
        // 顶层 message 就是第一条明细，客户端不解析 details 也能直接提示
        assertThat(res.getBody().get("message").asText())
                .isEqualTo(res.getBody().get("details").get(0).get("message").asText());
    }

    @Test
    void saveRejectsValuesThatDoNotFitTheColumnsInsteadOfFailingWith500() {
        User user = devLogin();
        stubAi(AI_SUCCESS_RESPONSE);
        ObjectNode body = extractCard(user).deepCopy();

        ((ObjectNode) body.at("/exercises/0")).put("name", "名".repeat(101));
        ((ObjectNode) body.at("/exercises/0")).put("exerciseId", "x".repeat(65));
        ((ObjectNode) body.at("/exercises/0/sets/0")).put("weightKg", 10000);
        // 列只留两位小数：这个值入库前会进位成 10000.00，同样放不下
        ((ObjectNode) body.at("/exercises/0/sets/1")).put("weightKg", new BigDecimal("9999.995"));

        ResponseEntity<JsonNode> res = post("/training/sessions", body, user.accessToken());

        assertError(res, 400, "validation_error");
        assertThat(fieldErrors(res.getBody())).containsKeys(
                "exercises[0].name", "exercises[0].exerciseId",
                "exercises[0].sets[0].weightKg", "exercises[0].sets[1].weightKg");
        assertThat(Envelopes.data(get("/training/sessions", user.accessToken())).get("items")).isEmpty();

        // 正好在边界上的值能入库
        ObjectNode edge = extractCard(user).deepCopy();
        ((ObjectNode) edge.at("/exercises/0")).put("name", "名".repeat(100));
        ((ObjectNode) edge.at("/exercises/0/sets/0")).put("weightKg", new BigDecimal("9999.99"));
        ResponseEntity<JsonNode> saved = post("/training/sessions", edge, user.accessToken());

        assertThat(saved.getStatusCode().value()).isEqualTo(200);
        assertThat(Envelopes.data(saved).at("/exercises/0/name").asText()).hasSize(100);
        assertThat(Envelopes.data(saved).at("/exercises/0/sets/0/weightKg").decimalValue()).isEqualByComparingTo("9999.99");
    }

    @Test
    void columnOverflowMissedByValidationIsReportedAs400Not500() {
        User user = devLogin();
        stubAi(AI_SUCCESS_RESPONSE);
        // match.id 没有单独的校验规则，只能靠数据库的列宽拦住：这时也不能是 500
        ObjectNode body = extractCard(user).deepCopy();
        ((ObjectNode) body.at("/exercises/0/match")).put("id", "m".repeat(65));

        ResponseEntity<JsonNode> res = post("/training/sessions", body, user.accessToken());

        assertError(res, 400, "validation_error");
        assertThat(res.getBody().get("message").asText()).isEqualTo("提交的内容超出允许的范围，请检查后再试");
        assertThat(Envelopes.data(get("/training/sessions", user.accessToken())).get("items")).isEmpty();
    }

    @Test
    void cardWithoutExercisesIsRejected() {
        User user = devLogin();

        ResponseEntity<JsonNode> res = post("/training/sessions", map(
                "date", LocalDate.now().toString(), "exercises", List.of()), user.accessToken());

        assertError(res, 400, "validation_error");
        assertThat(res.getBody().get("message").asText()).isEqualTo("至少要有一个动作");
        assertThat(fieldErrors(res.getBody())).containsEntry("exercises", "至少要有一个动作");
    }

    @Test
    void exerciseWithoutSetsIsAllowed() {
        User user = devLogin();
        Map<String, Object> exercise = map("rawName", "拉伸", "sets", List.of());

        ResponseEntity<JsonNode> saved = post("/training/sessions", map(
                "date", LocalDate.now().toString(), "exercises", List.of(exercise)), user.accessToken());

        assertThat(saved.getStatusCode().value()).isEqualTo(200);
        assertThat(Envelopes.data(saved).at("/exercises/0/sets")).isEmpty();
        assertThat(itemOf(Envelopes.data(get("/training/sessions", user.accessToken())), Envelopes.data(saved).get("id").asLong())
                .get("setCount").asInt()).isZero();
    }

    @Test
    void pickingACandidateStoresItsIdAsExerciseId() {
        User user = devLogin();
        stubAi(AI_SUCCESS_RESPONSE);
        JsonNode card = extractCard(user);
        JsonNode candidate = card.at("/exercises/1/match/candidates/1");

        // 前端让用户选了第二个候选：按约定把 exerciseId / name 设成该候选的，其余原样回传
        ObjectNode exercise = (ObjectNode) card.at("/exercises/1");
        exercise.put("exerciseId", candidate.get("id").asText());
        exercise.put("name", candidate.get("name").asText());
        long id = save(user, card, LocalDate.now().toString());

        JsonNode detail = Envelopes.data(get("/training/sessions/" + id, user.accessToken()));

        assertThat(detail.at("/exercises/1/exerciseId").asText()).isEqualTo("cable_crossover");
        assertThat(detail.at("/exercises/1/name").asText()).isEqualTo("绳索夹胸");
        // match 仍是当时的匹配结果：status 没变，候选连同 id 一起留着
        assertThat(detail.at("/exercises/1/match/status").asText()).isEqualTo("ambiguous");
        assertThat(detail.at("/exercises/1/match/id").isNull()).isTrue();
        assertThat(detail.at("/exercises/1/match/candidates")).extracting(c -> c.get("id").asText())
                .containsExactly("dumbbell_flye", "cable_crossover");
        assertThat(detail.at("/exercises/1/rawName").asText()).isEqualTo("飞鸟");
    }

    @Test
    void candidateMusclesAndCautionAreStoredWithThePickedCandidate() {
        User user = devLogin();
        stubAi(AI_SUCCESS_RESPONSE);

        // 抽取：有歧义的动作，每个候选带着「选了它之后该入库的」muscles 和 caution
        JsonNode card = extractCard(user);
        JsonNode candidates = card.at("/exercises/1/match/candidates");
        assertThat(candidates).hasSize(2);
        assertThat(candidates.get(0).get("muscles")).extracting(JsonNode::asText).containsExactly("胸");
        assertThat(candidates.get(0).get("caution").asText()).contains("哑铃飞鸟");
        assertThat(candidates.get(1).get("muscles")).extracting(JsonNode::asText).containsExactly("胸");
        assertThat(candidates.get(1).get("caution").asText()).contains("绳索夹胸");
        // 还没选的时候动作本体是空的：部位和提醒要等用户选了候选，才由前端填进来
        assertThat(card.at("/exercises/1/muscles")).isEmpty();
        assertThat(card.at("/exercises/1/caution").isNull()).isTrue();

        // 前端让用户选了第二个候选：按约定把 exerciseId、name、muscles、caution 都设成它带的值
        JsonNode picked = candidates.get(1);
        ObjectNode exercise = (ObjectNode) card.at("/exercises/1");
        exercise.put("exerciseId", picked.get("id").asText());
        exercise.put("name", picked.get("name").asText());
        exercise.set("muscles", picked.get("muscles"));
        exercise.set("caution", picked.get("caution"));
        long id = save(user, card, LocalDate.now().toString());

        // 详情：动作本体是选中那个候选的值；候选列表原样留着，每个候选仍带着自己的 muscles / caution
        JsonNode detail = Envelopes.data(get("/training/sessions/" + id, user.accessToken()));
        assertThat(detail.at("/exercises/1/exerciseId").asText()).isEqualTo("cable_crossover");
        assertThat(detail.at("/exercises/1/name").asText()).isEqualTo("绳索夹胸");
        assertThat(detail.at("/exercises/1/muscles")).extracting(JsonNode::asText).containsExactly("胸");
        assertThat(detail.at("/exercises/1/caution").asText()).isEqualTo(picked.get("caution").asText());
        assertThat(detail.at("/exercises/1/match/status").asText()).isEqualTo("ambiguous");
        assertThat(detail.at("/exercises/1/match/candidates")).isEqualTo(candidates);
    }

    @Test
    void candidatesWithoutMusclesAndCautionStillWork() {
        User user = devLogin();
        stubAi(AI_SUCCESS_RESPONSE);

        // 旧客户端回传的候选里没有这两个字段：照常入库，读出来 muscles 是 []、caution 是 null
        ObjectNode fromOldClient = extractCard(user).deepCopy();
        stripCandidateValues(fromOldClient);
        long id = save(user, fromOldClient, LocalDate.now().toString());

        JsonNode detail = Envelopes.data(get("/training/sessions/" + id, user.accessToken()));
        assertThat(detail.at("/exercises/1/match/candidates/0/id").asText()).isEqualTo("dumbbell_flye");
        assertThat(detail.at("/exercises/1/match/candidates/0/muscles")).isEmpty();
        assertThat(detail.at("/exercises/1/match/candidates/0/caution").isNull()).isTrue();

        // 2026-12-06 之前入库的旧记录：库里存的候选只有 id、name，读出来不能报错
        jdbcTemplate.update("update training_exercise set candidates = ? where session_id = ? and order_no = 1",
                "[{\"id\":\"dumbbell_flye\",\"name\":\"哑铃飞鸟\"}]", id);
        detail = Envelopes.data(get("/training/sessions/" + id, user.accessToken()));
        assertThat(detail.at("/exercises/1/match/candidates/0/id").asText()).isEqualTo("dumbbell_flye");
        assertThat(detail.at("/exercises/1/match/candidates/0/name").asText()).isEqualTo("哑铃飞鸟");
        assertThat(detail.at("/exercises/1/match/candidates/0/muscles")).isEmpty();
        assertThat(detail.at("/exercises/1/match/candidates/0/caution").isNull()).isTrue();

        // 更早的数据存的是字符串数组：读出来是空数组（已知限制），同样不报错
        jdbcTemplate.update("update training_exercise set candidates = ? where session_id = ? and order_no = 1",
                "[\"哑铃飞鸟\",\"绳索夹胸\"]", id);
        detail = Envelopes.data(get("/training/sessions/" + id, user.accessToken()));
        assertThat(detail.at("/exercises/1/match/candidates")).isEmpty();
        assertThat(detail.at("/exercises/1/match/status").asText()).isEqualTo("ambiguous");
    }

    @Test
    void candidateCautionIsCappedAtFiveHundredCharsAndMusclesMustBeAnArrayOfStrings() {
        User user = devLogin();
        stubAi(AI_SUCCESS_RESPONSE);
        ObjectNode body = extractCard(user).deepCopy();

        ((ObjectNode) body.at("/exercises/1/match/candidates/0")).put("caution", "醒".repeat(501));
        ResponseEntity<JsonNode> rejected = post("/training/sessions", body, user.accessToken());

        assertError(rejected, 400, "validation_error");
        assertThat(fieldErrors(rejected.getBody()))
                .containsOnlyKeys("exercises[1].match.candidates[0].caution");
        assertThat(Envelopes.data(get("/training/sessions", user.accessToken())).get("items")).isEmpty();

        // 正好 500 字可以入库
        ((ObjectNode) body.at("/exercises/1/match/candidates/0")).put("caution", "醒".repeat(500));
        ResponseEntity<JsonNode> saved = post("/training/sessions", body, user.accessToken());

        assertThat(saved.getStatusCode().value()).isEqualTo(200);
        assertThat(Envelopes.data(saved).at("/exercises/1/match/candidates/0/caution").asText()).hasSize(500);

        // muscles 不是字符串数组：请求体解析不了，同样是没有 details 的 400
        ObjectNode notAnArray = extractCard(user).deepCopy();
        ((ObjectNode) notAnArray.at("/exercises/1/match/candidates/0")).put("muscles", "胸");
        assertError(post("/training/sessions", notAnArray, user.accessToken()), 400, "validation_error");
    }

    /** 把卡片里每个候选的 muscles、caution 去掉，模拟还没带这两个字段的旧客户端 */
    private static void stripCandidateValues(ObjectNode card) {
        for (JsonNode exercise : card.get("exercises")) {
            for (JsonNode candidate : exercise.at("/match/candidates")) {
                ((ObjectNode) candidate).remove(List.of("muscles", "caution"));
            }
        }
    }

    @Test
    void ambiguousExerciseWithoutAChoiceIsStillSavedWithNullExerciseId() {
        User user = devLogin();
        stubAi(AI_SUCCESS_RESPONSE);

        // 用户没选就入库：照原样记，exerciseId 为空
        long id = save(user, extractCard(user), LocalDate.now().toString());

        assertThat(Envelopes.data(get("/training/sessions/" + id, user.accessToken())).at("/exercises/1/exerciseId").isNull()).isTrue();
    }

    @Test
    void othersSessionsAre404ForGetAndDelete() {
        User owner = devLogin();
        User stranger = devLogin();
        stubAi(AI_SUCCESS_RESPONSE);
        long id = save(owner, extractCard(owner), LocalDate.now().toString());

        assertError(get("/training/sessions/" + id, stranger.accessToken()), 404, "not_found");
        assertError(delete("/training/sessions/" + id, stranger.accessToken()), 404, "not_found");
        assertError(get("/training/sessions/" + (id + 1_000_000), owner.accessToken()), 404, "not_found");
        assertThat(get("/training/sessions/" + id, owner.accessToken()).getStatusCode().value()).isEqualTo(200);
    }

    // ---------- AI 服务出错 ----------

    @Test
    void upstreamAiErrorsAreMaskedAndLoggedOnly() {
        User user = devLogin();
        aiFailsWith(new AiServiceException("模型调用失败：provider said SECRET-DETAIL", "llm_error"));

        ResponseEntity<JsonNode> res = post("/training/extract", Map.of("text", TEXT), user.accessToken());

        assertError(res, 502, "ai_service_error");
        assertThat(res.getBody().get("message").asText()).isEqualTo("AI 服务出错了，请稍后重试");
        assertThat(res.getBody().toString()).doesNotContain("SECRET-DETAIL").doesNotContain("llm_error");
        assertThat(res.getBody().has("details")).isFalse();

        aiFailsWith(new AiServiceTimeoutException());
        assertError(post("/training/extract", Map.of("text", TEXT), user.accessToken()), 504, "ai_service_timeout");

        // 连不上 AI 服务也是 502
        aiFailsWith(new AiServiceException("无法连接 AI 服务", null));
        assertError(post("/training/extract", Map.of("text", TEXT), user.accessToken()), 502, "ai_service_error");
    }

    @Test
    void unusableAiContentIs502Not500() {
        User user = devLogin();
        // HTTP 200、信封完整，但 data 里没有 session
        stubAi(new EnvelopeTrainingLogResult(new TrainingLogResult1(), new RunMeta1()));

        assertError(post("/training/extract", Map.of("text", TEXT), user.accessToken()), 502, "ai_service_error");
    }

    // ---------- 登录与鉴权 ----------

    @Test
    void protectedEndpointsRequireValidToken() {
        assertError(get("/me", null), 401, "unauthorized");
        assertError(get("/me", "not-a-real-token"), 401, "unauthorized");
        assertError(put("/me/profile", Map.of("nickname", "x"), null), 401, "unauthorized");
        assertError(put("/me/injuries", Map.of("injuries", List.of()), null), 401, "unauthorized");
        assertError(put("/me/body-metrics", Map.of("weightKg", 70), null), 401, "unauthorized");
        assertError(post("/training/extract", Map.of("text", TEXT), null), 401, "unauthorized");
        assertError(post("/training/sessions", Map.of("date", "2026-12-04"), null), 401, "unauthorized");
        assertError(get("/training/sessions", null), 401, "unauthorized");
        assertError(get("/training/sessions/1", null), 401, "unauthorized");
        assertError(delete("/training/sessions/1", null), 401, "unauthorized");

        // 401 的错误体也带 requestId，和响应头一致
        ResponseEntity<JsonNode> res = get("/me", null);
        assertThat(res.getBody().get("requestId").asText()).isEqualTo(res.getHeaders().getFirst("X-Request-Id")).isNotBlank();
    }

    @Test
    void devLoginIsStablePerDisplayNameAndValidatesInput() {
        String name = uniqueName();

        JsonNode first = Envelopes.data(post("/auth/dev-login", Map.of("displayName", name), null));
        JsonNode second = Envelopes.data(post("/auth/dev-login", Map.of("displayName", name), null));

        assertThat(first.get("accessToken").asText()).isNotBlank();
        assertThat(first.get("refreshToken").asText()).isNotBlank().hasSizeGreaterThanOrEqualTo(32);
        // expiresIn 是 accessToken 的有效期（秒），不再是 refreshToken 的 30 天
        assertThat(first.get("expiresIn").asLong()).isEqualTo(1800L);
        assertThat(first.at("/user/id").asLong()).isEqualTo(second.at("/user/id").asLong());
        assertThat(first.at("/user/displayName").asText()).isEqualTo(name);
        assertThat(first.at("/user/nickname").isNull()).isTrue();
        // 没填 displayName（{} 或不带请求体）用「开发者」
        assertThat(Envelopes.data(post("/auth/dev-login", Map.of(), null)).at("/user/displayName").asText()).isEqualTo("开发者");
        ResponseEntity<JsonNode> noBody = send(HttpMethod.POST, "/auth/dev-login", null, null, null);
        assertThat(noBody.getStatusCode().value()).as("不带请求体的 dev-login，响应体 %s", noBody.getBody()).isEqualTo(200);
        assertThat(Envelopes.data(noBody).at("/user/displayName").asText()).isEqualTo("开发者");
        // 超长
        ResponseEntity<JsonNode> tooLong = post("/auth/dev-login", Map.of("displayName", "名".repeat(101)), null);
        assertError(tooLong, 400, "validation_error");
        assertThat(fieldErrors(tooLong.getBody())).containsKey("displayName");
    }

    @Test
    void wxLoginFailsCleanlyWhenWechatIsNotConfigured() {
        ResponseEntity<JsonNode> res = post("/auth/wx-login", Map.of("code", "0a3XXXXXXXX"), null);

        assertError(res, 401, "wx_login_failed");
    }

    @Test
    void logoutInvalidatesTheRefreshTokenButNotTheAccessToken() {
        User user = devLogin();

        assertThat(post("/auth/logout", Map.of("refreshToken", user.refreshToken()), null).getStatusCode().value()).isEqualTo(204);
        assertError(post("/auth/refresh", Map.of("refreshToken", user.refreshToken()), null), 401, "invalid_refresh_token");
        // accessToken 是 JWT、后端不存：过期之前仍然可用（有意的取舍，见 app-api.md「登录」）
        assertThat(get("/me", user.accessToken()).getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void malformedRequestsAre400ValidationErrors() {
        User user = devLogin();

        assertError(post("/training/extract", "{not json", user.accessToken()), 400, "validation_error");
        assertError(post("/training/extract", Map.of("text", TEXT, "date", "2026-13-45"), user.accessToken()), 400, "validation_error");
        assertError(post("/training/sessions", List.of("not", "an", "object"), user.accessToken()), 400, "validation_error");
        assertError(get("/training/sessions?from=2026-13-45", user.accessToken()), 400, "validation_error");
        assertError(post("/auth/wx-login", Map.of("code", ""), null), 400, "validation_error");
    }

    // ---------- 校验：extract 与 list ----------

    @Test
    void extractValidatesTextAndListValidatesRange() {
        User user = devLogin();

        ResponseEntity<JsonNode> blank = post("/training/extract", Map.of("text", "   "), user.accessToken());
        assertError(blank, 400, "validation_error");
        assertThat(fieldErrors(blank.getBody())).containsEntry("text", "text 不能为空");
        ResponseEntity<JsonNode> missing = post("/training/extract", Map.of(), user.accessToken());
        assertThat(fieldErrors(missing.getBody())).containsKey("text");
        ResponseEntity<JsonNode> tooLong = post("/training/extract", Map.of("text", "练".repeat(4001)), user.accessToken());
        assertThat(fieldErrors(tooLong.getBody())).containsEntry("text", "text 最长 4000 字");

        ResponseEntity<JsonNode> reversed = get("/training/sessions?from=2026-12-05&to=2026-12-04", user.accessToken());
        assertError(reversed, 400, "validation_error");
        assertThat(fieldErrors(reversed.getBody())).containsKey("from");
        ResponseEntity<JsonNode> tooWide = get("/training/sessions?from=2025-01-01&to=2026-01-02", user.accessToken());
        assertError(tooWide, 400, "validation_error");
        assertThat(fieldErrors(tooWide.getBody())).containsKey("to");
        // 整好 366 天（含首尾）是允许的
        assertThat(get("/training/sessions?from=2025-01-01&to=2026-01-01", user.accessToken()).getStatusCode().value()).isEqualTo(200);
    }

    // ---------- 我 ----------

    @Test
    void profileInjuriesAndBodyMetricsRoundTrip() {
        User user = devLogin();
        JsonNode me = Envelopes.data(get("/me", user.accessToken()));
        assertThat(me.get("id").asLong()).isEqualTo(user.id());
        assertThat(me.get("displayName").isTextual()).isTrue();
        assertThat(me.get("nickname").isNull()).isTrue();
        assertThat(me.get("sex").isNull()).isTrue();
        assertThat(me.get("injuries")).isEmpty();
        assertThat(me.get("availableEquipment")).isEmpty();
        assertThat(me.get("preferences")).isEmpty();
        assertThat(me.get("bodyMetrics").isNull()).isTrue();
        assertThat(me.get("createdAt").isTextual()).isTrue();

        // 部分 updates：没出现的字段不变
        JsonNode updated = Envelopes.data(put("/me/profile", map(
                "nickname", "小明", "sex", "male", "birthDate", "1998-05-20", "goal", "增肌",
                "experienceLevel", "中级", "trainingDaysPerWeek", 4, "sessionLengthMin", 75,
                "availableEquipment", List.of("商业健身房：杠铃、哑铃、固定器械"),
                "preferences", List.of("不想在练腿日做有氧")), user.accessToken()));
        assertThat(updated.get("nickname").asText()).isEqualTo("小明");
        assertThat(updated.get("sex").asText()).isEqualTo("male");
        assertThat(updated.get("birthDate").asText()).isEqualTo("1998-05-20");
        assertThat(updated.get("goal").asText()).isEqualTo("增肌");
        assertThat(updated.get("experienceLevel").asText()).isEqualTo("中级");
        assertThat(updated.get("trainingDaysPerWeek").asInt()).isEqualTo(4);
        assertThat(updated.get("sessionLengthMin").asInt()).isEqualTo(75);
        assertThat(updated.get("availableEquipment")).hasSize(1);
        assertThat(updated.get("preferences")).extracting(JsonNode::asText).containsExactly("不想在练腿日做有氧");

        JsonNode renamed = Envelopes.data(put("/me/profile", Map.of("nickname", "明明"), user.accessToken()));
        assertThat(renamed.get("nickname").asText()).isEqualTo("明明");
        assertThat(renamed.get("goal").asText()).isEqualTo("增肌");
        assertThat(renamed.get("trainingDaysPerWeek").asInt()).isEqualTo(4);

        // 显式 null 清空
        JsonNode cleared = Envelopes.data(put("/me/profile", map("goal", null, "preferences", null), user.accessToken()));
        assertThat(cleared.get("goal").isNull()).isTrue();
        assertThat(cleared.get("preferences").isArray()).isTrue();
        assertThat(cleared.get("sex").asText()).isEqualTo("male");
        // 发给 AI 服务的上下文也跟着变
        stubAi(AI_SUCCESS_RESPONSE);
        extractCard(user);
        ArgumentCaptor<ExtractionRequest> toAi = ArgumentCaptor.forClass(ExtractionRequest.class);
        verify(aiServiceClient).trainingExtraction(toAi.capture());
        assertThat(toAi.getValue().getContext().getNickname()).isEqualTo("明明");
        assertThat(toAi.getValue().getContext().getAge()).isNotNull();

        // 非法取值：整次更新都不落库
        ResponseEntity<JsonNode> bad = put("/me/profile", map("sex", "unknown", "trainingDaysPerWeek", 9), user.accessToken());
        assertError(bad, 400, "validation_error");
        assertThat(fieldErrors(bad.getBody())).containsOnlyKeys("sex", "trainingDaysPerWeek");
        assertThat(Envelopes.data(get("/me", user.accessToken())).get("sex").asText()).isEqualTo("male");

        // 伤病：整体替换，status 缺省 history
        JsonNode withInjury = Envelopes.data(put("/me/injuries", Map.of("injuries", List.of(
                map("area", "右肩", "description", "肩峰撞击", "status", "history", "medicalAdvice", "避免大幅外展"),
                map("area", "左膝", "description", "髌腱炎", "status", "active"))), user.accessToken()));
        assertThat(withInjury.get("injuries")).hasSize(2);
        assertThat(withInjury.at("/injuries/0/status").asText()).isEqualTo("history");
        assertThat(withInjury.at("/injuries/0/medicalAdvice").asText()).isEqualTo("避免大幅外展");
        JsonNode replaced = Envelopes.data(put("/me/injuries", Map.of("injuries", List.of(
                map("area", "左膝", "description", "髌腱炎"))), user.accessToken()));
        assertThat(replaced.get("injuries")).hasSize(1);
        assertThat(replaced.at("/injuries/0/status").asText()).isEqualTo("history");
        assertThat(Envelopes.data(put("/me/injuries", Map.of("injuries", List.of()), user.accessToken())).get("injuries")).isEmpty();

        // Arrays.asList 允许 null 元素：模拟数组里混进 null
        ResponseEntity<JsonNode> badInjury = put("/me/injuries", Map.of("injuries", Arrays.asList(
                map("area", "", "description", "x", "status", "old"), null, map("description", "没有部位"))), user.accessToken());
        assertError(badInjury, 400, "validation_error");
        assertThat(fieldErrors(badInjury.getBody())).containsOnlyKeys(
                "injuries[0].area", "injuries[0].status", "injuries[1]", "injuries[2].area");

        // 身体指标：新增一次，/me 返回最近一次；measuredOn 缺省为当天
        JsonNode withMetrics = Envelopes.data(put("/me/body-metrics", map(
                "heightCm", 175, "weightKg", 68.5, "bodyFatPct", 16.2, "measuredOn", "2026-12-01"), user.accessToken()));
        assertThat(withMetrics.at("/bodyMetrics/heightCm").decimalValue()).isEqualByComparingTo("175");
        assertThat(withMetrics.at("/bodyMetrics/weightKg").decimalValue()).isEqualByComparingTo("68.5");
        assertThat(withMetrics.at("/bodyMetrics/bodyFatPct").decimalValue()).isEqualByComparingTo("16.2");
        assertThat(withMetrics.at("/bodyMetrics/measuredOn").asText()).isEqualTo("2026-12-01");
        JsonNode today = Envelopes.data(put("/me/body-metrics", Map.of("weightKg", 68.0), user.accessToken()));
        assertThat(today.at("/bodyMetrics/measuredOn").asText()).isEqualTo(LocalDate.now().toString());
        assertThat(today.at("/bodyMetrics/heightCm").isNull()).isTrue();

        ResponseEntity<JsonNode> empty = put("/me/body-metrics", Map.of(), user.accessToken());
        assertError(empty, 400, "validation_error");
        assertThat(fieldErrors(empty.getBody())).containsKey("heightCm");
        ResponseEntity<JsonNode> negative = put("/me/body-metrics", Map.of("weightKg", -1, "bodyFatPct", 101), user.accessToken());
        assertError(negative, 400, "validation_error");
        assertThat(fieldErrors(negative.getBody())).containsOnlyKeys("weightKg", "bodyFatPct");
    }

    @Test
    void bodyMetricsKeepOneRecordPerDayAndRejectFutureDates() {
        User user = devLogin();
        LocalDate today = LocalDate.now();

        // 同一天再记一次：整条换成这次的值，不多出一条
        put("/me/body-metrics", map("heightCm", 175, "weightKg", 70, "measuredOn", today.toString()), user.accessToken());
        ResponseEntity<JsonNode> corrected = put("/me/body-metrics",
                map("weightKg", 69.5, "measuredOn", today.toString()), user.accessToken());

        assertThat(corrected.getStatusCode().value()).isEqualTo(200);
        assertThat(Envelopes.data(corrected).at("/bodyMetrics/weightKg").decimalValue()).isEqualByComparingTo("69.5");
        assertThat(Envelopes.data(corrected).at("/bodyMetrics/heightCm").isNull()).as("这次没填的项不沿用上一次的值").isTrue();
        assertThat(metricRows(user)).isEqualTo(1);

        // 补录一条更早的：存得进去，但 /me 仍然返回测量日期最新的那一条
        ResponseEntity<JsonNode> older = put("/me/body-metrics",
                map("weightKg", 71, "measuredOn", today.minusDays(10).toString()), user.accessToken());
        assertThat(older.getStatusCode().value()).isEqualTo(200);
        assertThat(Envelopes.data(older).at("/bodyMetrics/measuredOn").asText()).isEqualTo(today.toString());
        assertThat(metricRows(user)).isEqualTo(2);

        // 未来的日期不接受
        ResponseEntity<JsonNode> future = put("/me/body-metrics",
                map("weightKg", 70, "measuredOn", today.plusDays(1).toString()), user.accessToken());
        assertError(future, 400, "validation_error");
        assertThat(fieldErrors(future.getBody())).containsEntry("measuredOn", "测量日期不能晚于今天");
        assertThat(metricRows(user)).isEqualTo(2);
    }

    private Integer metricRows(User user) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM body_metric WHERE user_id = ?", Integer.class, user.id());
    }

    @Test
    void acceptHeaderNoEndpointCanSatisfyIs406Not500() {
        User user = devLogin();
        // 对着返回 JSON 的接口只接受 text/event-stream：JSON 错误体也发不出去，只能看状态码
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(List.of(MediaType.TEXT_EVENT_STREAM));
        headers.setBearerAuth(user.accessToken());

        ResponseEntity<String> res = rest.exchange(API + "/me", HttpMethod.GET, new HttpEntity<>(headers), String.class);

        assertThat(res.getStatusCode().value()).isEqualTo(406);
    }

    // ---------- 工具 ----------

    private User devLogin() {
        JsonNode data = Envelopes.data(post("/auth/dev-login", Map.of("displayName", uniqueName()), null));
        assertThat(data.get("accessToken").asText()).isNotBlank();
        return new User(data.get("user").get("id").asLong(),
                data.get("accessToken").asText(), data.get("refreshToken").asText());
    }

    private static String uniqueName() {
        return "接口测试-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private void stubAi(String aiResponseJson) {
        try {
            stubAi(mapper.readValue(aiResponseJson, EnvelopeTrainingLogResult.class));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private void stubAi(EnvelopeTrainingLogResult envelope) {
        doReturn(envelope).when(aiServiceClient).trainingExtraction(any());
    }

    /** 重复打桩要用 doThrow：对已经会抛异常的桩再调 when(mock.…) 会在打桩时就触发上一次的异常 */
    private void aiFailsWith(RuntimeException e) {
        doThrow(e).when(aiServiceClient).trainingExtraction(any());
    }

    /** 和前端一样：调 extract 拿到确认卡片 */
    private JsonNode extractCard(User user) {
        ResponseEntity<JsonNode> res = post("/training/extract", Map.of("text", TEXT, "date", "2026-12-04"), user.accessToken());
        assertThat(res.getStatusCode().value()).isEqualTo(200);
        return Envelopes.data(res);
    }

    private long save(User user, JsonNode card, String date) {
        ObjectNode body = card.deepCopy();
        body.put("date", date);
        ResponseEntity<JsonNode> res = post("/training/sessions", body, user.accessToken());
        assertThat(res.getStatusCode().value()).isEqualTo(200);
        return Envelopes.data(res).get("id").asLong();
    }

    private int aiCallLogs(String requestId) {
        Integer count = jdbcTemplate.queryForObject("select count(*) from ai_call_log where request_id = ?", Integer.class, requestId);
        return count == null ? 0 : count;
    }

    private static List<Long> ids(JsonNode listBody) {
        return StreamSupport.stream(listBody.get("items").spliterator(), false)
                .map(item -> item.get("id").asLong())
                .toList();
    }

    private static JsonNode itemOf(JsonNode listBody, long id) {
        return StreamSupport.stream(listBody.get("items").spliterator(), false)
                .filter(item -> item.get("id").asLong() == id)
                .findFirst()
                .orElseThrow(() -> new AssertionError("列表里没有训练 " + id + "：" + listBody));
    }

    private static Map<String, String> fieldErrors(JsonNode errorBody) {
        Map<String, String> errors = new LinkedHashMap<>();
        assertThat(errorBody.get("details").isArray()).as("validation_error 应带 details").isTrue();
        errorBody.get("details").forEach(detail -> errors.put(detail.get("field").asText(), detail.get("message").asText()));
        return errors;
    }

    private static void assertError(ResponseEntity<JsonNode> res, int status, String code) {
        assertThat(res.getStatusCode().value()).as("HTTP 状态，响应体 %s", res.getBody()).isEqualTo(status);
        assertThat(res.getBody().get("code").asText()).isEqualTo(code);
        assertThat(res.getBody().get("message").asText()).isNotBlank();
        assertThat(res.getBody().get("requestId").asText()).isEqualTo(res.getHeaders().getFirst("X-Request-Id"));
    }

    private static Map<String, Object> map(Object... keyValues) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            result.put((String) keyValues[i], keyValues[i + 1]);
        }
        return result;
    }

    private ResponseEntity<JsonNode> get(String path, String token) {
        return send(HttpMethod.GET, path, null, token, null);
    }

    private ResponseEntity<JsonNode> post(String path, Object body, String token) {
        return send(HttpMethod.POST, path, body, token, null);
    }

    private ResponseEntity<JsonNode> put(String path, Object body, String token) {
        return send(HttpMethod.PUT, path, body, token, null);
    }

    private ResponseEntity<JsonNode> delete(String path, String token) {
        return send(HttpMethod.DELETE, path, null, token, null);
    }

    private ResponseEntity<JsonNode> send(HttpMethod method, String path, Object body, String token, String requestId) {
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
