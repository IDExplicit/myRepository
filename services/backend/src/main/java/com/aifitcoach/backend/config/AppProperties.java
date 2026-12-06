package com.aifitcoach.backend.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 配置项：值都可在环境变量里覆盖（见 application.yml 里的占位符）。
 */
@ConfigurationProperties(prefix = "app")
public class AppProperties {

    private Ai ai = new Ai();
    private Wx wx = new Wx();
    private Auth auth = new Auth();
    private Cors cors = new Cors();
    private Storage storage = new Storage();
    private boolean devLoginEnabled = false;

    public static class Auth {
        /**
         * 签 accessToken（JWT，HS256）用的密钥，按 UTF-8 取字节，至少 32 个字节（启动时校验，见 TokenService）。
         * 默认值只适合本地开发；部署时通过 JWT_SECRET 传入，换了它之后已签发的 accessToken 在过期前也全部失效
         */
        private String jwtSecret = "dev-only-jwt-secret-0123456789abcdef0123456789abcdef";
        /** accessToken 的有效期（秒）：写进 JWT 的过期时间，也原样作为 expiresIn 返回给客户端 */
        private long accessTokenTtlSeconds = 1800;
        /** refreshToken 的有效期（天）。每次刷新都发一个新的，所以它其实是「多久没刷新就要重新登录」 */
        private int refreshTokenTtlDays = 30;
        /** refreshToken 存在哪：memory（本地开发、测试）或 redis（服务器）。别的值启动失败，见 AuthStoreConfig */
        private String refreshTokenStore = "memory";

        public String getJwtSecret() {
            return jwtSecret;
        }

        public void setJwtSecret(String jwtSecret) {
            this.jwtSecret = jwtSecret;
        }

        public long getAccessTokenTtlSeconds() {
            return accessTokenTtlSeconds;
        }

        public void setAccessTokenTtlSeconds(long accessTokenTtlSeconds) {
            this.accessTokenTtlSeconds = accessTokenTtlSeconds;
        }

        public int getRefreshTokenTtlDays() {
            return refreshTokenTtlDays;
        }

        public void setRefreshTokenTtlDays(int refreshTokenTtlDays) {
            this.refreshTokenTtlDays = refreshTokenTtlDays;
        }

        public String getRefreshTokenStore() {
            return refreshTokenStore;
        }

        public void setRefreshTokenStore(String refreshTokenStore) {
            this.refreshTokenStore = refreshTokenStore;
        }
    }

    public static class Storage {
        /** 器械识别上传的照片存到这里（文件名是请求 ID），留空则不保存 */
        private String equipmentDir = "../../data/backend/equipment";

        public String getEquipmentDir() {
            return equipmentDir;
        }

        public void setEquipmentDir(String equipmentDir) {
            this.equipmentDir = equipmentDir;
        }
    }

    public static class Ai {
        private String baseUrl = "http://127.0.0.1:8000";
        private String internalToken = "dev-internal-token";
        /** 抽取要等模型跑完，给足超时 */
        private int timeoutSeconds = 180;
        /**
         * 每个用户每天能调用 AI 服务几次：训练记录抽取、给私教发消息、器械识别共用这一个额度，0 表示不限。
         * 按请求计数而不是按 token（见 AiQuotaService），目的是以后把小程序分享给别人时，单个用户不能无限制地消耗模型调用
         */
        private int dailyLimit = 200;

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public String getInternalToken() {
            return internalToken;
        }

        public void setInternalToken(String internalToken) {
            this.internalToken = internalToken;
        }

        public int getTimeoutSeconds() {
            return timeoutSeconds;
        }

        public void setTimeoutSeconds(int timeoutSeconds) {
            this.timeoutSeconds = timeoutSeconds;
        }

        public int getDailyLimit() {
            return dailyLimit;
        }

        public void setDailyLimit(int dailyLimit) {
            this.dailyLimit = dailyLimit;
        }
    }

    public static class Wx {
        private String appId = "";
        private String appSecret = "";
        /** 微信 API 地址，测试时可指到假服务 */
        private String apiBaseUrl = "https://api.weixin.qq.com";

        public String getAppId() {
            return appId;
        }

        public void setAppId(String appId) {
            this.appId = appId;
        }

        public String getAppSecret() {
            return appSecret;
        }

        public void setAppSecret(String appSecret) {
            this.appSecret = appSecret;
        }

        public String getApiBaseUrl() {
            return apiBaseUrl;
        }

        public void setApiBaseUrl(String apiBaseUrl) {
            this.apiBaseUrl = apiBaseUrl;
        }
    }

    public static class Cors {
        private boolean enabled = false;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }

    public Ai getAi() {
        return ai;
    }

    public void setAi(Ai ai) {
        this.ai = ai;
    }

    public Wx getWx() {
        return wx;
    }

    public void setWx(Wx wx) {
        this.wx = wx;
    }

    public Auth getAuth() {
        return auth;
    }

    public void setAuth(Auth auth) {
        this.auth = auth;
    }

    public Cors getCors() {
        return cors;
    }

    public void setCors(Cors cors) {
        this.cors = cors;
    }

    public Storage getStorage() {
        return storage;
    }

    public void setStorage(Storage storage) {
        this.storage = storage;
    }

    public boolean isDevLoginEnabled() {
        return devLoginEnabled;
    }

    public void setDevLoginEnabled(boolean devLoginEnabled) {
        this.devLoginEnabled = devLoginEnabled;
    }
}
