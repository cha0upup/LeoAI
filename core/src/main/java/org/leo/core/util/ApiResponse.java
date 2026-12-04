package org.leo.core.util;

import java.util.HashMap;

/** 统一 API 响应；没有数据时省略 data，调用方可追加接口专用字段。 */
public final class ApiResponse {

    private ApiResponse() {
    }

    public static final String CODE_FIELD = "code";
    public static final int CODE_SUCCESS = 200;
    public static final int CODE_BAD_REQUEST = 400;
    public static final int CODE_UNAUTHORIZED = 401;
    public static final int CODE_FORBIDDEN = 403;
    public static final int CODE_NOT_FOUND = 404;
    public static final int CODE_CONFLICT = 409;
    public static final int CODE_ERROR = 500;

    public static HashMap<String, Object> success() {
        return success(null);
    }

    public static HashMap<String, Object> success(Object data) {
        return success(null, data);
    }

    public static HashMap<String, Object> success(String message, Object data) {
        return createResponse(CODE_SUCCESS, message != null ? message : "success", data);
    }

    public static HashMap<String, Object> error(int code, String message) {
        return createResponse(code, message != null ? message : "error", null);
    }

    public static HashMap<String, Object> error(String message) {
        return error(CODE_ERROR, message);
    }

    public static HashMap<String, Object> badRequest(String message) {
        return error(CODE_BAD_REQUEST, message);
    }

    public static HashMap<String, Object> unauthorized(String message) {
        return error(CODE_UNAUTHORIZED, message);
    }

    public static HashMap<String, Object> forbidden(String message) {
        return error(CODE_FORBIDDEN, message);
    }

    public static HashMap<String, Object> notFound(String message) {
        return error(CODE_NOT_FOUND, message);
    }

    public static HashMap<String, Object> conflict(String message) {
        return error(CODE_CONFLICT, message);
    }

    private static HashMap<String, Object> createResponse(int code, String message, Object data) {
        HashMap<String, Object> result = new HashMap<>();
        result.put(CODE_FIELD, code);
        result.put("msg", message);
        if (data != null) result.put("data", data);
        return result;
    }
}
