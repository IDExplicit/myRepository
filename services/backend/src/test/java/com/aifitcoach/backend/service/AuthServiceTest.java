package com.aifitcoach.backend.service;

import com.aifitcoach.backend.client.WxApiClient;
import com.aifitcoach.backend.config.AppProperties;
import com.aifitcoach.backend.dto.LoginResponse;
import com.aifitcoach.backend.entity.AppUser;
import com.aifitcoach.backend.entity.UserProfile;
import com.aifitcoach.backend.error.ApiException;
import com.aifitcoach.backend.error.DevLoginDisabledException;
import com.aifitcoach.backend.error.InvalidRefreshTokenException;
import com.aifitcoach.backend.error.WxLoginFailedException;
import com.aifitcoach.backend.mapper.AppUserMapper;
import com.aifitcoach.backend.mapper.UserProfileMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 登录、刷新、登出的分支（走 HTTP 的部分见 AuthFlowApiTest）：用假的 mapper、微信客户端和会话存储，TokenService 是真的 */
@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    @Mock
    private AppUserMapper userMapper;
    @Mock
    private UserProfileMapper profileMapper;
    @Mock
    private SessionStore sessionStore;
    @Mock
    private WxApiClient wxApiClient;

    private final AppProperties props = new AppProperties();
    private TokenService tokenService;
    private AuthService authService;

    @BeforeEach
    void setUp() {
        tokenService = new TokenService(props);
        authService = new AuthService(userMapper, profileMapper, sessionStore, tokenService, wxApiClient, props);
    }

    @Test
    void devLoginIsRejectedWith403WhenDisabled() {
        props.setDevLoginEnabled(false);

        assertThatThrownBy(() -> authService.devLogin("小明"))
                .isInstanceOf(DevLoginDisabledException.class)
                .satisfies(e -> assertApiError(e, 403, "dev_login_disabled"));
        verifyNoInteractions(userMapper, sessionStore);
    }

    @Test
    void devLoginReusesTheAccountWithSameDisplayName() {
        props.setDevLoginEnabled(true);
        AppUser existing = new AppUser();
        existing.setId(7L);
        existing.setDisplayName("小明");
        when(userMapper.selectOne(any())).thenReturn(existing);
        when(sessionStore.create(7L)).thenReturn("refresh-7");
        UserProfile profile = new UserProfile();
        profile.setUserId(7L);
        profile.setNickname("明明");
        when(profileMapper.selectById(7L)).thenReturn(profile);

        LoginResponse response = authService.devLogin("  小明 ");

        assertThat(response.user().id()).isEqualTo(7L);
        assertThat(response.user().displayName()).isEqualTo("小明");
        assertThat(response.user().nickname()).isEqualTo("明明");
        // 一对令牌：refreshToken 来自会话存储，accessToken 是签给这个用户的 JWT
        assertThat(response.refreshToken()).isEqualTo("refresh-7");
        assertThat(tokenService.verify(response.accessToken())).contains(7L);
        assertThat(response.expiresIn()).isEqualTo(1800L);
        verify(userMapper, never()).insert(any(AppUser.class));
    }

    @Test
    void devLoginCreatesAccountAndDefaultsDisplayName() {
        props.setDevLoginEnabled(true);
        when(userMapper.insert(any(AppUser.class))).thenAnswer(invocation -> {
            ((AppUser) invocation.getArgument(0)).setId(11L);
            return 1;
        });
        when(sessionStore.create(11L)).thenReturn("refresh-new");

        LoginResponse response = authService.devLogin("   ");

        assertThat(response.user().displayName()).isEqualTo("开发者");
        assertThat(response.refreshToken()).isEqualTo("refresh-new");
        assertThat(tokenService.verify(response.accessToken())).contains(11L);
        ArgumentCaptor<AppUser> captor = ArgumentCaptor.forClass(AppUser.class);
        verify(userMapper).insert(captor.capture());
        assertThat(captor.getValue().getOpenid()).isNull();
        assertThat(captor.getValue().getDisplayName()).isEqualTo("开发者");
    }

    @Test
    void wxLoginFailsWhenWechatIsNotConfigured() {
        assertThatThrownBy(() -> authService.wxLogin("code"))
                .isInstanceOf(WxLoginFailedException.class)
                .satisfies(e -> assertApiError(e, 401, "wx_login_failed"));
        verifyNoInteractions(wxApiClient, userMapper, sessionStore);
    }

    @Test
    void wxLoginCreatesTheUserOncePerOpenid() {
        props.getWx().setAppId("appid");
        props.getWx().setAppSecret("secret");
        when(wxApiClient.openidForCode("code-1")).thenReturn("openid-1");
        // 真实的 insert 会回填自增主键，这里手动模拟
        when(userMapper.insert(any(AppUser.class))).thenAnswer(invocation -> {
            ((AppUser) invocation.getArgument(0)).setId(42L);
            return 1;
        });
        when(sessionStore.create(42L)).thenReturn("refresh-1");

        LoginResponse first = authService.wxLogin("code-1");

        ArgumentCaptor<AppUser> captor = ArgumentCaptor.forClass(AppUser.class);
        verify(userMapper).insert(captor.capture());
        assertThat(captor.getValue().getOpenid()).isEqualTo("openid-1");
        assertThat(captor.getValue().getDisplayName()).isEqualTo("微信用户");
        assertThat(first.user().id()).isEqualTo(42L);
        assertThat(first.refreshToken()).isEqualTo("refresh-1");
        assertThat(tokenService.verify(first.accessToken())).contains(42L);

        // 同一个 openid 再登录：复用账号，不再插入
        clearInvocations(userMapper);
        AppUser existing = new AppUser();
        existing.setId(3L);
        when(userMapper.selectOne(any())).thenReturn(existing);
        assertThat(authService.wxLogin("code-1").user().id()).isEqualTo(3L);
        verify(userMapper, never()).insert(any(AppUser.class));
    }

    @Test
    void refreshIssuesANewPairForTheUserBehindTheRefreshToken() {
        AppUser user = new AppUser();
        user.setId(7L);
        user.setDisplayName("小明");
        when(sessionStore.consume("refresh-old")).thenReturn(Optional.of(7L));
        when(userMapper.selectById(7L)).thenReturn(user);
        when(sessionStore.create(7L)).thenReturn("refresh-new");

        LoginResponse response = authService.refresh("refresh-old");

        assertThat(response.refreshToken()).isEqualTo("refresh-new");
        assertThat(tokenService.verify(response.accessToken())).contains(7L);
        assertThat(response.expiresIn()).isEqualTo(1800L);
        assertThat(response.user().id()).isEqualTo(7L);
        assertThat(response.user().displayName()).isEqualTo("小明");
        assertThat(response.user().nickname()).isNull();
    }

    @Test
    void refreshIsRejectedWhenTheRefreshTokenIsUnknownOrAlreadyUsed() {
        when(sessionStore.consume("refresh-gone")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> authService.refresh("refresh-gone"))
                .isInstanceOf(InvalidRefreshTokenException.class)
                .satisfies(e -> assertApiError(e, 401, "invalid_refresh_token"));
        // 没有换出新令牌
        verify(sessionStore, never()).create(anyLong());
        verifyNoInteractions(userMapper);
    }

    @Test
    void refreshIsRejectedWhenTheUserBehindTheRefreshTokenNoLongerExists() {
        when(sessionStore.consume("refresh-old")).thenReturn(Optional.of(7L));
        when(userMapper.selectById(7L)).thenReturn(null);

        assertThatThrownBy(() -> authService.refresh("refresh-old"))
                .isInstanceOf(InvalidRefreshTokenException.class)
                .satisfies(e -> assertApiError(e, 401, "invalid_refresh_token"));
        verify(sessionStore, never()).create(anyLong());
    }

    @Test
    void logoutOnlyRemovesTheRefreshTokenWhetherOrNotItIsValid() {
        authService.logout("refresh-token");

        verify(sessionStore).remove("refresh-token");
        verify(sessionStore, never()).consume(any());
        verify(sessionStore, never()).create(anyLong());
        verifyNoInteractions(userMapper);
    }

    private static void assertApiError(Throwable e, int status, String code) {
        assertThat(((ApiException) e).getStatus()).isEqualTo(status);
        assertThat(((ApiException) e).getCode()).isEqualTo(code);
    }
}
