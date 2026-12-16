package com.elicitsoftware.survey;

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

import com.elicitsoftware.AccessCodeService;
import com.elicitsoftware.RandomStringGenerator;
import com.elicitsoftware.model.Respondent;
import com.elicitsoftware.model.Survey;
import com.elicitsoftware.response.AddResponse;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.common.QuarkusTestResource;
import com.elicitsoftware.PostgresTestResource;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * UC-001: Enter Survey via Access Code — covers survey lookup, access code issuance,
 * and login (including auto-register) via AccessCodeService.
 */
@QuarkusTest
@QuarkusTestResource(PostgresTestResource.class)
public class AccessCodeServiceTest {

    @Inject
    AccessCodeService service;


    @Test
    // UC-001: survey selector population
    public void testGetSurveys() {
        var surveys = service.getSurveys();
        assertNotNull(surveys);
        assertTrue(surveys.containsKey("Surveys"));
    }

    @Test
    // UC-001: survey lookup by id
    public void testGetSurvey() {
        Survey survey = service.getSurvey(1);
        assertNotNull(survey);
    }

    @Test
    @Transactional
    // UC-001: access code issuance for a valid survey
    public void testPutAccessCode() {
        AddResponse response = service.putAccessCode(1);
        assertNotNull(response.getAccessCode());
        assertNull(response.getError());
    }

    @Test
    @Transactional
    // UC-001 main success scenario: an issued access code is stored on the respondent and
    // logging in with it returns that same respondent, with the login recorded.
    public void testLoginWithIssuedAccessCode() {
        AddResponse response = service.putAccessCode(1);
        String accessCode = response.getAccessCode();
        assertNotNull(accessCode);

        Respondent stored = Respondent.findBySurveyAndAccessCode(1, accessCode);
        assertNotNull(stored);
        assertEquals(response.getRespondentId(), stored.id);
        assertEquals(accessCode, stored.accessCode);

        stored.active = true;
        Respondent loggedIn = service.login(1, accessCode);
        assertNotNull(loggedIn);
        assertEquals(stored.id, loggedIn.id);
        assertEquals(1, loggedIn.logins);
        assertNotNull(loggedIn.firstAccessDt);
    }

    @Test
    @Transactional
    // UC-001 A7, BR-024: at an address that names no survey, a code that belongs to exactly one
    // respondent signs that respondent in, with the login recorded.
    public void testLoginAnySurveyWithACodeOfOneRespondent() {
        String accessCode = service.putAccessCode(1).getAccessCode();
        Respondent stored = Respondent.findBySurveyAndAccessCode(1, accessCode);
        stored.active = true;

        Respondent loggedIn = service.loginAnySurvey(accessCode);

        assertNotNull(loggedIn);
        assertEquals(stored.id, loggedIn.id);
        assertEquals(1, loggedIn.survey.id);
        assertEquals(1, loggedIn.logins);
        assertNotNull(loggedIn.firstAccessDt);
        assertTrue(Hibernate.isInitialized(loggedIn.survey.reports), "UC-005 BR-014: the report page reads them");
    }

    @Test
    @Transactional
    // UC-001 A7, BR-024: an unknown code is nobody, and nobody is auto-registered without a
    // survey even though the test profile has auto-registration on.
    public void testLoginAnySurveyWithAnUnknownCodeRegistersNobody() {
        String accessCode = new RandomStringGenerator(10).nextString();

        assertNull(service.loginAnySurvey(accessCode));
        assertEquals(0, Respondent.count("accessCode", accessCode));
    }

    @Test
    @Transactional
    // UC-001 A7, BR-024: access codes are unique within a survey only. A code held in two
    // surveys is refused where no survey is named, and still works at each survey's own address.
    public void testLoginAnySurveyWithACodeHeldInTwoSurveysIsRefused() {
        String accessCode = new RandomStringGenerator(10).nextString();
        Survey other = Survey.find("id <> 1").firstResult();
        assertNotNull(other, "the fixtures seed more than one survey");
        Respondent first = service.login(1, accessCode);
        Respondent second = service.login(other.id, accessCode);
        assertNotEquals(first.id, second.id);

        assertNull(service.loginAnySurvey(accessCode));
        assertEquals(first.id, service.login(1, accessCode).id);
    }

    @Test
    // UC-001 BR-022: the path is read from the survey row; the fixture gives the library survey one.
    public void testSurveysCarryTheirPath() {
        assertTrue(service.getSurveys().get("Surveys").stream()
                .anyMatch(s -> "library-card-reg".equals(s.urlPath)));
    }

    @Test
    @Transactional
    // UC-001 A-flow: access code issuance fails for an invalid survey id
    public void testAddAccessCodeForInvalidSurvey() {
        // A small hardcoded id (e.g. 3) previously collided with fixture-inserted survey rows
        // added for other tests. Integer.MAX_VALUE can never be a real fixture id.
        AddResponse response = service.addAccessCode(Integer.MAX_VALUE);
        assertEquals("Error Generating Access Code", response.getError());
    }

    @Test
    @Transactional
    // UC-004: deactivate() sets Respondent.active = false (finalize path, separate from QuestionService.finalize)
    public void testDeactivate() {
        Respondent user = service.deactivate(1);
        assertFalse(user.active);
    }

    @Test
    @Transactional
    // UC-001 main success scenario: unrecognized access code + auto-register enabled creates an active respondent
    public void testLoginWithAutoRegister() {

        RandomStringGenerator generator = new RandomStringGenerator(10);
        Respondent user = service.login(1, generator.nextString());
        assertNotNull(user);
        assertTrue(user.active);
    }

    @Test
    // UC-001 A2, UC-005 BR-014: an auto-registered respondent leaves login() with its survey's
    // reports loaded, like a registered one, so the report page can read them after the
    // transaction is over. Not @Transactional: the respondent must be detached here (#254).
    public void testAutoRegisteredRespondentCarriesTheSurveysReports() {
        Respondent user = service.login(1, new RandomStringGenerator(10).nextString());
        assertNotNull(user);
        assertTrue(Hibernate.isInitialized(user.survey.reports));
        assertDoesNotThrow(() -> user.survey.reports.isEmpty());
    }

    @Test
    // UC-005 BR-014: the same holds for a respondent who was registered beforehand.
    public void testRegisteredRespondentCarriesTheSurveysReports() {
        String accessCode = service.putAccessCode(1).getAccessCode();
        Respondent user = service.login(1, accessCode);
        assertNotNull(user);
        assertTrue(Hibernate.isInitialized(user.survey.reports));
        assertDoesNotThrow(() -> user.survey.reports.isEmpty());
    }
}
