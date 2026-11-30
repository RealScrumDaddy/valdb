package ch.muhmenthaler.valdb.repository;

import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ChapterRepositoryTest extends DbTest {

    @Test
    void reorderChangesListOrder() throws SQLException {
        int p = project("P");
        int c1 = chapters.insert(p, "One", 1);
        int c2 = chapters.insert(p, "Two", 2);
        chapters.reorder(c1, 3);
        assertEquals(List.of(c2, c1), chapters.listByProject(p));
    }

    @Test
    void loadByIdsKeepsRequestedOrder() throws SQLException {
        // listByProject sorts by sort_order. If loadByIds returns rows by id instead,
        // reordered chapters show up in creation order.
        int p = project("P");
        int c1 = chapters.insert(p, "One", 1);
        chapters.insert(p, "Two", 2);
        chapters.reorder(c1, 3);
        List<Integer> ordered = chapters.listByProject(p);
        assertEquals(ordered, chapters.loadByIds(ordered).stream().map(c -> c.id()).toList());
    }

    @Test
    void deleteChapterKeepsSnippets() throws SQLException {
        int p = project("P");
        int ch = chapters.insert(p, "One", 1);
        int x = snippet(p, "x");
        snippets.setChapters(x, List.of(ch));
        chapters.delete(ch);
        assertTrue(snippets.loadById(x).isPresent());
        assertEquals(0, count("snippet_chapters WHERE chapter_id = " + ch));
        assertNoOrphans();
    }
}
