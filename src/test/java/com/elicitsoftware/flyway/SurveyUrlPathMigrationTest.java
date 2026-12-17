package com.elicitsoftware.flyway;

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
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * UC-001 BR-022, BR-023: what {@code V027__Survey_Url_Path.sql} does to a database that already
 * holds surveys (issue #271), and what {@code V028__Reserve_Framework_Path_Segments.sql} does to
 * a survey holding a path that became reserved (ElicitSurvey#263).
 * <p>
 * Every {@code @QuarkusTest} database has run V027 before the fixture surveys were inserted, so
 * the migration's backfill met no survey there. These tests insert surveys without a path, run
 * the migration script itself again (it is written to be safe on a database that has it
 * already) and read the paths it gave them. Each test works in one transaction as the schema
 * owner and rolls it back, so no survey and no path outlives it.
 */
@QuarkusTest
@QuarkusTestResource(PostgresTestResource.class)
class SurveyUrlPathMigrationTest {

    private static final String GREENFIELD = "db/migration/V027__Survey_Url_Path.sql";
    private static final String UPGRADE = "db/migration-v3/V027__Survey_Url_Path.sql";
    private static final String RESERVE_GREENFIELD = "db/migration/V028__Reserve_Framework_Path_Segments.sql";
    private static final String RESERVE_UPGRADE = "db/migration-v3/V028__Reserve_Framework_Path_Segments.sql";

    @Inject
    @io.quarkus.agroal.DataSource("owner")
    javax.sql.DataSource owner;

    /** A piece of work done on one owner connection. */
    @FunctionalInterface
    private interface Work {
        void on(Connection c) throws SQLException;
    }

    /** Runs the work in a transaction that is always rolled back. */
    private void rolledBack(Work work) throws SQLException {
        try (Connection c = owner.getConnection()) {
            c.setAutoCommit(false);
            try {
                work.on(c);
            } finally {
                c.rollback();
                c.setAutoCommit(true);
            }
        }
    }

    private static String script(String resource) {
        try (InputStream in = Thread.currentThread().getContextClassLoader().getResourceAsStream(resource)) {
            assertNotNull(in, resource + " is on the classpath");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static void run(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }

    /**
     * Gives every survey already there a path of its own, so the paths the migration hands out
     * below depend only on the surveys the test inserts.
     */
    private static void setTheFixtureSurveysAside(Connection c) throws SQLException {
        run(c, "UPDATE survey.surveys SET url_path = 'fixture-' || id WHERE url_path IS NULL");
    }

    private static void insert(Connection c, int id, String name, String path) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO survey.surveys (id, survey_key, name, display_order, title, url_path) "
                        + "VALUES (?, ?, ?, ?, 'V027 test', ?)")) {
            ps.setInt(1, id);
            ps.setObject(2, UUID.randomUUID());
            ps.setString(3, name);
            ps.setInt(4, id);
            ps.setString(5, path);
            ps.executeUpdate();
        }
    }

    private static String pathOf(Connection c, int id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT url_path FROM survey.surveys WHERE id = ?")) {
            ps.setInt(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next(), "survey " + id + " exists");
                return rs.getString(1);
            }
        }
    }

    @Test
    void given_surveysWithoutAPath_when_theMigrationRuns_then_eachGetsTheSlugOfItsName() throws SQLException {
        String migration = script(GREENFIELD);
        rolledBack(c -> {
            setTheFixtureSurveysAside(c);
            insert(c, 970001, "Zq  Clinic Intake (2026)!", null);
            insert(c, 970002, "!!!", null);
            insert(c, 970003, "Ünïcödé", null);

            run(c, migration);

            assertEquals("zq-clinic-intake-2026", pathOf(c, 970001),
                    "lower case, every run of other characters one hyphen, none at either end");
            assertEquals("survey", pathOf(c, 970002), "a name with no letter or digit");
            assertEquals("n-c-d", pathOf(c, 970003), "only a-z and 0-9 are kept");
        });
    }

    @Test
    void given_aLongName_when_theMigrationRuns_then_thePathIsCutAt59AndEndsInNoHyphen() throws SQLException {
        String migration = script(GREENFIELD);
        rolledBack(c -> {
            setTheFixtureSurveysAside(c);
            insert(c, 970011, "y".repeat(70), null);
            // The 59th character of this slug is the hyphen between the two words.
            insert(c, 970012, "z".repeat(58) + " tail", null);

            run(c, migration);

            assertEquals("y".repeat(59), pathOf(c, 970011));
            assertEquals("z".repeat(58), pathOf(c, 970012));
        });
    }

    @Test
    void given_namesWithTheSameSlug_when_theMigrationRuns_then_theLaterOnesAreNumberedFromTwo() throws SQLException {
        String migration = script(GREENFIELD);
        rolledBack(c -> {
            setTheFixtureSurveysAside(c);
            insert(c, 970021, "Zq Twin", null);
            insert(c, 970022, "zq twin", null);
            insert(c, 970023, "ZQ--TWIN", null);
            insert(c, 970024, "Zq Taken", null);
            insert(c, 970020, "Some other name", "zq-taken");

            run(c, migration);

            assertEquals("zq-twin", pathOf(c, 970021), "the lowest id keeps the plain slug");
            assertEquals("zq-twin-2", pathOf(c, 970022));
            assertEquals("zq-twin-3", pathOf(c, 970023));
            assertEquals("zq-taken-2", pathOf(c, 970024), "a path a survey already has is not given again");
            assertEquals("zq-taken", pathOf(c, 970020), "a survey that has a path keeps it");
        });
    }

    @Test
    void given_aNameThatSlugsToAReservedSegment_when_theMigrationRuns_then_itIsNumbered() throws SQLException {
        String migration = script(GREENFIELD);
        String[] reserved = {"section", "report", "review", "about", "version", "logout", "login",
                "api", "brand", "q", "vaadin", "icons", "images", "themes", "connect", "error"};
        rolledBack(c -> {
            setTheFixtureSurveysAside(c);
            for (int i = 0; i < reserved.length; i++) {
                insert(c, 970100 + i, reserved[i].toUpperCase(java.util.Locale.ROOT), null);
            }

            run(c, migration);

            for (int i = 0; i < reserved.length; i++) {
                assertEquals(reserved[i] + "-2", pathOf(c, 970100 + i),
                        "/" + reserved[i] + " is a page of the application");
            }
        });
    }

    @Test
    void given_aPathAnotherSurveyHas_when_written_then_theUniqueIndexRefusesIt() throws SQLException {
        rolledBack(c -> {
            insert(c, 970201, "First", "zq-only-one");

            SQLException refused = assertThrows(SQLException.class, () -> insert(c, 970202, "Second", "zq-only-one"));

            assertEquals("23505", refused.getSQLState(), "unique violation");
            assertTrue(refused.getMessage().contains("surveys_url_path_un"), refused.getMessage());
        });
    }

    @Test
    void given_surveysWithoutAPath_when_written_then_theUniqueIndexLetsThemBe() throws SQLException {
        rolledBack(c -> {
            insert(c, 970211, "No path", null);
            insert(c, 970212, "No path either", null);

            assertEquals(null, pathOf(c, 970211));
            assertEquals(null, pathOf(c, 970212));
        });
    }

    @Test
    void given_aMalformedPath_when_written_then_theCheckRefusesIt() throws SQLException {
        String[] malformed = {"Upper", "has space", "-leading-hyphen", "_leading_underscore", "a/b", "", "ñandú"};
        for (int i = 0; i < malformed.length; i++) {
            int id = 970300 + i;
            String path = malformed[i];
            rolledBack(c -> {
                SQLException refused = assertThrows(SQLException.class, () -> insert(c, id, "Malformed", path),
                        "'" + path + "' is no path");

                assertEquals("23514", refused.getSQLState(), "check violation for '" + path + "'");
                assertTrue(refused.getMessage().contains("surveys_url_path_ck"), refused.getMessage());
            });
        }
    }

    @Test
    void given_aWellFormedPath_when_written_then_itIsKept() throws SQLException {
        rolledBack(c -> {
            insert(c, 970401, "Well formed", "9-lives_and-more");
            insert(c, 970402, "Shortest", "a");

            assertEquals("9-lives_and-more", pathOf(c, 970401));
            assertEquals("a", pathOf(c, 970402));
        });
    }

    @Test
    void given_surveysAtAuraLumoAndAssets_when_V028Runs_then_eachIsMovedToAFreePath() throws SQLException {
        String migration = script(RESERVE_GREENFIELD);
        rolledBack(c -> {
            insert(c, 970501, "Aura", "aura");
            insert(c, 970502, "Lumo", "lumo");
            insert(c, 970503, "Assets", "assets");
            insert(c, 970504, "Holds the first free one", "lumo-2");
            insert(c, 970505, "Not reserved", "aurora");

            run(c, migration);

            assertEquals("aura-2", pathOf(c, 970501));
            assertEquals("lumo-3", pathOf(c, 970502), "lumo-2 is another survey's");
            assertEquals("assets-2", pathOf(c, 970503));
            assertEquals("lumo-2", pathOf(c, 970504));
            assertEquals("aurora", pathOf(c, 970505), "a path that only begins like one is left alone");

            run(c, migration);

            assertEquals("aura-2", pathOf(c, 970501), "running it again moves nothing further");
        });
    }

    @Test
    void theUpgradeTracksCopyOfV028IsTheSameScript() {
        assertEquals(script(RESERVE_GREENFIELD), script(RESERVE_UPGRADE));
    }

    /**
     * The upgrade track runs its own copy of the script. The two are meant to be one script, so
     * the tests above, which run the greenfield copy, hold for the upgrade as well.
     */
    @Test
    void theUpgradeTracksCopyIsTheSameScript() {
        assertEquals(script(GREENFIELD), script(UPGRADE));
    }
}
