package com.elicitsoftware.util;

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

import org.eclipse.microprofile.config.ConfigProvider;

import java.net.URI;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * The site services a survey definition's address may name (umbrella UC-020 BR-010; UC-005
 * BR-017, UC-015 BR-001): an address that begins {@code {service:<name>}} is called at the address
 * the site maps the name to, {@code elicit.services.<name>.url} (environment
 * {@code ELICIT_SERVICES_<NAME>_URL}), without its trailing {@code /}, followed by the rest of the
 * definition's address. The names are the definition's, so each is looked up when it is called,
 * never at startup.
 * <p>
 * A mapped address is the site's own configuration, so a call to it carries the platform service
 * token as a call to a configured module does (UC-016 BR-007); the callers decide that through
 * {@link #names(String)}.
 */
public final class SiteServices {

    /** What an address that names a site service begins with. */
    public static final String PREFIX = "{service:";

    /** A name: lower-case letters, digits and hyphens, beginning with a letter, at most 63 characters. */
    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9-]{0,62}");

    /**
     * An address that begins {@value #PREFIX} but is not of the form: nothing a site maps can
     * make it callable, so the call is refused (UC-015 A2) or the report not called (UC-005 A1).
     */
    public static class Malformed extends IllegalArgumentException {
        Malformed() {
            super("the address names a site service but is not of the form {service:<name>} followed by nothing"
                    + " or a path, where a name is lower-case letters, digits and hyphens, beginning with a letter,"
                    + " at most 63 characters");
        }
    }

    /**
     * A site service the site has not mapped, or has mapped to an address that cannot be called.
     * The call is not made; mapping the service later makes it (UC-015 A1).
     */
    public static class Unmapped extends IllegalStateException {
        private final String name;

        /**
         * Creates the exception.
         *
         * @param name    the service's name
         * @param message what is wrong and the setting that maps the service; never its value
         */
        public Unmapped(String name, String message) {
            super(message);
            this.name = name;
        }

        /**
         * The service's name.
         *
         * @return the name the address gave
         */
        public String name() {
            return name;
        }
    }

    /**
     * A reference to a site service, read from the start of an address.
     *
     * @param name the service's name
     * @param rest the rest of the address, kept as written: empty or beginning with {@code /}
     */
    public record Reference(String name, String rest) {

        /**
         * The setting that maps this service.
         *
         * @return {@code elicit.services.<name>.url}
         */
        public String setting() {
            return SiteServices.setting(name);
        }

        /**
         * The environment variable that maps this service.
         *
         * @return {@code ELICIT_SERVICES_<NAME>_URL}
         */
        public String variable() {
            return SiteServices.variable(name);
        }
    }

    private final Function<String, Optional<String>> settings;

    private SiteServices(Function<String, Optional<String>> settings) {
        this.settings = settings;
    }

    /**
     * The site services as the application's MicroProfile Config maps them, read at each lookup,
     * so the environment variable {@code ELICIT_SERVICES_<NAME>_URL} maps a name as well.
     *
     * @return the resolver
     */
    public static SiteServices fromConfig() {
        return new SiteServices(property -> ConfigProvider.getConfig().getOptionalValue(property, String.class));
    }

    /**
     * The site services as the given lookup maps them, for a test.
     *
     * @param settings the value of a setting by its name, e.g. {@code elicit.services.fhhs.url}
     * @return the resolver
     */
    public static SiteServices of(Function<String, Optional<String>> settings) {
        return new SiteServices(settings);
    }

    /**
     * The setting that maps a service.
     *
     * @param name the service's name
     * @return {@code elicit.services.<name>.url}
     */
    public static String setting(String name) {
        return "elicit.services." + name + ".url";
    }

    /**
     * The environment variable that maps a service: the setting upper-cased, each character other
     * than a letter or a digit as {@code _}, as MicroProfile Config reads it.
     *
     * @param name the service's name
     * @return {@code ELICIT_SERVICES_<NAME>_URL}
     */
    public static String variable(String name) {
        return "ELICIT_SERVICES_" + name.toUpperCase(Locale.ROOT).replace('-', '_') + "_URL";
    }

    /**
     * Whether the address names a site service, well-formed or not. Surrounding whitespace is
     * ignored.
     *
     * @param address the address as the survey definition holds it; may be null
     * @return true when it begins {@value #PREFIX}
     */
    public static boolean names(String address) {
        return address != null && address.strip().startsWith(PREFIX);
    }

    /**
     * The site service the address names.
     *
     * @param address the address as the survey definition holds it; may be null
     * @return the reference, or empty for an address that does not begin {@value #PREFIX}
     * @throws Malformed the address begins {@value #PREFIX} but is not of the form
     */
    public static Optional<Reference> reference(String address) {
        if (!names(address)) {
            return Optional.empty();
        }
        String value = address.strip();
        int close = value.indexOf('}');
        if (close < 0) {
            throw new Malformed();
        }
        String name = value.substring(PREFIX.length(), close);
        String rest = value.substring(close + 1);
        if (!NAME.matcher(name).matches() || !(rest.isEmpty() || rest.startsWith("/"))) {
            throw new Malformed();
        }
        return Optional.of(new Reference(name, rest));
    }

    /**
     * The address a site-service address is called at: the mapped address without its trailing
     * {@code /}, followed by the rest of the definition's address as written. Any placeholder in
     * the rest is left for the caller to fill.
     *
     * @param address the address as the survey definition holds it; may be null
     * @return the address to call, or empty for an address that does not name a site service,
     *         which the caller treats as before
     * @throws Malformed the address begins {@value #PREFIX} but is not of the form
     * @throws Unmapped  the service is not mapped, or is mapped to anything but an absolute http or
     *                   https address with a host and no user information, query or fragment
     */
    public Optional<String> resolve(String address) {
        Optional<Reference> reference = reference(address);
        if (reference.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(base(reference.get()) + reference.get().rest());
    }

    /**
     * The mapped address of a service, without its trailing {@code /}.
     *
     * @param reference the service
     * @return the mapped address
     * @throws Unmapped as {@link #resolve(String)}
     */
    public String base(Reference reference) {
        String name = reference.name();
        String mapped;
        try {
            mapped = settings.apply(setting(name)).map(String::strip).filter(v -> !v.isEmpty()).orElse(null);
        } catch (RuntimeException e) {
            mapped = null;
        }
        if (mapped == null) {
            throw new Unmapped(name, "Site service '" + name + "' is not mapped: set " + setting(name)
                    + " (" + variable(name) + ")");
        }
        // The value itself is never put in a message: an address with user information carries a
        // password.
        URI uri = SafeUrls.httpUrl(mapped).orElse(null);
        if (uri == null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new Unmapped(name, "Site service '" + name + "' is wrongly mapped: " + setting(name)
                    + " (" + variable(name) + ") must be an absolute http or https address with a host"
                    + " and no user information, query or fragment");
        }
        while (mapped.endsWith("/")) {
            mapped = mapped.substring(0, mapped.length() - 1);
        }
        return mapped;
    }
}
