package com.aifitcoach.backend;

import com.fasterxml.jackson.databind.JsonNode;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import javax.sql.DataSource;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;

/** 上下文能启动：H2 + Flyway 建表成功，公开接口不需要登录，文档接口可用，配置错了启动失败 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class ApplicationStartupTest {

    private static final List<String> TABLES = List.of("app_user", "user_profile", "injury_record", "body_metric",
            "training_session", "training_exercise", "training_set", "ai_call_log", "conversation", "message");

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private Flyway flyway;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private DataSource dataSource;

    @Test
    void startupFailsWhenRefreshTokenStoreIsNeitherMemoryNorRedis() {
        // 配错了要在启动时就失败，而不是等到第一次登录、刷新时才 500
        assertThatThrownBy(() -> startBackendWith("--app.auth.refresh-token-store=memcached"))
                .rootCause()
                .hasMessageContaining("app.auth.refresh-token-store")
                .hasMessageContaining("APP_REFRESH_TOKEN_STORE")
                .hasMessageContaining("memory 或 redis");
    }

    @Test
    void startupFailsWhenJwtSecretIsTooShort() {
        // HS256 要求密钥至少 32 个字节。部署时 JWT_SECRET 没设，application-mysql.yml 里就是空串，同样走这里
        assertThatThrownBy(() -> startBackendWith("--app.auth.jwt-secret=too-short"))
                .rootCause()
                .hasMessageContaining("app.auth.jwt-secret")
                .hasMessageContaining("JWT_SECRET")
                .hasMessageContaining("infra/.env");
    }

    /**
     * 带着指定的配置把整个应用再启动一次。配置用命令行参数传：它的优先级比配置文件高，
     * 占位符写法的 app.auth.* 会被它覆盖掉。用 test 环境，免得碰到 data/backend 下的开发库。
     * 真启动成功了反而算失败。
     */
    private static void startBackendWith(String... overrides) {
        String[] args = Stream.concat(Stream.of("--spring.profiles.active=test", "--server.port=0"),
                Arrays.stream(overrides)).toArray(String[]::new);
        try (ConfigurableApplicationContext ignored = new SpringApplicationBuilder(BackendApplication.class).run(args)) {
            fail("带着配置 " + Arrays.toString(overrides) + " 不应该启动成功");
        }
    }

    @Test
    void startsOnInMemoryH2WithFlywayMigrationApplied() throws SQLException {
        // 测试绝不能连到 data/backend 下的本地开发库
        assertThat(dataSource.getConnection().getMetaData().getURL()).startsWith("jdbc:h2:mem:");

        List<MigrationInfo> applied = Arrays.asList(flyway.info().applied());
        // V1、V2 建表；V3 给字段补注释、V4 给表补注释（公共脚本 + H2 那一份）；V5 更新候选相关三列的注释
        assertThat(applied).extracting(m -> m.getVersion().getVersion()).containsExactly("1", "2", "3", "4", "5");
        // 历史表里还有一行 Flyway 自己写的「建历史表」记录（version 为空），不算迁移
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from flyway_schema_history where version is not null and success = true",
                Integer.class)).isEqualTo(5);
        for (String table : TABLES) {
            assertThat(jdbcTemplate.queryForObject("select count(*) from " + table, Integer.class)).isNotNull();
        }
    }

    @Test
    void everyTableAndColumnHasAComment() {
        // 表和字段的注释存在数据库里，Navicat 这类工具靠它说明每个字段是干什么的（已有的由 V3、V4 补齐）。
        // 以后加了表或字段忘了写 COMMENT，这里会报出来。直接查库，不按写死的表名清单查，新表也跑不掉
        List<String> tables = jdbcTemplate.queryForList(
                "select table_name from information_schema.tables where table_schema = 'public'"
                        + " and table_name <> 'flyway_schema_history'",
                String.class);
        // 现有的表都要在查出来的结果里，防止查询条件写错后下面什么都没检查
        assertThat(tables).containsAll(TABLES);
        for (String table : tables) {
            String tableComment = jdbcTemplate.queryForObject(
                    "select remarks from information_schema.tables where table_schema = 'public' and table_name = ?",
                    String.class, table);
            assertThat(tableComment).as("表 %s 的注释", table).isNotBlank();
            List<String> uncommented = jdbcTemplate.queryForList(
                    "select column_name from information_schema.columns where table_schema = 'public' and table_name = ?"
                            + " and (remarks is null or remarks = '')",
                    String.class, table);
            assertThat(uncommented).as("表 %s 里没有注释的字段", table).isEmpty();
        }
    }

    @Test
    void candidateColumnsDescribeWhatIsStoredSinceCandidatesCarryMusclesAndCaution() {
        // V5 用 MODIFY COLUMN 重写了这三列的注释。上面那条只查「有没有注释」，这里查内容：
        // 确认新注释真的盖掉了 V3 的旧说法（只在 H2 上验证，MySQL 上的同一份脚本没法在测试里跑）
        Map<String, String> expected = Map.of(
                "candidates", "选中这个候选之后该入库的值",
                "muscles", "有歧义但没选",
                "caution", "选了谁就用谁的");
        for (Map.Entry<String, String> column : expected.entrySet()) {
            assertThat(remarksOf(column.getKey())).as("training_exercise.%s 的注释", column.getKey())
                    .contains(column.getValue());
        }
        // V3 的旧说法要被盖掉
        assertThat(remarksOf("muscles")).doesNotContain("选了候选也是空");
        assertThat(remarksOf("candidates")).doesNotContain("{\"id\":\"cable_crossover\",\"name\":\"绳索夹胸\"}");
    }

    private String remarksOf(String column) {
        return jdbcTemplate.queryForObject(
                "select remarks from information_schema.columns where table_schema = 'public'"
                        + " and table_name = 'training_exercise' and column_name = ?",
                String.class, column);
    }

    @Test
    void healthzIsPublicAndEveryResponseCarriesRequestId() {
        ResponseEntity<JsonNode> res = rest.getForEntity("/healthz", JsonNode.class);

        assertThat(res.getStatusCode().value()).isEqualTo(200);
        assertThat(res.getBody().get("status").asText()).isEqualTo("ok");
        assertThat(res.getHeaders().getFirst("X-Request-Id")).isNotBlank();
    }

    @Test
    void echoesRequestIdSentByClient() {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Request-Id", "client-supplied-id-1");

        ResponseEntity<JsonNode> res = rest.exchange("/healthz", HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);

        assertThat(res.getHeaders().getFirst("X-Request-Id")).isEqualTo("client-supplied-id-1");
    }

    @Test
    void corsPreflightAllowsHeadersSentByH5StreamingRequest() throws Exception {
        // H5 的流式对话请求带 Cache-Control: no-cache 和 Accept: text/event-stream；
        // 放行列表里少了任何一个，预检都会失败，页面上看到的就是「网络异常」
        // 用 JDK HttpClient 发：TestRestTemplate 底层的 HttpURLConnection 不允许设置 Access-Control-Request-* 请求头
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/coach/conversations/1/messages"))
                .header("Origin", "http://127.0.0.1:5173")
                .header("Access-Control-Request-Method", "POST")
                .header("Access-Control-Request-Headers", "authorization,content-type,x-request-id,cache-control,accept")
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .build();
        HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        HttpResponse<String> res = client.send(request, HttpResponse.BodyHandlers.ofString());

        assertThat(res.statusCode()).isEqualTo(200);
        assertThat(res.headers().firstValue("Access-Control-Allow-Origin")).contains("http://127.0.0.1:5173");
        assertThat(res.headers().firstValue("Access-Control-Allow-Headers").orElse("").toLowerCase())
                .contains("cache-control", "x-request-id", "authorization");
    }

    @Test
    void unknownRouteIs404WithApiErrorShape() {
        ResponseEntity<JsonNode> res = rest.getForEntity("/no-such-route", JsonNode.class);

        assertThat(res.getStatusCode().value()).isEqualTo(404);
        assertThat(res.getBody().get("code").asText()).isEqualTo("not_found");
        assertThat(res.getBody().get("data").isNull()).as("失败时 data 为 null").isTrue();
        assertThat(res.getBody().get("requestId").asText()).isEqualTo(res.getHeaders().getFirst("X-Request-Id"));
    }

    @Test
    void openApiDocListsAppRoutesAndNoGeneratedAiClientRoutes() {
        // openapi-generator 生成的接口类也在类路径上，不能被 springdoc 当成对外的接口
        JsonNode doc = rest.getForEntity("/v3/api-docs", JsonNode.class).getBody();

        Set<String> paths = doc.get("paths").properties().stream().map(e -> e.getKey()).collect(Collectors.toSet());
        assertThat(paths).contains("/healthz", "/api/v1/me", "/api/v1/auth/dev-login", "/api/v1/auth/refresh",
                "/api/v1/training/extract",
                "/api/v1/training/sessions", "/api/v1/training/sessions/{id}",
                "/api/v1/coach/conversations", "/api/v1/coach/conversations/{id}", "/api/v1/coach/conversations/{id}/messages",
                "/api/v1/equipment/recognize");
        assertThat(paths).noneMatch(path -> path.startsWith("/internal/"));
    }
}
