package com.aifitcoach.backend.service;

import com.aifitcoach.backend.client.AiServiceClient;
import com.aifitcoach.backend.client.model.BodyFeedback1;
import com.aifitcoach.backend.client.model.EnvelopeTrainingLogResult;
import com.aifitcoach.backend.client.model.ExtractionRequest;
import com.aifitcoach.backend.client.model.MatchInfo1;
import com.aifitcoach.backend.client.model.ProcessedExercise1;
import com.aifitcoach.backend.client.model.ProcessedSession1;
import com.aifitcoach.backend.client.model.ProcessedSet1;
import com.aifitcoach.backend.client.model.RunMeta1;
import com.aifitcoach.backend.client.model.SorenessItem1;
import com.aifitcoach.backend.client.model.TrainingLogResult1;
import com.aifitcoach.backend.client.model.CandidateRef1;
import com.aifitcoach.backend.config.Json;
import com.aifitcoach.backend.config.RequestContext;
import com.aifitcoach.backend.dto.CandidateDto;
import com.aifitcoach.backend.dto.ExerciseDto;
import com.aifitcoach.backend.dto.FeedbackDto;
import com.aifitcoach.backend.dto.MatchDto;
import com.aifitcoach.backend.dto.SetDto;
import com.aifitcoach.backend.dto.SorenessDto;
import com.aifitcoach.backend.dto.TrainingCardDto;
import com.aifitcoach.backend.dto.TrainingSessionDetailDto;
import com.aifitcoach.backend.dto.TrainingSessionListItemDto;
import com.aifitcoach.backend.dto.TrainingSessionListDto;
import com.aifitcoach.backend.entity.TrainingExercise;
import com.aifitcoach.backend.entity.TrainingSession;
import com.aifitcoach.backend.entity.TrainingSet;
import com.aifitcoach.backend.error.AiServiceException;
import com.aifitcoach.backend.error.FieldError;
import com.aifitcoach.backend.error.NotFoundException;
import com.aifitcoach.backend.error.ValidationException;
import com.aifitcoach.backend.mapper.TrainingExerciseMapper;
import com.aifitcoach.backend.mapper.TrainingSessionMapper;
import com.aifitcoach.backend.mapper.TrainingSetMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 训练记录链路：extract（调 AI 服务，不入库）→ save（用户确认后入库）→ 查询/删除。
 * 抽取结果按 AI 返回原样转成卡片；入库数据以用户确认（可能改过）的卡片为准。
 */
@Service
public class TrainingService {

    private static final List<String> SET_TYPES =
            List.of("normal", "warmup", "bodyweight", "dropset", "failure", "timed", "distance");
    /** weight_kg 列是 DECIMAL(6,2)，再大入库就会被数据库拒绝 */
    private static final BigDecimal MAX_WEIGHT_KG = new BigDecimal("9999.99");
    /** 候选动作带的伤病提醒最长 500 字。AI 服务生成的一句话提醒远不到这个长度，拦的只是异常的超长内容 */
    private static final int MAX_CANDIDATE_CAUTION_CHARS = 500;

    private final TrainingSessionMapper sessionMapper;
    private final TrainingExerciseMapper exerciseMapper;
    private final TrainingSetMapper setMapper;
    private final UserContextService contextService;
    private final AiServiceClient aiServiceClient;
    private final AiCallLogService aiCallLogService;
    private final AiQuotaService aiQuotaService;

    public TrainingService(TrainingSessionMapper sessionMapper, TrainingExerciseMapper exerciseMapper,
                           TrainingSetMapper setMapper, UserContextService contextService,
                           AiServiceClient aiServiceClient, AiCallLogService aiCallLogService,
                           AiQuotaService aiQuotaService) {
        this.sessionMapper = sessionMapper;
        this.exerciseMapper = exerciseMapper;
        this.setMapper = setMapper;
        this.contextService = contextService;
        this.aiServiceClient = aiServiceClient;
        this.aiCallLogService = aiCallLogService;
        this.aiQuotaService = aiQuotaService;
    }

    /** 一句自然语言 → 确认卡片。AI 的 meta.calls 逐条落 ai_call_log */
    public TrainingCardDto extract(Long userId, String text, LocalDate today) {
        // text 的校验（@Valid）在控制器里已经做过了，参数不合法的请求走不到这里、也不占额度
        aiQuotaService.consume(userId);
        ExtractionRequest request = new ExtractionRequest()
                .text(text)
                .today(today)
                .context(contextService.snapshot(userId));
        EnvelopeTrainingLogResult envelope = aiServiceClient.trainingExtraction(request);
        aiCallLogService.record(userId, envelope.getMeta());
        TrainingLogResult1 data = envelope.getData();
        return toCard(data, envelope.getMeta());
    }

    private TrainingCardDto toCard(TrainingLogResult1 data, RunMeta1 meta) {
        ProcessedSession1 s = data.getSession();
        if (s == null) {
            // 和客户端里的结构检查同一个目的：上游内容不合格按 502 报，不让 NPE 变成 500
            throw new AiServiceException("AI 服务返回的训练记录缺少 session", null);
        }
        List<ExerciseDto> exercises = new ArrayList<>();
        for (ProcessedExercise1 e : orEmpty(data.getExercises())) {
            if (e != null) {
                exercises.add(toExerciseDto(e));
            }
        }
        BodyFeedback1 f = data.getFeedback();
        FeedbackDto feedback = f == null ? null : new FeedbackDto(
                orEmpty(f.getSoreness()).stream()
                        .filter(item -> item != null)
                        .map(item -> new SorenessDto(item.getArea(), item.getSeverity(), item.getNote()))
                        .toList(),
                f.getEnergy(),
                normalize(f.getSleepHours()),
                f.getSleepQuality(),
                f.getNotes());
        // 契约里带默认值的数组上游可能没给：这里补成 []，否则 extract 返回 null、入库后再查是 []，前后对不上
        return new TrainingCardDto(
                s.getDate(),
                s.getDateText(),
                s.getName(),
                s.getDurationMin(),
                normalize(s.getSessionRpe()),
                orEmpty(s.getBodyParts()),
                s.getLocation(),
                // AI 结果没有整次训练的 note 字段，卡片留空给用户填
                null,
                exercises,
                feedback,
                RequestContext.requestId(),
                orEmpty(data.getWarnings()),
                orEmpty(data.getUnresolved()),
                meta == null ? List.of() : orEmpty(meta.getSafetyFlags()),
                meta == null ? List.of() : orEmpty(meta.getAdvisories()));
    }

    private ExerciseDto toExerciseDto(ProcessedExercise1 e) {
        MatchInfo1 m = e.getMatch();
        MatchDto match = m == null ? null : new MatchDto(
                m.getId(),
                m.getName(),
                m.getStatus() == null ? null : m.getStatus().getValue(),
                normalize(m.getScore()),
                // 每个候选带着「选了它之后该入库的」muscles 和 caution，用户选中后前端直接取用
                orEmpty(m.getCandidates()).stream()
                        .filter(c -> c != null)
                        .map(c -> new CandidateDto(c.getId(), c.getName(), orEmpty(c.getMuscles()), c.getCaution()))
                        .toList());
        List<SetDto> sets = new ArrayList<>();
        for (ProcessedSet1 ps : orEmpty(e.getSets())) {
            if (ps == null) {
                continue;
            }
            sets.add(new SetDto(
                    normalize(ps.getWeightKg()),
                    ps.getUnitConverted(),
                    ps.getReps(),
                    normalize(ps.getRpe()),
                    ps.getSetType() == null ? null : ps.getSetType().getValue(),
                    ps.getDurationSec(),
                    ps.getDistanceM(),
                    ps.getNote()));
        }
        return new ExerciseDto(e.getRawName(), e.getExerciseId(), e.getName(), match,
                orEmpty(e.getMuscles()), e.getCaution(), e.getNote(), sets);
    }

    private static <T> List<T> orEmpty(List<T> list) {
        return list == null ? List.of() : list;
    }

    @Transactional
    public TrainingSessionDetailDto save(Long userId, TrainingCardDto card) {
        List<FieldError> details = validate(card);
        if (!details.isEmpty()) {
            throw new ValidationException(details);
        }
        TrainingSession session = new TrainingSession();
        session.setUserId(userId);
        session.setTrainingDate(card.date());
        session.setDateText(card.dateText());
        session.setName(card.name());
        session.setDurationMin(card.durationMin());
        session.setSessionRpe(card.sessionRpe());
        session.setBodyParts(Json.toJson(card.bodyParts() == null ? List.of() : card.bodyParts()));
        session.setLocation(card.location());
        session.setNote(card.note());
        FeedbackDto feedback = card.feedback();
        session.setSoreness(Json.toJson(feedback == null || feedback.soreness() == null ? List.of() : feedback.soreness()));
        session.setEnergy(feedback == null ? null : feedback.energy());
        session.setSleepHours(feedback == null ? null : feedback.sleepHours());
        session.setSleepQuality(feedback == null ? null : feedback.sleepQuality());
        session.setFeedbackNotes(feedback == null ? null : feedback.notes());
        session.setUpdatedAt(LocalDateTime.now());
        sessionMapper.insert(session);

        int order = 0;
        for (ExerciseDto exercise : card.exercises()) {
            TrainingExercise row = new TrainingExercise();
            row.setSessionId(session.getId());
            row.setOrderNo(order++);
            row.setRawName(exercise.rawName().trim());
            row.setExerciseId(exercise.exerciseId());
            row.setName(exercise.name());
            MatchDto match = exercise.match();
            row.setMatchId(match == null ? null : match.id());
            row.setMatchStatus(match == null ? null : match.status());
            row.setMatchScore(match == null ? null : match.score());
            row.setCandidates(match == null ? null : Json.toJson(match.candidates() == null ? List.of() : match.candidates()));
            row.setMuscles(Json.toJson(exercise.muscles() == null ? List.of() : exercise.muscles()));
            row.setCaution(exercise.caution());
            row.setNote(exercise.note());
            exerciseMapper.insert(row);

            int setOrder = 0;
            for (SetDto set : exercise.sets() == null ? List.<SetDto>of() : exercise.sets()) {
                TrainingSet setRow = new TrainingSet();
                setRow.setExerciseId(row.getId());
                setRow.setOrderNo(setOrder++);
                setRow.setWeightKg(set.weightKg());
                setRow.setUnitConverted(set.unitConverted() == null ? Boolean.FALSE : set.unitConverted());
                setRow.setReps(set.reps());
                setRow.setRpe(set.rpe());
                setRow.setSetType(set.setType() == null ? "normal" : set.setType());
                setRow.setDurationSec(set.durationSec());
                setRow.setDistanceM(set.distanceM());
                setRow.setNote(set.note());
                setMapper.insert(setRow);
            }
        }
        return get(userId, session.getId());
    }

    public TrainingSessionListDto list(Long userId, LocalDate from, LocalDate to) {
        LocalDate today = LocalDate.now();
        if (from == null) {
            from = today.minusDays(30);
        }
        if (to == null) {
            to = today;
        }
        if (from.isAfter(to)) {
            throw new ValidationException(List.of(new FieldError("from", "from 不能晚于 to")));
        }
        if (ChronoUnit.DAYS.between(from, to) > 365) {
            throw new ValidationException(List.of(new FieldError("to", "日期区间最长 366 天")));
        }
        List<TrainingSession> sessions = sessionMapper.selectList(new LambdaQueryWrapper<TrainingSession>()
                .eq(TrainingSession::getUserId, userId)
                .between(TrainingSession::getTrainingDate, from, to)
                .orderByDesc(TrainingSession::getTrainingDate)
                .orderByDesc(TrainingSession::getId)
                .last("LIMIT 200"));

        Map<Long, List<TrainingExercise>> exercisesBySession = loadExercises(
                sessions.stream().map(TrainingSession::getId).toList());
        List<Long> exerciseIds = exercisesBySession.values().stream()
                .flatMap(List::stream).map(TrainingExercise::getId).toList();
        Map<Long, Integer> setCounts = loadSetCounts(exerciseIds);

        List<TrainingSessionListItemDto> items = sessions.stream().map(s -> {
            List<TrainingExercise> exercises = exercisesBySession.getOrDefault(s.getId(), List.of());
            int setCount = exercises.stream().mapToInt(e -> setCounts.getOrDefault(e.getId(), 0)).sum();
            return new TrainingSessionListItemDto(
                    s.getId(),
                    s.getTrainingDate(),
                    s.getName(),
                    s.getDurationMin(),
                    normalize(s.getSessionRpe()),
                    Json.fromJsonList(s.getBodyParts(), String.class),
                    exercises.size(),
                    setCount);
        }).toList();
        return new TrainingSessionListDto(items);
    }

    public TrainingSessionDetailDto get(Long userId, Long id) {
        TrainingSession session = requireOwned(userId, id);
        List<TrainingExercise> exercises = exerciseMapper.selectList(new LambdaQueryWrapper<TrainingExercise>()
                .eq(TrainingExercise::getSessionId, session.getId())
                .orderByAsc(TrainingExercise::getOrderNo));
        List<Long> exerciseIds = exercises.stream().map(TrainingExercise::getId).toList();
        Map<Long, List<TrainingSet>> setsByExercise = new LinkedHashMap<>();
        if (!exerciseIds.isEmpty()) {
            for (TrainingSet st : setMapper.selectList(new LambdaQueryWrapper<TrainingSet>()
                    .in(TrainingSet::getExerciseId, exerciseIds))) {
                setsByExercise.computeIfAbsent(st.getExerciseId(), k -> new ArrayList<>()).add(st);
            }
        }
        for (List<TrainingSet> sets : setsByExercise.values()) {
            sets.sort(java.util.Comparator.comparingInt(TrainingSet::getOrderNo));
        }
        return toDetail(session, exercises, setsByExercise);
    }

    @Transactional
    public void delete(Long userId, Long id) {
        TrainingSession session = requireOwned(userId, id);
        List<Long> exerciseIds = exerciseMapper.selectList(new LambdaQueryWrapper<TrainingExercise>()
                        .eq(TrainingExercise::getSessionId, session.getId()))
                .stream().map(TrainingExercise::getId).toList();
        if (!exerciseIds.isEmpty()) {
            setMapper.delete(new LambdaQueryWrapper<TrainingSet>().in(TrainingSet::getExerciseId, exerciseIds));
        }
        exerciseMapper.delete(new LambdaQueryWrapper<TrainingExercise>().eq(TrainingExercise::getSessionId, session.getId()));
        sessionMapper.deleteById(session.getId());
    }

    private TrainingSession requireOwned(Long userId, Long id) {
        TrainingSession session = sessionMapper.selectById(id);
        // 别人的记录也报 404，不泄露数据是否存在
        if (session == null || !session.getUserId().equals(userId)) {
            throw new NotFoundException();
        }
        return session;
    }

    private TrainingSessionDetailDto toDetail(TrainingSession s, List<TrainingExercise> exercises,
                                              Map<Long, List<TrainingSet>> setsByExercise) {
        List<ExerciseDto> exerciseDtos = exercises.stream().map(e -> {
            List<SetDto> sets = setsByExercise.getOrDefault(e.getId(), List.of()).stream()
                    .map(st -> new SetDto(
                            normalize(st.getWeightKg()),
                            st.getUnitConverted(),
                            st.getReps(),
                            normalize(st.getRpe()),
                            st.getSetType(),
                            st.getDurationSec(),
                            st.getDistanceM(),
                            st.getNote()))
                    .toList();
            MatchDto match = new MatchDto(e.getMatchId(), e.getName(), e.getMatchStatus(),
                    normalize(e.getMatchScore()), Json.fromJsonList(e.getCandidates(), CandidateDto.class));
            return new ExerciseDto(e.getRawName(), e.getExerciseId(), e.getName(), match,
                    Json.fromJsonList(e.getMuscles(), String.class), e.getCaution(), e.getNote(), sets);
        }).toList();
        FeedbackDto feedback = new FeedbackDto(
                Json.fromJsonList(s.getSoreness(), SorenessDto.class),
                s.getEnergy(),
                normalize(s.getSleepHours()),
                s.getSleepQuality(),
                s.getFeedbackNotes());
        return new TrainingSessionDetailDto(
                s.getId(),
                s.getTrainingDate(),
                s.getDateText(),
                s.getName(),
                s.getDurationMin(),
                normalize(s.getSessionRpe()),
                Json.fromJsonList(s.getBodyParts(), String.class),
                s.getLocation(),
                s.getNote(),
                exerciseDtos,
                feedback,
                toOffset(s.getCreatedAt()),
                toOffset(s.getUpdatedAt()));
    }

    private Map<Long, List<TrainingExercise>> loadExercises(List<Long> sessionIds) {
        if (sessionIds.isEmpty()) {
            return Map.of();
        }
        List<TrainingExercise> rows = exerciseMapper.selectList(new LambdaQueryWrapper<TrainingExercise>()
                .in(TrainingExercise::getSessionId, sessionIds)
                .orderByAsc(TrainingExercise::getOrderNo));
        return rows.stream().collect(Collectors.groupingBy(TrainingExercise::getSessionId,
                LinkedHashMap::new, Collectors.toList()));
    }

    private Map<Long, Integer> loadSetCounts(List<Long> exerciseIds) {
        if (exerciseIds.isEmpty()) {
            return Map.of();
        }
        List<TrainingSet> rows = setMapper.selectList(new LambdaQueryWrapper<TrainingSet>()
                .in(TrainingSet::getExerciseId, exerciseIds));
        return rows.stream().collect(Collectors.groupingBy(TrainingSet::getExerciseId, Collectors.summingInt(x -> 1)));
    }

    /** 入库校验，规则和文案见 app-api.md「POST /training/sessions」 */
    private static List<FieldError> validate(TrainingCardDto card) {
        List<FieldError> details = new ArrayList<>();
        if (card.date() == null) {
            details.add(new FieldError("date", "请选择训练日期"));
        }
        // 下面几条文档没写，但列宽就这么多：不在这里拦，MySQL 严格模式下插入会直接报 500
        if (card.dateText() != null && card.dateText().length() > 30) {
            details.add(new FieldError("dateText", "日期说法最长 30 字"));
        }
        if (card.name() != null && card.name().length() > 100) {
            details.add(new FieldError("name", "训练名称最长 100 字"));
        }
        if (card.location() != null && card.location().length() > 100) {
            details.add(new FieldError("location", "地点最长 100 字"));
        }
        if (card.sessionRpe() != null
                && (card.sessionRpe().compareTo(BigDecimal.ONE) < 0 || card.sessionRpe().compareTo(BigDecimal.TEN) > 0)) {
            details.add(new FieldError("sessionRpe", "RPE 需在 1–10 之间"));
        }
        if (card.durationMin() != null && card.durationMin() < 0) {
            details.add(new FieldError("durationMin", "时长不能为负数"));
        }
        // 反馈的取值范围沿用文档里标注的区间；不拦住的话，会拼出不符合 user-context schema 的快照
        FeedbackDto feedback = card.feedback();
        if (feedback != null) {
            if (outOfRange(feedback.energy(), 1, 5)) {
                details.add(new FieldError("feedback.energy", "精力需在 1–5 之间"));
            }
            if (outOfRange(feedback.sleepQuality(), 1, 5)) {
                details.add(new FieldError("feedback.sleepQuality", "睡眠质量需在 1–5 之间"));
            }
            if (feedback.sleepHours() != null
                    && (feedback.sleepHours().signum() < 0 || feedback.sleepHours().compareTo(new BigDecimal("24")) > 0)) {
                details.add(new FieldError("feedback.sleepHours", "睡眠时长需在 0–24 之间"));
            }
            List<SorenessDto> soreness = feedback.soreness() == null ? List.of() : feedback.soreness();
            for (int i = 0; i < soreness.size(); i++) {
                SorenessDto item = soreness.get(i);
                if (item == null || item.area() == null || item.area().isBlank()) {
                    details.add(new FieldError("feedback.soreness[" + i + "].area", "请填写酸痛部位"));
                } else if (outOfRange(item.severity(), 1, 5)) {
                    details.add(new FieldError("feedback.soreness[" + i + "].severity", "酸痛程度需在 1–5 之间"));
                }
            }
        }
        if (card.exercises() == null || card.exercises().isEmpty()) {
            details.add(new FieldError("exercises", "至少要有一个动作"));
            return details;
        }
        for (int i = 0; i < card.exercises().size(); i++) {
            ExerciseDto exercise = card.exercises().get(i);
            String prefix = "exercises[" + i + "]";
            if (exercise == null) {
                details.add(new FieldError(prefix, "动作不能为空"));
                continue;
            }
            if (exercise.rawName() == null || exercise.rawName().isBlank()) {
                details.add(new FieldError(prefix + ".rawName", "动作名称不能为空"));
            } else if (exercise.rawName().length() > 100) {
                details.add(new FieldError(prefix + ".rawName", "动作名称最长 100 字"));
            }
            if (exercise.name() != null && exercise.name().length() > 100) {
                details.add(new FieldError(prefix + ".name", "动作名称最长 100 字"));
            }
            if (exercise.exerciseId() != null && exercise.exerciseId().length() > 64) {
                details.add(new FieldError(prefix + ".exerciseId", "动作 ID 最长 64 字"));
            }
            // 候选只做最基本的校验：muscles 是字符串数组由请求体的类型保证（不是数组就解析不了，直接 400），这里只拦提醒的长度
            MatchDto match = exercise.match();
            List<CandidateDto> candidates = match == null || match.candidates() == null ? List.of() : match.candidates();
            for (int k = 0; k < candidates.size(); k++) {
                CandidateDto candidate = candidates.get(k);
                if (candidate != null && candidate.caution() != null && candidate.caution().length() > MAX_CANDIDATE_CAUTION_CHARS) {
                    details.add(new FieldError(prefix + ".match.candidates[" + k + "].caution", "候选动作的提醒最长 500 字"));
                }
            }
            List<SetDto> sets = exercise.sets() == null ? List.of() : exercise.sets();
            for (int j = 0; j < sets.size(); j++) {
                SetDto set = sets.get(j);
                String setPrefix = prefix + ".sets[" + j + "]";
                if (set == null) {
                    details.add(new FieldError(setPrefix, "这一组不能为空"));
                    continue;
                }
                if (set.weightKg() != null && set.weightKg().signum() < 0) {
                    details.add(new FieldError(setPrefix + ".weightKg", "重量不能为负数"));
                } else if (set.weightKg() != null
                        && set.weightKg().setScale(2, RoundingMode.HALF_UP).compareTo(MAX_WEIGHT_KG) > 0) {
                    // 列只留两位小数，入库前会四舍五入：9999.995 会进位成 10000.00，同样放不下
                    details.add(new FieldError(setPrefix + ".weightKg", "重量不能超过 9999.99"));
                }
                // 没传按 normal 存（和契约的默认值一致），传了就必须是七种之一
                if (set.setType() != null && !SET_TYPES.contains(set.setType())) {
                    details.add(new FieldError(setPrefix + ".setType",
                            "setType 只能是 " + String.join(" / ", SET_TYPES)));
                }
                if (set.reps() != null && set.reps() < 0) {
                    details.add(new FieldError(setPrefix + ".reps", "次数不能为负数"));
                }
                if (set.rpe() != null
                        && (set.rpe().compareTo(BigDecimal.ONE) < 0 || set.rpe().compareTo(BigDecimal.TEN) > 0)) {
                    details.add(new FieldError(setPrefix + ".rpe", "RPE 需在 1–10 之间"));
                }
                if (set.durationSec() != null && set.durationSec() < 0) {
                    details.add(new FieldError(setPrefix + ".durationSec", "时长不能为负数"));
                }
                if (set.distanceM() != null && set.distanceM() < 0) {
                    details.add(new FieldError(setPrefix + ".distanceM", "距离不能为负数"));
                }
            }
        }
        return details;
    }

    /** 值为空算合法；有值时必须在 [min, max] 内 */
    private static boolean outOfRange(Integer value, int min, int max) {
        return value != null && (value < min || value > max);
    }

    /** DECIMAL 列回来常带多余的小数位（20.00），展示成 20 更贴近用户输入 */
    private static BigDecimal normalize(BigDecimal value) {
        if (value == null) {
            return null;
        }
        BigDecimal stripped = value.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
    }

    private static java.time.OffsetDateTime toOffset(LocalDateTime time) {
        return time == null ? null : time.atZone(ZoneId.systemDefault()).toOffsetDateTime();
    }
}
