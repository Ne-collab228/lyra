// Генерация мокапов: node build.js [1|2|3|overview]  (нужен playwright)
const fs = require('fs'), path = require('path');
const { chromium } = require('playwright');
const OUT = path.join(__dirname, '..');
const CONCEPTS = [
  { n: 1, slug: 'constellation', mod: './c1' },
  { n: 2, slug: 'afisha', mod: './c2' },
  { n: 3, slug: 'aura', mod: './c3' },
];
const SCREENS = ['home', 'player', 'wave'];

(async () => {
  const arg = process.argv[2];
  const b = await chromium.launch();
  const ctx = await b.newContext({ viewport: { width: 412, height: 915 }, deviceScaleFactor: 2, reducedMotion: 'reduce' });
  for (const c of CONCEPTS) {
    if (arg && arg !== String(c.n) && arg !== 'all') continue;
    if (arg === 'overview') continue;
    const m = require(c.mod);
    const dir = path.join(OUT, `${c.n}-${c.slug}`);
    fs.mkdirSync(dir, { recursive: true });
    for (const s of SCREENS) {
      const file = path.join(dir, `${s}.html`);
      fs.writeFileSync(file, m[s]());
      const pg = await ctx.newPage();
      await pg.goto('file://' + file);
      await pg.evaluate(() => document.fonts.ready);
      await pg.waitForTimeout(300);
      await pg.screenshot({ path: path.join(dir, `${s}.png`) });
      await pg.close();
      console.log('ok', c.n, s);
    }
  }
  if (!arg || arg === 'all' || arg === 'overview') {
    const ov = require('./overview');
    const file = path.join(OUT, '_overview.html');
    fs.writeFileSync(file, ov.html(CONCEPTS));/* _overview.html можно удалить после рендера */
    const pg = await (await b.newContext({ viewport: { width: 1560, height: 1000 }, deviceScaleFactor: 1.5 })).newPage();
    await pg.goto('file://' + file);
    await pg.evaluate(() => document.fonts.ready);
    await pg.waitForTimeout(500);
    await pg.screenshot({ path: path.join(OUT, 'overview.png'), fullPage: true });
    console.log('ok overview');
  }
  await b.close();
})();
