package com.elicitsoftware.flow;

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
import com.elicitsoftware.LogCapture;
import com.elicitsoftware.flow.PlainViewTestSupport.StubAccessCodeService;
import com.elicitsoftware.flow.PlainViewTestSupport.StubQuestionService;
import com.elicitsoftware.flow.PlainViewTestSupport.StubSession;
import com.elicitsoftware.i18n.ElicitI18NProvider;
import com.elicitsoftware.i18n.LanguageSwitcher;
import com.elicitsoftware.i18n.LocaleSelection;
import com.elicitsoftware.model.Respondent;
import com.elicitsoftware.model.Survey;
import com.elicitsoftware.response.NavResponse;
import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.Key;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.internal.PendingJavaScriptInvocation;
import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.component.orderedlayout.FlexComponent;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.router.Location;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static com.elicitsoftware.flow.PlainViewTestSupport.activePath;
import static com.elicitsoftware.flow.PlainViewTestSupport.byId;
import static com.elicitsoftware.flow.PlainViewTestSupport.respondent;
import static com.elicitsoftware.flow.PlainViewTestSupport.survey;
import static com.elicitsoftware.flow.PlainViewTestSupport.t;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * UC-001 (enter a survey via access code): the sign-in page built by {@code MainView.open} in a
 * plain browserless UI, with hand-written stand-ins for the injected services. Covers the
 * access-code length rule (BR-001), the auto-registration notices (BR-002), the routing of an
 * active respondent to the section page and a finalized one to the report page (BR-003), the
 * record of a failed attempt (BR-020), the address replaced after a link's access code is read
 * (BR-021), the address that names a survey (BR-022), the one that names none (BR-024) and the
 * session-restore shortcut, and the language selector above the access code field (A8, BR-027;
 * UC-009 step 4).
 */
class MainViewLoginFlowTest extends PlainViewTestSupport {

    private StubSession session;
    private StubAccessCodeService accessCodes;
    private StubQuestionService questions;
    private Survey survey;

    private static final Locale SPANISH = Locale.forLanguageTag("es-419");
    private static final Locale ARABIC = Locale.forLanguageTag("ar");

    /** The languages the site offers; English alone unless a test says otherwise. */
    private List<Locale> offered = List.of(Locale.ENGLISH);

    /** The languages chosen on the page, in order. */
    private final List<Locale> chosen = new ArrayList<>();

    private final ElicitI18NProvider languages = new ElicitI18NProvider() {
        @Override
        public List<Locale> getProvidedLocales() {
            return offered;
        }
    };

    private final LocaleSelection selection = new LocaleSelection() {
        @Override
        public void apply(UI ui, Locale locale) {
            chosen.add(locale);
        }
    };

    @BeforeEach
    void stubs() {
        session = new StubSession();
        accessCodes = new StubAccessCodeService();
        questions = new StubQuestionService();
        survey = survey(7, "Family");
        accessCodes.surveys = List.of(survey);
    }

    /** Where the last {@link #open} sent an already signed-in respondent, or null. */
    private String forward;

    /** The page at {@code /}. */
    private MainView build() {
        return open(null, null);
    }

    /** The page at {@code /<segment>} or {@code /<segment>/<code>}. */
    private MainView open(String segment, String code) {
        String address = segment == null ? "" : code == null ? segment : segment + "/" + code;
        return open(segment, code, address);
    }

    private MainView open(String segment, String code, String address) {
        MainView view = new MainView();
        view.sessionDataService = session;
        view.accessCodeService = accessCodes;
        view.questionService = questions;
        view.localeSelection = selection;
        view.i18nProvider = languages;
        UI.getCurrent().add(view);
        forward = view.open(segment, code, new Location(address));
        return view;
    }

    private TextField accessCodeField(MainView view) {
        return byId(view, "login-access-code-field", TextField.class);
    }

    private Button loginButton(MainView view) {
        return byId(view, "login-button", Button.class);
    }

    private String onlyNotification() {
        List<Notification> notifications = $(Notification.class).all();
        assertEquals(1, notifications.size(), "exactly one notification expected");
        return test(notifications.get(0)).getText();
    }

    private static NavResponse nav() {
        return new NavResponse(null, null, List.of(), null);
    }

    private StubSession completeSession(boolean active) {
        StubSession s = new StubSession();
        s.setSurveyId(7);
        s.setRespondent(respondent(3, survey, active));
        s.setNavResponse(nav());
        return s;
    }

    @Test
    void given_noSessionAndNothingToRestore_when_init_then_loginFormIsBuilt() {
        MainView view = build();

        assertEquals(1, session.restoreCalls, "an empty session must try the HTTP session first");
        assertEquals(FlexComponent.Alignment.CENTER, view.getAlignItems());
        TextField field = accessCodeField(view);
        assertNotNull(field);
        assertEquals(t("mainView.txtAccessCode"), field.getLabel());
        assertEquals(t("mainView.txtAccessCode.tooltip"), field.getTooltip().getText());
        assertTrue(field.getThemeNames().contains("bordered"));
        assertTrue(field.getThemeNames().contains("small"));
        assertTrue(field.isAutofocus());
        Button login = loginButton(view);
        assertEquals(t("mainView.btnLogin"), login.getText());
        assertTrue(login.getThemeNames().contains(ButtonVariant.LUMO_PRIMARY.getVariantName()));
        assertSame(field.getParent().orElseThrow(), login.getParent().orElseThrow(),
                "the field and the button share the login layout");
        VerticalLayout loginLayout = (VerticalLayout) field.getParent().orElseThrow();
        assertEquals(FlexComponent.Alignment.CENTER, loginLayout.getAlignItems());
        assertEquals(t("mainView.pageTitle"), view.getPageTitle());
        assertEquals(List.of(), questions.initCalls);
    }

    @Test
    void given_restorableActiveRespondent_when_init_then_navigatesToSectionWithoutBuildingForm() {
        StubSession stored = completeSession(true);
        session.restorable = stored;

        MainView view = build();

        assertEquals("section", forward);
        assertEquals(0, view.getComponentCount(), "a restored sign-in builds no form");
    }

    @Test
    void given_restorableFinalizedRespondent_when_init_then_navigatesToReport() {
        session.restorable = completeSession(false);

        MainView view = build();

        assertEquals("report", forward);
        assertEquals(0, view.getComponentCount());
    }

    @Test
    void given_restoredSessionWithoutRespondent_when_init_then_loginFormIsBuilt() {
        StubSession stored = new StubSession();
        stored.setSurveyId(7);
        session.restorable = stored;

        MainView view = build();

        assertEquals(1, session.restoreCalls);
        assertNotNull(accessCodeField(view));
        assertNull(forward);
    }

    @Test
    void given_completeSessionWithActiveRespondent_when_init_then_navigatesToSectionWithoutRestoring() {
        session = completeSession(true);

        MainView view = build();

        assertEquals(0, session.restoreCalls, "complete session data needs no restore");
        assertEquals("section", forward);
        assertEquals(0, view.getComponentCount());
    }

    @Test
    void given_completeSessionWithFinalizedRespondent_when_init_then_navigatesToReport() {
        session = completeSession(false);

        MainView view = build();

        assertEquals("report", forward);
        assertEquals(0, view.getComponentCount());
    }

    @Test
    void given_partialSession_when_init_then_neitherRestoresNorNavigates() {
        session.setSurveyId(7);
        session.setRespondent(respondent(3, survey, true));

        MainView view = build();

        assertEquals(0, session.restoreCalls, "partial session data is not overwritten by a restore");
        assertNull(forward);
        assertNotNull(accessCodeField(view));
    }

    @Test
    void given_partialSessionWithOnlyNavResponse_when_init_then_buildsForm() {
        session.setNavResponse(nav());

        MainView view = build();

        assertEquals(0, session.restoreCalls);
        assertNotNull(accessCodeField(view));
    }

    @Test
    void given_partialSessionWithOnlyRespondent_when_init_then_buildsForm() {
        session.setRespondent(respondent(3, survey, true));

        MainView view = build();

        assertEquals(0, session.restoreCalls);
        assertNotNull(accessCodeField(view));
    }

    @Test
    void given_autoRegisterDisabled_when_init_then_noAutoRegisterNotices() {
        MainView view = build();

        assertEquals(1, view.getComponentCount(), "only the login layout");
        assertTrue(view.getComponentAt(0) instanceof VerticalLayout);
    }

    @Test
    void given_autoRegisterEnabled_when_init_then_instructionsPrecedeTheLoginLayoutAndNoWarningFollows() {
        accessCodes.autoRegisterFlag = true;

        MainView view = build();

        assertEquals(2, view.getComponentCount(), "UC-001 A2: a site's choice, so no warning (BR-002)");
        Component first = view.getComponentAt(0);
        assertTrue(first instanceof Div);
        assertTrue(view.getComponentAt(1) instanceof VerticalLayout);
        assertEquals(t("mainView.autoRegister.instructions"), first.getElement().getProperty("innerHTML"));
    }

    @Test
    void given_noSurveys_when_init_then_emptyMessageShownAndNoSurveySelected() {
        accessCodes.surveys = List.of();

        MainView view = build();

        VerticalLayout loginLayout = (VerticalLayout) view.getComponentAt(0);
        assertTrue(loginLayout.getComponentAt(0) instanceof Paragraph);
        assertEquals(t("mainView.surveys.isEmpty"), ((Paragraph) loginLayout.getComponentAt(0)).getText());
        assertNull(session.getSurveyId());
    }

    @Test
    void given_oneSurvey_when_init_then_onlyTheAccessCodeFieldAndTheButtonAreShown() {
        MainView view = build();

        assertNull(session.getSurveyId(), "nothing is stored before a sign-in");
        VerticalLayout loginLayout = (VerticalLayout) view.getComponentAt(0);
        assertEquals(2, loginLayout.getComponentCount(), "access code field and button only");
    }

    // UC-001 BR-024: no address lists the surveys, and one that names none looks like any other.
    @Test
    void given_severalSurveys_when_openedAtRootAtAPathOrAtAnUnknownPath_then_thePageIsTheSameAndNamesNoSurvey() {
        accessCodes.surveys = List.of(survey, survey(9, "Other"));

        for (String segment : new String[]{null, "other", "no-such-survey"}) {
            MainView view = open(segment, null);

            assertEquals(1, view.getComponentCount(), "only the login layout at " + segment);
            VerticalLayout loginLayout = (VerticalLayout) view.getComponentAt(0);
            assertEquals(2, loginLayout.getComponentCount(), "access code field and button only at " + segment);
            assertNull(byId(view, "login-survey-select", Component.class), "no survey picker at " + segment);
        }
    }

    // UC-001 BR-022: the first segment names the survey the sign-in is for.
    @Test
    void given_severalSurveys_when_signedInAtASurveysPath_then_thatSurveyIsUsed() {
        Survey other = survey(9, "Other");
        accessCodes.surveys = List.of(survey, other);
        accessCodes.loginAnswer = (s, c) -> respondent(4, other, true);
        questions.initAnswers.add(nav());
        MainView view = open("other", null);
        accessCodeField(view).setValue("abcdef");

        test(loginButton(view)).click();

        assertEquals(List.of("9:abcdef"), accessCodes.logins);
        assertEquals(List.of(), accessCodes.anySurveyLogins);
        assertEquals(9, session.getSurveyId());
        assertEquals("section", activePath());
    }

    @Test
    void given_aPathInAnotherCase_when_opened_then_itNamesTheSameSurvey() {
        Survey other = survey(9, "Other");
        accessCodes.surveys = List.of(survey, other);
        MainView view = open("OTHER", null);
        accessCodeField(view).setValue("abcdef");

        test(loginButton(view)).click();

        assertEquals(List.of("9:abcdef"), accessCodes.logins);
    }

    // UC-001 A7, BR-024: with several surveys and none named, the code is looked up across all.
    @Test
    void given_severalSurveysAndNoneNamed_when_theCodeBelongsToOneRespondent_then_theyAreSignedInToTheirSurvey() {
        Survey other = survey(9, "Other");
        accessCodes.surveys = List.of(survey, other);
        accessCodes.anySurveyAnswer = c -> respondent(4, other, false);
        questions.initAnswers.add(nav());
        MainView view = build();
        accessCodeField(view).setValue("abcdef");

        test(loginButton(view)).click();

        assertEquals(List.of("abcdef"), accessCodes.anySurveyLogins);
        assertEquals(List.of(), accessCodes.logins, "no survey was chosen for the respondent");
        assertEquals(9, session.getSurveyId());
        assertEquals("report", activePath());
    }

    @Test
    void given_severalSurveysAndAnUnknownPath_when_loginClicked_then_theCodeIsLookedUpAcrossAllSurveys() {
        accessCodes.surveys = List.of(survey, survey(9, "Other"));
        MainView view = open("no-such-survey", null);
        accessCodeField(view).setValue("abcdef");

        test(loginButton(view)).click();

        assertEquals(List.of("abcdef"), accessCodes.anySurveyLogins);
        assertEquals(t("mainView.error.invalidAccessCode"), onlyNotification());
        assertEquals(List.of("null:1"), accessCodes.failures, "BR-020: counted under no survey");
    }

    // UC-001 A2: auto-registration needs a survey to register in.
    @Test
    void given_autoRegisterAndSeveralSurveys_when_noSurveyIsNamed_then_noInstructionsAreShown() {
        accessCodes.autoRegisterFlag = true;
        accessCodes.surveys = List.of(survey, survey(9, "Other"));

        assertEquals(1, build().getComponentCount());
        assertEquals(2, open("other", null).getComponentCount(), "the survey's own address registers");
    }

    // UC-001 A5: the address of another survey is a request to sign in to that one.
    @Test
    void given_completeSession_when_anotherSurveysPathIsOpened_then_itsLoginIsShown() {
        accessCodes.surveys = List.of(survey, survey(9, "Other"));
        session = completeSession(true);

        MainView view = open("other", null);

        assertNull(forward);
        assertNotNull(accessCodeField(view));
    }

    @Test
    void given_completeSession_when_itsOwnSurveysPathOrAnUnknownOneIsOpened_then_theRespondentIsSentOn() {
        accessCodes.surveys = List.of(survey, survey(9, "Other"));
        session = completeSession(true);

        open("family", null);
        assertEquals("section", forward);
        open("no-such-survey", null);
        assertEquals("section", forward);
    }

    // UC-001 A5, A6, BR-026: a link with another respondent's code ends the session and shows the login.
    @Test
    void given_completeSession_when_aLinkCarriesAnotherCode_then_theSessionEndsAndTheLoginHoldsThatCode() {
        for (boolean active : new boolean[]{true, false}) {
            session = completeSession(active);

            MainView view = open("family", "other1");

            assertNull(forward, "active: " + active);
            assertEquals("other1", accessCodeField(view).getValue());
            assertNull(session.getRespondent(), "the earlier respondent is signed out");
            assertNull(session.getNavResponse());
            assertEquals("family", session.getHomePath());
        }
        assertEquals(List.of(), accessCodes.logins, "BR-026: the code is not looked up before Login");
        assertEquals(List.of(), accessCodes.failures, "BR-020: opening a link is not an attempt");
    }

    // UC-001 BR-026: the same for a session restored from an earlier tab or before a refresh.
    @Test
    void given_restorableSession_when_aLinkCarriesAnotherCode_then_theLoginIsShown() {
        session.restorable = completeSession(true);

        MainView view = open("family", "other1");

        assertNull(forward);
        assertEquals("other1", accessCodeField(view).getValue());
        assertEquals(1, session.clearCalls, "the stored session is cleared, so a reload does not restore it");
    }

    // UC-001 BR-026: signing in there signs in the respondent of the link.
    @Test
    void given_aLinkWithAnotherCode_when_loginClicked_then_thatRespondentIsSignedIn() {
        session = completeSession(true);
        accessCodes.loginAnswer = (s, c) -> "other1".equals(c) ? respondent(4, survey, true) : null;
        MainView view = open("family", "other1");

        test(loginButton(view)).click();

        assertEquals(List.of("7:other1"), accessCodes.logins);
        assertEquals(4, session.getRespondent().id);
        assertEquals("section", activePath());
    }

    // UC-001 A5, BR-001: the respondent's own link continues the session; codes are case-sensitive.
    @Test
    void given_completeSession_when_theLinkCarriesItsOwnCode_then_theRespondentIsSentOn() {
        session = completeSession(true);

        open("family", "code3");
        assertEquals("section", forward);
        assertEquals(0, session.clearCalls);

        open("family", "CODE3");
        assertNull(forward);
    }

    // UC-001 BR-022: the header, the menu and a logout lead back to the address that was entered.
    @Test
    void given_aPath_when_opened_then_itIsRememberedAsTheWayBack() {
        open("family", null);
        assertEquals("family", session.getHomePath());

        build();
        assertEquals("", session.getHomePath());
    }

    @Test
    void given_blankAccessCode_when_entered_then_emptyErrorShown() {
        MainView view = build();
        TextField field = accessCodeField(view);
        field.setValue("abcde");

        field.setValue("   ");

        assertTrue(field.isInvalid());
        assertEquals(t("mainView.accessCode.empty"), field.getErrorMessage());
    }

    @Test
    void given_fourCharacterAccessCode_when_entered_then_tooShortErrorShown() {
        MainView view = build();
        TextField field = accessCodeField(view);

        field.setValue("abcd");

        assertTrue(field.isInvalid());
        assertEquals(t("mainView.accessCode.tooShort"), field.getErrorMessage());
    }

    @Test
    void given_fiveCharacterAccessCode_when_entered_then_accepted() {
        MainView view = build();
        TextField field = accessCodeField(view);
        field.setValue("abcd");

        field.setValue("abcde");

        assertFalse(field.isInvalid());
        assertTrue(field.getErrorMessage() == null || field.getErrorMessage().isEmpty(),
                "the earlier error is cleared");
    }

    @Test
    void given_twelveCharacterAccessCode_when_entered_then_accepted() {
        MainView view = build();
        TextField field = accessCodeField(view);
        field.setValue("abcd");

        field.setValue("abcdefghijkl");

        assertFalse(field.isInvalid());
    }

    @Test
    void given_thirteenCharacterAccessCode_when_entered_then_tooLongErrorShown() {
        MainView view = build();
        TextField field = accessCodeField(view);

        field.setValue("abcdefghijklm");

        assertTrue(field.isInvalid());
        assertEquals(t("mainView.accessCode.tooLong"), field.getErrorMessage());
    }

    @Test
    void given_noSurveys_when_loginClicked_then_noSurveysMessageShownAndNoLoginAttempted() {
        // UC-001 (#160): there is no survey to sign in to, so the respondent is told so.
        accessCodes.surveys = List.of();
        MainView view = build();
        accessCodeField(view).setValue("abcdef");

        test(loginButton(view)).click();

        assertEquals(t("mainView.surveys.isEmpty"), onlyNotification());
        assertEquals(List.of(), accessCodes.logins);
        assertEquals(0, session.clearCalls);
    }

    @Test
    void given_noAccessCode_when_loginClicked_then_fixErrorsShownAndNoLoginAttempted() {
        MainView view = build();

        test(loginButton(view)).click();

        assertEquals(t("mainView.error.fixErrors"), onlyNotification());
        assertEquals(List.of(), accessCodes.logins);
        assertEquals(0, session.clearCalls);
    }

    @Test
    void given_tooShortAccessCode_when_loginClicked_then_noLoginAttempted() {
        MainView view = build();
        accessCodeField(view).setValue("abc");

        test(loginButton(view)).click();

        assertEquals(t("mainView.error.fixErrors"), onlyNotification());
        assertEquals(List.of(), accessCodes.logins);
    }

    @Test
    void given_validButUnknownAccessCode_when_loginClicked_then_invalidAccessCodeShown() {
        MainView view = build();
        accessCodeField(view).setValue("abcdef");

        test(loginButton(view)).click();

        assertEquals(List.of("7:abcdef"), accessCodes.logins);
        assertEquals(t("mainView.error.invalidAccessCode"), onlyNotification());
        assertEquals(1, session.clearCalls, "the session is cleared before a fresh sign-in");
        assertNull(session.getSurveyId(), "a failed sign-in leaves no survey in the session");
        assertNull(session.getRespondent());
        assertEquals("", activePath());
    }

    // UC-001 A1, BR-020: a failed attempt is logged at WARN and counted, without the code typed.
    @Test
    void given_unknownAccessCode_when_loginClicked_then_theFailureIsLoggedAndCountedWithoutTheCode() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        Metrics.addRegistry(registry);
        try (LogCapture log = LogCapture.of(AccessCodeService.class)) {
            MainView view = build();
            accessCodeField(view).setValue("zq9secret");

            test(loginButton(view)).click();
            test(loginButton(view)).click();

            assertEquals(List.of("7:1", "7:2"), accessCodes.failures);
            List<String> warnings = log.messages(LogCapture.WARN);
            assertEquals(2, warnings.size());
            assertTrue(warnings.get(0).contains("survey 7"), warnings.get(0));
            assertTrue(warnings.get(1).contains("2 on this page"), warnings.get(1));
            assertTrue(warnings.stream().noneMatch(w -> w.contains("zq9secret")), "the typed code is never logged");
            assertEquals(2.0, registry.get(AccessCodeService.FAILED_LOGIN_COUNTER).tag("survey", "7").counter().count());
        } finally {
            Metrics.removeRegistry(registry);
        }
    }

    // UC-001 BR-020: a successful sign-in is neither logged as a failure nor counted.
    @Test
    void given_knownAccessCode_when_loginClicked_then_noFailureIsRecorded() {
        accessCodes.loginAnswer = (s, c) -> respondent(3, survey, true);
        questions.initAnswers.add(nav());
        try (LogCapture log = LogCapture.of(AccessCodeService.class)) {
            MainView view = build();
            accessCodeField(view).setValue("abcdef");

            test(loginButton(view)).click();

            assertEquals(List.of(), accessCodes.failures);
            assertEquals(List.of(), log.messages(LogCapture.WARN));
        }
    }

    // UC-001 BR-020: a session restore that finds no respondent is not a sign-in attempt.
    @Test
    void given_restoredSessionWithoutRespondent_when_init_then_noFailureIsRecorded() {
        StubSession stored = new StubSession();
        stored.setSurveyId(7);
        session.restorable = stored;

        build();

        assertEquals(List.of(), accessCodes.failures);
    }

    @Test
    void given_activeRespondentsAccessCode_when_loginClicked_then_sessionSeededAndSectionShown() {
        Respondent respondent = respondent(3, survey, true);
        accessCodes.loginAnswer = (s, c) -> respondent;
        NavResponse nav = nav();
        questions.initAnswers.add(nav);
        session.setRespondent(respondent(99, survey, true));
        MainView view = build();
        accessCodeField(view).setValue("abcdef");

        test(loginButton(view)).click();

        assertEquals(1, session.clearCalls);
        assertSame(respondent, session.getRespondent());
        assertSame(nav, session.getNavResponse());
        assertEquals(List.of("3:0001-0001"), questions.initCalls);
        assertEquals("section", activePath());
        assertEquals(0, $(Notification.class).all().size());
    }

    @Test
    void given_finalizedRespondentsAccessCode_when_enterPressed_then_reportShown() {
        accessCodes.loginAnswer = (s, c) -> respondent(4, survey, false);
        questions.initAnswers.add(nav());
        MainView view = build();
        accessCodeField(view).setValue("abcdef");

        fireShortcut(Key.ENTER);

        assertEquals(List.of("7:abcdef"), accessCodes.logins);
        assertEquals("report", activePath());
    }

    // UC-001 A6: /<survey path>/<access code> fills the field.
    @Test
    void given_aSurveysPathWithAccessCode_when_opened_then_fieldIsFilled() {
        MainView view = open("family", "abcdef");

        assertEquals("abcdef", accessCodeField(view).getValue());
        assertFalse(accessCodeField(view).isInvalid());
    }

    // UC-001 A6, BR-021: once the code is in the field, the address is replaced with the one
    // without it, so the code is left neither in the address bar nor in the history.
    @Test
    void given_aSurveysPathWithAccessCode_when_opened_then_theAddressIsReplacedWithThePath() {
        pendingJsText();

        open("family", "abcdef");

        String js = pendingJsText();
        assertTrue(js.contains("replaceState") || js.contains("replace"), js);
        assertTrue(js.contains("family"), js);
        assertFalse(js.contains("abcdef"), "the replaced address does not carry the code: " + js);
    }

    @Test
    void given_aSurveysPathWithAccessCodeAndLanguage_when_opened_then_theLanguageSurvivesTheReplace() {
        pendingJsText();

        open("family", "abcdef", "family/abcdef?lang=es-419");

        String js = pendingJsText();
        assertTrue(js.contains("family?lang=es-419"), js);
        assertFalse(js.contains("abcdef"), js);
    }

    // UC-001 BR-024: a first segment that is no survey's path is treated the same way.
    @Test
    void given_anUnknownPathWithAccessCode_when_opened_then_fieldIsFilledAndTheAddressKeepsTheSegment() {
        accessCodes.surveys = List.of(survey, survey(9, "Other"));
        pendingJsText();

        MainView view = open("login", "abcdef");

        assertEquals("abcdef", accessCodeField(view).getValue());
        String js = pendingJsText();
        assertTrue(js.contains("login"), js);
        assertFalse(js.contains("abcdef"), js);
    }

    @Test
    void given_aPathWithoutAccessCode_when_opened_then_theAddressIsLeftAloneAndTheFieldEmpty() {
        pendingJsText();

        MainView view = open("family", null);
        assertEquals("", accessCodeField(view).getValue());
        view = open("family", "  ");
        assertEquals("", accessCodeField(view).getValue());

        assertFalse(pendingJsText().contains("replace"));
    }

    // ------------------------------------------------------------------ UC-001 A8, BR-027

    private LanguageSwitcher languageSelector(MainView view) {
        return byId(view, LanguageSwitcher.SIGN_IN_ID, LanguageSwitcher.class);
    }

    // UC-001 A8, UC-009 step 4: the language choice sits directly above the access code field.
    @Test
    void given_severalLanguages_when_opened_then_theSelectorIsDirectlyAboveTheAccessCodeField() {
        offered = List.of(Locale.ENGLISH, ARABIC, SPANISH);

        MainView view = build();

        VerticalLayout loginLayout = (VerticalLayout) view.getComponentAt(0);
        assertEquals(3, loginLayout.getComponentCount(), "selector, access code field and button");
        LanguageSwitcher selector = languageSelector(view);
        assertSame(selector, loginLayout.getComponentAt(0));
        assertSame(accessCodeField(view), loginLayout.getComponentAt(1));
        assertEquals(offered, selector.getListDataView().getItems().toList(), "the header's languages (UC-009 BR-002)");
        assertEquals(Locale.ENGLISH, selector.getValue(), "it shows the language in force");
    }

    // UC-001 BR-027: with auto-registration on, the selector sits between the instructions and the field.
    @Test
    void given_autoRegisterAndSeveralLanguages_when_opened_then_theSelectorFollowsTheInstructions() {
        offered = List.of(Locale.ENGLISH, SPANISH);
        accessCodes.autoRegisterFlag = true;

        MainView view = build();

        assertTrue(view.getComponentAt(0) instanceof Div, "the instructions come first");
        VerticalLayout loginLayout = (VerticalLayout) view.getComponentAt(1);
        assertSame(languageSelector(view), loginLayout.getComponentAt(0));
        assertSame(accessCodeField(view), loginLayout.getComponentAt(1));
    }

    // UC-001 BR-027: where there are no surveys, the message stays first and the selector still
    // sits directly above the field.
    @Test
    void given_noSurveysAndSeveralLanguages_when_opened_then_theSelectorIsBetweenTheMessageAndTheField() {
        offered = List.of(Locale.ENGLISH, SPANISH);
        accessCodes.surveys = List.of();

        MainView view = build();

        VerticalLayout loginLayout = (VerticalLayout) view.getComponentAt(0);
        assertTrue(loginLayout.getComponentAt(0) instanceof Paragraph);
        assertSame(languageSelector(view), loginLayout.getComponentAt(1));
        assertSame(accessCodeField(view), loginLayout.getComponentAt(2));
    }

    // UC-001 BR-027: a site offering English alone shows no selector above the field.
    @Test
    void given_englishOnly_when_opened_then_noSelectorAboveTheField() {
        MainView view = build();

        assertNull(languageSelector(view));
    }

    // UC-001 BR-027, UC-009 BR-003: the language in force is the one shown, a link's included.
    @Test
    void given_theLinksLanguageInForce_when_opened_then_theSelectorShowsIt() {
        offered = List.of(Locale.ENGLISH, ARABIC, SPANISH);
        UI.getCurrent().setLocale(SPANISH);

        MainView view = open("family", null, "family?lang=es-419");

        assertEquals(SPANISH, languageSelector(view).getValue());
    }

    // UC-001 A8, BR-027: choosing a language there is the header's choice, and what was typed
    // is in the field again once the page is redisplayed.
    @Test
    void given_aTypedCode_when_aLanguageIsChosenAboveTheField_then_itIsAppliedAndTheCodeSurvivesTheReload() {
        offered = List.of(Locale.ENGLISH, ARABIC, SPANISH);
        MainView view = build();
        test(accessCodeField(view)).setValue("abcdef");

        test(languageSelector(view)).selectItem(ARABIC.getDisplayName(ARABIC));

        assertEquals(List.of(ARABIC), chosen, "remembered for the session as the header's choice is (UC-009 BR-007)");
        MainView reloaded = build();

        assertEquals("abcdef", accessCodeField(reloaded).getValue());
        assertFalse(accessCodeField(reloaded).isInvalid());
        assertNull(UI.getCurrent().getSession().getAttribute(MainView.TYPED_CODE_ATTRIBUTE),
                "kept for the one reload only");
        assertEquals("", accessCodeField(build()).getValue(), "a later visit starts empty");
        assertEquals(List.of(), accessCodes.failures, "nothing is looked up or counted before Login (BR-020)");
    }

    // UC-001 BR-027: an empty field leaves nothing behind.
    @Test
    void given_anEmptyField_when_aLanguageIsChosen_then_nothingIsKept() {
        offered = List.of(Locale.ENGLISH, ARABIC);
        MainView view = build();

        test(languageSelector(view)).selectItem(ARABIC.getDisplayName(ARABIC));

        assertEquals(List.of(ARABIC), chosen);
        assertNull(UI.getCurrent().getSession().getAttribute(MainView.TYPED_CODE_ATTRIBUTE));
    }

    // UC-001 BR-027: a code whose reload never came is not shown to whoever opens the page later.
    @Test
    void given_aKeptCodeOlderThanAMinute_when_opened_then_itIsDroppedUnused() {
        UI.getCurrent().getSession().setAttribute(MainView.TYPED_CODE_ATTRIBUTE,
                new MainView.TypedCode("abcdef", System.currentTimeMillis() - MainView.TYPED_CODE_MILLIS - 1_000));

        MainView view = build();

        assertEquals("", accessCodeField(view).getValue());
        assertNull(UI.getCurrent().getSession().getAttribute(MainView.TYPED_CODE_ATTRIBUTE));
    }

    // UC-001 BR-027, A6: a link's own code wins over one kept from before, which is dropped.
    @Test
    void given_aKeptCode_when_aLinkCarriesAnother_then_theLinksCodeIsInTheField() {
        UI.getCurrent().getSession().setAttribute(MainView.TYPED_CODE_ATTRIBUTE,
                new MainView.TypedCode("abcdef", System.currentTimeMillis()));

        MainView view = open("family", "uvwxyz");

        assertEquals("uvwxyz", accessCodeField(view).getValue());
        assertNull(UI.getCurrent().getSession().getAttribute(MainView.TYPED_CODE_ATTRIBUTE));
    }

    private static String pendingJsText() {
        StringBuilder sb = new StringBuilder();
        for (PendingJavaScriptInvocation invocation : UI.getCurrent().getInternals().dumpPendingJavaScriptInvocations()) {
            sb.append(invocation.getInvocation().getExpression()).append(' ')
                    .append(invocation.getInvocation().getParameters()).append('\n');
        }
        return sb.toString();
    }
}
