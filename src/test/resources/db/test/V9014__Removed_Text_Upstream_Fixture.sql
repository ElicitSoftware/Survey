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

-- ============================================================
-- Minimal, isolated fixture for QuestionManagerRemovedUpstreamTest
-- (UC-002 BR-018, UC-004 BR-009; Survey#253).
--
-- A Text rule whose upstream question is itself shown by a rule, and whose
-- downstream section is shown by another question, so that the upstream answer
-- can be removed while the answers that read it stay:
--
--   StepOne / SectionOne
--     Q_WHO  CHECKBOX  "Are you answering for someone else?"
--     Q_NAME TEXT      "What is their name?"        shown by Q_WHO (R_show_name)
--     Q_GO   CHECKBOX  "Continue?"                  shows StepTwo (R_show_step)
--   StepTwo / SectionTwo
--     Q_AGE  INTEGER   "What is {<NAME>'s|your} age?"
--
--   R_text: Q_NAME FIELD_EXIST TEXT, token NAME -> SectionTwo
--
-- As in V9012, each step's and section's display_order is set equal to its own
-- id, so that a rule's step id and an answer's step display order agree.
-- ============================================================

DO $$
DECLARE
  v_survey_id   bigint;
  v_step_one    bigint;
  v_step_two    bigint;
  v_section_one bigint;
  v_section_two bigint;
  v_ss_two      bigint;
  v_q_who       bigint;
  v_q_name      bigint;
  v_q_go        bigint;
  v_q_age       bigint;
  v_sq_who      bigint;
  v_sq_name     bigint;
  v_sq_go       bigint;
BEGIN

  INSERT INTO survey.surveys(id, name, display_order, title, description, initial_display_key, post_survey_url, survey_key)
  VALUES (NEXTVAL('survey.surveys_seq'), 'RemovedUpstreamFixture', 915,
          'Removed Upstream Fixture', 'Minimal survey used only by QuestionManagerRemovedUpstreamTest.',
          NULL, NULL, gen_random_uuid())
  RETURNING id INTO v_survey_id;

  INSERT INTO survey.steps(id, survey_id, display_order, name, dimension_name, description, step_key)
  VALUES (NEXTVAL('survey.steps_seq'), v_survey_id, -1, 'RemovedStepOne', 'RemovedStepOne', 'Step holding the upstream questions', gen_random_uuid())
  RETURNING id INTO v_step_one;

  INSERT INTO survey.steps(id, survey_id, display_order, name, dimension_name, description, step_key)
  VALUES (NEXTVAL('survey.steps_seq'), v_survey_id, -2, 'RemovedStepTwo', 'RemovedStepTwo', 'Step whose question reads the name through a token', gen_random_uuid())
  RETURNING id INTO v_step_two;

  UPDATE survey.steps SET display_order = id WHERE id = v_step_one;
  UPDATE survey.steps SET display_order = id WHERE id = v_step_two;

  INSERT INTO survey.sections(id, survey_id, display_order, name, dimension_name, description, section_key)
  VALUES (NEXTVAL('survey.sections_seq'), v_survey_id, -1, 'RemovedSectionOne', 'RemovedSectionOne', 'Section holding Q_WHO, Q_NAME and Q_GO', gen_random_uuid())
  RETURNING id INTO v_section_one;

  INSERT INTO survey.sections(id, survey_id, display_order, name, dimension_name, description, section_key)
  VALUES (NEXTVAL('survey.sections_seq'), v_survey_id, -2, 'RemovedSectionTwo', 'RemovedSectionTwo', 'Section holding Q_AGE', gen_random_uuid())
  RETURNING id INTO v_section_two;

  UPDATE survey.sections SET display_order = id WHERE id = v_section_one;
  UPDATE survey.sections SET display_order = id WHERE id = v_section_two;

  INSERT INTO survey.steps_sections(id, survey_id, step_id, step_display_order, section_id, section_display_order, display_key, steps_sections_key)
  VALUES (NEXTVAL('survey.steps_sections_seq'), v_survey_id, v_step_one, v_step_one, v_section_one, v_section_one,
          LPAD(v_survey_id::text, 4, '0') || '-' || LPAD(v_step_one::text, 4, '0') || '-0000-'
              || LPAD(v_section_one::text, 4, '0') || '-0000-0000-0000', gen_random_uuid());

  INSERT INTO survey.steps_sections(id, survey_id, step_id, step_display_order, section_id, section_display_order, display_key, steps_sections_key)
  VALUES (NEXTVAL('survey.steps_sections_seq'), v_survey_id, v_step_two, v_step_two, v_section_two, v_section_two,
          LPAD(v_survey_id::text, 4, '0') || '-' || LPAD(v_step_two::text, 4, '0') || '-0000-'
              || LPAD(v_section_two::text, 4, '0') || '-0000-0000-0000', gen_random_uuid())
  RETURNING id INTO v_ss_two;

  UPDATE survey.surveys
  SET initial_display_key = LPAD(v_survey_id::text, 4, '0') || '-' || LPAD(v_step_one::text, 4, '0') || '-0000-'
      || LPAD(v_section_one::text, 4, '0') || '-0000-0000-0000'
  WHERE id = v_survey_id;

  -- Q_WHO: CHECKBOX (type_id 1)
  INSERT INTO survey.questions(id, survey_id, type_id, text, short_text, tool_tip, required,
                                min_value, max_value, validation_text, select_group_id, mask, placeholder, default_value, question_key)
  VALUES (NEXTVAL('survey.questions_seq'), v_survey_id, 1, 'Are you answering for someone else?', 'Q_WHO', '', false,
          NULL, NULL, NULL, NULL, NULL, NULL, NULL, gen_random_uuid())
  RETURNING id INTO v_q_who;

  -- Q_NAME: TEXT (type_id 8)
  INSERT INTO survey.questions(id, survey_id, type_id, text, short_text, tool_tip, required,
                                min_value, max_value, validation_text, select_group_id, mask, placeholder, default_value, question_key)
  VALUES (NEXTVAL('survey.questions_seq'), v_survey_id, 8, 'What is their name?', 'Q_NAME', '', false,
          NULL, NULL, NULL, NULL, NULL, NULL, NULL, gen_random_uuid())
  RETURNING id INTO v_q_name;

  -- Q_GO: CHECKBOX (type_id 1)
  INSERT INTO survey.questions(id, survey_id, type_id, text, short_text, tool_tip, required,
                                min_value, max_value, validation_text, select_group_id, mask, placeholder, default_value, question_key)
  VALUES (NEXTVAL('survey.questions_seq'), v_survey_id, 1, 'Continue?', 'Q_GO', '', false,
          NULL, NULL, NULL, NULL, NULL, NULL, NULL, gen_random_uuid())
  RETURNING id INTO v_q_go;

  -- Q_AGE: INTEGER (type_id 5); its text reads the name through {<NAME>'s|your}
  INSERT INTO survey.questions(id, survey_id, type_id, text, short_text, tool_tip, required,
                                min_value, max_value, validation_text, select_group_id, mask, placeholder, default_value, question_key)
  VALUES (NEXTVAL('survey.questions_seq'), v_survey_id, 5, 'What is {<NAME>''s|your} age?', 'Q_AGE', '', false,
          0, 120, NULL, NULL, NULL, NULL, NULL, gen_random_uuid())
  RETURNING id INTO v_q_age;

  INSERT INTO survey.sections_questions(id, survey_id, question_id, section_id, display_order, sections_question_key)
  VALUES (NEXTVAL('survey.sections_questions_seq'), v_survey_id, v_q_who, v_section_one, 1, gen_random_uuid())
  RETURNING id INTO v_sq_who;

  INSERT INTO survey.sections_questions(id, survey_id, question_id, section_id, display_order, sections_question_key)
  VALUES (NEXTVAL('survey.sections_questions_seq'), v_survey_id, v_q_name, v_section_one, 2, gen_random_uuid())
  RETURNING id INTO v_sq_name;

  INSERT INTO survey.sections_questions(id, survey_id, question_id, section_id, display_order, sections_question_key)
  VALUES (NEXTVAL('survey.sections_questions_seq'), v_survey_id, v_q_go, v_section_one, 3, gen_random_uuid())
  RETURNING id INTO v_sq_go;

  INSERT INTO survey.sections_questions(id, survey_id, question_id, section_id, display_order, sections_question_key)
  VALUES (NEXTVAL('survey.sections_questions_seq'), v_survey_id, v_q_age, v_section_two, 1, gen_random_uuid());

  -- R_show_name: Q_WHO BOOLEAN SHOW -> Q_NAME
  INSERT INTO survey.relationships(id, survey_id, upstream_step_id, upstream_sq_id,
                                    downstream_step_id, downstream_ss_id, downstream_sq_id,
                                    operator_id, action_id, description, token, reference_value, default_upstream_value, relationship_key)
  VALUES (NEXTVAL('survey.relationships_seq'), v_survey_id, v_step_one, v_sq_who,
          NULL, NULL, v_sq_name,
          1, 1, 'Show Q_NAME when Q_WHO is checked', NULL, '', '', gen_random_uuid());

  -- R_show_step: Q_GO BOOLEAN SHOW -> StepTwo / SectionTwo
  INSERT INTO survey.relationships(id, survey_id, upstream_step_id, upstream_sq_id,
                                    downstream_step_id, downstream_ss_id, downstream_sq_id,
                                    operator_id, action_id, description, token, reference_value, default_upstream_value, relationship_key)
  VALUES (NEXTVAL('survey.relationships_seq'), v_survey_id, v_step_one, v_sq_go,
          v_step_two, v_ss_two, NULL,
          1, 1, 'Show StepTwo when Q_GO is checked', NULL, '', '', gen_random_uuid());

  -- R_text: Q_NAME FIELD_EXIST TEXT, token NAME -> SectionTwo
  INSERT INTO survey.relationships(id, survey_id, upstream_step_id, upstream_sq_id,
                                    downstream_step_id, downstream_ss_id, downstream_sq_id,
                                    operator_id, action_id, description, token, reference_value, default_upstream_value, relationship_key)
  VALUES (NEXTVAL('survey.relationships_seq'), v_survey_id, v_step_one, v_sq_name,
          NULL, v_ss_two, NULL,
          5, 3, 'Fill {NAME} in SectionTwo with the name typed in Q_NAME', 'NAME', '', '', gen_random_uuid());

END $$;
