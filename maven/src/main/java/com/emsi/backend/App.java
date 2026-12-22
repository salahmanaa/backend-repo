package com.emsi.backend;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class App {

    private static final Pattern TITLE_PATTERN =
            Pattern.compile("\"title\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"");

    private static String dbUrl;
    private static String dbUser;
    private static String dbPassword;
    private static String appVersion;
    private static volatile boolean schemaReady = false;

    public static void main(String[] args) throws IOException {
        int port = Integer.parseInt(env("PORT", "8080"));
        String dbHost = env("DB_HOST", "db");
        String dbPort = env("DB_PORT", "5432");
        String dbName = env("DB_NAME", "tp_devops");
        dbUser = env("DB_USER", "postgres");
        dbPassword = env("DB_PASSWORD", "postgres");
        appVersion = env("APP_VERSION", "1.0.0");
        dbUrl = "jdbc:postgresql://" + dbHost + ":" + dbPort + "/" + dbName;

        tryInitSchema();

        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/api/health", App::handleHealth);
        server.createContext("/api/info", App::handleInfo);
        server.createContext("/api/tasks", App::handleTasks);
        server.setExecutor(Executors.newFixedThreadPool(8));
        server.start();

        System.out.println("[backend] Server started on port " + port + " (version " + appVersion + ")");
    }

    private static String env(String key, String fallback) {
        String value = System.getenv(key);
        return (value == null || value.trim().isEmpty()) ? fallback : value.trim();
    }

    private static Connection getConnection() throws SQLException {
        return DriverManager.getConnection(dbUrl, dbUser, dbPassword);
    }

    private static synchronized void tryInitSchema() {
        if (schemaReady) {
            return;
        }
        try (Connection conn = getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute(
                    "CREATE TABLE IF NOT EXISTS tasks (" +
                            "id SERIAL PRIMARY KEY, " +
                            "title VARCHAR(255) NOT NULL, " +
                            "done BOOLEAN NOT NULL DEFAULT FALSE, " +
                            "created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP" +
                            ")"
            );
            try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM tasks")) {
                if (rs.next() && rs.getInt(1) == 0) {
                    String[] defaults = new String[] {
                            "Construire l'artifact Maven (mvn clean verify)",
                            "Créer les images Docker multi-stage",
                            "Publier les images versionnées sur Docker Hub",
                            "Orchestrer frontend, backend et PostgreSQL via docker-compose"
                    };
                    try (PreparedStatement ps = conn.prepareStatement(
                            "INSERT INTO tasks (title, done) VALUES (?, ?)")) {
                        for (int i = 0; i < defaults.length; i++) {
                            ps.setString(1, defaults[i]);
                            ps.setBoolean(2, i < 2);
                            ps.addBatch();
                        }
                        ps.executeBatch();
                    }
                }
            }
            schemaReady = true;
            System.out.println("[backend] Database schema ready.");
        } catch (SQLException ex) {
            System.err.println("[backend] Database not ready yet: " + ex.getMessage());
        }
    }

    private static boolean isDbConnected() {
        try (Connection conn = getConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT 1")) {
            return rs.next();
        } catch (SQLException ex) {
            return false;
        }
    }

    private static void handleHealth(HttpExchange exchange) throws IOException {
        if (handleCors(exchange)) {
            return;
        }
        boolean dbOk = isDbConnected();
        if (dbOk && !schemaReady) {
            tryInitSchema();
        }
        String body = buildHealthJson(dbOk, Instant.now().toString());
        sendJson(exchange, dbOk ? 200 : 503, body);
    }

    private static void handleInfo(HttpExchange exchange) throws IOException {
        if (handleCors(exchange)) {
            return;
        }
        boolean dbOk = isDbConnected();
        int taskCount = 0;
        int doneCount = 0;
        if (dbOk) {
            tryInitSchema();
            try (Connection conn = getConnection();
                 Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery(
                         "SELECT COUNT(*), SUM(CASE WHEN done THEN 1 ELSE 0 END) FROM tasks")) {
                if (rs.next()) {
                    taskCount = rs.getInt(1);
                    doneCount = rs.getInt(2);
                }
            } catch (SQLException ex) {
                dbOk = false;
            }
        }
        String hostname = resolveHostname();
        String json = "{"
                + "\"service\":\"backend\","
                + "\"version\":\"" + escapeJson(appVersion) + "\","
                + "\"hostname\":\"" + escapeJson(hostname) + "\","
                + "\"javaVersion\":\"" + escapeJson(System.getProperty("java.version")) + "\","
                + "\"database\":\"" + (dbOk ? "connected" : "disconnected") + "\","
                + "\"totalTasks\":" + taskCount + ","
                + "\"doneTasks\":" + doneCount + ","
                + "\"timestamp\":\"" + escapeJson(Instant.now().toString()) + "\""
                + "}";
        sendJson(exchange, 200, json);
    }

    private static void handleTasks(HttpExchange exchange) throws IOException {
        if (handleCors(exchange)) {
            return;
        }
        tryInitSchema();
        String method = exchange.getRequestMethod().toUpperCase();
        String path = exchange.getRequestURI().getPath();

        if ("GET".equals(method) && "/api/tasks".equals(path)) {
            listTasks(exchange);
            return;
        }
        if ("POST".equals(method) && "/api/tasks".equals(path)) {
            createTask(exchange);
            return;
        }
        if (path.matches("^/api/tasks/\\d+/toggle$") && ("POST".equals(method) || "PATCH".equals(method))) {
            int id = Integer.parseInt(path.split("/")[3]);
            toggleTask(exchange, id);
            return;
        }
        if (path.matches("^/api/tasks/\\d+$") && "DELETE".equals(method)) {
            int id = Integer.parseInt(path.split("/")[3]);
            deleteTask(exchange, id);
            return;
        }

        sendJson(exchange, 404, "{\"error\":\"Not found\"}");
    }

    private static void listTasks(HttpExchange exchange) throws IOException {
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT id, title, done, created_at FROM tasks ORDER BY id ASC");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                if (!first) {
                    sb.append(",");
                }
                first = false;
                sb.append("{")
                        .append("\"id\":").append(rs.getInt("id")).append(",")
                        .append("\"title\":\"").append(escapeJson(rs.getString("title"))).append("\",")
                        .append("\"done\":").append(rs.getBoolean("done")).append(",")
                        .append("\"createdAt\":\"").append(escapeJson(String.valueOf(rs.getTimestamp("created_at")))).append("\"")
                        .append("}");
            }
            sb.append("]");
            sendJson(exchange, 200, sb.toString());
        } catch (SQLException ex) {
            sendJson(exchange, 503, "{\"error\":\"" + escapeJson(ex.getMessage()) + "\"}");
        }
    }

    private static void createTask(HttpExchange exchange) throws IOException {
        String body = readBody(exchange.getRequestBody());
        String title = extractTitle(body);
        if (title == null || title.trim().isEmpty()) {
            sendJson(exchange, 400, "{\"error\":\"Le champ 'title' est obligatoire\"}");
            return;
        }
        title = title.trim();
        if (title.length() > 255) {
            title = title.substring(0, 255);
        }
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "INSERT INTO tasks (title, done) VALUES (?, FALSE) RETURNING id, title, done, created_at")) {
            ps.setString(1, title);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    String json = "{"
                            + "\"id\":" + rs.getInt("id") + ","
                            + "\"title\":\"" + escapeJson(rs.getString("title")) + "\","
                            + "\"done\":" + rs.getBoolean("done") + ","
                            + "\"createdAt\":\"" + escapeJson(String.valueOf(rs.getTimestamp("created_at"))) + "\""
                            + "}";
                    sendJson(exchange, 201, json);
                } else {
                    sendJson(exchange, 500, "{\"error\":\"Insertion failed\"}");
                }
            }
        } catch (SQLException ex) {
            sendJson(exchange, 503, "{\"error\":\"" + escapeJson(ex.getMessage()) + "\"}");
        }
    }

    private static void toggleTask(HttpExchange exchange, int id) throws IOException {
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "UPDATE tasks SET done = NOT done WHERE id = ? RETURNING id, title, done, created_at")) {
            ps.setInt(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    String json = "{"
                            + "\"id\":" + rs.getInt("id") + ","
                            + "\"title\":\"" + escapeJson(rs.getString("title")) + "\","
                            + "\"done\":" + rs.getBoolean("done") + ","
                            + "\"createdAt\":\"" + escapeJson(String.valueOf(rs.getTimestamp("created_at"))) + "\""
                            + "}";
                    sendJson(exchange, 200, json);
                } else {
                    sendJson(exchange, 404, "{\"error\":\"Task not found\"}");
                }
            }
        } catch (SQLException ex) {
            sendJson(exchange, 503, "{\"error\":\"" + escapeJson(ex.getMessage()) + "\"}");
        }
    }

    private static void deleteTask(HttpExchange exchange, int id) throws IOException {
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM tasks WHERE id = ?")) {
            ps.setInt(1, id);
            int affected = ps.executeUpdate();
            if (affected > 0) {
                sendJson(exchange, 200, "{\"deleted\":true,\"id\":" + id + "}");
            } else {
                sendJson(exchange, 404, "{\"error\":\"Task not found\"}");
            }
        } catch (SQLException ex) {
            sendJson(exchange, 503, "{\"error\":\"" + escapeJson(ex.getMessage()) + "\"}");
        }
    }

    public static String buildHealthJson(boolean dbConnected, String timestamp) {
        return "{"
                + "\"status\":\"" + (dbConnected ? "UP" : "DEGRADED") + "\","
                + "\"service\":\"backend\","
                + "\"db\":\"" + (dbConnected ? "connected" : "disconnected") + "\","
                + "\"timestamp\":\"" + escapeJson(timestamp) + "\""
                + "}";
    }

    public static String extractTitle(String json) {
        if (json == null) {
            return null;
        }
        Matcher matcher = TITLE_PATTERN.matcher(json);
        if (!matcher.find()) {
            return null;
        }
        return unescapeJson(matcher.group(1));
    }

    public static String escapeJson(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\': sb.append("\\\\"); break;
                case '"': sb.append("\\\""); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }

    private static String unescapeJson(String value) {
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\' && i + 1 < value.length()) {
                char next = value.charAt(++i);
                switch (next) {
                    case '"': sb.append('"'); break;
                    case '\\': sb.append('\\'); break;
                    case '/': sb.append('/'); break;
                    case 'b': sb.append('\b'); break;
                    case 'f': sb.append('\f'); break;
                    case 'n': sb.append('\n'); break;
                    case 'r': sb.append('\r'); break;
                    case 't': sb.append('\t'); break;
                    case 'u':
                        if (i + 4 < value.length()) {
                            String hex = value.substring(i + 1, i + 5);
                            try {
                                sb.append((char) Integer.parseInt(hex, 16));
                                i += 4;
                            } catch (NumberFormatException ex) {
                                sb.append("\\u").append(hex);
                                i += 4;
                            }
                        }
                        break;
                    default:
                        sb.append(next);
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String readBody(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[1024];
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String resolveHostname() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception ex) {
            return "unknown";
        }
    }

    private static boolean handleCors(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        exchange.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, PATCH, DELETE, OPTIONS");
        exchange.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type");
        if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
            return true;
        }
        return false;
    }

    private static void sendJson(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }
}
