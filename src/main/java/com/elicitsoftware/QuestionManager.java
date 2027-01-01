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

import com.elicitsoftware.flow.GlobalStrings;
import com.elicitsoftware.i18n.ContentTranslator;
import com.elicitsoftware.model.*;
import com.elicitsoftware.response.NavResponse;
import com.elicitsoftware.response.NavigationItem;
import com.elicitsoftware.util.DatabaseRetryUtil;
import jakarta.enterprise.context.ApplicationScoped;
import io.micrometer.core.annotation.Timed;
import io.quarkus.logging.Log;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.NoResultException;
import jakarta.persistence.Query;
import jakarta.transaction.Transactional;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The {@code QuestionManager} class is responsible for managing the lifecycle of survey questions,
 * their associated answers, dependencies, and navigation logic for respondents within a survey system.
 * It provides methods to initialize survey answers, navigate through survey sections, manage
 * upstream and downstream dependencies, and handle answer persistence or deletion.
 * <p>
 * The class primarily interacts with answers, survey sections, steps, and questions, maintaining
 * the relationships and hierarchical structure among them. It ensures the correct flow for both
 * repeated and dependent answers, along with creating navigation items for respondents.
 */
@ApplicationScoped
public class QuestionManager {
    @Inject
    EntityManager entityManager;

    @Inject
    ContentTranslator translator;

    /**
     * What one call into this class has already read (#249). A build walks the same few structure rows --
     * placements, questions, rules, display orders -- once for every answer it creates, and
     * every one of those reads is a statement and a flush of the whole persistence context.
     * <p>
     * The scope lives for one outermost call ({@link #init}, {@link #navigate},
     * {@link #buildDownstreamQuestions}, {@link #deleteDownstreamAnswers}, {@link #relocalize})
     * on the calling thread and is discarded when it returns, so nothing read here outlives the
     * transaction it was read in. Three things are kept:
     * <ul>
     *   <li>structure as of the respondent's anchor, which no survey run writes;</li>
     *   <li>answers by display key, which only {@link #saveAnswer} creates (and records here);</li>
     *   <li>the dependents of a downstream answer, which only {@link #saveDependent} creates
     *       (and drops from here when it does).</li>
     * </ul>
     * Rows are soft-deleted during a run, never removed, and the entities kept are the managed
     * ones, so a kept row always shows its current state.
     */
    private static final class Scope {
        private static final ThreadLocal<Scope> CURRENT = new ThreadLocal<>();
        private static final Object NONE = new Object();

        private int depth;
        private final Map<Integer, OffsetDateTime> anchors = new HashMap<>();
        private final Map<List<Object>, Object> structure = new HashMap<>();
        /** A key maps to null when the respondent has no answer there (yet). */
        private final Map<List<Object>, Answer> answers = new HashMap<>();
        private final Map<List<Object>, List<Dependent>> dependents = new HashMap<>();

        static Scope enter() {
            Scope scope = CURRENT.get();
            if (scope == null) {
                scope = new Scope();
                CURRENT.set(scope);
            }
            scope.depth++;
            return scope;
        }

        void exit() {
            if (--depth == 0) {
                CURRENT.remove();
            }
        }

        static Scope current() {
            return CURRENT.get();
        }
    }

    /**
     * A structure lookup, read once per scope. Outside a scope it is simply read.
     *
     * @param loader the query
     * @param key    what identifies the lookup: its kind, its arguments and the anchor
     * @return what the loader returned the first time, null included
     */
    @SuppressWarnings("unchecked")
    private static <T> T once(Supplier<T> loader, Object... key) {
        Scope scope = Scope.current();
        if (scope == null) {
            return loader.get();
        }
        List<Object> k = Arrays.asList(key);
        Object value = scope.structure.get(k);
        if (value == null) {
            T loaded = loader.get();
            scope.structure.put(k, loaded == null ? Scope.NONE : loaded);
            return loaded;
        }
        return value == Scope.NONE ? null : (T) value;
    }

    private Question questionAsOf(Integer questionId, OffsetDateTime asOf) {
        return once(() -> Question.findAsOf(questionId, asOf), "Question", questionId, asOf);
    }

    private SectionsQuestion sectionsQuestionAsOf(Integer sectionsQuestionId, OffsetDateTime asOf) {
        return once(() -> SectionsQuestion.findAsOf(sectionsQuestionId, asOf), "SectionsQuestion", sectionsQuestionId, asOf);
    }

    private StepsSections stepsSectionsAsOf(Integer stepsSectionsId, OffsetDateTime asOf) {
        return once(() -> StepsSections.findAsOf(stepsSectionsId, asOf), "StepsSections", stepsSectionsId, asOf);
    }

    private Section sectionAsOf(Integer sectionId, OffsetDateTime asOf) {
        return once(() -> Section.findAsOf(sectionId, asOf), "Section", sectionId, asOf);
    }

    private Step stepAsOf(Integer stepId, OffsetDateTime asOf) {
        return once(() -> Step.findAsOf(stepId, asOf), "Step", stepId, asOf);
    }

    /**
     * The respondent's answer at a display key, deleted or not, read once per scope. A miss is
     * kept too: only {@link #saveAnswer} creates an answer, and it records the new one here.
     */
    private Answer answerByKey(int respondentId, String displayKey) {
        Scope scope = Scope.current();
        if (scope == null) {
            return Answer.findByDisplayKeyAll(respondentId, displayKey);
        }
        List<Object> k = List.of(respondentId, displayKey);
        if (scope.answers.containsKey(k)) {
            return scope.answers.get(k);
        }
        Answer answer = Answer.findByDisplayKeyAll(respondentId, displayKey);
        scope.answers.put(k, answer);
        return answer;
    }

    /**
     * The stored dependent with the same respondent, upstream, downstream and rule, which the
     * table holds at most one of. Inside a scope it is picked from the downstream answer's
     * dependents, which the scope has usually read already.
     */
    private Dependent existingDependent(Dependent dependent) {
        if (Scope.current() == null) {
            return Dependent.findUnique(dependent.respondentId, dependent.upstream.id, dependent.downstream.id,
                    dependent.relationship.id);
        }
        for (Dependent stored : dependentsOf(dependent.respondentId, dependent.downstream.id)) {
            if (stored.upstream.id.equals(dependent.upstream.id)
                    && stored.relationship.id.equals(dependent.relationship.id)) {
                return stored;
            }
        }
        return null;
    }

    /** The dependents whose downstream is the given answer, in id order, read once per scope. */
    private List<Dependent> dependentsOf(int respondentId, int downstreamId) {
        Scope scope = Scope.current();
        if (scope == null) {
            return Dependent.findByDownstream(respondentId, downstreamId);
        }
        return scope.dependents.computeIfAbsent(List.of(respondentId, downstreamId),
                k -> Dependent.findByDownstream(respondentId, downstreamId));
    }

    /** Group 1 is the phrase, group 2 the default text (null when the placeholder has none). */
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([^{}|]+)(?:\\|([^{}]*))?}");

    /** A token where it is used, inside a phrase: {@code <NAME>}. Mirrors Author's Tokens. */
    private static final Pattern TOKEN_REF = Pattern.compile("<([A-Za-z0-9_]+)>");

    /** Counters this class fills itself, from the answer's key, not from a rule. */
    private static final java.util.Set<String> BUILT_IN_PLACEHOLDERS = java.util.Set.of("Q#", "S#");

    /**
     * How many times an authored value is re-read for placeholders of its own. A rule's value is
     * often a placeholder ("{@code {<G1>'s|your} mother}"), and the token it carries may be filled by
     * a value that is a placeholder in turn, so resolving stops at a fixed point or at this bound,
     * whichever comes first. Matches Author's preview (PreviewFields.MAX_NESTING) so the designer and
     * the runtime agree.
     */
    private static final int MAX_NESTING = 5;

    /** One log line per distinct undelimited phrase, not one per page draw. */
    private static final java.util.Set<String> WARNED_UNDELIMITED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * A phrase with every {@code <TOKEN>} in it replaced, or null when a value is missing.
     *
     * <p>Null rather than a partly-filled phrase on purpose: a placeholder is all-or-nothing, so a
     * phrase whose token has no value falls back to the default the author wrote instead of
     * showing half a sentence.</p>
     *
     * <p>The substitution is anchored on the brackets. It used to be {@code string.contains(key)}
     * over a whole segment of the text, which could not tell the token {@code NAME} from the word
     * "name" in ordinary prose and would rewrite the prose instead of the placeholder.</p>
     */
    private static String fillPhrase(String phrase, TreeMap<String, String> values, java.util.Set<String> authored,
                                     boolean html) {
        Matcher ref = TOKEN_REF.matcher(phrase);
        StringBuilder filled = new StringBuilder();
        boolean any = false;
        while (ref.find()) {
            any = true;
            String value = valueOf(ref.group(1), values);
            if (value == null) {
                return null;
            }
            // The respondent's own words are attacker-controllable, so in a text rendered as HTML
            // they are escaped. Everywhere else the label is set as plain text, which an entity
            // would only corrupt (O'Brien shown as O&#39;Brien, #149), so they go in as typed. A
            // value the author wrote is never escaped: it has already had its own placeholders
            // resolved, and escaping it here would double-escape the respondent text spliced into
            // it -- and would destroy the <TOKEN> brackets it carries before they could be read.
            boolean fromAuthor = authored.stream().anyMatch(t -> t.equalsIgnoreCase(ref.group(1)));
            ref.appendReplacement(filled, Matcher.quoteReplacement(fromAuthor || !html ? value : escapeHtml(value)));
        }
        ref.appendTail(filled);
        return any ? filled.toString() : null;
    }

    /** A token's value, matched by name without regard to case. */
    private static String valueOf(String token, TreeMap<String, String> values) {
        String exact = values.get(token);
        if (exact != null) {
            return exact;
        }
        for (java.util.Map.Entry<String, String> e : values.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(token)) {
                return e.getValue();
            }
        }
        return null;
    }

    /**
     * The values with every authored one's own placeholders resolved, so a rule's value reaches a
     * sentence as prose and not as braces.
     *
     * <p>The Family History Survey fills {@code S1} with {@code {<G1>'s|your} mother} and {@code G1}
     * with the patient's name, so the question "Please indicate if {@code {<S1>|you}} is still
     * living" needs two rounds: one to put the mother phrase in the slot, one to put the name in
     * <em>its</em> slot. Only authored values are re-read. A respondent's own answer is spliced in
     * once and never rescanned, so free text that happens to contain braces is never taken for a
     * placeholder.</p>
     */
    private static TreeMap<String, String> resolveAuthoredValues(TreeMap<String, String> values, java.util.Set<String> authored,
                                                                 boolean html) {
        if (authored.isEmpty()) {
            return values;
        }
        TreeMap<String, String> ready = new TreeMap<>(values);
        for (int pass = 0; pass < MAX_NESTING; pass++) {
            boolean changed = false;
            for (String token : authored) {
                String value = ready.get(token);
                if (value == null || value.indexOf('{') < 0) {
                    continue;
                }
                String next = substituteOnce(value, ready, authored, html);
                if (!next.equals(value)) {
                    ready.put(token, next);
                    changed = true;
                }
            }
            if (!changed) {
                break;
            }
        }
        return ready;
    }

    /** One pass over a template: every placeholder filled, or left as its default. */
    private static String substituteOnce(String text, TreeMap<String, String> values, java.util.Set<String> authored,
                                         boolean html) {
        Matcher placeholder = PLACEHOLDER.matcher(text);
        StringBuilder out = new StringBuilder();
        while (placeholder.find()) {
            String phrase = placeholder.group(1);
            String defaultText = placeholder.group(2);
            String replacement;
            if (BUILT_IN_PLACEHOLDERS.contains(phrase.trim())) {
                // {Q#} and {S#} are runtime counters, filled later against the answer's own key.
                replacement = placeholder.group();
            } else {
                if (!TOKEN_REF.matcher(phrase).find()) {
                    warnUndelimited(phrase, values);
                }
                String filled = fillPhrase(phrase, values, authored, html);
                replacement = filled != null ? filled : (defaultText == null ? phrase : defaultText);
            }
            placeholder.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        placeholder.appendTail(out);
        return out.toString();
    }

    /**
     * A phrase that names a token as a bare word rather than as {@code <TOKEN>} fills nothing, and
     * the respondent silently reads the default instead of a personalized sentence. Say so once, so a
     * definition written before the brackets is visible in the log rather than only on the page.
     */
    private static void warnUndelimited(String phrase, TreeMap<String, String> values) {
        for (String token : values.keySet()) {
            if (token == null || token.isBlank()) {
                continue;
            }
            Pattern bare = Pattern.compile("(?i)(?<![A-Za-z0-9_])" + Pattern.quote(token) + "(?![A-Za-z0-9_])");
            if (!bare.matcher(phrase).find()) {
                continue;
            }
            if (WARNED_UNDELIMITED.add(phrase)) {
                Log.warn("Placeholder {" + phrase + "} names the token " + token + " without angle brackets,"
                        + " so no rule fills it and respondents read its default instead. Write <" + token + ">.");
            }
            return;
        }
    }

    /**
     * A text with its placeholders filled, for a label set as plain text, where every value is an
     * answer the respondent gave. A placeholder whose tokens have no value shows its default text,
     * and the English possessive tidying of {@link #replaceTokens(String, TreeMap, java.util.Set, boolean)}
     * is applied.
     *
     * @param text   the base or translated template; {@code null} gives {@code null}
     * @param values token to the value that fills it
     * @return the text with its placeholders filled
     */
    static String replaceTokens(String text, TreeMap<String, String> values) {
        return replaceTokens(text, values, java.util.Set.of());
    }

    /**
     * A text with its placeholders filled, for a label set as plain text.
     *
     * @param text     the base or translated template; {@code null} gives {@code null}
     * @param values   token to the value that fills it
     * @param authored the tokens whose value is prose the author wrote rather than an answer
     * @return the text with its placeholders filled
     */
    static String replaceTokens(String text, TreeMap<String, String> values, java.util.Set<String> authored) {
        return replaceTokens(text, values, authored, false);
    }

    /**
     * A text with its placeholders filled.
     *
     * <p>A placeholder is {@code {phrase|default}}, and the phrase holds prose and {@code <TOKEN>}
     * references. Everything but the references is the author's words, translated with the rest of
     * the text; the references are slots, filled from the values here (UC-002 BR-010, BR-011).</p>
     *
     * @param text     the base or translated template
     * @param values   token to the value that fills it
     * @param authored the tokens whose value is prose the author wrote, rather than an answer the
     *                 respondent gave: those values may be placeholders in their own right and are
     *                 resolved first, and they are spliced in without HTML-escaping
     * @param html     whether the text is rendered as HTML ({@code ElicitHtml}, {@code ElicitModal}):
     *                 then the respondent's values are HTML-escaped; otherwise they go in as typed,
     *                 since every other consumer sets the text as plain text (#149)
     * @return the text with its placeholders filled; {@code null} when {@code text} is {@code null}
     */
    static String replaceTokens(String text, TreeMap<String, String> values, java.util.Set<String> authored,
                                boolean html) {
        if (text == null) {
            return null;
        }
        text = substituteOnce(text, resolveAuthoredValues(values, authored, html), authored, html);

        // English possessive tidying, applied unconditionally to every rendered text.
        //
        // A placeholder may put the possessive inside the phrase ({<CS2>'s|Your} Cancers) or leave
        // it in the prose outside ({<S1>}'s age at death), and a token's value may be a name, a
        // noun phrase or a pronoun. The four replacements below patch the combinations that read
        // wrong in English. They are not a general rule and there is no locale check.
        //
        // Two of them are load-bearing, not cosmetic. The Family History Survey's question 40 is
        // "What was {<S1>}'s age at death?" -- the 's sits outside the placeholder -- and the four
        // grandparent rules (relationships 95, 99, 103 and 107) fill S1 with the bare pronoun "her"
        // or "his". Without the first two lines those questions read "What was her's age at death?".
        // Deleting them means re-authoring that question and those rules; see FHHS C-009.
        //
        // " Your's " is dead: no rule in any current survey supplies "Your" as a value. The last
        // line is a style choice only, "Dennis's" to "Dennis'"; both forms are correct English.
        //
        // These run on Answer.displayTextLocal as well as displayText (see buildDisplayText), so
        // they are applied to translated text too. That is harmless for the languages shipped today
        // rather than by design: "her's"/"his's"/"Your's" are English word forms, and "s's" needs a
        // literal ASCII s-apostrophe-s, which neither es-419 nor ar writes. A respondent's own words
        // are tidied too in a plain-text label, where they go in unescaped (#149): a name typed as
        // "Bess's Cafe" reads "Bess' Cafe". In an HTML text they are escaped first, ' to &#39;, so
        // they are not. A target language that does write s-apostrophe-s would be corrupted here
        // silently.
        //
        // Author's PreviewFields.substituteTokens holds an independent copy of these four
        // replacements so the designer preview matches the runtime. Change one, change both.
        text = text.replace(" her's ", " her ");
        text = text.replace(" his's ", " his ");
        text = text.replace(" Your's ", " Your ");
        text = text.replaceAll("s's", "s'");

        return text;
    }

    /**
     * Escapes HTML-significant characters in a string so it is safe to splice into
     * HTML markup that will later be rendered via {@code innerHTML} (by
     * {@code ElicitHtml} or {@code ElicitModal}). This is used to escape individual token
     * substitution values (attacker-controllable free-text survey answers) before they are
     * spliced into the display text of an HTML question, without altering any legitimate
     * literal HTML that may already be present in the template text itself.
     *
     * @param input the raw value to escape; {@code null} is treated as an empty string
     * @return the HTML-escaped value, safe to insert into HTML markup
     */
    private static String escapeHtml(String input) {
        if (input == null) return "";
        return input.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    /**
     * Resolves the snapshot instant ({@link Respondent#snapshotAnchor}) that
     * structural queries (questions, sections, steps, relationships, ...) must be resolved
     * as of for the given respondent: their {@code firstAccessDt} once set, or NOW() for a
     * brand-new respondent who has not yet been anchored. This guarantees a respondent stays
     * pinned to the survey definition as it existed when they first accessed it, even if a
     * researcher publishes a new version of a question/section/relationship afterward.
     *
     * @param respondentId the respondent whose snapshot instant is being resolved
     * @return the timestamp to bind against every {@code effective_from}/{@code effective_to} guard
     */
    private OffsetDateTime resolveAsOf(int respondentId) {
        Scope scope = Scope.current();
        if (scope == null) {
            return Respondent.snapshotAnchor(respondentId);
        }
        // One instant per call: a respondent who is not anchored yet resolves to NOW(), and a
        // single build must read one version of the survey, not one per lookup.
        return scope.anchors.computeIfAbsent(respondentId, Respondent::snapshotAnchor);
    }

    /**
     * The version of a placement's question in effect for the respondent. {@code
     * sections_questions.question_id} is a durable id (one row per version), so it is never
     * mapped as an association; this is the one place the runtime turns it into a row.
     *
     * @param sectionsQuestion the placement (a surrogate row an answer pins, or one resolved as of the anchor)
     * @param respondentId     the respondent whose snapshot anchor the question is resolved as of
     * @return the question version the respondent sees
     * @throws IllegalStateException if no version covers the respondent's anchor -- a structural
     *                               inconsistency that must surface rather than produce an answer
     *                               with no question
     */
    private Question questionOf(SectionsQuestion sectionsQuestion, int respondentId) {
        Question question = questionAsOf(sectionsQuestion.questionId, resolveAsOf(respondentId));
        if (question == null) {
            throw new IllegalStateException("No version of question " + sectionsQuestion.questionId
                    + " (placement " + sectionsQuestion.id + ") is in effect for respondent " + respondentId);
        }
        return question;
    }

    /**
     * Initializes the initial answers for a specified respondent based on the survey steps
     * associated with the given key.
     *
     * @param respondentId the identifier of the respondent for whom the initial answers
     *                     need to be generated
     * @param key          the display key associated with the survey, used to locate relevant steps
     */
    public void init(int respondentId, String key) {
        Scope scope = Scope.enter();
        try {
            initInScope(respondentId, key);
        } finally {
            scope.exit();
        }
    }

    private void initInScope(int respondentId, String key) {

        DisplayKey displaykey = new DisplayKey(key);

        // Snapshot-anchored (Respondent.snapshotAnchor) to this respondent's firstAccessDt so
        // they stay pinned to the survey definition as it existed when they first accessed it.
        List<StepsSections> steps = StepsSections.findBySurveyIdAsOf(displaykey.getSurvey(), resolveAsOf(respondentId));
        for (StepsSections step : steps) {
            buildInitialAnswers(respondentId, step.getKey());
        }
    }

    /**
     * Retrieves an answer for a given respondent and display key, considering whether to include deleted answers.
     *
     * @param respondentId the identifier of the respondent whose answer needs to be retrieved
     * @param key          the display key used to locate the specific answer
     * @param showDeleted  a boolean indicating if deleted answers should be included in the query
     * @return the Answer object matching the specified display key for the given respondent,
     * or null if no match is found
     */
    private Answer getAnswerByDisplayKey(Integer respondentId, String key, boolean showDeleted) {
        Answer answer;
        // (respondent, display key) is unique, so the active answer is the one answer at the
        // key unless that one is deleted.
        answer = answerByKey(respondentId, key);
        if (!showDeleted && answer != null && answer.deleted) {
            answer = null;
        }

        return answer;
    }

    /**
     * Retrieves an Answer object based on the respondent ID, step ID, section question ID,
     * and question instance.
     *
     * @param respondentId      the identifier of the respondent
     * @param sqId              the surrogate sections_questions.id the answer was pinned to
     * @param question_instance the instance number of the question
     * @return the Answer object corresponding to the provided parameters, or null if no
     * matching answer is found
     */
    private Answer getAnswersByStepAndSectionQuestion(int respondentId, int sqId, int question_instance) {
        // findByStepSQ takes the first result, so "no answer yet" is a null, not an exception;
        // anything that does throw here is a real failure and must propagate (the former
        // catch-all hid a rollback-only transaction behind a null).
        return Answer.findByStepSQ(respondentId, sqId, question_instance);
    }

    /**
     * Retrieves a Section object corresponding to the provided display key.
     * The method constructs a DisplayKey object with the given key and
     * attempts to find and return the associated Section from the database.
     * If no matching Section is found or an exception occurs, null is returned.
     *
     * @param respondentId the respondent whose snapshot instant this lookup is anchored to
     * @param key the display key used to locate the associated Section
     * @return the Section object corresponding to the provided display key,
     * or null if no match is found or an exception occurs
     */
    private Section getSectionByDisplayKey(int respondentId, String key) {
        DisplayKey dkey = new DisplayKey(key);
        // A placement is the same row whichever instance of it a respondent is looking at, and its
        // key carries no instances. Leaving the section instance in found nothing for the marker of
        // a repeated section, which then kept the text it was first built with and never got its
        // name in the respondent's language.
        dkey.setStepInstance(0);
        dkey.setSectionInstance(0);
        // Snapshot-anchored (Respondent.snapshotAnchor) to this respondent's firstAccessDt:
        // the placement and then the section version it names are both resolved as of the
        // same instant. A missing placement is a null, never an exception to swallow.
        OffsetDateTime asOf = resolveAsOf(respondentId);
        StepsSections stepsSections = once(() -> StepsSections.findByDisplayKeyAsOf(dkey, asOf),
                "StepsSections.byKey", dkey.getValue(), asOf);
        if (stepsSections == null) {
            return null;
        }
        return sectionAsOf(stepsSections.sectionId, asOf);
    }

    /**
     * Retrieves a Step object associated with the given display key.
     * The method queries the database using the provided DisplayKey to find the step.
     * It handles potential exceptions, such as missing data, and returns null if no matching step is found.
     *
     * @param respondentId the respondent whose snapshot instant this lookup is anchored to
     * @param key the DisplayKey used to locate the step. The key contains identifiers
     *            for querying either a section or step in the database.
     * @return the Step object corresponding to the provided DisplayKey, or null if no matching step is found
     * or an exception occurs.
     */
    private Step getStepByDisplayKey(int respondentId, DisplayKey key) {

        StepsSections stepsSections;
        OffsetDateTime asOf = resolveAsOf(respondentId);
        String like = key.getSection() != 0 ? key.getSectionQueryString() : key.getStepQueryString();
        stepsSections = once(() -> StepsSections.findFirstByDisplayKeyQueryAsOf(like, asOf),
                "StepsSections.firstLike", like, asOf);

        if (stepsSections == null) {
            // There may not be one in the database. Return the null value;
            return null;
        }
        // The placement names the step by durable id; resolve the version in effect for this
        // respondent (the former @ManyToOne could not choose between versions).
        return stepAsOf(stepsSections.stepId, asOf);
    }

    /**
     * Navigates through the survey framework by retrieving the current step,
     * navigation items, and relevant answers for a particular respondent
     * based on a given section display key.
     *
     * @param respondentId      the ID of the respondent for whom the navigation data is being retrieved
     * @param sectionDisplaykey the key used to identify the specific section within the survey
     * @return a NavResponse object containing the current step, current navigation item,
     * list of answers for the section, and all navigation items for the respondent
     */
    @Timed(value = "survey.navigate", description = "Time to navigate to survey section", histogram = true)
    public NavResponse navigate(Integer respondentId, String sectionDisplaykey) {
        Scope scope = Scope.enter();
        try {
            return navigateInScope(respondentId, sectionDisplaykey);
        } finally {
            scope.exit();
        }
    }

    private NavResponse navigateInScope(Integer respondentId, String sectionDisplaykey) {

        DisplayKey key = new DisplayKey(sectionDisplaykey);

        List<Answer> answers = getAnswersBySection(respondentId, sectionDisplaykey);
        ArrayList<NavigationItem> ls = buildNavItems(respondentId);
        NavigationItem[] navItems = new NavigationItem[ls.size()];
        navItems = ls.toArray(navItems);
        NavigationItem curreNavItem = getCurrentNavItem(navItems, sectionDisplaykey);

        Step step = getStepByDisplayKey(respondentId, key);

        return new NavResponse(step, curreNavItem, answers, navItems);
    }

    /**
     * Records that the respondent did something just now (UC-012 BR-004): a page render or a
     * save. Set on the managed entity and flushed with the caller's transaction. It is not done
     * inside {@link #navigate} on purpose: a page render runs in a transaction of its own
     * ({@code QuestionService.init} is REQUIRES_NEW), and when that is nested in a transaction
     * that has already written the respondent's row -- session restore logs the respondent in
     * and then renders the page -- an update of the same row from the inner transaction waits
     * on the outer one until the transaction times out. The caller stamps in a transaction
     * that joins the outer one when there is one.
     *
     * @param respondentId the respondent who is active
     */
    public void recordActivity(int respondentId) {
        Respondent respondent = Respondent.findById(respondentId);
        if (respondent != null) {
            respondent.lastActivityDt = OffsetDateTime.now();
        }
    }

    /**
     * Retrieves the current NavigationItem that matches the given key from the provided array of NavigationItems.
     * This method iterates through the navItems array, comparing the path of each item to the section string
     * derived from the given key, and returns the first matching NavigationItem.
     *
     * @param navItems an array of NavigationItem objects to be searched
     * @param key      a string representing the key used to identify the current navigation item
     * @return the NavigationItem that matches the provided key, or null if no match is found
     */
    private NavigationItem getCurrentNavItem(NavigationItem[] navItems, String key) {

        DisplayKey dkey = new DisplayKey(key);

        // The instance-bearing form: navigation items are built from the respondent's own section
        // answer rows, and a REPEATed section has one per instance. Matching on getSectionString(),
        // which zeroes the instance, found no item for the second and later instances of a repeated
        // section, so the view got a null current item -- no Previous/Next buttons and no section
        // title, which is what samples/FINDINGS.md 5 saw as "navigation stalls after a REPEAT".
        for (NavigationItem navigationItem : navItems) {
            if (navigationItem.getPath().equals(dkey.getSectionInstanceString())) {
                return navigationItem;
            }
        }
        return null;
    }

    /**
     * Retrieves a list of answers associated with a specific section for a given respondent.
     * This method ensures that all initial answers for the specified section are generated,
     * and it organizes the answers in a specific order before returning them.
     *
     * @param respondentId      the ID of the respondent for whom answers are retrieved
     * @param sectionDisplaykey the display key of the section for which answers are retrieved
     * @return a list of Answer objects ordered by their display keys
     */
    private List<Answer> getAnswersBySection(Integer respondentId, String sectionDisplaykey) {

        DisplayKey key = new DisplayKey(sectionDisplaykey);

        // This section may or may not be empty.
        // It may have answers that were the result of a relationship.
        // It may be the first time they have been in this section.
        // this next call ensures that all the initial answers are generated.
        buildInitialAnswers(respondentId, key);
        List<Answer> existing = Answer.findBySectionDisplaykey(respondentId, key);
        // These are exactly the rows of the page about to be rendered, so this is where
        // "presented" is recorded: once per row, on its first render (UC-012 BR-001). The
        // entities are managed in the caller's transaction and the stamp is flushed with it.
        Date presentedNow = new Date();
        TreeMap<String, Answer> answers = new TreeMap<>();
        // move all the answers to an ordered map.
        for (Answer answer : existing) {
            if (answer.presentedDt == null) {
                answer.presentedDt = presentedNow;
            }
            // Resolve the select items (as of this respondent's anchor) while the transaction
            // is open, so the UI wrappers never query for them from the request thread.
            answer.getSelectItems();
            answers.put(answer.getDisplayKey(), answer);
        }

        return new ArrayList<>(answers.values());
    }

    /**
     * Retrieves the initial set of section questions for a given respondent, based on
     * the provided survey key and whether the step-level questions should be loaded.
     * Initial questions are not generated by a relationship, meaning they are not
     * downstream questions, sections, or steps.
     *
     * @param respondentId The ID of the respondent for whom the initial section questions are being retrieved.
     * @param key          The {@code DisplayKey} object containing the survey, step, and section information needed for the query.
     * @param loadStep     A boolean value indicating whether to retrieve step-specific questions (if {@code true}),
     *                     or to retrieve section-level questions (if {@code false}).
     * @return A list of {@code SectionsQuestion} objects representing the initial section questions.
     */
    private ArrayList<SectionsQuestion> getInitialSectionSectionsQuestion(Integer respondentId, DisplayKey key,
                                                                          boolean loadStep) {
        OffsetDateTime asOf = resolveAsOf(respondentId);
        int surveyId = key.getSurvey();
        int step = key.getStep();
        int section = key.getSection();
        // Nothing here reads the respondent's answers: the same section gives the same questions
        // for every instance of it built in one call.
        return once(() -> initialSectionSectionsQuestion(surveyId, step, section, loadStep, asOf),
                "SectionsQuestion.initialOfSection", surveyId, step, section, loadStep, asOf);
    }

    private ArrayList<SectionsQuestion> initialSectionSectionsQuestion(int surveyId, int step, int section,
                                                                       boolean loadStep, OffsetDateTime asOf) {

        // Initial Answers are questions that are not generated by a
        // relationship. i.e. they are not a downstream question, downstream
        // section
        // or downstream step.
        ArrayList<SectionsQuestion> sectionsQuestions = new ArrayList<>();

        // SS.ID/SQ.ID below are replaced with SS.steps_sections_id/SQ.sections_question_id
        // (the durable keys) wherever compared against R.DOWNSTREAM_SS_ID/R.DOWNSTREAM_SQ_ID —
        // those relationship columns were retargeted to durable ids by the Kimball Type 2 SCD
        // migration (UC-002 BR-009), while SS.ID/SQ.ID remain each row's surrogate,
        // per-version id. EFFECTIVE_FROM/EFFECTIVE_TO guards snapshot-anchor the resolution to
        // this respondent's firstAccessDt so they stay pinned to what they first saw.
        String sqlStep = "SELECT SQ.ID, SQ.DISPLAY_ORDER FROM SURVEY.SECTIONS_QUESTIONS SQ "
                + "JOIN SURVEY.STEPS_SECTIONS SS ON SQ.SECTION_ID = SS.SECTION_ID AND SQ.SURVEY_ID = SS.SURVEY_ID "
                + "WHERE SS.SURVEY_ID = :surveyId AND SS.STEP_DISPLAY_ORDER = :stepDisplayOrder AND SS.SECTION_DISPLAY_ORDER = :displayOrder "
                + "AND SS.EFFECTIVE_FROM <= :asOf AND SS.EFFECTIVE_TO > :asOf "
                + "AND SQ.EFFECTIVE_FROM <= :asOf AND SQ.EFFECTIVE_TO > :asOf "
                + "AND SS.STEPS_SECTIONS_ID NOT IN (SELECT R.DOWNSTREAM_SS_ID FROM SURVEY.RELATIONSHIPS R WHERE R.SURVEY_ID = SS.SURVEY_ID AND R.DOWNSTREAM_STEP_ID = SS.STEP_ID AND R.DOWNSTREAM_SQ_ID IS NULL AND R.DOWNSTREAM_SS_ID IS NOT NULL AND R.ACTION_ID != 3 AND R.EFFECTIVE_FROM <= :asOf AND R.EFFECTIVE_TO > :asOf) "
                + "AND Sq.SECTIONS_QUESTION_ID NOT IN ( "
                + "SELECT R.DOWNSTREAM_SQ_ID FROM SURVEY.RELATIONSHIPS R WHERE R.SURVEY_ID = SS.SURVEY_ID AND R.UPSTREAM_STEP_ID = SS.STEP_ID AND R.ACTION_ID != 3 AND R.DOWNSTREAM_SS_ID IS NOT NULL AND R.DOWNSTREAM_SQ_ID IS NOT NULL AND R.EFFECTIVE_FROM <= :asOf AND R.EFFECTIVE_TO > :asOf "
                // The same question-only branch sqlSection carries: a rule whose target sits in
                // the upstream question's own section is stored with DOWNSTREAM_SS_ID null (Author
                // RulePath.complete), and without this branch the step-level build renders that
                // target immediately instead of leaving it to the rule.
                + "UNION "
                + "SELECT R.DOWNSTREAM_SQ_ID FROM SURVEY.RELATIONSHIPS R WHERE R.SURVEY_ID = SS.SURVEY_ID AND R.ACTION_ID != 3 AND R.DOWNSTREAM_SS_ID IS NULL AND R.DOWNSTREAM_SQ_ID IS NOT NULL AND R.EFFECTIVE_FROM <= :asOf AND R.EFFECTIVE_TO > :asOf) "
                + "order by SQ.DISPLAY_ORDER";

        String sqlSection = "SELECT SQ.ID, SQ.DISPLAY_ORDER FROM SURVEY.SECTIONS_QUESTIONS SQ "
                + "JOIN SURVEY.STEPS_SECTIONS SS ON SQ.SECTION_ID = SS.SECTION_ID AND SQ.SURVEY_ID = SS.SURVEY_ID "
                + "WHERE SS.SURVEY_ID = :surveyId AND SS.STEP_DISPLAY_ORDER = :stepDisplayOrder AND SS.SECTION_DISPLAY_ORDER = :displayOrder "
                + "AND SS.EFFECTIVE_FROM <= :asOf AND SS.EFFECTIVE_TO > :asOf "
                + "AND SQ.EFFECTIVE_FROM <= :asOf AND SQ.EFFECTIVE_TO > :asOf "
                + "AND Sq.SECTIONS_QUESTION_ID NOT IN ( "
                + "SELECT R.DOWNSTREAM_SQ_ID FROM SURVEY.RELATIONSHIPS R WHERE R.SURVEY_ID = SS.SURVEY_ID AND R.UPSTREAM_STEP_ID = SS.STEP_ID AND R.ACTION_ID != 3 AND R.DOWNSTREAM_SS_ID IS NOT NULL AND R.DOWNSTREAM_SQ_ID IS NOT NULL AND R.EFFECTIVE_FROM <= :asOf AND R.EFFECTIVE_TO > :asOf "
                + "UNION "
                + "SELECT R.DOWNSTREAM_SQ_ID FROM SURVEY.RELATIONSHIPS R WHERE R.SURVEY_ID = SS.SURVEY_ID AND R.ACTION_ID != 3 AND R.DOWNSTREAM_SS_ID IS NULL AND R.DOWNSTREAM_SQ_ID IS NOT NULL AND R.EFFECTIVE_FROM <= :asOf AND R.EFFECTIVE_TO > :asOf) "
                + "order by SQ.DISPLAY_ORDER";

        Query q;

        if (loadStep) {
            q = entityManager.createNativeQuery(sqlStep);
        } else {
            q = entityManager.createNativeQuery(sqlSection);
        }

        q.setParameter("surveyId", surveyId);
        // step is the step's DISPLAY ORDER (that is what a display key encodes), so it is
        // matched against SS.STEP_DISPLAY_ORDER; SS.STEP_ID is the durable steps.step_id and only
        // ever equals the display order by coincidence (the seeded surveys), never for an
        // Author-published one.
        q.setParameter("stepDisplayOrder", step);
        q.setParameter("displayOrder", section);
        q.setParameter("asOf", asOf);

        @SuppressWarnings("unchecked")
        List<Object[]> rs = q.getResultList();

        if (!rs.isEmpty()) {
            SectionsQuestion sectionsQuestion;
            Integer id;
            for (Object[] record : rs) {
                id = (Integer) record[0];
                sectionsQuestion = SectionsQuestion.findById(id);
                sectionsQuestions.add(sectionsQuestion);
            }
        }
        return sectionsQuestions;
    }

    /**
     * Retrieves a list of initial sections questions for a specific step in the survey.
     * Initial sections questions are ones not generated by relationships, i.e., not downstream questions,
     * downstream sections, or downstream steps. The method eliminates questions that have already been
     * answered or linked to a downstream relationship.
     *
     * @param respondentId the unique identifier of the respondent. Used to filter out answered questions.
     * @param key          the display key containing survey-specific identifiers such as survey ID
     *                     and step display order.
     * @return a list of SectionsQuestion objects representing the initial sections questions
     * for the specified step.
     */
    private ArrayList<SectionsQuestion> getInitialStepSectionsQuestion(Integer respondentId, DisplayKey key) {

        // Initial Answers are questions that are not generated by a
        // relationship. i.e. they are not a downstream question, downstream
        // section
        // or downstream step.
        ArrayList<SectionsQuestion> sectionsQuestions = new ArrayList<>();
        // S.ID NOT IN (...R.DOWNSTREAM_SQ_ID...) and the nested SS.ID = R.DOWNSTREAM_SS_ID join
        // are replaced with the durable S.SECTIONS_QUESTION_ID / SS.STEPS_SECTIONS_ID columns —
        // R.DOWNSTREAM_SQ_ID/R.DOWNSTREAM_SS_ID were retargeted to durable ids by the Kimball
        // Type 2 SCD migration (UC-002 BR-009). The A.SECTION_QUESTION_ID = S.ID
        // and SS.STEP_ID = R.DOWNSTREAM_STEP_ID comparisons are unaffected — the former compares
        // two surrogate ids (answers pin the exact surrogate row), the latter compares two
        // already-durable ids. EFFECTIVE_FROM/EFFECTIVE_TO guards snapshot-anchor the
        // resolution to this respondent's firstAccessDt.
        String sql = "SELECT S.ID, S.DISPLAY_ORDER " + "FROM SURVEY.SECTIONS_QUESTIONS S "
                + "Join SURVEY.STEPS_SECTIONS SS on S.SECTION_ID = SS.SECTION_ID AND S.SURVEY_ID = SS.SURVEY_ID "
                + "WHERE SS.SURVEY_ID = :surveyId AND SS.STEP_DISPLAY_ORDER = :stepDisplayOrder "
                + "AND SS.EFFECTIVE_FROM <= :asOf AND SS.EFFECTIVE_TO > :asOf "
                + "AND S.EFFECTIVE_FROM <= :asOf AND S.EFFECTIVE_TO > :asOf "
                + "AND S.SECTIONS_QUESTION_ID NOT IN (SELECT R.DOWNSTREAM_SQ_ID FROM SURVEY.RELATIONSHIPS R WHERE R.DOWNSTREAM_SQ_ID IS NOT NULL AND R.EFFECTIVE_FROM <= :asOf AND R.EFFECTIVE_TO > :asOf) "
                + "AND S.ID NOT IN (SELECT A.SECTION_QUESTION_ID FROM SURVEY.Answers A WHERE A.RESPONDENT_ID = :respondentId and A.SECTION_QUESTION_ID = S.ID ) "
                + "AND S.ID NOT IN (SELECT SQ.ID from SURVEY.SECTIONS_QUESTIONS SQ JOIN SURVEY.STEPS_SECTIONS SS on SQ.SECTION_ID = SS.SECTION_ID JOIN SURVEY.RELATIONSHIPS R ON SS.STEPS_SECTIONS_ID = R.DOWNSTREAM_SS_ID WHERE R.DOWNSTREAM_SS_ID IS NOT NULL AND R.EFFECTIVE_FROM <= :asOf AND R.EFFECTIVE_TO > :asOf) "
                + "AND S.ID NOT IN (SELECT T.ID FROM SURVEY.SECTIONS_QUESTIONS T JOIN SURVEY.STEPS_SECTIONS SS ON T.SECTION_ID = SS.SECTION_ID JOIN SURVEY.RELATIONSHIPS R ON SS.STEP_ID = R.DOWNSTREAM_STEP_ID) "
                + "order by S.DISPLAY_ORDER";


        Query q = entityManager.createNativeQuery(sql);
        q.setParameter("surveyId", key.getSurvey());
        q.setParameter("respondentId", respondentId);
        q.setParameter("stepDisplayOrder", key.getStep());
        q.setParameter("asOf", resolveAsOf(respondentId));

        @SuppressWarnings("unchecked")
        List<Object[]> rs = q.getResultList();
        if (!rs.isEmpty()) {
            // Extract all IDs first
            List<Integer> ids = new ArrayList<>();
            for (Object[] record : rs) {
                ids.add((Integer) record[0]);
            }
            
            // Batch load all SectionsQuestions in a single query (fixes N+1 problem)
            List<SectionsQuestion> loadedQuestions = SectionsQuestion.find("id IN ?1", ids).list();
            
            // Create a map for quick lookup
            java.util.Map<Integer, SectionsQuestion> questionMap = new java.util.HashMap<>();
            for (SectionsQuestion sq : loadedQuestions) {
                questionMap.put(sq.id, sq);
            }
            
            // Add questions in the original order
            for (Object[] record : rs) {
                Integer id = (Integer) record[0];
                SectionsQuestion sectionsQuestion = questionMap.get(id);
                if (sectionsQuestion != null) {
                    sectionsQuestions.add(sectionsQuestion);
                }
            }
        }
        return sectionsQuestions;
    }

    /**
     * Builds the initial set of answers for a given respondent and display key.
     * This method retrieves the initial step sections of questions, creates answers for each
     * question, and saves them. It also recursively builds downstream questions for certain types of questions.
     *
     * @param respondentId the unique identifier of the respondent for whom the answers are being built
     * @param key          the display key used to associate questions and answers, which contains information about sections or questions
     */
    private void buildInitialAnswers(Integer respondentId, DisplayKey key) {

        ArrayList<SectionsQuestion> sectionsQuestions = getInitialStepSectionsQuestion(respondentId, key);
        if (!sectionsQuestions.isEmpty()) {
            // First we should build the answer for the section name.
            buildSectionAnswer(respondentId, key.getSectionString(), null);

            Answer answer;
            DisplayKey dkey;
            for (SectionsQuestion sectionsQuestion : sectionsQuestions) {
                // Build a display key for the answer
                dkey = new DisplayKey(key.getValue());
                dkey.setQuestion(sectionsQuestion.displayOrder.intValue());
                Question question = questionOf(sectionsQuestion, respondentId);
                answer = new Answer(dkey, sectionsQuestion, question, question.text, respondentId, question.defaultValue);
                answer = saveAnswer(answer, null);
                if ("HTML".equals(question.questionType.name) || answer.getTextValue() != null) {
                    buildDownstreamQuestions(answer);
                }
            }
        }
    }

    /**
     * Builds a section answer for the given respondent based on the provided key and dependents.
     * If an answer corresponding to the given key does not exist for the respondent,
     * a new answer is created and saved using the associated section data and dependents.
     *
     * @param respondentId The ID of the respondent for whom the section answer is being built.
     * @param key          The display key associated with the section and answer.
     * @param dependents   A map of dependent data associated with the answer.
     */
    private void buildSectionAnswer(Integer respondentId, String key, HashMap<Integer, Dependent> dependents) {

        Answer sectionAanswer = getAnswerByDisplayKey(respondentId, key, true);
        if (sectionAanswer == null) {

            Section section = getSectionByDisplayKey(respondentId, key);
            if (section == null) {
                // No placement names this key as of the respondent's anchor, so there is no section
                // to answer for. This was an assert, which the container never evaluates (-ea off).
                Log.warn("No section for display key " + key + " (respondent " + respondentId
                        + "); no section answer built.");
                return;
            }
            Answer answer = new Answer(new DisplayKey(key), null, null, section.name, respondentId);
            saveAnswer(answer, dependents);
        }
    }

    /**
     * Builds the answer for a step using the given relationship, upstream answer, key,
     * and a map of dependent relationships. This method associates dependent answers
     * based on relationships between steps and evaluates conditions to establish dependencies.
     *
     * @param relationship The relationship that determines how steps are connected.
     * @param upstream     The upstream answer used for evaluating dependencies.
     * @param key          The display key for the current step being processed.
     * @param dependents   A map where the IDs of relationship dependencies are the keys,
     *                     and the Dependent objects are the values.
     */
    private void buildStepAnswer(Relationship relationship, Answer upstream, String key,
                                 HashMap<Integer, Dependent> dependents) {

        DisplayKey dkey = new DisplayKey(key);
        Step step = getStepByDisplayKey(upstream.respondentId, dkey);
        assert step != null;
        Answer answer = new Answer(dkey, null, null, step.name, upstream.respondentId);
        // Find every rule that targets this step as a whole. dkey.getStep() is the step's display
        // order; the rule holds the durable step_id, so resolve one from the other first.
        List<Relationship> relationships = new ArrayList<>();
        OffsetDateTime asOf = resolveAsOf(upstream.respondentId);
        Integer durableStepId = getDurableStepId(dkey.getSurvey(), dkey.getStep(), upstream.respondentId);
        if (durableStepId != null) {
            relationships = once(() -> Relationship.findRepeatByDownstreamStep(dkey.getSurvey(), durableStepId, asOf),
                    "Relationship.repeatByDownstreamStep", dkey.getSurvey(), durableStepId, asOf);
        }
        Answer a;
        Dependent dependent;
        for (Relationship r : relationships) {
            // The rule names its upstream question by durable id; the answer pins the surrogate
            // sections_questions.id of the version in effect for this respondent, so resolve
            // that row first. The step is implied by it and is not part of the lookup.
            SectionsQuestion upstreamSq = sectionsQuestionAsOf(r.upstreamSqId, asOf);
            a = upstreamSq == null ? null
                    : getAnswersByStepAndSectionQuestion(upstream.respondentId, upstreamSq.id, dkey.getStepInstance());

            if (a != null && r.evaluateOperator(a)) {
                // Add a dependent.
                dependent = new Dependent(upstream.respondentId, a, answer, r);
                dependents.put(r.id, dependent);
                // }
            }
        }
        saveAnswer(answer, dependents);
    }

    /**
     * Builds and processes downstream questions or sections based on the provided upstream answer
     * and its associated relationships. Depending on the conditions and relationship configurations,
     * it may create new answers, repeat sections, or modify text for existing relationships.
     *
     * @param upstreamAnswer The answer to the upstream question, which will be used to determine
     *                       and create corresponding downstream questions, sections, or steps based
     *                       on predefined relationships and conditions.
     */
    public void buildDownstreamQuestions(Answer upstreamAnswer) {
        Scope scope = Scope.enter();
        try {
            buildDownstreamQuestionsInScope(upstreamAnswer);
        } finally {
            scope.exit();
        }
    }

    private void buildDownstreamQuestionsInScope(Answer upstreamAnswer) {
        Log.info("Build downstream questions for " + upstreamAnswer.id + " - " + upstreamAnswer.question.shortText);
        // First we need to find all the relationships where this
        // question is the upstream question.
        ArrayList<Relationship> relationships = findRelationshipsByUpstreamQuestion(upstreamAnswer);

        HashMap<Integer, Dependent> dependents;
        // The rule's endpoints are durable ids; every row they name is resolved as of this
        // respondent's snapshot anchor (Respondent.snapshotAnchor), never through a mapping.
        OffsetDateTime asOf = resolveAsOf(upstreamAnswer.respondentId);

        // now loop through them and see if the operator evaluates to true
        for (Relationship relationship : relationships) {
            // Only build the answers for SHOW or REPEAT.
            if (!relationship.actionType.name.equals("TEXT")) {
                dependents = new HashMap<>();
                if (allRelationshipsSatisfide(relationship, upstreamAnswer, dependents)) {
                    // What type of Action do we need to take?
                    switch (relationship.actionType.name) {
                        case "SHOW":
                            // Are we going to show a Question, Section or Step?
                            if (relationship.downstreamSqId != null) {
                                DisplayKey key = buildDisplayKey(upstreamAnswer, relationship);
                                SectionsQuestion downstreamQuestion = sectionsQuestionAsOf(relationship.downstreamSqId, asOf);
                                Question question = questionOf(downstreamQuestion, upstreamAnswer.respondentId);

                                key.setQuestion(downstreamQuestion.displayOrder.intValue());
                                // this may be the first answer in a section. The marker is the
                                // one of the instance the question is shown in: zeroing the
                                // instance here gave a question shown inside a repeated section a
                                // second marker, instance 0, that depended on an answer inside the
                                // section it marks -- and removing an instance then never ended.
                                buildSectionAnswer(upstreamAnswer.respondentId, key.getSectionInstanceString(), dependents);
                                Answer a = new Answer(key, downstreamQuestion, question, question.text,
                                        upstreamAnswer.respondentId, question.defaultValue);
                                a = saveAnswer(a, dependents);
                                if (a.getTextValue() != null) {
                                    buildDownstreamQuestions(a);
                                }
                            } else if (relationship.downstreamSsId != null) {
                                // build the initial answers of the section.
                                DisplayKey newSectionKey = buildDisplayKey(upstreamAnswer, relationship);
                                buildInitialSectionAnswers(relationship, upstreamAnswer, newSectionKey, dependents, false);
                            } else if (relationship.downstreamStepId != null) {
                                // Show a step
                                DisplayKey newStepKey = buildDisplayKey(upstreamAnswer, relationship);
                                newStepKey.setStepInstance(upstreamAnswer.question_instance);
                                buildStepAnswer(relationship, upstreamAnswer, newStepKey.getSectionString(), dependents);
                                buildInitialStepAnswers(relationship, upstreamAnswer, newStepKey, dependents);
                            }

                            break;
                        case "REPEAT":
                            // Are we going to repeat a Question or Section?
                            if (relationship.downstreamSqId != null) {
                                // Repeat a question
                                buildRepeatedAnswers(upstreamAnswer.respondentId, upstreamAnswer,
                                        sectionsQuestionAsOf(relationship.downstreamSqId, asOf), relationship, dependents);
                            } else if (relationship.downstreamSsId != null) {
                                // repeat the section
                                StepsSections downstreamSection = stepsSectionsAsOf(relationship.downstreamSsId, asOf);
                                buildRepeatedSections(upstreamAnswer, sectionAsOf(downstreamSection.sectionId, asOf),
                                        relationship.id, dependents);
                            } else if (relationship.downstreamStepId != null) {
                                // UC-002 A3b: a Repeat rule on a step builds nothing
                                warnStepRepeatIgnored(relationship.id, relationship.downstreamStepId);
                            }

                            break;
                    }
                } else {
                    // If the user changes the answer we may need to delete all
                    // downstream questions. This is done in
                    // deleteDownstreamAnswers
                    // function
                }
            }
        }

        dependents = new HashMap<>();
        // Now that all the answers are built. See if we need to replace some
        // text.
        for (Relationship relationship : relationships) {
            if (relationship.actionType.name.equals("TEXT")) {
                if (relationship.evaluateOperator(upstreamAnswer)) {

                    // Are we going to alter a Question or Section?
                    if (relationship.downstreamSqId != null) {
                        // a question
                        DisplayKey key = buildDisplayKey(upstreamAnswer, relationship);
                        key.setQuestion(sectionsQuestionAsOf(relationship.downstreamSqId, asOf).displayOrder.intValue());
                        Answer a = getAnswerByDisplayKey(upstreamAnswer.respondentId, key.getValue(), false);
                        if (a != null) {
                            dependents.put(relationship.id,
                                    new Dependent(upstreamAnswer.respondentId, upstreamAnswer, a, relationship));
                            saveAnswer(a, dependents);
                        }
                    } else if (relationship.downstreamSsId != null) {
                        // a section
                        ArrayList<Answer> answers = getDownstreamSectionAnswers(relationship,
                                upstreamAnswer.respondentId);

                        for (Answer a : answers) {
                            Dependent dependent = new Dependent(upstreamAnswer.respondentId, upstreamAnswer, a,
                                    relationship);
                            dependents = new HashMap<>();
                            dependents.put(dependent.respondentId, dependent);
                            saveAnswer(a, dependents);
                        }
                    }
                    replaceText(relationship, upstreamAnswer);
                } else {
                    // We may have to reset the default values

                    // Are we going to alter a Question or Section?
                    if (relationship.downstreamSqId != null) {
                        // a question
                        DisplayKey key = buildDisplayKey(upstreamAnswer, relationship);
                        key.setQuestion(sectionsQuestionAsOf(relationship.downstreamSqId, asOf).displayOrder.intValue());
                        Answer a = getAnswerByDisplayKey(upstreamAnswer.respondentId, key.getValue(), false);
                        if (a != null) {
                            saveAnswer(a, dependents);
                        }
                    } else if (relationship.downstreamSsId != null) {
                        // a section
                        ArrayList<Answer> answers = getDownstreamSectionAnswers(relationship,
                                upstreamAnswer.respondentId);
                        for (Answer a : answers) {
                            saveAnswer(a, dependents);
                        }
                    }
                }
            }
        }
    }

    /**
     * Retrieves a list of Answer objects for a downstream section associated with a given relationship and respondent ID.
     *
     * @param relationship The relationship object containing details like survey ID and relationship ID.
     * @param respondentId The ID of the respondent whose answers are to be retrieved.
     * @return An ArrayList of Answer objects corresponding to the downstream section of the specified relationship
     * and respondent.
     */
    private ArrayList<Answer> getDownstreamSectionAnswers(Relationship relationship, Integer respondentId) {
        ArrayList<Answer> answers = new ArrayList<>();

        // R.DOWNSTREAM_SS_ID is now the durable steps_sections_id (Kimball Type 2 SCD
        // retarget) — join on SS.STEPS_SECTIONS_ID, not the surrogate SS.ID. SS.STEP_ID is
        // likewise durable, not a display-order value — join the ANSWERS row on
        // STEP_DISPLAY_ORDER/SECTION_DISPLAY_ORDER instead. EFFECTIVE_FROM/EFFECTIVE_TO guards
        // snapshot-anchor the resolution to this respondent's firstAccessDt.
        String sql = "SELECT A.ID FROM survey.RELATIONSHIPS R " + " JOIN survey.STEPS_SECTIONS SS ON R.DOWNSTREAM_SS_ID = SS.STEPS_SECTIONS_ID "
                + " JOIN survey.ANSWERS A ON SS.STEP_DISPLAY_ORDER = A.STEP AND SS.SECTION_DISPLAY_ORDER = A.SECTION "
                + " WHERE A.DELETED = false AND R.SURVEY_ID = :surveyId" + " AND A.SURVEY_ID = :surveyId"
                + " AND A.RESPONDENT_ID = :respondentId" + " AND R.ID = :rid"
                + " AND SS.EFFECTIVE_FROM <= :asOf AND SS.EFFECTIVE_TO > :asOf"
                + " AND R.EFFECTIVE_FROM <= :asOf AND R.EFFECTIVE_TO > :asOf"
                + " ORDER BY A.DISPLAY_KEY";

        Query q = entityManager.createNativeQuery(sql);
        q.setParameter("surveyId", relationship.surveyId);
        q.setParameter("respondentId", respondentId);
        q.setParameter("rid", relationship.id);
        q.setParameter("asOf", resolveAsOf(respondentId));

        @SuppressWarnings("unchecked")
        List<Integer> rs = q.getResultList();

        for (Integer id : rs) {
            answers.add(Answer.findById(id));
        }
        return answers;

    }

    /**
     * Updates the text of answers based on a given relationship and upstream answer.
     * Depending on whether the downstream question in the relationship is null,
     * the method determines the appropriate query to fetch related answers.
     * The answers are then updated with their respective display text and persisted.
     *
     * @param relationship   The relationship object containing linkage information
     *                       to either a downstream section or question.
     * @param upstreamAnswer The upstream answer object containing respondent details
     *                       needed for query execution.
     */
    private void replaceText(Relationship relationship, Answer upstreamAnswer) {

        // R.DOWNSTREAM_SS_ID/R.DOWNSTREAM_SQ_ID are now durable ids (Kimball Type 2 SCD
        // retarget) — join on SS.STEPS_SECTIONS_ID / SQ.SECTIONS_QUESTION_ID, not the surrogate
        // SS.ID/SQ.ID. SS.STEP_ID is likewise durable, not a display-order value — join the
        // ANSWERS row on STEP_DISPLAY_ORDER/SECTION_DISPLAY_ORDER instead (see
        // getDownstreamSectionAnswers above). SQ.ID = A.SECTION_QUESTION_ID is unaffected —
        // both are surrogate ids (answers pin the exact surrogate row). EFFECTIVE_FROM/
        // EFFECTIVE_TO guards snapshot-anchor the resolution to this respondent's firstAccessDt.
        String sectionSQL = "SELECT A.ID,  A.SECTION, A.SECTION_QUESTION_ID FROM survey.RELATIONSHIPS R JOIN survey.STEPS_SECTIONS SS ON R.DOWNSTREAM_SS_ID = SS.STEPS_SECTIONS_ID JOIN survey.ANSWERS A ON SS.STEP_DISPLAY_ORDER = A.STEP AND SS.SECTION_DISPLAY_ORDER = A.SECTION WHERE A.DELETED = false AND R.ID = :rid AND A.RESPONDENT_ID = :respondentId AND SS.EFFECTIVE_FROM <= :asOf AND SS.EFFECTIVE_TO > :asOf AND R.EFFECTIVE_FROM <= :asOf AND R.EFFECTIVE_TO > :asOf ORDER BY A.DISPLAY_KEY";
        String questionSQL = "SELECT A.ID,  A.SECTION, A.SECTION_QUESTION_ID FROM survey.RELATIONSHIPS R JOIN survey.SECTIONS_QUESTIONS SQ ON R.DOWNSTREAM_SQ_ID = SQ.SECTIONS_QUESTION_ID JOIN survey.ANSWERS A ON SQ.ID = A.SECTION_QUESTION_ID WHERE A.DELETED = false AND R.ID = :rid AND A.RESPONDENT_ID = :respondentId AND SQ.EFFECTIVE_FROM <= :asOf AND SQ.EFFECTIVE_TO > :asOf AND R.EFFECTIVE_FROM <= :asOf AND R.EFFECTIVE_TO > :asOf ORDER BY A.DISPLAY_KEY";

        Query q;
        if (relationship.downstreamSqId != null) {
            q = entityManager.createNativeQuery(questionSQL);

        } else {
            q = entityManager.createNativeQuery(sectionSQL);
        }

        q.setParameter("rid", relationship.id);
        q.setParameter("respondentId", upstreamAnswer.respondentId);
        q.setParameter("asOf", resolveAsOf(upstreamAnswer.respondentId));

        @SuppressWarnings("unchecked")
        List<Object[]> rs = q.getResultList();
        Answer answer;
        for (Object[] record : rs) {
            answer = Answer.findById(record[0]);
            if (answer.question != null) {
                answer.displayText = answer.question.text;
            } else {

                Section section = getSectionByDisplayKey(answer.respondentId, answer.getDisplayKey());
                if (section != null) {
                    answer.displayText = section.name;
                }
            }
            buildDisplayText(answer);
            answer.persistAndFlush();
        }
    }

    /**
     * Constructs a DisplayKey object for use in determining the display order of survey elements
     * based on the upstream answer and relationship provided. This method handles the mapping of
     * steps, sections, and their instances from the upstreamAnswer and the relationship information.
     *
     * @param upstreamAnswer the answer object that contains the current display key and question instance
     * @param relationship   the relationship object that provides details about the downstream step,
     *                       section, and survey identifiers
     * @return a DisplayKey object populated with the required step, section, and instance information
     */
    private DisplayKey buildDisplayKey(Answer upstreamAnswer, Relationship relationship) {
        // Set the step and section instance to the question instance.
        // if this is a repeat section it will be overwritten in the
        // calling method
        DisplayKey key = new DisplayKey(upstreamAnswer.getDisplayKey());

        // Relationships may not have a downstream step.
        if (relationship.downstreamStepId != null) {
            // downstreamStepId is the durable step_id; getStepDisplayOrder turns it into the
            // display order the key needs, as of this respondent.
            key.setStep(getStepDisplayOrder(relationship.surveyId, relationship.downstreamStepId, upstreamAnswer.respondentId));
            // if the section is empty then create an instance of the step.
            if (relationship.downstreamSsId == null) {
                key.setStepInstance(upstreamAnswer.question_instance);
            }
            key.setSection(0);
        }

        if (relationship.downstreamSsId != null) {
            // downstreamSsId is the durable steps_sections_id; getSectionDisplayOrder reads the
            // display order of the version in effect for this respondent.
            key.setSection(getSectionDisplayOrder(relationship.surveyId, relationship.downstreamSsId, upstreamAnswer.respondentId));
            // if the step is empty set the instance on the section.
            if (relationship.downstreamStepId == null) {
                key.setSectionInstance(upstreamAnswer.question_instance);
            }
        }

        // clear out the question and instance.
        key.setQuestion(0);
        key.setQuestionInstance(0);
        return key;
    }

    /**
     * Retrieves the display order of a specific step within a survey.
     *
     * @param surveyId     the identifier of the survey to which the step belongs
     * @param stepId       the DURABLE {@code steps.step_id} whose display order is to be retrieved
     * @param respondentId the respondent whose snapshot instant this lookup is anchored to
     * @return the step display order as an Integer, or -1 if no placement of the step is in
     * effect for the respondent
     */
    private Integer getStepDisplayOrder(long surveyId, long stepId, int respondentId) {
        OffsetDateTime asOf = resolveAsOf(respondentId);
        return once(() -> getStepDisplayOrderQuery(surveyId, stepId, asOf), "getStepDisplayOrder", surveyId, stepId, asOf);
    }

    private Integer getStepDisplayOrderQuery(long surveyId, long stepId, OffsetDateTime asOf) {
        // steps_sections.step_id is the durable step_id (Kimball Type 2 SCD retarget), the same
        // id space the relationship columns use, so no surrogate bridge is needed. EFFECTIVE_FROM/
        // EFFECTIVE_TO guards snapshot-anchor the resolution to this respondent's firstAccessDt.
        String sql = "select distinct ss.step_display_order from survey.steps_sections ss "
                + "where ss.survey_id = :surveyId and ss.step_id = :stepId "
                + "and ss.effective_from <= :asOf and ss.effective_to > :asOf order by ss.step_display_order";
        Query q = entityManager.createNativeQuery(sql);
        q.setParameter("surveyId", surveyId);
        q.setParameter("stepId", stepId);
        q.setParameter("asOf", asOf);
        try {
            // step_display_order is NUMERIC (decimal midpoint insertion support), not INTEGER — JDBC
            // returns BigDecimal, so go through Number rather than casting straight to Integer.
            return ((Number) q.getSingleResult()).intValue();
        } catch (NoResultException e) {
            // Only "no placement in effect" is a normal outcome; anything else propagates.
            return -1;
        }
    }

    /**
     * Retrieves the display order of a specific section within a survey.
     *
     * @param surveyId        the identifier of the survey
     * @param stepsSectionsId the DURABLE {@code steps_sections.steps_sections_id} of the placement
     * @param respondentId    the respondent whose snapshot instant this lookup is anchored to
     * @return the display order of the section as an Integer, or -1 if no version of the
     * placement is in effect for the respondent
     */
    private Integer getSectionDisplayOrder(long surveyId, long stepsSectionsId, int respondentId) {
        OffsetDateTime asOf = resolveAsOf(respondentId);
        return once(() -> getSectionDisplayOrderQuery(surveyId, stepsSectionsId, asOf), "getSectionDisplayOrder", surveyId, stepsSectionsId, asOf);
    }

    private Integer getSectionDisplayOrderQuery(long surveyId, long stepsSectionsId, OffsetDateTime asOf) {
        // stepsSectionsId is the durable id a relationship's downstream_ss_id holds; the version
        // whose window covers this respondent's firstAccessDt supplies the display order.
        String sql = "select distinct ss.section_display_order from survey.steps_sections ss where ss.survey_id = :surveyId and ss.steps_sections_id = :stepsSectionsId and ss.effective_from <= :asOf and ss.effective_to > :asOf order by ss.section_display_order";
        Query q = entityManager.createNativeQuery(sql);
        q.setParameter("surveyId", surveyId);
        q.setParameter("stepsSectionsId", stepsSectionsId);
        q.setParameter("asOf", asOf);
        try {
            // section_display_order is NUMERIC (decimal midpoint insertion support), not INTEGER —
            // JDBC returns BigDecimal, so go through Number rather than casting straight to Integer.
            return ((Number) q.getSingleResult()).intValue();
        } catch (NoResultException e) {
            // Only "no placement in effect" is a normal outcome; anything else propagates.
            return -1;
        }
    }

    /**
     * The inverse of {@link #getStepDisplayOrder}: the durable {@code steps.step_id} of the step
     * shown at a display order, as of the respondent's snapshot anchor.
     * <p>
     * An answer's display key (and {@code answers.step}) carries the step's display order, while
     * every relationship column ({@code upstream_step_id}, {@code downstream_step_id}) and
     * {@code steps_sections.step_id} carry the durable id. The seeded surveys happen to number
     * their steps so the two coincide; an Author-published survey does not, so any comparison
     * between the two spaces has to go through this lookup.
     *
     * @param surveyId         the survey
     * @param stepDisplayOrder the display order from a display key
     * @param respondentId     the respondent whose snapshot instant this lookup is anchored to
     * @return the durable step id, or {@code null} if no step is at that display order as of the anchor
     */
    private Integer getDurableStepId(long surveyId, int stepDisplayOrder, int respondentId) {
        OffsetDateTime asOf = resolveAsOf(respondentId);
        return once(() -> getDurableStepIdQuery(surveyId, stepDisplayOrder, asOf), "getDurableStepId", surveyId, stepDisplayOrder, asOf);
    }

    private Integer getDurableStepIdQuery(long surveyId, int stepDisplayOrder, OffsetDateTime asOf) {
        String sql = "select distinct ss.step_id from survey.steps_sections ss "
                + "where ss.survey_id = :surveyId and ss.step_display_order = :stepDisplayOrder "
                + "and ss.effective_from <= :asOf and ss.effective_to > :asOf";
        Query q = entityManager.createNativeQuery(sql);
        q.setParameter("surveyId", surveyId);
        q.setParameter("stepDisplayOrder", stepDisplayOrder);
        q.setParameter("asOf", asOf);
        @SuppressWarnings("unchecked")
        List<Object> rs = q.getResultList();
        return rs.isEmpty() ? null : ((Number) rs.get(0)).intValue();
    }

    /**
     * Finds and retrieves a list of relationships based on the upstream question information
     * contained within the provided Answer object.
     *
     * @param upstreamAnswer The Answer object containing the upstream question details,
     *                       including survey ID, section question ID, and step information.
     * @return An ArrayList of Relationship objects that match the upstream question criteria.
     */
    private ArrayList<Relationship> findRelationshipsByUpstreamQuestion(Answer upstreamAnswer) {
        OffsetDateTime asOf = resolveAsOf(upstreamAnswer.respondentId);
        Integer surveyId = upstreamAnswer.surveyId;
        Integer sqId = upstreamAnswer.section_question_id;
        int step = upstreamAnswer.getKey().getStep();
        // The rules depend on the placement and the step, not on the answer, so every instance
        // of a repeated question shares them.
        return once(() -> relationshipsByUpstreamQuestion(surveyId, sqId, step, asOf),
                "Relationship.byUpstreamQuestion", surveyId, sqId, step, asOf);
    }

    private ArrayList<Relationship> relationshipsByUpstreamQuestion(Integer surveyId, Integer sqId, int step,
                                                                    OffsetDateTime asOf) {
        // upstreamAnswer.section_question_id is the surrogate sections_questions.id pinned at
        // response time, but r.UPSTREAM_SQ_ID is now the durable sections_question_id (Kimball
        // Type 2 SCD retarget) — bridge through sections_questions rather than comparing
        // directly. Likewise the answer's key carries the step's DISPLAY ORDER while
        // r.UPSTREAM_STEP_ID is the durable steps.step_id, so the step is bridged through
        // steps_sections (see getDurableStepId); comparing the two directly only ever worked for
        // surveys whose step ids happen to equal their display orders, and silently dropped every
        // rule that names its upstream step for any other survey. EFFECTIVE_FROM/EFFECTIVE_TO
        // guards snapshot-anchor the relationship resolution to this respondent's firstAccessDt.
        String sql = "SELECT r.ID FROM survey.RELATIONSHIPS r "
                + "JOIN survey.SECTIONS_QUESTIONS sq ON r.UPSTREAM_SQ_ID = sq.SECTIONS_QUESTION_ID "
                + "WHERE sq.ID = :upstream_sq_id and r.SURVEY_ID = :surveyId "
                + "and (r.UPSTREAM_STEP_ID is null or r.UPSTREAM_STEP_ID in ("
                + "SELECT ss.STEP_ID FROM survey.STEPS_SECTIONS ss WHERE ss.SURVEY_ID = r.SURVEY_ID "
                + "and ss.STEP_DISPLAY_ORDER = :stepDisplayOrder and ss.EFFECTIVE_FROM <= :asOf and ss.EFFECTIVE_TO > :asOf)) "
                + "and r.EFFECTIVE_FROM <= :asOf and r.EFFECTIVE_TO > :asOf order by r.ID";
        Query q = entityManager.createNativeQuery(sql);
        q.setParameter("surveyId", surveyId);
        q.setParameter("upstream_sq_id", sqId);
        q.setParameter("stepDisplayOrder", step);
        q.setParameter("asOf", asOf);

        @SuppressWarnings("unchecked")
        List<Integer> rs = q.getResultList();

        ArrayList<Relationship> relationships = new ArrayList<>();
        for (Integer record : rs) {
            relationships.add(Relationship.findById(record));
        }
        return relationships;
    }

    /**
     * Finds and returns a list of Dependent objects that are associated with the given upstream answer.
     *
     * @param upstreamAnswer the Answer object representing the upstream data, containing the respondent's ID
     *                       and the ID of the answer used to locate dependents
     * @return a list of Dependent objects associated with the specified upstream answer
     */
    private List<Dependent> findDependentsByUpstreamAnswer(Answer upstreamAnswer) {
        return Dependent.findByUpstream(upstreamAnswer.respondentId, upstreamAnswer.id);

    }

    /**
     * Builds the initial step answers for the provided step sections within a defined step.
     *
     * @param r              The relationship information that may be used during the answer-building process.
     * @param upstreamAnswer The upstream answer object containing previous or dependent information needed for building answers.
     * @param sectionKey     The display key representing the step section to be processed and initialized.
     * @param dependents     A map of dependents identified by their unique IDs, used to extract dependent-related information.
     */
    private void buildInitialStepAnswers(Relationship r, Answer upstreamAnswer, DisplayKey sectionKey,
                                         HashMap<Integer, Dependent> dependents) {
        // We want to build the initial section questions for all sections in
        // this step
        OffsetDateTime asOf = resolveAsOf(upstreamAnswer.respondentId);
        String like = sectionKey.getStepQueryString();
        List<StepsSections> sections = once(() -> StepsSections.findByDisplayKeyQueryAsOf(like, asOf),
                "StepsSections.like", like, asOf);
        for (StepsSections stepSection : sections) {
            stepSection.getKey().setStepInstance(sectionKey.getStepInstance());
            buildInitialSectionAnswers(r, upstreamAnswer, stepSection.getKey(), dependents, true);
        }
    }

    /**
     * Builds initial section answers based on the given parameters. This method initializes or retrieves
     * answers corresponding to a specific section and sets up downstream questions as needed.
     *
     * @param r              The relationship object containing information about upstream and downstream connections
     *                       between sections and steps.
     * @param upstreamAnswer The answer from the upstream question that influences the current section's
     *                       initialization.
     * @param sectionKey     The display key identifying the section being processed.
     * @param dependents     A map of dependents used for saving answers or related entities.
     * @param loadStep       A flag to indicate whether the step associated with the section should be loaded.
     */
    private void buildInitialSectionAnswers(Relationship r, Answer upstreamAnswer, DisplayKey sectionKey,
                                            HashMap<Integer, Dependent> dependents, boolean loadStep) {

        // See if we already have a sectionAnswer.
        Answer sectionAanswer = getAnswerByDisplayKey(upstreamAnswer.respondentId, sectionKey.getValue(), true);

        // now find the section
        Section section;
        if (sectionAanswer == null) {
            if (r.downstreamStepId == null) {
                // use the current step
                section = getSectionByDisplayKey(upstreamAnswer.respondentId, upstreamAnswer.getKey().getSectionString());
            } else {
                if (r.downstreamSsId != null) {
                    // The rule names the placement by durable id; both it and the section it
                    // names are resolved as of this respondent's anchor.
                    OffsetDateTime asOf = resolveAsOf(upstreamAnswer.respondentId);
                    StepsSections placement = stepsSectionsAsOf(r.downstreamSsId, asOf);
                    section = placement == null ? null : sectionAsOf(placement.sectionId, asOf);
                } else {
                    section = getSectionByDisplayKey(upstreamAnswer.respondentId, sectionKey.getValue());
                }
            }
        } else {
            section = getSectionByDisplayKey(upstreamAnswer.respondentId, sectionKey.getSectionString());
        }

        ArrayList<SectionsQuestion> initial = getInitialSectionSectionsQuestion(upstreamAnswer.respondentId,
                sectionKey, loadStep);
        if (!initial.isEmpty()) {
            if (section == null) {
                // Every branch above can come back empty when no placement or section version is
                // live at this respondent's anchor; without one there is no section answer to name.
                Log.warn("No section for relationship " + r.id + " at display key " + sectionKey.getValue()
                        + " (respondent " + upstreamAnswer.respondentId + "); no section answers built.");
                return;
            }
            saveAnswer(new Answer(sectionKey, null, null, section.name, upstreamAnswer.respondentId), dependents);

            Answer answer;
            for (SectionsQuestion sectionsQuestion : initial) {
                DisplayKey dkey = new DisplayKey(sectionKey.getValue());
                dkey.setQuestion(sectionsQuestion.displayOrder.intValue());
                Question question = questionOf(sectionsQuestion, upstreamAnswer.respondentId);
                answer = new Answer(dkey, sectionsQuestion, question, question.text,
                        upstreamAnswer.respondentId, question.defaultValue);
                answer = saveAnswer(answer, dependents);
                // build the downstream answers. they can be triggered by
                // IF_EXISTS
                buildDownstreamQuestions(answer);
            }
        }
    }

    /**
     * Builds and manages repeated answers based on the provided upstream answer and downstream question.
     * It either retrieves or creates new answers to match the required repeat count specified in the upstream answer.
     * The method updates or generates answers while ensuring the relationship constraints between survey components.
     *
     * @param respondentId       The ID of the respondent for whom the answers are being built.
     * @param upstreamAnswer     The upstream answer which determines the number of repeated answers to be created.
     * @param downstreamQuestion The downstream question for which repeated answers will be associated.
     * @param relationship       The relationship details between the survey steps, sections, and questions.
     * @param dependents         A map of dependents that may require updates or are affected by the creation of new answers.
     */
    private void buildRepeatedAnswers(Integer respondentId, Answer upstreamAnswer, SectionsQuestion downstreamQuestion,
                                      Relationship relationship, HashMap<Integer, Dependent> dependents) {
        // if they are increasing the number then there may already be some
        // answers.

        // A REPEAT rule may name only its target question (downstream_step_id and
        // downstream_ss_id NULL) when that question sits in the upstream question's own
        // section -- the shape Author stores for a same-section repeat, and the only shape
        // that works inside the survey's first step, whose downstream sections and steps
        // are hidden at login. Keep the upstream answer's step and section in that case,
        // exactly as the key built for the new instances below already does.
        DisplayKey answerKey = new DisplayKey(upstreamAnswer.getDisplayKey());
        if (relationship.downstreamStepId != null) {
            answerKey.setStep(getStepDisplayOrder(relationship.surveyId, relationship.downstreamStepId, respondentId));
        }
        if (relationship.downstreamSsId != null) {
            answerKey.setSection(getSectionDisplayOrder(relationship.surveyId, relationship.downstreamSsId, respondentId));
        }
        answerKey.setQuestion(downstreamQuestion.displayOrder.intValue());

        List<Answer> answers = Answer.findByAnswerQueryString(respondentId, answerKey.getAnswerQueryString());

        // UC-002 BR-012: 1 to N for a count, the position of each selected item for a selection.
        List<Integer> instances = repeatInstances(upstreamAnswer);
        // A count is raised over the instances it already built. An item's instance is its
        // position in the list, so there is no "built up to here" to skip past.
        int built = RepeatSource.perItem(upstreamAnswer.question) ? 0 : answers.size();
        if (!instances.isEmpty()) {
            // We are adding new Answers here. These could be based on sub
            // sections or section question
            Answer answer;
            DisplayKey key = new DisplayKey(upstreamAnswer.getDisplayKey());
            if (relationship.downstreamStepId != null) {
                key.setStep(getStepDisplayOrder(relationship.surveyId, relationship.downstreamStepId, respondentId));
            }

            if (relationship.downstreamSsId != null) {
                key.setSection(getSectionDisplayOrder(relationship.surveyId, relationship.downstreamSsId, respondentId));
            }
            if (downstreamQuestion.displayOrder != null) {
                key.setQuestion(downstreamQuestion.displayOrder.intValue());
            }
            Question question = questionOf(downstreamQuestion, respondentId);
            DisplayKey newKey;
            for (int i : instances) {
                if (i <= built) {
                    continue;
                }
                newKey = new DisplayKey(key.getValue());
                newKey.setQuestionInstance(i);
                answer = new Answer(newKey, downstreamQuestion, question, question.text,
                        respondentId, question.defaultValue);
                answer = saveAnswer(answer, dependents);
                if (answer.getTextValue() != null) {
                    buildDownstreamQuestions(answer);
                }
            }
        }
    }

    /**
     * Builds repeated sections based on the upstream answer and the relationship details.
     * If the upstream answer specifies a count greater than the existing repeated sections,
     * new repeated sections are generated, and their initial answers are populated.
     *
     * @param upstreamAnswer    The answer from the upstream section used to determine the number of repeated sections.
     * @param downstreamSection The section where the repeated sections are to be created.
     * @param relationshipId    The unique identifier of the relationship linking the upstream and downstream sections.
     * @param dependents        A map of dependents used to apply certain dependent rules while creating new sections.
     */
    private void buildRepeatedSections(Answer upstreamAnswer, Section downstreamSection, Integer relationshipId,
                                       HashMap<Integer, Dependent> dependents) {
        // if they are increasing the number then there may already be some
        // sections

        // There may be more than one relationship but only one with action type
        // REPEAT
        Relationship r = Relationship.findById(relationshipId);
        if (r.actionType.name.equals("REPEAT")) {

            // A section repeat that names no step keeps the upstream answer's step (see
            // buildRepeatedAnswers for the question-only counterpart).
            DisplayKey answerKey = new DisplayKey(upstreamAnswer.getDisplayKey());
            if (r.downstreamStepId != null) {
                answerKey.setStep(getStepDisplayOrder(r.surveyId, r.downstreamStepId, upstreamAnswer.respondentId));
            }
            if (r.downstreamSsId != null) {
                answerKey.setSection(getSectionDisplayOrder(r.surveyId, r.downstreamSsId, upstreamAnswer.respondentId));
            }

            // UC-002 BR-012: 1 to N for a count, the position of each selected item for a
            // selection (see buildRepeatedAnswers for why a selection skips nothing). A count
            // skips the instances whose marker is already there, so raising it builds only the
            // new ones and leaves the respondent's answers in the built ones alone.
            Set<Integer> built = new HashSet<>();
            if (!RepeatSource.perItem(upstreamAnswer.question)) {
                for (Answer marker : Answer.findBySectionInstancesQueryString(upstreamAnswer.respondentId, answerKey)) {
                    built.add(marker.sectionInstance);
                }
            }
            DisplayKey key;
            for (int i : repeatInstances(upstreamAnswer)) {
                if (built.contains(i)) {
                    continue;
                }
                key = buildDisplayKey(upstreamAnswer, r);
                key.setSectionInstance(i);
                saveAnswer(new Answer(key, null, null, downstreamSection.name, upstreamAnswer.respondentId), dependents);
                buildInitialSectionAnswers(r, upstreamAnswer, key, dependents, false);
            }
        }
    }

    /**
     * The instances a Repeat rule builds from the answer it reads (UC-002 BR-012).
     *
     * @param upstreamAnswer the answer the rule reads
     * @return the instance numbers in ascending order, empty when nothing was answered
     */
    private List<Integer> repeatInstances(Answer upstreamAnswer) {
        return RepeatSource.instances(upstreamAnswer.question, upstreamAnswer.getTextValue(), repeatItems(upstreamAnswer));
    }

    /**
     * The list a per-item repeat numbers its instances by: the upstream question's select items as
     * of the respondent's snapshot anchor, in display order. Items sharing a display order are
     * ordered by durable id so that a position names the same item every time it is asked for.
     *
     * @param upstreamAnswer the answer a Repeat rule reads
     * @return the items, empty for a question that is not answered by selecting several
     */
    private List<SelectItem> repeatItems(Answer upstreamAnswer) {
        if (!RepeatSource.perItem(upstreamAnswer.question)) {
            return List.of();
        }
        Integer groupId = upstreamAnswer.question.selectGroupId;
        OffsetDateTime asOf = resolveAsOf(upstreamAnswer.respondentId);
        List<SelectItem> items = new ArrayList<>(once(() -> SelectItem.findByGroupAsOf(groupId, asOf),
                "SelectItem.byGroup", groupId, asOf));
        items.sort(Comparator.comparing((SelectItem item) -> item.displayOrder)
                .thenComparing(item -> item.selectItemId));
        return items;
    }

    /**
     * The select item a downstream answer's repeated instance was built from, when the rule that
     * fills its token reads the multi-select that drove the repeat (UC-002 BR-013).
     * <p>
     * The instance number is the item's position (BR-012), and which number to read -- the
     * question instance or the section instance -- is decided by the Repeat rule that reaches the
     * downstream answer, not by the rule carrying the token: a Text rule on a repeated section
     * fills its token per instance exactly as the Repeat rule's own token would.
     *
     * @param dependent the rule, the answer it reads and the answer whose text is being built
     * @return the item, or {@code null} when the downstream answer is not in such an instance
     */
    private SelectItem repeatedItem(Dependent dependent) {
        Answer upstream = dependent.upstream;
        Answer downstream = dependent.downstream;
        if (upstream == null || downstream == null || !RepeatSource.perItem(upstream.question)) {
            return null;
        }
        Relationship rule = dependent.relationship;
        OffsetDateTime asOf = resolveAsOf(downstream.respondentId);
        List<Relationship> repeats = "REPEAT".equals(rule.actionType.name) ? List.of(rule)
                : once(() -> Relationship.findRepeatByUpstream(rule.surveyId, rule.upstreamSqId, asOf),
                        "Relationship.repeatByUpstream", rule.surveyId, rule.upstreamSqId, asOf);
        DisplayKey key = downstream.getKey();
        for (Relationship repeat : repeats) {
            int instance = 0;
            if (repeat.downstreamSqId != null) {
                SectionsQuestion placement = downstream.section_question_id == null ? null
                        : SectionsQuestion.findById(downstream.section_question_id);
                if (placement != null && repeat.downstreamSqId.equals(placement.sectionsQuestionId)) {
                    instance = key.getQuestionInstance();
                }
            } else if (repeat.downstreamSsId != null) {
                StepsSections mount = stepsSectionsAsOf(repeat.downstreamSsId, asOf);
                if (mount != null && mount.getKey().getStep() == key.getStep()
                        && mount.getKey().getSection() == key.getSection()) {
                    instance = key.getSectionInstance();
                }
            }
            if (instance > 0) {
                return RepeatSource.item(repeatItems(upstream), instance);
            }
        }
        return null;
    }

    /**
     * UC-002 A3b: a Repeat rule whose target is a step builds nothing. Author refuses such a rule,
     * so one only arrives in an older {@code .esurvey} file; the warning names it so the site can
     * see that the step is never repeated, rather than the rule silently doing nothing.
     *
     * @param relationshipId   the Repeat rule
     * @param downstreamStepId the step it names
     */
    private static void warnStepRepeatIgnored(Integer relationshipId, Integer downstreamStepId) {
        Log.warnf("Repeat rule %d targets step %d; a Repeat rule on a step builds nothing (UC-002 A3b)."
                + " Repeat the step's sections instead, or change the rule to Show.", relationshipId, downstreamStepId);
    }

    /**
     * Builds and sets the display text for the given Answer object
     * based on its associated Question, Section, or Step instances.
     * Updates placeholder tokens in the text with actual values
     * derived from the Answer's key and associated data.
     *
     * @param answer The Answer object for which the display text
     *               is to be built and saved.
     */
    private void buildDisplayText(Answer answer) {

        ArrayList<Dependent> dependents = findRelationshipsByDownstreamAnswer(answer);
        for (Dependent dep : dependents) {
            saveDependent(dep);
        }

        String text = answer.displayText;
        if (answer.question != null) {
            // use the answer text.
            text = answer.question.text;
        } else if (answer.sectionId != null) {
            // use the section name
            Section s = getSectionByDisplayKey(answer.respondentId, answer.getDisplayKey());
            if (s != null) {
                text = s.name;
            }
        } else {
            // use the step name
            Step s = getStepByDisplayKey(answer.respondentId, answer.getKey());
            if (s != null) {
                text = s.name;
            }
        }

        // The same sentence in the respondent's language, when one applies. Resolved from the
        // element the base template came from, so a question falls back per string rather than
        // per page (UC-009 BR-005).
        OffsetDateTime asOf = resolveAsOf(answer.respondentId);
        Survey survey = Survey.findById(answer.surveyId);
        String language = translator.language(survey);
        String localTemplate = language == null ? null : localTemplate(answer, survey, asOf);

        // Substitute the Question instances and Section Instances.
        text = text.replaceAll("\\{Q#\\}", answer.getKey().getQuestionInstance() + "");
        text = text.replaceAll("\\{S#\\}", answer.getKey().getStepInstance() + "");

        TokenValues tokens = getValuesMap(answer);
        // sources() names the tokens whose value the author wrote on a rule, which are the ones that
        // may be placeholders themselves and that must not be HTML-escaped (BR-011).
        java.util.Set<String> authored = tokens.sources().keySet();
        boolean html = rendersAsHtml(answer);
        answer.displayText = replaceTokens(text, tokens.base(), authored, html);

        if (localTemplate == null) {
            answer.displayTextLocal = null;
            answer.displayLanguage = null;
        } else {
            String local = localTemplate
                    .replaceAll("\\{Q#\\}", answer.getKey().getQuestionInstance() + "")
                    .replaceAll("\\{S#\\}", answer.getKey().getStepInstance() + "");
            answer.displayTextLocal = replaceTokens(local, tokens.localized(survey, translator, asOf), authored, html);
            answer.displayLanguage = language;
        }
    }

    /**
     * Whether an answer's label is rendered as HTML: an HTML or MODAL question, which
     * {@code SectionView} shows through {@code ElicitHtml} or {@code ElicitModal} and their
     * {@code innerHTML}. Every other label -- input components, section and step titles, the review
     * page, the respondent summary and Admin's export -- is plain text (#149).
     */
    static boolean rendersAsHtml(Answer answer) {
        if (answer.question == null || answer.question.questionType == null) {
            return false;
        }
        String type = answer.question.questionType.name;
        return GlobalStrings.QUESTION_TYPE_HTML.equals(type) || GlobalStrings.QUESTION_TYPE_MODAL.equals(type);
    }

    /**
     * The base template of an answer's label in the respondent's language, or {@code null} when no
     * translation applies to it. Mirrors the base-template choice above: a question's text, else
     * the section's name, else the step's name.
     *
     * @param answer the answer whose label is being built
     * @param survey the survey being answered
     * @param asOf   the respondent's snapshot anchor
     * @return the translated template, or {@code null} to leave the local columns empty
     */
    private String localTemplate(Answer answer, Survey survey, OffsetDateTime asOf) {
        if (answer.question != null) {
            return translator.get(survey, answer.question.questionKey, "text", answer.question.text, asOf)
                    .orElse(null);
        }
        if (answer.sectionId != null) {
            Section section = getSectionByDisplayKey(answer.respondentId, answer.getDisplayKey());
            return section == null ? null
                    : translator.get(survey, section.sectionKey, "name", section.name, asOf).orElse(null);
        }
        Step step = getStepByDisplayKey(answer.respondentId, answer.getKey());
        return step == null ? null
                : translator.get(survey, step.stepKey, "name", step.name, asOf).orElse(null);
    }

    /**
     * The content language in force for a respondent's survey, or {@code ""} when content is shown
     * in the base language. Bound into the navigation and review SQL, where a null would make
     * every comparison null rather than false.
     *
     * @param respondentId the respondent being served
     * @return the BCP-47 tag, or the empty string
     */
    String currentContentLanguage(int respondentId) {
        Respondent respondent = Respondent.findById(respondentId);
        if (respondent == null || respondent.survey == null) {
            return "";
        }
        String language = translator.language(respondent.survey);
        return language == null ? "" : language;
    }

    /**
     * Re-renders a respondent's active answer labels after a language switch (UC-009 BR-005).
     * <p>
     * One UPDATE per active answer on a rare event, which is what buys a stored rendering: the
     * alternative is re-deriving every label from its tokens on every page draw. Marker answers are
     * included -- they are what the navigation shows.
     *
     * @param respondentId the respondent whose labels should be rebuilt
     */
    @Transactional
    public void relocalize(int respondentId) {
        Scope scope = Scope.enter();
        try {
            relocalizeInScope(respondentId);
        } finally {
            scope.exit();
        }
    }

    private void relocalizeInScope(int respondentId) {
        List<Answer> answers = Answer.list("respondentId = ?1 and deleted = false", respondentId);
        for (Answer answer : answers) {
            buildDisplayText(answer);
            answer.persist();
        }
    }

    /**
     * The token substitutions for one answer, with the rule each value came from.
     * <p>
     * A token's value is usually the upstream respondent's own words, which no one translates. But
     * when a rule supplies {@code default_upstream_value} that value is authored prose the
     * respondent reads ("your mother", "your brother"), so the local rendering has to substitute
     * its translation and the base rendering the base text. Keeping the source rule beside each
     * value is what lets one walk of the dependents serve both.
     *
     * <p>
     * A select item's text is authored prose too (UC-002 BR-013), with a translation of its own,
     * so the item is kept beside its value in the same way.
     *
     * @param base    token to the value the base-language sentence uses
     * @param sources token to the rule that supplied it, for the tokens that came from a rule's
     *                default upstream value; absent for a respondent's own text
     * @param items   token to the select item whose text fills it, for the tokens filled from the
     *                item a repeated instance was built from
     */
    private record TokenValues(TreeMap<String, String> base, TreeMap<String, Relationship> sources,
                               TreeMap<String, SelectItem> items) {

        TokenValues() {
            this(new TreeMap<>(), new TreeMap<>(), new TreeMap<>());
        }

        void putAll(TokenValues other) {
            // The inner value replaces the outer one whole: where it came from goes with it, or
            // the local rendering would translate a value the base rendering no longer uses.
            sources.keySet().removeAll(other.base().keySet());
            items.keySet().removeAll(other.base().keySet());
            base.putAll(other.base());
            sources.putAll(other.sources());
            items.putAll(other.items());
        }

        /** The same tokens with every rule-supplied value and item text replaced by its translation. */
        TreeMap<String, String> localized(Survey survey, ContentTranslator translator, OffsetDateTime asOf) {
            TreeMap<String, String> localized = new TreeMap<>(base);
            items.forEach((token, item) -> localized.put(token, translator.displayText(survey, item, asOf)));
            sources.forEach((token, relationship) -> {
                String translated = translator.defaultUpstreamValue(survey, relationship, asOf);
                if (translated != null) {
                    localized.put(token, translated);
                }
            });
            return localized;
        }
    }


    /**
     * Saves an answer to the database along with its dependent entities. Handles scenarios
     * where the answer is new or involves reactivating an existing answer, as well as ensuring
     * all associated dependents are processed.
     *
     * @param answer     The answer object that needs to be saved or updated in the database.
     * @param dependents A map of dependent data associated with the answer, where the key is an integer
     *                   identifier and the value is a {@code Dependent} object.
     * @return The saved {@code Answer} object, which includes any updated properties after being persisted.
     */
    private Answer saveAnswer(Answer answer, HashMap<Integer, Dependent> dependents) {

        Answer existing = getAnswerByDisplayKey(answer.respondentId, answer.getDisplayKey(), true);
        final Answer finalAnswer;
        if (existing == null) {
            // Save the answer so we have an id
            DatabaseRetryUtil.executeWithRetry(
                () -> answer.persistAndFlush(),
                "saving new answer for respondent " + answer.respondentId
            );
            finalAnswer = answer;
            Scope scope = Scope.current();
            if (scope != null) {
                scope.answers.put(List.of(answer.respondentId, answer.getDisplayKey()), answer);
            }
        } else {
            // They already have an ID so it must be an undelete
            finalAnswer = existing;
            finalAnswer.deleted = false;
            DatabaseRetryUtil.executeWithRetry(
                () -> finalAnswer.persistAndFlush(),
                "updating existing answer for respondent " + finalAnswer.respondentId
            );

            List<Dependent> deps = dependentsOf(finalAnswer.respondentId, finalAnswer.id);
            for (Dependent dependent : deps) {
                // UC-002 BR-018: a dependent comes back with its downstream answer only while
                // the answer it reads is there. One whose upstream is still removed stays
                // deleted until that answer returns and its own build restores it (#253).
                if (dependent.upstream != null && dependent.upstream.deleted) {
                    continue;
                }
                dependent.deleted = false;
                saveDependent(dependent);
            }
            if (finalAnswer.getTextValue() != null) {
                buildDownstreamQuestions(finalAnswer);
            }
        }

        if (dependents != null && !dependents.isEmpty()) {
            Dependent newDependent;
            for (Entry<Integer, Dependent> entry : dependents.entrySet()) {
                newDependent = entry.getValue().shallowCopy();
                newDependent.downstream = finalAnswer;
                if (newDependent.isComplete()
                        && newDependent.relationship.evaluateOperator(newDependent.upstream)) {
                    // An answer inserted just above has no dependents to find, and the map holds
                    // one entry per rule, so none of these can be there already.
                    saveDependent(newDependent, existing == null);
                }
            }
        }

        // make sure the dependents are in the database.
        if (entityManager.isJoinedToTransaction()) {
            DatabaseRetryUtil.executeWithRetry(
                () -> entityManager.flush(),
                "flushing dependents for respondent " + finalAnswer.respondentId
            );
        }
        // The dependents need to be saved before we build the display text

        buildDisplayText(finalAnswer);

        // Save the answer again so we have the correct display text
        DatabaseRetryUtil.executeWithRetry(
            () -> finalAnswer.persistAndFlush(),
            "saving answer with display text for respondent " + finalAnswer.respondentId
        );
        return finalAnswer;
    }

    /**
     * Finds and evaluates relationships for a given downstream answer, identifying dependents
     * based on the relationships and their evaluation criteria.
     *
     * @param answer The downstream answer for which relationships are to be identified and
     *               evaluated.
     * @return An ArrayList of Dependent objects derived from relationships that meet the
     * specified evaluation criteria.
     */
    private ArrayList<Dependent> findRelationshipsByDownstreamAnswer(Answer answer) {
        ArrayList<Dependent> dependents = new ArrayList<>();

        // TEXT rules that target the step this section/step answer sits in. answers.step is the
        // step's display order and r.DOWNSTREAM_STEP_ID the durable step_id, so the two are
        // bridged through steps_sections as of this respondent (the former JPQL compared
        // r.downstreamStep.id with a.stepId directly and matched nothing for any survey whose
        // step ids differ from their display orders).
        // Only a section or step answer is matched (it has no placement), so a question's answer
        // -- most of the answers there are -- needs no query at all. The rules themselves depend
        // on the survey and the step, not on the answer, so every marker in a step shares them.
        if (answer.section_question_id != null) {
            return dependents;
        }
        OffsetDateTime asOf = resolveAsOf(answer.respondentId);
        Integer surveyId = answer.surveyId;
        java.math.BigDecimal step = answer.stepId;
        List<Relationship> relationships = once(() -> textRulesOnStep(surveyId, step, asOf),
                "Relationship.textOnStep", surveyId, step, asOf);

        // Now find the upstream Answers and evaluate the relationship.
        Answer upstream;
        for (Relationship rel : relationships) {
            upstream = getUpstreamAnswerByRelationshipId(rel.id, answer.respondentId);
            // UC-002 BR-018: a removed answer fills nothing, so it gets no dependent either.
            if (upstream != null && !upstream.deleted) {
                if (rel.evaluateOperator(upstream)) {
                    dependents.add(new Dependent(answer.respondentId, upstream, answer, rel));
                }
            }
        }

        return dependents;
    }

    /**
     * The TEXT rules that target a step as a whole, by the step's display order.
     *
     * @param surveyId the survey
     * @param step     the step's display order, as {@code answers.step} holds it
     * @param asOf     the respondent's snapshot anchor
     * @return the rules in id order
     */
    private List<Relationship> textRulesOnStep(Integer surveyId, java.math.BigDecimal step, OffsetDateTime asOf) {
        String sql = "SELECT DISTINCT r.ID FROM survey.RELATIONSHIPS r "
                + "JOIN survey.STEPS_SECTIONS ss ON ss.SURVEY_ID = r.SURVEY_ID AND ss.STEP_DISPLAY_ORDER = :step "
                + "AND ss.STEP_ID = r.DOWNSTREAM_STEP_ID AND ss.EFFECTIVE_FROM <= :asOf AND ss.EFFECTIVE_TO > :asOf "
                + "WHERE r.SURVEY_ID = :surveyId AND r.DOWNSTREAM_SQ_ID IS NULL AND r.ACTION_ID = 3 "
                + "AND r.EFFECTIVE_FROM <= :asOf AND r.EFFECTIVE_TO > :asOf ORDER BY r.ID";
        Query q = entityManager.createNativeQuery(sql);
        q.setParameter("surveyId", surveyId);
        q.setParameter("step", step);
        q.setParameter("asOf", asOf);
        @SuppressWarnings("unchecked")
        List<Integer> ids = q.getResultList();
        List<Relationship> relationships = new ArrayList<>();
        for (Integer id : ids) {
            relationships.add(Relationship.findById(id));
        }
        return relationships;
    }

    /**
     * Retrieves the upstream answer based on the provided relationship ID by querying the database.
     *
     * @param answerId     The ID of the relationship used to locate the upstream answer.
     * @param respondentId The ID of the respondent whose answer is being searched.
     * @return The upstream answer matching the provided criteria, or null if no matching answer is found.
     */
    private Answer getUpstreamAnswerByRelationshipId(int answerId, int respondentId) {

        Answer answer = null;
        // A.SECTION_QUESTION_ID is the surrogate sections_questions.id and A.STEP the step's
        // display order; R.UPSTREAM_SQ_ID and R.UPSTREAM_STEP_ID are the durable ids. Both are
        // bridged through their tables as of this respondent rather than compared directly. A
        // rule that names no upstream step matches the question's answer in whichever step it is.
        String sql = "SELECT A.ID FROM survey.ANSWERS A "
                + "JOIN survey.RELATIONSHIPS R ON R.id = :answerId AND R.SURVEY_ID = A.SURVEY_ID "
                + "JOIN survey.SECTIONS_QUESTIONS SQ ON SQ.ID = A.SECTION_QUESTION_ID AND SQ.SECTIONS_QUESTION_ID = R.UPSTREAM_SQ_ID "
                + "WHERE A.RESPONDENT_ID = :respondentId "
                + "AND (R.UPSTREAM_STEP_ID IS NULL OR R.UPSTREAM_STEP_ID IN ("
                + "SELECT SS.STEP_ID FROM survey.STEPS_SECTIONS SS WHERE SS.SURVEY_ID = A.SURVEY_ID "
                + "AND SS.STEP_DISPLAY_ORDER = A.STEP AND SS.EFFECTIVE_FROM <= :asOf AND SS.EFFECTIVE_TO > :asOf)) "
                + "order by A.DISPLAY_KEY";

        Query q = entityManager.createNativeQuery(sql);
        q.setParameter("respondentId", respondentId);
        q.setParameter("answerId", answerId);
        q.setParameter("asOf", resolveAsOf(respondentId));

        @SuppressWarnings("unchecked")
        List<Object[]> rs = q.getResultList();
        for (Object record : rs) {
            // findById returns null for an unknown id; there is nothing here to catch.
            answer = Answer.findById(record);
        }
        return answer;
    }

    /**
     * Saves a dependent entity to the database. If the entity already exists in the database,
     * it is updated; otherwise, a new entity is persisted. The method verifies if a dependent
     * with the provided characteristics already exists to avoid duplication.
     *
     * @param dependent the dependent entity to be saved. This includes properties such as
     *                  respondentId, upstream, downstream, and relationship, which are used
     *                  to determine the uniqueness of the entity.
     */
    private void saveDependent(Dependent dependent) {
        saveDependent(dependent, false);
    }

    /**
     * {@link #saveDependent(Dependent)}, without the lookup for an existing row when the caller
     * knows there is none.
     *
     * @param dependent  the dependent to save
     * @param knownToBeNew true when the downstream answer was inserted by the caller, so that no
     *                     dependent of it can exist yet
     */
    private void saveDependent(Dependent dependent, boolean knownToBeNew) {

        // if this has an ID it came from the database.
        if (dependent.id != null) {
            DatabaseRetryUtil.executeWithRetry(
                () -> dependent.persistAndFlush(),
                "updating existing dependent with ID " + dependent.id
            );
            return;
        }

        // findUnique takes the first result, so "none yet" is a null; a failure here (the
        // former catch-all hid a rollback-only transaction behind one) must propagate.
        Dependent existing = knownToBeNew ? null : existingDependent(dependent);

        if (existing == null) {
            // The downstream answer has one more dependent than the scope read.
            Scope scope = Scope.current();
            if (scope != null) {
                scope.dependents.remove(List.of(dependent.respondentId, dependent.downstream.id));
            }
            // Dependent passed in is not in the database and we didn't find an existing one.
            // Save the entity passed in.
            DatabaseRetryUtil.executeWithRetry(
                () -> dependent.persistAndFlush(),
                "saving new dependent for respondent " + dependent.respondentId
            );
        }
    }

    /**
     * Deletes downstream answers based on the evaluated conditions of a given upstream answer.
     * The method recursively processes downstream relationships and determines the appropriate
     * actions (deletion or updates) for each relationship type.
     *
     * @param respondentId   The identifier of the respondent for whom the downstream answers
     *                       are being evaluated and deleted.
     * @param upstreamAnswer The upstream answer whose relationships are evaluated to determine
     *                       the impact on downstream answers.
     * @param rootAnswerId   The ID of the root answer that initiated the delete operation, used
     *                       to distinguish between recursive and initial calls.
     */
    public void deleteDownstreamAnswers(Integer respondentId, Answer upstreamAnswer, int rootAnswerId) {
        Scope scope = Scope.enter();
        try {
            deleteDownstreamAnswersInScope(respondentId, upstreamAnswer, rootAnswerId);
        } finally {
            scope.exit();
        }
    }

    private void deleteDownstreamAnswersInScope(Integer respondentId, Answer upstreamAnswer, int rootAnswerId) {

        // Find all the downstream relationships
        List<Dependent> dependents = findDependentsByUpstreamAnswer(upstreamAnswer);

        for (Dependent dependent : dependents) {
            // What type of Action do we need to take?
            switch (dependent.relationship.actionType.name) {
                case "SHOW":
                case "EXISTS":
                    if (upstreamAnswer.id == rootAnswerId) {
                        // If this is the root answer and the relationship
                        // evaluates to false then delete the answers.
                        if (!dependent.relationship.evaluateOperator(upstreamAnswer)) {
                            // Delete all downstream values;
                            deleteAnswers(dependent.downstream, rootAnswerId);
                        }
                    } else {
                        // This was passed as a recursive call
                        // The root answer is causing the delete.
                        deleteAnswers(dependent.downstream, rootAnswerId);
                    }
                    break;
                case "REPEAT":
                    // If this is the root answer then they are altering it we
                    // may have to only remove some of the downstream elements.
                    if (upstreamAnswer.id == rootAnswerId) {
                        if (RepeatSource.perItem(upstreamAnswer.question)) {
                            // UC-002 A3b / BR-012: an instance belongs to one item, so a changed
                            // selection removes the instances of the items no longer selected and
                            // leaves every other one, with its answers, where it is. None are
                            // wanted once the rule's own condition stops holding.
                            List<Integer> wanted = dependent.relationship.evaluateOperator(upstreamAnswer)
                                    ? repeatInstances(upstreamAnswer) : List.of();
                            int instance = dependent.relationship.downstreamSqId != null
                                    ? dependent.downstream.question_instance
                                    : dependent.downstream.sectionInstance;
                            if (!wanted.contains(instance)) {
                                deleteAnswers(dependent.downstream, rootAnswerId);
                            }
                        } else if (dependent.relationship.downstreamSqId != null) {
                            // UC-002 BR-017: a cleared count is zero, so every instance goes.
                            if (repeatCount(dependent.upstream) < dependent.downstream.question_instance) {
                                deleteAnswers(dependent.downstream, rootAnswerId);
                            }
                        } else {
                            // Section-based REPEAT: use sectionInstance comparison, not question_instance.
                            // The rule names the placement by durable id; its key comes from
                            // the version in effect for this respondent.
                            StepsSections downstreamSection = stepsSectionsAsOf(
                                    dependent.relationship.downstreamSsId, resolveAsOf(respondentId));
                            deleteSomeDownstreamSectionAnswers(respondentId, "",
                                    repeatCount(upstreamAnswer), downstreamSection.getKey(), rootAnswerId);
                        }
                    } else {
                        // If it is not the root answer it is being deleted upstream
                        // and we will have to remove all elements.
                        deleteAnswers(dependent.downstream, rootAnswerId);
                    }
                    break;
                case "TEXT":
                    dependent.deleted = true;
                    dependent.persistAndFlush();
                    break;
            }
        }
    }

    /**
     * The repeat count an answer gives when the rules are recalculated after it changed (UC-002
     * A3, BR-017): its number, or zero when it is unanswered, as after the respondent cleared it.
     *
     * @param upstream the answer holding the count
     * @return the count, zero for no answer
     */
    static int repeatCount(Answer upstream) {
        String text = upstream.getTextValue();
        return text == null || text.isBlank() ? 0 : Integer.parseInt(text.trim());
    }

    /**
     * Deletes specific downstream section answers based on the provided criteria.
     *
     * @param respondentId  the unique identifier of the respondent
     * @param upstreamKey   the key associated with the upstream section
     * @param instances     the maximum number of section instances to retain
     * @param downstreamKey the key associated with the downstream section
     * @param rootAnswerId  the identifier for the root answer to associate deletions
     */
    private void deleteSomeDownstreamSectionAnswers(Integer respondentId, String upstreamKey, Integer instances,
                                                    DisplayKey downstreamKey, int rootAnswerId) {
        List<Answer> relationships = Answer.findByAnswerQueryString(respondentId, downstreamKey.getSectionQueryString());
        for (Answer answer : relationships) {
            // A count's instances are 1 to N (UC-002 BR-012): keep those, remove the ones above.
            if (answer.sectionInstance > instances) {
                deleteAnswers(answer, rootAnswerId);
            }
        }
    }

    /**
     * Deletes answers recursively, including downstream answers and handling
     * specific types of answers (question, section, or step).
     *
     * @param deletableAnswer The answer object to be deleted, containing details required
     *                        for identifying and processing the deletion.
     * @param rootAnswerId    The identifier of the root answer associated with the
     *                        hierarchical deletion process.
     */
    private void deleteAnswers(Answer deletableAnswer, int rootAnswerId) {
        // Recursive function.
        deleteDownstreamAnswers(deletableAnswer.respondentId, deletableAnswer, rootAnswerId);
        // Is this a question, section or step?
        if (deletableAnswer.getKey().getQuestion() != 0) {
            // question we will remove it at the end of this section.
        } else if (deletableAnswer.getKey().getSection() != 0) {
            deleteSectionAnswers(deletableAnswer, rootAnswerId);
        } else if (deletableAnswer.getKey().getStep() != 0) {
            deleteStepAnswers(deletableAnswer, rootAnswerId);
        }

        markAnswerAndDependentsAsDeleted(deletableAnswer);
        rewriteTextsReading(deletableAnswer);
    }

    /**
     * Rewrites the display text of every answer that is still there and reads the given, just
     * removed answer through a Text rule (UC-002 BR-018): the removed answer no longer fills its
     * token, so the text falls back to what another rule supplies or to the placeholder's default.
     * Without this the text kept the removed answer's value until something else happened to
     * rebuild it (#253).
     *
     * @param removed the answer that was just marked deleted
     */
    private void rewriteTextsReading(Answer removed) {
        Set<Integer> rewritten = new HashSet<>();
        for (Dependent dependent : findDependentsByUpstreamAnswer(removed)) {
            Answer downstream = dependent.downstream;
            if (!"TEXT".equals(dependent.relationship.actionType.name) || downstream == null
                    || downstream.deleted || !rewritten.add(downstream.id)) {
                continue;
            }
            buildDisplayText(downstream);
            downstream.persistAndFlush();
        }
    }

    /**
     * Marks the provided answer and all its dependent entities as deleted.
     * Sets the `deleted` flag to true for the given answer and its dependents,
     * and persists the changes to the database.
     *
     * @param answer the answer entity to be marked as deleted, along with its dependents
     */
    private void markAnswerAndDependentsAsDeleted(Answer answer) {

        answer.deleted = true;
        answer.persistAndFlush();

        List<Dependent> deps = dependentsOf(answer.respondentId, answer.id);
        for (Dependent dependent : deps) {
            dependent.deleted = true;
            dependent.persistAndFlush();
        }
    }

    /**
     * Deletes all answers within a specific section based on the provided upstream answer
     * and the root answer identifier. It fetches relevant answers by section query string
     * and processes each to remove associated downstream answers.
     *
     * @param upstreamAnswer The upstream Answer object containing the respondent ID and section query string.
     * @param rootAnswerId   The ID of the root answer associated with the answer section being deleted.
     */
    private void deleteSectionAnswers(Answer upstreamAnswer, int rootAnswerId) {
        List<Answer> answers = Answer.findByAnswerQueryString(upstreamAnswer.respondentId, upstreamAnswer.getKey().getSectionQueryString());
        for (Answer answer : answers) {
            deleteDownstreamAnswers(answer.respondentId, answer, rootAnswerId);
        }
    }

    /**
     * Deletes all step answers associated with the given upstream answer and root answer ID.
     * Iterates through the list of matching answers based on the keys derived from the upstream answer
     * and performs recursive deletion of downstream answers.
     *
     * @param upstreamAnswer The Answer object representing the upstream answer.
     * @param rootAnswerId   The ID of the root answer to maintain deletion context.
     */
    private void deleteStepAnswers(Answer upstreamAnswer, int rootAnswerId) {
        List<Answer> answers = Answer.findByAnswerQueryString(upstreamAnswer.respondentId, upstreamAnswer.getKey().getStepQueryString());
        for (Answer answer : answers) {
            deleteDownstreamAnswers(answer.respondentId, answer, rootAnswerId);
        }
    }

    /**
     * Checks if all relationships associated with the given relationship object are satisfied
     * based on the provided answer and updates the dependents map with relevant dependency information.
     * <p>
     * Relationships could be associated with downstream questions, sections, or steps.
     * The method evaluates whether the conditions of these relationships are met.
     *
     * @param relationship The relationship object to check for satisfaction.
     * @param answer       The answer object used for evaluating the relationship conditions.
     * @param dependents   A map of dependents to be updated with any dependencies found during evaluation.
     *                     Keys are relationship IDs, and values are Dependent objects containing the dependency data.
     * @return {@code true} if all relationships are satisfied; {@code false} otherwise.
     */
    private boolean allRelationshipsSatisfide(Relationship relationship, Answer answer,
                                              HashMap<Integer, Dependent> dependents) {

        Log.info("All relationships satisfide?");
        // Question or Section Step? The sibling-rule lookups compare durable ids with the
        // relationship's own columns, so no endpoint row is resolved here.
        if (relationship.downstreamSqId != null) {
            // Questions
            OffsetDateTime asOf = resolveAsOf(answer.respondentId);
            List<Relationship> relationships = once(() -> Relationship.findByDownstream_SQ_ID(relationship.surveyId, relationship.downstreamSqId, asOf),
                    "Relationship.byDownstreamSq", relationship.surveyId, relationship.downstreamSqId, asOf);
            for (Relationship r : relationships) {
                // Find all upstreamAnswers for this relationship
                Answer upstreamAnswer = getUpstreamAnswer(r, answer);
                if (!r.evaluateOperator(upstreamAnswer)) {
                    Log.info("relationships " + r.id + " not satisfied.");
                    return false;
                }
                dependents.put(r.id, new Dependent(answer.respondentId, upstreamAnswer, null, r));
            }
        } else if (relationship.downstreamSsId != null) {
            // Section
            Integer stepId = upstreamDurableStepId(relationship, answer);
            OffsetDateTime asOf = resolveAsOf(answer.respondentId);
            List<Relationship> relationships = stepId == null ? List.of()
                    : once(() -> Relationship.findByDownstream_SS_ID(relationship.surveyId, relationship.downstreamSsId, stepId, asOf),
                    "Relationship.byDownstreamSs", relationship.surveyId, relationship.downstreamSsId, stepId, asOf);
            for (Relationship r : relationships) {
                Answer upstreamAnswer = getUpstreamAnswer(r, answer);
                if (!r.evaluateOperator(upstreamAnswer)) {
                    Log.info("relationships " + r.id + " not satisfied.");
                    return false;
                }
                dependents.put(r.id, new Dependent(answer.respondentId, upstreamAnswer, null, r));
            }
        } else {
            // Step
            Integer stepId = upstreamDurableStepId(relationship, answer);
            OffsetDateTime asOf = resolveAsOf(answer.respondentId);
            List<Relationship> relationships = stepId == null ? List.of()
                    : once(() -> Relationship.findByDownstream_Step_ID(relationship.surveyId, relationship.downstreamStepId, stepId, asOf),
                    "Relationship.byDownstreamStep", relationship.surveyId, relationship.downstreamStepId, stepId, asOf);
            for (Relationship r : relationships) {
                if (!r.evaluateOperator(answer)) {
                    Log.info("relationships " + r.id + " not satisfied.");
                    return false;
                }
                dependents.put(r.id, new Dependent(answer.respondentId, answer, null, r));
            }
        }
        Log.info("All relationships satisfied = true");
        return true;
    }

    /**
     * The durable step id the sibling-rule lookups in {@link #allRelationshipsSatisfide} key on:
     * the rule's own upstream step when it names one, else the step the triggering answer sits
     * in -- whose {@code stepId} is a display order and has to be resolved (see
     * {@link #getDurableStepId}). Both branches used to be passed as if they were the same id
     * space, which only held for surveys whose step ids equal their display orders.
     */
    private Integer upstreamDurableStepId(Relationship relationship, Answer answer) {
        if (relationship.upstreamStepId != null) {
            return relationship.upstreamStepId;
        }
        return getDurableStepId(relationship.surveyId, answer.stepId.intValue(), answer.respondentId);
    }

    /**
     * Retrieves the upstream answer for a given relationship and answer.
     *
     * @param r The relationship object used to specify the context for finding the upstream answer.
     * @param a The answer object containing the details required for parameter binding in the query.
     * @return The upstream answer if found, or null if no answer is associated with the provided relationship and answer.
     */
    private Answer getUpstreamAnswer(Relationship r, Answer a) {

        // r.UPSTREAM_SQ_ID and sq.QUESTION_ID are now durable ids (Kimball Type 2 SCD
        // retarget) — join on sq.SECTIONS_QUESTION_ID / q.QUESTION_ID, not the surrogate
        // sq.id/q.ID. q.ID = a.QUESTION_ID is unaffected — both are surrogate ids (answers
        // pin the exact surrogate row). EFFECTIVE_FROM/EFFECTIVE_TO guards snapshot-anchor
        // the resolution to this respondent's firstAccessDt.
        String sql = "SELECT a.ID FROM survey.RELATIONSHIPS r join survey.SECTIONS_QUESTIONS sq on r.UPSTREAM_SQ_ID = sq.SECTIONS_QUESTION_ID "
                + "join survey.QUESTIONS q on sq.QUESTION_ID = q.QUESTION_ID left join survey.ANSWERS a on q.ID = a.QUESTION_ID  "
                + "WHERE a.deleted = false and a.RESPONDENT_ID = :respondentId and r.id = :relationshipId "
                + "and a.step = :stepId and a.STEP_INSTANCE = :stepInstance and a.section = :sectionId "
                + "and a.SECTION_INSTANCE = :sectionInstance "
                + "and sq.EFFECTIVE_FROM <= :asOf and sq.EFFECTIVE_TO > :asOf "
                + "and q.EFFECTIVE_FROM <= :asOf and q.EFFECTIVE_TO > :asOf "
                + "and r.EFFECTIVE_FROM <= :asOf and r.EFFECTIVE_TO > :asOf "
                + "order by a.display_key";
        Query q = entityManager.createNativeQuery(sql);
        q.setParameter("relationshipId", r.id);
        q.setParameter("respondentId", a.respondentId);
        q.setParameter("stepId", a.stepId);
        q.setParameter("stepInstance", a.stepInstance);
        q.setParameter("sectionId", a.sectionId);
        q.setParameter("sectionInstance", a.sectionInstance);
        q.setParameter("asOf", resolveAsOf(a.respondentId));

        @SuppressWarnings("unchecked")
        List<Object[]> rs = q.getResultList();
        Integer id;
        Answer answer = null;
        for (Object record : rs) {
            id = (Integer) record;
            // find returns null for an unknown id; there is nothing here to catch.
            answer = entityManager.find(Answer.class, id);
        }
        return answer;
    }


    /**
     * Retrieves a map of key-value pairs based on the provided Answer object.
     * Combines step, section, and question key-value pairs into a single TreeMap.
     *
     * @param answer the Answer object used to extract key-value pairs
     * @return a TreeMap containing the combined key-value pairs from step, section, and question
     */
    private TokenValues getValuesMap(Answer answer) {

        TokenValues values = getStepKeyValues(answer);
        values.putAll(getSectionKeyValues(answer));
        values.putAll(getQuestionKeyValues(answer));

        return values;
    }

    /**
     * Retrieves a sorted map of step key-value pairs associated with a given answer.
     *
     * @param answer the answer object containing the key and respondent details to fetch the step key-value pairs
     * @return a TreeMap containing the key-value pairs for the specified step, sorted by keys
     */
    private TokenValues getStepKeyValues(Answer answer) {
        DisplayKey key = new DisplayKey(answer.getKey().getStepString());

        int stepID = getAnswerIdByDisplayKey(answer.respondentId, key.getValue());
        return getKeyValues(answer.respondentId, stepID);
    }

    /**
     * Retrieves a TreeMap containing key-value pairs representing section information
     * based on the given answer and its associated display key.
     *
     * @param answer the Answer object containing the respondent information and display key
     * @return a TreeMap with keys and values representing the section data
     */
    private TokenValues getSectionKeyValues(Answer answer) {
        DisplayKey key = new DisplayKey(answer.getDisplayKey());
        key.setQuestionInstance(0);
        key.setQuestion(0);
        int sectionId = getAnswerIdByDisplayKey(answer.respondentId, key.getValue());
        return getKeyValues(answer.respondentId, sectionId);
    }

    /**
     * Retrieves a TreeMap containing key-value pairs associated with a question,
     * based on the given Answer object.
     *
     * @param answer The Answer object containing the respondent ID and answer ID
     *               to be used for retrieving the key-value pairs.
     * @return A TreeMap where the keys and values correspond to data derived
     * from the provided Answer object.
     */
    private TokenValues getQuestionKeyValues(Answer answer) {
        return getKeyValues(answer.respondentId, answer.id);
    }

    /**
     * Retrieves the ID of an answer based on the given respondent ID and display key.
     *
     * @param respondentId the unique identifier of the respondent
     * @param displaykey   the display key associated with the answer
     * @return the ID of the answer if found, or 0 if no matching answer is found
     */
    private int getAnswerIdByDisplayKey(int respondentId, String displaykey) {
        Answer a = answerByKey(respondentId, displaykey);
        if (a != null) {
            return a.id;
        } else {
            return 0;
        }
    }

    /**
     * Retrieves a mapping of key-value pairs for dependents associated with a given
     * respondent and downstream ID. The method processes dependents to extract
     * relationship tokens and values based on question types and upstream configurations.
     *
     * @param respondentId The ID of the respondent for whom the dependents are being retrieved.
     * @param downstreamId The ID associated with the downstream to filter dependents.
     * @return A TreeMap containing key-value pairs where keys are relationship tokens and
     * values are derived based on dependent configurations and upstream data.
     */
    private TokenValues getKeyValues(int respondentId, int downstreamId) {

        TokenValues values = new TokenValues();
        try {
            List<Dependent> dependents = dependentsOf(respondentId, downstreamId);
            String language = currentContentLanguage(respondentId);
            for (Dependent dependent : dependents) {
                String key = dependent.relationship.token;
                if (key == null || key.isEmpty()) {
                    continue;
                }
                // UC-002 BR-018: an answer a rule removed fills no token. It keeps its value
                // (BR-007 restores it with the answer), so the value alone cannot tell.
                if (dependent.upstream != null && dependent.upstream.deleted) {
                    continue;
                }
                // UC-002 BR-013: inside an instance built from a selected item, the slot holds
                // that item's text. It outranks the rule's constant, which is the same for every
                // instance.
                SelectItem item = repeatedItem(dependent);
                if (item != null && item.displayText != null && !item.displayText.isBlank()) {
                    values.base().put(key, item.displayText);
                    values.sources().remove(key);
                    values.items().put(key, item);
                    continue;
                }
                // What can go in the slot, and whether it is the rule's authored prose or the
                // respondent's own answer, is decided from the question the rule reads (see
                // TokenSource).
                TokenSource.Fill fill = dependent.upstream == null
                        ? TokenSource.fill(dependent.relationship, null, null, language)
                        : TokenSource.fill(dependent.relationship, dependent.upstream.question,
                                dependent.upstream.getTextValue(), language);
                if (fill == null) {
                    // This rule has nothing to put in the slot -- but several rules may fill one
                    // token (the Family History Survey fills {S1} from fifteen places), so leave
                    // what another one supplied. Only when no rule fills it does replaceTokens fall
                    // back to the placeholder's default.
                    continue;
                }
                values.base().put(key, fill.value());
                values.items().remove(key);
                if (fill.fromRule()) {
                    // Authored prose the respondent reads, so it is translatable; the respondent's
                    // own text is not, and must not keep an earlier rule's translation.
                    values.sources().put(key, dependent.relationship);
                } else {
                    values.sources().remove(key);
                }
            }
        } catch (RuntimeException e) {
            // A failure here (a PersistenceException, say) has already marked the transaction
            // rollback-only; returning a partial map would let the request finish as if the
            // answer had been saved. Log it and let it surface.
            Log.warn("Error getting dependents with downstream id " + downstreamId + " for respondent " + respondentId, e);
            throw e;
        }
        return values;
    }

    /**
     * Builds and returns a list of navigation items based on answers retrieved
     * for a given respondent from the database.
     * <p>
     * The method queries the database to retrieve answers associated with
     * a specific respondent ID and constructs navigation items. It sets up
     * the references to the previous and next navigation paths for each item.
     *
     * @param respondentId The ID of the respondent whose navigation items
     *                     are to be built.
     * @return A list of NavigationItem objects representing the navigation paths
     * for the specified respondent.
     */
    private ArrayList<NavigationItem> buildNavItems(int respondentId) {

        // The local rendering when this answer was drawn in the language now in force, the base
        // one otherwise. After relocalize the two always agree; the CASE is what keeps the
        // navigation honest in between, and on a respondent whose answers predate a language.
        String pathSQL = "SELECT CASE WHEN a.display_language = :language THEN a.display_text_local"
                + " ELSE a.display_text END, a.display_key" + " FROM survey.answers a" + " WHERE a.deleted = false"
                + " AND a.respondent_id = :respondentId" + " AND a.question_id is null" + " AND a.section != 0"
                + " ORDER BY a.display_key";

        ArrayList<NavigationItem> paths = new ArrayList<>();

        Query q = entityManager.createNativeQuery(pathSQL);
        q.setParameter("respondentId", respondentId);
        q.setParameter("language", currentContentLanguage(respondentId));

        @SuppressWarnings("unchecked")
        List<Object[]> rs = q.getResultList();

        NavigationItem navItem;
        String name;
        String path;
        String next;
        String previous = null;
        for (Object[] record : rs) {
            name = (String) record[0];
            path = (String) record[1];

            navItem = new NavigationItem(name, false, path, null, previous);
            paths.add(navItem);
            previous = path;
        }

        // Set the next paths
        next = null;
        for (int i = paths.size() - 1; i > -1; i--) {
            navItem = paths.get(i);
            navItem.setNext(next);
            next = navItem.getPath();
        }
        return paths;

    }

    /**
     * Removes all deleted dependents and answers associated with the given respondent ID
     * from the database. This method executes two database queries to permanently delete
     * the entries marked as deleted for the specified respondent.
     *
     * @param respondentId the ID of the respondent whose deleted dependents and answers
     *                     should be purged from the database
     */
    @Transactional
    public void removeDeleted(Integer respondentId) {
        // this function will purge the deleted answers.
        // A dependent goes with either of its answers, whatever its own flag says: the second
        // statement deletes those answers, and a dependent left pointing at one makes it fail and
        // the respondent unable to finish (#253). UC-002 BR-018 keeps such a dependent from
        // being live, but a respondent who was already under way when that rule arrived may
        // still have one.
        Query purgeDeleted = entityManager.createNativeQuery("DELETE FROM survey.dependents d where d.respondent_id = :respondentId"
                + " and (d.deleted = true or exists (select 1 from survey.answers a where a.deleted = true"
                + " and a.respondent_id = :respondentId and a.id in (d.upstream_id, d.downstream_id)))");
        purgeDeleted.setParameter("respondentId", respondentId);
        purgeDeleted.executeUpdate();

        purgeDeleted = entityManager.createNativeQuery("DELETE FROM survey.answers a WHERE a.deleted = true and a.respondent_id = :respondentId");
        purgeDeleted.setParameter("respondentId", respondentId);
        purgeDeleted.executeUpdate();
    }
}
