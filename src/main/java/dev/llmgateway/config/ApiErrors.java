package dev.llmgateway.config;

import jakarta.servlet.http.HttpServletRequest;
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
    ResponseEntity<?> api(ApiException error, HttpServletRequest request) {
        boolean gateway = request.getRequestURI().startsWith("/v1/");
        if (gateway && error.status >= 400) {
            log.warn("Gateway {} {} -> {} {} ({})", request.getMethod(), request.getRequestURI(),
                    error.status, error.code, error.getMessage());
        }
        Object body = gateway ? openAi(error) : Map.of("message", error.getMessage(), "code", error.code);
        return ResponseEntity.status(error.status).body(body);
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentNotValidException.class,
            ConstraintViolationException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<?> invalid(Exception error, HttpServletRequest request) {
        if (request.getRequestURI().startsWith("/v1/")) {
            log.warn("Gateway invalid request on {} ({})", request.getRequestURI(), error.getClass().getSimpleName());
        }
        String message = "Invalid request parameters";
        if (error instanceof MethodArgumentNotValidException validation
                && validation.getBindingResult().getFieldError() != null) {
            var field = validation.getBindingResult().getFieldError();
            message = field.getField() + " " + field.getDefaultMessage();
        }
        return api(ApiException.invalid(message), request);
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<?> database(DataAccessException error, HttpServletRequest request) {
        log.warn("Data access failed on {} ({})", request.getRequestURI(), error.getClass().getSimpleName());
        return api(ApiException.unavailable("Storage temporarily unavailable"), request);
    }

    public static Map<String, ?> openAi(ApiException error) {
        String type = switch (error.status) {
            case 401 -> "authentication_error";
            case 429 -> "insufficient_quota".equals(error.code) ? "insufficient_quota" : "rate_limit_exceeded";
            default -> error.status >= 500 ? "server_error" : "invalid_request_error";
        };
        return Map.of("error", Map.of("message", error.getMessage(), "type", type, "code", error.code));
    }
}
