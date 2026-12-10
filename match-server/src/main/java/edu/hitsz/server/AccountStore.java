package edu.hitsz.server;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Base64;
import java.util.Locale;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

final class AccountStore {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final long SESSION_SECONDS = 30L * 24 * 60 * 60;
    private static final byte[] UNKNOWN_ACCOUNT_SALT = new byte[16];

    static final class Session {
        final long accountId;
        final String token;

        Session(long accountId, String token) {
            this.accountId = accountId;
            this.token = token;
        }
    }

    static Session register(String username, String password) throws SQLException, GeneralSecurityException {
        username = username.toLowerCase(Locale.ROOT);
        byte[] salt = randomBytes(16);
        byte[] hash = passwordHash(password, salt);
        try (Connection db = open();
             PreparedStatement insert = db.prepareStatement(
                     "INSERT INTO accounts(username, salt, password_hash) VALUES(?,?,?) ON CONFLICT(username) DO NOTHING")) {
            db.setAutoCommit(false);
            insert.setString(1, username);
            insert.setBytes(2, salt);
            insert.setBytes(3, hash);
            if (insert.executeUpdate() == 0) {
                db.rollback();
                return null;
            }
            long id;
            try (Statement query = db.createStatement();
                 ResultSet row = query.executeQuery("SELECT last_insert_rowid()")) {
                row.next();
                id = row.getLong(1);
            }
            Session session = createSession(db, id);
            db.commit();
            return session;
        }
    }

    static Session login(String username, String password) throws SQLException, GeneralSecurityException {
        try (Connection db = open()) {
            long id = 0;
            byte[] salt = UNKNOWN_ACCOUNT_SALT;
            byte[] expected = new byte[32];
            try (PreparedStatement query = db.prepareStatement(
                    "SELECT id, salt, password_hash FROM accounts WHERE username=?")) {
                query.setString(1, username.toLowerCase(Locale.ROOT));
                try (ResultSet row = query.executeQuery()) {
                    if (row.next()) {
                        id = row.getLong(1);
                        salt = row.getBytes(2);
                        expected = row.getBytes(3);
                    }
                }
            }
            boolean matches = MessageDigest.isEqual(expected, passwordHash(password, salt));
            return id != 0 && matches ? createSession(db, id) : null;
        }
    }

    static long authenticate(String authorization) throws SQLException, GeneralSecurityException {
        if (!isBearerToken(authorization)) {
            return 0;
        }
        try (Connection db = open();
             PreparedStatement query = db.prepareStatement(
                     "SELECT account_id FROM account_sessions WHERE token_hash=? AND expires_at>?")) {
            query.setBytes(1, tokenHash(authorization.substring(7)));
            query.setLong(2, System.currentTimeMillis() / 1000);
            try (ResultSet row = query.executeQuery()) {
                return row.next() ? row.getLong(1) : 0;
            }
        }
    }

    static void revoke(String authorization) throws SQLException, GeneralSecurityException {
        if (!isBearerToken(authorization)) return;
        try (Connection db = open();
             PreparedStatement delete = db.prepareStatement("DELETE FROM account_sessions WHERE token_hash=?")) {
            delete.setBytes(1, tokenHash(authorization.substring(7)));
            delete.executeUpdate();
        }
    }

    private static boolean isBearerToken(String authorization) {
        return authorization != null && authorization.matches("Bearer [A-Za-z0-9_-]{43}");
    }

    private static Session createSession(Connection db, long id) throws SQLException, GeneralSecurityException {
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes(32));
        try (PreparedStatement insert = db.prepareStatement(
                "INSERT INTO account_sessions(token_hash, account_id, expires_at) VALUES(?,?,?)")) {
            insert.setBytes(1, tokenHash(token));
            insert.setLong(2, id);
            insert.setLong(3, System.currentTimeMillis() / 1000 + SESSION_SECONDS);
            insert.executeUpdate();
        }
        return new Session(id, token);
    }

    private static byte[] passwordHash(String password, byte[] salt) throws GeneralSecurityException {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, 600_000, 256);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } finally {
            spec.clearPassword();
        }
    }

    private static byte[] tokenHash(String token) throws GeneralSecurityException {
        return MessageDigest.getInstance("SHA-256")
                .digest(token.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    }

    private static byte[] randomBytes(int size) {
        byte[] bytes = new byte[size];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    static void initialize() throws SQLException {
        try (Connection db = open(); Statement sql = db.createStatement()) {
            sql.executeUpdate("CREATE TABLE IF NOT EXISTS accounts (id INTEGER PRIMARY KEY,"
                    + " username TEXT NOT NULL UNIQUE, salt BLOB NOT NULL, password_hash BLOB NOT NULL)");
            sql.executeUpdate("CREATE TABLE IF NOT EXISTS account_sessions (token_hash BLOB PRIMARY KEY,"
                    + " account_id INTEGER NOT NULL REFERENCES accounts(id), expires_at INTEGER NOT NULL)");
            sql.executeUpdate("DELETE FROM account_sessions WHERE expires_at <= " + System.currentTimeMillis() / 1000);
            sql.executeUpdate("CREATE TABLE IF NOT EXISTS account_coins ("
                    + " account_id INTEGER PRIMARY KEY,"
                    + " coins INTEGER NOT NULL DEFAULT 0)");
        }
    }

    /** 当前账号金币余额。 */
    static int coins(long accountId) throws SQLException {
        try (Connection db = open();
             PreparedStatement query = db.prepareStatement(
                     "SELECT coins FROM account_coins WHERE account_id=?")) {
            query.setLong(1, accountId);
            try (ResultSet row = query.executeQuery()) {
                return row.next() ? row.getInt(1) : 0;
            }
        }
    }

    /** 结算奖励：累加金币并返回新余额。 */
    static int addCoins(long accountId, int amount) throws SQLException {
        if (amount <= 0) {
            return coins(accountId);
        }
        try (Connection db = open()) {
            db.setAutoCommit(false);
            try (PreparedStatement update = db.prepareStatement(
                    "INSERT INTO account_coins(account_id, coins) VALUES(?, ?)"
                            + " ON CONFLICT(account_id) DO UPDATE SET coins = coins + excluded.coins")) {
                update.setLong(1, accountId);
                update.setInt(2, amount);
                update.executeUpdate();
            }
            int total = 0;
            try (PreparedStatement query = db.prepareStatement(
                    "SELECT coins FROM account_coins WHERE account_id=?")) {
                query.setLong(1, accountId);
                try (ResultSet row = query.executeQuery()) {
                    if (row.next()) {
                        total = row.getInt(1);
                    }
                }
            }
            db.commit();
            return total;
        }
    }

    /** 商城扣费：余额不足时返回 false，扣费与校验在同一条 UPDATE 里完成。 */
    static boolean spendCoins(long accountId, int amount) throws SQLException {
        if (amount <= 0) {
            return false;
        }
        try (Connection db = open();
             PreparedStatement update = db.prepareStatement(
                     "UPDATE account_coins SET coins = coins - ?"
                             + " WHERE account_id = ? AND coins >= ?")) {
            update.setInt(1, amount);
            update.setLong(2, accountId);
            update.setInt(3, amount);
            return update.executeUpdate() > 0;
        }
    }

    private static Connection open() throws SQLException {
        return DriverManager.getConnection(RankStore.URL);
    }

    private AccountStore() {}
}
