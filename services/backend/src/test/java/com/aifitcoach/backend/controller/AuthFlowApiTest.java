package com.aifitcoach.backend.controller;

import com.aifitcoach.backend.config.AppProperties;
import com.aifitcoach.backend.service.TokenService;
import com.aifitcoach.backend.support.Envelopes;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.test.context.ActiveProfiles;

import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 登录、鉴权、刷新、登出，走真实 HTTP（随机端口），用 dev-login。
 * 同时验证统一响应外壳：成功和失败各是什么样，以及 /healthz、OpenAPI 文档这两个不带外壳的例外。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class AuthFlowApiTest {

    private static final String API = "/api/v1";

    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private ObjectMapper mapper;
    /** 只用来拿服务端实际生效的 JWT 密钥：测试里要自己签一张过期的 accessToken，不能把它写死 */
    @Autowired
    private Environment env;

    private record User(long id, String accessToken, String refreshToken) {
    }

    @BeforeEach
    void useJdkHttpClient() {
        // 和 TrainingFlowApiTest 同理：HttpURLConnection 带请求体遇到 401 会抛 HttpRetryException
        rest.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()));
    }

    // ---------- 登录 ----------

    @Test
    void loginReturnsTheEnvelopeWithAPairOfTokensAndTheUser() {
        String name = uniqueName();

        ResponseEntity<JsonNode> res = post("/auth/dev-login", Map.of("displayName", name), null);

        assertThat(res.getStatusCode().value()).isEqualTo(200);
        JsonNode body = res.getBody();
        assertThat(body.fieldNames()).toIterable().containsExactly("code", "message", "data", "requestId");
        assertThat(body.get("code").asText()).isEqualTo("ok");
        assertThat(body.get("message").asText()).isEqualTo("ok");
        assertThat(body.get("requestId").asText()).isEqualTo(res.getHeaders().getFirst("X-Request-Id")).isNotBlank();

        JsonNode data = body.get("data");
        assertThat(data.fieldNames()).toIterable().containsExactly("accessToken", "refreshToken", "expiresIn", "user");
        assertThat(data.at("/user/id").asLong()).isPositive();
        assertThat(data.at("/user/displayName").asText()).isEqualTo(name);
        assertThat(data.at("/user/nickname").isNull()).isTrue();
        // refreshToken 是不可猜测的随机串（32 字节的 base64url，不带填充），不是 JWT
        assertThat(data.get("refreshToken").asText()).matches("[A-Za-z0-9_-]{43}");

        // accessToken 是三段的 JWT：header.alg 是 HS256，payload 里是我们约定的几个 claim
        String accessToken = data.get("accessToken").asText();
        assertThat(accessToken.split("\\.")).hasSize(3);
        assertThat(jwtPart(accessToken, 0).get("alg").asText()).isEqualTo("HS256");
        JsonNode claims = jwtPart(accessToken, 1);
        assertThat(claims.get("sub").asText()).isEqualTo(data.at("/user/id").asText());
        assertThat(claims.get("iss").asText()).isEqualTo("ai-fit-coach");
        assertThat(claims.get("typ").asText()).isEqualTo("access");
        assertThat(claims.get("jti").asText()).isNotBlank();
        assertThat(claims.get("exp").asLong() - claims.get("iat").asLong()).isEqualTo(1800L);
        // expiresIn 就是 accessToken 的有效期（秒）
        assertThat(data.get("expiresIn").asLong()).isEqualTo(1800L);

        // 再登录一次：还是同一个账号，但发的是新的一对，之前那对不受影响（多台设备可以同时登录）
        JsonNode again = Envelopes.data(post("/auth/dev-login", Map.of("displayName", name), null));
        assertThat(again.at("/user/id").asLong()).isEqualTo(data.at("/user/id").asLong());
        assertThat(again.get("accessToken").asText()).isNotEqualTo(accessToken);
        assertThat(again.get("refreshToken").asText())
                .isNotEqualTo(data.get("refreshToken").asText()).isNotBlank();
        assertThat(post("/auth/refresh", Map.of("refreshToken", data.get("refreshToken").asText()), null)
                .getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void accessTokenGrantsAccessToProtectedEndpoints() {
        User user = devLogin();

        ResponseEntity<JsonNode> me = get("/me", user.accessToken());

        assertThat(me.getStatusCode().value()).isEqualTo(200);
        JsonNode data = Envelopes.data(me);
        assertThat(data.get("id").asLong()).isEqualTo(user.id());
        assertThat(data.get("displayName").isTextual()).isTrue();
        assertThat(me.getBody().get("requestId").asText()).isEqualTo(me.getHeaders().getFirst("X-Request-Id"));
    }

    @Test
    void missingTamperedExpiredOrWrongKindOfAccessTokenIs401Unauthorized() {
        User user = devLogin();

        assertError(get("/me", null), 401, "unauthorized");
        assertError(get("/me", "not-a-jwt"), 401, "unauthorized");
        // 签名被改过
        assertError(get("/me", tamperedSignature(user.accessToken())), 401, "unauthorized");
        // 已过期：用服务端同一把密钥、负的有效期签一张
        assertError(get("/me", expiredAccessToken(user.id())), 401, "unauthorized");
        // refreshToken 不是 JWT，不能当 accessToken 用
        assertError(get("/me", user.refreshToken()), 401, "unauthorized");
    }

    // ---------- 刷新 ----------

    @Test
    void refreshRotatesThePairAndTheOldRefreshTokenCannotBeUsedAgain() {
        User user = devLogin();

        ResponseEntity<JsonNode> res = post("/auth/refresh", Map.of("refreshToken", user.refreshToken()), null);

        assertThat(res.getStatusCode().value()).isEqualTo(200);
        JsonNode data = Envelopes.data(res);
        assertThat(data.fieldNames()).toIterable().containsExactly("accessToken", "refreshToken", "expiresIn", "user");
        assertThat(data.get("expiresIn").asLong()).isEqualTo(1800L);
        assertThat(data.at("/user/id").asLong()).isEqualTo(user.id());
        // 是新的一对，和登录时发的都不同
        assertThat(data.get("refreshToken").asText()).isNotBlank().isNotEqualTo(user.refreshToken());
        assertThat(data.get("accessToken").asText()).isNotBlank().isNotEqualTo(user.accessToken());
        assertThat(data.get("accessToken").asText().split("\\.")).hasSize(3);
        // 新 accessToken 直接能用
        assertThat(get("/me", data.get("accessToken").asText()).getStatusCode().value()).isEqualTo(200);

        // 旧的 refreshToken 已经作废：再用是 401 invalid_refresh_token（不是 unauthorized）
        assertError(post("/auth/refresh", Map.of("refreshToken", user.refreshToken()), null), 401, "invalid_refresh_token");
        // 从来没见过的 refreshToken 也一样
        assertError(post("/auth/refresh", Map.of("refreshToken", "no-such-refresh-token"), null), 401, "invalid_refresh_token");
    }

    // ---------- 登出 ----------

    @Test
    void logoutIs204AndOnlyInvalidatesTheRefreshToken() {
        User user = devLogin();

        ResponseEntity<JsonNode> res = post("/auth/logout", Map.of("refreshToken", user.refreshToken()), null);

        assertThat(res.getStatusCode().value()).isEqualTo(204);
        assertThat(res.getBody()).as("204 没有响应体，更不会套外壳").isNull();

        // refreshToken 作废了
        assertError(post("/auth/refresh", Map.of("refreshToken", user.refreshToken()), null), 401, "invalid_refresh_token");
        // accessToken 是 JWT、后端不存：过期之前（最长 30 分钟）仍然可用，这是有意的取舍
        assertThat(get("/me", user.accessToken()).getStatusCode().value()).isEqualTo(200);
        // 再登出一次、登出一个不存在的：都是 204，登出对调用方总是成功的
        assertThat(post("/auth/logout", Map.of("refreshToken", user.refreshToken()), null).getStatusCode().value()).isEqualTo(204);
        assertThat(post("/auth/logout", Map.of("refreshToken", "no-such-refresh-token"), null).getStatusCode().value()).isEqualTo(204);
    }

    // ---------- 参数校验 ----------

    @Test
    void refreshAndLogoutRequireARefreshTokenInTheBody() {
        // 不带请求体：400 validation_error。这时没有 details——请求体都没解析出来，谈不上哪个字段不对
        assertError(send(HttpMethod.POST, "/auth/refresh", null, null), 400, "validation_error");
        assertError(send(HttpMethod.POST, "/auth/logout", null, null), 400, "validation_error");
        // 带了但 refreshToken 缺失或是空白：400 validation_error，details 指到这个字段
        for (String path : List.of("/auth/refresh", "/auth/logout")) {
            assertError(post(path, Map.of(), null), 400, "validation_error");
            assertThat(fieldErrors(post(path, Map.of(), null).getBody()))
                    .containsEntry("refreshToken", "refreshToken 不能为空");
            assertError(post(path, Map.of("refreshToken", "  "), null), 400, "validation_error");
            assertThat(fieldErrors(post(path, Map.of("refreshToken", "  "), null).getBody()))
                    .containsEntry("refreshToken", "refreshToken 不能为空");
        }
    }

    // ---------- 不带外壳的例外 ----------

    @Test
    void healthzAndTheOpenApiDocAreNotEnveloped() {
        ResponseEntity<JsonNode> health = rest.getForEntity("/healthz", JsonNode.class);

        assertThat(health.getStatusCode().value()).isEqualTo(200);
        assertThat(health.getBody().fieldNames()).toIterable().containsExactly("status");
        assertThat(health.getBody().get("status").asText()).isEqualTo("ok");

        JsonNode doc = rest.getForEntity("/v3/api-docs", JsonNode.class).getBody();
        assertThat(doc.get("paths").get("/api/v1/auth/refresh").isObject()).as("文档里有刷新接口").isTrue();

        // /api/ 下的接口：2xx 响应的 schema 是外壳，data 指向原来的 DTO
        JsonNode meSchema = okSchema(doc, "get", "/api/v1/me");
        assertThat(meSchema.at("/properties/code/type").asText()).isEqualTo("string");
        assertThat(meSchema.at("/properties/message/type").asText()).isEqualTo("string");
        assertThat(meSchema.at("/properties/requestId/type").asText()).isEqualTo("string");
        assertThat(meSchema.at("/properties/data/$ref").asText()).isEqualTo("#/components/schemas/MeDto");
        // OpenAPI 里 required 是无序的，不卡顺序
        assertThat(meSchema.get("required")).extracting(JsonNode::asText)
                .containsExactlyInAnyOrder("code", "message", "data", "requestId");
        JsonNode loginSchema = okSchema(doc, "post", "/api/v1/auth/dev-login");
        assertThat(loginSchema.at("/properties/data/$ref").asText()).isEqualTo("#/components/schemas/LoginResponse");
        assertThat(doc.at("/components/schemas/LoginResponse/properties/accessToken/type").asText()).isEqualTo("string");
        assertThat(doc.at("/components/schemas/LoginResponse/properties/refreshToken/type").asText()).isEqualTo("string");
        assertThat(doc.at("/components/schemas/LoginResponse/properties/expiresIn/type").asText()).isEqualTo("integer");
        assertThat(doc.at("/components/schemas/LoginResponse/properties/user/$ref").asText())
                .isEqualTo("#/components/schemas/UserBriefDto");

        // /healthz 不是外壳
        JsonNode healthSchema = okSchema(doc, "get", "/healthz");
        assertThat(healthSchema.get("type").asText()).isEqualTo("object");
        assertThat(healthSchema.get("code")).isNull();
        assertThat(healthSchema.get("required")).isNull();

        // 没有内容可返回的接口在文档里是 204、没有响应体。springdoc 对没有返回值的方法默认写成 200，和契约不符，
        // 所以这三个接口上显式标了 @ApiResponse(204)
        for (String path : List.of("/paths/~1api~1v1~1auth~1logout/post/responses",
                "/paths/~1api~1v1~1training~1sessions~1{id}/delete/responses",
                "/paths/~1api~1v1~1coach~1conversations~1{id}/delete/responses")) {
            JsonNode responses = doc.at(path);
            assertThat(responses.has("204")).as("%s 标了 204", path).isTrue();
            assertThat(responses.has("200")).as("%s 没有多余的 200", path).isFalse();
        }
    }

    // ---------- 工具 ----------

    private User devLogin() {
        JsonNode data = Envelopes.data(post("/auth/dev-login", Map.of("displayName", uniqueName()), null));
        assertThat(data.get("accessToken").asText()).isNotBlank();
        return new User(data.get("user").get("id").asLong(),
                data.get("accessToken").asText(), data.get("refreshToken").asText());
    }

    private static String uniqueName() {
        return "登录测试-" + UUID.randomUUID().toString().substring(0, 8);
    }

    /** JWT 的第 part 段（0 是 header，1 是 payload）解码成 JSON */
    private JsonNode jwtPart(String jwt, int part) {
        byte[] decoded = Base64.getUrlDecoder().decode(jwt.split("\\.")[part]);
        try {
            return mapper.readTree(new String(decoded, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 签名段里换掉中间的一个字符：载荷没变，但签名对不上了 */
    private static String tamperedSignature(String jwt) {
        String[] parts = jwt.split("\\.");
        char original = parts[2].charAt(10);
        parts[2] = parts[2].substring(0, 10) + (original == 'A' ? 'B' : 'A') + parts[2].substring(11);
        return String.join(".", parts);
    }

    /** 用服务端同一把密钥、负的有效期签一张已经过期的 accessToken */
    private String expiredAccessToken(long userId) {
        AppProperties props = new AppProperties();
        props.getAuth().setJwtSecret(env.getProperty("app.auth.jwt-secret"));
        props.getAuth().setAccessTokenTtlSeconds(-60);
        return new TokenService(props).issue(userId).token();
    }

    /** OpenAPI 文档里某个接口 200 响应的 schema，不管 content 下标的是哪个媒体类型 */
    private static JsonNode okSchema(JsonNode doc, String method, String path) {
        JsonNode content = doc.at("/paths/" + path.replace("/", "~1") + "/" + method + "/responses/200/content");
        Iterator<JsonNode> mediaTypes = content.elements();
        assertThat(mediaTypes.hasNext()).as("文档里 %s 的 200 响应", path).isTrue();
        return mediaTypes.next().get("schema");
    }

    private static Map<String, String> fieldErrors(JsonNode errorBody) {
        Map<String, String> errors = new LinkedHashMap<>();
        assertThat(errorBody.get("details").isArray()).as("validation_error 应带 details").isTrue();
        errorBody.get("details").forEach(detail -> errors.put(detail.get("field").asText(), detail.get("message").asText()));
        return errors;
    }

    /**
     * 失败的外壳：HTTP ≥ 400，code 是错误码表里的，data 是 null，带 requestId。
     * details 只有 validation_error 可能带（参数校验失败时逐项说明；请求体解析不出来时不带），其余错误码一定没有
     */
    private static void assertError(ResponseEntity<JsonNode> res, int status, String code) {
        assertThat(res.getStatusCode().value()).as("HTTP 状态，响应体 %s", res.getBody()).isEqualTo(status);
        JsonNode body = res.getBody();
        assertThat(body.get("code").asText()).isEqualTo(code);
        assertThat(body.get("message").asText()).isNotBlank();
        assertThat(body.get("data").isNull()).as("失败时 data 为 null，响应体 %s", body).isTrue();
        assertThat(body.get("requestId").asText()).isEqualTo(res.getHeaders().getFirst("X-Request-Id")).isNotBlank();
        if (!"validation_error".equals(code)) {
            assertThat(body.has("details")).as("只有 validation_error 带 details，响应体 %s", body).isFalse();
        }
    }

    private ResponseEntity<JsonNode> get(String path, String token) {
        return send(HttpMethod.GET, path, null, token);
    }

    private ResponseEntity<JsonNode> post(String path, Object body, String token) {
        return send(HttpMethod.POST, path, body, token);
    }

    private ResponseEntity<JsonNode> send(HttpMethod method, String path, Object body, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        if (body != null) {
            headers.setContentType(MediaType.APPLICATION_JSON);
        }
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return rest.exchange(API + path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }
}
