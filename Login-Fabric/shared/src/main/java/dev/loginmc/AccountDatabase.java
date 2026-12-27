package dev.loginmc;

import java.io.File;
import java.nio.file.Path;
import java.sql.*;
import java.util.Properties;
import java.util.concurrent.*;

final class AccountDatabase {

    record Account(String username, String realname, String password, String regip, String lastip, long lastlogin) {}

    record ImportResult(int total, int imported, int existing, int unsupported) {}

    private interface SqlTask<T> {
        T run() throws Exception;
    }

    private final Connection conn;
    private final ExecutorService exec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "LoginMC-db");
        t.setDaemon(true);
        return t;
    });

    AccountDatabase(Path file) throws Exception {
        conn = open(file.toAbsolutePath().toString());
        try (Statement st = conn.createStatement()) {
            st.executeUpdate("CREATE TABLE IF NOT EXISTS accounts ("
                    + "username TEXT PRIMARY KEY NOT NULL,"
                    + "realname TEXT NOT NULL,"
                    + "password TEXT NOT NULL,"
                    + "regip TEXT,"
                    + "lastip TEXT,"
                    + "lastlogin INTEGER NOT NULL DEFAULT 0,"
                    + "regdate INTEGER NOT NULL DEFAULT 0)");
            st.executeUpdate("CREATE INDEX IF NOT EXISTS idx_accounts_regip ON accounts(regip)");
        }
    }

    /** Loads the driver directly: DriverManager does not see drivers inside Fabric's class loader. */
    private static Connection open(String path) throws Exception {
        Driver driver = (Driver) Class.forName("org.sqlite.JDBC").getDeclaredConstructor().newInstance();
        Connection c = driver.connect("jdbc:sqlite:" + path, new Properties());
        if (c == null) throw new SQLException("SQLite driver refused " + path);
        return c;
    }

    private <T> CompletableFuture<T> run(SqlTask<T> task) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return task.run();
            } catch (Exception e) {
                throw new CompletionException(e);
            }
        }, exec);
    }

    CompletableFuture<Account> find(String username) {
        return run(() -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT username, realname, password, regip, lastip, lastlogin FROM accounts WHERE username = ?")) {
                ps.setString(1, username);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) return null;
                    return new Account(rs.getString(1), rs.getString(2), rs.getString(3),
                            rs.getString(4), rs.getString(5), rs.getLong(6));
                }
            }
        });
    }

    CompletableFuture<Void> insert(Account a) {
        return run(() -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO accounts (username, realname, password, regip, lastip, lastlogin, regdate) VALUES (?,?,?,?,?,?,?)")) {
                ps.setString(1, a.username());
                ps.setString(2, a.realname());
                ps.setString(3, a.password());
                ps.setString(4, a.regip());
                ps.setString(5, a.lastip());
                ps.setLong(6, a.lastlogin());
                ps.setLong(7, System.currentTimeMillis());
                ps.executeUpdate();
            }
            return null;
        });
    }

    CompletableFuture<Void> setPassword(String username, String hash) {
        return run(() -> {
            try (PreparedStatement ps = conn.prepareStatement("UPDATE accounts SET password = ? WHERE username = ?")) {
                ps.setString(1, hash);
                ps.setString(2, username);
                ps.executeUpdate();
            }
            return null;
        });
    }

    CompletableFuture<Void> touch(String username, String ip, long time) {
        return run(() -> {
            try (PreparedStatement ps = conn.prepareStatement("UPDATE accounts SET lastip = ?, lastlogin = ? WHERE username = ?")) {
                ps.setString(1, ip);
                ps.setLong(2, time);
                ps.setString(3, username);
                ps.executeUpdate();
            }
            return null;
        });
    }

    CompletableFuture<Boolean> delete(String username) {
        return run(() -> {
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM accounts WHERE username = ?")) {
                ps.setString(1, username);
                return ps.executeUpdate() > 0;
            }
        });
    }

    CompletableFuture<Integer> countByRegIp(String ip) {
        return run(() -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM accounts WHERE regip = ?")) {
                ps.setString(1, ip);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getInt(1) : 0;
                }
            }
        });
    }

    /** Reads AuthMe's SQLite file (table "authme"). Existing accounts are never overwritten. */
    CompletableFuture<ImportResult> importAuthMe(File file) {
        return run(() -> {
            int total = 0, imported = 0, existing = 0, unsupported = 0;
            try (Connection src = open(file.getAbsolutePath());
                 Statement st = src.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SELECT username, realname, password, ip, lastlogin, regdate, regip FROM authme");
                 PreparedStatement ins = conn.prepareStatement(
                         "INSERT OR IGNORE INTO accounts (username, realname, password, regip, lastip, lastlogin, regdate) VALUES (?,?,?,?,?,?,?)")) {
                conn.setAutoCommit(false);
                try {
                    while (rs.next()) {
                        total++;
                        String username = rs.getString("username");
                        String password = rs.getString("password");
                        if (username == null || password == null || !password.startsWith("$SHA$")) {
                            unsupported++;
                            continue;
                        }
                        String realname = rs.getString("realname");
                        ins.setString(1, username.toLowerCase());
                        ins.setString(2, realname == null || realname.isEmpty() ? username : realname);
                        ins.setString(3, password);
                        ins.setString(4, rs.getString("regip"));
                        ins.setString(5, rs.getString("ip"));
                        ins.setLong(6, rs.getLong("lastlogin"));
                        ins.setLong(7, rs.getLong("regdate"));
                        if (ins.executeUpdate() > 0) imported++;
                        else existing++;
                    }
                    conn.commit();
                } catch (Exception e) {
                    conn.rollback();
                    throw e;
                } finally {
                    conn.setAutoCommit(true);
                }
            }
            return new ImportResult(total, imported, existing, unsupported);
        });
    }

    void close() {
        exec.shutdown();
        try {
            exec.awaitTermination(3, TimeUnit.SECONDS);
            conn.close();
        } catch (Exception ignored) {
        }
    }
}
