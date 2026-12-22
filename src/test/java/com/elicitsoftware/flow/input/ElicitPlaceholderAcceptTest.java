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
import com.elicitsoftware.model.Answer;
import com.elicitsoftware.model.Question;
import org.junit.jupiter.api.Test;

import static com.elicitsoftware.flow.input.ElicitAnswerFixtures.question;
import static com.elicitsoftware.flow.input.InputFieldSupport.answer;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * UC-002 BR-019: the respondent can take a placeholder as the answer only in a field the answer
 * is typed into, and only where the question has a placeholder.
 */
class ElicitPlaceholderAcceptTest {

    private static final String ACCEPT = ElicitComponent.PLACEHOLDER_ACCEPT_ATTRIBUTE;

    private static Answer withPlaceholder(String placeholder) {
        Question question = question(false, null, null, null, null, placeholder, null);
        return answer(question, null);
    }

    @Test
    void given_typedFieldWithPlaceholder_when_built_then_placeholderCanBeAccepted() {
        ContentTexts texts = ContentTexts.base();

        ElicitTextField text = new ElicitTextField(withPlaceholder("Ann Arbor"), texts);
        assertEquals("Ann Arbor", text.component.getPlaceholder());
        assertTrue(text.component.getElement().hasAttribute(ACCEPT));
        assertTrue(new ElicitTextArea(withPlaceholder("Ann Arbor"), texts).component.getElement().hasAttribute(ACCEPT));
        assertTrue(new ElicitEmailField(withPlaceholder("a@example.org"), texts).component.getElement().hasAttribute(ACCEPT));
        assertTrue(new ElicitIntegerField(withPlaceholder("42"), texts).component.getElement().hasAttribute(ACCEPT));
        assertTrue(new ElicitDoubleField(withPlaceholder("4.2"), texts).component.getElement().hasAttribute(ACCEPT));
    }

    @Test
    void given_noPlaceholder_when_built_then_nothingToAccept() {
        ElicitTextField text = new ElicitTextField(withPlaceholder(null), ContentTexts.base());

        assertFalse(text.component.getElement().hasAttribute(ACCEPT));
    }

    @Test
    void given_passwordOrPicker_when_built_then_placeholderStaysAPrompt() {
        ContentTexts texts = ContentTexts.base();

        ElicitPasswordField password = new ElicitPasswordField(withPlaceholder("secret"), texts);
        assertEquals("secret", password.component.getPlaceholder());
        assertFalse(password.component.getElement().hasAttribute(ACCEPT));
        assertFalse(new ElicitDatePicker(withPlaceholder("Pick a day"), texts).component.getElement().hasAttribute(ACCEPT));
    }
}
