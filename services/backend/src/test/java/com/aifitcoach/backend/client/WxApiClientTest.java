package com.aifitcoach.backend.client;

import com.aifitcoach.backend.config.AppProperties;
import com.aifitcoach.backend.error.WxLoginFailedException;
import com.aifitcoach.backend.support.FakeHttpServer;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** WxApiClient 对假微信接口的行为；测试里不会触达微信的真实地址 */
class WxApiClientTest {

    private static final String SECRET = "secret-should-not-leak";

    private static AppProperties propsFor(String apiBaseUrl) {
        AppProperties props = new AppProperties();
        props.getWx().setAppId("wx-app-id");
        props.getWx().setAppSecret(SECRET);
        props.getWx().setApiBaseUrl(apiBaseUrl);
        return props;
    }

    @Test
    void exchangesCodeForOpenidWithExpectedQuery() throws Exception {
        // 按微信接口的真实行为应答：Content-Type 是 text/plain
        try (FakeHttpServer server = FakeHttpServer.start(FakeHttpServer.Response.jsonAsText(200,
                "{\"openid\":\"o-123\",\"session_key\":\"sk-secret\",\"unionid\":null}"))) {
            String openid = new WxApiClient(propsFor(server.baseUrl())).openidForCode("the-code");

            assertThat(openid).isEqualTo("o-123");
            FakeHttpServer.Request sent = server.lastRequest();
            assertThat(sent.method()).isEqualTo("GET");
            assertThat(sent.path()).isEqualTo("/sns/jscode2session");
            assertThat(sent.query())
                    .contains("appid=wx-app-id")
                    .contains("js_code=the-code")
                    .contains("grant_type=authorization_code");
        }
    }

    @Test
    void wechatErrorBecomesLoginFailureWithoutRawErrmsg() throws Exception {
        try (FakeHttpServer server = FakeHttpServer.start(FakeHttpServer.Response.jsonAsText(200,
                "{\"errcode\":40029,\"errmsg\":\"invalid code, rid: 1\"}"))) {
            assertThatThrownBy(() -> new WxApiClient(propsFor(server.baseUrl())).openidForCode("bad-code"))
                    .isInstanceOf(WxLoginFailedException.class)
                    .hasMessage("微信登录失败，请重新登录")
                    .satisfies(e -> assertThat(((WxLoginFailedException) e).getCode()).isEqualTo("wx_login_failed"));
        }
    }

    @Test
    void missingOpenidBecomesLoginFailure() throws Exception {
        try (FakeHttpServer server = FakeHttpServer.start(FakeHttpServer.Response.json(200, "{\"openid\":null}"))) {
            assertThatThrownBy(() -> new WxApiClient(propsFor(server.baseUrl())).openidForCode("code"))
                    .isInstanceOf(WxLoginFailedException.class);
        }
    }

    @Test
    void unreachableWechatBecomesLoginFailureThatDoesNotLeakSecret() throws Exception {
        AppProperties props = propsFor(FakeHttpServer.closedPortUrl());

        assertThatThrownBy(() -> new WxApiClient(props).openidForCode("code"))
                .isInstanceOf(WxLoginFailedException.class)
                .hasMessageNotContaining(SECRET);
    }
}
