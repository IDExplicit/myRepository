package com.aifitcoach.backend.service;

import com.aifitcoach.backend.client.WxApiClient;
import com.aifitcoach.backend.config.AppProperties;
import com.aifitcoach.backend.dto.LoginResponse;
import com.aifitcoach.backend.dto.UserBriefDto;
import com.aifitcoach.backend.entity.AppUser;
import com.aifitcoach.backend.entity.UserProfile;
import com.aifitcoach.backend.error.DevLoginDisabledException;
import com.aifitcoach.backend.error.InvalidRefreshTokenException;
import com.aifitcoach.backend.error.WxLoginFailedException;
import com.aifitcoach.backend.mapper.AppUserMapper;
import com.aifitcoach.backend.mapper.UserProfileMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * 登录、刷新、登出。登录成功发一对令牌：accessToken（JWT，短命，后端不存）和
 * refreshToken（随机串，长命，存在 SessionStore 里）。
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    private final AppUserMapper userMapper;
    private final UserProfileMapper profileMapper;
    private final SessionStore sessionStore;
    private final TokenService tokenService;
    private final WxApiClient wxApiClient;
    private final AppProperties props;

    public AuthService(AppUserMapper userMapper, UserProfileMapper profileMapper,
                       SessionStore sessionStore, TokenService tokenService, WxApiClient wxApiClient,
                       AppProperties props) {
        this.userMapper = userMapper;
        this.profileMapper = profileMapper;
        this.sessionStore = sessionStore;
        this.tokenService = tokenService;
        this.wxApiClient = wxApiClient;
        this.props = props;
    }

    public LoginResponse wxLogin(String code) {
        if (props.getWx().getAppId().isBlank() || props.getWx().getAppSecret().isBlank()) {
            // 是服务端配置问题，对客户端仍按「微信登录失败」处理（接口只定义了这一个码），细节留在服务端日志
            log.error("WX_APPID / WX_SECRET 未配置，无法进行微信登录");
            throw new WxLoginFailedException("微信登录失败，请重新登录");
        }
        String openid = wxApiClient.openidForCode(code);
        AppUser user = userMapper.selectOne(new LambdaQueryWrapper<AppUser>().eq(AppUser::getOpenid, openid));
        if (user == null) {
            user = new AppUser();
            user.setOpenid(openid);
            user.setDisplayName("微信用户");
            user.setUpdatedAt(LocalDateTime.now());
            userMapper.insert(user);
        }
        return issue(user);
    }

    /** 同名开发者复用同一账号（openid 为空的用户） */
    public LoginResponse devLogin(String displayName) {
        if (!props.isDevLoginEnabled()) {
            throw new DevLoginDisabledException();
        }
        String name = displayName == null || displayName.isBlank() ? "开发者" : displayName.trim();
        AppUser user = userMapper.selectOne(new LambdaQueryWrapper<AppUser>()
                .isNull(AppUser::getOpenid)
                .eq(AppUser::getDisplayName, name)
                .last("LIMIT 1"));
        if (user == null) {
            user = new AppUser();
            user.setDisplayName(name);
            user.setUpdatedAt(LocalDateTime.now());
            userMapper.insert(user);
        }
        return issue(user);
    }

    /**
     * 用 refreshToken 换新的一对令牌。传进来的 refreshToken 当场作废（轮换），所以同一个只能换一次：
     * 旧的一旦被用过（哪怕是被别人偷去用的），再拿来换就是 401。
     */
    public LoginResponse refresh(String refreshToken) {
        Long userId = sessionStore.consume(refreshToken).orElseThrow(InvalidRefreshTokenException::new);
        AppUser user = userMapper.selectById(userId);
        if (user == null) {
            // 用户已经不存在了（现在没有删用户的入口，以后加的话）：这个 refreshToken 也就没有意义
            throw new InvalidRefreshTokenException();
        }
        return issue(user);
    }

    /** 登出：作废 refreshToken。它本来就不存在也不报错——登出对调用方来说总是成功的 */
    public void logout(String refreshToken) {
        sessionStore.remove(refreshToken);
    }

    private LoginResponse issue(AppUser user) {
        TokenService.Issued access = tokenService.issue(user.getId());
        String refreshToken = sessionStore.create(user.getId());
        UserProfile profile = profileMapper.selectById(user.getId());
        String nickname = profile == null ? null : profile.getNickname();
        return new LoginResponse(access.token(), refreshToken, access.expiresInSeconds(),
                new UserBriefDto(user.getId(), user.getDisplayName(), nickname));
    }
}
