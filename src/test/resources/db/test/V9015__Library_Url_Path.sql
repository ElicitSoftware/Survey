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

-- UC-001 BR-022: the library fixture survey is reached at /library-card-reg. The other fixture
-- surveys keep no path, which is what a survey inserted without one has.
UPDATE survey.surveys SET url_path = 'library-card-reg' WHERE name = 'LibraryCardReg';
