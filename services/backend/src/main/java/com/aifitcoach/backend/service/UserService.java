package com.aifitcoach.backend.service;

import com.aifitcoach.backend.config.Json;
import com.aifitcoach.backend.dto.BodyMetricDto;
import com.aifitcoach.backend.dto.BodyMetricsRequest;
import com.aifitcoach.backend.dto.InjuryDto;
import com.aifitcoach.backend.dto.MeDto;
import com.aifitcoach.backend.entity.AppUser;
import com.aifitcoach.backend.entity.BodyMetric;
import com.aifitcoach.backend.entity.InjuryRecord;
import com.aifitcoach.backend.entity.UserProfile;
import com.aifitcoach.backend.error.FieldError;
import com.aifitcoach.backend.error.NotFoundException;
import com.aifitcoach.backend.error.ValidationException;
import com.aifitcoach.backend.mapper.AppUserMapper;
import com.aifitcoach.backend.mapper.BodyMetricMapper;
import com.aifitcoach.backend.mapper.InjuryRecordMapper;
import com.aifitcoach.backend.mapper.UserProfileMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

/**
 * 「我」的读写。PUT /me/profile 的部分更新语义（没出现的字段不动、显式 null 清空）
 * 用 JsonNode 逐字段判断，记录里区分不了「没传」和「传了 null」。
 */
@Service
public class UserService {

    private static final List<String> SEXES = List.of("male", "female", "other");
    private static final List<String> GOALS = List.of("增肌", "减脂", "力量", "体能", "体态改善");
    private static final List<String> LEVELS = List.of("新手", "初级", "中级", "高级");
    private static final List<String> INJURY_STATUSES = List.of("active", "history");

    private final AppUserMapper userMapper;
    private final UserProfileMapper profileMapper;
    private final InjuryRecordMapper injuryMapper;
    private final BodyMetricMapper bodyMetricMapper;

    public UserService(AppUserMapper userMapper, UserProfileMapper profileMapper,
                       InjuryRecordMapper injuryMapper, BodyMetricMapper bodyMetricMapper) {
        this.userMapper = userMapper;
        this.profileMapper = profileMapper;
        this.injuryMapper = injuryMapper;
        this.bodyMetricMapper = bodyMetricMapper;
    }

    public MeDto getMe(Long userId) {
        AppUser user = userMapper.selectById(userId);
        if (user == null) {
            throw new NotFoundException("用户不存在");
        }
        UserProfile profile = profileMapper.selectById(userId);
        List<InjuryDto> injuries = injuryMapper.selectList(new LambdaQueryWrapper<InjuryRecord>()
                        .eq(InjuryRecord::getUserId, userId)
                        .orderByAsc(InjuryRecord::getId))
                .stream()
                .map(r -> new InjuryDto(r.getArea(), r.getDescription(), r.getStatus(), r.getMedicalAdvice()))
                .toList();
        BodyMetric latest = latestMetric(userId);
        return new MeDto(
                user.getId(),
                user.getDisplayName(),
                profile == null ? null : profile.getNickname(),
                profile == null ? null : profile.getSex(),
                profile == null ? null : profile.getBirthDate(),
                profile == null ? null : profile.getGoal(),
                profile == null ? null : profile.getExperienceLevel(),
                profile == null ? null : profile.getTrainingDaysPerWeek(),
                profile == null ? null : profile.getSessionLengthMin(),
                profile == null ? List.of() : Json.fromJsonList(profile.getAvailableEquipment(), String.class),
                profile == null ? List.of() : Json.fromJsonList(profile.getPreferences(), String.class),
                injuries,
                latest == null ? null : toMetricDto(latest),
                user.getCreatedAt() == null ? null
                        : user.getCreatedAt().atZone(ZoneId.systemDefault()).toOffsetDateTime());
    }

    @Transactional
    public MeDto updateProfile(Long userId, JsonNode body) {
        UserProfile profile = profileMapper.selectById(userId);
        boolean isNew = profile == null;
        if (isNew) {
            profile = new UserProfile();
            profile.setUserId(userId);
        }
        List<FieldError> details = new ArrayList<>();

        if (body.has("nickname")) {
            JsonNode node = body.get("nickname");
            profile.setNickname(node.isNull() ? null : text(node, "nickname", 100, details));
        }
        if (body.has("sex")) {
            JsonNode node = body.get("sex");
            if (node.isNull()) {
                profile.setSex(null);
            } else {
                String value = node.asText();
                if (SEXES.contains(value)) {
                    profile.setSex(value);
                } else {
                    details.add(new FieldError("sex", "sex 只能是 male / female / other"));
                }
            }
        }
        if (body.has("birthDate")) {
            JsonNode node = body.get("birthDate");
            if (node.isNull()) {
                profile.setBirthDate(null);
            } else {
                try {
                    profile.setBirthDate(LocalDate.parse(node.asText()));
                } catch (DateTimeParseException e) {
                    details.add(new FieldError("birthDate", "出生日期格式应为 YYYY-MM-DD"));
                }
            }
        }
        if (body.has("goal")) {
            JsonNode node = body.get("goal");
            if (node.isNull()) {
                profile.setGoal(null);
            } else {
                String value = node.asText();
                if (GOALS.contains(value)) {
                    profile.setGoal(value);
                } else {
                    details.add(new FieldError("goal", "goal 只能是 增肌 / 减脂 / 力量 / 体能 / 体态改善"));
                }
            }
        }
        if (body.has("experienceLevel")) {
            JsonNode node = body.get("experienceLevel");
            if (node.isNull()) {
                profile.setExperienceLevel(null);
            } else {
                String value = node.asText();
                if (LEVELS.contains(value)) {
                    profile.setExperienceLevel(value);
                } else {
                    details.add(new FieldError("experienceLevel", "experienceLevel 只能是 新手 / 初级 / 中级 / 高级"));
                }
            }
        }
        if (body.has("trainingDaysPerWeek")) {
            JsonNode node = body.get("trainingDaysPerWeek");
            if (node.isNull()) {
                profile.setTrainingDaysPerWeek(null);
            } else if (node.isInt() && node.asInt() >= 1 && node.asInt() <= 7) {
                profile.setTrainingDaysPerWeek(node.asInt());
            } else {
                details.add(new FieldError("trainingDaysPerWeek", "trainingDaysPerWeek 需在 1–7 之间"));
            }
        }
        if (body.has("sessionLengthMin")) {
            JsonNode node = body.get("sessionLengthMin");
            if (node.isNull()) {
                profile.setSessionLengthMin(null);
            } else if (node.isInt() && node.asInt() >= 15 && node.asInt() <= 600) {
                profile.setSessionLengthMin(node.asInt());
            } else {
                details.add(new FieldError("sessionLengthMin", "sessionLengthMin 需在 15–600 之间"));
            }
        }
        if (body.has("availableEquipment")) {
            profile.setAvailableEquipment(Json.toJson(stringList(body.get("availableEquipment"), "availableEquipment", details)));
        }
        if (body.has("preferences")) {
            profile.setPreferences(Json.toJson(stringList(body.get("preferences"), "preferences", details)));
        }

        if (!details.isEmpty()) {
            throw new ValidationException(details);
        }
        profile.setUpdatedAt(LocalDateTime.now());
        if (isNew) {
            profileMapper.insert(profile);
        } else {
            profileMapper.updateById(profile);
        }
        return getMe(userId);
    }

    @Transactional
    public MeDto replaceInjuries(Long userId, List<InjuryDto> injuries) {
        List<InjuryDto> list = injuries == null ? List.of() : injuries;
        List<FieldError> details = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            InjuryDto injury = list.get(i);
            String prefix = "injuries[" + i + "]";
            if (injury == null) {
                details.add(new FieldError(prefix, "伤病记录不能为空"));
                continue;
            }
            if (injury.area() == null || injury.area().isBlank()) {
                details.add(new FieldError(prefix + ".area", "部位不能为空"));
            } else if (injury.area().length() > 50) {
                details.add(new FieldError(prefix + ".area", "部位最长 50 字"));
            }
            if (injury.description() == null || injury.description().isBlank()) {
                details.add(new FieldError(prefix + ".description", "伤病说明不能为空"));
            } else if (injury.description().length() > 200) {
                details.add(new FieldError(prefix + ".description", "伤病说明最长 200 字"));
            }
            String status = injury.status() == null || injury.status().isBlank() ? "history" : injury.status();
            if (!INJURY_STATUSES.contains(status)) {
                details.add(new FieldError(prefix + ".status", "status 只能是 active / history"));
            }
            if (injury.medicalAdvice() != null && injury.medicalAdvice().length() > 500) {
                details.add(new FieldError(prefix + ".medicalAdvice", "医嘱最长 500 字"));
            }
        }
        if (!details.isEmpty()) {
            throw new ValidationException(details);
        }
        injuryMapper.delete(new LambdaQueryWrapper<InjuryRecord>().eq(InjuryRecord::getUserId, userId));
        for (InjuryDto injury : list) {
            InjuryRecord record = new InjuryRecord();
            record.setUserId(userId);
            record.setArea(injury.area().trim());
            record.setDescription(injury.description().trim());
            record.setStatus(injury.status() == null || injury.status().isBlank() ? "history" : injury.status());
            record.setMedicalAdvice(injury.medicalAdvice());
            injuryMapper.insert(record);
        }
        return getMe(userId);
    }

    @Transactional
    public MeDto addBodyMetric(Long userId, BodyMetricsRequest request) {
        List<FieldError> details = new ArrayList<>();
        if (request.heightCm() == null && request.weightKg() == null && request.bodyFatPct() == null) {
            // 全空的一条会按「最近一次」被取用，把上一条真实数据挡住
            details.add(new FieldError("heightCm", "身高、体重、体脂率至少填一项"));
        }
        checkPositive(request.heightCm(), 300, "heightCm", "身高", details);
        checkPositive(request.weightKg(), 500, "weightKg", "体重", details);
        checkPositive(request.bodyFatPct(), 100, "bodyFatPct", "体脂率", details);
        LocalDate measuredOn = request.measuredOn() == null ? LocalDate.now() : request.measuredOn();
        if (measuredOn.isAfter(LocalDate.now())) {
            // 未来日期的记录会一直排在「最近一次」的位置，把之后真实的测量全挡住
            details.add(new FieldError("measuredOn", "测量日期不能晚于今天"));
        }
        if (!details.isEmpty()) {
            throw new ValidationException(details);
        }
        // 同一天只留一条：当天再记一次按更正处理，整条换成这次的值（清空的项也要真的清掉）
        BodyMetric sameDay = bodyMetricMapper.selectOne(new LambdaQueryWrapper<BodyMetric>()
                .eq(BodyMetric::getUserId, userId)
                .eq(BodyMetric::getMeasuredOn, measuredOn)
                .last("LIMIT 1"));
        if (sameDay != null) {
            bodyMetricMapper.deleteById(sameDay.getId());
        }
        BodyMetric metric = new BodyMetric();
        metric.setUserId(userId);
        metric.setHeightCm(request.heightCm());
        metric.setWeightKg(request.weightKg());
        metric.setBodyFatPct(request.bodyFatPct());
        metric.setMeasuredOn(measuredOn);
        bodyMetricMapper.insert(metric);
        return getMe(userId);
    }

    private BodyMetric latestMetric(Long userId) {
        return bodyMetricMapper.selectOne(new LambdaQueryWrapper<BodyMetric>()
                .eq(BodyMetric::getUserId, userId)
                .orderByDesc(BodyMetric::getMeasuredOn)
                .orderByDesc(BodyMetric::getId)
                .last("LIMIT 1"));
    }

    private BodyMetricDto toMetricDto(BodyMetric metric) {
        return new BodyMetricDto(metric.getHeightCm(), metric.getWeightKg(), metric.getBodyFatPct(), metric.getMeasuredOn());
    }

    private String text(JsonNode node, String field, int maxLen, List<FieldError> details) {
        String value = node.asText().trim();
        if (value.isEmpty()) {
            return null;
        }
        if (value.length() > maxLen) {
            details.add(new FieldError(field, field + " 最长 " + maxLen + " 字"));
            return null;
        }
        return value;
    }

    private List<String> stringList(JsonNode node, String field, List<FieldError> details) {
        if (node.isNull()) {
            return List.of();
        }
        if (!node.isArray()) {
            details.add(new FieldError(field, field + " 需要是字符串数组"));
            return List.of();
        }
        List<String> values = new ArrayList<>();
        for (JsonNode item : node) {
            if (item.isTextual() && !item.asText().isBlank() && item.asText().length() <= 200) {
                values.add(item.asText().trim());
            } else if (!item.isTextual()) {
                details.add(new FieldError(field, field + " 需要是字符串数组"));
            }
        }
        return values;
    }

    private void checkPositive(BigDecimal value, int max, String field, String label, List<FieldError> details) {
        if (value == null) {
            return;
        }
        if (value.signum() <= 0 || value.compareTo(BigDecimal.valueOf(max)) > 0) {
            details.add(new FieldError(field, label + "需大于 0 且不超过 " + max));
        }
    }
}
