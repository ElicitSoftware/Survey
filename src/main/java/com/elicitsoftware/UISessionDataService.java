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
import com.elicitsoftware.response.NavResponse;
import com.vaadin.quarkus.annotation.NormalUIScoped;
import jakarta.inject.Inject;

/**
 * Service class for managing UI session-specific data in a Vaadin application.
 * This service is scoped to the UI level, meaning each browser tab/window will have
 * its own instance of this service, preventing data leakage between different UI sessions.
 *
 * <p>The service maintains essential session state including:
 * <ul>
 *   <li>Survey ID - identifies the current survey being taken</li>
 *   <li>Respondent - the current user taking the survey</li>
 *   <li>Navigation Response - tracks the current navigation state</li>
 * </ul>
 *
 * <p>This service uses {@code @NormalUIScoped} annotation which ensures proper
 * CDI scoping for Vaadin UI contexts, providing isolation between different
 * browser tabs/windows.
 *
 * @see com.elicitsoftware.model.Respondent
 * @see com.elicitsoftware.response.NavResponse
 * @see com.vaadin.quarkus.annotation.NormalUIScoped
 */
@NormalUIScoped
public class UISessionDataService {
    
    @Inject
    SessionPersistenceService sessionPersistenceService;
    
    /** The ID of the survey currently being taken by the respondent. */
    private Integer surveyId;

    /** See {@link #getHomePath()}. Kept for the life of the UI; not part of the persisted session. */
    private String homePath;

    /** The respondent (user) currently taking the survey. */
    private Respondent respondent;

    /** The current navigation response containing step and navigation state. */
    private NavResponse navResponse;

    /**
     * Gets the survey ID for the current session.
     *
     * @return the survey ID, or null if no survey is currently active
     */
    public Integer getSurveyId() {
        return surveyId;
    }

    /**
     * Sets the survey ID for the current session.
     * Automatically persists the session data for browser refresh recovery.
     *
     * @param surveyId the survey ID to set
     */
    public void setSurveyId(Integer surveyId) {
        this.surveyId = surveyId;
        persistSessionData();
    }

    /**
     * Gets the respondent for the current session.
     *
     * @return the current respondent, or null if no valid session exists
     */
    public Respondent getRespondent() {
        return respondent;
    }

    /**
     * Sets the respondent for this session.
     * Automatically persists the session data for browser refresh recovery.
     *
     * @param respondent the respondent to set for this session
     */
    public void setRespondent(Respondent respondent) {
        this.respondent = respondent;
        persistSessionData();
    }

    /**
     * Gets the navigation response for the current session.
     *
     * @return the current navigation response, or null if none is set
     */
    public NavResponse getNavResponse() {
        return navResponse;
    }

    /**
     * Sets the navigation response for the current session.
     * Automatically persists the session data for browser refresh recovery.
     *
     * @param navResponse the navigation response to set
     */
    public void setNavResponse(NavResponse navResponse) {
        this.navResponse = navResponse;
        persistSessionData();
    }

    /**
     * Clears all session data by setting all fields to null.
     * This method is typically called when ending a survey session
     * or when the user logs out.
     */
    /**
     * The path the header, the menu, a logout and a lost session lead back to: the path of the
     * survey the respondent is signed in to, or else the first segment of the address the login
     * page was last entered at (UC-001 BR-022, BR-024). Empty for {@code /}.
     *
     * @return the path without a leading slash, never null
     */
    public String getHomePath() {
        if (respondent != null && respondent.survey != null && respondent.survey.urlPath != null) {
            return respondent.survey.urlPath;
        }
        return homePath == null ? "" : homePath;
    }

    /**
     * Remembers the first segment of the address the login page was entered at. A segment that
     * could not be a survey's path is not kept, so nothing typed into an address reaches a link.
     *
     * @param segment the segment, or null or empty for {@code /}
     */
    public void setHomePath(String segment) {
        this.homePath = segment != null && segment.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,62}") ? segment : "";
    }

    public void clear() {
        // Signing out leads back to the survey that was signed out of.
        this.homePath = getHomePath();
        this.surveyId = null;
        this.respondent = null;
        this.navResponse = null;
        // Clear persisted session data as well
        sessionPersistenceService.clearSessionData();
    }
    
    /**
     * Attempts to restore session data from the HTTP session.
     * This method should be called when a new UI is created after a browser refresh.
     * 
     * @return true if session data was successfully restored, false otherwise
     */
    public boolean restoreFromSession() {
        SessionPersistenceService.SessionData sessionData = sessionPersistenceService.restoreSessionData();
        if (sessionData != null) {
            this.surveyId = sessionData.getSurveyId();
            this.respondent = sessionData.getRespondent();
            this.navResponse = sessionData.getNavResponse();
            return true;
        }
        return false;
    }
    
    /**
     * Persists current session data to the HTTP session.
     * This is called automatically when session data changes.
     */
    private void persistSessionData() {
        if (sessionPersistenceService != null) {
            sessionPersistenceService.persistSessionData(surveyId, respondent, navResponse);
        }
    }

    /**
     * Returns a string representation of this UISessionDataService for debugging purposes.
     * The string includes survey ID, respondent ID, current step ID, and respondent details.
     *
     * @return a multi-line string containing the current session state
     */
    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        sb.append("Survey Id: " + surveyId + "\n");
        if (respondent != null) {
            sb.append(respondent.id + "\n");
        } else {
            sb.append("Respondent is null\n");
        }
        if (navResponse != null) {
            sb.append(navResponse.getStep().id + "\n");
        } else {
            sb.append("NavResponse is null\n");
        }
        sb.append("Respondent: " + respondent + "\n");
        return sb.toString();
    }
}
