package com.aifitcoach.backend.error;

import com.aifitcoach.backend.config.RequestContext;
import com.aifitcoach.backend.dto.ApiResponse;
import com.aifitcoach.backend.service.EquipmentService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.ArrayList;
import java.util.List;

/**
 * 统一错误响应。和成功响应共用一个外壳 {code, message, data, requestId, details?}（见 ApiResponse 和 app-api.md）：
 * 失败时 data 固定是 null，details 只有 validation_error 带。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ApiResponse<Void>> handleApi(ApiException e) {
        return body(e.getStatus(), e.getCode(), e.getMessage(), e.getDetails());
    }

    /** 校验器注解（@NotBlank 等）抛出的错误，逐项转成 details */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleNotValid(MethodArgumentNotValidException e) {
        List<FieldError> details = new ArrayList<>();
        for (org.springframework.validation.FieldError fe : e.getBindingResult().getFieldErrors()) {
            details.add(new FieldError(fe.getField(), fe.getDefaultMessage()));
        }
        return handleApi(new ValidationException(details));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleNotReadable(HttpMessageNotReadableException e) {
        log.debug("请求体解析失败：{}", e.getMessage());
        return body(400, "validation_error", "请求体不是合法的 JSON 或字段类型不正确", null);
    }

    @ExceptionHandler({MethodArgumentTypeMismatchException.class, MissingServletRequestParameterException.class})
    public ResponseEntity<ApiResponse<Void>> handleParam(Exception e) {
        return body(400, "validation_error", "参数格式不正确", null);
    }

    /** 请求体不是 JSON（比如发成了表单）；multipart 接口（器械识别）收到别的类型时提示反过来 */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleMediaType(HttpMediaTypeNotSupportedException e) {
        boolean multipartEndpoint = e.getSupportedMediaTypes() != null
                && e.getSupportedMediaTypes().contains(MediaType.MULTIPART_FORM_DATA);
        return body(400, "validation_error", multipartEndpoint ? "请求需是 multipart/form-data" : "请求体需是 JSON", null);
    }

    /** multipart 请求里缺了必需的文件字段（器械识别没传 file） */
    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingPart(MissingServletRequestPartException e) {
        return handleApi(new ValidationException(List.of(new FieldError(e.getRequestPartName(), "请选择照片"))));
    }

    /**
     * multipart 请求解析不了。最常见的是文件超过 spring.servlet.multipart 的上限——那个上限比业务上的
     * 5 MB 略大，所以走到这里的一定是超限；按约定都算 400 validation_error
     */
    @ExceptionHandler(MultipartException.class)
    public ResponseEntity<ApiResponse<Void>> handleMultipart(MultipartException e) {
        log.debug("multipart 请求解析失败：{}", e.getMessage());
        String message = e instanceof MaxUploadSizeExceededException
                ? EquipmentService.OVER_SIZE_MESSAGE : "上传失败，请重试";
        return handleApi(new ValidationException(List.of(new FieldError("file", message))));
    }

    /** 路径不存在：默认会被当成 500，这里按约定返回 404 not_found */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleNoResource(NoResourceFoundException e) {
        return body(404, "not_found", "接口不存在", null);
    }

    /** 路径对但方法不对。错误码表里没有对应项，用 405 + method_not_allowed，不归到 500 */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleMethodNotSupported(HttpRequestMethodNotSupportedException e) {
        return body(405, "method_not_allowed", "该接口不支持 " + e.getMethod() + " 方法", null);
    }

    /**
     * 客户端的 Accept 不接受这个接口返回的类型（比如对着返回 JSON 的接口只带了 text/event-stream）。
     * 这种请求连 JSON 错误体都发不出去，所以只返回状态码 406；默认会被兜底成 500
     */
    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    public ResponseEntity<Void> handleNotAcceptable(HttpMediaTypeNotAcceptableException e) {
        return ResponseEntity.status(406).build();
    }

    @ExceptionHandler(AiServiceTimeoutException.class)
    public ResponseEntity<ApiResponse<Void>> handleAiTimeout(AiServiceTimeoutException e) {
        log.warn("AI 服务超时");
        return body(504, "ai_service_timeout", e.getMessage(), null);
    }

    @ExceptionHandler(AiServiceException.class)
    public ResponseEntity<ApiResponse<Void>> handleAiService(AiServiceException e) {
        // 上游的 code 和原文只进服务端日志（带 requestId，能和 AI 服务日志对上），不透给终端用户
        log.warn("AI 服务调用失败：upstreamCode={} message={}", e.getUpstreamCode(), e.getMessage());
        return body(502, "ai_service_error", "AI 服务出错了，请稍后重试", null);
    }

    /**
     * 入库时被数据库拒绝（内容超过列的长度或取值范围）。正常情况下校验已经把这些挡在前面了，走到这里说明
     * 漏了某条规则：按 400 返回并记下原因，方便把规则补上；对用户来说它也确实是自己提交的内容不合适，不是服务器故障
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiResponse<Void>> handleDataIntegrity(DataIntegrityViolationException e) {
        Throwable cause = e.getMostSpecificCause();
        String reason = cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
        log.warn("提交的内容被数据库拒绝，入库校验可能漏了规则：{}", reason.length() > 300 ? reason.substring(0, 300) : reason);
        return body(400, "validation_error", "提交的内容超出允许的范围，请检查后再试", null);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnexpected(Exception e) {
        log.error("未处理异常", e);
        return body(500, "internal_error", "服务器内部错误", null);
    }

    private ResponseEntity<ApiResponse<Void>> body(int status, String code, String message, List<FieldError> details) {
        String requestId = RequestContext.requestId() == null ? "" : RequestContext.requestId();
        // 错误体一律是 JSON，不跟着请求的 Accept 走内容协商：流式对话的前端只带 Accept: text/event-stream，
        // 协商不中时 404 / 400 会被抬成没有响应体的 500 / 400，客户端拿不到 code 和 message
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON)
                .body(ApiResponse.error(code, message, requestId, details));
    }
}
