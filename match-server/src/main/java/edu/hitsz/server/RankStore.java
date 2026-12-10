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
    static final String URL = "jdbc:sqlite:cloud-rank.db";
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
        final String account;
        final int score;
        final String time;

        Entry(String name, String account, int score, String time) {
            this.name = name;
            this.account = account;
            this.score = score;
            this.time = time;
        }
    }

    /** 追加一条成绩。 */
    static synchronized void add(String difficulty, String name, int score, long accountId,
                                 String recordId) throws SQLException {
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

        String sql = "INSERT INTO cloud_rank(difficulty, name, score, time, account_id, record_id)"
                + " VALUES(?, ?, ?, ?, ?, ?) ON CONFLICT(account_id, record_id) DO NOTHING";
        try (PreparedStatement statement =
                     open().prepareStatement(sql)) {
            statement.setString(1, difficulty);
            statement.setString(2, safeName);
            statement.setInt(3, score);
            statement.setString(4, LocalDateTime.now().format(TIME));
            statement.setLong(5, accountId);
            statement.setString(6, recordId);
            statement.executeUpdate();
        }
    }

    /** 按分数倒序取某个难度的前 N 条。 */
    static synchronized List<Entry> top(String difficulty) {
        List<Entry> result = new ArrayList<>();
        String sql = "SELECT r.name, a.username, r.score, r.time FROM cloud_rank r"
                + " LEFT JOIN accounts a ON r.account_id = a.id"
                + " WHERE r.difficulty = ? ORDER BY r.score DESC, r.time ASC LIMIT " + LIMIT;
        try (PreparedStatement statement = open().prepareStatement(sql)) {
            statement.setString(1, difficulty);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    result.add(new Entry(
                            rows.getString("name"),
                            rows.getString("username"),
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
            try (Connection db = DriverManager.getConnection(URL);
                 Statement statement = db.createStatement()) {
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS cloud_rank ("
                        + "id INTEGER PRIMARY KEY AUTOINCREMENT, difficulty TEXT NOT NULL,"
                        + "name TEXT NOT NULL, score INTEGER NOT NULL, time TEXT NOT NULL)");
                boolean hasOwner = false;
                boolean hasRecordId = false;
                try (ResultSet columns = statement.executeQuery("PRAGMA table_info(cloud_rank)")) {
                    while (columns.next()) {
                        String name = columns.getString("name");
                        hasOwner |= "account_id".equals(name);
                        hasRecordId |= "record_id".equals(name);
                    }
                }
                if (!hasOwner) statement.executeUpdate("ALTER TABLE cloud_rank ADD COLUMN account_id INTEGER");
                if (!hasRecordId) statement.executeUpdate("ALTER TABLE cloud_rank ADD COLUMN record_id TEXT");
                statement.executeUpdate("CREATE UNIQUE INDEX IF NOT EXISTS idx_rank_record"
                        + " ON cloud_rank(account_id, record_id)");
                statement.executeUpdate("CREATE INDEX IF NOT EXISTS idx_rank_difficulty_score"
                        + " ON cloud_rank(difficulty, score DESC)");
            }
            connection = DriverManager.getConnection(URL);
        }
        return connection;
    }

    static synchronized void initialize() throws SQLException {
        open();
    }

    private RankStore() {
    }
}
