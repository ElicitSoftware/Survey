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

import com.elicitsoftware.model.Respondent;
import com.elicitsoftware.model.Survey;
import com.elicitsoftware.response.AddResponse;
import com.elicitsoftware.util.DatabaseRetryUtil;
import io.micrometer.core.annotation.Timed;
import io.micrometer.core.instrument.Metrics;
import io.quarkus.logging.Log;
import jakarta.enterprise.context.RequestScoped;
import jakarta.transaction.Transactional;
import org.hibernate.Hibernate;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;

/**
 * Service class for managing and handling survey access codes and their associated
 * respondents. This class provides functionalities such as access code generation,
 * respondent registration, survey retrieval, user login, and deactivation.
 * <p>
 * The class uses a secure random access code generator to create unique access codes for
 * surveys and manages these access codes associated with survey respondents. It
 * also provides transactional capabilities for database operations.
 */
@RequestScoped
public class AccessCodeService {

    private static final String ACCESS_CODE_ERROR = "Error Generating Access Code";

    private final RandomStringGenerator randomStringGenerator;

    /** The access code alphabet, the same as Admin's (Admin UC-015 BR-050). */
    static final String ACCESS_CODE_ALPHABET = "BCDFGHJKLMNPQRSTVWXZbcdfghjkmnpqrstvwxz2456789";

    @ConfigProperty(name = "accessCode.autoRegister", defaultValue = "false")
    boolean autoRegister;

    /**
     * Constructs a new instance of the AccessCodeService class.
     * <p>
     * This constructor initializes the AccessCodeService with a specialized RandomStringGenerator
     * that generates random strings of length 9, seeded with a cryptographically secure random
     * number generator.
     * <p>
     * The character set is the one Admin issues access codes from (Admin UC-015 BR-050): the 20
     * upper-case consonants, the 19 lower-case consonants without {@code l}, and the digits
     * {@code 2 4 5 6 7 8 9}, 46 characters each appearing once. It leaves out characters that are
     * easily misread, such as {@code 0}/{@code O} and {@code 1}/{@code l}/{@code I}.
     */
    public AccessCodeService() {
        super();
        randomStringGenerator = new RandomStringGenerator(9, new SecureRandom(), ACCESS_CODE_ALPHABET);
    }

    /**
     * Retrieves a map containing survey data.
     *
     * @return A HashMap where the key is a String ("Surveys") and the value is a List of Survey objects
     * representing all surveys retrieved from the database.
     */
    public HashMap<String, List<Survey>> getSurveys() {
        HashMap<String, List<Survey>> hm = new HashMap<>();
        hm.put("Surveys", Survey.list("ORDER BY displayOrder, id"));
        return hm;
    }

    /**
     * Retrieves a survey from the database based on its unique identifier.
     *
     * @param id The unique identifier of the survey to be retrieved.
     * @return The {@code Survey} object corresponding to the provided identifier,
     * or {@code null} if no survey is found with the given ID.
     */
    public Survey getSurvey(int id) {
        return Survey.findById(id);
    }

    /**
     * Adds a unique access code for a respondent in the context of the specified survey.
     * <p>
     * This method delegates the access code generation and respondent association to the {@code addAccessCode}
     * method. It ensures that the access code is successfully created for the given survey and returns
     * the resulting response.
     *
     * @param surveyId The unique identifier of the survey for which the access code is to be added.
     * @return An {@code AddResponse} object containing either the generated access code and respondent ID
     * or an error message, depending on the operation's success.
     */
    @Transactional
    public AddResponse putAccessCode(int surveyId) {
        return addAccessCode(surveyId);
    }

    /**
     * Adds a unique access code for a respondent in the context of the specified survey.
     * <p>
     * The method generates a unique access code for the given survey and associates it with a newly created
     * respondent. If the survey does not exist or if access code generation fails, the response contains
     * an error indicating the issue. Otherwise, the response includes the generated access code and the
     * respondent's ID.
     *
     * @param surveyId The unique identifier of the survey for which the access code is to be added.
     * @return An {@code AddResponse} object containing either the generated access code and respondent ID
     * or an error message, depending on the operation's success.
     */
    public AddResponse addAccessCode(int surveyId) {
        AddResponse ar = new AddResponse();
        // Access codes have to be unique within a survey
        String accessCode = generateUniqueAccessCode(4, 0, surveyId);
        Survey survey = Survey.findById(surveyId);

        if (survey == null || Objects.equals(accessCode, ACCESS_CODE_ERROR)) {
            ar.setError(ACCESS_CODE_ERROR);
            return ar;
        }

        Respondent respondent = new Respondent();
        respondent.accessCode = accessCode;
        respondent.survey = survey;
        DatabaseRetryUtil.executeWithRetry(
                () -> respondent.persist(),
                "adding new respondent for survey " + surveyId
        );
        ar.setAccessCode(respondent.accessCode);
        ar.setRespondentId(respondent.id);
        return ar;
    }

    /**
     * Generates a unique access code for a given survey by attempting to create a random string
     * and checking if it already exists within the context of the specified survey.
     * If a duplicate access code is found, the method recursively tries again until a unique
     * access code is generated or the maximum number of attempts is reached.
     *
     * @param maxTries   The maximum number of attempts allowed to generate a unique access code.
     * @param currentTry The current attempt number in the access code generation process.
     * @param surveyId   The unique identifier of the survey for which the access code is being generated.
     * @return The generated unique access code as a String, or the predefined error value if the maximum
     * number of attempts is exceeded.
     */
    private String generateUniqueAccessCode(int maxTries, int currentTry, int surveyId) {
        if (currentTry >= maxTries) {
            return ACCESS_CODE_ERROR;
        }
        //Generate a random string for the access code.
        String accessCode = randomStringGenerator.nextString();
        Respondent respondent = Respondent.findBySurveyAndAccessCode(surveyId, accessCode);
        if (respondent == null) {
            return accessCode;
        } else {
            return generateUniqueAccessCode(maxTries, currentTry + 1, surveyId);
        }
    }

    /**
     * Logs in a respondent for a given survey using a provided unique access code.
     * If no respondent exists, a new respondent may be auto-registered based
     * on the system's configuration.
     * <p>
     * When a valid respondent is found:
     * - Increments the number of logins for the respondent.
     * - Sets the first access date if it's not already set.
     * - Persists these changes to the database.
     * <p>
     * If no existing respondent is found for the given access code:
     * - Auto-registers a new respondent if the system allows it, assigns
     * the survey ID, access code, and active status, then persists the respondent.
     *
     * @param surveyId The unique identifier of the survey for which the respondent
     *                 is logging in.
     * @param accessCode    The unique access code associated with the respondent attempting to log in.
     * @return The {@code Respondent} object representing the logged-in user.
     * Returns a new or updated respondent object, or {@code null} if
     * the respondent cannot be determined and auto-registration is disabled.
     */
    @Timed(value = "survey.login", description = "Time to authenticate and login respondent", histogram = true)
    @Transactional
    public Respondent login(int surveyId, String accessCode) {
        long start = System.currentTimeMillis();
        try {
            Respondent user = getUser(surveyId, accessCode);

            Survey survey = Survey.findById(surveyId);
            //Check for a valid survey id
            if (user == null) {
                if (autoRegister) {
                    final Respondent newUser = new Respondent();
                    newUser.active = true;
                    newUser.survey = survey;
                    newUser.accessCode = accessCode;
                    newUser.logins = newUser.logins + 1;
                    if (newUser.firstAccessDt == null) {
                        newUser.firstAccessDt = OffsetDateTime.now();
                    }
                    DatabaseRetryUtil.executeWithRetry(
                            () -> newUser.persistAndFlush(),
                            "auto-registering new user for survey " + surveyId
                    );
                    // The respondent outlives this transaction in the UI session, and the report
                    // page reads the survey's reports from it (UC-005 BR-014). The lookup of a
                    // registered respondent fetches them; do the same here (UC-001 A2).
                    if (survey != null) {
                        Hibernate.initialize(survey.reports);
                    }
                    user = newUser;
                }
            } else {
                recordLogin(user);
            }
            return user;
        } finally {
            Log.info("Access code login took: " + (System.currentTimeMillis() - start) + "ms");
        }
    }

    /**
     * Signs in with an access code alone, at an address that names no survey (UC-001 A7,
     * BR-024). The code is looked up across every survey and must belong to exactly one
     * respondent. Access codes are unique within a survey, not across surveys, so a code can
     * match more than one; that is answered like a code that matches none, and logged at WARN
     * without the code. Nobody is auto-registered here: there is no survey to register in.
     *
     * @param accessCode the access code the respondent entered
     * @return the respondent, or {@code null} when the code matches none or more than one
     */
    @Timed(value = "survey.login", description = "Time to authenticate and login respondent", histogram = true)
    @Transactional
    public Respondent loginAnySurvey(String accessCode) {
        List<Respondent> matches = Respondent.findByAccessCode(accessCode);
        if (matches.size() != 1) {
            if (matches.size() > 1) {
                Log.warn("An access code entered without a survey belongs to respondents of "
                        + matches.size() + " surveys; it is refused. Its respondents can sign in at their survey's own address.");
            }
            return null;
        }
        Respondent user = matches.get(0);
        recordLogin(user);
        return user;
    }

    /** Counts the login of an active respondent and stamps the first one (UC-001 step 6). */
    private void recordLogin(Respondent user) {
        if (user.active) {
            user.logins = user.logins + 1;
            if (user.firstAccessDt == null) {
                user.firstAccessDt = OffsetDateTime.now();
            }
            DatabaseRetryUtil.executeWithRetry(
                    () -> user.persistAndFlush(),
                    "updating login info for user " + user.id
            );
        }
    }

    /** Counts failed sign-in attempts, by survey (UC-001 BR-020). */
    public static final String FAILED_LOGIN_COUNTER = "survey.login.failed";

    /**
     * Records that an access code typed on the login page matched no respondent (UC-001 A1,
     * BR-020): one WARN line and one count on {@link #FAILED_LOGIN_COUNTER}. The code that was
     * typed is not part of either. A restored session never comes here; it is not an attempt.
     *
     * @param surveyId      the survey the login page was for, or null at an address that names
     *                      none (UC-001 A7), counted under {@code none}
     * @param attemptOnPage how many attempts have failed on this page so far, this one included
     */
    public void loginFailed(Integer surveyId, int attemptOnPage) {
        String survey = surveyId == null ? "none" : String.valueOf(surveyId);
        Metrics.counter(FAILED_LOGIN_COUNTER, "survey", survey).increment();
        Log.warn("Failed access code attempt for survey " + survey + " (" + attemptOnPage + " on this page)");
    }

    /**
     * Whether an access code that matches no respondent registers a new one at login
     * ({@code accessCode.autoRegister}, UC-001 A2).
     *
     * @return {@code true} if auto-registration is on
     */
    public boolean isAutoRegister() {
        return autoRegister;
    }

    /**
     * Returns a respondent based on the specified survey ID and access code following these rules:
     * 1) If a survey ID is provided (not zero), it retrieves the respondent associated
     * with the given survey and access code, regardless of the survey's active status.
     *
     * @param surveyId The unique identifier of the survey. A value of zero indicates no specific survey ID is provided.
     * @param accessCode    The unique access code associated with the respondent.
     * @return A {@code Respondent} object corresponding to the given survey ID and access code,
     * or {@code null} if no respondent is found matching the specified criteria.
     */
    // This method will return user based on this logic:
    // 1) return user from survey not based on active status if they
    //    specifically request a survey and access code.
    // 2) search database by access code for active survey if
    //    found return the lowest survey number.
    //    e.g. fhhs survey or consent survey if fhhs is not active
    // 3) if all surveys are complete return the lowest survey
    //    e.g. fhhs if both are complete.
    private Respondent getUser(int surveyId, String accessCode) {
        Respondent user = null;
        if (surveyId != 0) {
            user = Respondent.findBySurveyAndAccessCode(surveyId, accessCode);
        }
        return user;
    }

    /**
     * Deactivates a respondent by setting their active status to false.
     * If the respondent has not been finalized yet, sets the finalized date to the current time.
     * Updates and persists the changes to the database.
     *
     * @param respondentId The unique identifier of the respondent to be deactivated.
     * @return The {@code Respondent} object after updating its status and finalized date,
     * or the unchanged object if the respondent was not active.
     */
    @Transactional
    public Respondent deactivate(int respondentId) {
        Respondent user = Respondent.findById(respondentId);
        if (user.active) {
            user.active = false;
            if (user.finalizedDt == null) {
                user.finalizedDt = OffsetDateTime.now();
            }
            DatabaseRetryUtil.executeWithRetry(
                    () -> user.persistAndFlush(),
                    "deactivating user " + respondentId
            );
        }
        return user;
    }
}
