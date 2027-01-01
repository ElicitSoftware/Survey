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

-- Runs once, immediately after the Testcontainers Postgres container reports healthy and
-- before Flyway (or the app) ever connects. Mirrors the manual local-dev setup documented
-- in CONTRIBUTING.md: the Flyway migrations only GRANT on individual tables, they don't
-- create the roles, create the schemas the tables live in, or grant schema-level USAGE.
CREATE ROLE survey_db_user LOGIN PASSWORD 'SURVEYPW';
CREATE ROLE survey_db_admin LOGIN PASSWORD 'SURVEYPW';
CREATE ROLE survey_db_report LOGIN PASSWORD 'SURVEYPW';
CREATE ROLE survey_db_owner LOGIN PASSWORD 'SURVEYPW' CREATEROLE CREATEDB;

-- Mirrors CONTRIBUTING.md's "CREATE DATABASE survey_test OWNER survey_db_owner" — ownership
-- (not just role privileges) is what lets survey_db_owner create additional schemas later,
-- e.g. Flyway's own history-table schema (%test.quarkus.flyway.owner.schemas=survey_test).
ALTER DATABASE survey OWNER TO survey_db_owner;

CREATE SCHEMA IF NOT EXISTS survey AUTHORIZATION survey_db_owner;
CREATE SCHEMA IF NOT EXISTS surveyreport AUTHORIZATION survey_db_owner;

GRANT USAGE ON SCHEMA survey, surveyreport TO survey_db_user, survey_db_admin, survey_db_report, survey_db_owner;
