# Survey's video tutorials

Six short screencasts with voice-over for a respondent, and for the staff who support
respondents: opening a survey with an access code, answering it, coming back to it, finishing
it, reading the report, and using it in another language. Each runs about a minute. Survey has
no manual; the scripts are written from the use cases (`../use_cases/` UC-001 to UC-006 and
UC-009) and from the screens.

| Path | What it is |
| --- | --- |
| `tutorial_scripts.md` | the scripts: for each video, what the screen does and what is said |
| `youtube.md` | the title and description to paste into YouTube Studio for each video |
| `tools/videos.mjs` | each video's pointer moves, clicks and keys, line by line of its script |
| `tools/recorder.mjs`, `tools/record.mjs` | drive a real Chromium against a running Survey and photograph every frame |
| `tools/respondent.mjs` | answers the sample survey off camera, for a video that begins part-way through it |
| `tools/narrate.py` | speaks a video's narration, a sound file per line |
| `tools/assemble.py` | draws the pointer on the frames and joins them with the voice into an MP4 |
| `tools/record.sh` | does all three for every video, or for the ones named |
| `tools/snapshot.sh` | keeps and brings back the site's database |
| `build/` | the videos, `NN-name.mp4`, 1920 by 1080 |
| `work/` | **not committed**: the takes (frames, sound, cues) |

## How a video is made

1. `narrate.py` reads the right column of the video's table in `tutorial_scripts.md` and speaks
   each row with the series' voice, **`female-nova`**: Kokoro's `af_nova` at 0.95 of its own pace.
   It writes `line<N>.wav` and `durations.txt`.
2. `record.mjs` runs the video's function in `videos.mjs`. Every `say(n)` begins line *n* once the
   line before it has ended, so the picture waits for the voice; `until` and `rest` hold the
   picture while a line is spoken. Each frame is a screenshot of the page, 1440 by 810
   photographed at 4/3.
3. `assemble.py` draws the pointer and the ring a click leaves, lays each line of the voice at
   its cue, and encodes the MP4.

A row of a script and a `say` block of its function belong together: change one and change the
other. `narrate.py` and the function must agree on the number of lines, or the take fails.

## What the recording needs

- **A Survey with the Census Household Survey installed**, reachable at `SURVEY_URL` (default
  `http://localhost:8080`), its path `census-household-survey`. The survey is the umbrella's
  `samples/census-household-survey.template.esurvey`: import it into Author, export it, and apply
  the exported file in Admin (Apply Survey Definition).
- **`accessCode.autoRegister` on**, as the umbrella's compose stack sets it for `survey`: every
  take then starts respondents of its own by typing access codes nobody was issued, so no Admin
  is needed while recording and the videos can be made in any order and again. Each take draws
  its codes afresh. The respondents stay in the database; `snapshot.sh` puts it back to a saved
  state when that matters.
- **Spanish and Arabic mounted** for video 6: the umbrella's `elicit-i18n/` at
  `i18n.file.system.path` (the two lines the compose file carries commented out on `survey`).
  Without them the selectors are not there and that video fails.

Then, once:

```bash
python3 -m venv ~/.venvs/elicit-videos                                  # Python 3.10 or later
~/.venvs/elicit-videos/bin/pip install -r Survey/docs/videos/tools/requirements.txt
npm --prefix Survey/docs/videos/tools install && npm --prefix Survey/docs/videos/tools run browser
```

and the voice model, two files of the `kokoro-onnx` project's `model-files-v1.0` release
(`kokoro-v1.0.onnx`, `voices-v1.0.bin`), in `tools/model/` or wherever `KOKORO_MODEL` points.

```bash
export PYTHON=~/.venvs/elicit-videos/bin/python
Survey/docs/videos/tools/record.sh          # all six, about six minutes
Survey/docs/videos/tools/record.sh 2 5      # only these two
```

To try a video's steps without the voice, `node tools/record.mjs <work folder> <number> --dry`
walks it and leaves a screenshot for each line in `<work folder>/<NN>/dry/`.

## What the videos leave out

The review page offers Edit beside each section. In the build these were recorded on, Edit
showed the survey's last page instead of the section chosen, so video 4 names Previous as the
way back and does not use Edit. When that is corrected, video 4 wants a line for it.

## When the voice misreads a word

`PHONEMES=1 python tools/narrate.py tutorial_scripts.md <number> /tmp/x` prints what will be
said. Respell a word written for the eye in `RESPELL` ("PDF" is said letter by letter), or
correct the phonemes in `SAID`.

Check every new line that holds a word spelled one way and said two: use, close, read, live,
record, progress, export. The voice picks one reading without the sentence ("Close" came out as
the opposite of far, "lives here" as in nine lives), and `SAID` holds the corrections.

A line that ends by naming the next video ("Next: users.") is spoken in two parts with a
one-second pause between them (`NEXT` and `PAUSE` in `narrate.py`).

## When a screen or the sample changes

A take that cannot find a control stops with the control's name and leaves
`work/failed-<number>.png`. Correct the step in `videos.mjs` and the row in
`tutorial_scripts.md`. `respondent.mjs` looks for the sample's own wording ("How old are you",
"make and model"); a change to the Census Household Survey's questions wants a look at it too.
