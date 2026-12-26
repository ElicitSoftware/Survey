"""Joins a recording's frames and the narration's lines into one MP4.
usage: assemble.py <folder with frames/, frames.txt, cues.txt, line<N>.wav> <output.mp4>

frames.txt has one line for each frame of the video: the screenshot it shows, where the pointer
is on it in picture pixels, and how many frames ago the pointer was pressed (-1 for never), which
draws the ring a click leaves. The pointer is drawn here and not in the page, so the page is never
touched and a dialog cannot cover it."""
import os, sys, subprocess, numpy as np, soundfile as sf, imageio_ffmpeg
from PIL import Image, ImageDraw
folder, output = sys.argv[1], sys.argv[2]
FPS = 30
RING = 14          # frames a click's ring lasts
OVER = 4           # the pointer and the ring are drawn this much larger and reduced, for smooth edges

def pointer_sprite(size=44):
    """The arrow, its tip at the sprite's top left corner."""
    shape = [(0, 0), (0, 0.80), (0.20, 0.62), (0.34, 0.95), (0.47, 0.89), (0.33, 0.57), (0.60, 0.57)]
    big = Image.new("RGBA", (size * OVER, size * OVER), (0, 0, 0, 0))
    draw = ImageDraw.Draw(big)
    points = [(2 * OVER + x * (size - 4) * OVER, 2 * OVER + y * (size - 4) * OVER) for x, y in shape]
    draw.polygon(points, fill=(20, 20, 20, 255))
    draw.line(points + [points[0]], fill=(255, 255, 255, 255), width=int(1.6 * OVER), joint="curve")
    return big.resize((size, size), Image.LANCZOS)

def ring_sprite(age):
    """The ring `age` frames after the press: it widens and fades."""
    part = age / RING
    radius, alpha = 10 + 22 * part, int(200 * (1 - part))
    side = int(2 * radius + 8)
    big = Image.new("RGBA", (side * OVER, side * OVER), (0, 0, 0, 0))
    ImageDraw.Draw(big).ellipse([3 * OVER, 3 * OVER, (side - 3) * OVER, (side - 3) * OVER],
                                outline=(10, 61, 98, alpha), width=4 * OVER)
    return big.resize((side, side), Image.LANCZOS)

POINTER = pointer_sprite()
RINGS = [ring_sprite(age) for age in range(RING)]

lines = [line.split() for line in open(os.path.join(folder, "frames.txt")) if line.strip()]
first = Image.open(os.path.join(folder, "frames", lines[0][0]))
width, height = first.size
length = len(lines) / FPS

track, rate = None, None
for line in open(os.path.join(folder, "cues.txt")):
    number, at = line.split()
    samples, rate = sf.read(os.path.join(folder, f"line{number}.wav"), dtype="float32")
    if track is None:
        track = np.zeros(int(length * rate) + rate, dtype="float32")
    start = int(float(at) * rate)
    end = min(len(track), start + len(samples))
    track[start:end] += samples[: end - start]
track = track[: int(length * rate)]
sf.write(os.path.join(folder, "narration.wav"), track, rate, subtype="PCM_16")

os.makedirs(os.path.dirname(os.path.abspath(output)), exist_ok=True)
ffmpeg = subprocess.Popen([imageio_ffmpeg.get_ffmpeg_exe(), "-y", "-loglevel", "error",
    "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{width}x{height}", "-framerate", str(FPS), "-i", "-",
    "-i", os.path.join(folder, "narration.wav"), "-c:v", "libx264", "-preset", "slow", "-crf", "20", "-pix_fmt", "yuv420p",
    *(["-af", os.environ["VOICE_FILTER"]] if os.environ.get("VOICE_FILTER") else []),
    "-c:a", "aac", "-b:a", "160k", "-movflags", "+faststart", "-shortest", output], stdin=subprocess.PIPE)
shown, picture, key, data = None, None, None, None
for name, x, y, pressed in lines:
    if (name, x, y, pressed) != key:
        key = (name, x, y, pressed)
        if name != shown:
            shown, picture = name, Image.open(os.path.join(folder, "frames", name)).convert("RGB")
            if picture.size != (width, height):
                picture = picture.resize((width, height), Image.LANCZOS)
        frame = picture.copy()
        px, py, age = int(float(x)), int(float(y)), int(pressed)
        if 0 <= age < RING:
            ring = RINGS[age]
            frame.paste(ring, (px - ring.width // 2, py - ring.height // 2), ring)
        if px >= 0:
            frame.paste(POINTER, (px - 2, py - 2), POINTER)
        data = frame.tobytes()
    ffmpeg.stdin.write(data)
ffmpeg.stdin.close()
if ffmpeg.wait() != 0:
    sys.exit("ffmpeg failed")
print(f"{output}: {length:.1f} s, {len(lines)} frames")
