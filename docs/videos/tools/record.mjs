/*
 * Records videos: node record.mjs <work folder> <number> [<number> ...] [--dry]
 * See ../README.md. Every take has respondents of its own, so the videos can be recorded in any
 * order and again.
 */
import { Take } from './recorder.mjs';
import { VIDEOS } from './videos.mjs';

const args = process.argv.slice(2);
const dry = args.includes('--dry');
const [work, ...numbers] = args.filter((arg) => arg !== '--dry');
if (!work || !numbers.length) {
  console.error('usage: node record.mjs <work folder> <number> [<number> ...] [--dry]');
  process.exit(2);
}
let failed = 0;
for (const number of numbers.map(Number)) {
  if (!VIDEOS[number]) {
    console.error(`there is no video ${number}`);
    process.exit(2);
  }
  const take = new Take(work, dry);
  await take.open();
  try {
    await VIDEOS[number](take);
  } catch (e) {
    failed++;
    console.error(`VIDEO ${number} FAILED: ${(e.message || String(e)).split('\n').slice(0, 6).join('\n')}`);
    await take.page.screenshot({ path: `${work}/failed-${number}.png` }).catch(() => {});
  }
  await take.close();
}
process.exit(failed ? 1 : 0);
