/*
 * Answers the Census Household Survey as a respondent, off camera, so that a video which needs
 * people in progress or finished has them. It reads each page's questions and answers by kind;
 * the wording it looks for is that sample's.
 */
export const SURVEY_URL = (process.env.SURVEY_URL || 'http://localhost:8080').replace(/\/+$/, '');

const idle = async (page) => {
  await page.waitForFunction(() => {
    const clients = window.Vaadin && window.Vaadin.Flow && window.Vaadin.Flow.clients;
    return !clients || Object.values(clients).every((c) => !c.isActive || !c.isActive());
  }, null, { timeout: 30000 }).catch(() => {});
  await page.waitForTimeout(300);
};

/** The questions of the page that have no answer yet. */
const open = (page) => page.locator('.elicit-input-field').evaluateAll((els) => els.map((e) => ({
  tag: e.tagName.toLowerCase(),
  id: e.id,
  label: (e.querySelector(':scope > label')?.textContent || '').trim(),
  options: e.querySelectorAll('vaadin-radio-button, vaadin-checkbox').length,
  answered: e.tagName === 'VAADIN-CHECKBOX' ? e.checked : !(e.value == null || e.value === '' || String(e.value) === '[]'
    || (Array.isArray(e.value) && !e.value.length) || (Array.isArray(e.selectedItems) && e.tagName.includes('MULTI') && !e.selectedItems.length)),
})).filter((f) => !f.answered));

/**
 * A person's answers. `who` gives name, age, cars (a list), people (names), email; `seed` varies
 * the choices among respondents.
 */
async function answer(page, f, who, state) {
  const el = page.locator(`[id="${f.id}"]`);
  const type = async (text) => { await el.locator('input, textarea').first().fill(String(text)); await page.keyboard.press('Tab'); };
  const nth = () => (who.seed + state.choices++) % Math.max(1, f.options);
  switch (f.tag) {
    case 'vaadin-checkbox': await el.locator('input').first().check({ force: true }); break;
    case 'vaadin-radio-group': await el.locator('input[type=radio]').nth(nth()).check({ force: true }); break;
    case 'vaadin-checkbox-group': await el.locator('input[type=checkbox]').nth(nth()).check({ force: true }); break;
    case 'vaadin-combo-box':
    case 'vaadin-multi-select-combo-box': {
      await el.locator('input').first().click();
      await page.waitForTimeout(300);
      for (let i = 0; i <= (who.seed + state.choices) % 3; i++) await page.keyboard.press('ArrowDown');
      state.choices++;
      await page.keyboard.press('Enter');
      if (f.tag.includes('multi')) await page.keyboard.press('Escape');
      await page.keyboard.press('Tab');
      break;
    }
    case 'vaadin-integer-field':
    case 'vaadin-number-field':
      if (/How old are you/.test(f.label)) await type(who.age);
      else if (/cars/.test(f.label)) await type(who.cars.length);
      else if (/other people/.test(f.label)) await type(who.people.length);
      else if (/How old is/.test(f.label)) await type(8 + ((who.seed * 7 + state.choices++) % 60));
      else await type(1 + (who.seed % 2));
      break;
    case 'vaadin-date-picker':
      await el.locator('input').fill(`${1 + who.seed % 12}/12/${2008 + who.seed % 15}`);
      await page.keyboard.press('Enter'); await page.keyboard.press('Escape'); await page.keyboard.press('Tab');
      break;
    case 'vaadin-time-picker':
      await el.locator('input').fill(`${6 + who.seed % 3}:30 AM`);
      await page.keyboard.press('Enter'); await page.keyboard.press('Tab');
      break;
    case 'vaadin-date-time-picker':
      await el.locator('vaadin-date-picker input').fill('1/15/2027');
      await page.keyboard.press('Enter'); await page.keyboard.press('Escape');
      await el.locator('vaadin-time-picker input').fill('10:00 AM');
      await page.keyboard.press('Enter'); await page.keyboard.press('Tab');
      break;
    case 'vaadin-email-field': await type(who.email); break;
    default:
      if (/full name/.test(f.label)) await type(who.name);
      else if (/make and model/.test(f.label)) await type(who.cars[state.cars++ % who.cars.length]);
      else if (/name of person/.test(f.label)) await type(who.people[state.people++ % who.people.length]);
      else await type('None');
  }
  await idle(page);
}

/** Signs in to Survey with an access code and stops on the first page. */
export async function enter(page, accessCode) {
  await page.goto(SURVEY_URL, { waitUntil: 'networkidle' });
  const code = page.locator('[id="login-access-code-field"] input');
  await code.waitFor();
  await code.fill(accessCode);
  await page.keyboard.press('Tab');
  await page.locator('[id="login-button"]').click();
  await page.waitForURL(/\/(section|review|report)/);
  await idle(page);
}

/** A question shown as a dialog (the sample's closing "Thank you") stands over the page until closed. */
export async function closeDialogs(page) {
  const close = page.locator('vaadin-button[id$="-close"]:visible');
  while (await close.count()) {
    await close.first().click();
    await idle(page);
  }
}

/** Answers the page that is open, without leaving it. */
export async function answerPage(page, who, state) {
  for (let pass = 0; pass < 5; pass++) {
    await closeDialogs(page);
    const fields = await open(page);
    if (!fields.length) break;
    for (const f of fields) await answer(page, f, who, state);
  }
  await closeDialogs(page);
}

/**
 * Answers the survey from where it stands. `pages` stops after that many pages (a respondent in
 * progress); without it the survey is answered to the review page, and finished when `finish`.
 */
export async function respond(page, accessCode, who, { pages = Infinity, finish = true } = {}) {
  const state = { choices: 0, cars: 0, people: 0 };
  await enter(page, accessCode);
  for (let done = 0; done < pages; done++) {
    if (page.url().includes('/review')) break;
    await answerPage(page, who, state);
    if (done + 1 >= pages) return;
    await page.locator('[id="section-next-button"]').click();
    await idle(page);
    await page.waitForTimeout(300);
    if (await page.locator('.elicit-input-field[invalid]').count()) {
      const label = await page.locator('.elicit-input-field[invalid] > label').first().innerText().catch(() => '?');
      throw new Error(`the survey refused the answer to "${label}"`);
    }
  }
  if (page.url().includes('/review') && finish) {
    await page.locator('[id="review-finish-button"]').click();
    await page.waitForURL(/\/report/);
    await idle(page);
  }
}

export async function leave(page) {
  await page.context().clearCookies();
}
