package ch.muhmenthaler.valdb.model.db;

import ch.muhmenthaler.valdb.business.AppLogger;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.*;
import java.util.logging.Level;

public class Database {

    private static Connection connection;

    private static final String PREFIX = "/ch/muhmenthaler/valdb/model/db/migration/";
    private static final String[] MIGRATIONS = {
            "V1__init.sql", "V2__page_range.sql",
            "V3__snippet_notes.sql", "V4__tag_cleanup.sql",
            "V5__source_follows_snippets.sql"
    };
    public static final int LATEST = MIGRATIONS.length;

    public static synchronized Connection get() {
        if (connection == null) {
            Path dbPath = resolveDbPath();
            try {
                Files.createDirectories(dbPath.getParent());
                connection = open("jdbc:sqlite:" + dbPath);
            } catch (SQLException | IOException e) {
                AppLogger.get().log(Level.SEVERE, "Failed to open database at " + dbPath, e);
                throw new RuntimeException("Failed to open database at " + dbPath, e);
            }
        }
        return connection;
    }

    private static Path resolveDbPath() {
        String os = System.getProperty("os.name").toLowerCase();
        Path baseDir;

        if (os.contains("win")) {
            String appData = System.getenv("APPDATA");
            baseDir = Paths.get(appData, "ValDB");
        } else {
            String xdgData = System.getenv("XDG_DATA_HOME");
            Path dataHome = (xdgData != null && !xdgData.isBlank())
                    ? Paths.get(xdgData)
                    : Paths.get(System.getProperty("user.home"), ".local", "share");
            baseDir = dataHome.resolve("ValDB");
        }

        return baseDir.resolve("valdb.sqlite");
    }

    /** Opens a connection, enables foreign keys and migrates to LATEST. */
    public static Connection open(String url) throws SQLException {
        Connection conn = DriverManager.getConnection(url);
        try {
            try (Statement st = conn.createStatement()) { st.execute("PRAGMA foreign_keys = ON"); }
            migrate(conn, LATEST);
            return conn;
        } catch (SQLException e) {
            conn.close();
            throw e;
        }
    }

    /** Tests only: make Database.get() return this connection. */
    public static synchronized void replaceConnectionForTests(Connection conn) { connection = conn; }

    static void migrate(Connection conn, int target) throws SQLException {
        int current = getUserVersion(conn);
        if (current > target) {
            throw new SQLException("Database is version " + current
                    + " but this app only knows up to " + target + ". Please update ValDB.");
        }
        if (current > 0 && current < target) {   // existing DB that's about to change; fresh DBs have nothing to save
            backup(conn, current);
        }
        for (int v = current + 1; v <= target; v++) {
            applyMigration(conn, v, PREFIX + MIGRATIONS[v - 1]);
        }
    }

    private static void backup(Connection conn, int version) throws SQLException {
        String file;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("PRAGMA database_list")) {   // first row = "main" database
            file = rs.next() ? rs.getString("file") : null;
        }
        if (file == null || file.isEmpty()) return;   // in-memory DB (tests): nothing to back up

        String stamp = java.time.LocalDateTime.now()
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        String target = file + ".bak-v" + version + "-" + stamp;
        try (Statement st = conn.createStatement()) {
            st.execute("VACUUM INTO '" + target.replace("'", "''") + "'");
        }
    }


    private static void applyMigration(Connection conn, int version, String resource) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA foreign_keys = OFF");        // must happen outside the transaction
            conn.setAutoCommit(false);
            try {
                runScript(conn, resource);
                try (ResultSet rs = st.executeQuery("PRAGMA foreign_key_check")) {
                    if (rs.next()) throw new SQLException("Migration V" + version + " broke foreign keys");
                }
                setUserVersion(conn, version);
                conn.commit();
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(true);
                st.execute("PRAGMA foreign_keys = ON");
            }
        }
    }


    private static int getUserVersion(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("PRAGMA user_version")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private static void setUserVersion(Connection conn, int version) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA user_version = " + version);
        }
    }

    private static void runScript(Connection conn, String resourcePath) throws SQLException {
        String sql = readResource(resourcePath);
        try (Statement st = conn.createStatement()) {
            st.executeUpdate(sql);
        }
    }

    private static String readResource(String path) {
        try (InputStream is = Database.class.getResourceAsStream(path)) {
            if (is == null) throw new IOException("Resource not found: " + path);
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }
}