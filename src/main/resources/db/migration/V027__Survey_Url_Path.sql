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
-- V027: a path per survey (UC-001 BR-022, BR-023; issue #266, ElicitSurvey#246).
--
-- Each survey is reached at /<url_path>, and an invitation link is /<url_path>/<access code>.
-- The path is authored in Author, carried in the survey definition file and written by Admin's
-- import and update; Survey only reads it.
--
-- The column is nullable: a survey inserted by something that does not know the column (a test
-- fixture, a seed script) has no path and is reached only as the single survey at /. Where it
-- is set it is unique, lowercase, and made of letters, digits, '-' and '_'.
--
-- Existing surveys get the slug of their name ("Family History Survey" becomes
-- family-history-survey), with -2, -3 ... appended where two names give the same slug or the
-- slug is a path the application itself serves.
--
-- IF NOT EXISTS keeps the migration the same on the greenfield track and on the V2 upgrade
-- track, and safe on a database that has it already.
--
ALTER TABLE survey.surveys
    ADD COLUMN IF NOT EXISTS url_path character varying(63);

DO $$
DECLARE
    s record;
    base text;
    candidate text;
    n integer;
BEGIN
    FOR s IN SELECT id, name FROM survey.surveys WHERE url_path IS NULL ORDER BY id LOOP
        base := btrim(regexp_replace(lower(coalesce(s.name, '')), '[^a-z0-9]+', '-', 'g'), '-');
        IF base = '' THEN
            base := 'survey';
        END IF;
        base := rtrim(left(base, 59), '-');
        candidate := base;
        n := 1;
        WHILE candidate IN ('section', 'report', 'review', 'about', 'version', 'logout', 'login',
                            'api', 'brand', 'q', 'vaadin', 'icons', 'images', 'themes', 'connect',
                            'error')
              OR EXISTS (SELECT 1 FROM survey.surveys WHERE url_path = candidate) LOOP
            n := n + 1;
            candidate := base || '-' || n;
        END LOOP;
        UPDATE survey.surveys SET url_path = candidate WHERE id = s.id;
    END LOOP;
END $$;

CREATE UNIQUE INDEX IF NOT EXISTS surveys_url_path_un
    ON survey.surveys (url_path) WHERE url_path IS NOT NULL;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'surveys_url_path_ck') THEN
        ALTER TABLE survey.surveys
            ADD CONSTRAINT surveys_url_path_ck CHECK (url_path ~ '^[a-z0-9][a-z0-9_-]*$');
    END IF;
END $$;

COMMENT ON COLUMN survey.surveys.url_path IS
    'The path this survey is reached at, /<url_path>. Authored in Author, written by Admin''s import.';
