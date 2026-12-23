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

import com.elicitsoftware.QuestionService;
import com.elicitsoftware.AccessCodeService;
import com.elicitsoftware.UISessionDataService;
import com.elicitsoftware.i18n.ElicitI18NProvider;
import com.elicitsoftware.i18n.LanguageSwitcher;
import com.elicitsoftware.i18n.LocaleSelection;
import com.elicitsoftware.model.Respondent;
import com.elicitsoftware.model.Survey;
import com.elicitsoftware.response.NavResponse;
import com.vaadin.flow.component.Key;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.component.textfield.TextFieldVariant;
import com.vaadin.flow.router.BeforeEnterEvent;
import com.vaadin.flow.router.BeforeEnterObserver;
import com.vaadin.flow.router.HasDynamicTitle;
import com.vaadin.flow.router.Location;
import com.vaadin.flow.router.Route;
import com.vaadin.flow.server.VaadinSession;
import com.vaadin.quarkus.annotation.NormalUIScoped;
import com.vaadin.quarkus.annotation.VaadinServiceEnabled;
import jakarta.inject.Inject;

import java.util.List;
import java.util.Locale;

/**
 * The login page (UC-001). It is served at three kinds of address:
 * <ul>
 *   <li>{@code /<survey path>}: the login of the survey with that path (BR-022);</li>
 *   <li>{@code /<survey path>/<access code>}: the same, with the access code filled in from an
 *       invitation link (A6, BR-021);</li>
 *   <li>{@code /}, or a first segment that is no survey's path: a login that names no survey
 *       (A7, BR-024). With one survey it signs in to that survey; with several the access code
 *       is looked up across all of them.</li>
 * </ul>
 * No address lists the surveys, and an address that names no survey looks and answers the same
 * as {@code /}, so the paths in use cannot be found by trying them.
 * <p>
 * The view is UI-scoped, so one instance serves every visit in a browser tab: the page is built
 * again each time it is entered, from the address it was entered at.
 */
@Route(value = ":" + MainView.SURVEY + "?/:" + MainView.CODE + "?", layout = MainLayout.class)
@NormalUIScoped
public class MainView extends VerticalLayout implements HasDynamicTitle, BeforeEnterObserver {

    /** Route parameter: the first segment, a survey's path. */
    static final String SURVEY = "survey";

    /** Route parameter: the second segment, the access code of an invitation link. */
    static final String CODE = "code";

    @Inject
    AccessCodeService accessCodeService;

    /** How many sign-in attempts have failed on this page (UC-001 BR-020). */
    private int failedAttempts;

    @Inject
    QuestionService questionService;

    @Inject
    UISessionDataService sessionDataService;

    /** Remembers the language chosen above the access code field (UC-001 A8, UC-009). */
    @Inject
    LocaleSelection localeSelection;

    /** Supplies the languages that selector offers. */
    @Inject
    @VaadinServiceEnabled
    ElicitI18NProvider i18nProvider;

    /**
     * Session attribute holding what was in the access code field when the language was changed
     * on this page, for the reload that follows (UC-001 BR-027).
     */
    static final String TYPED_CODE_ATTRIBUTE = "elicit.login.typedAccessCode";

    /** How long a kept access code waits for its reload before it is dropped (UC-001 BR-027). */
    static final long TYPED_CODE_MILLIS = 60_000;

    /** What was in the access code field, and when it was put aside. */
    record TypedCode(String code, long at) {
    }

    // Simple field-level validation without bean binding
    private boolean isAccessCodeValid = false;
    private TextField txtAccessCode;

    /** The survey this page signs in to: the one the address names, or the only one. Null when neither. */
    private Survey survey;

    /** Whether there is no survey at all (UC-001 A4). */
    private boolean noSurveys;

    /**
     * Default constructor for MainView. The page is built in {@link #beforeEnter}, once the
     * address is known.
     */
    public MainView() {
    }

    @Override
    public void beforeEnter(BeforeEnterEvent event) {
        String forward = open(event.getRouteParameters().get(SURVEY).orElse(null),
                event.getRouteParameters().get(CODE).orElse(null), event.getLocation());
        if (forward != null) {
            event.forwardTo(forward);
        }
    }

    /**
     * Builds the page for one address.
     *
     * @param segment  the first path segment, or null at {@code /}
     * @param code     the second path segment, the access code of an invitation link, or null
     * @param location the address the page was entered at
     * @return the route a respondent who is already signed in is sent on to ({@code section} or
     *         {@code report}, UC-001 A5), or null when the login form was built
     */
    String open(String segment, String code, Location location) {
        removeAll();
        failedAttempts = 0;
        isAccessCodeValid = false;

        List<Survey> surveys = accessCodeService.getSurveys().get("Surveys");
        Survey addressed = bySegment(surveys, segment);
        noSurveys = surveys.isEmpty();
        survey = addressed != null ? addressed : surveys.size() == 1 ? surveys.get(0) : null;

        // Only try to restore session data if we have complete session state
        // This prevents interference with fresh logins
        boolean complete = false;
        if (sessionDataService.getSurveyId() == null && sessionDataService.getRespondent() == null && sessionDataService.getNavResponse() == null) {
            complete = sessionDataService.restoreFromSession() && sessionDataService.getRespondent() != null;
        } else if (sessionDataService.getSurveyId() != null && sessionDataService.getRespondent() != null && sessionDataService.getNavResponse() != null) {
            complete = true;
        }
        if (complete) {
            Respondent respondent = sessionDataService.getRespondent();
            // UC-001 A5: already signed in. The address of another survey is a request to sign in
            // to that one instead, so its login is shown.
            boolean otherSurvey = addressed != null && respondent.survey != null
                    && !addressed.id.equals(respondent.survey.id);
            // UC-001 A5, BR-026: so is a link with another respondent's access code. That session
            // ends here, not at the sign-in: reloading this page (a refresh, the language
            // selector) would restore it, because the code is no longer in the address then.
            boolean otherRespondent = code != null && !code.isBlank() && !code.equals(respondent.accessCode);
            if (otherRespondent) {
                sessionDataService.clear();
            } else if (!otherSurvey) {
                return respondent.active ? "section" : "report"; // i18n:ignore
            }
        }

        // Where the header, the menu and a later logout lead back to: the address as it was
        // typed, whether or not it names a survey (BR-024).
        sessionDataService.setHomePath(segment == null ? "" : segment);

        this.setAlignItems(Alignment.CENTER);

        //Tell the respondent what a self-chosen access code must be (UC-001 A2, BR-001). Auto-registration is a
        //site's choice, so there is no warning (UC-001 BR-002). It needs a survey to register in.
        if (accessCodeService.isAutoRegister() && survey != null) {
            Div autoRegisterInstructions = new Div();
            autoRegisterInstructions.getElement().setProperty("innerHTML", getTranslation("mainView.autoRegister.instructions"));
            this.add(autoRegisterInstructions);
        }

        //Create a layout for the textbox and buttons.
        VerticalLayout loginLayout = new VerticalLayout();
        loginLayout.setAlignItems(Alignment.CENTER);

        // Use TextField for standard text input with validation
        txtAccessCode = new TextField(getTranslation("mainView.txtAccessCode"));
        txtAccessCode.setId("login-access-code-field");
        txtAccessCode.setTooltipText(getTranslation("mainView.txtAccessCode.tooltip"));
        txtAccessCode.addThemeName("bordered");
        txtAccessCode.setAutofocus(true);
        txtAccessCode.addThemeVariants(TextFieldVariant.LUMO_SMALL);

        // Add validation directly to the field
        txtAccessCode.addValueChangeListener(e -> {
            String accessCode = e.getValue();
            if (accessCode == null || accessCode.trim().isEmpty()) {
                txtAccessCode.setErrorMessage(getTranslation("mainView.accessCode.empty"));
                txtAccessCode.setInvalid(true);
                isAccessCodeValid = false;
            } else if (accessCode.length() < 5) {
                txtAccessCode.setErrorMessage(getTranslation("mainView.accessCode.tooShort"));
                txtAccessCode.setInvalid(true);
                isAccessCodeValid = false;
            } else if (accessCode.length() > 12) {
                txtAccessCode.setErrorMessage(getTranslation("mainView.accessCode.tooLong"));
                txtAccessCode.setInvalid(true);
                isAccessCodeValid = false;
            } else {
                txtAccessCode.setInvalid(false);
                txtAccessCode.setErrorMessage(null);
                isAccessCodeValid = true;
            }
        });

        Button btnLogin = new Button(getTranslation("mainView.btnLogin"));
        btnLogin.setId("login-button");
        btnLogin.addClickListener(e -> signIn());
        btnLogin.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        // Pressing enter in this view clicks the Button.
        btnLogin.addClickShortcut(Key.ENTER);

        if (noSurveys) {
            loginLayout.add(new Paragraph(getTranslation("mainView.surveys.isEmpty")));
        }
        // UC-001 A8, UC-009 step 4: the language is the first thing a respondent who cannot read
        // this page needs, so it is offered right above the field, not only in the header.
        LanguageSwitcher languages = LanguageSwitcher.forSignIn(localeSelection, i18nProvider, this::keepTypedCode);
        if (languages.hasChoice()) {
            loginLayout.add(languages);
        }
        loginLayout.add(txtAccessCode, btnLogin);
        this.add(loginLayout);

        // UC-001 BR-027: what was typed before the language was changed here. Taken on every
        // visit, so it never outlives the reload it was kept for; a link's own code wins.
        String typed = takeTypedCode();
        boolean linkCode = segment != null && code != null && !code.trim().isEmpty();
        if (typed != null && !linkCode) {
            txtAccessCode.setValue(typed);
        }

        if (linkCode) {
            txtAccessCode.setValue(code);
            // UC-001 A6, BR-021: the field holds the code now, so the address is replaced with
            // the one without it (keeping ?lang= and the like) and the code is left neither in
            // the address bar nor in the browser history.
            String query = location.getQueryParameters().getQueryString();
            String address = query.isEmpty() ? segment : segment + "?" + query; // i18n:ignore
            UI.getCurrent().getPage().getHistory().replaceState(null, address);
        }
        return null;
    }

    /**
     * The survey whose path is the address's first segment (UC-001 BR-022). Paths are lowercase;
     * the segment is compared without regard to case.
     */
    private static Survey bySegment(List<Survey> surveys, String segment) {
        if (segment == null) {
            return null;
        }
        String path = segment.toLowerCase(Locale.ROOT);
        return surveys.stream().filter(s -> path.equals(s.urlPath)).findFirst().orElse(null);
    }

    /**
     * Puts the access code field's content aside for the reload a change of language causes
     * (UC-001 BR-027). It is held in the server's session, never in the address or the browser.
     */
    private void keepTypedCode() {
        String value = txtAccessCode.getValue();
        VaadinSession session = UI.getCurrent().getSession();
        if (session != null && value != null && !value.isBlank()) {
            session.setAttribute(TYPED_CODE_ATTRIBUTE, new TypedCode(value, System.currentTimeMillis()));
        }
    }

    /**
     * The access code {@link #keepTypedCode} put aside, removed from the session.
     *
     * @return the code, or null when none was kept or it waited longer than {@link #TYPED_CODE_MILLIS}
     */
    private static String takeTypedCode() {
        VaadinSession session = UI.getCurrent().getSession();
        if (session == null || !(session.getAttribute(TYPED_CODE_ATTRIBUTE) instanceof TypedCode kept)) {
            return null;
        }
        session.setAttribute(TYPED_CODE_ATTRIBUTE, null);
        return System.currentTimeMillis() - kept.at() <= TYPED_CODE_MILLIS ? kept.code() : null;
    }

    /** The Login button (UC-001 steps 4 to 7). */
    private void signIn() {
        // Trigger validation by setting the value to itself
        txtAccessCode.setValue(txtAccessCode.getValue());

        if (!isAccessCodeValid || txtAccessCode.getValue() == null || txtAccessCode.getValue().trim().isEmpty()) {
            Notification.show(getTranslation("mainView.error.fixErrors"));
            return;
        }
        // UC-001 A4: a sign-in needs a survey. With none at all the respondent is told so.
        if (noSurveys) {
            Notification.show(getTranslation("mainView.surveys.isEmpty"));
            return;
        }

        // Clear any existing session data before fresh login to prevent interference
        sessionDataService.clear();

        // With a survey, its respondents (and auto-registration, A2). Without one, the code is
        // looked up across every survey and must match exactly one respondent (A7, BR-024).
        Respondent respondent = survey != null
                ? accessCodeService.login(survey.id, txtAccessCode.getValue())
                : accessCodeService.loginAnySurvey(txtAccessCode.getValue());
        if (respondent != null) {
            sessionDataService.setSurveyId(respondent.survey.id);
            sessionDataService.setRespondent(respondent);
            NavResponse navResponse = questionService.init(respondent.id, respondent.survey.initialDisplayKey);
            sessionDataService.setNavResponse(navResponse);
            // Still active: they are taking the survey. Otherwise the reports page (BR-003).
            UI.getCurrent().navigate(respondent.active ? "section" : "report"); // i18n:ignore
        } else {
            // UC-001 A1, BR-020: logged and counted, without the code that was typed.
            accessCodeService.loginFailed(survey == null ? null : survey.id, ++failedAttempts);
            Notification.show(getTranslation("mainView.error.invalidAccessCode"));
        }
    }

    /**
     * Retrieves the title of the page.
     * The title is obtained by translating the key "mainView.pageTitle".
     *
     * @return The translated page title as a {@code String}.
     */
    @Override
    public String getPageTitle() {
        return getTranslation("mainView.pageTitle");
    }
}
