package ch.muhmenthaler.valdb.repository;

import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SnippetRepositoryTest extends DbTest {

    // ---------- insert / delete ----------

    @Test
    void insertedSnippetCanBeLoaded() throws SQLException {
        int p = project("P");
        int id = snippet(p, "in principio erat verbum");
        assertTrue(snippets.loadById(id).isPresent());
        assertEquals(1, count("snippet_projects WHERE snippet_id = " + id));
    }

    @Test
    void insertWithUnknownProjectLeavesNothingBehind() throws SQLException {
        assertThrows(SQLException.class, () -> snippet(9999, "x"));
        assertEquals(0, count("snippets"), "transaction should have rolled back the snippet row");
    }

    @Test
    void deleteRemovesLinksAndSearchEntry() throws SQLException {
        int p = project("P");
        int id = snippet(p, "in principio erat verbum");
        snippets.delete(id);
        assertEquals(0, count("snippet_projects WHERE snippet_id = " + id));
        assertTrue(snippets.search(p, null, "verbum").isEmpty(), "deleted snippet still in full-text index");
        assertNoOrphans();
    }

    @Test
    void loadByIdsKeepsRequestedOrder() throws SQLException {
        int p = project("P");
        int a = snippet(p, "a"), b = snippet(p, "b"), c = snippet(p, "c");
        List<Integer> order = List.of(c, a, b);
        assertEquals(order, snippets.loadByIds(order).stream().map(s -> s.id()).toList());
    }

    // ---------- search ----------

    @Test
    void searchFindsUpdatedTextOnly() throws SQLException {
        int p = project("P");
        int id = snippet(p, "alpha");
        snippets.update(id, null, "omega", null, null, null, null, null, null);
        assertEquals(List.of(id), snippets.search(p, null, "omega"));
        assertTrue(snippets.search(p, null, "alpha").isEmpty(), "stale text still in full-text index");
    }

    @Test
    void searchMatchesPrefixOfLastWord() throws SQLException {
        int p = project("P");
        int id = snippet(p, "verbum");
        assertEquals(List.of(id), snippets.search(p, null, "verb"));
    }

    @Test
    void searchIsScopedToProject() throws SQLException {
        int a = project("A"), b = project("B");
        snippet(a, "verbum");
        assertTrue(snippets.search(b, null, "verbum").isEmpty());
    }

    @Test
    void searchIsScopedToChapter() throws SQLException {
        int p = project("P");
        int ch1 = chapters.insert(p, "One", 1);
        int ch2 = chapters.insert(p, "Two", 2);
        int x = snippet(p, "verbum one");
        int y = snippet(p, "verbum two");
        snippets.setChapters(x, List.of(ch1));
        snippets.setChapters(y, List.of(ch2));
        assertEquals(List.of(x), snippets.search(p, ch1, "verbum"));
    }

    @Test
    void searchTreatsUserOperatorsAsPlainText() throws SQLException {
        int p = project("P");
        snippet(p, "verbum");
        assertDoesNotThrow(() -> snippets.search(p, null, "\"foo AND -bar:* ( NEAR"));
        assertEquals(List.of(), snippets.search(p, null, "!!! --- ***"));
        assertEquals(List.of(), snippets.search(p, null, "   "));
        assertEquals(List.of(), snippets.search(p, null, null));
    }

    // ---------- projects ----------

    @Test
    void unlinkingLastProjectFailsAndChangesNothing() throws SQLException {
        int p = project("P");
        int id = snippet(p, "x");
        assertThrows(SQLException.class, () -> snippets.unlinkProject(id, p));
        assertEquals(1, count("snippet_projects WHERE snippet_id = " + id), "rollback should keep the link");
    }

    @Test
    void unlinkProjectRemovesOnlyThatProjectsTags() throws SQLException {
        int a = project("A"), b = project("B");
        int id = snippet(List.of(a, b), null, "x");
        int tagA = tags.insert(a, "ta", COLOR);
        int tagB = tags.insert(b, "tb", COLOR);
        snippets.setTags(id, List.of(tagA, tagB));

        snippets.unlinkProject(id, a);

        assertEquals(0, count("snippet_tags WHERE snippet_id = " + id + " AND tag_id = " + tagA));
        assertEquals(1, count("snippet_tags WHERE snippet_id = " + id + " AND tag_id = " + tagB));
        assertNoOrphans();
    }

    // ---------- tags (incl. the V4 cleanup trigger) ----------

    @Test
    void setTagsReplacesExactly() throws SQLException {
        int p = project("P");
        int id = snippet(p, "x");
        int t1 = tags.insert(p, "t1", COLOR), t2 = tags.insert(p, "t2", COLOR), t3 = tags.insert(p, "t3", COLOR);
        snippets.setTags(id, List.of(t1, t2));
        snippets.setTags(id, List.of(t2, t3));
        assertEquals(0, count("snippet_tags WHERE snippet_id = " + id + " AND tag_id = " + t1));
        assertEquals(2, count("snippet_tags WHERE snippet_id = " + id));
    }

    @Test
    void removingTagFromLastSnippetDeletesTag() throws SQLException {
        int p = project("P");
        int id = snippet(p, "x");
        int t = tags.insert(p, "lonely", COLOR);
        snippets.setTags(id, List.of(t));
        snippets.setTags(id, List.of());
        assertEquals(0, count("tags WHERE id = " + t));
    }

    @Test
    void deletingLastSnippetWithTagDeletesTag() throws SQLException {
        // Does the AFTER DELETE trigger also fire for rows removed by ON DELETE CASCADE?
        int p = project("P");
        int id = snippet(p, "x");
        int t = tags.insert(p, "lonely", COLOR);
        snippets.setTags(id, List.of(t));
        snippets.delete(id);
        assertEquals(0, count("tags WHERE id = " + t));
    }

    @Test
    void setTagsIsAllOrNothing() throws SQLException {
        // The DELETE removes "other", then the INSERT of tag 9999 fails (foreign key).
        // Without a transaction the DELETE is already committed and "other" is lost.
        int p = project("P");
        int id = snippet(p, "x");
        int keep = tags.insert(p, "keep", COLOR);
        int other = tags.insert(p, "other", COLOR);
        snippets.setTags(id, List.of(keep, other));

        assertThrows(SQLException.class, () -> snippets.setTags(id, List.of(keep, 9999)));

        assertEquals(2, count("snippet_tags WHERE snippet_id = " + id),
                "a failed setTags must leave the old tags untouched");
    }

    // ---------- rule: a snippet's source belongs to the snippet's projects (V5) ----------

    @Test
    void citingSourceLinksItToAllSnippetProjects() throws SQLException {
        int a = project("A"), b = project("B");
        int s = source(a, "S");
        snippet(List.of(a, b), s, "x");
        assertEquals(2, count("source_projects WHERE source_id = " + s));
        assertNoOrphans();
    }

    @Test
    void addingSnippetToProjectBringsItsSource() throws SQLException {
        int a = project("A"), b = project("B");
        int s = source(a, "S");
        int x = snippet(List.of(a), s, "x");
        snippets.linkProject(x, b);
        assertEquals(1, count("source_projects WHERE source_id = " + s + " AND project_id = " + b));
        assertNoOrphans();
    }

    @Test
    void changingSourceLinksNewSource() throws SQLException {
        int a = project("A"), c = project("C");
        int x = snippet(a, "x");
        int s = source(c, "From another project");
        snippets.update(x, s, "x", null, null, null, null, null, null);
        assertEquals(1, count("source_projects WHERE source_id = " + s + " AND project_id = " + a));
        assertNoOrphans();
    }

    // ---------- custom fields ----------

    @Test
    void setFieldValueOverwrites() throws SQLException {
        int p = project("P");
        int id = snippet(p, "x");
        int f = fields.insert(p, "snippet", "Language", 1);
        snippets.setFieldValue(id, f, "Latin");
        snippets.setFieldValue(id, f, "Greek");
        assertEquals("Greek", snippets.getFieldValues(id).get("Language"));
        assertEquals(1, count("snippet_field_values WHERE snippet_id = " + id));
    }
}
