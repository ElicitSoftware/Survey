package com.elicitsoftware.flow.input;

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

import com.elicitsoftware.i18n.ContentTexts;
import com.elicitsoftware.i18n.Translations;
import com.elicitsoftware.model.Answer;
import com.elicitsoftware.model.Question;
import com.vaadin.flow.component.*;
import com.vaadin.flow.component.shared.HasAllowedCharPattern;
import com.vaadin.flow.component.shared.HasTooltip;
import com.vaadin.flow.component.textfield.PasswordField;
import com.vaadin.flow.component.textfield.TextFieldBase;
import com.vaadin.flow.data.binder.Binder;
import java.time.LocalDate;

/**
 * The ElicitComponent class serves as an abstract base class for creating custom UI components
 * that encapsulate a specific Vaadin Component type. This class provides a framework for setting
 * up and configuring UI components based on data from the Answer and Question objects.
 * <p>
 * The class includes capabilities for:
 * - Setting UI component properties like placeholders, tooltips, validation error message, and helper texts.
 * - Configuring required fields and minimum/maximum constraints when applicable.
 * - Adding visual variants and customization options to the UI component.
 * - Validating user input based on the rules defined by the Answer and Question objects.
 * <p>
 * This class must be extended to implement specialized behavior for specific component types.
 * Implementing classes are required to provide concrete implementations for the following methods:
 * - setValue(Answer answer): Defines how the value retrieved from Answer is applied to the component.
 * - setRequired(Boolean required): Enforces the required constraint on the component.
 * - addVariants(Question question): Adds styling variants to the component.
 * - validate(): Performs validation logic to ensure the component adheres to defined constraints.
 *
 * @param <T> the type of Vaadin Component used by this abstract component class
 */
@Tag("ElicitComponent")
public abstract class ElicitComponent<T extends Component> {

        /**
         * The Vaadin component instance wrapped by this class.
         */
        public T component;
        Answer answer;

        /**
         * The content language of this page draw. Everything a widget reads from the live
         * {@code Question} goes through it; the answer's own label is already stored per language
         * ({@link Answer#label()}).
         */
        ContentTexts texts;

        Binder<Answer> binder = null;


        /**
         * Constructs an instance of the ElicitComponent class.
         *
         * @param component The UI component of type {@code T} associated with this ElicitComponent.
         * @param answer    The {@link Answer} object containing data and metadata for the component.
         *
         *                  <p>This constructor initializes the component with the provided {@code Answer} object,
         *                  sets up data bindings, and applies various configurations such as ID, CSS class name,
         *                  tooltip, validation error message, and placeholder text based on the properties of the
         *                  associated {@code Answer} and its {@code Question}.</p>
         *
         *                  <p>Key operations performed in this constructor:</p>
         *                  <ul>
         *                    <li>Assigns the {@code Answer} object to the component and initializes a {@code Binder} for it.</li>
         *                    <li>Sets the component's ID and CSS class name.</li>
         *                    <li>Configures data bindings using {@code setBindings}.</li>
         *                    <li>Adds variants to the component if the associated question has variants.</li>
         *                    <li>Sets a tooltip if the question has a tooltip defined.</li>
         *                    <li>Sets a validation error message if the question has validation text defined.</li>
         *                    <li>Sets a placeholder text if the question has a placeholder defined.</li>
         *                  </ul>
         * @see Binder
         * @see Answer
         * @see com.elicitsoftware.model.Question
         */
        public ElicitComponent(T component, Answer answer) {
            this(component, answer, ContentTexts.base());
        }

        /**
         * Constructs the component in the given content language: binds it to the answer, gives it
         * the answer's display key as its id, and applies the question's variants, tooltip,
         * validation message and placeholder in that language.
         *
         * @param component the UI component to wrap
         * @param answer    the answer the component edits
         * @param texts     the content language of this page draw; null means the survey's base text
         */
        public ElicitComponent(T component, Answer answer, ContentTexts texts) {
            this.texts = texts == null ? ContentTexts.base() : texts;
            super();
            this.answer = answer;
            this.binder = new Binder<Answer>();
            this.component = component;
            this.component.setId(answer.getDisplayKey());
            this.component.setClassName("elicit-input-field");
            // Labels, placeholders and options are authored survey content, not chrome (UC-009 BR-005)
            this.component.getElement().setAttribute("data-i18n-content", "");

            setBindings(answer);

            if (answer.question.variant != null) {
                addVariants(answer.question);
            }

            String toolTip = this.texts.toolTip(answer.question);
            if (toolTip != null && !toolTip.isEmpty()) {
                setToolTip(toolTip);
            }

            String validationText = this.texts.validationText(answer.question);
            if (validationText != null && !validationText.isEmpty()) {
                setValidationErrorMessage(validationText);
            }

            String placeholder = this.texts.placeholder(answer.question);
            if (placeholder != null && !placeholder.isEmpty()) {
                setPlaceholderText(placeholder);
            }
        }

        /**
         * Retrieves the Binder instance associated with the Answer class.
         * The Binder is used to bind data between the Answer model and the UI components.
         *
         * @return the Binder instance for Answer
         */
        public Binder<Answer> getBinder() {
            return binder;
        }
        /**
         * Returns the message to show when a question's answer fails validation.
         * <p>
         * {@code questions.validation_text} is nullable, and most authored surveys leave it
         * unset -- but Vaadin's {@code ValidationResult.create} rejects a null message with a
         * NullPointerException, thrown from inside the binder rather than surfaced to the user.
         * Passing the raw column straight to {@code asRequired}/{@code withValidator} therefore
         * makes a required question with no validation text impossible to get past: the
         * exception aborts the write, no error is rendered, and the Next button just does
         * nothing. Falling back to a generic message keeps that data valid.
         *
         * @param answer   the answer whose question supplies the authored message, if any
         * @param fallback the message to use when the question has no validation text
         * @return the authored validation text, or {@code fallback} when it is null or blank
         */
        String validationMessage(Answer answer, String fallback) {
            String authored = texts.validationText(answer.question);
            return (authored == null || authored.isBlank()) ? fallback : authored;
        }

        /**
         * Returns the message to show when a required question has been left unanswered.
         *
         * @param answer the answer whose question supplies the authored message, if any
         * @return the authored validation text, or a generic required-field message
         * @see #validationMessage(Answer, String)
         */
        String requiredMessage(Answer answer) {
            return validationMessage(answer, Translations.get("validation.required"));
        }

        /**
         * Returns the message for a min/max length validator.
         *
         * @param answer the answer whose question supplies the authored message and bounds
         * @return the authored validation text, or a generic length message
         * @see #validationMessage(Answer, String)
         */
        String lengthMessage(Answer answer) {
            return validationMessage(answer, Translations.get("validation.length",
                    answer.question.minValue, answer.question.maxValue));
        }

        /**
         * Returns the message for a min/max value validator.
         *
         * @param answer the answer whose question supplies the authored message and bounds
         * @return the authored validation text, or a generic range message
         * @see #validationMessage(Answer, String)
         */
        String rangeMessage(Answer answer) {
            return validationMessage(answer, Translations.get("validation.range",
                    answer.question.minValue, answer.question.maxValue));
        }

        /**
         * Returns the message for a date earlier than a date or date-time question's minimum
         * (UC-002 BR-016).
         *
         * @param answer the answer whose question supplies the authored message
         * @param min    the earliest allowed date
         * @return the authored validation text, or a message naming the date in the respondent's language
         */
        String dateMinMessage(Answer answer, LocalDate min) {
            return validationMessage(answer, Translations.get("validation.dateMin", PickerTexts.formatDate(min)));
        }

        /**
         * Returns the message for a date later than a date or date-time question's maximum
         * (UC-002 BR-016).
         *
         * @param answer the answer whose question supplies the authored message
         * @param max    the latest allowed date
         * @return the authored validation text, or a message naming the date in the respondent's language
         */
        String dateMaxMessage(Answer answer, LocalDate max) {
            return validationMessage(answer, Translations.get("validation.dateMax", PickerTexts.formatDate(max)));
        }

        /**
         * Sets the value of this component using the provided answer.
         *
         * @param answer the answer object containing the value to be set
         */
        abstract void setValue(Answer answer);

        /**
         * Abstract method to set the bindings for the given answer.
         * Implementing classes should define how the bindings are established
         * based on the provided {@link Answer} object.
         *
         * @param answer the {@link Answer} object containing the data to bind
         */
        abstract void setBindings(Answer answer);

        /**
         * Adds variants to the specified question. This method is abstract and must be
         * implemented by subclasses to define how variants are added to a question.
         *
         * @param question the question to which variants will be added
         */
        abstract void addVariants(Question question);

        /**
         * Sets the help text for the component if it implements the {@link HasHelper} interface.
         *
         * @param helpText the help text to be set for the component
         */
        private void setHelpText(String helpText) {
            if (component instanceof HasHelper) {
                ((HasHelper) component).setHelperText(helpText);
            }
        }

        /**
         * Sets the input mask for the component if it implements the
         * {@link HasAllowedCharPattern} interface. The input mask defines
         * a pattern of allowed characters for the component.
         *
         * @param inputMask the pattern of allowed characters to be set
         *                  for the component
         */
        private void setInputMask(String inputMask) {
            if (component instanceof HasAllowedCharPattern) {
                ((HasAllowedCharPattern) component).setAllowedCharPattern(inputMask);
            }
        }

        /**
         * Sets the placeholder text for the component if it implements the {@link HasPlaceholder} interface.
         *
         * @param placeholder the placeholder text to set
         */
        private void setPlaceholderText(String placeholder) {
            if (component instanceof HasPlaceholder) {
                ((HasPlaceholder) component).setPlaceholder(placeholder);
                if (acceptsPlaceholder(component)) {
                    component.getElement().setAttribute(PLACEHOLDER_ACCEPT_ATTRIBUTE, "");
                    component.getElement().executeJs(PLACEHOLDER_ACCEPT_SCRIPT);
                }
            }
        }

        /**
         * Whether the respondent can take the placeholder as the answer (UC-002 BR-019): only a
         * field the answer is typed into. A picker's or a list's placeholder is a prompt, never a
         * value, and a password is not suggested.
         *
         * @param component the input component
         * @return true for a typed text, email or number field
         */
        static boolean acceptsPlaceholder(Component component) {
            return component instanceof TextFieldBase<?, ?> && !(component instanceof PasswordField);
        }

        /** Marks a field whose placeholder the respondent can accept (UC-002 BR-019). */
        static final String PLACEHOLDER_ACCEPT_ATTRIBUTE = "data-placeholder-accept";

        /**
         * UC-002 BR-019: in an empty field, the arrow key that points in the reading direction
         * (Right; Left in a right-to-left field) writes the placeholder in as the value, as if it
         * had been typed. Tab is deliberately not the key: it is how a keyboard moves between
         * fields, and it would fill every field passed through. In an empty field the caret has
         * nowhere to go, so the arrow has no other meaning there. A placeholder the field's mask
         * does not allow, or that the field refuses (text in a number field), is not accepted.
         * The change event is what Flow synchronises the value on.
         */
        static final String PLACEHOLDER_ACCEPT_SCRIPT = """
                const field = this;
                if (field.__elicitPlaceholderAccept) { return; }
                field.__elicitPlaceholderAccept = true;
                field.addEventListener('keydown', (event) => {
                    if (event.shiftKey || event.altKey || event.ctrlKey || event.metaKey || event.isComposing) { return; }
                    const input = field.inputElement || field;
                    const forward = getComputedStyle(input).direction === 'rtl' ? 'ArrowLeft' : 'ArrowRight';
                    if (event.key !== forward) { return; }
                    const placeholder = field.placeholder;
                    if (!placeholder || field.readonly || field.disabled || (input.value || '') !== '') { return; }
                    if (field.allowedCharPattern) {
                        const allowed = new RegExp('^' + field.allowedCharPattern + '$', 'u');
                        if (![...placeholder].every((character) => allowed.test(character))) { return; }
                    }
                    field.value = placeholder;
                    if (field.value !== placeholder) { field.value = ''; return; }
                    event.preventDefault();
                    field.dispatchEvent(new CustomEvent('change', {bubbles: true}));
                });
                """;

        /**
         * Sets the tooltip text for the component if it implements the {@code HasTooltip} interface.
         *
         * @param toolTip the text to be displayed as a tooltip
         */
        private void setToolTip(String toolTip) {
            if (component instanceof HasTooltip) {
                ((HasTooltip) component).setTooltipText(toolTip);
            }
        }

        /**
         * Sets a validation error message for the component if it implements the {@link HasValidation} interface.
         *
         * @param errorMessage the error message to be set for the component
         */
        private void setValidationErrorMessage(String errorMessage) {
            if (component instanceof HasValidation) {
                ((HasValidation) component).setErrorMessage(errorMessage);
            }
        }
    }
