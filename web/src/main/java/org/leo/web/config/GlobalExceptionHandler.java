package org.leo.web.config;

import jakarta.servlet.http.HttpServletResponse;
import org.leo.core.infrastructure.persistence.session.FileStoreException;
import org.leo.core.util.ApiResponse;
import org.leo.service.sql.DatabaseConnectionProfileException;
import org.leo.service.sql.SqlExecutionException;
import org.leo.service.team.TeamOperationException;
import org.leo.service.ssh.SshConnectionException;
import org.leo.web.application.UseCaseException;
import org.leo.web.exception.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.converter.HttpMessageNotWritableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 全局异常处理器。
 * 捕获所有控制器未处理的异常，统一返回 {@link ApiResponse} 格式的 JSON 响应，
 * 避免框架默认的 HTML 错误页或裸异常堆栈暴露给前端。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger logger = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /**
     * 处理 API 业务异常。
     */
    @ExceptionHandler(ApiException.class)
    public ResponseEntity<HashMap<String, Object>> handleApiException(ApiException e) {
        if (e.getHttpStatus() == HttpStatus.INTERNAL_SERVER_ERROR && e.getCause() != null) {
            return internalError(e.getMessage(), e);
        }
        return businessError(e, e.getHttpStatus(), e.getDetails());
    }

    @ExceptionHandler(UseCaseException.class)
    public ResponseEntity<HashMap<String, Object>> handleUseCaseException(UseCaseException error) {
        HttpStatus status = switch (error.getKind()) {
            case INVALID_INPUT -> HttpStatus.BAD_REQUEST;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case FORBIDDEN -> HttpStatus.FORBIDDEN;
            case OPERATION_FAILED -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
        return businessError(error, status, Map.of());
    }

    @ExceptionHandler(SshConnectionException.class)
    public ResponseEntity<HashMap<String, Object>> handleSshException(SshConnectionException error) {
        HttpStatus status = switch (error.getKind()) {
            case VALIDATION, UNSUPPORTED_CAPABILITY -> HttpStatus.BAD_REQUEST;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case CONFLICT -> HttpStatus.CONFLICT;
            case FORBIDDEN -> HttpStatus.FORBIDDEN;
            case SESSION_EXPIRED -> HttpStatus.UNAUTHORIZED;
            case CAPACITY -> HttpStatus.TOO_MANY_REQUESTS;
            case UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
            case PERSISTENCE -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
        return businessError(error, status, Map.of());
    }

    @ExceptionHandler(DatabaseConnectionProfileException.class)
    public ResponseEntity<HashMap<String, Object>> handleDatabaseProfileException(DatabaseConnectionProfileException error) {
        HttpStatus status = switch (error.getKind()) {
            case VALIDATION -> HttpStatus.BAD_REQUEST;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case FORBIDDEN -> HttpStatus.FORBIDDEN;
            case PERSISTENCE -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
        return businessError(error, status, Map.of());
    }

    @ExceptionHandler(SqlExecutionException.class)
    public ResponseEntity<HashMap<String, Object>> handleSqlExecutionException(SqlExecutionException error) {
        HttpStatus status = switch (error.getStatusCode()) {
            case 400 -> HttpStatus.BAD_REQUEST;
            case 429 -> HttpStatus.TOO_MANY_REQUESTS;
            case 500 -> HttpStatus.INTERNAL_SERVER_ERROR;
            case 502 -> HttpStatus.BAD_GATEWAY;
            case 503 -> HttpStatus.SERVICE_UNAVAILABLE;
            case 504 -> HttpStatus.GATEWAY_TIMEOUT;
            default -> HttpStatus.UNPROCESSABLE_ENTITY;
        };
        return businessError(error, status, error.details());
    }

    @ExceptionHandler(TeamOperationException.class)
    public ResponseEntity<HashMap<String, Object>> handleTeamOperationException(TeamOperationException error) {
        HttpStatus status = switch (error.getKind()) {
            case VALIDATION -> HttpStatus.BAD_REQUEST;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case FORBIDDEN -> HttpStatus.FORBIDDEN;
            case CONFLICT -> HttpStatus.CONFLICT;
            case PERSISTENCE -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
        return businessError(error, status, Map.of());
    }

    private ResponseEntity<HashMap<String, Object>> businessError(
            Exception error, HttpStatus status, Map<String, Object> details) {
        if (status.is5xxServerError() && status != HttpStatus.SERVICE_UNAVAILABLE) {
            logger.error("API业务异常: {}", error.getMessage(), error);
        } else {
            logger.warn("API业务异常: {}", error.getMessage());
        }
        return errorResponse(status, error.getMessage(), details);
    }

    private static ResponseEntity<HashMap<String, Object>> errorResponse(
            HttpStatus status, String message, Map<String, Object> details) {
        HashMap<String, Object> body = ApiResponse.error(status.value(), message);
        // 附加诊断信息不覆盖统一响应中的状态码和公开文案。
        details.forEach(body::putIfAbsent);
        return ResponseEntity.status(status).body(body);
    }

    private static ResponseEntity<HashMap<String, Object>> errorResponse(HttpStatus status, String message) {
        return errorResponse(status, message, Map.of());
    }

    /**
     * 处理参数非法异常（如缺少必填字段）。
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<HashMap<String, Object>> handleIllegalArgument(IllegalArgumentException e) {
        logger.warn("请求参数错误: {}", e.getMessage());
        return errorResponse(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<HashMap<String, Object>> handleInvalidJson(HttpMessageNotReadableException error) {
        return errorResponse(HttpStatus.BAD_REQUEST, "请求 JSON 格式不正确");
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<HashMap<String, Object>> handleUnsupportedMethod(HttpRequestMethodNotSupportedException error) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).headers(error.getHeaders())
                .body(ApiResponse.error(HttpStatus.METHOD_NOT_ALLOWED.value(), "接口不支持当前请求方法"));
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<HashMap<String, Object>> handleUnsupportedMediaType(HttpMediaTypeNotSupportedException error) {
        return errorResponse(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "请使用 application/json 提交请求");
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<HashMap<String, Object>> handleUploadTooLarge() {
        return errorResponse(HttpStatus.PAYLOAD_TOO_LARGE, "文件或表单超过上传大小限制");
    }

    @ExceptionHandler(FileStoreException.class)
    public ResponseEntity<HashMap<String, Object>> handleFileStore(FileStoreException error) {
        String traceId = UUID.randomUUID().toString();
        logger.error("存储读取异常 traceId={}, reason={}, path={}", traceId, error.getReason(), error.getPath(), error);
        return errorResponse(HttpStatus.INTERNAL_SERVER_ERROR, error.getMessage(),
                Map.of("traceId", traceId, "storageError", error.getReason().name()));
    }

    /** 旧页面请求已替换的静态资源时也返回普通 404，并避免缓存该结果。 */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<HashMap<String, Object>> handleNoResourceFound(NoResourceFoundException e,
                                                                          HttpServletResponse response) {
        logger.debug("静态资源不存在: {}", e.getResourcePath());
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        return errorResponse(HttpStatus.NOT_FOUND, "静态资源不存在");
    }

    /**
     * 处理所有未被具体 handler 覆盖的异常，返回 500 错误。
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<HashMap<String, Object>> handleException(Exception e) {
        return internalError("服务器内部错误，请稍后重试", e);
    }

    private ResponseEntity<HashMap<String, Object>> internalError(String message, Exception error) {
        String traceId = UUID.randomUUID().toString();
        logger.error("请求处理失败 traceId={}", traceId, error);
        return errorResponse(HttpStatus.INTERNAL_SERVER_ERROR, message, Map.of("traceId", traceId));
    }

    @ExceptionHandler(AsyncRequestNotUsableException.class)
    public ResponseEntity<Void> handleAsyncRequestNotUsable(AsyncRequestNotUsableException e) {
        logger.warn("客户端连接已断开: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.NO_CONTENT).build();
    }

    @ExceptionHandler(HttpMessageNotWritableException.class)
    public ResponseEntity<Void> handleHttpMessageNotWritable(HttpMessageNotWritableException e) {
        logger.warn("响应写出失败: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
    }
}
