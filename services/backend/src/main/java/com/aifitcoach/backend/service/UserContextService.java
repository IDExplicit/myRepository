package com.aifitcoach.backend.service;

import com.aifitcoach.backend.client.model.BodyMetrics1;
import com.aifitcoach.backend.client.model.InjuryNote1;
import com.aifitcoach.backend.client.model.MuscleVolume1;
import com.aifitcoach.backend.client.model.PainNote1;
import com.aifitcoach.backend.client.model.RecentSession1;
import com.aifitcoach.backend.client.model.UserContextSnapshot1;
import com.aifitcoach.backend.config.Json;
import com.aifitcoach.backend.dto.SorenessDto;
import com.aifitcoach.backend.entity.AppUser;
import com.aifitcoach.backend.entity.BodyMetric;
import com.aifitcoach.backend.entity.InjuryRecord;
import com.aifitcoach.backend.entity.TrainingExercise;
import com.aifitcoach.backend.entity.TrainingSession;
import com.aifitcoach.backend.entity.TrainingSet;
import com.aifitcoach.backend.entity.UserProfile;
import com.aifitcoach.backend.error.NotFoundException;
import com.aifitcoach.backend.mapper.AppUserMapper;
import com.aifitcoach.backend.mapper.BodyMetricMapper;
import com.aifitcoach.backend.mapper.InjuryRecordMapper;
import com.aifitcoach.backend.mapper.TrainingExerciseMapper;
import com.aifitcoach.backend.mapper.TrainingSessionMapper;
import com.aifitcoach.backend.mapper.TrainingSetMapper;
import com.aifitcoach.backend.mapper.UserProfileMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.Period;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 从数据库组装用户上下文快照，输出必须符合 contracts/user-context.schema.json
 * （生成的模型类本身就是按这份 schema 建模的，序列化后用 JSON Schema 校验器兜底）。
 * AI 服务无状态，快照随每次请求传入，这里能查到的信息越准，AI 的建议越个性化。
 */
@Service
public class UserContextService {

    private final AppUserMapper userMapper;
    private final UserProfileMapper profileMapper;
    private final InjuryRecordMapper injuryMapper;
    private final BodyMetricMapper bodyMetricMapper;
    private final TrainingSessionMapper sessionMapper;
    private final TrainingExerciseMapper exerciseMapper;
    private final TrainingSetMapper setMapper;

    public UserContextService(AppUserMapper userMapper, UserProfileMapper profileMapper,
                              InjuryRecordMapper injuryMapper, BodyMetricMapper bodyMetricMapper,
                              TrainingSessionMapper sessionMapper, TrainingExerciseMapper exerciseMapper,
                              TrainingSetMapper setMapper) {
        this.userMapper = userMapper;
        this.profileMapper = profileMapper;
        this.injuryMapper = injuryMapper;
        this.bodyMetricMapper = bodyMetricMapper;
        this.sessionMapper = sessionMapper;
        this.exerciseMapper = exerciseMapper;
        this.setMapper = setMapper;
    }

    public UserContextSnapshot1 snapshot(Long userId) {
        AppUser user = userMapper.selectById(userId);
        if (user == null) {
            throw new NotFoundException("用户不存在");
        }
        UserProfile profile = profileMapper.selectById(userId);
        LocalDate today = LocalDate.now();

        List<InjuryNote1> injuries = injuryMapper.selectList(new LambdaQueryWrapper<InjuryRecord>()
                        .eq(InjuryRecord::getUserId, userId)
                        .orderByAsc(InjuryRecord::getId))
                .stream()
                .map(r -> new InjuryNote1()
                        .area(r.getArea())
                        .description(r.getDescription())
                        .status(InjuryNote1.StatusEnum.fromValue(r.getStatus()))
                        .medicalAdvice(r.getMedicalAdvice()))
                .toList();

        BodyMetric latest = bodyMetricMapper.selectOne(new LambdaQueryWrapper<BodyMetric>()
                .eq(BodyMetric::getUserId, userId)
                .orderByDesc(BodyMetric::getMeasuredOn)
                .orderByDesc(BodyMetric::getId)
                .last("LIMIT 1"));
        BodyMetrics1 metrics = null;
        if (latest != null) {
            metrics = new BodyMetrics1()
                    .heightCm(latest.getHeightCm())
                    .weightKg(latest.getWeightKg())
                    .bodyFatPct(latest.getBodyFatPct())
                    .measuredOn(latest.getMeasuredOn());
        }

        List<TrainingSession> recent = sessionMapper.selectList(new LambdaQueryWrapper<TrainingSession>()
                .eq(TrainingSession::getUserId, userId)
                .orderByDesc(TrainingSession::getTrainingDate)
                .orderByDesc(TrainingSession::getId)
                .last("LIMIT 8"));
        List<RecentSession1> recentSessions = recent.stream()
                .map(s -> new RecentSession1()
                        .date(s.getTrainingDate())
                        .name(s.getName())
                        // 快照要过 schema 校验（rpe 1–10），越界的值宁可不给 AI，否则这个用户每次抽取都会 502
                        .rpe(s.getSessionRpe() != null && s.getSessionRpe().compareTo(BigDecimal.ONE) >= 0
                                && s.getSessionRpe().compareTo(BigDecimal.TEN) <= 0 ? s.getSessionRpe() : null)
                        .note(s.getNote()))
                .toList();

        List<TrainingSession> last28 = sessionMapper.selectList(new LambdaQueryWrapper<TrainingSession>()
                .eq(TrainingSession::getUserId, userId)
                .ge(TrainingSession::getTrainingDate, today.minusDays(27))
                .le(TrainingSession::getTrainingDate, today)
                .orderByAsc(TrainingSession::getTrainingDate));

        List<TrainingSession> last14 = last28.stream()
                .filter(s -> !s.getTrainingDate().isBefore(today.minusDays(13)))
                .toList();
        List<PainNote1> painNotes = new ArrayList<>();
        for (TrainingSession s : last14) {
            for (SorenessDto sore : Json.fromJsonList(s.getSoreness(), SorenessDto.class)) {
                if (sore == null || sore.area() == null || sore.area().isBlank()) {
                    continue;
                }
                // 同上：schema 要求 severity 为 1–5 或 null
                painNotes.add(new PainNote1()
                        .area(sore.area())
                        .when(sore.note())
                        .severity(sore.severity() != null && sore.severity() >= 1 && sore.severity() <= 5
                                ? sore.severity() : null));
            }
        }

        List<MuscleVolume1> volume = volumeOfLast4Weeks(last28);

        Integer age = null;
        if (profile != null && profile.getBirthDate() != null && !profile.getBirthDate().isAfter(today)) {
            age = Period.between(profile.getBirthDate(), today).getYears();
        }

        return new UserContextSnapshot1()
                .nickname(profile == null ? null : profile.getNickname())
                .age(age)
                .sex(profile == null ? null : UserContextSnapshot1.SexEnum.fromValue(profile.getSex()))
                .goal(profile == null ? null : profile.getGoal())
                .experienceLevel(profile == null ? null : profile.getExperienceLevel())
                .trainingDaysPerWeek(profile == null ? null : profile.getTrainingDaysPerWeek())
                .sessionLengthMin(profile == null ? null : profile.getSessionLengthMin())
                .availableEquipment(profile == null ? List.of() : Json.fromJsonList(profile.getAvailableEquipment(), String.class))
                .injuries(injuries)
                .painNotes(painNotes)
                .bodyMetrics(metrics)
                .recent4WeekVolume(volume)
                .recentSessions(recentSessions)
                .currentPlan(null)
                .preferences(profile == null ? List.of() : Json.fromJsonList(profile.getPreferences(), String.class))
                .notes(null);
    }

    /**
     * 最近 28 天按部位统计：sessions 是包含该部位动作的训练次数，hard_sets 不含热身组。
     * 部位取动作 muscles 的第一项（主部位），一次训练练到多个部位会重复计入。
     */
    private List<MuscleVolume1> volumeOfLast4Weeks(List<TrainingSession> sessions) {
        if (sessions.isEmpty()) {
            return List.of();
        }
        List<Long> sessionIds = sessions.stream().map(TrainingSession::getId).toList();
        List<TrainingExercise> exercises = exerciseMapper.selectList(new LambdaQueryWrapper<TrainingExercise>()
                .in(TrainingExercise::getSessionId, sessionIds));
        if (exercises.isEmpty()) {
            return List.of();
        }
        Map<Long, List<TrainingExercise>> bySession = new HashMap<>();
        for (TrainingExercise e : exercises) {
            bySession.computeIfAbsent(e.getSessionId(), k -> new ArrayList<>()).add(e);
        }
        List<Long> exerciseIds = exercises.stream().map(TrainingExercise::getId).toList();
        Map<Long, List<TrainingSet>> setsByExercise = new HashMap<>();
        for (TrainingSet st : setMapper.selectList(new LambdaQueryWrapper<TrainingSet>().in(TrainingSet::getExerciseId, exerciseIds))) {
            setsByExercise.computeIfAbsent(st.getExerciseId(), k -> new ArrayList<>()).add(st);
        }

        Map<String, Agg> aggregates = new HashMap<>();
        for (TrainingSession session : sessions) {
            for (TrainingExercise e : bySession.getOrDefault(session.getId(), List.of())) {
                List<String> muscles = Json.fromJsonList(e.getMuscles(), String.class);
                if (muscles.isEmpty()) {
                    continue;
                }
                Agg agg = aggregates.computeIfAbsent(muscles.get(0), k -> new Agg());
                agg.sessionIds.add(session.getId());
                for (TrainingSet st : setsByExercise.getOrDefault(e.getId(), List.of())) {
                    if (!"warmup".equals(st.getSetType())) {
                        agg.hardSets++;
                    }
                }
            }
        }
        return aggregates.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> new MuscleVolume1()
                        .muscle(entry.getKey())
                        .sessions(entry.getValue().sessionIds.size())
                        .hardSets(entry.getValue().hardSets))
                .toList();
    }

    private static final class Agg {
        private final Set<Long> sessionIds = new HashSet<>();
        private int hardSets = 0;
    }
}
