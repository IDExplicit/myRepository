package com.aifitcoach.backend.service;

import com.aifitcoach.backend.config.AppProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jws;
import io.jsonwebtoken.JwtParser;
import io.jsonwebtoken.Jwts;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.Optional;
import java.util.UUID;

/**
 * accessToken 的签发和校验（JWT，HS256）。
 * accessToken 后端不存，每个请求只验签名和有效期，不查库。代价是登出之后它在过期之前仍然有效，
 * 所以有效期故意很短（默认 30 分钟）；「可以撤销」的那一半交给 refreshToken（见 SessionStore）。
 */
@Service
public class TokenService {

    private static final String ISSUER = "ai-fit-coach";
    /** payload 里的 typ。以后再签别的用途的 JWT（比如邮箱验证链接）时靠它区分，各验各的 */
    private static final String TYPE_ACCESS = "access";

    private final SecretKey key;
    private final JwtParser parser;
    private final long ttlSeconds;

    /** 签发的结果：token 本身和它的有效期（秒） */
    public record Issued(String token, long expiresInSeconds) {
    }

    public TokenService(AppProperties props) {
        String secret = props.getAuth().getJwtSecret();
        byte[] keyBytes = secret == null ? new byte[0] : secret.getBytes(StandardCharsets.UTF_8);
        // HS256 的密钥至少 256 位。在启动时就拦住：等到签第一个 token 时才失败，线上的表现是「所有登录都 500」
        if (keyBytes.length < 32) {
            throw new IllegalStateException("app.auth.jwt-secret（环境变量 JWT_SECRET）至少需要 32 个字节（UTF-8），当前只有 "
                    + keyBytes.length + " 个。部署时请在 infra/.env 里设置 JWT_SECRET；本地开发可以不设，用配置里的默认值");
        }
        this.key = new SecretKeySpec(keyBytes, "HmacSHA256");
        this.parser = Jwts.parser().verifyWith(key).requireIssuer(ISSUER).build();
        this.ttlSeconds = props.getAuth().getAccessTokenTtlSeconds();
    }

    public Issued issue(long userId) {
        Instant now = Instant.now();
        String token = Jwts.builder()
                .subject(Long.toString(userId))
                .issuer(ISSUER)
                .claim("typ", TYPE_ACCESS)
                // jti 让每次签出的 token 都不一样：万一要写日志或做排查，能指到具体的一次签发
                .id(UUID.randomUUID().toString().replace("-", ""))
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(ttlSeconds)))
                .signWith(key, Jwts.SIG.HS256)
                .compact();
        return new Issued(token, ttlSeconds);
    }

    /**
     * 校验 accessToken，通过则返回其中的用户 ID。任何原因不通过（格式不对、签名不对、已过期、
     * 不是我们签的 access 令牌）都返回 empty，不向外抛异常：调用方只需要区分「通过」和「不通过」。
     */
    public Optional<Long> verify(String token) {
        if (token == null || token.isEmpty()) {
            return Optional.empty();
        }
        try {
            Jws<Claims> jws = parser.parseSignedClaims(token);
            // 算法写死 HS256：同一把密钥签出来的 HS384 / HS512 也不认，免得以后有人换算法时没人察觉
            if (!Jwts.SIG.HS256.getId().equals(jws.getHeader().getAlgorithm())
                    || !TYPE_ACCESS.equals(jws.getPayload().get("typ"))) {
                return Optional.empty();
            }
            return Optional.of(Long.parseLong(jws.getPayload().getSubject()));
        } catch (RuntimeException e) {
            // JwtException（格式、签名、过期、签发者不对）和 IllegalArgumentException（sub 不是数字）都是「不通过」
            return Optional.empty();
        }
    }
}
