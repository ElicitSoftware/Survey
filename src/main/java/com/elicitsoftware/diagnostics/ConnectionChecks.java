package com.elicitsoftware.diagnostics;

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

import com.elicitsoftware.model.PostSurveyAction;
import com.elicitsoftware.model.ReportDefinition;
import com.elicitsoftware.util.SiteServices;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import org.eclipse.microprofile.config.Config;
import org.eclipse.microprofile.config.ConfigProvider;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Bounded, harmless probes of Survey's outbound dependencies (UC-007 step 5): every report
 * service and post-survey action configured in the database, and the telemetry collector.
 * These are the calls a respondent's finalize and report views make, so a target that is
 * unreachable from where Survey runs is found at startup rather than by a respondent.
 * Every probe gives up after {@link #TIMEOUT} (NFR-009).
 * <p>
 * Report services and post-survey actions are only ever GET-probed here; the real calls are
 * POSTs that carry respondent data and are never made by a diagnostic. A probe carries no
 * credential, whatever the real call would carry (UC-016 BR-008), so a service that requires
 * one answers 401 or 503, which counts as reachable like any other answer.
 */
@ApplicationScoped
public class ConnectionChecks {

    /** The bound on every probe. */
    public static final Duration TIMEOUT = Duration.ofSeconds(5);

    /** How a target is probed. */
    public enum Kind {
        /** GET the address; any HTTP answer counts as reachable. */
        HTTP,
        /** Open a TCP connection to host:port. */
        TCP,
        /** A report built into Survey (a path, UC-005 BR-015): nothing to probe, always up. */
        BUILT_IN,
        /**
         * A post-survey action that sends the External ID to an address that is not https: every
         * call to it is refused (UC-015 BR-002), so it is reported down without a probe (UC-007).
         */
        REFUSED,
        /**
         * An address that names a site service the site has not mapped, has mapped wrongly, or
         * that is not of the form (umbrella UC-020 BR-010): no call is made to it, so it is
         * reported down, naming the setting, without a probe (UC-007 step 5).
         */
        NOT_CALLABLE
    }

    /**
     * One outbound dependency.
     *
     * @param group   what kind of dependency
     * @param name    the row or setting it came from
     * @param address the address as configured
     * @param kind    how it is probed
     * @param detail  why a {@link Kind#NOT_CALLABLE} target is not called; null otherwise
     */
    public record Target(String group, String name, String address, Kind kind, String detail) {

        /**
         * A target with nothing more to say than its kind.
         *
         * @param group   what kind of dependency
         * @param name    the row or setting it came from
         * @param address the address as configured
         * @param kind    how it is probed
         */
        public Target(String group, String name, String address, Kind kind) {
            this(group, name, address, kind, null);
        }
    }

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(TIMEOUT)
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    @jakarta.inject.Inject
    com.elicitsoftware.psa.PostSurveyActionCredentials credentials;

    @jakarta.inject.Inject
    com.elicitsoftware.security.ServiceToken serviceToken;

    /** The site services a definition's address may name (UC-020 BR-010); a test replaces it. */
    SiteServices siteServices = SiteServices.fromConfig();

    /** Creates the bean; CDI injects its dependencies. */
    public ConnectionChecks() {
        // CDI managed bean
    }

    /**
     * Every target this deployment knows, in report order: the report services, the post-survey
     * actions (each with a non-blank address), then the telemetry collector when telemetry is
     * enabled and an endpoint is configured.
     *
     * @return the targets; empty when nothing is configured
     */
    @ActivateRequestContext
    public List<Target> targets() {
        Config config = ConfigProvider.getConfig();
        List<Target> targets = new ArrayList<>();

        for (ReportDefinition report : ReportDefinition.<ReportDefinition>listAll()) {
            if (report.url != null && !report.url.isBlank()) {
                String survey = report.survey != null ? report.survey.name : "?";
                boolean builtIn = com.elicitsoftware.report.builtin.BuiltInReports.isPath(report.url);
                // UC-005 BR-020: which credential the real call carries, never its value.
                String name = report.name + " (" + survey + serviceNote(report.url)
                        + (builtIn ? "" : "; credential: " + reportCredential(report.url)) + ")";
                targets.add(siteService("Report service", name, report.url)
                        .orElseGet(() -> new Target("Report service", name, report.url, builtIn ? Kind.BUILT_IN : Kind.HTTP)));
            }
        }
        for (PostSurveyAction action : PostSurveyAction.<PostSurveyAction>listAll()) {
            if (action.url != null && !action.url.isBlank()) {
                String survey = action.survey != null ? action.survey.name : "?";
                // UC-007 BR-005: whether a credential is configured, never its value.
                String credential = credentials == null ? "none" : credentials.describe(action.postSurveyActionKey, action.url);
                String name = action.name + " (" + survey + serviceNote(action.url) + "; " + action.method + "; credential: " + credential
                        + (action.sendsExternalId ? "; sends the External ID" : "") + ")";
                Optional<Target> service = siteService("Post-survey action", name, action.url);
                String address = service.map(Target::address).orElse(action.url);
                boolean refused = action.sendsExternalId && !address.trim().regionMatches(true, 0, "https://", 0, 8);
                if (service.isPresent() && service.get().kind() == Kind.NOT_CALLABLE) {
                    targets.add(service.get());
                } else if (refused && service.isPresent()) {
                    // UC-015 BR-002: the mapping's scheme decides; an http one is a wrong mapping.
                    targets.add(new Target("Post-survey action", name, address, Kind.NOT_CALLABLE,
                            "sends the External ID, and the site service is mapped to an address that is not https;"
                                    + " no call is made until it is mapped to https"));
                } else {
                    targets.add(new Target("Post-survey action", name, address, refused ? Kind.REFUSED : Kind.HTTP));
                }
            }
        }

        boolean otelEnabled = config.getOptionalValue("quarkus.otel.enabled", Boolean.class).orElse(true);
        if (otelEnabled) {
            value(config, "quarkus.otel.exporter.otlp.endpoint")
                    .or(() -> value(config, "quarkus.otel.exporter.otlp.traces.endpoint"))
                    .ifPresent(endpoint -> targets.add(new Target("Telemetry collector",
                            "quarkus.otel.exporter.otlp.endpoint", endpoint, Kind.TCP)));
        }
        return targets;
    }

    /** UC-007 step 5: the name a site-service address gives, for the target's line. */
    private static String serviceNote(String address) {
        try {
            return SiteServices.reference(address).map(r -> "; site service " + r.name()).orElse("");
        } catch (SiteServices.Malformed e) {
            return "";
        }
    }

    /**
     * UC-007 step 5, umbrella UC-020 BR-010: a site-service address as a target: probed at the
     * address the site maps, or reported as not callable with the setting that maps it.
     *
     * @return the target, or empty for an address that does not name a site service
     */
    Optional<Target> siteService(String group, String name, String address) {
        try {
            return siteServices.resolve(address).map(resolved -> new Target(group, name, resolved, Kind.HTTP));
        } catch (SiteServices.Malformed e) {
            return Optional.of(new Target(group, name, address, Kind.NOT_CALLABLE, e.getMessage() + "; every call is refused"));
        } catch (SiteServices.Unmapped e) {
            return Optional.of(new Target(group, name, address, Kind.NOT_CALLABLE, e.getMessage() + "; no call is made"));
        }
    }

    private String reportCredential(String address) {
        if (SiteServices.names(address)) {
            return "service token";
        }
        boolean trusted = serviceToken != null && com.elicitsoftware.util.SafeUrls.httpUrl(address)
                .map(serviceToken::trusts).orElse(false);
        return trusted ? "service token" : "none";
    }

    /**
     * Probes one target within {@link #TIMEOUT}. Any HTTP answer counts as up; a failure is
     * reported as down with its reason rather than thrown.
     *
     * @param target the target to probe
     * @return the outcome and how long the probe took
     */
    public CheckResult check(Target target) {
        long start = System.nanoTime();
        try {
            return switch (target.kind()) {
                case HTTP -> http(target, start);
                case TCP -> tcp(target, start);
                case BUILT_IN -> CheckResult.up(target.name(), "built into Survey", elapsed(start));
                case REFUSED -> CheckResult.down(target.name(),
                        "sends the External ID to an address that is not https; every call will be refused", elapsed(start));
                case NOT_CALLABLE -> CheckResult.down(target.name(), target.detail(), elapsed(start));
            };
        } catch (HttpTimeoutException e) {
            return CheckResult.down(target.name(), "timed out after " + TIMEOUT.toSeconds() + " s", elapsed(start));
        } catch (IOException | RuntimeException e) {
            return CheckResult.down(target.name(), reason(e), elapsed(start));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return CheckResult.down(target.name(), "interrupted", elapsed(start));
        }
    }

    private CheckResult http(Target target, long start) throws IOException, InterruptedException {
        HttpResponse<Void> response = client.send(get(URI.create(target.address())), HttpResponse.BodyHandlers.discarding());
        long ms = elapsed(start);
        if (response.statusCode() == HttpURLConnection.HTTP_FORBIDDEN) {
            // The PREMM5 service answers 403 when its license is missing or expired (UC-004 A1).
            return CheckResult.up(target.name(), "reachable, HTTP 403: license validation may have failed", ms);
        }
        return CheckResult.up(target.name(), "reachable, HTTP " + response.statusCode(), ms);
    }

    private static CheckResult tcp(Target target, long start) throws IOException {
        URI uri = target.address().contains("://") ? URI.create(target.address()) : URI.create("tcp://" + target.address());
        String host = uri.getHost();
        int port = uri.getPort();
        if (host == null || port < 0) {
            return CheckResult.unknown(target.name(), "address " + target.address() + " has no host and port");
        }
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), (int) TIMEOUT.toMillis());
        }
        return CheckResult.up(target.name(), "connected to " + host + ":" + port, elapsed(start));
    }

    private static HttpRequest get(URI uri) {
        return HttpRequest.newBuilder(uri).GET().timeout(TIMEOUT).build();
    }

    private static long elapsed(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }

    private static String reason(Exception e) {
        if (e instanceof java.net.SocketTimeoutException) {
            return "timed out after " + TIMEOUT.toSeconds() + " s";
        }
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }

    private static Optional<String> value(Config config, String property) {
        try {
            return config.getOptionalValue(property, String.class).filter(v -> !v.isBlank());
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }
}
