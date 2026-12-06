package com.aifitcoach.backend.client;

import com.aifitcoach.backend.config.AppProperties;
import com.aifitcoach.backend.config.Json;
import com.aifitcoach.backend.error.WxLoginFailedException;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * 微信 jscode2session 的薄封装。
 * session_key 属于敏感信息：不写进任何字段、不打日志，拿到 openid 就丢弃。
 */
@Component
public class WxApiClient {

    private static final Logger log = LoggerFactory.getLogger(WxApiClient.class);

    private static final String WX_LOGIN_FAILED_MESSAGE = "微信登录失败，请重新登录";

    private final RestClient restClient;
    private final AppProperties props;

    /** 只保留需要的字段（session_key 被 ignoreUnknown 丢掉）；微信响应里没有 errcode 表示成功 */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record WxSession(String openid, String unionid, Integer errcode, String errmsg) {
    }

    public WxApiClient(AppProperties props) {
        this.props = props;
        // 微信接口偶发不响应，不能让登录请求无限挂着
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5_000);
        factory.setReadTimeout(10_000);
        this.restClient = RestClient.builder()
                .baseUrl(props.getWx().getApiBaseUrl())
                .requestFactory(factory)
                .build();
    }

    public String openidForCode(String code) {
        WxSession session;
        try {
            String body = restClient.get()
                    .uri(uri -> uri.path("/sns/jscode2session")
                            .queryParam("appid", props.getWx().getAppId())
                            .queryParam("secret", props.getWx().getAppSecret())
                            .queryParam("js_code", code)
                            .queryParam("grant_type", "authorization_code")
                            .build())
                    .retrieve()
                    .body(String.class);
            // 微信这个接口返回的 Content-Type 是 text/plain（内容其实是 JSON），按 JSON 类型直接映射会报
            // 「找不到合适的 HttpMessageConverter」，所以先取字符串再自己解析（2026-12-05 真实联调时发现）
            session = body == null || body.isBlank() ? null : Json.mapper().readValue(body, WxSession.class);
        } catch (RestClientException e) {
            // Spring 的异常文案只带路径、不带查询串，secret 不会进日志
            log.warn("微信接口调用失败：{}", e.getMessage());
            throw new WxLoginFailedException(WX_LOGIN_FAILED_MESSAGE);
        } catch (JsonProcessingException e) {
            // 解析失败的异常文案里会带响应内容的片段（其中有 session_key），所以只记异常类型
            log.warn("微信接口返回的内容不是合法的 JSON：{}", e.getClass().getSimpleName());
            throw new WxLoginFailedException(WX_LOGIN_FAILED_MESSAGE);
        }
        if (session == null || (session.errcode() != null && session.errcode() != 0) || session.openid() == null) {
            // 微信的 errmsg（invalid code 之类）只进日志；给用户看的固定是中文提示
            log.warn("微信登录失败：errcode={} errmsg={}", session == null ? null : session.errcode(),
                    session == null ? null : session.errmsg());
            throw new WxLoginFailedException(WX_LOGIN_FAILED_MESSAGE);
        }
        return session.openid();
    }
}
