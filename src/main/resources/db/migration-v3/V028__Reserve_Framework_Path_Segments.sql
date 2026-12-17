---
-- ***LICENSE_START***
-- Elicit Survey
-- %%
-- Copyright (C) 2025 - 2026 Elicit Software LLC
-- %%
-- PolyForm Noncommercial License 1.0.0
-- <https://polyformproject.org/licenses/noncommercial/1.0.0>
-- ***LICENSE_END***
---

--
-- V028: aura, lumo and assets are reserved paths (UC-001 BR-023; ElicitSurvey#263).
--
-- The user interface framework serves its theme files under /aura and /lumo and keeps /assets
-- for itself, and answers "not found" for anything else there. A survey with one of those paths
-- could never be reached: neither /aura nor /aura/<access code> gets to the login page. V027
-- did not know them, so a survey named "Aura", "Lumo" or "Assets" may hold one.
--
-- Such a survey is moved to <path>-2, or the next number no survey has. Author and Admin refuse
-- the three from this version on. An invitation link written with the old path never worked, so
-- none is broken by the move.
--
-- The same on the greenfield track and on the V2 upgrade track, and safe to run again: a survey
-- already moved no longer has one of the three paths.
--
DO $$
DECLARE
    s record;
    candidate text;
    n integer;
BEGIN
    FOR s IN SELECT id, url_path FROM survey.surveys
             WHERE url_path IN ('aura', 'lumo', 'assets') ORDER BY id LOOP
        n := 2;
        candidate := s.url_path || '-' || n;
        WHILE EXISTS (SELECT 1 FROM survey.surveys WHERE url_path = candidate) LOOP
            n := n + 1;
            candidate := s.url_path || '-' || n;
        END LOOP;
        UPDATE survey.surveys SET url_path = candidate WHERE id = s.id;
    END LOOP;
END $$;
