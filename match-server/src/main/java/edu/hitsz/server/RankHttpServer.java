package edu.hitsz.server;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * 云排行榜的 HTTP 接口。
 *
 * GET  /rank?difficulty=普通   查询榜单
 * POST /rank  name=..&score=..&difficulty=..   上传成绩
 */
public final class RankHttpServer {
    public static final int PORT = 8080;

    public static void start() throws IOException {
        HttpServer server = HttpServer.create(
                new InetSocketAddress("0.0.0.0", PORT), 0);
        server.createContext("/rank", RankHttpServer::handle);
        server.setExecutor(Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "cloud-rank");
            thread.setDaemon(true);
            return thread;
        }));
        server.start();
        System.out.println("Cloud rank listening on :" + PORT);
    }

    private static void handle(HttpExchange exchange) throws IOException {
        try {
            String method = exchange.getRequestMethod();
            if ("OPTIONS".equals(method)) {
                respond(exchange, 204, "");
            } else if ("POST".equals(method)) {
                handlePost(exchange);
            } else {
                handleGet(exchange);
            }
        } catch (RuntimeException e) {
            System.out.println("Cloud rank request failed: " + e.getMessage());
            respond(exchange, 500, "{\"ok\":false}");
        } finally {
            exchange.close();
        }
    }

    private static void handleGet(HttpExchange exchange) throws IOException {
        Map<String, String> query = parseForm(
                exchange.getRequestURI().getRawQuery());
        String difficulty = query.getOrDefault("difficulty", "普通");
        List<RankStore.Entry> entries = RankStore.top(difficulty);

        StringBuilder json = new StringBuilder("{\"items\":[");
        for (int i = 0; i < entries.size(); i++) {
            RankStore.Entry entry = entries.get(i);
            if (i > 0) {
                json.append(',');
            }
            json.append("{\"name\":\"").append(escape(entry.name))
                    .append("\",\"score\":").append(entry.score)
                    .append(",\"time\":\"").append(escape(entry.time))
                    .append("\"}");
        }
        json.append("]}");
        respond(exchange, 200, json.toString());
    }

    private static void handlePost(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(),
                StandardCharsets.UTF_8);
        Map<String, String> form = parseForm(body);
        String difficulty = form.getOrDefault("difficulty", "普通");
        String name = form.getOrDefault("name", "Player");
        int score;
        try {
            score = Integer.parseInt(form.getOrDefault("score", "0"));
        } catch (NumberFormatException e) {
            respond(exchange, 400, "{\"ok\":false}");
            return;
        }
        RankStore.add(difficulty, name, score);
        respond(exchange, 200, "{\"ok\":true}");
    }

    private static Map<String, String> parseForm(String raw) {
        Map<String, String> result = new HashMap<>();
        if (raw == null || raw.isEmpty()) {
            return result;
        }
        for (String pair : raw.split("&")) {
            int index = pair.indexOf('=');
            if (index <= 0) {
                continue;
            }
            String key = decode(pair.substring(0, index));
            String value = decode(pair.substring(index + 1));
            result.put(key, value);
        }
        return result;
    }

    private static String decode(String value) {
        try {
            return URLDecoder.decode(value, "UTF-8");
        } catch (Exception e) {
            return value;
        }
    }

    private static String escape(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static void respond(HttpExchange exchange, int status, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type",
                "application/json; charset=utf-8");
        exchange.getResponseHeaders().add("Access-Control-Allow-Origin", "*");
        exchange.getResponseHeaders().add("Access-Control-Allow-Methods",
                "GET, POST, OPTIONS");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        }
    }

    private RankHttpServer() {
    }
}
