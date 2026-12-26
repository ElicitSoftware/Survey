/*
 * The videos of docs/videos/tutorial_scripts.md, one function each: what the pointer and the keys
 * do while each line of the narration is spoken. A video's number is its section in that file.
 *
 * Every video has a respondent of its own, with an access code of its own, so the videos can be
 * recorded in any order and again. A video that begins part-way through the survey has its
 * respondent answer the earlier pages off camera first (respondent.mjs).
 */
import { SURVEY_URL, enter, answerPage, respond, closeDialogs } from './respondent.mjs';

export const BASE = SURVEY_URL;
/** The survey's address: its path, as the survey's author set it. */
export const PATH = process.env.SURVEY_PATH || 'census-household-survey';
/**
 * The access code of each video's respondent: eight characters drawn afresh for every take, so a
 * video can be recorded again without a respondent of an earlier take in its way.
 */
const LETTERS = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
const code = () => Array.from({ length: 8 }, () => LETTERS[Math.floor(Math.random() * LETTERS.length)]).join('');
export const CODES = { 1: code(), 2: code(), 3: code(), 4: code(), 5: code(), 6: code() };
/** The respondent of the series, where her answers are given off camera. */
const MARIA = { seed: 1, name: 'Maria Lopez', age: 38, cars: ['Honda Civic'], people: ['Ana Lopez'], email: 'maria.lopez@example.org' };

// ---- Finding things on Survey's screens ---------------------------------------------------------------

export function ui(t) {
  const page = () => t.page;
  const u = {
    id: (id) => page().locator(`[id="${id}"]`),
    code: () => page().locator('[id="login-access-code-field"] input'),
    login: () => page().locator('[id="login-button"]'),
    next: () => page().locator('[id="section-next-button"]'),
    previous: () => page().locator('[id="section-previous-button"]'),
    nav: (text) => page().locator('vaadin-side-nav-item:visible').filter({ hasText: text }).first(),
    /** A question of the page, by the beginning of its wording. */
    question: (text) => page().locator('.elicit-input-field').filter({
      has: page().locator(`:scope > label:text-matches("^${text}")`),
    }).first(),
    input: (text) => u.question(text).locator('input, textarea').first(),
    /** One choice of a question: a radio button or a checkbox of a group. */
    choice: (text) => page().locator('vaadin-radio-button:visible, vaadin-checkbox:visible')
      .filter({ hasText: text }).first().locator('label').first(),
    option: (text) => page().locator('vaadin-combo-box-item:visible, vaadin-multi-select-combo-box-item:visible, vaadin-select-item:visible')
      .filter({ hasText: new RegExp(`^\\s*${text}`) }).first(),
    note: (text) => page().locator('vaadin-notification-card').filter({ hasText: text }).first(),

    /** Clicks a question's field and types its answer; Tab sends it. */
    async write(text, value, ms = 600) {
      const input = u.input(text);
      await t.clickOn(input, ms);
      // A message that comes or goes above the field moves it from under the pointer.
      for (let tries = 0; !(await input.evaluate((el) => el === document.activeElement)); tries++) {
        if (tries > 2) throw new Error(`could not put the cursor in "${text}"`);
        await t.clickOn(input, 300);
      }
      await page().keyboard.press('ControlOrMeta+a');
      await t.type(String(value));
      await t.press('Tab');
      await t.settle(0.3);
    },
    /** Opens a drop-down question and chooses one of its values. */
    async pick(text, value, ms = 600) {
      await t.clickOn(u.input(text), ms);
      await u.option(value).waitFor({ timeout: 8000 });
      await t.clickOn(u.option(value), 500);
    },
    /** Chooses Next and waits for the page that follows. */
    async forward(ms = 700) {
      const before = await page().locator('.elicit-input-field').first().getAttribute('id').catch(() => null);
      await t.clickOn(u.next(), ms);
      const moved = () => page().waitForFunction((id) => {
        const first = document.querySelector('.elicit-input-field');
        return !document.location.pathname.endsWith('/section') || (first && first.id !== id);
      }, before, { timeout: 4000 }).then(() => true, () => false);
      // A click that lands while the page is still taking in the last answer is lost.
      for (let tries = 0; !(await moved()); tries++) {
        if (tries > 2) throw new Error('Next did not leave the page');
        await t.click();
      }
      await t.settle(0.4);
    },
    /** Notifications stand over the page for a few seconds; a take that follows waits them out. */
    async quiet() {
      await page().locator('vaadin-notification-card').first().waitFor({ state: 'detached', timeout: 12000 }).catch(() => {});
    },
  };
  return u;
}

/** The login page of the survey, off camera. */
async function loginPage(t) {
  await t.context.clearCookies();
  await t.goto(`${BASE}/${PATH}`);
  await t.page.locator('[id="login-access-code-field"] input').waitFor();
}

export const VIDEOS = {};

// ---- 1. Open your survey ------------------------------------------------------------------------------

VIDEOS[1] = async (t) => {
  const u = ui(t);
  await loginPage(t);
  await t.begin(1);
  await t.hold(0.6);

  await t.say(1);
  await t.glide(t.page.getByText('Enter an access code').first(), 900, [0.5, 0.5]);
  await t.rest(0.3);

  await t.say(2);
  await t.clickOn(u.code(), 800);
  await t.until(2.2);
  await t.type(CODES[1], 0.14);
  await t.rest(0.3);

  await t.say(3);
  await t.glide(u.code(), 600, [0.8, 0.5]);
  await t.rest(0.3);

  await t.say(4);
  await t.clickOn(u.login(), 700);
  await t.page.waitForURL(/\/section/);
  await t.settle(0.8);
  await t.rest(0.3);

  await t.say(5);
  await t.glide(t.page.locator('h1, h2').first(), 800, [0.3, 0.5]);
  await t.until(2.6);
  await t.glide(t.page.locator('vaadin-checkbox.elicit-input-field').first(), 900, [0.1, 0.5]);
  await t.rest(0.3);

  await t.say(6);
  await t.clickOn(t.page.locator('vaadin-checkbox.elicit-input-field label').first(), 600, [0.02, 0.5]);
  await t.until(1.6);
  await u.forward(700);
  await t.rest(0.8);
  await t.end();
};

// ---- 2. Answer the questions --------------------------------------------------------------------------

VIDEOS[2] = async (t) => {
  const u = ui(t);
  const state = { choices: 0, cars: 0, people: 0 };
  await t.context.clearCookies();
  await enter(t.page, CODES[2]);
  await answerPage(t.page, MARIA, state);
  await t.page.locator('[id="section-next-button"]').click();
  await u.question('What is your full name').waitFor();
  await t.idle();
  await t.begin(2);
  await t.hold(0.6);

  await t.say(1);
  await t.glide(u.question('What is your full name'), 800, [0.5, 0.3]);
  await t.until(2.4);
  await t.glide(u.next(), 900);
  await t.rest(0.3);

  await t.say(2);
  await t.until(2.4);
  await t.click();
  await t.settle(0.6);
  await t.glide(u.question('What is your full name'), 800, [0.6, 0.85]);
  await t.rest(0.3);
  await t.look('required');

  await t.say(3);
  await u.write('What is your full name', 'Maria Lopez');
  await u.write('How old are you', '38', 500);
  await t.clickOn(u.choice('Female'), 600);
  await u.pick('What is your marital status', 'Married');
  await t.rest(0.3);

  await t.say(4);
  await u.quiet();
  await u.forward(700);
  await t.rest(0.3);
  await t.look('page3');

  await t.say(5);
  await t.until(2.4);
  await t.clickOn(u.choice('Some other race or origin'), 800);
  await t.settle(0.5);
  await t.glide(u.question('Which other race or origin'), 700, [0.5, 0.6]);
  await t.rest(0.3);
  await t.look('follow-up');

  await t.say(6);
  await t.clickOn(u.input('Which languages are spoken'), 800);
  await t.clickOn(u.option('Spanish'), 600);
  await t.clickOn(u.option('Arabic'), 500);
  await t.press('Escape');
  await u.forward(700);
  await t.rest(0.3);
  await t.look('language-page');

  await t.say(7);
  // The pages between here and the household: answered at a walking pace, without a word each.
  for (let pages = 0; pages < 12; pages++) {
    if (await u.question('Not counting yourself').count()) break;
    await answerOnCamera(t, u);
    await u.forward(600);
  }
  await t.rest(0.3);
  await t.look('household');

  await t.say(8);
  await u.write('Not counting yourself', '1');
  await u.question('What is the name of person 1').waitFor({ timeout: 8000 });
  await u.write('What is the name of person 1', 'Ana');
  await t.until(4.2);
  await u.forward(700);
  await t.glide(u.question('How old is Ana'), 700, [0.5, 0.2]);
  await t.rest(0.3);
  await t.look('ana');

  await t.say(9);
  await t.glide(u.previous(), 900);
  await t.rest(0.8);
  await t.end();
};

/** Answers the page that is open the way a respondent would, briefly: the pages nobody narrates. */
async function answerOnCamera(t, u) {
  const first = t.page.locator('.elicit-input-field').first();
  const label = (await first.locator(':scope > label').innerText().catch(() => '')).trim();
  if (/about how many people/.test(label)) {
    await t.clickOn(first.locator('input').first(), 500);
    await t.type('2');
    await t.press('Tab');
  } else if (/owned or rented/.test(label)) {
    await t.clickOn(u.choice('Owned by you'), 500);
  } else if (/cars, vans or trucks/.test(label)) {
    await t.clickOn(first.locator('input').first(), 500);
    await t.type('0');
    await t.press('Tab');
  } else {
    await answerPage(t.page, MARIA, { choices: 0, cars: 0, people: 0 });
    await t.settle(0.3);
  }
}

// ---- 3. Stop and come back later ----------------------------------------------------------------------

VIDEOS[3] = async (t) => {
  const u = ui(t);
  await t.context.clearCookies();
  await respond(t.page, CODES[3], MARIA, { pages: 4 });
  await t.idle();
  await t.begin(3);
  await t.hold(0.6);

  await t.say(1);
  await t.glide(t.page.locator('.elicit-input-field').first(), 800, [0.5, 0.5]);
  await t.rest(0.3);

  await t.say(2);
  await t.glide(u.nav('Logout'), 900);
  await t.until(1.8);
  await t.click();
  await u.code().waitFor();
  await t.settle(0.6);
  await t.rest(0.3);

  await t.say(3);
  await t.clickOn(u.code(), 800);
  await t.type(CODES[3], 0.12);
  await t.rest(0.2);
  await t.clickOn(u.login(), 600);
  await t.page.waitForURL(/\/section/);
  await t.settle(0.8);

  await t.say(4);
  await t.glide(t.page.locator('vaadin-checkbox.elicit-input-field').first(), 900, [0.1, 0.5]);
  await t.rest(0.3);
  await t.look('first-page');

  await t.say(5);
  await u.forward(800);
  await t.glide(u.question('What is your full name'), 700, [0.6, 0.6]);
  await t.until(3.2);
  await u.forward(800);
  await t.rest(0.8);
  await t.end();
};

// ---- 4. Review and finish -----------------------------------------------------------------------------

VIDEOS[4] = async (t) => {
  const u = ui(t);
  await t.context.clearCookies();
  await respond(t.page, CODES[4], MARIA, { finish: false });
  await t.page.waitForURL(/\/review/);
  await t.idle();
  await t.page.waitForTimeout(600);
  await t.begin(4);
  await t.hold(0.6);

  await t.say(1);
  await t.glide(t.page.locator('h4').first(), 900, [0.5, 0.5]);
  await t.until(2.6);
  await t.glide(t.page.locator('h4').nth(1), 900, [0.5, 2.2]);
  await t.rest(0.3);

  await t.say(2);
  await t.wheel(700, 2600);
  await t.rest(0.2);

  await t.say(3);
  await t.scrollTo(u.id('review-finish-button'), 620, 1400);
  await t.glide(u.id('review-previous-button'), 800);
  await t.rest(0.3);
  await t.look('foot');

  await t.say(4);
  await t.glide(u.id('review-finish-button'), 800);
  await t.until(3.0);
  await t.click();
  await t.page.waitForURL(/\/report/);
  await t.settle(1.0);
  await t.rest(0.3);

  await t.say(5);
  await t.glide(t.page.getByText('Summary of your answers').first(), 900);
  await t.rest(0.8);
  await t.end();
};

// ---- 5. Your report -----------------------------------------------------------------------------------

VIDEOS[5] = async (t) => {
  const u = ui(t);
  await t.context.clearCookies();
  await respond(t.page, CODES[5], MARIA);
  await t.page.waitForURL(/\/report/);
  await t.idle();
  await t.page.waitForTimeout(1200);
  await t.begin(5);
  await t.hold(0.6);

  await t.say(1);
  await t.glide(t.page.getByText('Summary of your answers').first(), 900);
  await t.rest(0.3);

  await t.say(2);
  await t.glide(t.page.getByText('Your name').first(), 800);
  await t.glide(t.page.getByText('Languages spoken').first(), 1400);
  await t.glide(t.page.getByText('Is this home owned or rented?').first(), 1200);
  await t.rest(0.3);

  await t.say(3);
  await t.glide(u.id('report-generate-pdf-button'), 900);
  await t.until(1.8);
  // The PDF opens in a tab of its own; the picture stays on the report.
  const opened = t.context.waitForEvent('page', { timeout: 15000 }).catch(() => null);
  const saved = t.page.waitForEvent('download', { timeout: 15000 }).then((d) => d.cancel()).catch(() => {});
  await t.click();
  const tab = await opened;
  await saved;
  if (tab) await tab.close().catch(() => {});
  await t.rest(0.3);

  await t.say(4);
  await t.clickOn(u.nav('Logout'), 900);
  await u.code().waitFor();
  await t.settle(0.5);
  await t.clickOn(u.code(), 700);
  await t.type(CODES[5], 0.1);
  await t.clickOn(u.login(), 600);
  await t.page.waitForURL(/\/report/);
  await t.settle(1.0);
  await t.rest(0.3);
  await t.look('again');

  await t.say(5);
  await t.glide(t.page.getByText('Summary of your answers').first(), 900, [0.5, 2.5]);
  await t.rest(0.8);
  await t.end();
};

// ---- 6. In your language ------------------------------------------------------------------------------

VIDEOS[6] = async (t) => {
  const u = ui(t);
  const choose = async (selector, language, ms = 800) => {
    await t.clickOn(u.id(selector), ms);
    await u.option(language).waitFor({ timeout: 8000 });
    await t.clickOn(u.option(language), 600);
    await t.page.waitForLoadState('networkidle').catch(() => {});
    await t.settle(0.8);
  };
  await loginPage(t);
  await t.begin(6);
  await t.hold(0.6);

  await t.say(1);
  await t.glide(u.id('login-language-switcher'), 900);
  await t.until(3.4);
  await t.glide(u.id('language-switcher'), 1000);
  await t.rest(0.3);

  await t.say(2);
  await choose('login-language-switcher', 'Español', 900);
  await t.rest(0.3);

  await t.say(3);
  await t.glide(u.code(), 800, [0.5, -0.6]);
  await t.glide(u.login(), 900);
  await t.rest(0.3);
  await t.look('spanish');

  await t.say(4);
  await choose('language-switcher', 'العربية', 900);
  await t.rest(0.3);
  await t.look('arabic');

  await t.say(5);
  await t.clickOn(u.code(), 800);
  await t.type(CODES[6], 0.1);
  await t.clickOn(u.login(), 600);
  await t.page.waitForURL(/\/section/);
  await t.settle(0.8);
  await t.glide(u.next(), 900);
  await t.until(5.0);
  await t.glide(t.page.locator('h1, h2').first(), 1000, [0.6, 0.5]);
  await t.rest(0.3);
  await t.look('arabic-survey');

  await t.say(6);
  await choose('language-switcher', 'English', 900);
  await t.rest(0.8);
  await t.end();
};
