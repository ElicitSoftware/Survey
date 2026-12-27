# Survey video tutorials: scripts

Six short videos for a respondent, and for the staff who support respondents: opening a survey
with an access code, answering it, coming back to it, finishing it, and reading the report.
Survey has no manual, so the scripts are written from its use cases (`docs/use_cases/` UC-001
to UC-006, UC-009) and from what the screens do.

## How to use these scripts

Each video has a table. The left column is what the screen does; the right column is the
narration, spoken by `tools/narrate.py`. A row of a table and a `say` block of the video's
function in `tools/videos.mjs` belong together: change one and change the other. See `README.md`
for how a video is made.

- **Voice:** `female-nova`, Kokoro's `af_nova` at 0.95 of its own pace.
- **Words to keep:** the respondent's credential is the **access code**, never a token or a
  password. The person is "you". Buttons are named as the screen names them: Login, Next,
  Previous, Finish, Logout, Generate PDF.
- **The survey:** the Census Household Survey, the sample that comes with Elicit
  (`samples/census-household-survey.template.elicit` in the umbrella). The respondent is Maria
  Lopez, 38, who lives with one other person, Ana.

| # | Video | Length |
|---|---|---|
| 1 | Open your survey | 0:37 |
| 2 | Answer the questions | 1:09 |
| 3 | Stop and come back later | 0:29 |
| 4 | Review and finish | 0:27 |
| 5 | Your report | 0:38 |
| 6 | In your language | 0:42 |

---

## 1. Open your survey

**Length:** 0:37. **Start:** the survey's login page, `/census-household-survey`.

| On screen | Narration |
|---|---|
| The login page. Pointer on its instructions. | Your invitation to an Elicit survey gives you two things: the survey's address, and your access code. |
| Click Enter your access code and type the code. | Open the address, and type the code where it says, Enter your access code. Codes are case sensitive, so type it exactly as you received it. |
| Pointer on the field. | Some invitations carry a link with the code already in it. Then this field is filled in for you. |
| Click Login. The survey's first page. | Choose Login. |
| Pointer on the title, then on the consent box. | The survey opens on its first page. This one says what the survey is about, and asks you to agree before you start. |
| Tick the box. Click Next. | Tick the box, and choose Next. In the next video, we answer the questions. |

---

## 2. Answer the questions

**Length:** 1:09. **Start:** a respondent who has agreed on the first page, on the second page
(About you), nothing answered.

| On screen | Narration |
|---|---|
| The page About you. Pointer on the first question, then on Next. | A survey is a series of short pages. Answer what's on the page, then choose Next. |
| Click Next with nothing answered. Messages under the required questions. | A dot after a question means it needs an answer. Leave one out, and the page says what to fix, and stays where it is. |
| Type the name and the age, click Female, choose Married. | So, the answers. Type into a field, pick one of a list, or choose from a drop-down. |
| Click Next. The page Race and language. | Choose Next. Your answers are saved as you go. |
| Tick Some other race or origin. A question appears under it. | Some questions appear only when an earlier answer calls for them. Tick this box, and a follow-up question appears below it. |
| Open Which languages are spoken, choose Spanish and Arabic. Click Next. | Here you can choose several. I'll pick Spanish and Arabic, and go on. |
| A page for Spanish, a page for Arabic, then Housing and Vehicles, answered in passing. | And some pages repeat. There's one page for each language I chose, and later, one for each car, and one for each person in the home. |
| Household members: type 1, then the name Ana. Click Next. The page asks "How old is Ana?" | The survey also carries your answers into its wording. One other person lives here, named Ana. And the next page asks about Ana by name. |
| Pointer on Previous. | Previous takes you back a page, with your answers kept. Next: stopping, and coming back later. |

---

## 3. Stop and come back later

**Length:** 0:29. **Start:** a respondent part-way through the survey, on its fourth page.

| On screen | Narration |
|---|---|
| A page of the survey. Pointer on its question. | You don't have to finish in one sitting. Every answer is saved as you give it. |
| Click Logout. The login page. | To stop, choose Logout. |
| Type the same access code. Click Login. | To come back, open the survey's address again, enter the same access code, and choose Login. |
| The first page, its box still ticked. | The survey opens at its first page, with every answer you gave still in place. |
| Click Next, and Next again: the answers are there. | Choose Next to walk forward to where you stopped, and carry on from there. Next: reviewing your answers. |

---

## 4. Review and finish

**Length:** 0:27. **Start:** a respondent who has answered every page, on the review page.

| On screen | Narration |
|---|---|
| The review page. Pointer on the first sections. | After the last page comes the review: every answer you gave, section by section. |
| Scroll down the sections. | Read it through. |
| Scroll to the foot. Pointer on Previous. | If something needs changing, Previous takes you back through the pages. Your other answers stay as they are. |
| Pointer on Finish. Click it. The report page. | When everything is right, choose Finish. After that, your answers can't be changed. |
| Pointer on Summary of your answers. | The survey is complete, and your report opens. Next: the report. |

---

## 5. Your report

**Length:** 0:38. **Start:** a respondent who has finished, on the report page.

| On screen | Narration |
|---|---|
| The report. Pointer on Summary of your answers. | When you finish, your report opens. For this survey, it's a summary of your answers. |
| Pointer down the summary. | It shows the answers the survey's authors chose to give back to you, grouped by the part of the survey they came from. |
| Click Generate PDF. | To keep a copy, choose Generate PDF. The report opens as a PDF in a new tab, ready to save or print. |
| Click Logout. Type the access code, click Login. The report again. | The report stays available. Log out, come back to the survey's address with the same access code, and you arrive straight at it. |
| Pointer on the report. | That's also why your access code is worth keeping to yourself: whoever has it can read this report. Next: the survey in your language. |

---

## 6. In your language

**Length:** 0:42. **Start:** the survey's login page, at a site that offers Spanish and Arabic
beside English (the umbrella's `elicit-i18n/` mounted).

| On screen | Narration |
|---|---|
| Pointer on the selector of the login page, then on the one in the header. | Where a site offers more than one language, there's a selector on the login page, and another at the right of the header. |
| Open the login page's selector, choose Español. | Choose your language before you log in. |
| The page in Spanish. Pointer on the field and the button. | The page changes at once: the instructions, the field, and the button. |
| Open the header's selector, choose Arabic. The page turns right to left. | For a language written right to left, such as Arabic, the whole page turns around. |
| Type an access code, click the login button. The first page: Arabic buttons, English wording. | Log in as usual. The buttons and messages follow your language. The questions themselves appear in it when the survey's authors have published a translation. This sample has none, so its wording stays in English. |
| Open the header's selector, choose English. | The choice lasts for this visit, and you can change it from the header at any time. That's the series. Thanks for watching. |
