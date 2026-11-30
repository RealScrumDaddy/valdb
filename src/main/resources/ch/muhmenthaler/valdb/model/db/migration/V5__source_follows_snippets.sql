-- Rule: a snippet's source belongs to every project the snippet belongs to.

-- 1. Repair existing data. This also re-attaches sources that lost their last
--    project when a project was deleted while a shared snippet still cited them.
INSERT OR IGNORE INTO source_projects (source_id, project_id)
SELECT DISTINCT sn.source_id, sp.project_id
FROM snippets sn
JOIN snippet_projects sp ON sp.snippet_id = sn.id
WHERE sn.source_id IS NOT NULL;

-- 2. A snippet joins a project -> its source joins that project too
CREATE TRIGGER snippet_projects_ai_source AFTER INSERT ON snippet_projects BEGIN
    INSERT OR IGNORE INTO source_projects (source_id, project_id)
    SELECT source_id, new.project_id
    FROM snippets
    WHERE id = new.snippet_id AND source_id IS NOT NULL;
END;

-- 3. A snippet starts citing a source -> the source joins all of the snippet's projects
CREATE TRIGGER snippets_au_source AFTER UPDATE OF source_id ON snippets
WHEN new.source_id IS NOT NULL BEGIN
    INSERT OR IGNORE INTO source_projects (source_id, project_id)
    SELECT new.source_id, project_id
    FROM snippet_projects
    WHERE snippet_id = new.id;
END;
