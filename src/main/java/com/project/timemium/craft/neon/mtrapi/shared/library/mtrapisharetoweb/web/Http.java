package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.web;

import com.google.gson.JsonObject;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * HTTP 收发的小工具：统一响应结构、统一 CORS、统一参数解析。
 */
public final class Http {

    public static final String CONTENT_TYPE_JSON = "application/json; charset=utf-8";

    private Http() {
    }

    /** GET /api/v1/xxx?a=1&b=2 → {a=1, b=2}，重复参数取第一个。 */
    public static Map<String, String> query(HttpExchange exchange) {
        final Map<String, String> params = new LinkedHashMap<>();
        final String rawQuery = exchange.getRequestURI().getRawQuery();
        if (rawQuery == null || rawQuery.isEmpty()) {
            return params;
        }
        for (String pair : rawQuery.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            final int index = pair.indexOf('=');
            final String key = decode(index < 0 ? pair : pair.substring(0, index));
            final String value = index < 0 ? "" : decode(pair.substring(index + 1));
            params.putIfAbsent(key, value);
        }
        return params;
    }

    private static String decode(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException exception) {
            return value;
        }
    }

    public static String str(Map<String, String> params, String name, String def) {
        final String value = params.get(name);
        return value == null || value.isEmpty() ? def : value;
    }

    public static int intParam(Map<String, String> params, String name, int def, int min, int max) {
        final String value = params.get(name);
        if (value == null || value.isEmpty()) {
            return def;
        }
        try {
            final int parsed = Integer.parseInt(value.trim());
            return Math.max(min, Math.min(max, parsed));
        } catch (NumberFormatException exception) {
            throw ApiException.badRequest("参数 " + name + " 需要是整数");
        }
    }

    public static long longParam(Map<String, String> params, String name, long def) {
        final String value = params.get(name);
        if (value == null || value.isEmpty()) {
            return def;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException exception) {
            throw ApiException.badRequest("参数 " + name + " 需要是长整数");
        }
    }

    public static boolean boolParam(Map<String, String> params, String name, boolean def) {
        final String value = params.get(name);
        if (value == null || value.isEmpty()) {
            return def;
        }
        return "1".equals(value) || "true".equalsIgnoreCase(value) || "yes".equalsIgnoreCase(value);
    }

    public static void cors(HttpExchange exchange, boolean allow) {
        if (!allow) {
            return;
        }
        final Headers headers = exchange.getResponseHeaders();
        headers.set("Access-Control-Allow-Origin", "*");
        headers.set("Access-Control-Allow-Methods", "GET, OPTIONS");
        headers.set("Access-Control-Allow-Headers", "Content-Type, X-Api-Token");
        headers.set("Access-Control-Max-Age", "86400");
    }

    public static void ok(HttpExchange exchange, Object data) throws IOException {
        final JsonObject root = new JsonObject();
        root.addProperty("ok", true);
        root.addProperty("serverTime", System.currentTimeMillis());
        root.add("data", Json.GSON.toJsonTree(data));
        send(exchange, 200, root);
    }

    public static void error(HttpExchange exchange, int status, String code, String message) throws IOException {
        final JsonObject error = new JsonObject();
        error.addProperty("code", code);
        error.addProperty("message", message);
        final JsonObject root = new JsonObject();
        root.addProperty("ok", false);
        root.addProperty("serverTime", System.currentTimeMillis());
        root.add("error", error);
        send(exchange, status, root);
    }

    public static void send(HttpExchange exchange, int status, JsonObject body) throws IOException {
        final byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
        final Headers headers = exchange.getResponseHeaders();
        headers.set("Content-Type", CONTENT_TYPE_JSON);
        headers.set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    /**
     * 直接写出已经序列化好的 JSON 字节，用于聚合帧这类周期性重建的响应。
     * <p>
     * 附带 {@code X-Data-Generated-At} 与 {@code X-Data-Age-Millis}，客户端不看 body 也能知道
     * 这帧是多久以前生成的；{@code max-age} 与刷新间隔对齐，前置代理不会把旧帧缓存太久。
     */
    public static void sendBytes(HttpExchange exchange, byte[] body, long generatedAt,
                                 int maxAgeSeconds, long ageMillis) throws IOException {
        final Headers headers = exchange.getResponseHeaders();
        headers.set("Content-Type", CONTENT_TYPE_JSON);
        headers.set("Cache-Control", "public, max-age=" + Math.max(1, maxAgeSeconds));
        headers.set("X-Data-Generated-At", String.valueOf(generatedAt));
        headers.set("X-Data-Age-Millis", String.valueOf(ageMillis));
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(body);
        }
    }
}
