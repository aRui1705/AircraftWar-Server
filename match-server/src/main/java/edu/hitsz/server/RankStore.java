package edu.hitsz.server;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 云排行榜的服务端存储，使用 SQLite。
 *
 * 数据库文件：工作目录下的 cloud-rank.db
 * 表结构：cloud_rank(id, difficulty, name, score, time)
 */
final class RankStore {
    private static final String URL = "jdbc:sqlite:cloud-rank.db";
    private static final int LIMIT = 50;
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    private static Connection connection;

    static {
        try {
            Class.forName("org.sqlite.JDBC");
        } catch (ClassNotFoundException ignored) {
            System.out.println("SQLite JDBC driver not found");
        }
    }

    static final class Entry {
        final String name;
        final int score;
        final String time;

        Entry(String name, int score, String time) {
            this.name = name;
            this.score = score;
            this.time = time;
        }
    }

    /** 追加一条成绩。 */
    static synchronized void add(String difficulty, String name, int score) {
        String safeName = name == null ? "" : name
                .replace("\t", " ")
                .replace("\r", " ")
                .replace("\n", " ")
                .trim();
        if (safeName.isEmpty()) {
            safeName = "Player";
        }
        if (safeName.length() > 24) {
            safeName = safeName.substring(0, 24);
        }

        String sql = "INSERT INTO cloud_rank(difficulty, name, score, time)"
                + " VALUES(?, ?, ?, ?)";
        try (PreparedStatement statement =
                     open().prepareStatement(sql)) {
            statement.setString(1, difficulty);
            statement.setString(2, safeName);
            statement.setInt(3, score);
            statement.setString(4, LocalDateTime.now().format(TIME));
            statement.executeUpdate();
        } catch (SQLException e) {
            System.out.println("Save cloud score failed: " + e.getMessage());
        }
    }

    /** 按分数倒序取某个难度的前 N 条。 */
    static synchronized List<Entry> top(String difficulty) {
        List<Entry> result = new ArrayList<>();
        String sql = "SELECT name, score, time FROM cloud_rank"
                + " WHERE difficulty = ? ORDER BY score DESC, time ASC LIMIT " + LIMIT;
        try (PreparedStatement statement = open().prepareStatement(sql)) {
            statement.setString(1, difficulty);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    result.add(new Entry(
                            rows.getString("name"),
                            rows.getInt("score"),
                            rows.getString("time")));
                }
            }
        } catch (SQLException e) {
            System.out.println("Read cloud score failed: " + e.getMessage());
        }
        return result;
    }

    /** 懒加载连接并保证表存在。 */
    private static Connection open() throws SQLException {
        if (connection == null || connection.isClosed()) {
            connection = DriverManager.getConnection(URL);
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate(
                        "CREATE TABLE IF NOT EXISTS cloud_rank ("
                                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                                + "difficulty TEXT NOT NULL,"
                                + "name TEXT NOT NULL,"
                                + "score INTEGER NOT NULL,"
                                + "time TEXT NOT NULL)");
                statement.executeUpdate(
                        "CREATE INDEX IF NOT EXISTS idx_rank_difficulty_score"
                                + " ON cloud_rank(difficulty, score DESC)");
            }
        }
        return connection;
    }

    private RankStore() {
    }
}
