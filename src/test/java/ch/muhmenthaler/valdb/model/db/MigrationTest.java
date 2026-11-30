package ch.muhmenthaler.valdb.model.db;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Same package as Database, so it can call the package-private migrate(conn, target). */
class MigrationTest {

    @TempDir
    Path tmp;

    @Test
    void freshDatabaseIsMigratedToLatest() throws SQLException {
        try (Connection c = Database.open("jdbc:sqlite::memory:")) {
            assertEquals(Database.LATEST, userVersion(c));
            assertNoForeignKeyViolations(c);
        }
    }

    @Test
    void reopeningIsHarmlessAndMakesNoBackup() throws Exception {
        String url = "jdbc:sqlite:" + tmp.resolve("valdb.sqlite");
        Database.open(url).close();
        try (Connection c = Database.open(url)) {
            assertEquals(Database.LATEST, userVersion(c));
        }
        assertEquals(List.of(), backups());
    }

    @Test
    void upgradeMakesBackupOfOldVersionFirst() throws Exception {
        Path db = tmp.resolve("valdb.sqlite");
        try (Connection c = raw(db)) {
            Database.migrate(c, 3);
        }
        Database.open("jdbc:sqlite:" + db).close();

        List<Path> backups = backups();
        assertEquals(1, backups.size());
        assertTrue(backups.get(0).getFileName().toString().contains(".bak-v3-"));
        try (Connection b = raw(backups.get(0))) {
            assertEquals(3, userVersion(b), "backup must contain the state before migrating");
        }
    }

    @Test
    void newerDatabaseIsRejected() throws SQLException {
        Path db = tmp.resolve("valdb.sqlite");
        try (Connection c = raw(db)) {
            exec(c, "PRAGMA user_version = 999");
        }
        assertThrows(SQLException.class, () -> Database.open("jdbc:sqlite:" + db));
    }

    @Test
    void v4RemovesOnlyUnusedTags() throws SQLException {
        try (Connection c = raw(tmp.resolve("valdb.sqlite"))) {
            Database.migrate(c, 3);
            // Data as it looked at version 3. Adjust if V1-V3 require more columns.
            exec(c, "INSERT INTO projects (id, name, description) VALUES (1, 'P', '')");
            exec(c, "INSERT INTO snippets (id, original_content) VALUES (1, 'x')");
            exec(c, "INSERT INTO snippet_projects (snippet_id, project_id) VALUES (1, 1)");
            exec(c, "INSERT INTO tags (id, project_id, name, color) VALUES (1, 1, 'used', '#888888'), (2, 1, 'unused', '#888888')");
            exec(c, "INSERT INTO snippet_tags (snippet_id, tag_id) VALUES (1, 1)");

            Database.migrate(c, 4);

            assertEquals(List.of(1), ints(c, "SELECT id FROM tags ORDER BY id"));
            assertEquals(1, ints(c, "SELECT COUNT(*) FROM snippets").get(0));
            assertNoForeignKeyViolations(c);
        }
    }

    @Test
    void v5RepairsSourcesMissingFromSnippetProjects() throws SQLException {
        try (Connection c = raw(tmp.resolve("valdb.sqlite"))) {
            Database.migrate(c, 4);
            // The broken state the old code could produce: S only in A, but X (in A and B) cites S
            exec(c, "INSERT INTO projects (id, name) VALUES (1, 'A'), (2, 'B')");
            exec(c, "INSERT INTO sources (id, title) VALUES (1, 'S')");
            exec(c, "INSERT INTO source_projects (source_id, project_id) VALUES (1, 1)");
            exec(c, "INSERT INTO snippets (id, source_id, original_content) VALUES (1, 1, 'x')");
            exec(c, "INSERT INTO snippet_projects (snippet_id, project_id) VALUES (1, 1), (1, 2)");

            Database.migrate(c, 5);

            assertEquals(List.of(1, 2), ints(c, "SELECT project_id FROM source_projects WHERE source_id = 1 ORDER BY 1"));
            assertNoForeignKeyViolations(c);
        }
    }

    /**
     * The most valuable test once you write V5: copy a database made by the current release to
     * src/test/resources/fixtures/valdb-v4.sqlite (dummy data, not your real notes!).
     * Skipped until that file exists.
     */
    @Test
    void realV4DatabaseUpgradesWithoutLoss() throws Exception {
        InputStream in = getClass().getResourceAsStream("/fixtures/valdb-v4.sqlite");
        assumeTrue(in != null, "no fixture yet: put a v4 database in src/test/resources/fixtures/");
        Path db = tmp.resolve("valdb.sqlite");
        try (in) {
            Files.copy(in, db);
        }

        Map<String, Integer> before;
        try (Connection c = raw(db)) {
            before = rowCounts(c);
        }

        List<String> freshSchema;
        try (Connection fresh = Database.open("jdbc:sqlite::memory:")) {
            freshSchema = schema(fresh);
        }

        try (Connection c = Database.open("jdbc:sqlite:" + db)) {
            assertEquals(Database.LATEST, userVersion(c));
            Map<String, Integer> after = rowCounts(c);
            for (var entry : before.entrySet()) {
                // ">=" rather than "==": a migration may legitimately add rows (V5 repairs source_projects),
                // but it must never lose any.
                Integer now = after.get(entry.getKey());
                assertNotNull(now, "table disappeared: " + entry.getKey());
                assertTrue(now >= entry.getValue(),
                        "rows lost in " + entry.getKey() + ": " + entry.getValue() + " -> " + now);
            }
            assertNoForeignKeyViolations(c);
            // Full-text index still matches the stored text (throws if it doesn't)
            exec(c, "INSERT INTO snippets_fts(snippets_fts) VALUES('integrity-check')");
            assertEquals(freshSchema, schema(c), "upgraded schema differs from a fresh install");
        }
    }

    // ---------- helpers ----------

    private static Connection raw(Path file) throws SQLException {
        Connection c = DriverManager.getConnection("jdbc:sqlite:" + file);
        exec(c, "PRAGMA foreign_keys = ON");
        return c;
    }

    private static void exec(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }

    private static List<Integer> ints(Connection c, String sql) throws SQLException {
        List<Integer> result = new ArrayList<>();
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) result.add(rs.getInt(1));
        }
        return result;
    }

    private static int userVersion(Connection c) throws SQLException {
        return ints(c, "PRAGMA user_version").get(0);
    }

    private static void assertNoForeignKeyViolations(Connection c) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("PRAGMA foreign_key_check")) {
            assertFalse(rs.next(), "foreign key violations");
        }
    }

    private static List<String> schema(Connection c) throws SQLException {
        List<String> result = new ArrayList<>();
        try (Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT type, name, sql FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' ORDER BY type, name")) {
            while (rs.next()) result.add(rs.getString(1) + " " + rs.getString(2) + ": " + rs.getString(3));
        }
        return result;
    }

    /**
     * Row count per table, without the internal shadow tables of virtual tables
     * (snippets_fts_data, _idx, _docsize, ...). Their row counts describe how SQLite
     * happens to store the index, and they change when FTS5 merges segments.
     */
    private static Map<String, Integer> rowCounts(Connection c) throws SQLException {
        List<String> tables = new ArrayList<>();
        List<String> virtualTables = new ArrayList<>();
        try (Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT name, sql FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%'")) {
            while (rs.next()) {
                tables.add(rs.getString(1));
                String sql = rs.getString(2);
                if (sql != null && sql.toUpperCase().startsWith("CREATE VIRTUAL TABLE")) virtualTables.add(rs.getString(1));
            }
        }
        tables.removeIf(t -> virtualTables.stream().anyMatch(v -> t.startsWith(v + "_")));
        Map<String, Integer> counts = new TreeMap<>();
        for (String t : tables) counts.put(t, ints(c, "SELECT COUNT(*) FROM \"" + t + "\"").get(0));
        return counts;
    }

    private List<Path> backups() throws IOException {
        try (Stream<Path> files = Files.list(tmp)) {
            return files.filter(f -> f.getFileName().toString().contains(".bak-v")).toList();
        }
    }
}