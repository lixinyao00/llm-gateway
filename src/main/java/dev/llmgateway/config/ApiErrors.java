package dev.llmgateway.config;

import dev.llmgateway.gateway.AnthropicController;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.Map;

@RestControllerAdvice
public class ApiErrors {
    private static final Logger log = LoggerFactory.getLogger(ApiErrors.class);

    @ExceptionHandler(ApiException.class)
    ResponseEntity<?> api(ApiException error, HttpServletRequest request, HttpServletResponse response) {
        boolean anthropic = isAnthropic(request);
        boolean gateway = anthropic || request.getRequestURI().startsWith("/v1/");
        if (gateway && error.status >= 400) {
            log.warn("Gateway {} {} -> {} {} ({})", request.getMethod(), request.getRequestURI(),
                    error.status, error.code, error.getMessage());
        }
        Object body = anthropic ? anthropic(error, AnthropicController.requestId(response))
                : gateway ? openAi(error) : Map.of("message", error.getMessage(), "code", error.code);
        return ResponseEntity.status(error.status).body(body);
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentNotValidException.class,
            ConstraintViolationException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<?> invalid(Exception error, HttpServletRequest request, HttpServletResponse response) {
        if (isAnthropic(request) || request.getRequestURI().startsWith("/v1/")) {
            log.warn("Gateway invalid request on {} ({})", request.getRequestURI(), error.getClass().getSimpleName());
        }
        String message = "Invalid request parameters";
        if (error instanceof MethodArgumentNotValidException validation
                && validation.getBindingResult().getFieldError() != null) {
            var field = validation.getBindingResult().getFieldError();
            message = field.getField() + " " + field.getDefaultMessage();
        }
        return api(ApiException.invalid(message), request, response);
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<?> database(DataAccessException error, HttpServletRequest request, HttpServletResponse response) {
        log.warn("Data access failed on {} ({})", request.getRequestURI(), error.getClass().getSimpleName());
        return api(ApiException.unavailable("Storage temporarily unavailable"), request, response);
    }

    private static boolean isAnthropic(HttpServletRequest request) {
        return request.getRequestURI().startsWith(request.getContextPath() + AnthropicController.BASE_PATH + "/");
    }

    public static Map<String, ?> openAi(ApiException error) {
        String type = switch (error.status) {
            case 401 -> "authentication_error";
            case 429 -> "insufficient_quota".equals(error.code) ? "insufficient_quota" : "rate_limit_exceeded";
            default -> error.status >= 500 ? "server_error" : "invalid_request_error";
        };
        return Map.of("error", Map.of("message", error.getMessage(), "type", type, "code", error.code));
    }

    public static Map<String, ?> anthropic(ApiException error, String requestId) {
        String type = switch (error.status) {
            case 401 -> "authentication_error";
            case 403 -> "permission_error";
            case 404 -> "not_found_error";
            case 413 -> "request_too_large";
            case 429 -> "rate_limit_error";
            case 503, 529 -> "overloaded_error";
            default -> error.status >= 500 ? "api_error" : "invalid_request_error";
        };
        return Map.of("type", "error", "error", Map.of("type", type, "message", error.getMessage()), "request_id", requestId);
    }
}
