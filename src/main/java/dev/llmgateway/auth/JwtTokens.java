package dev.llmgateway.auth;

import dev.llmgateway.config.AppProperties;
import dev.llmgateway.config.ApiException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.JwtParser;
import io.jsonwebtoken.Jwts;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;

@Component
public class JwtTokens {
    private final SecretKey secret;
    private final JwtParser parser;

    public JwtTokens(AppProperties settings) {
        byte[] bytes = settings.jwtSecret().getBytes(StandardCharsets.UTF_8);
        if (bytes.length < 32) {
            throw new IllegalArgumentException("APP_JWT_SECRET must be at least 32 bytes");
        }
        secret = new SecretKeySpec(bytes, "HmacSHA256");
        parser = Jwts.parser().verifyWith(secret).requireIssuer("llm-gateway").build();
    }

    public String issue(long userId, String role) {
        Instant now = Instant.now();
        return Jwts.builder().issuer("llm-gateway").claim("userId", userId).claim("role", role)
                .issuedAt(Date.from(now)).expiration(Date.from(now.plusSeconds(8 * 3600)))
                .signWith(secret, Jwts.SIG.HS256).compact();
    }

    public ConsolePrincipal verify(String token) {
        try {
            var jwt = parser.parseSignedClaims(token);
            if (!Jwts.SIG.HS256.getId().equals(jwt.getHeader().getAlgorithm())) {
                throw ApiException.unauthorized();
            }
            var claims = jwt.getPayload();
            Long userId = claims.get("userId", Long.class);
            String role = claims.get("role", String.class);
            if (userId == null || role == null || claims.getExpiration() == null) {
                throw ApiException.unauthorized();
            }
            return new ConsolePrincipal(userId, role);
        } catch (JwtException | IllegalArgumentException error) {
            throw ApiException.unauthorized();
        }
    }
}
