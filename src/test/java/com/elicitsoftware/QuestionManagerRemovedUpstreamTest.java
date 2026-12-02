package com.elicitsoftware;

/*-
 * ***LICENSE_START***
 * Elicit Survey
 * %%
 * Copyright (C) 2025 - 2026 Elicit Software LLC
 * %%
 * PolyForm Noncommercial License 1.0.0
 * <https://polyformproject.org/licenses/noncommercial/1.0.0>
 * ***LICENSE_END***
 */

import com.elicitsoftware.model.Answer;
import com.elicitsoftware.model.Respondent;
import com.elicitsoftware.model.Survey;
import io.quarkus.test.TestTransaction;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * UC-002 BR-018 and UC-004 BR-009 (Survey#253): an answer that a rule removed fills no token and
 * has no dependency record in effect, so the texts that read it fall back and finalizing can
 * discard it.
 *
 * <p>Runs on the V9014 fixture: Q_NAME is shown by Q_WHO and fills {@code {<NAME>'s|your}} in
 * Q_AGE, whose step is shown by Q_GO, so the name can be removed while Q_AGE stays.</p>
 */
@QuarkusTest
@QuarkusTestResource(PostgresTestResource.class)
class QuestionManagerRemovedUpstreamTest {

    @Inject
    QuestionManager questionManager;

    @Inject
    EntityManager em;

    private Respondent respondent;

    /** A new respondent of the fixture survey, initialized on its first section. */
    private void start() {
        Integer surveyId = (Integer) em.createNativeQuery(
                "SELECT id FROM survey.surveys WHERE name = 'RemovedUpstreamFixture'").getSingleResult();
        Survey survey = Survey.findById(surveyId);
        respondent = new Respondent();
        respondent.survey = survey;
        respondent.accessCode = "removed_" + System.nanoTime();
        respondent.active = true;
        respondent.logins = 0;
        respondent.persist();
        em.flush();
        questionManager.init(respondent.id, survey.initialDisplayKey);
    }

    /** The respondent's answer to the question with this short text, removed or not. */
    private Answer answer(String shortText) {
        em.flush();
        em.clear();
        return em.createQuery("SELECT a FROM Answer a WHERE a.respondentId = :r AND a.question.shortText = :q",
                        Answer.class)
                .setParameter("r", respondent.id).setParameter("q", shortText)
                .getResultStream().findFirst().orElse(null);
    }

    /** What QuestionService.saveAnswer does for one changed answer. */
    private void save(String shortText, String value) {
        Answer a = answer(shortText);
        assertNotNull(a, shortText + " has no answer row");
        a.setTextValue(value);
        em.flush();
        questionManager.deleteDownstreamAnswers(a.respondentId, a, a.id);
        questionManager.buildDownstreamQuestions(a);
        em.flush();
    }

    /** Dependents in effect whose upstream answer is removed: BR-018 says there are none. */
    private long liveDependentsOnRemovedAnswers() {
        em.flush();
        return ((Number) em.createNativeQuery("SELECT count(*) FROM survey.dependents d "
                        + "JOIN survey.answers u ON u.id = d.upstream_id "
                        + "WHERE d.respondent_id = ?1 AND d.deleted = false AND u.deleted = true")
                .setParameter(1, respondent.id).getSingleResult()).longValue();
    }

    /** Someone else's name is typed and the step that reads it is shown. */
    private void nameTypedAndStepShown() {
        start();
        save("Q_GO", "true");
        save("Q_WHO", "true");
        save("Q_NAME", "Alpha");
        assertEquals("What is Alpha's age?", answer("Q_AGE").displayText, "the name fills the token");
    }

    @Test
    @TestTransaction
    void given_nameFillsAToken_when_theNameQuestionIsRemoved_then_theTextFallsBackToItsDefault() {
        // UC-002 BR-018: the texts that read a removed answer are rewritten when it goes
        nameTypedAndStepShown();

        save("Q_WHO", null);

        Answer name = answer("Q_NAME");
        assertTrue(name.deleted, "unchecking Q_WHO removes Q_NAME (BR-007)");
        assertEquals("Alpha", name.getTextValue(), "a removed answer keeps its value");
        Answer age = answer("Q_AGE");
        assertFalse(age.deleted, "Q_AGE stays: its step is shown by Q_GO");
        assertEquals("What is your age?", age.displayText);
        assertEquals(0, liveDependentsOnRemovedAnswers());
    }

    @Test
    @TestTransaction
    void given_aRemovedName_when_theAnswerThatReadItIsRebuilt_then_itsDependentStaysRemoved() {
        // UC-002 BR-018: rebuilding a downstream answer does not restore the dependents of an
        // answer that is still removed. Before #253 it did, the text read "Alpha's" again and
        // finalizing failed on dependents_upstream_fk.
        nameTypedAndStepShown();
        save("Q_WHO", null);

        save("Q_GO", null);
        assertTrue(answer("Q_AGE").deleted, "unchecking Q_GO removes the step");
        save("Q_GO", "true");

        Answer age = answer("Q_AGE");
        assertFalse(age.deleted, "checking Q_GO again restores Q_AGE");
        assertEquals("What is your age?", age.displayText);
        assertEquals(0, liveDependentsOnRemovedAnswers());
    }

    @Test
    @TestTransaction
    void given_aRemovedNameAndARebuiltReader_when_removeDeleted_then_thePurgeSucceeds() {
        // UC-004 BR-009: finalizing discards the removed answers; nothing in effect points at one
        nameTypedAndStepShown();
        save("Q_WHO", null);
        save("Q_GO", null);
        save("Q_GO", "true");

        assertDoesNotThrow(() -> {
            questionManager.removeDeleted(respondent.id);
            em.flush();
        });

        em.clear();
        assertEquals(0L, Answer.count("respondentId = ?1 and deleted = true", respondent.id));
        assertEquals("What is your age?", answer("Q_AGE").displayText);
    }

    @Test
    @TestTransaction
    void given_aLiveDependentOnARemovedAnswer_when_removeDeleted_then_itGoesWithTheAnswer() {
        // UC-004 BR-009: a respondent already under way may hold such a record from before
        // BR-018; the purge discards it with the answer instead of being refused.
        nameTypedAndStepShown();
        save("Q_WHO", null);
        em.flush();
        int revived = em.createNativeQuery("UPDATE survey.dependents d SET deleted = false "
                        + "WHERE d.respondent_id = ?1 AND d.upstream_id = ?2")
                .setParameter(1, respondent.id).setParameter(2, answer("Q_NAME").id).executeUpdate();
        assertTrue(revived > 0, "the fixture must have a dependent that reads Q_NAME");
        assertTrue(liveDependentsOnRemovedAnswers() > 0);

        assertDoesNotThrow(() -> {
            questionManager.removeDeleted(respondent.id);
            em.flush();
        });

        em.clear();
        assertEquals(0L, Answer.count("respondentId = ?1 and deleted = true", respondent.id));
        assertEquals(0, liveDependentsOnRemovedAnswers());
    }

    @Test
    @TestTransaction
    void given_aRemovedName_when_theNameQuestionReturns_then_itFillsTheTokenAgain() {
        // UC-002 BR-007 / BR-018: the answer comes back with its value, and its texts with it
        nameTypedAndStepShown();
        save("Q_WHO", null);
        assertEquals("What is your age?", answer("Q_AGE").displayText);

        save("Q_WHO", "true");

        Answer name = answer("Q_NAME");
        assertFalse(name.deleted, "checking Q_WHO again restores Q_NAME");
        assertEquals("Alpha", name.getTextValue());
        assertEquals("What is Alpha's age?", answer("Q_AGE").displayText);
        assertEquals(0, liveDependentsOnRemovedAnswers());
    }
}
