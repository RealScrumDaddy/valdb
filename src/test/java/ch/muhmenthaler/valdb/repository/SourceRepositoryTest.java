package ch.muhmenthaler.valdb.repository;

import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SourceRepositoryTest extends DbTest {

    @Test
    void insertWithUnknownProjectLeavesNothingBehind() throws SQLException {
        assertThrows(SQLException.class, () -> source(9999, "x"));
        assertEquals(0, count("sources"));
    }

    @Test
    void deleteKeepsCitingSnippets() throws SQLException {
        int p = project("P");
        int s = source(p, "S");
        int x = snippet(List.of(p), s, "x");
        sources.delete(s);
        assertEquals(1, count("snippets WHERE id = " + x + " AND source_id IS NULL"));
    }

    @Test
    void renamingSourceUpdatesSnippetSearch() throws SQLException {
        // Relies on the sources_au trigger keeping the full-text index in sync
        int p = project("P");
        int s = source(p, "Confessiones");
        int x = snippet(List.of(p), s, "some text");
        sources.update(s, "Civitate", null, null);
        assertEquals(List.of(x), snippets.search(p, null, "Civitate"));
        assertTrue(snippets.search(p, null, "Confessiones").isEmpty());
    }

    @Test
    void unlinkingLastProjectFailsAndChangesNothing() throws SQLException {
        int p = project("P");
        int s = source(p, "S");
        int x = snippet(List.of(p), s, "x");
        assertThrows(SQLException.class, () -> sources.unlinkProject(s, p));
        assertEquals(1, count("source_projects WHERE source_id = " + s));
        assertEquals(1, count("snippets WHERE id = " + x + " AND source_id = " + s), "rollback should restore the citation");
    }

    @Test
    void findOrCreateReusesWithinProjectOnly() throws SQLException {
        int a = project("A"), b = project("B");
        int first = sources.findOrCreate(a, "S");
        assertEquals(first, sources.findOrCreate(a, "S"));
        assertNotEquals(first, sources.findOrCreate(b, "S"));
    }

    @Test
    void loadByIdsKeepsRequestedOrder() throws SQLException {
        // listByProject sorts by title. If loadByIds re-sorts by id, the UI loses that order.
        int p = project("P");
        source(p, "Zeta");
        source(p, "Alpha");
        List<Integer> byTitle = sources.listByProject(p);
        assertEquals(byTitle, sources.loadByIds(byTitle).stream().map(s -> s.id()).toList());
    }
}
