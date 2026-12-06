package com.aifitcoach.backend.service;

import com.aifitcoach.backend.config.AppProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jws;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.SecureDigestAlgorithm;
import org.junit.jupiter.api.Test;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** accessToken 的签发和校验：JWT 里带了什么、哪些情况判为无效、密钥太短时构造就失败 */
class TokenServiceTest {

    private static final String ISSUER = "ai-fit-coach";
    /** 够长（超过 64 字节），HS512 也能用它签，用来验证算法写死这件事 */
    private static final String SECRET = "unit-test-jwt-secret-0123456789abcdef0123456789abcdef0123456789abcdef";

    private final AppProperties props = new AppProperties();
    private final TokenService tokenService;

    TokenServiceTest() {
        // 和下面的常量用同一把密钥，测试里才能自己解析签出来的 token
        props.getAuth().setJwtSecret(SECRET);
        tokenService = new TokenService(props);
    }

    @Test
    void issuedTokenIsAnHs256JwtCarryingTheUserIdAndTheAccessTyp() {
        TokenService.Issued issued = tokenService.issue(42L);

        assertThat(issued.expiresInSeconds()).isEqualTo(1800L);
        Jws<Claims> jws = Jwts.parser().verifyWith(key(SECRET)).build().parseSignedClaims(issued.token());
        assertThat(jws.getHeader().getAlgorithm()).isEqualTo("HS256");
        Claims claims = jws.getPayload();
        assertThat(claims.getSubject()).isEqualTo("42");
        assertThat(claims.getIssuer()).isEqualTo(ISSUER);
        assertThat(claims.get("typ")).isEqualTo("access");
        assertThat(claims.getId()).isNotBlank();
        assertThat(claims.getExpiration().getTime() - claims.getIssuedAt().getTime()).isEqualTo(1_800_000L);
        assertThat(tokenService.verify(issued.token())).contains(42L);
    }

    @Test
    void expiresInFollowsTheConfiguredTtlAndEveryIssuedTokenIsDifferent() {
        props.getAuth().setAccessTokenTtlSeconds(60);
        TokenService shortLived = new TokenService(props);

        TokenService.Issued first = shortLived.issue(1L);
        TokenService.Issued second = shortLived.issue(1L);

        assertThat(first.expiresInSeconds()).isEqualTo(60L);
        assertThat(second.expiresInSeconds()).isEqualTo(60L);
        // jti 每次都不一样，同一个用户同一秒内签的两张 token 也不同
        assertThat(first.token()).isNotEqualTo(second.token());
    }

    @Test
    void verifyRejectsAnythingThatIsNotAValidAccessToken() {
        assertThat(tokenService.verify(null)).isEmpty();
        assertThat(tokenService.verify("")).isEmpty();
        assertThat(tokenService.verify("not-a-jwt")).isEmpty();

        // 载荷被改过（签名对不上）：sub 换成 8
        String token = tokenService.issue(7L).token();
        String[] parts = token.split("\\.");
        parts[1] = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(("{\"sub\":\"8\"}").getBytes(StandardCharsets.UTF_8));
        assertThat(tokenService.verify(String.join(".", parts))).isEmpty();

        // 已过期：同一个密钥、负的有效期签一张
        props.getAuth().setAccessTokenTtlSeconds(-60);
        String expired = new TokenService(props).issue(7L).token();
        assertThat(tokenService.verify(expired)).isEmpty();
    }

    @Test
    void verifyRejectsTokensWithAnotherIssuerTypeOrAlgorithmEvenIfSignedWithOurKey() {
        SecretKey key = key(SECRET);
        // 用同一把密钥、同样能验过签名的 token，只因为不是「我们签发的 access 令牌」而不认
        assertThat(tokenService.verify(signed(key, "access", "someone-else", Jwts.SIG.HS256))).isEmpty();
        assertThat(tokenService.verify(signed(key, "email-verify", ISSUER, Jwts.SIG.HS256))).isEmpty();
        assertThat(tokenService.verify(signed(key, "access", ISSUER, Jwts.SIG.HS512))).isEmpty();
    }

    @Test
    void aTokenSignedWithAnotherKeyIsRejected() {
        props.getAuth().setJwtSecret(SECRET + "-of-someone-else");
        String foreign = new TokenService(props).issue(7L).token();

        assertThat(tokenService.verify(foreign)).isEmpty();
    }

    @Test
    void constructionFailsWhenTheSecretIsShorterThan32Bytes() {
        props.getAuth().setJwtSecret("too-short");

        assertThatThrownBy(() -> new TokenService(props))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("app.auth.jwt-secret")
                .hasMessageContaining("JWT_SECRET");
    }

    private static SecretKey key(String secret) {
        return new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }

    /** 绕开 TokenService，直接用 jjwt 按指定的 typ / iss / 算法签一张 */
    private static String signed(SecretKey key, String typ, String issuer,
                                 SecureDigestAlgorithm<SecretKey, SecretKey> algorithm) {
        Instant now = Instant.now();
        return Jwts.builder()
                .subject("7")
                .issuer(issuer)
                .claim("typ", typ)
                .id("jti-1")
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(60)))
                .signWith(key, algorithm)
                .compact();
    }
}
