package com.aifitcoach.backend.service;

import com.aifitcoach.backend.client.model.ExtractionRequest;
import com.aifitcoach.backend.client.model.InjuryNote1;
import com.aifitcoach.backend.client.model.MuscleVolume1;
import com.aifitcoach.backend.client.model.UserContextSnapshot1;
import com.aifitcoach.backend.dto.BodyMetricsRequest;
import com.aifitcoach.backend.dto.ExerciseDto;
import com.aifitcoach.backend.dto.FeedbackDto;
import com.aifitcoach.backend.dto.InjuryDto;
import com.aifitcoach.backend.dto.SetDto;
import com.aifitcoach.backend.dto.SorenessDto;
import com.aifitcoach.backend.dto.TrainingCardDto;
import com.aifitcoach.backend.entity.AppUser;
import com.aifitcoach.backend.entity.TrainingSession;
import com.aifitcoach.backend.error.NotFoundException;
import com.aifitcoach.backend.mapper.AppUserMapper;
import com.aifitcoach.backend.mapper.TrainingSessionMapper;
import com.aifitcoach.backend.support.SchemaSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.networknt.schema.JsonSchema;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Period;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * UserContextService 组装出的快照必须符合 contracts/user-context.schema.json，
 * 连同快照的 ExtractionRequest 必须符合 contracts/ai-service.openapi.json。
 * 数据通过真实的 Service 写进 H2，和线上走同一条路。
 */
@SpringBootTest
@ActiveProfiles("test")
class UserContextServiceTest {

    private static final LocalDate TODAY = LocalDate.now();
    private static final JsonSchema USER_CONTEXT_SCHEMA = loadUserContextSchema();

    @Autowired
    private UserContextService contextService;
    @Autowired
    private UserService userService;
    @Autowired
    private TrainingService trainingService;
    @Autowired
    private AppUserMapper userMapper;
    @Autowired
    private TrainingSessionMapper sessionMapper;
    @Autowired
    private ObjectMapper mapper;

    private static JsonSchema loadUserContextSchema() {
        try {
            return SchemaSupport.fromFile(SchemaSupport.USER_CONTEXT_SCHEMA);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void snapshotOfBrandNewUserIsValidAndEmpty() {
        long userId = newUser();

        JsonNode json = snapshotJson(userId);

        SchemaSupport.assertValid(USER_CONTEXT_SCHEMA, json, "空档案的快照");
        assertThat(json.get("injuries")).isEmpty();
        assertThat(json.get("available_equipment")).isEmpty();
        assertThat(json.get("recent_sessions")).isEmpty();
        assertThat(json.get("recent_4_week_volume")).isEmpty();
        assertThat(json.get("body_metrics").isNull()).isTrue();
        assertThat(json.get("age").isNull()).isTrue();
        assertThat(json.get("sex").isNull()).isTrue();
    }

    @Test
    void snapshotWithProfileInjuriesMetricsAndHistoryIsValid() {
        long userId = newUser();
        userService.updateProfile(userId, parse("{\"nickname\":\"小明\",\"sex\":\"male\",\"birthDate\":\"1998-05-20\","
                + "\"goal\":\"增肌\",\"experienceLevel\":\"中级\",\"trainingDaysPerWeek\":4,\"sessionLengthMin\":75,"
                + "\"availableEquipment\":[\"商业健身房：杠铃、哑铃、固定器械\"],\"preferences\":[\"不想在练腿日做有氧\"]}"));
        userService.replaceInjuries(userId, List.of(
                new InjuryDto("右肩", "肩峰撞击", "history", "避免大幅外展"),
                new InjuryDto("左膝", "髌腱炎", "active", null)));
        // 早一次、晚一次：快照要取最近一次
        userService.addBodyMetric(userId, new BodyMetricsRequest(new BigDecimal("175"), new BigDecimal("70"), null, TODAY.minusMonths(2)));
        userService.addBodyMetric(userId, new BodyMetricsRequest(new BigDecimal("175"), new BigDecimal("68.50"), new BigDecimal("16.2"), TODAY.minusDays(3)));

        trainingService.save(userId, sessionCard(TODAY.minusDays(1), "练肩", "7",
                List.of(exercise("哑铃肩推", "肩", 3, 0), exercise("三头下压", "肱三头肌", 3, 0)),
                new SorenessDto("右肩", 2, "练完有点酸")));
        trainingService.save(userId, sessionCard(TODAY.minusDays(3), "练肩", null,
                List.of(exercise("侧平举", "肩", 2, 0))));
        trainingService.save(userId, sessionCard(TODAY.minusDays(10), "练胸", "6.5",
                List.of(exercise("卧推", "胸", 5, 2))));
        // 28 天和 14 天两个窗口之外
        trainingService.save(userId, sessionCard(TODAY.minusDays(40), "很久以前", "5",
                List.of(exercise("深蹲", "股四头肌", 5, 0)),
                new SorenessDto("腰", 3, null)));

        UserContextSnapshot1 snapshot = contextService.snapshot(userId);
        JsonNode json = snapshotJson(snapshot);

        SchemaSupport.assertValid(USER_CONTEXT_SCHEMA, json, "完整档案的快照");
        assertThat(snapshot.getNickname()).isEqualTo("小明");
        assertThat(snapshot.getAge()).isEqualTo(Period.between(LocalDate.of(1998, 5, 20), TODAY).getYears());
        assertThat(snapshot.getSex()).isEqualTo(UserContextSnapshot1.SexEnum.MALE);
        assertThat(snapshot.getTrainingDaysPerWeek()).isEqualTo(4);
        assertThat(snapshot.getPreferences()).containsExactly("不想在练腿日做有氧");
        assertThat(snapshot.getInjuries()).hasSize(2);
        assertThat(snapshot.getInjuries().get(0).getStatus()).isEqualTo(InjuryNote1.StatusEnum.HISTORY);
        assertThat(snapshot.getInjuries().get(1).getStatus()).isEqualTo(InjuryNote1.StatusEnum.ACTIVE);
        assertThat(snapshot.getInjuries().get(1).getMedicalAdvice()).isNull();
        assertThat(snapshot.getBodyMetrics().getWeightKg()).isEqualByComparingTo("68.5");
        assertThat(snapshot.getBodyMetrics().getMeasuredOn()).isEqualTo(TODAY.minusDays(3));

        assertThat(snapshot.getRecentSessions()).extracting(s -> s.getDate()).containsExactly(
                TODAY.minusDays(1), TODAY.minusDays(3), TODAY.minusDays(10), TODAY.minusDays(40));
        assertThat(snapshot.getRecentSessions().get(0).getRpe()).isEqualByComparingTo("7");
        // 14 天内的酸痛才进 pain_notes
        assertThat(snapshot.getPainNotes()).hasSize(1);
        assertThat(snapshot.getPainNotes().get(0).getArea()).isEqualTo("右肩");
        assertThat(snapshot.getPainNotes().get(0).getWhen()).isEqualTo("练完有点酸");
        assertThat(snapshot.getPainNotes().get(0).getSeverity()).isEqualTo(2);

        // 最近 28 天按主部位统计：sessions 是练到的次数，hard_sets 不含热身组；40 天前那次不算
        assertThat(snapshot.getRecent4WeekVolume()).extracting(MuscleVolume1::getMuscle)
                .containsExactly("肩", "肱三头肌", "胸");
        assertThat(volume(snapshot, "肩").getSessions()).isEqualTo(2);
        assertThat(volume(snapshot, "肩").getHardSets()).isEqualTo(5);
        assertThat(volume(snapshot, "肱三头肌").getHardSets()).isEqualTo(3);
        assertThat(volume(snapshot, "胸").getHardSets()).isEqualTo(5);
    }

    @Test
    void outOfRangeHistoryValuesAreDroppedSoTheSnapshotStaysValid() {
        long userId = newUser();
        // 绕过入库校验直接写库，模拟历史脏数据
        TrainingSession dirty = new TrainingSession();
        dirty.setUserId(userId);
        dirty.setTrainingDate(TODAY.minusDays(1));
        dirty.setName("练肩");
        dirty.setSessionRpe(new BigDecimal("12"));
        dirty.setSoreness("[{\"area\":\"右肩\",\"severity\":9,\"note\":null}]");
        dirty.setUpdatedAt(LocalDateTime.now());
        sessionMapper.insert(dirty);

        JsonNode json = snapshotJson(userId);

        SchemaSupport.assertValid(USER_CONTEXT_SCHEMA, json, "含越界历史数据的快照");
        assertThat(json.at("/recent_sessions/0/rpe").isNull()).as("RPE 12 越界，不能原样交给 AI").isTrue();
        assertThat(json.at("/pain_notes/0/severity").isNull()).isTrue();
        assertThat(json.at("/pain_notes/0/area").asText()).isEqualTo("右肩");
    }

    @Test
    void schemaCheckItselfCatchesOutOfRangeValues() {
        long userId = newUser();
        ObjectNode forged = (ObjectNode) snapshotJson(userId);
        forged.putArray("recent_sessions").addObject().put("date", TODAY.toString()).put("rpe", 99);

        SchemaSupport.assertInvalid(USER_CONTEXT_SCHEMA, forged, "RPE 99 不符合契约，校验器必须能发现");
    }

    @Test
    void extractionRequestCarryingTheSnapshotMatchesTheAiContract() throws IOException {
        long userId = newUser();
        userService.updateProfile(userId, parse("{\"nickname\":\"小明\",\"sex\":\"male\",\"birthDate\":\"1998-05-20\"}"));
        userService.replaceInjuries(userId, List.of(new InjuryDto("右肩", "肩峰撞击", "history", "避免大幅外展")));

        ExtractionRequest request = new ExtractionRequest()
                .text("昨天练肩，哑铃肩推 20kg 3x12")
                .today(TODAY)
                .context(contextService.snapshot(userId));

        JsonNode json = mapper.valueToTree(request);

        SchemaSupport.assertValid(SchemaSupport.openApiComponent("ExtractionRequest"), json, "ExtractionRequest");
        assertThat(json.get("today").textValue()).isEqualTo(TODAY.toString());
        assertThat(json.at("/context/injuries/0/status").textValue()).isEqualTo("history");
        assertThat(json.at("/context/sex").textValue()).isEqualTo("male");
    }

    @Test
    void snapshotOfUnknownUserIs404() {
        assertThatThrownBy(() -> contextService.snapshot(Long.MAX_VALUE)).isInstanceOf(NotFoundException.class);
    }

    private JsonNode snapshotJson(UserContextSnapshot1 snapshot) {
        // 用容器里的 ObjectMapper：和 AiServiceClient 发请求用的是同一个
        return mapper.valueToTree(snapshot);
    }

    private JsonNode snapshotJson(long userId) {
        return snapshotJson(contextService.snapshot(userId));
    }

    private long newUser() {
        AppUser user = new AppUser();
        user.setDisplayName("快照测试-" + UUID.randomUUID().toString().substring(0, 8));
        user.setUpdatedAt(LocalDateTime.now());
        userMapper.insert(user);
        return user.getId();
    }

    private JsonNode parse(String json) {
        try {
            return mapper.readTree(json);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static TrainingCardDto sessionCard(LocalDate date, String name, String sessionRpe,
                                               List<ExerciseDto> exercises, SorenessDto... soreness) {
        FeedbackDto feedback = new FeedbackDto(List.of(soreness), null, null, null, null);
        return new TrainingCardDto(date, null, name, 60, sessionRpe == null ? null : new BigDecimal(sessionRpe),
                List.of(), null, null, exercises, feedback, null, List.of(), List.of(), List.of(), List.of());
    }

    private static ExerciseDto exercise(String rawName, String primaryMuscle, int normalSets, int warmupSets) {
        List<SetDto> sets = new ArrayList<>();
        for (int i = 0; i < warmupSets; i++) {
            sets.add(new SetDto(new BigDecimal("20"), false, 10, null, "warmup", null, null, null));
        }
        for (int i = 0; i < normalSets; i++) {
            sets.add(new SetDto(new BigDecimal("60"), false, 5, new BigDecimal("7"), "normal", null, null, null));
        }
        return new ExerciseDto(rawName, null, rawName, null, List.of(primaryMuscle), null, null, sets);
    }

    private static MuscleVolume1 volume(UserContextSnapshot1 snapshot, String muscle) {
        return snapshot.getRecent4WeekVolume().stream()
                .filter(v -> muscle.equals(v.getMuscle()))
                .findFirst()
                .orElseThrow();
    }
}
