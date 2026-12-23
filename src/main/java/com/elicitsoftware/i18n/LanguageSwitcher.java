package com.elicitsoftware.i18n;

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

import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.icon.VaadinIcon;
import com.vaadin.flow.component.select.Select;
import com.vaadin.flow.component.select.SelectVariant;
import com.vaadin.flow.i18n.LocaleChangeEvent;
import com.vaadin.flow.i18n.LocaleChangeObserver;

import java.util.List;
import java.util.Locale;

/**
 * Language selector shown on every page (UC-009 step 4). Lists the locales this site offers,
 * labeled in their own language; choosing one remembers it for the session and reloads
 * the page (dropping any {@code ?lang=} link parameter) so every view is rebuilt in the new language.
 * <p>
 * The header carries one on every page. The login page carries a second, built by
 * {@link #forSignIn}, directly above the access code field (UC-001 A8).
 */
public class LanguageSwitcher extends Select<Locale> implements LocaleChangeObserver {

    public static final String ID = "language-switcher";

    /** The id of the selector above the access code field on the login page (UC-001 A8). */
    public static final String SIGN_IN_ID = "login-language-switcher";

    private final transient LocaleSelection selection;

    /** Run after a respondent's choice is applied and before the page reloads; never null. */
    private final transient Runnable beforeReload;

    /**
     * Builds the selector over the locales the provider offers, without the pseudo-locale. It
     * is hidden when only one locale is offered, and preselects the offered locale that matches
     * the current UI's locale.
     *
     * @param selection remembers the chosen locale for the session
     * @param provider  supplies the offered locales
     */
    public LanguageSwitcher(LocaleSelection selection, ElicitI18NProvider provider) {
        this(selection, provider, ID, () -> { });
    }

    /**
     * The selector of the login page (UC-001 A8, BR-027): the same languages and the same choice
     * as the header's, sized like the access code field it sits above and marked with a globe,
     * which needs no language to be read.
     *
     * @param selection    remembers the chosen locale for the session
     * @param provider     supplies the offered locales
     * @param beforeReload run after a respondent's choice is applied and before the page reloads,
     *                     so the page can keep what was typed
     * @return the selector; {@link #hasChoice()} tells whether it is worth showing
     */
    public static LanguageSwitcher forSignIn(LocaleSelection selection, ElicitI18NProvider provider,
                                             Runnable beforeReload) {
        LanguageSwitcher switcher = new LanguageSwitcher(selection, provider, SIGN_IN_ID, beforeReload);
        switcher.addThemeVariants(SelectVariant.LUMO_SMALL);
        switcher.setPrefixComponent(VaadinIcon.GLOBE.create());
        return switcher;
    }

    private LanguageSwitcher(LocaleSelection selection, ElicitI18NProvider provider, String id,
                             Runnable beforeReload) {
        this.selection = selection;
        this.beforeReload = beforeReload;
        setId(id);
        addClassName("language-switcher");
        List<Locale> locales = provider.getProvidedLocales().stream()
                .filter(l -> !ElicitI18NProvider.PSEUDO_LOCALE.getLanguage().equals(l.getLanguage()))
                .toList();
        setItems(locales);
        // A site offering English alone has no choice to offer, so the selector stays out of the header.
        setVisible(locales.size() > 1);
        setItemLabelGenerator(LanguageSwitcher::displayName);
        UI ui = UI.getCurrent();
        if (ui != null) {
            setValue(current(locales, ui.getLocale()));
        }
        setAriaLabel(getTranslation("common.language"));
        addValueChangeListener(event -> {
            if (event.isFromClient() && event.getValue() != null) {
                UI current = UI.getCurrent();
                selection.apply(current, event.getValue());
                this.beforeReload.run();
                // Reload without any ?lang= parameter, otherwise the link's language would win again
                current.getPage().executeJs(
                        "const u = new URL(location.href); u.searchParams.delete('lang'); location.replace(u.toString());");
            }
        });
    }

    /**
     * Whether there is anything to choose: a site offering English alone has no selector.
     *
     * @return true when more than one language is offered
     */
    public boolean hasChoice() {
        return isVisible();
    }

    @Override
    public void localeChange(LocaleChangeEvent event) {
        setAriaLabel(getTranslation("common.language"));
        Locale match = current(getListDataView().getItems().toList(), event.getLocale());
        if (match != null && !match.equals(getValue())) {
            setValue(match);
        }
    }

    static Locale current(List<Locale> locales, Locale wanted) {
        if (wanted == null) {
            return null;
        }
        if (locales.contains(wanted)) {
            return wanted;
        }
        return locales.stream().filter(l -> l.getLanguage().equals(wanted.getLanguage())).findFirst().orElse(null);
    }

    static String displayName(Locale locale) {
        String name = locale.getDisplayName(locale);
        if (name == null || name.isEmpty()) {
            return locale.toLanguageTag();
        }
        return name.substring(0, 1).toUpperCase(locale) + name.substring(1);
    }
}
