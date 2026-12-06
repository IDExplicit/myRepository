package com.aifitcoach.backend.service;

import com.aifitcoach.backend.client.AiServiceClient;
import com.aifitcoach.backend.client.model.Alternative1;
import com.aifitcoach.backend.client.model.CommonError1;
import com.aifitcoach.backend.client.model.EnvelopeEquipmentResult;
import com.aifitcoach.backend.client.model.EquipmentIdentification1;
import com.aifitcoach.backend.client.model.EquipmentRequest;
import com.aifitcoach.backend.client.model.EquipmentResult1;
import com.aifitcoach.backend.client.model.Guide1;
import com.aifitcoach.backend.client.model.MatchInfo1;
import com.aifitcoach.backend.client.model.Personalization1;
import com.aifitcoach.backend.client.model.RunMeta1;
import com.aifitcoach.backend.config.AppProperties;
import com.aifitcoach.backend.config.RequestContext;
import com.aifitcoach.backend.dto.CandidateDto;
import com.aifitcoach.backend.dto.EquipmentAlternativeDto;
import com.aifitcoach.backend.dto.EquipmentCandidateDto;
import com.aifitcoach.backend.dto.EquipmentCommonErrorDto;
import com.aifitcoach.backend.dto.EquipmentGuideDto;
import com.aifitcoach.backend.dto.EquipmentIdentificationDto;
import com.aifitcoach.backend.dto.EquipmentPersonalizationDto;
import com.aifitcoach.backend.dto.EquipmentRecognitionDto;
import com.aifitcoach.backend.dto.MatchDto;
import com.aifitcoach.backend.error.AiServiceException;
import com.aifitcoach.backend.error.FieldError;
import com.aifitcoach.backend.error.ValidationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 器械识别：校验上传的照片 → 读成 base64 调 AI 服务 → 转成小程序用的结构。
 * 图片格式只看文件头，不信浏览器给的 Content-Type 和扩展名：发给 AI 服务的 mime 必须和真实内容一致。
 */
@Service
public class EquipmentService {

    private static final Logger log = LoggerFactory.getLogger(EquipmentService.class);

    /** app-api.md：照片不超过 5 MB。GlobalExceptionHandler 在容器层面拦下超大文件时用同一句文案 */
    static final long MAX_BYTES = 5L * 1024 * 1024;
    public static final String OVER_SIZE_MESSAGE = "照片不能超过 5 MB";
    /** AI 服务的契约里 user_hint 最长 200 字 */
    private static final int MAX_HINT_CHARS = 200;
    private static final byte[] PNG_SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};

    private final UserContextService contextService;
    private final AiServiceClient aiServiceClient;
    private final AiCallLogService aiCallLogService;
    private final AiQuotaService aiQuotaService;
    /** 上传的照片留档目录；配置为空时是 null，不保存 */
    private final Path imageDir;

    public EquipmentService(UserContextService contextService, AiServiceClient aiServiceClient,
                            AiCallLogService aiCallLogService, AiQuotaService aiQuotaService, AppProperties props) {
        this.contextService = contextService;
        this.aiServiceClient = aiServiceClient;
        this.aiCallLogService = aiCallLogService;
        this.aiQuotaService = aiQuotaService;
        String dir = props.getStorage().getEquipmentDir();
        this.imageDir = dir == null || dir.isBlank() ? null : Path.of(dir.trim());
    }

    public EquipmentRecognitionDto recognize(Long userId, MultipartFile file, String hint) {
        byte[] bytes = readImage(file);
        String userHint = normalizeHint(hint);
        String mime = sniffMime(bytes);
        if (mime == null) {
            throw new ValidationException(List.of(new FieldError("file", "照片只能是 JPEG / PNG / WebP 格式")));
        }
        // 照片的各项校验都过了、马上要调 AI：先扣一次每日限额。放在留档之前，被拒的请求不留照片
        aiQuotaService.consume(userId);
        String requestId = RequestContext.requestId();
        saveImage(requestId, mime, bytes);

        EnvelopeEquipmentResult envelope = aiServiceClient.equipmentRecognition(new EquipmentRequest()
                .imageBase64(Base64.getEncoder().encodeToString(bytes))
                .mime(EquipmentRequest.MimeEnum.fromValue(mime))
                .userHint(userHint)
                .context(contextService.snapshot(userId)));
        aiCallLogService.record(userId, envelope.getMeta());
        return toDto(envelope.getData(), envelope.getMeta(), requestId);
    }

    private static byte[] readImage(MultipartFile file) {
        // 没传 file 字段和传了个空文件是同一种错
        if (file == null || file.isEmpty()) {
            throw new ValidationException(List.of(new FieldError("file", "请选择照片")));
        }
        if (file.getSize() > MAX_BYTES) {
            throw new ValidationException(List.of(new FieldError("file", OVER_SIZE_MESSAGE)));
        }
        try {
            return file.getBytes();
        } catch (IOException e) {
            throw new ValidationException(List.of(new FieldError("file", "照片读取失败，请重新上传")));
        }
    }

    private static String normalizeHint(String hint) {
        String text = hint == null ? "" : hint.strip();
        // 不拦的话上游按 422 拒收，对外变成 502
        if (text.codePointCount(0, text.length()) > MAX_HINT_CHARS) {
            throw new ValidationException(List.of(new FieldError("hint", "描述最长 200 字")));
        }
        return text.isEmpty() ? null : text;
    }

    /** 按文件头判断格式；认不出返回 null */
    static String sniffMime(byte[] bytes) {
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8 && (bytes[2] & 0xFF) == 0xFF) {
            return "image/jpeg";
        }
        if (bytes.length >= 8 && Arrays.equals(Arrays.copyOf(bytes, 8), PNG_SIGNATURE)) {
            return "image/png";
        }
        if (bytes.length >= 12 && ascii(bytes, 0, 4).equals("RIFF") && ascii(bytes, 8, 4).equals("WEBP")) {
            return "image/webp";
        }
        return null;
    }

    private static String ascii(byte[] bytes, int offset, int length) {
        return new String(bytes, offset, length, StandardCharsets.US_ASCII);
    }

    /** 存一份原图，方便以后拿真实照片复核识别效果。只是留档，存不下来不影响识别 */
    private void saveImage(String requestId, String mime, byte[] bytes) {
        if (imageDir == null) {
            return;
        }
        try {
            Files.createDirectories(imageDir);
            Files.write(imageDir.resolve(fileName(requestId, mime)), bytes);
        } catch (IOException e) {
            log.warn("器械照片保存失败：{}", e.getMessage());
        }
    }

    /** 文件名用请求 ID。客户端带来的 ID 不可信（可能带路径分隔符），只留字母、数字、下划线和连字符 */
    private static String fileName(String requestId, String mime) {
        String safe = requestId == null ? "" : requestId.replaceAll("[^A-Za-z0-9_-]", "_");
        if (safe.isEmpty()) {
            safe = UUID.randomUUID().toString().replace("-", "");
        }
        String extension = switch (mime) {
            case "image/png" -> ".png";
            case "image/webp" -> ".webp";
            default -> ".jpg";
        };
        return safe + extension;
    }

    /** snake_case → 小驼峰，结构按 app-api.md「器械识别」 */
    private EquipmentRecognitionDto toDto(EquipmentResult1 data, RunMeta1 meta, String requestId) {
        // 和训练抽取同一个目的：上游内容不合格按 502 报，不让 NPE 变成 500
        if (data.getIdentification() == null || data.getMatch() == null) {
            throw new AiServiceException("AI 服务返回的器械识别结果缺少 identification 或 match", null);
        }
        EquipmentIdentification1 identification = data.getIdentification();
        Guide1 guide = data.getGuide();
        Personalization1 personalization = data.getPersonalization();
        return new EquipmentRecognitionDto(
                requestId,
                new EquipmentIdentificationDto(
                        identification.getName(),
                        identification.getCategory(),
                        identification.getConfidence(),
                        orEmpty(identification.getVisibleParts()),
                        orEmpty(identification.getCandidates()).stream()
                                .filter(Objects::nonNull)
                                .map(c -> new EquipmentCandidateDto(c.getName(), c.getConfidence()))
                                .toList(),
                        identification.getDescription()),
                data.getEquipmentId(),
                data.getCanonicalName(),
                data.getSource() == null ? null : data.getSource().getValue(),
                toMatchDto(data.getMatch()),
                data.getCategory(),
                orEmpty(data.getTargetMuscles()),
                guide == null ? null : new EquipmentGuideDto(
                        orEmpty(guide.getSetup()),
                        orEmpty(guide.getSteps()),
                        guide.getBreathing(),
                        orEmpty(guide.getCommonErrors()).stream()
                                .filter(Objects::nonNull)
                                .map(e -> new EquipmentCommonErrorDto(
                                        e.getError(), e.getFix(), e.getShortTermRisk(), e.getLongTermRisk()))
                                .toList(),
                        orEmpty(guide.getAlternatives()).stream()
                                .filter(Objects::nonNull)
                                .map(a -> new EquipmentAlternativeDto(a.getName(), a.getReason()))
                                .toList(),
                        // app-api.md 的示例没列 variations，但小程序的类型里有、有值才展示：原样透传
                        guide.getVariations() == null ? Map.of() : guide.getVariations()),
                personalization == null ? null : new EquipmentPersonalizationDto(
                        personalization.getSuitable(),
                        orEmpty(personalization.getPersonalNotes()),
                        orEmpty(personalization.getModifications()),
                        orEmpty(personalization.getCautions())),
                orEmpty(data.getWarnings()),
                meta == null ? List.of() : orEmpty(meta.getSafetyFlags()),
                meta == null ? List.of() : orEmpty(meta.getAdvisories()));
    }

    private static MatchDto toMatchDto(MatchInfo1 m) {
        // 契约里器械匹配的候选没有 muscles / caution：留空，和训练抽取用同一个结构
        return new MatchDto(m.getId(), m.getName(),
                m.getStatus() == null ? null : m.getStatus().getValue(),
                m.getScore(),
                orEmpty(m.getCandidates()).stream()
                        .filter(Objects::nonNull)
                        .map(c -> new CandidateDto(c.getId(), c.getName(), orEmpty(c.getMuscles()), c.getCaution()))
                        .toList());
    }

    private static <T> List<T> orEmpty(List<T> list) {
        return list == null ? List.of() : list;
    }
}
