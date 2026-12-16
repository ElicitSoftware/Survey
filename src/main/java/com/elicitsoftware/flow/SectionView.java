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
import com.elicitsoftware.UISessionDataService;
import com.elicitsoftware.flow.input.*;
import com.elicitsoftware.model.Answer;
import com.elicitsoftware.model.Respondent;
import com.elicitsoftware.model.SelectItem;
import com.elicitsoftware.i18n.ContentTexts;
import com.elicitsoftware.i18n.ContentTranslator;
import com.elicitsoftware.response.NavResponse;
import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.HasLabel;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.component.Unit;
import com.vaadin.flow.data.binder.Binder;
import com.vaadin.flow.data.binder.BinderValidationStatus;
import com.vaadin.flow.data.value.ValueChangeMode;
import com.vaadin.flow.router.HasDynamicTitle;
import com.vaadin.flow.router.Route;
import com.vaadin.quarkus.annotation.NormalUIScoped;
import io.quarkus.logging.Log;
import jakarta.annotation.PostConstruct;
import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;


/**
 * Represents a dynamic view for a specific section within the survey application.
 * <p>
 * This class is responsible for rendering questions dynamically based on the navigation response
 * and respondent data stored in the session. It supports various question types such as text fields,
 * combo boxes, checkboxes, date pickers, radio buttons, and more.
 * <p>
 * Key Features:
 * <ul>
 *   <li>Dynamic question rendering based on the {@link NavResponse} and {@link Respondent} data.</li>
 *   <li>Maintains a display map to track and synchronize UI components during updates.</li>
 *   <li>Handles user interactions and saves responses using the service layer.</li>
 *   <li>Provides navigation controls to move between sections or review responses.</li>
 * </ul>
 * <p>
 * This class integrates with the {@link MainLayout} and initializes its components after dependency injection.
 * This view is UI-scoped to prevent data leakage between browser tabs.
 */
@Route(value = "section", layout = MainLayout.class)
@NormalUIScoped
public class SectionView extends VerticalLayout implements HasDynamicTitle {
    final UI ui = UI.getCurrent();
    @Inject
    QuestionService service;

    @Inject
    UISessionDataService sessionDataService;

    @Inject
    ContentTranslator translator;

    LinkedHashMap<String, Component> displayMap = new LinkedHashMap<>();
    LinkedHashMap<String, Component> oldDisplayMap = new LinkedHashMap<>();
    LinkedHashMap<String, Binder<?>> binders = new LinkedHashMap<>();
    /** The text each question on the page was last drawn with, by display key (UC-002 A2). */
    HashMap<String, String> shownLabels = new HashMap<>();

    Button btnPrevious = null;
    Button btnNext = null;

    NavResponse navResponse = null;
    Respondent respondent;

    private String pageTitle = "";

    private boolean flash;
    
    private int valueChangeTimeout = 900; // Default value change timeout in milliseconds 
    // Track pending save operations
    private int pendingSaveOperations = 0;

    /**
     * Creates the view; the components are built by {@link #init()} once CDI has injected the
     * services.
     */
    public SectionView() {
    }

    @Override
    public String getPageTitle() {
        return pageTitle;
    }

    /**
     * Initializes the section view after dependency injection.
     * <p>
     * This method retrieves the navigation response and respondent data from the UI-scoped session service.
     * If session data is missing (e.g., after browser refresh), it attempts to restore from HTTP session.
     * Finally, it builds the UI components for the current section.
     */
    @PostConstruct
    public void init() {
        navResponse = sessionDataService.getNavResponse();
        respondent = sessionDataService.getRespondent();

        // If session data is missing, try to restore from HTTP session (browser refresh scenario)
        if (respondent == null || navResponse == null) {
            boolean restored = sessionDataService.restoreFromSession();
            if (restored) {
                navResponse = sessionDataService.getNavResponse();
                respondent = sessionDataService.getRespondent();
                // Log successful restoration
                if (navResponse != null && navResponse.getCurrentNavItem() != null) {
                    String currentPath = navResponse.getCurrentNavItem().getPath();
                    Log.info("Session restored successfully to path: " + currentPath);
                }
            }
        }

        // Add null checks and handle missing data gracefully
        if (respondent == null) {
            Notification.show(getTranslation("common.error.sessionExpired"), 3000, Notification.Position.MIDDLE);
            UI.getCurrent().navigate(sessionDataService.getHomePath());
            return;
        }

        if (navResponse == null) {
            // Try to reinitialize if we have a respondent
            try {
                navResponse = service.init(respondent.id, respondent.survey.initialDisplayKey);
                sessionDataService.setNavResponse(navResponse);
            } catch (Exception e) {
                Notification.show(getTranslation("sectionView.error.loadSurvey"), 3000, Notification.Position.MIDDLE);
                UI.getCurrent().navigate(sessionDataService.getHomePath());
                return;
            }
        }

        buildQuestions();
    }

    /**
     * Dynamically builds and updates the UI components for the current section.
     * <p>
     * This method processes the answers from the navigation response, generates the
     * appropriate UI components based on question types, and synchronizes the display map.
     * It also removes obsolete components and adds new ones to the layout.
     * <p>
     * Key Operations:
     * <ul>
     *   <li>Backs up the current display map and clears it for regeneration.</li>
     *   <li>Generates components for each answer and associates them with the display map.</li>
     *   <li>Removes components no longer relevant and adds new components to the layout.</li>
     *   <li>Updates navigation buttons for the current section.</li>
     * </ul>
     */
    private void buildQuestions() {
        Log.debug("Starting buildQuestions() method");

        // Resolved once per draw and handed to every widget: the strings they read off the live
        // Question and SelectItem (tooltip, validation message, placeholder, option labels) are
        // not part of the answer's stored label, so they are translated here.
        ContentTexts texts = respondent == null ? ContentTexts.base()
                : new ContentTexts(translator, respondent.survey, Respondent.snapshotAnchor(respondent.id.intValue()));

        //Save a copy of the display map
        oldDisplayMap = getDisplayComponents();

        //Make a new display map
        displayMap.clear();

        if (navResponse != null) {
            Log.debug("Processing " + navResponse.getAnswers().size() + " answers in navResponse");
            for (Answer answer : navResponse.getAnswers()) {
                if (answer.question == null) {
                    // A section title: the one row of a section that carries no question. The
                    // instance number is not part of that test -- a REPEATed section's instances
                    // have sectionInstance 1, 2, ... and a title row each, and testing for 0 as
                    // well sent them down the question branch to dereference a null question
                    // (samples/FINDINGS.md 5: "navigation stalls after a section REPEAT" was this
                    // NPE, caught by nextSection() and shown as a navigation error).
                    pageTitle = answer.label();
                } else {
                    switch (answer.question.questionType.name) {
                        case GlobalStrings.QUESTION_TYPE_CHECKBOX:
                            ElicitCheckbox checkbox = new ElicitCheckbox(answer, texts);
                            checkbox.component.addValueChangeListener(e -> {
                                saveAnswer(answer, answerText(e.getValue()));
                            });
                            displayMap.put(answer.getDisplayKey(), checkbox.component);
                            if (!binders.containsKey(answer.getDisplayKey())) {
                                binders.put(answer.getDisplayKey(), checkbox.getBinder());
                            }

                            break;
                        case GlobalStrings.QUESTION_TYPE_DATE_PICKER:
                            ElicitDatePicker datePicker = new ElicitDatePicker(answer, texts);
                            datePicker.component.addValueChangeListener(e -> {
                                saveAnswer(answer, answerText(e.getValue()));
                            });
                            displayMap.put(answer.getDisplayKey(), datePicker.component);
                            if (!binders.containsKey(answer.getDisplayKey())) {
                                binders.put(answer.getDisplayKey(), datePicker.getBinder());
                            }
                            break;
                        case GlobalStrings.QUESTION_TYPE_COMBOBOX:
                            ElicitComboBox comboBox = new ElicitComboBox(answer, texts);
                            comboBox.component.addValueChangeListener(e -> {
                                // codedValue, as RADIO does: SelectItem declares no toString(), so
                                // the value itself would persist an identity hash that no rule can
                                // match, no report can read and ElicitComboBox.setValue cannot find
                                // again on the next visit.
                                saveAnswer(answer, e.getValue() == null ? null : e.getValue().codedValue);
                            });
                            displayMap.put(answer.getDisplayKey(), comboBox.component);
                            if (!binders.containsKey(answer.getDisplayKey())) {
                                binders.put(answer.getDisplayKey(), comboBox.getBinder());
                            }
                            break;
                        case GlobalStrings.QUESTION_TYPE_HTML:
                            displayMap.put(answer.getDisplayKey(), new ElicitHtml(answer, texts));
                            break;
                        case GlobalStrings.QUESTION_TYPE_INTEGER:
                            ElicitIntegerField integerField = new ElicitIntegerField(answer, texts);
                            integerField.component.setValueChangeMode(ValueChangeMode.LAZY);
                            integerField.component.setValueChangeTimeout(300);
                            integerField.component.addValueChangeListener(e -> {
                                saveAnswer(answer, answerText(e.getValue()));
                            });
                            displayMap.put(answer.getDisplayKey(), integerField.component);
                            if (!binders.containsKey(answer.getDisplayKey())) {
                                binders.put(answer.getDisplayKey(), integerField.getBinder());
                            }
                            break;
                        case GlobalStrings.QUESTION_TYPE_MODAL:
                            displayMap.put(answer.getDisplayKey(), new ElicitModal(answer, texts));
                            break;
                        case GlobalStrings.QUESTION_TYPE_DOUBLE:
                            ElicitDoubleField numberField = new ElicitDoubleField(answer, texts);
                            numberField.component.setValueChangeMode(ValueChangeMode.LAZY);
                            numberField.component.setValueChangeTimeout(300);
                            numberField.component.addValueChangeListener(e -> {
                                saveAnswer(answer, answerText(e.getValue()));
                            });
                            displayMap.put(answer.getDisplayKey(), numberField.component);
                            if (!binders.containsKey(answer.getDisplayKey())) {
                                binders.put(answer.getDisplayKey(), numberField.getBinder());
                            }
                            break;
                        case GlobalStrings.QUESTION_TYPE_RADIO:
                            ElicitRadioButtonGroup radio = new ElicitRadioButtonGroup(answer, texts);
                            radio.component.addValueChangeListener(e -> {
                                saveAnswer(answer, e.getValue() == null ? null : e.getValue().codedValue);
                            });
                            displayMap.put(answer.getDisplayKey(), radio.component);
                            if (!binders.containsKey(answer.getDisplayKey())) {
                                binders.put(answer.getDisplayKey(), radio.getBinder());
                            }
                            break;
                        case GlobalStrings.QUESTION_TYPE_TEXT:
                            ElicitTextField text = new ElicitTextField(answer, texts);
                            text.component.setValueChangeMode(ValueChangeMode.LAZY);
                            text.component.setValueChangeTimeout(valueChangeTimeout);
                            text.component.addValueChangeListener(e -> {
                                saveAnswer(answer, e.getValue());
                            });

                            displayMap.put(answer.getDisplayKey(), text.component);
                            if (!binders.containsKey(answer.getDisplayKey())) {
                                binders.put(answer.getDisplayKey(), text.getBinder());
                            }
                            break;
                        case GlobalStrings.QUESTION_TYPE_TEXTAREA:
                            ElicitTextArea textArea = new ElicitTextArea(answer, texts);
                            textArea.component.setValueChangeMode(ValueChangeMode.LAZY);
                            textArea.component.setValueChangeTimeout(valueChangeTimeout);
                            textArea.component.addValueChangeListener(e -> {
                                saveAnswer(answer, e.getValue());
                            });
                            displayMap.put(answer.getDisplayKey(), textArea.component);
                            if (!binders.containsKey(answer.getDisplayKey())) {
                                binders.put(answer.getDisplayKey(), textArea.getBinder());
                            }
                            break;
                        case GlobalStrings.QUESTION_TYPE_MULTI_SELECT:
                            ElicitMultiSelectComboBox multiSelect = new ElicitMultiSelectComboBox(answer, texts);
                            multiSelect.component.addValueChangeListener(e -> {
                                saveAnswer(answer, Answer.codedValues(e.getValue()));
                            });
                            displayMap.put(answer.getDisplayKey(), multiSelect.component);
                            if (!binders.containsKey(answer.getDisplayKey())) {
                                binders.put(answer.getDisplayKey(), multiSelect.getBinder());
                            }
                            break;
                        case GlobalStrings.QUESTIION_TYPE_CHECKBOX_GROUP:
                            ElicitCheckboxGroup checkboxGroup = new ElicitCheckboxGroup(answer, texts);
                            checkboxGroup.component.addValueChangeListener(e -> {
                                saveAnswer(answer, Answer.codedValues(e.getValue()));
                            });
                            displayMap.put(answer.getDisplayKey(), checkboxGroup.component);
                            if (!binders.containsKey(answer.getDisplayKey())) {
                                binders.put(answer.getDisplayKey(), checkboxGroup.getBinder());
                            }
                            break;
                        case GlobalStrings.QUESTIION_TYPE_DATE_TIME_PICKER:
                            ElicitDateTimePicker dateTimePicker = new ElicitDateTimePicker(answer, texts);
                            dateTimePicker.component.addValueChangeListener(e -> {
                                saveAnswer(answer, answerText(e.getValue()));
                            });
                            displayMap.put(answer.getDisplayKey(), dateTimePicker.component);
                            if (!binders.containsKey(answer.getDisplayKey())) {
                                binders.put(answer.getDisplayKey(), dateTimePicker.getBinder());
                            }
                            break;
                        case GlobalStrings.QUESTIION_TYPE_EMAIL:
                            ElicitEmailField email = new ElicitEmailField(answer, texts);
                            email.component.setValueChangeMode(ValueChangeMode.LAZY);
                            email.component.setValueChangeTimeout(valueChangeTimeout);
                            email.component.addValueChangeListener(e -> {
                                saveAnswer(answer, e.getValue());
                            });
                            displayMap.put(answer.getDisplayKey(), email.component);
                            if (!binders.containsKey(answer.getDisplayKey())) {
                                binders.put(answer.getDisplayKey(), email.getBinder());
                            }
                            break;
                        case GlobalStrings.QUESTIION_TYPE_MULTI_SELECT_COMBOBOX:
                            ElicitMultiSelectComboBox multiSelectComboBox = new ElicitMultiSelectComboBox(answer, texts);
                            multiSelectComboBox.component.addValueChangeListener(e -> {
                                // The coded values, as MULTI_SELECT and CHECKBOX_GROUP store them:
                                // the Set's own toString() would store object identities (#173).
                                saveAnswer(answer, Answer.codedValues(e.getValue()));
                            });
                            displayMap.put(answer.getDisplayKey(), multiSelectComboBox.component);
                            if (!binders.containsKey(answer.getDisplayKey())) {
                                binders.put(answer.getDisplayKey(), multiSelectComboBox.getBinder());
                            }
                            break;
                        case GlobalStrings.QUESTIION_TYPE_PASSWORD:
                            ElicitPasswordField password = new ElicitPasswordField(answer, texts);
                            password.component.addValueChangeListener(e -> {
                                saveAnswer(answer, e.getValue());
                            });
                            displayMap.put(answer.getDisplayKey(), password.component);
                            if (!binders.containsKey(answer.getDisplayKey())) {
                                binders.put(answer.getDisplayKey(), password.getBinder());
                            }
                            break;
                        case GlobalStrings.QUESTIION_TYPE_TIME_PICKER:
                            ElicitTimePicker timePicker = new ElicitTimePicker(answer, texts);
                            timePicker.component.addValueChangeListener(e -> {
                                saveAnswer(answer, answerText(e.getValue()));
                            });
                            displayMap.put(answer.getDisplayKey(), timePicker.component);
                            if (!binders.containsKey(answer.getDisplayKey())) {
                                binders.put(answer.getDisplayKey(), timePicker.getBinder());
                            }
                            break;
                    }
                }
            }
        }
        // UC-002 A2: a question that stays on the page keeps its component, so the field the
        // respondent is in is not swapped under them -- but its text may have been rewritten by
        // the answer just saved (a token it reads, #243). Give it the new text.
        HashMap<String, String> labels = new HashMap<>();
        if (navResponse != null) {
            for (Answer answer : navResponse.getAnswers()) {
                if (answer.question != null) {
                    labels.put(answer.getDisplayKey(), answer.label());
                }
            }
        }
        for (Map.Entry<String, Component> shown : new ArrayList<>(oldDisplayMap.entrySet())) {
            String key = shown.getKey();
            if (!displayMap.containsKey(key) || Objects.equals(labels.get(key), shownLabels.get(key))) {
                continue;
            }
            if (!relabel(shown.getValue(), labels.get(key))) {
                // Its text is its content (HTML, MODAL): put the newly built one in its place.
                this.remove(shown.getValue());
                oldDisplayMap.remove(key);
                binders.remove(key);
            }
        }
        shownLabels = labels;

        //find the removed items
        HashMap<String, Component> removedMap = map1MinusMap2(oldDisplayMap, displayMap);
        for (Component component : removedMap.values()) {
            this.remove(component);
            if (component.getId().isPresent()) {
                binders.remove(component.getId().get());
            }
        }

        //Components to add
        HashMap<String, Component> addMap = map1MinusMap2(displayMap, oldDisplayMap);
        int index = 0;
        for (Component component : displayMap.values()) {
            if (addMap.containsValue(component)) {
                // Add the flash class for the effect only if this is not the first time adding components
                if (flash && !oldDisplayMap.isEmpty()) {
                    component.addClassName("flash");
                }
                this.addComponentAtIndex(index, component);
            }
            index++;
        }
        addButtons();
        Log.debug("Completed buildQuestions() method successfully");
    }

    /**
     * Gives a question already on the page its rewritten text without replacing it (UC-002 A2),
     * so its value, focus and validation state stay as they are.
     *
     * @param component the component on the page
     * @param label     the question's text as of the answer just saved
     * @return {@code true} when the component took the label; {@code false} when its text is not
     *         a label (an HTML or MODAL question) and the component has to be replaced
     */
    static boolean relabel(Component component, String label) {
        if (!(component instanceof HasLabel labelled)) {
            return false;
        }
        labelled.setLabel(label);
        if (component instanceof TextField text && label != null) {
            // A text field is as wide as its question (see ElicitTextField).
            text.setWidth(label.length(), Unit.CH);
        }
        return true;
    }

    /**
     * Retrieves the current display components from the layout.
     * <p>
     * This method iterates through the child components of the layout and maps them
     * by their unique IDs.
     *
     * @return a LinkedHashMap containing the current display components, keyed by their IDs
     */
    private LinkedHashMap<String, Component> getDisplayComponents() {
        LinkedHashMap<String, Component> componentsMap = new LinkedHashMap<>();
        for (Component child : this.getChildren().toList()) {
            if (child.getId().isPresent()) {
                componentsMap.put(child.getId().get(), child);
            }
        }
        return componentsMap;
    }

    /**
     * Updates the navigation buttons (Previous and Next/Review) based on the current navigation state.
     * <p>
     * This method dynamically creates and configures the navigation buttons:
     * <ul>
     *   <li>The "Previous" button navigates to the previous section if available.</li>
     *   <li>The "Next" button navigates to the next section if available, with input validation on mouseover.</li>
     *   <li>If no next section exists, the "Next" button is replaced with a "Review" button to navigate to the review section.</li>
     * </ul>
     */
    private void addButtons() {
        // Add null checks for navResponse and getCurrentNavItem
        if (navResponse == null || navResponse.getCurrentNavItem() == null) {
            // If navigation data is not available, don't add buttons
            return;
        }

        Button btnNewPrevious = new Button(getTranslation("sectionView.btnPrevious"));
        btnNewPrevious.setId("section-previous-button");
        btnNewPrevious.setDisableOnClick(true);
        btnNewPrevious.setEnabled(navResponse.getCurrentNavItem() != null && navResponse.getCurrentNavItem().getPrevious() != null);
        btnNewPrevious.addThemeVariants(ButtonVariant.LUMO_TERTIARY);
        btnNewPrevious.addClickListener(e -> {
            flash = false;
            previousSection();
        });

        if (btnPrevious != null) {
            this.replace(btnPrevious, btnNewPrevious);
        } else {
            this.add(btnNewPrevious);
        }
        btnPrevious = btnNewPrevious;

        Button btnNewNext = new Button();
        btnNewNext.setId("section-next-button");
        if (navResponse.getCurrentNavItem() != null && navResponse.getCurrentNavItem().getNext() != null) {
            btnNewNext.setText(getTranslation("sectionView.btnNext"));
            btnNewNext.setDisableOnClick(true);
            btnNewNext.setEnabled(navResponse.getCurrentNavItem().getNext() != null);
            btnNewNext.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
            btnNewNext.getElement().addEventListener("mouseover", event -> {
                // Handle the mouseover event
            });
            btnNewNext.addClickListener(e -> {
                        flash = false;
                        if (validateSection()) {
                            nextSection();
                        } else {
                            btnNewNext.setEnabled(true);
                        }
                    }
            );
        } else if (navResponse.getCurrentNavItem() != null && navResponse.getCurrentNavItem().getNext() == null) {
            btnNewNext.setText(getTranslation("sectionView.btnReview"));
            btnNewNext.setDisableOnClick(true);
            btnNewNext.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
            btnNewNext.addClickListener(e -> {
                flash = false;
                if (validateSection()) {
                    review();
                } else {
                    btnNewNext.setEnabled(true);
                }
            });
        }
        if (btnNext != null) {
            this.replace(btnNext, btnNewNext);
        } else {
            this.add(btnNewNext);
        }
        this.btnNext = btnNewNext;
    }

    /**
     * Validates all binders in the current section to ensure they meet the required criteria.
     *
     * <p>This method iterates through all binders and triggers their validation process.
     * If any binder fails validation, the section is considered invalid. The method
     * returns {@code true} if all binders are valid, otherwise {@code false}.</p>
     *
     * @return {@code true} if all binders are valid, {@code false} otherwise.
     */
    private boolean validateSection() {
        boolean valid = true;
        Component firstInvalidComponent = null;

        // Iterate through displayMap in order to find the topmost invalid component
        for (Map.Entry<String, Component> displayEntry : displayMap.entrySet()) {
            String componentKey = displayEntry.getKey();
            Component component = displayEntry.getValue();
            
            // Check if this component has a corresponding binder
            if (binders.containsKey(componentKey)) {
                Binder<?> binder = binders.get(componentKey);
                // Trigger validation and retrieve status
                BinderValidationStatus<?> status = binder.validate();
                // Check if the validation failed
                if (!status.isOk()) {
                    valid = false;
                    // Capture the first (topmost) invalid component
                    if (firstInvalidComponent == null) {
                        firstInvalidComponent = component;
                    }
                }
            }
        }
        
        if (!valid) {
            // Make the component reference final for use in lambda
            final Component componentToScrollTo = firstInvalidComponent;
            if (componentToScrollTo != null) {
                // Schedule the scroll operation to happen after the current server round-trip
                UI.getCurrent().getPage().executeJs(
                    "setTimeout(() => { " +
                    "const element = document.getElementById($0); " +
                    "if (element) { " +
                    "element.scrollIntoView({behavior: 'smooth', block: 'start', inline: 'nearest'}); " +
                    "} " +
                    "}, 200);", 
                    componentToScrollTo.getId().orElse("unknown")
                );
            }
            Notification.show(getTranslation("sectionView.error.fixValidation"), 3000, Notification.Position.MIDDLE);
        }
        return valid;
    }

    /**
     * The text a field's value is saved as (UC-002 BR-017): {@code null} for a cleared field,
     * whose value is {@code null}, and the value's own text otherwise.
     *
     * @param value the field's new value, {@code null} when the respondent cleared it
     * @return the value's text, or {@code null}
     */
    static String answerText(Object value) {
        return value == null ? null : value.toString();
    }

    /**
     * The value an answer is stored with (UC-002 BR-017): an empty text, which an emptied text
     * field or an emptied multi-select gives, is unanswered and stored as {@code null}, like a
     * question that was never answered.
     *
     * @param value the text from the field, possibly {@code null} or empty
     * @return {@code null} for no answer, otherwise the text unchanged
     */
    static String storedValue(String value) {
        return value == null || value.isEmpty() ? null : value;
    }

    /**
     * Whether a field's value changes the stored answer and must be saved (UC-002 BR-017): a clear
     * of an answered question does, a clear of an unanswered one does not.
     *
     * @param stored the answer's stored text, {@code null} when unanswered
     * @param value  the text from the field, possibly {@code null} or empty
     * @return {@code true} when the stored answer differs from what the field now holds
     */
    static boolean changesAnswer(String stored, String value) {
        return !Objects.equals(storedValue(value), stored);
    }

    /**
     * Saves the provided answer and updates the UI components.
     * <p>
     * This method attempts to save the given answer using the service layer. If the save
     * operation is successful, it rebuilds the UI components based on the updated navigation response.
     * <p>
     * In case of an exception, the error is logged for troubleshooting.
     *
     * @param answer the answer object representing the user's response to a question
     */
    private void saveAnswer(Answer answer, String value) {
        flash = true;
        // UC-002 BR-017: an emptied field is unanswered (null), never "", and a clear is a change
        // to save like any other; saving the value already stored does nothing.
        if (changesAnswer(answer.getTextValue(), value)) {
            answer.setTextValue(storedValue(value));
            
            // Increment pending operations counter
            pendingSaveOperations++;
            
            try {
                NavResponse newNavResponse = service.saveAnswer(answer);
                if (newNavResponse != null) {
                    navResponse = newNavResponse;
                    sessionDataService.setNavResponse(navResponse);
                    buildQuestions();
                }
            } catch (Exception e) {
                // The notification is all the respondent sees; without this line the failure
                // (a NullPointerException from a mis-shaped branching rule, say) left no trace
                // anywhere an operator could find it.
                Log.error("Saving answer " + answer.getDisplayKey() + " for respondent "
                        + answer.respondentId + " failed", e);
                Notification.show(getTranslation("sectionView.error.saveAnswer"), 3000, Notification.Position.MIDDLE);
            } finally {
                // Decrement pending operations counter
                pendingSaveOperations--;
            }
        }
    }

    /**
     * Waits for all pending save operations to complete before proceeding.
     * This method blocks until all save operations are finished.
     */
    private void waitForPendingSaveOperations() {
        if (pendingSaveOperations > 0) {
            Notification.show(getTranslation("sectionView.savingChanges"), 1000, Notification.Position.MIDDLE);
            
            // Simple polling approach - wait for saves to complete
            int maxWaitTime = 5000; // Maximum 5 seconds wait
            int waitInterval = 100; // Check every 100ms
            int totalWaited = 0;
            
            while (pendingSaveOperations > 0 && totalWaited < maxWaitTime) {
                try {
                    Thread.sleep(waitInterval);
                    totalWaited += waitInterval;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            
            if (pendingSaveOperations > 0) {
                Log.warn("Navigation proceeded with " + pendingSaveOperations + " pending save operations");
            }
        }
    }

    /**
     * Navigates to the next section of the survey and updates the UI.
     * <p>
     * This method initializes the navigation response for the next section using the respondent's ID
     * and the "next" property of the current navigation item. It updates the session service with the new
     * navigation response and navigates directly to the section view.
     */
    private void nextSection() {
        // Wait for any pending save operations to complete first
        waitForPendingSaveOperations();
        
        // Add null checks before accessing navigation data
        if (navResponse == null || navResponse.getCurrentNavItem() == null) {
            Notification.show(getTranslation("common.error.navigationUnavailable"), 3000, Notification.Position.MIDDLE);
            return;
        }

        if (respondent == null) {
            Notification.show(getTranslation("common.error.sessionExpired"), 3000, Notification.Position.MIDDLE);
            UI.getCurrent().navigate(sessionDataService.getHomePath());
            return;
        }

        String nextKey = navResponse.getCurrentNavItem().getNext();
        if (nextKey == null) {
            Notification.show(getTranslation("sectionView.error.noNext"), 3000, Notification.Position.MIDDLE);
            return;
        }

        try {
            Log.debug("Attempting to navigate to next section with key: " + nextKey + " for respondent: " + respondent.id);
            NavResponse newNavResponse = service.init(respondent.id, nextKey);
            if (newNavResponse != null) {
                Log.info("Successfully loaded next section data");
                navResponse = newNavResponse;
                sessionDataService.setNavResponse(newNavResponse);
                // Rebuild the questions in place instead of navigating
                buildQuestions();
            } else {
                Log.warn("Navigation service returned null response for key: " + nextKey);
                Notification.show(getTranslation("sectionView.error.loadNext"), 3000, Notification.Position.MIDDLE);
                if (btnNext != null) {
                    btnNext.setEnabled(true);
                }
            }
        } catch (Exception e) {
            Log.error("Exception during navigation to next section: " + e.getMessage(), e);
            Notification.show(getTranslation("sectionView.error.navigateNext"), 3000, Notification.Position.MIDDLE);
            // Re-enable the button if navigation fails
            if (btnNext != null) {
                btnNext.setEnabled(true);
            }
        }
    }

    /**
     * Navigates to the previous section of the survey and refreshes the UI.
     * <p>
     * This method initializes the navigation response for the previous section using the respondent's ID
     * and the "previous" property of the current navigation item. It updates the session service with the new
     * navigation response and navigates directly to the section view.
     */
    private void previousSection() {
        // Wait for any pending save operations to complete first
        waitForPendingSaveOperations();
        
        // Add null checks before accessing navigation data
        if (navResponse == null || navResponse.getCurrentNavItem() == null) {
            Notification.show(getTranslation("common.error.navigationUnavailable"), 3000, Notification.Position.MIDDLE);
            return;
        }

        if (respondent == null) {
            Notification.show(getTranslation("common.error.sessionExpired"), 3000, Notification.Position.MIDDLE);
            UI.getCurrent().navigate(sessionDataService.getHomePath());
            return;
        }

        String previousKey = navResponse.getCurrentNavItem().getPrevious();
        if (previousKey == null) {
            Notification.show(getTranslation("sectionView.error.noPrevious"), 3000, Notification.Position.MIDDLE);
            return;
        }

        try {
            Log.debug("Attempting to navigate to previous section with key: " + previousKey + " for respondent: " + respondent.id);
            NavResponse newNavResponse = service.init(respondent.id, previousKey);
            if (newNavResponse != null) {
                Log.info("Successfully loaded previous section data");
                navResponse = newNavResponse;
                sessionDataService.setNavResponse(newNavResponse);
                // Rebuild the questions in place instead of navigating
                buildQuestions();
            } else {
                Log.warn("Navigation service returned null response for key: " + previousKey);
                Notification.show(getTranslation("sectionView.error.loadPrevious"), 3000, Notification.Position.MIDDLE);
                if (btnPrevious != null) {
                    btnPrevious.setEnabled(true);
                }
            }
        } catch (Exception e) {
            Log.error("Exception during navigation to previous section: " + e.getMessage(), e);
            Notification.show(getTranslation("sectionView.error.navigatePrevious"), 3000, Notification.Position.MIDDLE);
            // Re-enable the button if navigation fails
            if (btnPrevious != null) {
                btnPrevious.setEnabled(true);
            }
        }
    }

    /**
     * Navigates to the review section of the survey.
     * <p>
     * This method directs the user to the review section by updating the UI navigation state.
     */
    private void review() {
        // Wait for any pending save operations to complete first
        waitForPendingSaveOperations();
        ui.navigate("review");
    }

    /**
     * Computes the difference between two LinkedHashMaps.
     * <p>
     * This method returns a new map containing all key-value pairs from the first map
     * that are not present in the second map.
     *
     * @param map1 the first LinkedHashMap to subtract from
     * @param map2 the second LinkedHashMap to subtract
     * @return a LinkedHashMap containing the difference between the two maps
     */
    private LinkedHashMap<String, Component> map1MinusMap2(LinkedHashMap<String, Component> map1, LinkedHashMap<String, Component> map2) {
        // Check keys in map1 that are not in map2
        LinkedHashMap<String, Component> result = new LinkedHashMap<>();
        for (String key : map1.keySet()) {
            if (!map2.containsKey(key)) {
                result.put(key, map1.get(key));
            }
        }
        return result;
    }
}
