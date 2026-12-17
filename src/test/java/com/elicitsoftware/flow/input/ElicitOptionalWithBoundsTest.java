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
import com.vaadin.flow.component.HasValue;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.elicitsoftware.flow.input.ElicitAnswerFixtures.question;
import static com.elicitsoftware.flow.input.InputFieldSupport.answer;
import static com.elicitsoftware.flow.input.InputFieldSupport.errors;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * UC-002 BR-004: only the required rule refuses an unanswered question. An optional question with
 * a min and a max may be left empty, or answered and then cleared; a value that is entered is
 * still held to its bounds (#263).
 */
class ElicitOptionalWithBoundsTest {

    private static <V> void check(ElicitComponent<?> wrapper, HasValue<?, V> field, V outside, V inside, String message) {
        assertEquals(List.of(), errors(wrapper.getBinder()), "never answered");
        field.setValue(outside);
        assertEquals(List.of(message), errors(wrapper.getBinder()), "outside the bounds");
        field.setValue(inside);
        assertEquals(List.of(), errors(wrapper.getBinder()), "within the bounds");
        field.clear();
        assertEquals(List.of(), errors(wrapper.getBinder()), "answered, then cleared");
    }

    /** The Family History Survey's age questions: 0 to 115, "If you do not know leave blank." */
    @Test
    void given_anOptionalWholeNumberWithARange_when_empty_then_itPasses() {
        ElicitIntegerField w = new ElicitIntegerField(answer(question(false, 0, 115, null, null), null), ContentTexts.base());
        check(w, w.component, 116, 0, InputFieldSupport.rangeFallback(0, 115));
    }

    @Test
    void given_anOptionalNumberWithARange_when_empty_then_itPasses() {
        ElicitDoubleField w = new ElicitDoubleField(answer(question(false, 1, 9, null, null), null), ContentTexts.base());
        check(w, w.component, 9.5, 1.5, InputFieldSupport.rangeFallback(1, 9));
    }

    @Test
    void given_anOptionalTextWithALength_when_empty_then_itPasses() {
        ElicitTextField w = new ElicitTextField(answer(question(false, 2, 4, "", null), null), ContentTexts.base());
        check(w, w.component, "a", "abc", InputFieldSupport.lengthFallback(2, 4));
    }

    @Test
    void given_anOptionalTextAreaWithALength_when_empty_then_itPasses() {
        ElicitTextArea w = new ElicitTextArea(answer(question(false, 2, 4, null, null), null), ContentTexts.base());
        check(w, w.component, "a", "abc", InputFieldSupport.lengthFallback(2, 4));
    }

    @Test
    void given_anOptionalPasswordWithALength_when_empty_then_itPasses() {
        ElicitPasswordField w = new ElicitPasswordField(answer(question(false, 2, 4, null, null), null), ContentTexts.base());
        check(w, w.component, "a", "abc", InputFieldSupport.lengthFallback(2, 4));
    }
}
