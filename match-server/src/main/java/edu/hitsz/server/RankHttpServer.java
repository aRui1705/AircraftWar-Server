package edu.hitsz.server;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.sql.SQLException;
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

    public static void start(boolean lanHttpAccounts) throws IOException {
        try {
            RankStore.initialize();
            AccountStore.initialize();
        } catch (SQLException e) {
            throw new IOException("Could not initialize account and leaderboard storage", e);
        }
        HttpServer ranking = HttpServer.create(new InetSocketAddress("0.0.0.0", PORT), 32);
        HttpServer accounts;
        try {
            // The HTTPS reverse proxy is the only public entry for credentials and score writes.
            accounts = HttpServer.create(new InetSocketAddress("127.0.0.1", 8081), 32);
        } catch (IOException e) {
            ranking.stop(0);
            throw e;
        }
        ranking.createContext("/rank", exchange ->
                handle(exchange, lanHttpAccounts && isLocalPeer(exchange)));
        ranking.createContext("/coins", exchange ->
                handleCoins(exchange, lanHttpAccounts && isLocalPeer(exchange)));
        if (lanHttpAccounts) {
            ranking.createContext("/accounts", exchange -> handle(exchange, isLocalPeer(exchange)));
            ranking.createContext("/sessions", exchange -> handle(exchange, isLocalPeer(exchange)));
            // Limit concurrent password hashing on the local HTTP listener.
            ranking.setExecutor(Executors.newFixedThreadPool(4));
            System.out.println("Local HTTP accounts available on port " + PORT);
        }
        accounts.createContext("/rank", exchange -> handle(exchange, true));
        accounts.createContext("/accounts", exchange -> handle(exchange, true));
        accounts.createContext("/sessions", exchange -> handle(exchange, true));
        accounts.createContext("/coins", exchange -> handleCoins(exchange, true));
        accounts.setExecutor(Executors.newFixedThreadPool(4));
        ranking.start();
        accounts.start();
        System.out.println("Cloud rank :8080, HTTPS proxy upstream 127.0.0.1:8081");
    }

    private static boolean isLocalPeer(HttpExchange exchange) {
        java.net.InetAddress address = exchange.getRemoteAddress().getAddress();
        return address.isLoopbackAddress() || address.isSiteLocalAddress();
    }

    private static void handle(HttpExchange exchange, boolean accountRoutes) throws IOException {
        try {
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            if ("/rank".equals(path) && "GET".equals(method)) {
                handleGet(exchange);
            } else if (accountRoutes && "/rank".equals(path) && "POST".equals(method)) {
                handlePost(exchange);
            } else if (accountRoutes && ("/accounts".equals(path) || "/sessions".equals(path))) {
                handleAccount(exchange, path, method);
            } else {
                respond(exchange, 405, "{\"ok\":false}");
            }
        } catch (SQLException | GeneralSecurityException e) {
            System.err.println("Account or leaderboard storage failure: " + e.getClass().getSimpleName());
            respond(exchange, 500, "{\"ok\":false}");
        } finally {
            exchange.close();
        }
    }

    /**
     * 账号金币接口。
     *
     * GET  /coins            查询余额
     * POST /coins/earn       结算奖励  amount=..
     * POST /coins/spend      商城扣费  amount=..
     */
    private static void handleCoins(HttpExchange exchange, boolean enabled)
            throws IOException {
        try {
            if (!enabled) {
                respond(exchange, 403, "{}");
                return;
            }
            long accountId = authenticate(exchange);
            if (accountId == 0) {
                respond(exchange, 401, "{}");
                return;
            }
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();

            if ("GET".equals(method)) {
                respond(exchange, 200,
                        "{\"coins\":" + AccountStore.coins(accountId) + "}");
                return;
            }
            if (!"POST".equals(method)) {
                respond(exchange, 405, "{}");
                return;
            }

            Map<String, String> form = readForm(exchange);
            if (form == null) {
                return;
            }
            int amount;
            try {
                amount = Integer.parseInt(form.getOrDefault("amount", ""));
            } catch (NumberFormatException e) {
                respond(exchange, 400, "{}");
                return;
            }
            if (amount <= 0 || amount > 100000) {
                respond(exchange, 400, "{}");
                return;
            }

            if (path.endsWith("/earn")) {
                int total = AccountStore.addCoins(accountId, amount);
                respond(exchange, 200, "{\"coins\":" + total + "}");
            } else if (path.endsWith("/spend")) {
                boolean ok = AccountStore.spendCoins(accountId, amount);
                respond(exchange, ok ? 200 : 409,
                        "{\"ok\":" + ok + ",\"coins\":"
                                + AccountStore.coins(accountId) + "}");
            } else {
                respond(exchange, 404, "{}");
            }
        } catch (SQLException | GeneralSecurityException e) {
            System.err.println("Coin storage failure: " + e.getClass().getSimpleName());
            respond(exchange, 500, "{}");
        } finally {
            exchange.close();
        }
    }

    private static void handleAccount(HttpExchange exchange, String path, String method)
            throws IOException, SQLException, GeneralSecurityException {
        if ("/sessions".equals(path) && "DELETE".equals(method)) {
            AccountStore.revoke(exchange.getRequestHeaders().getFirst("Authorization"));
            respond(exchange, 204, "");
            return;
        }
        if ("/sessions".equals(path) && "GET".equals(method)) {
            long id = authenticate(exchange);
            respond(exchange, id == 0 ? 401 : 200, "{\"accountId\":" + id + "}");
            return;
        }
        if (!"POST".equals(method)) {
            respond(exchange, 405, "{}");
            return;
        }
        Map<String, String> form = readForm(exchange);
        if (form == null) return;
        String username = form.getOrDefault("username", "");
        String password = form.getOrDefault("password", "");
        if (!username.matches("[a-zA-Z0-9_]{3,32}") || password.length() < 8 || password.length() > 128) {
            respond(exchange, 400, "{}");
            return;
        }
        boolean register = "/accounts".equals(path);
        AccountStore.Session session = register ? AccountStore.register(username, password)
                : AccountStore.login(username, password);
        if (session == null) {
            respond(exchange, register ? 409 : 401, "{}");
            return;
        }
        respond(exchange, register ? 201 : 200, "{\"accountId\":" + session.accountId
                + ",\"token\":\"" + session.token + "\"}");
    }

    private static long authenticate(HttpExchange exchange) throws SQLException, GeneralSecurityException {
        return AccountStore.authenticate(exchange.getRequestHeaders().getFirst("Authorization"));
    }

    private static Map<String, String> readForm(HttpExchange exchange) throws IOException {
        byte[] body = exchange.getRequestBody().readNBytes(4097);
        if (body.length > 4096) {
            respond(exchange, 413, "{}");
            return null;
        }
        return parseForm(new String(body, StandardCharsets.UTF_8));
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
                    .append(",\"time\":\"").append(escape(entry.time)).append('"');
            if (entry.account != null) {
                json.append(",\"account\":\"").append(escape(entry.account)).append('"');
            }
            json.append('}');
        }
        json.append("]}");
        respond(exchange, 200, json.toString());
    }

    private static void handlePost(HttpExchange exchange)
            throws IOException, SQLException, GeneralSecurityException {
        long accountId = authenticate(exchange);
        if (accountId == 0) {
            respond(exchange, 401, "{}");
            return;
        }
        Map<String, String> form = readForm(exchange);
        if (form == null) return;
        String difficulty = form.getOrDefault("difficulty", "");
        String recordId = form.getOrDefault("recordId", "");
        int score;
        try {
            score = Integer.parseInt(form.getOrDefault("score", ""));
        } catch (NumberFormatException e) {
            respond(exchange, 400, "{}");
            return;
        }
        if (score < 0 || !List.of("简单", "普通", "困难").contains(difficulty)
                || !recordId.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")) {
            respond(exchange, 400, "{}");
            return;
        }
        RankStore.add(difficulty, form.get("name"), score, accountId, recordId);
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
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().add("Content-Type",
                "application/json; charset=utf-8");
        exchange.getResponseHeaders().add("Access-Control-Allow-Origin", "*");
        exchange.getResponseHeaders().add("Access-Control-Allow-Methods",
                "GET, POST, DELETE, OPTIONS");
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
