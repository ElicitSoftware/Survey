"""Speaks one video's narration, a file per row of its table in tutorial_scripts.md.
usage: narrate.py <tutorial_scripts.md> <video number> <output folder> [voice] [speed]
Writes line<N>.wav and durations.txt, which the recording reads (record.mjs).
PHONEMES=1 prints what the voice will say in place of speaking it."""
import os, re, sys
HERE = os.path.dirname(os.path.abspath(__file__))
MODEL = os.environ.get("KOKORO_MODEL", os.path.join(HERE, "model"))
# The series' voice: "female-nova" among the samples, Kokoro's af_nova a little under its own pace.
VOICE, SPEED = "af_nova", 0.95
# What the model misreads, in its own phonemes (print them with PHONEMES=1), and what to say instead.
# Mostly words spelled one way and said two (use, close, read, live, record, progress): the model
# picks one without the sentence, so every new line with such a word is checked with PHONEMES=1.
# An entry carries the words around it, so that it changes that place only.
SAID = {
    "pˈɜːsən lˈaɪvz": "pˈɜːsən lˈɪvz",                   # One other person lives here
}
# A video's last line ends by naming the next one ("Next: users."). That is said after a pause
# of this many seconds, so it is heard as a sign-off and not as the end of the sentence before.
NEXT = re.compile(r"^(.*[.?!])\s+((?:Next[:,]|In the next video,)\s.*)$", re.S)
PAUSE = 1.0
# The word "Next" that opens it is said by itself and this much slower than the rest: at the
# series' pace it is short enough to be misheard. A short silence follows it.
SLOWER, AFTER = 1.10, 0.2
# Words written for the eye, respelled for the voice before it is phonemized.
RESPELL = {
    "PDF": "P D F",
}

def rows(script, number):
    text = open(script, encoding="utf-8").read()
    section = re.search(rf"\n## {number}\. .*?(?=\n## \d+\. |\Z)", text, re.S).group(0)
    lines = []
    for line in section.split("\n"):
        if line.startswith("|") and not line.startswith("|---") and "| Narration |" not in line:
            lines.append(line.strip().strip("|").split("|")[-1].strip().replace("`", ""))
    return lines

if __name__ == "__main__":
    script, number, out = sys.argv[1], sys.argv[2], sys.argv[3]
    voice = sys.argv[4] if len(sys.argv) > 4 else VOICE
    speed = float(sys.argv[5]) if len(sys.argv) > 5 else SPEED
    lines = rows(script, int(number))
    if os.environ.get("WORDS"):
        print(f"video {number}: {sum(len(line.split()) for line in lines)} words in {len(lines)} lines")
        sys.exit(0)
    import soundfile as sf
    from kokoro_onnx import Kokoro
    k = Kokoro(os.path.join(MODEL, "kokoro-v1.0.onnx"), os.path.join(MODEL, "voices-v1.0.bin"))
    os.makedirs(out, exist_ok=True)
    lengths = []
    for i, line in enumerate(lines):
        for seen, spoken in RESPELL.items():
            line = re.sub(rf"(?<![A-Za-z]){re.escape(seen)}(?![A-Za-z])", spoken, line)
        closing = NEXT.match(line)
        parts = [closing.group(1), closing.group(2)] if closing else [line]
        said = []
        for part in parts:
            phonemes = k.tokenizer.phonemize(part, "en-us")
            for wrong, right in SAID.items():
                phonemes = phonemes.replace(wrong, right)
            said.append(phonemes)
        if os.environ.get("PHONEMES"):
            print(i + 1, line, "\n   ", "  [pause]  ".join(said))
            continue
        import numpy as np

        def speak(phonemes, pace):
            samples, rate = k.create(phonemes, voice=voice, speed=pace, is_phonemes=True)
            return samples, rate

        def trimmed(samples):
            loud = np.flatnonzero(np.abs(samples) > 0.01)
            return samples[max(0, loud[0] - 400):loud[-1] + 400] if len(loud) else samples

        pieces = []
        for phonemes in said:
            if pieces:
                pieces.append(np.zeros(int(PAUSE * rate), dtype=pieces[0].dtype))
            opening = re.match(r"(nˈɛkst[:,])\s+(.+)$", phonemes, re.S) if pieces else None
            if opening:
                word, rate = speak(opening.group(1), speed / SLOWER)
                rest, rate = speak(opening.group(2), speed)
                pieces += [trimmed(word), np.zeros(int(AFTER * rate), dtype=word.dtype), trimmed(rest)]
            else:
                samples, rate = speak(phonemes, speed)
                pieces.append(samples)
        samples = np.concatenate(pieces)
        sf.write(os.path.join(out, f"line{i + 1}.wav"), samples, rate, subtype="PCM_16")
        lengths.append(len(samples) / rate)
    if lengths:
        open(os.path.join(out, "durations.txt"), "w").write("".join(f"{x:.3f}\n" for x in lengths))
        print(f"video {number}: {len(lengths)} lines, {sum(lengths):.1f} s spoken")
