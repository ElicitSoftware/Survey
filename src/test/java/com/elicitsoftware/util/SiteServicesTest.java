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

import io.smallrye.config.EnvConfigSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Umbrella UC-020 BR-010, as Survey applies it to a report's address (UC-005 BR-017) and a
 * post-survey action's (UC-015 BR-001): the form of a site-service reference, the rules for its
 * name, the mapping a site gives it and the address that is called.
 */
class SiteServicesTest {

    private final Map<String, String> settings = new HashMap<>();
    private final SiteServices services = SiteServices.of(name -> Optional.ofNullable(settings.get(name)));

    /** UC-020 BR-010: the reference stands at the start; the rest is a path, kept as written. */
    @Test
    void aReferenceIsTheNameAndTheRestOfTheAddress() {
        SiteServices.Reference reference = SiteServices.reference(" {service:fhhs}/proband/report ").orElseThrow();
        assertEquals("fhhs", reference.name());
        assertEquals("/proband/report", reference.rest());
        assertEquals("", SiteServices.reference("{service:fhhs}").orElseThrow().rest());
        assertEquals("/generate/{respondentId}", SiteServices.reference("{service:fhhs}/generate/{respondentId}").orElseThrow().rest(),
                "UC-015 BR-001: a post-survey action's placeholders stay in the rest");
        assertEquals("a" + "-9".repeat(31), SiteServices.reference("{service:a" + "-9".repeat(31) + "}/x").orElseThrow().name(),
                "63 characters is the longest name");
    }

    /** UC-005 BR-015, BR-017: a full address and a Survey path are not references and behave as before. */
    @ParameterizedTest
    @ValueSource(strings = {"http://fhhs:8080/proband/report", "/api/reports/summary", "{SERVICE:fhhs}/x",
            "x{service:fhhs}/x", "https://example.org/{service:fhhs}"})
    void anyOtherAddressIsNotAReference(String address) {
        assertFalse(SiteServices.names(address), address);
        assertTrue(SiteServices.reference(address).isEmpty(), address);
        assertTrue(services.resolve(address).isEmpty(), address);
    }

    @Test
    void nullIsNotAReference() {
        assertFalse(SiteServices.names(null));
        assertTrue(services.resolve(null).isEmpty());
    }

    /** UC-020 BR-010: an address that begins {service: but is not of the form is malformed. */
    @ParameterizedTest
    @ValueSource(strings = {"{service:}", "{service:}/x", "{service:fhhs", "{service:Fhhs}/x", "{service:1fhhs}/x",
            "{service:-fhhs}/x", "{service:fh_hs}/x", "{service:fh hs}/x", "{service:fhhs}x", "{service:fhhs}?a=1",
            "{service:fhhs}#top", "{service:fhhs}:8080/x"})
    void aReferenceThatIsNotOfTheFormIsMalformed(String address) {
        assertTrue(SiteServices.names(address), address);
        assertThrows(SiteServices.Malformed.class, () -> SiteServices.reference(address), address);
        assertThrows(SiteServices.Malformed.class, () -> services.resolve(address), address);
    }

    @Test
    void aNameOfSixtyFourCharactersIsMalformed() {
        String name = "a" + "b".repeat(63);
        assertThrows(SiteServices.Malformed.class, () -> SiteServices.reference("{service:" + name + "}/x"));
    }

    /** UC-020 BR-010: the mapped address without its trailing /, then the rest of the address. */
    @Test
    void aMappedServiceIsCalledAtTheMappedAddressFollowedByTheRest() {
        settings.put("elicit.services.fhhs.url", "http://fhhs:8080/");
        settings.put("elicit.services.family-report.url", " https://reports.example.org/elicit/family// ");

        assertEquals(Optional.of("http://fhhs:8080/proband/report"), services.resolve("{service:fhhs}/proband/report"));
        assertEquals(Optional.of("http://fhhs:8080"), services.resolve("{service:fhhs}"));
        assertEquals(Optional.of("http://fhhs:8080/generate/{respondentId}"), services.resolve("{service:fhhs}/generate/{respondentId}"));
        assertEquals(Optional.of("https://reports.example.org/elicit/family/report"), services.resolve("{service:family-report}/report"),
                "a path prefix is kept");
    }

    /** UC-020 BR-010: an unmapped name is reported with the setting and the variable that map it. */
    @Test
    void anUnmappedServiceNamesTheSetting() {
        SiteServices.Unmapped unmapped = assertThrows(SiteServices.Unmapped.class, () -> services.resolve("{service:fhhs}/proband/report"));
        assertEquals("Site service 'fhhs' is not mapped: set elicit.services.fhhs.url (ELICIT_SERVICES_FHHS_URL)", unmapped.getMessage());
        assertEquals("fhhs", unmapped.name());

        settings.put("elicit.services.fhhs.url", "   ");
        assertThrows(SiteServices.Unmapped.class, () -> services.resolve("{service:fhhs}/x"), "a blank value maps nothing");
    }

    /** UC-020 BR-010: a mapping that is not an absolute http(s) address with a host, and nothing else, is wrong. */
    @ParameterizedTest
    @ValueSource(strings = {"fhhs:8080", "/fhhs", "ftp://fhhs/x", "http://", "http://user:secret@fhhs:8080",
            "http://fhhs:8080/?a=1", "http://fhhs:8080/#top", "http://fh hs:8080"})
    void aWrongMappingIsNeverCalledAndItsValueNeverShown(String mapped) {
        settings.put("elicit.services.fhhs.url", mapped);
        SiteServices.Unmapped wrong = assertThrows(SiteServices.Unmapped.class, () -> services.resolve("{service:fhhs}/x"), mapped);
        assertEquals("Site service 'fhhs' is wrongly mapped: elicit.services.fhhs.url (ELICIT_SERVICES_FHHS_URL) must be an"
                + " absolute http or https address with a host and no user information, query or fragment", wrong.getMessage());
        assertFalse(wrong.getMessage().contains("secret"));
    }

    /** UC-020 BR-010: the variable is the name upper-cased with each hyphen as _, as MicroProfile Config reads it. */
    @Test
    void theEnvironmentVariableIsTheOneMicroProfileConfigReads() {
        assertEquals("elicit.services.family-report.url", SiteServices.setting("family-report"));
        assertEquals("ELICIT_SERVICES_FAMILY_REPORT_URL", SiteServices.variable("family-report"));

        EnvConfigSource environment = new EnvConfigSource(Map.of(SiteServices.variable("family-report"), "http://family:8080"), 300);
        assertEquals("http://family:8080", environment.getValue(SiteServices.setting("family-report")));
        SiteServices fromEnvironment = SiteServices.of(name -> Optional.ofNullable(environment.getValue(name)));
        assertEquals(Optional.of("http://family:8080/r"), fromEnvironment.resolve("{service:family-report}/r"));
    }
}
