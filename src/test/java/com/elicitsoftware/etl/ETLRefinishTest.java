package com.elicitsoftware.etl;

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

import com.elicitsoftware.PostgresTestResource;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * UC-004 BR-012 and A3 (#46): a respondent who finishes again has their fact rows rebuilt from
 * the answers they have now, so a report never shows an answer they removed or a section they no
 * longer have.
 * <p>
 * The respondent is a copy of the Library fixture's Tess Tester (UC-008's fixture), so the tests
 * change the copy's answers and never Tess's. Between the two loads the copy's answers are changed
 * the way finishing again leaves them: removed answers are gone, because finalize purges them
 * before the load (BR-009).
 * </p>
 */
@QuarkusTest
@QuarkusTestResource(PostgresTestResource.class)
class ETLRefinishTest {

    private static final String SCHEMA = ETLServiceTest.SCHEMA;
    private static final int TESS = ETLServiceTest.TESS_RESPONDENT_ID;
    /** Tess's media types (Q50, tagged media_interest) and genres (Q53, literary_genre): step 3, section 4. */
    private static final int MEDIA = 16;
    private static final int GENRE = 19;
    /** Tess's ebook format (Q46, tagged ebook_format), the only saved answers of step 2, section 3. */
    private static final int EBOOK_STEP = 2;
    private static final int EBOOK_SECTION = 3;

    @Inject
    ETLService etlService;

    @Inject
    EntityManager em;

    /** The reporting schema's tables are the owner's; the default datasource cannot read them all. */
    @PersistenceContext(unitName = "owner")
    EntityManager ownerEm;

    private int respondent;

    @BeforeEach
    void copyTess() {
        respondent = QuarkusTransaction.requiringNew().call(() -> {
            int id = ((Number) em.createNativeQuery(
                    "INSERT INTO survey.respondents(id, survey_id, access_code, active, logins, created_dt, first_access_dt, finalized_dt) "
                            + "SELECT NEXTVAL('survey.respondents_seq'), survey_id, ?2, false, 1, created_dt, first_access_dt, NOW() "
                            + "FROM survey.respondents WHERE id = ?1 RETURNING id")
                    .setParameter(1, TESS).setParameter(2, "refinish_" + System.nanoTime()).getSingleResult()).intValue();
            em.createNativeQuery(
                    "INSERT INTO survey.answers(id, survey_id, respondent_id, step, step_instance, section, section_instance, "
                            + "question_display_order, question_instance, section_question_id, question_id, display_key, display_text, "
                            + "text_value, deleted, created_dt, saved_dt) "
                            + "SELECT NEXTVAL('survey.answers_seq'), survey_id, ?2, step, step_instance, section, section_instance, "
                            + "question_display_order, question_instance, section_question_id, question_id, display_key, display_text, "
                            + "text_value, deleted, created_dt, saved_dt FROM survey.answers WHERE respondent_id = ?1")
                    .setParameter(1, TESS).setParameter(2, id).executeUpdate();
            return id;
        });
    }

    @AfterEach
    void removeCopy() {
        QuarkusTransaction.requiringNew().run(() ->
                ownerEm.createNativeQuery("DELETE FROM " + SCHEMA + ".fact_sections WHERE respondent_id = ?1")
                        .setParameter(1, respondent).executeUpdate());
        QuarkusTransaction.requiringNew().run(() -> {
            em.createNativeQuery("DELETE FROM survey.answers WHERE respondent_id = ?1").setParameter(1, respondent).executeUpdate();
            em.createNativeQuery("DELETE FROM survey.respondents WHERE id = ?1").setParameter(1, respondent).executeUpdate();
        });
    }

    private void execute(String sql) {
        QuarkusTransaction.requiringNew().run(() ->
                em.createNativeQuery(sql.replace("<R>", String.valueOf(respondent))).executeUpdate());
    }

    /** The copy's fact rows: step key, section key, and the values of the three tags, null for -1. */
    @SuppressWarnings("unchecked")
    private List<Object[]> rows() {
        return QuarkusTransaction.requiringNew().call(() -> ownerEm.createNativeQuery(
                "SELECT f.step_key, f.section_key, media.value, genre.value, ebook.value "
                        + "FROM " + SCHEMA + ".fact_sections f "
                        + "JOIN " + SCHEMA + ".dim_collection media ON media.id = f.media_interest_key "
                        + "JOIN " + SCHEMA + ".dim_collection genre ON genre.id = f.literary_genre_key "
                        + "JOIN " + SCHEMA + ".dim_collection ebook ON ebook.id = f.ebook_format_key "
                        + "WHERE f.respondent_id = ?1 ORDER BY f.step_key, f.section_key, f.step_instance, f.section_instance")
                .setParameter(1, respondent).getResultList());
    }

    private static Object[] rowWith(List<Object[]> rows, int column) {
        return rows.stream().filter(r -> r[column] != null).findFirst().orElseThrow(
                () -> new AssertionError("no fact row has a value in column " + column));
    }

    private static boolean hasRow(List<Object[]> rows, Object stepKey, Object sectionKey) {
        return rows.stream().anyMatch(r -> r[0].equals(stepKey) && r[1].equals(sectionKey));
    }

    @Test
    void given_answersChangedAndRemoved_when_theRespondentFinishesAgain_then_theFactRowsFollowTheAnswers() {
        etlService.populateFactSectionTable(respondent);
        List<Object[]> first = rows();
        Object[] reading = rowWith(first, 3);
        Object[] ebook = rowWith(first, 4);
        assertEquals("audiobook,dvd", reading[2]);
        assertEquals("scifi,mystery", reading[3]);

        // Reopened, the respondent clears their media types, changes their genres, and answers
        // the ebook section no more; finalize then purges what they removed (BR-009).
        execute("DELETE FROM survey.answers WHERE respondent_id = <R> AND section_question_id = " + MEDIA);
        execute("UPDATE survey.answers SET text_value = 'romance' WHERE respondent_id = <R> AND section_question_id = " + GENRE);
        execute("DELETE FROM survey.answers WHERE respondent_id = <R> AND step = " + EBOOK_STEP + " AND section = " + EBOOK_SECTION);
        etlService.populateFactSectionTable(respondent);

        List<Object[]> second = rows();
        Object[] readingAgain = second.stream().filter(r -> r[0].equals(reading[0]) && r[1].equals(reading[1]))
                .findFirst().orElseThrow(() -> new AssertionError("the reading section keeps its row"));
        assertEquals(null, readingAgain[2], "a removed answer no longer shows");
        assertEquals("romance", readingAgain[3], "a changed answer shows its new value");
        assertTrue(!hasRow(second, ebook[0], ebook[1]), "a section no longer answered has no row");
        assertEquals(first.size() - 1, second.size());
    }

    @Test
    void given_nothingChanged_when_theRespondentFinishesAgain_then_theSameRows() {
        etlService.populateFactSectionTable(respondent);
        List<Object[]> first = rows();

        etlService.populateFactSectionTable(respondent);

        List<Object[]> second = rows();
        assertEquals(first.size(), second.size());
        for (int i = 0; i < first.size(); i++) {
            assertEquals(java.util.Arrays.asList(first.get(i)), java.util.Arrays.asList(second.get(i)));
        }
    }

    @Test
    void given_answersTheLoadCannotMatch_when_theRespondentFinishesAgain_then_theEarlierRowsAreKept() {
        etlService.populateFactSectionTable(respondent);
        List<Object[]> first = rows();
        assertTrue(first.size() > 0);

        // With no anchor no answer matches a step version, so a rebuild would insert nothing.
        execute("UPDATE survey.respondents SET first_access_dt = NULL WHERE id = <R>");
        etlService.populateFactSectionTable(respondent);

        assertEquals(first.size(), rows().size(), "the respondent's report is not emptied");
    }
}
