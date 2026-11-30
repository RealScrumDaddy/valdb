package ch.muhmenthaler.valdb.repository;

import ch.muhmenthaler.valdb.model.db.Database;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import java.sql.*;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Base class for repository tests: every test gets its own fresh in-memory database,
 * created by the real migration scripts. Nothing touches your real valdb.sqlite.
 */
abstract class DbTest {

    protected static final String COLOR = "#888888";

    protected Connection conn;

    protected final ProjectRepository projects = new ProjectRepository();
    protected final SourceRepository sources = new SourceRepository();
    protected final SnippetRepository snippets = new SnippetRepository();
    protected final TagRepository tags = new TagRepository();
    protected final ChapterRepository chapters = new ChapterRepository();
    protected final FieldDefinitionRepository fields = new FieldDefinitionRepository();

    @BeforeEach
    void openDb() throws SQLException {
        conn = Database.open("jdbc:sqlite::memory:");
        Database.replaceConnectionForTests(conn);
    }

    @AfterEach
    void closeDb() throws SQLException {
        Database.replaceConnectionForTests(null);
        conn.close();
    }

    // ---------- small helpers to build test data ----------

    protected int project(String name) throws SQLException {
        return projects.insert(name, "");
    }

    protected int source(int projectId, String title) throws SQLException {
        return sources.insert(List.of(projectId), title, null, null);
    }

    protected int snippet(int projectId, String text) throws SQLException {
        return snippet(List.of(projectId), null, text);
    }

    protected int snippet(List<Integer> projectIds, Integer sourceId, String text) throws SQLException {
        return snippets.insert(projectIds, sourceId, text, null, null, null, null, null, null);
    }

    // ---------- assertions on the raw database ----------

    /** COUNT(*) FROM whatever you pass, e.g. count("snippet_tags WHERE snippet_id = 3"). */
    protected int count(String tableAndWhere) throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + tableAndWhere)) {
            rs.next();
            return rs.getInt(1);
        }
    }

    /** The rules your app relies on. Call it at the end of any test that deletes or unlinks things. */
    protected void assertNoOrphans() throws SQLException {
        assertEquals(0, count("snippets s WHERE NOT EXISTS "
                + "(SELECT 1 FROM snippet_projects sp WHERE sp.snippet_id = s.id)"), "snippets without a project");
        assertEquals(0, count("sources s WHERE NOT EXISTS "
                + "(SELECT 1 FROM source_projects sp WHERE sp.source_id = s.id)"), "sources without a project");
        assertEquals(0, count("snippets sn JOIN snippet_projects sp ON sp.snippet_id = sn.id "
                + "WHERE sn.source_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM source_projects x "
                + "WHERE x.source_id = sn.source_id AND x.project_id = sp.project_id)"),
                "snippets citing a source that is not in the snippet's project");
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("PRAGMA foreign_key_check")) {
            assertFalse(rs.next(), "foreign key violations");
        }
    }
}
