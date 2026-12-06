package com.aifitcoach.backend.controller;

import com.aifitcoach.backend.client.AiServiceClient;
import com.aifitcoach.backend.client.model.EnvelopeEquipmentResult;
import com.aifitcoach.backend.client.model.EquipmentRequest;
import com.aifitcoach.backend.client.model.EquipmentResult1;
import com.aifitcoach.backend.client.model.RunMeta1;
import com.aifitcoach.backend.error.AiServiceException;
import com.aifitcoach.backend.error.AiServiceTimeoutException;
import com.aifitcoach.backend.support.Envelopes;
import com.aifitcoach.backend.support.Fixtures;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.util.FileSystemUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 器械识别接口：multipart 上传（MockMvc）+ 打桩的 AI 客户端，验证字段映射和各种 400，不触达真实 AI 服务。
 * 另有一条走真实 HTTP 的用例，验证超过容器 multipart 上限的文件也是 400 而不是 500（MockMvc 不经过容器，测不到）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class EquipmentApiTest {

    private static final String PATH = "/api/v1/equipment/recognize";
    /** app-api.md：照片不超过 5 MB。测试里按约定写死，不去读实现里的常量 */
    private static final int FIVE_MB = 5 * 1024 * 1024;

    private record User(long id, String accessToken) {
    }

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private ObjectMapper mapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    /** 测试环境配成了 target/test-equipment，不碰 data/backend */
    @Value("${app.storage.equipment-dir}")
    private Path imageDir;
    /** AI 客户端打桩 */
    @MockBean
    private AiServiceClient aiServiceClient;

    @BeforeEach
    void resetImageDirAndUseJdkHttpClient() throws IOException {
        // 上一次跑剩下的照片会让「没有保存」这类断言失真
        FileSystemUtils.deleteRecursively(imageDir);
        rest.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()));
    }

    // ---------- 字段映射 ----------

    @Test
    void uploadsBase64ToTheAiServiceAndMapsTheResultToCamelCaseFields() throws Exception {
        User user = devLogin();
        String token = user.accessToken();
        stubAi(mapper.readValue(Fixtures.read(Fixtures.AI_EQUIPMENT_RECOGNITION), EnvelopeEquipmentResult.class));
        int logsBefore = aiCallLogs(user.id());
        byte[] photo = jpeg(64);

        MvcResult result = mockMvc.perform(multipart(PATH)
                        .file(new MockMultipartFile("file", "lat-pulldown.jpg", "image/jpeg", photo))
                        .param("hint", "健身房里的")
                        .header("Authorization", "Bearer " + token)
                        .header("X-Request-Id", "rid-eq-1"))
                .andExpect(status().isOk())
                .andReturn();

        // 成功响应是统一外壳，识别结果在 data 里（外壳本身由 Envelopes.data 检查）
        JsonNode body = Envelopes.data(mapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8)));
        assertThat(result.getResponse().getContentType()).startsWith(MediaType.APPLICATION_JSON_VALUE);
        assertThat(body.get("requestId").asText()).isEqualTo("rid-eq-1");
        assertThat(body.at("/identification/name").asText()).isEqualTo("坐姿划船机");
        assertThat(body.at("/identification/category").asText()).isEqualTo("固定器械");
        assertThat(body.at("/identification/confidence").decimalValue()).isEqualByComparingTo("0.92");
        assertThat(body.at("/identification/visibleParts")).extracting(JsonNode::asText)
                .containsExactly("座垫", "胸垫", "把手", "配重片");
        assertThat(body.at("/identification/candidates/0/name").asText()).isEqualTo("高位下拉机");
        assertThat(body.at("/identification/candidates/0/confidence").decimalValue()).isEqualByComparingTo("0.05");
        assertThat(body.at("/identification/description").asText()).isEqualTo("带胸垫的坐姿推拉器械，前面是配重片");
        assertThat(body.get("equipmentId").asText()).isEqualTo("machine_row_station");
        assertThat(body.get("canonicalName").asText()).isEqualTo("坐姿划船机");
        assertThat(body.get("source").asText()).isEqualTo("knowledge_base");
        assertThat(body.at("/match/id").asText()).isEqualTo("machine_row_station");
        assertThat(body.at("/match/name").asText()).isEqualTo("坐姿划船机");
        assertThat(body.at("/match/status").asText()).isEqualTo("exact");
        assertThat(body.at("/match/score").decimalValue()).isEqualByComparingTo("1.0");
        assertThat(body.at("/match/candidates")).isEmpty();
        assertThat(body.get("category").asText()).isEqualTo("固定器械");
        assertThat(body.get("targetMuscles")).extracting(JsonNode::asText).containsExactly("背", "肱二头肌");
        assertThat(body.at("/guide/setup")).hasSize(3);
        assertThat(body.at("/guide/steps/0").asText()).isEqualTo("胸部贴住胸垫，双脚踩实，双手正握或对握把手");
        assertThat(body.at("/guide/breathing").asText()).isEqualTo("后拉时呼气，还原时吸气");
        assertThat(body.at("/guide/commonErrors")).hasSize(2);
        assertThat(body.at("/guide/commonErrors/0/error").asText()).isEqualTo("身体后仰、离开胸垫借力");
        assertThat(body.at("/guide/commonErrors/0/fix").asText()).isEqualTo("胸口始终贴垫，只动手臂和肩胛");
        assertThat(body.at("/guide/commonErrors/0/shortTermRisk").asText()).isEqualTo("腰部容易代偿");
        assertThat(body.at("/guide/commonErrors/0/longTermRisk").asText()).isEqualTo("训练效果打折");
        assertThat(body.at("/guide/alternatives/0/name").asText()).isEqualTo("坐姿绳索划船机");
        assertThat(body.at("/guide/alternatives/0/reason").asText()).isEqualTo("可以更换把手，行程更自由");
        // variations 是 app-api.md 的示例里没有、但小程序有值就展示的字段：原样透传
        assertThat(body.at("/guide/variations/easier").asText()).isEqualTo("减轻重量、缩短行程");
        assertThat(body.at("/guide/variations/harder").asText()).isEqualTo("增加重量，或做单臂划船");
        assertThat(body.at("/personalization/suitable").asBoolean()).isTrue();
        assertThat(body.at("/personalization/personalNotes/0").asText()).isEqualTo("你有右肩肩峰撞击史");
        assertThat(body.at("/personalization/modifications")).extracting(JsonNode::asText).containsExactly("不要把把手拉得过深");
        assertThat(body.at("/personalization/cautions/0").asText()).isEqualTo("肩前侧出现锐痛时立即停止");
        assertThat(body.get("warnings")).isEmpty();
        assertThat(body.get("safetyFlags")).isEmpty();
        assertThat(body.get("advisories")).isEmpty();
        // snake_case 的上游字段没有漏出来
        assertThat(body.get("equipment_id")).isNull();
        assertThat(body.get("identification").get("visible_parts")).isNull();

        // 发给 AI 服务的请求：base64 原图、按内容判断的 mime、用户描述、档案快照
        ArgumentCaptor<EquipmentRequest> toAi = ArgumentCaptor.forClass(EquipmentRequest.class);
        verify(aiServiceClient).equipmentRecognition(toAi.capture());
        assertThat(toAi.getValue().getImageBase64()).isEqualTo(Base64.getEncoder().encodeToString(photo));
        assertThat(toAi.getValue().getMime()).isEqualTo(EquipmentRequest.MimeEnum.JPEG);
        assertThat(toAi.getValue().getUserHint()).isEqualTo("健身房里的");
        assertThat(toAi.getValue().getContext()).isNotNull();
        // 识别、个性化两步各记一条 ai_call_log
        assertThat(aiCallLogs(user.id())).isEqualTo(logsBefore + 2);
        assertThat(jdbcTemplate.queryForList(
                "select step from ai_call_log where request_id = ? and user_id = ? order by id",
                "fixture-equipment-request-id", user.id())).extracting(row -> row.get("step"))
                .containsExactly("identify", "personalize");
        // 原图留档：文件名是请求 ID
        assertThat(imageDir.resolve("rid-eq-1.jpg")).exists().hasBinaryContent(photo);
    }

    @Test
    void mimeComesFromTheFileContentNotFromTheDeclaredTypeOrExtension() throws Exception {
        String token = devLogin().accessToken();
        stubAi(mapper.readValue(Fixtures.read(Fixtures.AI_EQUIPMENT_RECOGNITION), EnvelopeEquipmentResult.class));
        byte[] png = png(40);
        byte[] webp = webp(40);

        // 浏览器报的类型和扩展名都不对，内容是 PNG
        mockMvc.perform(multipart(PATH)
                        .file(new MockMultipartFile("file", "photo.txt", "text/plain", png))
                        .header("Authorization", "Bearer " + token)
                        .header("X-Request-Id", "rid-eq-png"))
                .andExpect(status().isOk());
        mockMvc.perform(multipart(PATH)
                        .file(new MockMultipartFile("file", "photo.jpg", "image/jpeg", webp))
                        .header("Authorization", "Bearer " + token)
                        .header("X-Request-Id", "rid-eq-webp"))
                .andExpect(status().isOk());

        ArgumentCaptor<EquipmentRequest> toAi = ArgumentCaptor.forClass(EquipmentRequest.class);
        verify(aiServiceClient, org.mockito.Mockito.times(2)).equipmentRecognition(toAi.capture());
        assertThat(toAi.getAllValues()).extracting(EquipmentRequest::getMime)
                .containsExactly(EquipmentRequest.MimeEnum.PNG, EquipmentRequest.MimeEnum.WEBP);
        assertThat(toAi.getAllValues().get(0).getImageBase64()).isEqualTo(Base64.getEncoder().encodeToString(png));
        assertThat(imageDir.resolve("rid-eq-png.png")).exists();
        assertThat(imageDir.resolve("rid-eq-webp.webp")).exists();
    }

    @Test
    void requestIdCannotCarryTheSavedImageOutOfTheImageDirectory() throws Exception {
        String token = devLogin().accessToken();
        stubAi(mapper.readValue(Fixtures.read(Fixtures.AI_EQUIPMENT_RECOGNITION), EnvelopeEquipmentResult.class));
        byte[] photo = jpeg(16);

        mockMvc.perform(multipart(PATH)
                        .file(new MockMultipartFile("file", "a.jpg", "image/jpeg", photo))
                        .header("Authorization", "Bearer " + token)
                        .header("X-Request-Id", "../../evil"))
                .andExpect(status().isOk());

        // 文件名只留字母、数字、下划线和连字符：照片落在留档目录里，上一级目录没有多出文件
        assertThat(imageDir.resolve("______evil.jpg")).exists();
        assertThat(imageDir.getParent().resolve("evil.jpg")).doesNotExist();
        assertThat(Files.list(imageDir).map(path -> path.getFileName().toString()).toList())
                .containsExactly("______evil.jpg");
    }

    // ---------- 400 ----------

    @Test
    void nonImageIsRejectedWith400BeforeReachingTheAiService() throws Exception {
        String token = devLogin().accessToken();
        byte[] text = "这不是图片，只是一个改了扩展名的文本文件".getBytes(StandardCharsets.UTF_8);

        JsonNode body = performExpecting400(multipart(PATH)
                .file(new MockMultipartFile("file", "fake.png", "image/png", text))
                .header("Authorization", "Bearer " + token)
                .header("X-Request-Id", "rid-eq-bad"));

        assertValidationError(body, "file", "照片只能是 JPEG / PNG / WebP 格式");
        verifyNoInteractions(aiServiceClient);
        assertThat(imageDir.resolve("rid-eq-bad.png")).doesNotExist();
        assertThat(imageDir).doesNotExist();
    }

    @Test
    void photoOverFiveMegabytesIsRejectedWith400() throws Exception {
        String token = devLogin().accessToken();
        // 刚好 5 MB 是允许的上限，多一个字节就不行
        byte[] allowed = jpeg(FIVE_MB);
        byte[] tooBig = jpeg(FIVE_MB + 1);

        JsonNode body = performExpecting400(multipart(PATH)
                .file(new MockMultipartFile("file", "big.jpg", "image/jpeg", tooBig))
                .header("Authorization", "Bearer " + token));

        assertValidationError(body, "file", "照片不能超过 5 MB");
        verifyNoInteractions(aiServiceClient);
        assertThat(Files.exists(imageDir)).isFalse();

        stubAi(mapper.readValue(Fixtures.read(Fixtures.AI_EQUIPMENT_RECOGNITION), EnvelopeEquipmentResult.class));
        mockMvc.perform(multipart(PATH)
                        .file(new MockMultipartFile("file", "edge.jpg", "image/jpeg", allowed))
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        verify(aiServiceClient).equipmentRecognition(any());
    }

    @Test
    void photoAboveTheContainerMultipartLimitIsStill400Not500() {
        String token = devLogin().accessToken();
        // 超过 spring.servlet.multipart.max-file-size（6 MB）：轮不到业务代码，由容器拒收
        byte[] huge = jpeg(6 * 1024 * 1024 + 16);

        ResponseEntity<JsonNode> res = postMultipart(huge, token);

        assertThat(res.getStatusCode().value()).as("响应体 %s", res.getBody()).isEqualTo(400);
        assertThat(res.getBody().get("code").asText()).isEqualTo("validation_error");
        assertThat(res.getBody().get("details").get(0).get("field").asText()).isEqualTo("file");
        assertThat(res.getBody().get("details").get(0).get("message").asText()).isEqualTo("照片不能超过 5 MB");
        verifyNoInteractions(aiServiceClient);
    }

    @Test
    void missingOrEmptyFileIs400() throws Exception {
        String token = devLogin().accessToken();

        // 只有 hint、没有 file 字段
        JsonNode noFile = performExpecting400(multipart(PATH)
                .param("hint", "那个器械")
                .header("Authorization", "Bearer " + token));
        assertValidationError(noFile, "file", "请选择照片");
        // 选了个 0 字节的文件
        JsonNode empty = performExpecting400(multipart(PATH)
                .file(new MockMultipartFile("file", "empty.jpg", "image/jpeg", new byte[0]))
                .header("Authorization", "Bearer " + token));
        assertValidationError(empty, "file", "请选择照片");
        verifyNoInteractions(aiServiceClient);
    }

    @Test
    void tooLongHintIs400() throws Exception {
        String token = devLogin().accessToken();

        JsonNode body = performExpecting400(multipart(PATH)
                .file(new MockMultipartFile("file", "a.jpg", "image/jpeg", jpeg(16)))
                .param("hint", "描".repeat(201))
                .header("Authorization", "Bearer " + token));

        assertValidationError(body, "hint", "描述最长 200 字");
        verifyNoInteractions(aiServiceClient);
    }

    @Test
    void jsonInsteadOfMultipartIs400WithAnHelpfulMessage() throws Exception {
        String token = devLogin().accessToken();

        JsonNode body = performExpecting400(post(PATH)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"image\":\"...\"}")
                .header("Authorization", "Bearer " + token));

        assertThat(body.get("code").asText()).isEqualTo("validation_error");
        assertThat(body.get("message").asText()).isEqualTo("请求需是 multipart/form-data");
    }

    // ---------- AI 服务出错、未登录 ----------

    @Test
    void aiErrorsAreMaskedAndUnusableContentIs502() throws Exception {
        String token = devLogin().accessToken();
        MockMultipartFile file = new MockMultipartFile("file", "a.jpg", "image/jpeg", jpeg(16));

        doThrow(new AiServiceException("视觉模型调用失败 SECRET-DETAIL", "llm_error"))
                .when(aiServiceClient).equipmentRecognition(any());
        MvcResult failed = mockMvc.perform(multipart(PATH).file(file).header("Authorization", "Bearer " + token))
                .andExpect(status().isBadGateway()).andReturn();
        JsonNode error = mapper.readTree(failed.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(error.get("code").asText()).isEqualTo("ai_service_error");
        assertThat(error.get("message").asText()).isEqualTo("AI 服务出错了，请稍后重试");
        assertThat(error.toString()).doesNotContain("SECRET-DETAIL").doesNotContain("llm_error");
        // 照片仍然留了档，方便拿真实照片复盘
        assertThat(imageDir.resolve(failed.getResponse().getHeader("X-Request-Id") + ".jpg")).exists();

        doThrow(new AiServiceTimeoutException()).when(aiServiceClient).equipmentRecognition(any());
        mockMvc.perform(multipart(PATH).file(file).header("Authorization", "Bearer " + token))
                .andExpect(status().isGatewayTimeout());

        // HTTP 200、信封完整，但 data 里没有 identification 和 match
        stubAi(new EnvelopeEquipmentResult(new EquipmentResult1(), new RunMeta1()));
        mockMvc.perform(multipart(PATH).file(file).header("Authorization", "Bearer " + token))
                .andExpect(status().isBadGateway());
    }

    @Test
    void recognizeRequiresLogin() throws Exception {
        mockMvc.perform(multipart(PATH).file(new MockMultipartFile("file", "a.jpg", "image/jpeg", jpeg(16))))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(aiServiceClient);
    }

    // ---------- 工具 ----------

    private User devLogin() {
        JsonNode data = Envelopes.data(rest.postForObject("/api/v1/auth/dev-login",
                Map.of("displayName", "器械测试-" + UUID.randomUUID().toString().substring(0, 8)), JsonNode.class));
        assertThat(data.get("accessToken").asText()).isNotBlank();
        return new User(data.get("user").get("id").asLong(), data.get("accessToken").asText());
    }

    private void stubAi(EnvelopeEquipmentResult envelope) {
        doReturn(envelope).when(aiServiceClient).equipmentRecognition(any());
    }

    private JsonNode performExpecting400(org.springframework.test.web.servlet.RequestBuilder request) throws Exception {
        MvcResult result = mockMvc.perform(request).andExpect(status().isBadRequest()).andReturn();
        return mapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private static void assertValidationError(JsonNode body, String field, String message) {
        assertThat(body.get("code").asText()).isEqualTo("validation_error");
        assertThat(body.get("message").asText()).isEqualTo(message);
        assertThat(body.get("details")).hasSize(1);
        assertThat(body.get("details").get(0).get("field").asText()).isEqualTo(field);
        assertThat(body.get("details").get(0).get("message").asText()).isEqualTo(message);
    }

    /** 自己拼 multipart 请求体，走真实 HTTP：MockMvc 不经过容器的 multipart 解析 */
    private ResponseEntity<JsonNode> postMultipart(byte[] content, String token) {
        String boundary = "----equipment-test-" + UUID.randomUUID().toString().substring(0, 8);
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        write(body, ("--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"huge.jpg\"\r\n"
                + "Content-Type: image/jpeg\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        body.writeBytes(content);
        write(body, ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(new MediaType("multipart", "form-data", Map.of("boundary", boundary)));
        headers.setBearerAuth(token);
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        return rest.exchange("/api/v1" + PATH, HttpMethod.POST, new HttpEntity<>(body.toByteArray(), headers), JsonNode.class);
    }

    private static void write(ByteArrayOutputStream out, byte[] bytes) {
        out.writeBytes(bytes);
    }

    private int aiCallLogs(long userId) {
        Integer count = jdbcTemplate.queryForObject(
                "select count(*) from ai_call_log where request_id = 'fixture-equipment-request-id' and user_id = ?",
                Integer.class, userId);
        return count == null ? 0 : count;
    }

    // 文件头是真实格式，后面的内容随便填：业务后端只看文件头，真正的解码在 AI 服务那边
    private static byte[] jpeg(int length) {
        byte[] bytes = payload(length);
        bytes[0] = (byte) 0xFF;
        bytes[1] = (byte) 0xD8;
        bytes[2] = (byte) 0xFF;
        bytes[3] = (byte) 0xE0;
        return bytes;
    }

    private static byte[] png(int length) {
        byte[] bytes = payload(length);
        byte[] signature = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
        System.arraycopy(signature, 0, bytes, 0, signature.length);
        return bytes;
    }

    private static byte[] webp(int length) {
        byte[] bytes = payload(length);
        System.arraycopy("RIFF".getBytes(StandardCharsets.US_ASCII), 0, bytes, 0, 4);
        System.arraycopy("WEBP".getBytes(StandardCharsets.US_ASCII), 0, bytes, 8, 4);
        return bytes;
    }

    private static byte[] payload(int length) {
        byte[] bytes = new byte[length];
        Arrays.fill(bytes, (byte) 0x7F);
        return bytes;
    }
}
