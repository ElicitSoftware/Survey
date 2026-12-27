/*
 * Records a tutorial video's pictures from a running Survey (docs/videos/tutorial_scripts.md).
 *
 * A real Chromium is driven by pointer moves, clicks and keys, and every frame is a screenshot of
 * the page. Nothing is a still drawn by hand. A take writes, into <work folder>/<number>:
 *
 *   frames/        the screenshots
 *   frames.txt     one line for each frame of the video: screenshot, pointer x, pointer y, and the
 *                  frames since the pointer was pressed (-1 for never)
 *   cues.txt       when each line of the narration begins: line number, seconds
 *
 * The folder already holds durations.txt, the length in seconds of each spoken line (narrate.py),
 * which is what lets the picture wait for the voice. assemble.py joins frames and voice.
 */
import { chromium } from 'playwright';
import { mkdir, rm, writeFile } from 'node:fs/promises';
import { existsSync, readFileSync } from 'node:fs';
import path from 'node:path';

export const FPS = 30;
/** The page is laid out 1440 by 810 and photographed at 4/3, so every video is 1920 by 1080. */
export const VIEW = { width: 1440, height: 810 };
export const SCALE = 4 / 3;
/** The pause between two lines of the narration, in seconds. */
const BREATH = 0.45;

const ease = (t) => t * t * (3 - 2 * t);

export class Take {
  /** `dry` walks a video without the voice and the frames, to try its steps: a screenshot a line. */
  constructor(work, dry = false) {
    this.work = work;
    this.dry = dry;
  }

  async open() {
    this.browser = await chromium.launch();
    this.context = await this.browser.newContext({
      viewport: VIEW, deviceScaleFactor: SCALE, locale: 'en-US', acceptDownloads: true,
    });
    await this.context.grantPermissions(['clipboard-read', 'clipboard-write']).catch(() => {});
    // A field's tooltip opens under a pointer that rests on it, covers the field and takes the
    // click meant for it. The takes run without tooltips.
    await this.context.addInitScript(() => {
      const hide = () => {
        const style = document.createElement('style');
        style.textContent = 'vaadin-tooltip, [slot="overlay"][role="tooltip"] { display: none !important; }';
        document.head.appendChild(style);
      };
      if (document.head) hide(); else document.addEventListener('DOMContentLoaded', hide);
    });
    this.page = await this.context.newPage();
    this.recording = false;
  }

  async close() {
    await this.browser.close();
  }

  // ---- A take ---------------------------------------------------------------------------------------

  async begin(number) {
    this.number = String(number).padStart(2, '0');
    this.folder = path.join(this.work, this.number);
    if (!this.pointer) this.pointer = { x: VIEW.width * 0.55, y: VIEW.height * 0.6 };
    await this.page.mouse.move(this.pointer.x, this.pointer.y);
    if (this.dry) {
      await rm(path.join(this.folder, 'dry'), { recursive: true, force: true });
      await mkdir(path.join(this.folder, 'dry'), { recursive: true });
      this.said = 0;
      return;
    }
    const lengths = path.join(this.folder, 'durations.txt');
    if (!existsSync(lengths)) throw new Error(`${lengths} is missing: run narrate.py first`);
    this.spoken = readFileSync(lengths, 'utf8').trim().split('\n').map(Number);
    await rm(path.join(this.folder, 'frames'), { recursive: true, force: true });
    await mkdir(path.join(this.folder, 'frames'), { recursive: true });
    this.frames = [];
    this.cues = [];
    this.shots = 0;
    this.lineBegan = 0;
    this.lineEnds = 0;
    this.sincePress = -1;
    this.said = 0;
    this.recording = true;
    this.last = await this.snap();
  }

  async end(tail = 1.0) {
    if (this.dry) {
      await this.peek('end');
      console.log(`DRY ${this.number}: ${this.said} lines`);
      return;
    }
    await this.rest(tail);
    if (this.said !== this.spoken.length) {
      throw new Error(`video ${this.number}: ${this.said} of ${this.spoken.length} lines were said`);
    }
    this.recording = false;
    await writeFile(path.join(this.folder, 'frames.txt'), this.frames.join('\n') + '\n');
    await writeFile(path.join(this.folder, 'cues.txt'), this.cues.join('\n') + '\n');
    console.log(`VIDEO ${this.number}: ${(this.frames.length / FPS).toFixed(1)} s, ${this.shots} screenshots`);
  }

  /** In a dry walk, a screenshot between two lines. */
  async look(name) {
    if (this.dry) await this.peek(`line${String(this.said).padStart(2, '0')}-${name}`);
  }

  /** A dry walk's screenshot, the pointer marked on it. */
  async peek(name) {
    await this.page.evaluate(({ x, y }) => {
      const dot = document.createElement('div');
      dot.id = 'dry-pointer';
      dot.style.cssText = `position:fixed;left:${x - 7}px;top:${y - 7}px;width:14px;height:14px;border-radius:7px;`
        + 'background:#e11;border:2px solid #fff;z-index:2147483647;pointer-events:none';
      dot.setAttribute('popover', 'manual');
      document.documentElement.appendChild(dot);
      dot.showPopover();
      dot.style.margin = '0';
      dot.style.inset = `${y - 7}px auto auto ${x - 7}px`;
    }, this.pointer).catch(() => {});
    await this.page.screenshot({ path: path.join(this.folder, 'dry', `${name}.png`) });
    await this.page.evaluate(() => document.getElementById('dry-pointer')?.remove()).catch(() => {});
  }

  get now() {
    return this.frames.length / FPS;
  }

  // ---- Frames ---------------------------------------------------------------------------------------

  async snap() {
    const name = `f${String(this.shots++).padStart(5, '0')}.png`;
    // A screenshot asked for while the page is leaving for another never comes back: ask again.
    for (let tries = 0; ; tries++) {
      try {
        await this.page.screenshot({ path: path.join(this.folder, 'frames', name), caret: 'initial', timeout: 5000 });
        break;
      } catch (e) {
        if (tries >= 4) throw e;
        await this.page.waitForTimeout(300);
      }
    }
    this.last = name;
    return name;
  }

  /** `count` frames of the screenshot `name`, the pointer where it is. */
  put(name, count = 1, at = this.pointer) {
    for (let i = 0; i < count; i++) {
      if (this.sincePress >= 0) this.sincePress++;
      if (this.sincePress > 20) this.sincePress = -1;
      this.frames.push(`${name} ${(at.x * SCALE).toFixed(1)} ${(at.y * SCALE).toFixed(1)} ${this.sincePress}`);
    }
  }

  /** Lets `seconds` pass, in the picture and on the clock, photographing the page as it changes. */
  async hold(seconds) {
    if (!this.recording) return this.page.waitForTimeout(Math.min(seconds, 0.3) * 1000);
    let left = Math.round(seconds * FPS);
    while (left > 0) {
      const count = Math.min(left, 8);
      const began = Date.now();
      this.put(await this.snap(), count);
      left -= count;
      const wait = count / FPS * 1000 - (Date.now() - began);
      if (wait > 0) await this.page.waitForTimeout(wait);
    }
  }

  // ---- The narration --------------------------------------------------------------------------------

  /** Begins line `number` of the narration, once the line before it has ended. */
  async say(number) {
    if (this.dry) {
      await this.peek(`line${String(number).padStart(2, '0')}`);
      this.said = number;
      return;
    }
    if (!this.recording) return;
    if (number !== this.said + 1) throw new Error(`line ${number} said after line ${this.said}`);
    if (this.said > 0 && this.now < this.lineEnds + BREATH) await this.hold(this.lineEnds + BREATH - this.now);
    this.said = number;
    this.lineBegan = this.now;
    this.lineEnds = this.now + this.spoken[number - 1];
    this.cues.push(`${number} ${this.now.toFixed(3)}`);
  }

  /** Waits until `seconds` of the current line have been spoken. */
  async until(seconds) {
    if (this.recording && this.now < this.lineBegan + seconds) await this.hold(this.lineBegan + seconds - this.now);
  }

  /** Waits until the current line has ended, and `extra` seconds more. */
  async rest(extra = 0.4) {
    if (this.recording && this.now < this.lineEnds + extra) await this.hold(this.lineEnds + extra - this.now);
  }

  // ---- The pointer ----------------------------------------------------------------------------------

  /** The point of a target: a locator's middle (or a part of it, `at` as fractions), or a point. */
  async point(target, at = [0.5, 0.5]) {
    if (typeof target.x === 'number') return target;
    const one = target.first();
    await one.waitFor({ state: 'visible', timeout: 15000 });
    await one.scrollIntoViewIfNeeded().catch(() => {});
    // What was scrolled may still be moving: point at where it comes to rest.
    let box = await one.boundingBox();
    for (let i = 0; i < 10; i++) {
      await this.page.waitForTimeout(80);
      const now = await one.boundingBox();
      if (now && box && Math.abs(now.x - box.x) < 0.5 && Math.abs(now.y - box.y) < 0.5) break;
      box = now;
    }
    if (!box) throw new Error(`nothing to point at: ${target}`);
    return {
      x: Math.min(VIEW.width - 2, Math.max(2, box.x + box.width * at[0])),
      y: Math.min(VIEW.height - 2, Math.max(2, box.y + box.height * at[1])),
    };
  }

  /** Moves the pointer to `target` in `ms` milliseconds. */
  async glide(target, ms = 700, at) {
    const to = await this.point(target, at);
    const from = { ...this.pointer };
    if (!this.recording) {
      await this.page.mouse.move(to.x, to.y);
      this.pointer = to;
      return;
    }
    const frames = Math.max(2, Math.round(ms / 1000 * FPS));
    const stops = Math.max(2, Math.ceil(frames / 6));
    let done = 0;
    for (let stop = 1; stop <= stops; stop++) {
      const upTo = Math.round(frames * stop / stops);
      const began = Date.now();
      const reached = ease(upTo / frames);
      await this.page.mouse.move(from.x + (to.x - from.x) * reached, from.y + (to.y - from.y) * reached);
      const name = await this.snap();
      for (let f = done + 1; f <= upTo; f++) {
        const part = ease(f / frames);
        this.put(name, 1, { x: from.x + (to.x - from.x) * part, y: from.y + (to.y - from.y) * part });
      }
      const wait = (upTo - done) / FPS * 1000 - (Date.now() - began);
      if (wait > 0) await this.page.waitForTimeout(wait);
      done = upTo;
    }
    this.pointer = to;
  }

  /** Presses and releases where the pointer is, then lets the page answer. */
  async click({ count = 1 } = {}) {
    for (let i = 0; i < count; i++) {
      await this.page.mouse.down();
      this.sincePress = 0;
      if (this.recording) this.put(await this.snap(), 2);
      await this.page.mouse.up();
      if (i + 1 < count && this.recording) this.put(this.last, 2);
    }
    await this.settle();
  }

  async clickOn(target, ms = 700, at) {
    await this.glide(target, ms, at);
    if (this.recording) await this.hold(0.15);
    await this.click();
  }

  async doubleClickOn(target, ms = 700, at) {
    await this.glide(target, ms, at);
    if (this.recording) await this.hold(0.15);
    await this.page.mouse.down();
    this.sincePress = 0;
    await this.page.mouse.up();
    await this.page.mouse.down({ clickCount: 2 });
    await this.page.mouse.up({ clickCount: 2 });
    await this.settle();
  }

  /** Waits for the server's answer to arrive and be drawn, about a third of a second in the picture. */
  async settle(seconds = 0.4) {
    await this.idle();
    if (!this.recording) return this.page.waitForTimeout(250);
    await this.hold(seconds);
    await this.idle();
    this.put(await this.snap(), 1);
  }

  async idle() {
    await this.page.waitForLoadState('domcontentloaded').catch(() => {});
    await this.page.waitForFunction(() => {
      const clients = window.Vaadin && window.Vaadin.Flow && window.Vaadin.Flow.clients;
      if (!clients) return true;
      return Object.values(clients).every((client) => !client.isActive || !client.isActive());
    }, null, { timeout: 30000 }).catch(() => {});
  }

  // ---- Keys -----------------------------------------------------------------------------------------

  /** Types into whatever has the focus, a key at a time. */
  async type(text, perKey = 0.075) {
    if (!this.recording) {
      await this.page.keyboard.type(text);
      return;
    }
    const frames = Math.max(1, Math.round(perKey * FPS));
    for (const key of text) {
      const began = Date.now();
      await this.page.keyboard.type(key);
      this.put(await this.snap(), frames);
      const wait = frames / FPS * 1000 - (Date.now() - began);
      if (wait > 0) await this.page.waitForTimeout(wait);
    }
  }

  async press(key) {
    await this.page.keyboard.press(key);
    await this.settle(0.3);
  }

  /** Clicks a field and types into it, replacing what it held. */
  async fill(target, text, ms = 600) {
    await this.clickOn(target, ms);
    await this.page.keyboard.press('ControlOrMeta+a');
    await this.type(text);
  }

  /** Scrolls the page under the pointer by `dy` pixels over `ms` milliseconds. */
  async wheel(dy, ms = 800) {
    const steps = Math.max(2, Math.round(ms / 1000 * FPS / 3));
    for (let i = 0; i < steps; i++) {
      await this.page.mouse.wheel(0, dy / steps);
      if (this.recording) {
        await this.page.waitForTimeout(60);
        this.put(await this.snap(), 3);
      }
    }
    await this.settle(0.2);
  }

  /** Scrolls until `target` stands `top` pixels below the top of the window. */
  async scrollTo(target, top = 150, ms = 900) {
    const box = await target.first().evaluate((el) => el.getBoundingClientRect().top);
    if (Math.abs(box - top) > 4) await this.wheel(box - top, ms);
  }

  // ---- Pages ----------------------------------------------------------------------------------------

  async goto(url) {
    await this.page.goto(url, { waitUntil: 'networkidle' });
    await this.idle();
    await this.page.waitForTimeout(600);
  }

  /** Makes another tab of the browser the one the picture shows. */
  async show(page) {
    this.page = page;
    await page.setViewportSize(VIEW).catch(() => {});
    await page.bringToFront();
    await page.waitForLoadState('networkidle').catch(() => {});
    await this.idle();
    await page.mouse.move(this.pointer.x, this.pointer.y);
  }
}
