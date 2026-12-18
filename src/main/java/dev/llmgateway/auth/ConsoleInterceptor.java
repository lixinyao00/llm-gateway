package dev.llmgateway.auth;

import dev.llmgateway.config.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

@Component
public class ConsoleInterceptor implements HandlerInterceptor {
    private final JwtTokens tokens;
    private final AuthService auth;

    public ConsoleInterceptor(JwtTokens tokens, AuthService auth) {
        this.tokens = tokens;
        this.auth = auth;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String header = request.getHeader("Authorization");
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            throw ApiException.unauthorized();
        }
        ConsolePrincipal claims = tokens.verify(header.substring(7));
        if (!auth.active(claims.userId()).role.equals(claims.role())) {
            throw ApiException.forbidden();
        }
        if (request.getRequestURI().startsWith("/api/admin/") && !claims.admin()) {
            throw ApiException.forbidden();
        }
        request.setAttribute(ConsolePrincipal.ATTRIBUTE, claims);
        return true;
    }
}
