# UC-001: Enter Survey via Access Code

## Overview

- **ID:** UC-001
- **Name:** Enter Survey via Access Code
- **Primary Actor:** Respondent
- **Goal:** A respondent uses an access code supplied to them (e.g., via an invitation email from the Admin app) to authenticate and reach either the survey-taking flow or the reports flow.
- **Status:** Implemented

## Preconditions

- A survey exists in the system and has a path (BR-022).
- The respondent has been issued an access code associated with a survey (out of scope — issued by the companion Admin app), OR the deployment has auto-registration enabled for testing.

## Main Success Scenario

1. Respondent navigates to the survey's login page, `/<survey path>` (BR-022), optionally through an invitation link that carries the access code (`/<survey path>/<access code>`, A6).
2. System presents an access code entry field. It names no survey and lists none. Where the site offers more than one language, a language selector sits directly above the field (A8).
3. Respondent enters their access code (5–12 characters, case-sensitive).
4. Respondent clicks Login (or presses Enter).
5. System validates the access code length and looks up a matching, existing respondent record for the survey the address names and the access code.
6. System records the login: increments the respondent's login count, and sets the first-access timestamp if this is the first login.
7. System routes the respondent onward: to the survey-answering flow if the respondent's survey is still active, or to the reports flow if the respondent has already finalized the survey.

## Alternative Flows

**A1: Access code not found**
- **Trigger:** No respondent record matches the entered access code for the survey.
- System shows an "Invalid access code" notification and the respondent remains on the login page.
- System logs the failure at WARN, naming the survey and how many attempts have failed on this page, and counts it on the `survey.login.failed` metric (BR-020). The code that was typed is in neither.
- Note: the code contains commented/documented fallback rules (search by access code across all active surveys; fall back to the lowest survey id) that are described in a Javadoc comment on `AccessCodeService.getUser` but are not actually implemented — only an exact survey + access code match is performed. This is a gap between documented intent and behavior, not a supported flow.

**A2: Auto-registration enabled**
- **Trigger:** No respondent record matches the access code, the page is for one survey (its own path, or `/` where there is only one survey), and the `accessCode.autoRegister` configuration property is `true` (off by default; on in the dev and test profiles).
- System automatically creates and activates a new respondent for the entered access code and proceeds to the survey-answering flow.
- From here on the new respondent is treated like a registered one: every later step of the survey, the report page after Finish included (UC-005), behaves the same for both.
- The login page tells the respondent to enter an access code of 5 to 12 characters (BR-001). It shows no warning: auto-registration is a site's choice (BR-002).

**A3: Access code fails client-side validation**
- **Trigger:** The entered access code is empty, or shorter than 5 characters, or longer than 12 characters.
- The access code field is marked invalid with an inline error message; the Login action is blocked until corrected.

**A4: No surveys configured**
- **Trigger:** The system has zero surveys defined.
- The login page displays "There are no surveys to log in to"; clicking Login repeats it and attempts nothing.

**A5: Returning respondent with an existing browser session**
- **Trigger:** The respondent already has an active browser session with survey/respondent state.
- System skips the login form entirely and routes directly to the survey-answering or reports flow per step 7.
- If the address names a different survey than the one the session is for, the login form of that survey is shown instead: opening another survey's address is a request to sign in to it.
- If the address carries an access code other than the signed-in respondent's, System ends the session and continues with A6: such a link is someone else's, or the same person's for another registration (BR-026). A link with the signed-in respondent's own code, or an address without a code, continues the session.

**A6: The link carries the access code**
- **Trigger:** The respondent opens `/<survey path>/<access code>`, with or without a query such as `?lang=es-419`.
- System fills the access code field from the link and replaces the page address with `/<survey path>`, keeping the query, so the code is left neither in the address bar nor in the browser history (BR-021).
- The respondent clicks Login; nothing is submitted for them.

**A7: The address names no survey**
- **Trigger:** The respondent opens `/`, or an address whose first segment is no survey's path (a mistyped path, or `/login` from a link written before surveys had paths).
- System presents the same access code field as at a survey's path. Nothing on the page says whether the address named a survey or which surveys exist (BR-024).
- With exactly one survey, the sign-in is for that survey, as in the main scenario.
- With several, System looks the access code up across all surveys. A code that belongs to exactly one respondent signs that respondent in to their survey (steps 6 and 7). A code that belongs to none, or to respondents of more than one survey, is answered as in A1; the second case is also logged at WARN without the code, so the site can tell those respondents to use their survey's own address.
- Nobody is auto-registered here (A2), because there is no survey to register in.
- A second segment is still read as an access code and removed from the address (A6), leaving the first segment as it was typed.

**A8: The respondent changes the language on the login page**
- **Trigger:** The respondent chooses a language from the selector above the access code field (step 2).
- System redisplays the login page in that language, laid out in its direction, and remembers the choice for the browser session, exactly as the selector in the header does (UC-009 steps 4 and 5).
- The access code field holds what it held before the change (BR-027).
- Use case continues at step 3.

## Postconditions

**Success:**
- The respondent's identity (respondent id, survey) is established for the browser session.
- The respondent is routed to the section they should see next (new or in-progress survey) or to their reports (already finalized).

**Failure:**
- No respondent session is established; the respondent remains on the login page with an error notification.

## Business Rules

- **BR-001:** An access code must be between 5 and 12 characters, inclusive, and is case-sensitive.
- **BR-002:** Auto-registration of a respondent from an unrecognized access code is only permitted when `accessCode.autoRegister` is enabled; it defaults to disabled, and a site may enable it to let people start a survey without being registered beforehand. An auto-registered respondent has no subject row: no name, contact details, External ID or department. Admin lists it as "Auto-registered" for every console user (Admin UC-002 BR-181), and a post-survey action receives no subject identity for it. Anyone who can reach the login page can start the survey, so no access code is ever a failed attempt (BR-020) and the code a respondent picks is the only thing that brings them back to their answers.
- **BR-003:** A respondent whose survey is still active (not finalized) is routed to the survey-answering flow on login; a respondent who has finalized the survey is routed to the reports flow instead.
- **BR-020:** An access code that matches no respondent is a failed attempt: it is logged at WARN and counted by survey on the `survey.login.failed` metric. The code that was typed is never logged. Restoring a session after a reconnect is not an attempt, whatever its outcome, and with auto-registration on (BR-002) no attempt fails.
- **BR-021:** Once the login page has read an access code from its address, it replaces the address with the same address without the code. The access log does not record the request that carried the code (NFR-015).
- **BR-022:** Every survey has a path (`survey.surveys.url_path`), and `/<path>` is its login page. The path is authored in Author (Author UC-004), carried in the survey definition file and written by Admin's import and update; Survey only reads it. It is lowercase letters, digits, `-` and `_`, starts with a letter or digit, is at most 63 characters, and is unique among the surveys of a site; the address is matched without regard to case. Existing surveys were given the slug of their name by migration V027. The header title, the Login menu item, a logout (UC-006) and a lost session lead back to the path the respondent came in by.
- **BR-023:** A path may not be a name the application serves itself: `section`, `report`, `review`, `about`, `version`, `logout`, `login`, `api`, `brand`, `q`, `vaadin`, `icons`, `images`, `themes`, `connect`, `error`, `aura`, `lumo`, `assets`. Author and Admin refuse them; Survey would serve its own page at such an address, or answer that nothing is there, never a survey. The last three are where the user interface framework serves its theme and asset files (V028; umbrella #263).
- **BR-024:** No page lists the surveys a site hosts, and an address that names no survey looks and answers like `/`, so the paths in use cannot be found by trying addresses. Access codes are unique within a survey, not across surveys, which is why a code entered where no survey is named must match exactly one respondent. With auto-registration on (BR-002) the two kinds of address do differ, since only a survey's own address registers a new code; such a site has chosen to be open.
- **BR-025:** `/login` and `/login/<access code>` are no longer addresses of their own. They are handled as A7: an invitation link of the old form still fills the field and signs in where the code is unambiguous, but new links are written as `/<survey path>/<access code>`.
- **BR-026:** A link's access code decides whose session is shown: a browser signed in as one respondent never shows that respondent's survey or reports to whoever opens a link with another code. The code is compared with the session's only, exactly as written (BR-001); it is not looked up, logged or counted until Login is clicked (BR-020), so the page does not tell whether it exists. The session ends when the link is opened, not when the new sign-in succeeds, because a refresh or a change of language reloads the login page without the code (BR-021) and would otherwise bring the earlier respondent back. Answers are saved as they are given, so the earlier respondent loses nothing and signs in again with their own code.
- **BR-027:** The login page offers the language choice of UC-009 a second time, directly above the access code field (below the auto-registration instructions where those are shown), because a respondent who cannot read the page needs it before anything else. It lists the languages the header's selector lists, each in its own name, shows the language in force (a link's language included, UC-009 BR-003), and is absent where the site offers one language only. Whatever the access code field holds when a language is chosen there, typed or filled in from a link, is in the field again once the page is redisplayed. For that, System holds it in the server's session for the one reload: it is never put in the address or stored in the browser (BR-021), is removed the next time the login page is shown, and is not used if that takes more than a minute. It is not looked up, logged or counted until Login is clicked (BR-020). A change of language through the header's selector reloads the page without it.
