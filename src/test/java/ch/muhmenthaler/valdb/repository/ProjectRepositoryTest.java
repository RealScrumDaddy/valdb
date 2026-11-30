package ch.muhmenthaler.valdb.repository;

import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ProjectRepositoryTest extends DbTest {

    @Test
    void deleteRemovesEverythingOnlyThisProjectOwned() throws SQLException {
        int a = project("A");
        int s = source(a, "Confessiones");
        int x = snippet(List.of(a), s, "x");
        int ch = chapters.insert(a, "One", 1);
        int t = tags.insert(a, "t", COLOR);
        snippets.setChapters(x, List.of(ch));
        snippets.setTags(x, List.of(t));

        projects.delete(a);

        assertEquals(0, count("projects"));
        assertEquals(0, count("snippets"));
        assertEquals(0, count("sources"));
        assertEquals(0, count("chapters"));
        assertEquals(0, count("tags"));
        assertNoOrphans();
    }

    @Test
    void deleteKeepsSharedSnippetAndSource() throws SQLException {
        int a = project("A"), b = project("B");
        int s = sources.insert(List.of(a, b), "Shared source", null, null);
        int x = snippet(List.of(a, b), s, "shared");

        projects.delete(a);

        assertEquals(1, count("snippets WHERE id = " + x + " AND source_id = " + s));
        assertEquals(List.of(b), sources.loadById(s).orElseThrow().projectIds());
        assertNoOrphans();
    }

    @Test
    void deleteDoesNotTouchOtherProjects() throws SQLException {
        int a = project("A"), b = project("B");
        snippet(a, "a");
        int y = snippet(b, "b");
        int sb = source(b, "B source");

        projects.delete(a);

        assertTrue(snippets.loadById(y).isPresent());
        assertTrue(sources.loadById(sb).isPresent());
        assertNoOrphans();
    }

    @Test
    void sourceCitedBySurvivingSnippetStaysInAProject() throws SQLException {
        // Source S is created in A. Snippet X belongs to A and B and cites S, so V5's
        // trigger also links S to B. Deleting A must leave S in B, not in no project at all.
        int a = project("A"), b = project("B");
        int s = source(a, "Only in A");
        snippet(List.of(a, b), s, "shared snippet");

        projects.delete(a);

        assertNoOrphans();
    }

    @Test
    void previewMatchesWhatDeleteDoes() throws SQLException {
        int a = project("A"), b = project("B");
        int onlyA = snippet(a, "only A");
        int shared = snippet(List.of(a, b), null, "shared");
        int srcOnlyA = source(a, "only A source");
        int srcShared = sources.insert(List.of(a, b), "shared source", null, null);

        ProjectRepository.DeletePreview preview = projects.previewDelete(a);
        assertEquals(List.of(onlyA), preview.orphanedSnippetIds());
        assertEquals(List.of(srcOnlyA), preview.orphanedSourceIds());

        projects.delete(a);

        assertTrue(snippets.loadById(onlyA).isEmpty());
        assertTrue(snippets.loadById(shared).isPresent());
        assertTrue(sources.loadById(srcOnlyA).isEmpty());
        assertTrue(sources.loadById(srcShared).isPresent());
    }

    @Test
    void sourceCitedOnlyByDoomedSnippetIsDeletedToo() throws SQLException {
        int a = project("A");
        int s = source(a, "S");
        snippet(List.of(a), s, "x");
        assertEquals(List.of(s), projects.previewDelete(a).orphanedSourceIds());
    }
}
