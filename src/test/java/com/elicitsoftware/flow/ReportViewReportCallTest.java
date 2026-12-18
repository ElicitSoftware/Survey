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

import com.elicitsoftware.LogCapture;
import com.elicitsoftware.flow.PlainViewTestSupport.StubSession;
import com.elicitsoftware.flow.PlainViewTestSupport.StubTranslator;
import com.elicitsoftware.model.ReportDefinition;
import com.elicitsoftware.model.Respondent;
import com.elicitsoftware.model.Survey;
import com.elicitsoftware.report.PDFService;
import com.elicitsoftware.report.ReportRequest;
import com.elicitsoftware.report.ReportResponse;
import com.elicitsoftware.report.builtin.BuiltInReports;
import com.vaadin.browserless.ExecutedJavaScript;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.router.BeforeEnterEvent;
import com.vaadin.flow.router.Location;
import com.vaadin.flow.router.NavigationEvent;
import com.vaadin.flow.router.NavigationTrigger;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import static com.elicitsoftware.flow.PlainViewTestSupport.byId;
import static com.elicitsoftware.flow.PlainViewTestSupport.report;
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
 * UC-005 (view reports and download a PDF): the report page built by {@link ReportView#init()} in a
 * plain browserless UI. Covers the page with no reports (BR-014), the built-in report call by path
 * (BR-015, UC-014 BR-001), the error card a failed report call turns into (A1), which addresses from the definition are
 * used (BR-017), and the PDF button (BR-018).
 * <p>
 * Each report's card is titled through {@code Respondent.snapshotAnchor}, a Panache lookup that
 * cannot run without Quarkus, so in these tests {@code init()} stops at the first card -- after the
 * PDF button is added and after the first report has been called and its response recorded in
 * {@code reportResponses}. The report call is what these tests examine; the cards themselves are
 * covered by the booted {@code ReportViewTest}.
 */
class ReportViewReportCallTest extends PlainViewTestSupport {

    private static final String BUILT_IN = "/api/reports/summary";

    private StubSession session;
    private StubTranslator translator;
    private StubPdfService pdf;
    private StubBuiltInReports builtIns;
    private Survey survey;
    private Respondent respondent;
    /** No token and no trusted origin unless a test says otherwise. */
    private com.elicitsoftware.security.ServiceToken serviceToken = com.elicitsoftware.security.ServiceToken.of(null, null);
    /** The site services a test maps (umbrella UC-020 BR-010); none unless a test says otherwise. */
    private final java.util.Map<String, String> siteSettings = new java.util.HashMap<>();

    @BeforeEach
    void stubs() {
        session = new StubSession();
        translator = new StubTranslator();
        pdf = new StubPdfService();
        builtIns = new StubBuiltInReports();
        survey = survey(7, "Family");
        respondent = respondent(3, survey, false);
        session.setRespondent(respondent);
    }

    private ReportView newView() {
        ReportView view = new ReportView();
        view.sessionDataService = session;
        view.translator = translator;
        view.pdfService = pdf;
        view.builtInReports = builtIns;
        view.serviceToken = serviceToken;
        view.siteServices = com.elicitsoftware.util.SiteServices.of(name -> Optional.ofNullable(siteSettings.get(name)));
        return view;
    }

    private ReportView build() {
        ReportView view = newView();
        view.init();
        UI.getCurrent().add(view);
        return view;
    }

    /** Builds a view for a survey with one report, up to the first card (see the class comment). */
    private ReportView buildWithReport(ReportDefinition rpt) {
        survey.reports = new HashSet<>(Set.of(rpt));
        ReportView view = newView();
        UI.getCurrent().add(view);
        try {
            view.init();
        } catch (RuntimeException expected) {
            // Respondent.snapshotAnchor: no Panache here.
        }
        assertEquals(1, view.reportResponses.size(), "the report was called before the card was built");
        return view;
    }

    private ReportResponse callReport(ReportDefinition rpt) {
        return buildWithReport(rpt).reportResponses.get(0);
    }

    private static BeforeEnterEvent beforeEnter() {
        UI ui = UI.getCurrent();
        NavigationEvent navigation = new NavigationEvent(ui.getInternals().getRouter(), new Location("report"), ui,
                NavigationTrigger.PROGRAMMATIC);
        return new BeforeEnterEvent(navigation, ReportView.class, List.of());
    }

    /** What {@link #pendingJs()} started capturing; read with {@link #pendingJsText()}. */
    private static ExecutedJavaScript captured;

    /** Starts capturing the JavaScript sent to the browser from here on. */
    private static void pendingJs() {
        captured = ExecutedJavaScript.capture();
    }

    /** The JavaScript sent to the browser since {@link #pendingJs()}. */
    private static String pendingJsText() {
        StringBuilder sb = new StringBuilder();
        for (ExecutedJavaScript.Execution execution : captured.getExecutions()) {
            sb.append(execution.getExpression()).append(' ')
                    .append(execution.getParameters()).append('\n');
        }
        return sb.toString();
    }

    @Test
    void given_noRespondent_when_init_then_pageIsEmpty() {
        session.setRespondent(null);

        ReportView view = build();

        assertEquals(0, view.getComponentCount());
        assertEquals("100%", view.getWidth());
        assertEquals("100%", view.getHeight());
    }

    @Test
    void given_noRespondent_when_beforeEnter_then_noRedirect() {
        session.setRespondent(null);
        ReportView view = build();
        pendingJs();

        view.beforeEnter(beforeEnter());

        assertEquals("", pendingJsText());
    }

    @Test
    void given_surveyWithoutReportsOrPostSurveyUrl_when_init_then_completeNoticeOnly() {
        survey.reports = null;

        ReportView view = build();

        assertEquals(1, view.getComponentCount());
        Paragraph notice = byId(view, "report-complete-notice", Paragraph.class);
        assertNotNull(notice);
        assertEquals(t("reportView.complete"), notice.getText());
        assertNull(byId(view, "report-generate-pdf-button", Button.class), "BR-014: nothing to print");
    }

    @Test
    void given_emptyReportsAndBlankPostSurveyUrl_when_init_then_completeNoticeShown() {
        survey.reports = new HashSet<>();
        survey.postSurveyURL = "   ";

        ReportView view = build();

        assertNotNull(byId(view, "report-complete-notice", Paragraph.class));
        assertEquals(1, view.getComponentCount());
    }

    @Test
    void given_noReportsButPostSurveyUrl_when_init_then_pageIsEmpty() {
        survey.reports = new HashSet<>();
        survey.postSurveyURL = "https://example.org/after";

        ReportView view = build();

        assertEquals(0, view.getComponentCount());
    }

    @Test
    void given_noReportsButPostSurveyUrl_when_beforeEnter_then_browserIsSentThere() {
        survey.reports = new HashSet<>();
        survey.postSurveyURL = "https://example.org/after";
        ReportView view = build();
        pendingJs();

        view.beforeEnter(beforeEnter());

        assertTrue(pendingJsText().contains("https://example.org/after"), pendingJsText());
    }

    @Test
    void given_noReportsAndNoPostSurveyUrl_when_beforeEnter_then_noRedirect() {
        survey.reports = new HashSet<>();
        ReportView view = build();
        pendingJs();

        view.beforeEnter(beforeEnter());

        assertEquals("", pendingJsText());
    }

    @Test
    void given_reportsAndPostSurveyUrl_when_beforeEnter_then_noRedirect() {
        survey.postSurveyURL = "https://example.org/after";
        builtIns.render = r -> Optional.of(new ReportResponse("T", "<p/>", null));
        ReportView view = buildWithReport(report("Summary", BUILT_IN));
        pendingJs();

        view.beforeEnter(beforeEnter());

        assertEquals("", pendingJsText());
    }

    @Test
    void given_builtInReport_when_init_then_pdfButtonShownAndReportCalledInProcess() {
        ReportResponse rendered = new ReportResponse("Summary", "<p>ok</p>", null);
        builtIns.render = r -> Optional.of(rendered);
        translator.languageTag = "es-419";

        ReportView view = buildWithReport(report("Summary", BUILT_IN));

        Button pdfButton = byId(view, "report-generate-pdf-button", Button.class);
        assertNotNull(pdfButton);
        assertEquals(t("reportView.btnGeneratePdf"), pdfButton.getText());
        assertNull(byId(view, "report-complete-notice", Paragraph.class));
        assertSame(rendered, view.reportResponses.get(0));
        assertEquals(List.of(BUILT_IN), builtIns.looked);
        assertEquals(1, builtIns.requests.size());
        assertEquals(3, builtIns.requests.get(0).getId());
        assertEquals("es-419", builtIns.requests.get(0).getLanguage());
        assertEquals(List.of("report page"), builtIns.callers);
    }

    @Test
    void given_earlierResponses_when_init_then_theyAreDiscarded() {
        builtIns.render = r -> Optional.of(new ReportResponse("T", "<p/>", null));
        survey.reports = new HashSet<>(Set.of(report("Summary", BUILT_IN)));
        ReportView view = newView();
        view.reportResponses.add(new ReportResponse("stale", "", null));
        try {
            view.init();
        } catch (RuntimeException expected) {
            // Respondent.snapshotAnchor: no Panache here.
        }

        assertEquals(1, view.reportResponses.size());
        assertEquals("T", view.reportResponses.get(0).title);
    }

    /** UC-005 A1: the card every failed report call turns into, for a report named "Summary". */
    private static void assertUnavailableCard(ReportResponse response, String reportName) {
        assertEquals(t("reportView.error.title", reportName), response.title);
        assertEquals(t("reportView.error.unavailable", reportName), response.innerHTML);
    }

    @Test
    void given_pathWithNoBuiltInService_when_init_then_unavailableCardAndTheAddressIsLogged() {
        builtIns.service = false;

        try (LogCapture log = LogCapture.of(ReportView.class)) {
            ReportResponse response = callReport(report("Summary", "/no/such"));

            assertUnavailableCard(response, "Summary");
            assertFalse(response.innerHTML.contains("/no/such"), "the address is for the operator's log");
            assertTrue(log.contains(LogCapture.WARN, "/no/such"));
        }
    }

    @Test
    void given_builtInReportWithNoRespondent_when_init_then_unavailableCard() {
        builtIns.render = r -> Optional.empty();

        assertUnavailableCard(callReport(report("Summary", BUILT_IN)), "Summary");
    }

    @Test
    void given_serviceAnswers403WithoutBody_when_init_then_unavailableCardAndStatusIsLogged() {
        builtIns.render = r -> {
            throw new WebApplicationException(Response.status(403).build());
        };

        try (LogCapture log = LogCapture.of(ReportView.class)) {
            assertUnavailableCard(callReport(report("Summary", BUILT_IN)), "Summary");
            assertTrue(log.contains(LogCapture.WARN, "HTTP 403"));
        }
    }

    @Test
    void given_serviceAnswers500WithoutBody_when_init_then_unavailableCardAndMessageIsLogged() {
        builtIns.render = r -> {
            throw new WebApplicationException("boom", 500);
        };

        try (LogCapture log = LogCapture.of(ReportView.class)) {
            ReportResponse response = callReport(report("Summary", BUILT_IN));

            assertUnavailableCard(response, "Summary");
            assertFalse(response.innerHTML.contains("boom"));
            assertTrue(log.contains(LogCapture.WARN, "HTTP 500"));
            assertTrue(log.contains(LogCapture.WARN, "boom"));
        }
    }

    @Test
    void given_serviceFailureWithMarkupBody_when_init_then_theBodyIsLoggedAndNotShown() {
        String body = "<img src=x onerror=alert(1)> license expired at http://reports.internal:8082";
        builtIns.render = r -> {
            throw new WebApplicationException("bad", Response.status(500).entity(body).build());
        };

        try (LogCapture log = LogCapture.of(ReportView.class)) {
            ReportResponse response = callReport(report("Summary", BUILT_IN));

            assertUnavailableCard(response, "Summary");
            assertFalse(response.innerHTML.contains("<img"), response.innerHTML);
            assertFalse(response.innerHTML.contains("license expired"), response.innerHTML);
            assertFalse(response.innerHTML.contains("reports.internal"), response.innerHTML);
            assertTrue(log.contains(LogCapture.WARN, "HTTP 500"));
            assertTrue(log.contains(LogCapture.WARN, "license expired"));
        }
    }

    @Test
    void given_serviceFailureWithBlankBody_when_init_then_theServiceMessageIsLogged() {
        builtIns.render = r -> {
            throw new WebApplicationException("bad", Response.status(500).entity("   ").build());
        };

        try (LogCapture log = LogCapture.of(ReportView.class)) {
            assertUnavailableCard(callReport(report("Summary", BUILT_IN)), "Summary");
            assertTrue(log.contains(LogCapture.WARN, "HTTP 500: bad"));
        }
    }

    @Test
    void given_failureWithUnreadableBody_when_init_then_unavailableCard() {
        builtIns.render = r -> {
            throw new WebApplicationException("bad", Response.status(403).entity(new Object()).build());
        };

        try (LogCapture log = LogCapture.of(ReportView.class)) {
            assertUnavailableCard(callReport(report("Summary", BUILT_IN)), "Summary");
            assertTrue(log.contains(LogCapture.WARN, "HTTP 403: bad"));
        }
    }

    @Test
    void given_reportNameWithMarkup_when_callFails_then_theNameIsEscapedInTheCard() {
        builtIns.service = false;

        ReportResponse response = callReport(report("<b>Risk</b> & \"more\"", "/no/such"));

        assertEquals(t("reportView.error.unavailable", "&lt;b&gt;Risk&lt;/b&gt; &amp; &quot;more&quot;"), response.innerHTML);
        assertFalse(response.innerHTML.contains("<b>"), response.innerHTML);
    }

    @Test
    void given_longServiceAnswer_when_callFails_then_theLogLineIsBoundedAndOnOneLine() {
        String body = "line one\nline two " + "x".repeat(1000);
        builtIns.render = r -> {
            throw new WebApplicationException("bad", Response.status(500).entity(body).build());
        };

        try (LogCapture log = LogCapture.of(ReportView.class)) {
            callReport(report("Summary", BUILT_IN));

            assertTrue(log.contains(LogCapture.WARN, "line one line two"));
            assertFalse(log.contains(LogCapture.WARN, "x".repeat(ReportView.LOGGED_DETAIL_LIMIT + 1)));
        }
        assertEquals("", ReportView.loggable(null));
        assertEquals("a b", ReportView.loggable(" a\r\n\tb "));
    }

    @Test
    void given_unparsableExternalAddress_when_init_then_unavailableCardWithoutACall() {
        ReportResponse response = callReport(report("External", "http://bad host/"));

        assertUnavailableCard(response, "External");
        assertFalse(response.innerHTML.contains("bad host"), response.innerHTML);
        assertTrue(builtIns.looked.isEmpty(), "an absolute address is never looked up as built-in");
    }

    // UC-005 BR-020 / UC-016 BR-007: a report at a trusted origin is not called while Survey has
    // no service token; the respondent sees the usual card and the operator's log says why.
    @Test
    void given_trustedReportAndNoServiceToken_when_init_then_unavailableCardWithoutACall() throws Exception {
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        com.sun.net.httpserver.HttpServer server =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("localhost", 0), 0);
        server.createContext("/", exchange -> {
            calls.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        String origin = "http://localhost:" + server.getAddress().getPort();
        serviceToken = com.elicitsoftware.security.ServiceToken.of(null, origin);

        try (LogCapture log = LogCapture.of(ReportView.class)) {
            ReportResponse response = callReport(report("Family", origin + "/proband/report"));

            assertUnavailableCard(response, "Family");
            assertFalse(response.innerHTML.contains("service token"), "the reason is for the operator's log");
            assertTrue(log.contains(LogCapture.WARN, "service token not configured"));
            assertEquals(0, calls.get(), "no request was sent to see what happens");
        } finally {
            server.stop(0);
        }
    }

    private static final String SERVICE_TOKEN = "report-site-service-token-0123456789abcdef";

    // UC-005 BR-017, BR-020, umbrella UC-020 BR-010: a site service is called at the address the
    // site maps, with the service token though its origin is not trusted; a full address is not.
    @Test
    void given_mappedSiteService_when_destination_then_theMappedAddressWithTheServiceToken() {
        com.elicitsoftware.util.SiteServices services = com.elicitsoftware.util.SiteServices.of(
                name -> Optional.ofNullable(java.util.Map.of("elicit.services.fhhs.url", "http://fhhs:8080/").get(name)));
        com.elicitsoftware.security.ServiceToken token = com.elicitsoftware.security.ServiceToken.of(SERVICE_TOKEN, null);

        ReportView.Destination mapped = ReportView.destination("{service:fhhs}/proband/report", services, token);
        assertEquals("http://fhhs:8080/proband/report", mapped.address().toString());
        assertEquals(Optional.of("Bearer " + SERVICE_TOKEN), mapped.authorization());

        ReportView.Destination full = ReportView.destination("http://fhhs:8080/proband/report", services, token);
        assertEquals(Optional.empty(), full.authorization(), "a full address gets the token only at a trusted origin");

        org.junit.jupiter.api.Assertions.assertThrows(com.elicitsoftware.security.ServiceToken.NotConfigured.class,
                () -> ReportView.destination("{service:fhhs}/proband/report", services,
                        com.elicitsoftware.security.ServiceToken.of(null, null)),
                "UC-016 BR-007: not called while Survey has no token");
    }

    // UC-005 BR-017 / A1, umbrella UC-020 BR-010: an unmapped site service is not called; the
    // respondent sees the usual card and the operator's log names the setting that maps it.
    @Test
    void given_unmappedSiteService_when_init_then_unavailableCardAndTheSettingIsLogged() {
        serviceToken = com.elicitsoftware.security.ServiceToken.of(SERVICE_TOKEN, null);

        try (LogCapture log = LogCapture.of(ReportView.class)) {
            ReportResponse response = callReport(report("Family", "{service:fhhs}/proband/report"));

            assertUnavailableCard(response, "Family");
            assertFalse(response.innerHTML.contains("elicit.services"), "the setting is for the operator's log");
            assertTrue(log.contains(LogCapture.WARN,
                    "Site service 'fhhs' is not mapped: set elicit.services.fhhs.url (ELICIT_SERVICES_FHHS_URL)"));
        }
        assertTrue(builtIns.looked.isEmpty(), "a site service is never looked up as built-in");
    }

    // UC-005 BR-017 / A1: a wrong mapping and a malformed reference are not called either.
    @Test
    void given_wronglyMappedOrMalformedSiteService_when_init_then_unavailableCard() {
        siteSettings.put("elicit.services.fhhs.url", "ftp://fhhs/");
        try (LogCapture log = LogCapture.of(ReportView.class)) {
            assertUnavailableCard(callReport(report("Family", "{service:fhhs}/proband/report")), "Family");
            assertTrue(log.contains(LogCapture.WARN, "Site service 'fhhs' is wrongly mapped: elicit.services.fhhs.url"));
        }
        try (LogCapture log = LogCapture.of(ReportView.class)) {
            assertUnavailableCard(callReport(report("Family", "{service:FHHS}/proband/report")), "Family");
            assertTrue(log.contains(LogCapture.WARN, "names a site service but is not of the form"));
        }
    }

    // UC-005 BR-017: a report address that is neither a built-in path nor absolute http(s) is not called.
    @Test
    void given_reportAddressThatIsNotHttp_when_init_then_unavailableCardAndNoCall() {
        for (String address : List.of("file:///etc/hosts", "ftp://reports.example/r", "javascript:alert(1)",
                "reports.example/r", "https://user:secret@reports.example/r")) {
            try (LogCapture log = LogCapture.of(ReportView.class)) {
                ReportResponse response = callReport(report("External", address));

                assertUnavailableCard(response, "External");
                assertTrue(log.contains(LogCapture.WARN, "not an absolute http(s) address"), address);
            }
        }
        assertTrue(builtIns.looked.isEmpty());
    }

    // UC-005 BR-017: a post-survey address that is not absolute http(s) is treated as none.
    @Test
    void given_noReportsAndUnusablePostSurveyUrl_when_init_then_completeNoticeAndNoRedirect() {
        for (String address : List.of("javascript:document.title='x'", "data:text/html,x", "/thanks",
                "//example.org/after", "https://user@example.org/after")) {
            survey.reports = new HashSet<>();
            survey.postSurveyURL = address;
            ReportView view = build();
            pendingJs();

            view.beforeEnter(beforeEnter());

            assertNotNull(byId(view, "report-complete-notice", Paragraph.class), address);
            assertEquals("", pendingJsText(), address);
            UI.getCurrent().remove(view);
        }
    }

    @Test
    void given_noReportsAndHttpPostSurveyUrl_when_beforeEnter_then_browserIsSentThere() {
        survey.reports = new HashSet<>();
        survey.postSurveyURL = " http://example.org/after ";
        ReportView view = build();
        pendingJs();

        view.beforeEnter(beforeEnter());

        assertTrue(pendingJsText().contains("http://example.org/after"), pendingJsText());
    }

    @Test
    void given_unusablePostSurveyUrl_when_init_then_itIsLoggedOnce() {
        survey.reports = new HashSet<>();
        survey.postSurveyURL = "javascript:alert(1)";

        try (LogCapture log = LogCapture.of(ReportView.class)) {
            ReportView view = build();
            view.beforeEnter(beforeEnter());

            assertEquals(1, log.messages(LogCapture.WARN).size());
        }
    }

    // UC-005 BR-018: generating again replaces the PDF this page generated before.
    @Test
    void given_pdfGeneratedTwice_when_pdfClicked_then_theFirstLinkNoLongerDownloads() {
        builtIns.render = r -> Optional.of(new ReportResponse("T", "<p/>", null));
        ReportView view = buildWithReport(report("Summary", BUILT_IN));
        Button button = byId(view, "report-generate-pdf-button", Button.class);

        test(button).click();
        String first = view.lastPdfKey;
        test(button).click();
        String second = view.lastPdfKey;

        assertNotNull(first);
        assertNotNull(second);
        assertFalse(first.equals(second));
        com.elicitsoftware.report.PDFDownloadResource download = new com.elicitsoftware.report.PDFDownloadResource();
        assertEquals(404, download.downloadPDF(first).getStatus());
        assertEquals(200, download.downloadPDF(second).getStatus());
    }

    @Test
    void reportTimeouts_areBounded() {
        assertEquals(java.time.Duration.ofSeconds(5), ReportView.REPORT_CONNECT_TIMEOUT);
        assertEquals(java.time.Duration.ofSeconds(60), ReportView.REPORT_READ_TIMEOUT);
    }

    @Test
    void given_reportPage_when_pdfClicked_then_pdfIsGeneratedAndOpened() {
        builtIns.render = r -> Optional.of(new ReportResponse("T", "<p/>", null));
        survey.title = "Family history";
        ReportView view = buildWithReport(report("Summary", BUILT_IN));
        UI.getCurrent().setLocale(Locale.ENGLISH);
        pendingJs();

        test(byId(view, "report-generate-pdf-button", Button.class)).click();

        assertSame(view.reportResponses, pdf.responses);
        assertEquals("Family history", pdf.title);
        assertEquals(Locale.ENGLISH, pdf.locale);
        String js = pendingJsText();
        assertTrue(js.contains("window.open($0, '_blank')"), js);
        assertTrue(js.contains("/api/pdf/download?key=pdf_"), js);
        assertEquals(0, $(Notification.class).all().size());
    }

    @Test
    void given_pdfGenerationFails_when_pdfClicked_then_errorNotificationShown() {
        builtIns.render = r -> Optional.of(new ReportResponse("T", "<p/>", null));
        pdf.failure = new IllegalStateException("disk full");
        ReportView view = buildWithReport(report("Summary", BUILT_IN));

        test(byId(view, "report-generate-pdf-button", Button.class)).click();

        List<Notification> notifications = $(Notification.class).all();
        assertEquals(1, notifications.size());
        assertEquals(t("reportView.error.pdf"), test(notifications.get(0)).getText());
        assertFalse(test(notifications.get(0)).getText().contains("disk full"), "the cause is logged, not shown");
    }

    /** Records the PDF request instead of building a document. */
    static class StubPdfService extends PDFService {
        ArrayList<ReportResponse> responses;
        String title;
        Locale locale;
        RuntimeException failure;

        @Override
        public byte[] generatePDF(ArrayList<ReportResponse> reportResponses, String surveyTitle, Locale locale) {
            if (failure != null) {
                throw failure;
            }
            this.responses = reportResponses;
            this.title = surveyTitle;
            this.locale = locale;
            return new byte[]{1, 2, 3};
        }
    }

    /** One scripted built-in service, found at any path unless {@link #service} is false. */
    static class StubBuiltInReports extends BuiltInReports {
        boolean service = true;
        Function<ReportRequest, Optional<ReportResponse>> render = r -> Optional.empty();
        final List<String> looked = new ArrayList<>();
        final List<ReportRequest> requests = new ArrayList<>();
        final List<String> callers = new ArrayList<>();

        @Override
        public Optional<Service> find(String url) {
            looked.add(url);
            if (!service) {
                return Optional.empty();
            }
            return Optional.of(new Service() {
                @Override
                public String path() {
                    return url;
                }

                @Override
                public Optional<ReportResponse> render(ReportRequest request, String caller) {
                    requests.add(request);
                    callers.add(caller);
                    return render.apply(request);
                }
            });
        }
    }
}
