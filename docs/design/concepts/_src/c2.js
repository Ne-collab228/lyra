// Концепция 2 — «Афиша» (сцена / концерт)
const L = require('./lib');
const { icon, iconFill, star, starPathOnly, sparkle, statusBar, gestureBar, cv, page, rng } = L;

const K = { ink: '#100F0E', paper: '#F1EBDD', tom: '#FF4A2A', lime: '#D4FF3D', cob: '#2A3BFF', pink: '#FF9BC8', sun: '#FFC72C' };
const GRAIN = `url("data:image/svg+xml;utf8,<svg xmlns='http://www.w3.org/2000/svg' width='220' height='220'><filter id='n'><feTurbulence type='fractalNoise' baseFrequency='.85' numOctaves='2' stitchTiles='stitch'/><feColorMatrix values='0 0 0 0 0  0 0 0 0 0  0 0 0 0 0  0 0 0 .9 0'/></filter><rect width='100%' height='100%' filter='url(%23n)'/></svg>")`;

const CSS = `
.screen{background:${K.ink};color:${K.paper};font-family:Onest,sans-serif}
.grain{position:absolute;inset:0;background-image:${GRAIN};mix-blend-mode:multiply;opacity:.2;pointer-events:none;z-index:60}
.grain2{position:absolute;inset:0;background-image:${GRAIN};mix-blend-mode:screen;opacity:.07;pointer-events:none;z-index:61}
.abs{position:absolute}
.os{font-family:Oswald,sans-serif;font-weight:700;text-transform:uppercase;letter-spacing:-.005em}
.pf{font-family:'Playfair Display',serif;font-style:italic;font-weight:600}
.mono{font-family:'JetBrains Mono',monospace;font-size:10px;letter-spacing:.08em;text-transform:uppercase}
.hs{box-shadow:4px 4px 0 ${K.ink}}
@keyframes marq{from{transform:translateX(0)}to{transform:translateX(-50%)}}
@keyframes spin{to{transform:rotate(360deg)}}
.marq{display:flex;white-space:nowrap;width:max-content;animation:marq 14s linear infinite}
.spin{animation:spin 18s linear infinite}
.nav{position:absolute;left:0;right:0;bottom:0;height:70px;background:${K.paper};color:${K.ink};border-top:3px solid ${K.ink};display:flex;padding:0 6px;z-index:30}
.nav div{flex:1;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:3px;font:700 11px Oswald;text-transform:uppercase;letter-spacing:.06em;padding-bottom:16px;position:relative;opacity:.55}
.nav div.on{opacity:1}
.nav div.on::before{content:'';position:absolute;top:-3px;left:14px;right:14px;height:8px;background:${K.tom}}
.mini{position:absolute;left:10px;right:10px;bottom:78px;height:56px;background:${K.lime};color:${K.ink};border:2.5px solid ${K.ink};box-shadow:5px 5px 0 ${K.ink};display:flex;align-items:center;gap:11px;padding:0 10px 0 0;z-index:31}
.mini .cov{width:51px;height:51px;border-right:2.5px solid ${K.ink};flex:none}
.mini b{font:700 17px Oswald;text-transform:uppercase;display:block;line-height:1;letter-spacing:.01em}
.mini span{font:italic 600 13px 'Playfair Display'}
`;

function nav(on = 0) {
  const it = [['wave', 'Главная'], ['search', 'Поиск'], ['library', 'Коллекция'], ['profile', 'Профиль']];
  return `<div class="nav">${it.map((x, i) => `<div class="${i === on ? 'on' : ''}">${icon(x[0], 23, { sw: 2.1 })}<span>${x[1]}</span></div>`).join('')}</div>`;
}
function mini() {
  return `<div class="mini"><div class="cov">${cv('roof')}</div><div style="flex:1;min-width:0"><b>Танцы на крыше</b><span>Мария Лето</span></div>${icon('heart', 23, { sw: 2.2 })}<div style="width:36px;height:36px;border-radius:50%;background:${K.ink};display:flex;align-items:center;justify-content:center">${iconFill('pause', 16, K.lime)}</div>
  <div class="abs" style="left:0;bottom:0;height:4px;width:41%;background:${K.ink}"></div></div>`;
}
const ST = (c1 = K.lime) => [[0, c1], [1, c1]];

// ---------- HOME ----------
function home() {
  const ticker = (t, n = 6) => Array.from({ length: n }, () => `<span class="os" style="font-size:19px;padding:0 12px;display:flex;align-items:center;gap:22px">${t}<span style="display:flex">${sparkle(15, 'currentColor')}</span></span>`).join('');
  const tile = (ic, label, sub, bg, col, w, rot, ex = '') => `<div style="width:${w}px;height:60px;background:${bg};color:${col};transform:rotate(${rot}deg);display:flex;align-items:center;gap:9px;padding:0 12px;border:2.5px solid ${K.ink};box-shadow:3px 3px 0 ${K.ink};flex:none;${ex}">${icon(ic, 22, { sw: 2.2 })}<div><div class="os" style="font-size:17px;line-height:1">${label}</div>${sub ? `<div class="mono" style="font-size:9px;margin-top:3px;opacity:.75">${sub}</div>` : ''}</div></div>`;
  const body = `${statusBar(K.paper)}
  <div class="abs" style="left:18px;right:18px;top:36px;display:flex;justify-content:space-between;align-items:center">
    <div style="display:flex;align-items:baseline;gap:10px"><span class="os" style="font-size:25px;line-height:1">Алексей</span><span class="pf" style="font-size:15px;color:${K.lime}">добрый вечер</span></div>
    <div style="display:flex;gap:6px;align-items:center"><span class="os" style="font-size:13px;background:${K.paper};color:${K.ink};padding:4px 9px 3px">Для вас</span><span class="os" style="font-size:13px;padding:4px 9px 3px;border:1.5px solid rgba(241,235,221,.4);color:rgba(241,235,221,.7)">Тренды</span></div></div>
  <!-- HERO POSTER -->
  <div class="abs" style="left:0;right:0;top:84px;height:318px;background:${K.cob};overflow:hidden;border-bottom:3px solid ${K.ink}">
    <svg class="abs" width="412" height="318" style="left:0;top:0;opacity:.5">${(() => { let s = ''; for (let y = 0; y < 22; y++) for (let x = 0; x < 30; x++) { const cx = x * 14 + (y % 2) * 7, cy = y * 14; const d = Math.hypot(cx - 330, cy - 120) / 330; const r = Math.max(0, 5.2 * (1 - d) ** 1.3); if (r > 0.3) s += `<circle cx="${cx}" cy="${cy}" r="${r.toFixed(2)}"/>`; } return `<g fill="#1a22b8">${s}</g>`; })()}</svg>
    <div class="abs spin" style="left:150px;top:-16px;transform:rotate(10deg);animation-duration:120s">${starPathOnly(330, K.lime)}</div>
    <div class="abs" style="left:18px;top:12px;right:18px;display:flex;justify-content:space-between"><span class="mono" style="color:${K.paper}">Сцена 01 · Сегодня 21:40</span><span class="mono" style="color:${K.ink};font-weight:700">● Эфир · № 000417</span></div>
    <div class="abs os" style="left:14px;top:20px;font-size:132px;line-height:.82;color:${K.paper};letter-spacing:-.02em;text-shadow:5px 5px 0 ${K.ink}">Моя<br>волна</div>
    <div class="abs" style="left:-20px;right:-20px;top:236px;height:40px;background:${K.tom};color:${K.ink};transform:rotate(-3deg);border-top:2.5px solid ${K.ink};border-bottom:2.5px solid ${K.ink};overflow:hidden;display:flex;align-items:center"><div class="marq">${ticker('В дороге')}${ticker('Спокойное')}${ticker('Любимое')}</div></div>
    <div class="abs" style="left:18px;top:268px;height:42px;padding:0 17px 0 13px;background:${K.paper};color:${K.ink};border:2.5px solid ${K.ink};box-shadow:4px 4px 0 ${K.ink};display:flex;align-items:center;gap:9px" ><span class="os" style="font-size:18px;letter-spacing:.02em">Настроить</span>${icon('sliders', 20, { sw: 2.2 })}</div>
    <div class="abs" style="right:14px;top:228px;width:92px;height:92px">
      <svg class="spin abs" style="left:0;top:0;animation-duration:22s" width="92" height="92" viewBox="0 0 92 92"><defs><path id="ring" d="M46 46m-37 0a37 37 0 1 1 74 0a37 37 0 1 1-74 0"/></defs><circle cx="46" cy="46" r="45" fill="${K.ink}"/><text font-family="Oswald" font-weight="700" font-size="11" letter-spacing="2.4" fill="${K.lime}"><textPath href="#ring">ИГРАТЬ ВОЛНУ ✦ ИГРАТЬ ВОЛНУ ✦ ИГРАТЬ ВОЛНУ ✦</textPath></text></svg>
      <div class="abs" style="left:23px;top:23px;width:46px;height:46px;border-radius:50%;background:${K.lime};display:flex;align-items:center;justify-content:center">${iconFill('play', 22, K.ink, '', 'margin-left:2px')}</div></div>
  </div>
  <!-- QUICK -->
  <div class="abs" style="left:18px;right:18px;top:422px"><div class="mono" style="display:flex;justify-content:space-between;color:rgba(241,235,221,.55);margin-bottom:9px"><span>Быстрый доступ</span><span>06 билетов</span></div>
    <div style="display:flex;gap:9px;margin-bottom:10px">${tile('heart', 'Мне нравится', '312 треков', K.tom, K.ink, 178, -1.2)}${tile('history', 'История', '', K.paper, K.ink, 96, 1.4)}${tile('download', 'Скачано', '', K.lime, K.ink, 96, -.8)}</div>
    <div style="display:flex;gap:9px">${tile('library', 'Плейлисты', '', K.pink, K.ink, 118, .8)}${tile('album', 'Альбомы', '', 'transparent', K.paper, 110, -1, `border-color:${K.paper};box-shadow:3px 3px 0 ${K.paper}`)}${tile('profile', 'Артисты', '', K.sun, K.ink, 118, 1)}</div></div>
  <!-- SHELF -->
  <div class="abs" style="left:18px;right:18px;top:588px;display:flex;align-items:flex-end;justify-content:space-between"><div style="display:flex;align-items:baseline;gap:10px"><span class="pf" style="font-size:30px;color:${K.lime};line-height:1">01</span><span class="os" style="font-size:36px;line-height:.9">Слушать снова</span></div></div>
  <div class="abs" style="left:18px;top:638px;display:flex;gap:16px;align-items:flex-start">
   ${[['stations', 132, 0, -1.4], ['dots', 106, 14, 1], ['cobalt', 132, 4, -.6], ['ember', 106, 12, 1.2]].map(([k, s, mt, r]) => `<div style="margin-top:${mt}px;transform:rotate(${r}deg);flex:none"><div class="cov" style="width:${s}px;height:${s}px;border:2.5px solid ${K.paper};box-shadow:5px 5px 0 ${K.tom}">${cv(k)}</div></div>`).join('')}
  </div>
  ${mini()}${nav(0)}${gestureBar(K.ink)}<div class="grain"></div><div class="grain2"></div>`;
  return page('Lyra · Афиша · Главная', CSS, body, K.ink);
}

// ---------- PLAYER ----------
function player() {
  const ticks = Array.from({ length: 49 }, (_, i) => `<i style="position:absolute;left:${i * 7.5}px;bottom:0;width:2px;height:${i % 6 === 0 ? 14 : 8}px;background:${K.ink}"></i>`).join('');
  const body = `<div class="abs" style="inset:0;background:${K.tom}"></div>
  <svg class="abs" width="412" height="915" style="left:0;top:0;opacity:.22">${(() => { let s = ''; for (let y = 0; y < 66; y++) for (let x = 0; x < 30; x++) { const cx = x * 14 + (y % 2) * 7, cy = y * 14; const d = Math.hypot(cx - 60, cy - 840) / 560; const r = Math.max(0, 5.6 * (1 - d) ** 1.1); if (r > 0.3) s += `<circle cx="${cx}" cy="${cy}" r="${r.toFixed(2)}"/>`; } return `<g fill="#7a0f00">${s}</g>`; })()}</svg>
  ${statusBar(K.ink)}
  <div class="abs" style="left:14px;right:14px;top:36px;height:40px;display:flex;justify-content:space-between;align-items:center;color:${K.ink}">
    <div style="width:40px;display:flex;align-items:center">${icon('down', 28, { sw: 2.4 })}</div>
    <div style="text-align:center"><div class="os" style="font-size:19px;line-height:1;letter-spacing:.08em">Моя волна</div><div class="mono" style="margin-top:3px;font-size:9px">В дороге · Спокойное · Любимое</div></div>
    <div style="width:38px;height:38px;background:${K.ink};color:${K.lime};display:flex;align-items:center;justify-content:center">${icon('sliders', 20, { sw: 2.2 })}</div></div>
  <div class="abs" style="left:40px;top:96px;transform:rotate(-2.2deg)">
    <div class="cov" style="width:296px;height:296px;border:7px solid ${K.paper};box-shadow:9px 9px 0 ${K.ink}">${cv('roof')}</div>
    <div class="os abs" style="left:-14px;top:-12px;background:${K.cob};color:${K.paper};font-size:13px;padding:5px 10px 3px;transform:rotate(-4deg);letter-spacing:.06em;border:2px solid ${K.ink}">Сейчас в эфире</div>
    <div class="abs" style="right:-22px;bottom:-22px;width:68px;height:68px;border-radius:50%;background:${K.lime};border:2.5px solid ${K.ink};display:flex;align-items:center;justify-content:center;text-align:center;transform:rotate(12deg)" ><span class="os" style="font-size:12px;line-height:.95;color:${K.ink}">Нов<br>инка</span></div></div>
  <div class="abs os" style="left:20px;right:20px;top:416px;font-size:60px;line-height:.86;color:${K.ink};letter-spacing:-.01em">Танцы<br>на крыше</div>
  <div class="abs" style="left:20px;right:20px;top:524px;display:flex;justify-content:space-between;align-items:center;color:${K.ink}"><div class="pf" style="font-size:25px;line-height:1">Мария Лето</div>
    <div style="display:flex;gap:8px"><div style="width:46px;height:46px;border:2.5px solid ${K.ink};display:flex;align-items:center;justify-content:center">${icon('dislike', 22, { sw: 2.2 })}</div><div style="width:46px;height:46px;background:${K.ink};color:${K.tom};display:flex;align-items:center;justify-content:center">${icon('heart', 22, { sw: 2.2, fill: K.tom })}</div></div></div>
  <div class="abs" style="left:20px;right:20px;top:586px;color:${K.ink}">
    <div style="position:relative;height:32px;border-bottom:3px solid ${K.ink}"><div style="position:absolute;left:0;top:0;width:41%;height:32px;background:${K.lime}"></div>${ticks}<div style="position:absolute;left:41%;margin-left:-4px;top:-10px;width:8px;height:46px;background:${K.ink}"></div></div>
    <div class="mono" style="display:flex;justify-content:space-between;margin-top:9px;font-size:11px;font-weight:500"><span>01:23</span><span style="opacity:.65">−02:22</span></div></div>
  <div class="abs" style="left:20px;right:20px;top:660px;display:flex;align-items:center;justify-content:space-between;color:${K.ink}">
    <div style="width:56px;height:56px;border:2.5px solid ${K.ink};display:flex;align-items:center;justify-content:center">${iconFill('prev', 26, K.ink)}</div>
    <div style="width:92px;height:92px;border-radius:50%;background:${K.ink};display:flex;align-items:center;justify-content:center;box-shadow:6px 6px 0 ${K.paper};color:${K.lime}">${iconFill('pause', 38, K.lime)}</div>
    <div style="width:56px;height:56px;border:2.5px solid ${K.ink};display:flex;align-items:center;justify-content:center">${iconFill('next', 26, K.ink)}</div>
  </div>
  <div class="abs" style="left:-10px;right:-10px;top:768px;height:34px;background:${K.ink};color:${K.lime};transform:rotate(-1.5deg);overflow:hidden;display:flex;align-items:center"><div class="marq" style="animation-duration:20s">${Array.from({ length: 6 }, () => `<span class="os" style="font-size:16px;padding:0 10px;display:flex;align-items:center;gap:20px">Дальше в волне: Тёплый свет — Кассета<span style="display:flex">${sparkle(13, K.paper)}</span></span>`).join('')}</div></div>
  <div class="abs" style="left:20px;right:20px;bottom:36px;height:52px;display:flex;justify-content:space-between;align-items:center;color:${K.ink}">${[['queue', 'Очередь'], ['lyrics', 'Текст'], ['download', 'Скачать'], ['share', 'Поделиться']].map(([i, l]) => `<div style="display:flex;flex-direction:column;align-items:center;gap:5px">${icon(i, 22, { sw: 2.1 })}<span class="os" style="font-size:12px;letter-spacing:.06em">${l}</span></div>`).join('')}</div>
  ${gestureBar(K.ink)}<div class="grain"></div><div class="grain2"></div>`;
  return page('Lyra · Афиша · Плеер', CSS, body, K.tom);
}

// ---------- WAVE SHEET ----------
function wave() {
  const chip = (txt, on, bg, fg, ic) => `<div style="height:38px;padding:0 11px;display:inline-flex;align-items:center;gap:7px;margin:0 7px 9px 0;font:700 16px Oswald;text-transform:uppercase;letter-spacing:.03em;border:2.5px solid ${K.ink};background:${on ? bg : 'transparent'};color:${on ? fg : K.ink};${on ? `box-shadow:4px 4px 0 ${K.ink};transform:translate(-2px,-2px) rotate(-.6deg)` : ''}">${ic ? icon(ic, 18, { sw: 2.2 }) : ''}${txt}${on ? icon('check', 17, { sw: 3 }) : ''}</div>`;
  const sec = (n, title, bg, chips) => `<div style="margin-top:12px"><div style="display:flex;align-items:baseline;gap:9px;margin-bottom:8px"><span class="pf" style="font-size:26px;line-height:1;color:${K.tom}">${n}</span><span class="os" style="font-size:21px;line-height:1">${title}</span><i style="flex:1;height:2px;background:${K.ink}"></i></div>${chips}</div>`;
  const body = `${statusBar(K.paper)}
  <div class="abs" style="left:0;right:0;top:0;height:140px;background:${K.cob};overflow:hidden"><div class="abs os" style="left:14px;top:30px;font-size:132px;line-height:.82;color:${K.paper};opacity:.9">Моя<br>волна</div><div class="abs" style="left:190px;top:-10px;transform:rotate(10deg)">${starPathOnly(300, K.lime)}</div></div>
  <div class="abs" style="inset:0;background:rgba(16,15,14,.55)"></div>
  <div class="abs" style="left:0;right:0;top:92px;bottom:0;background:${K.paper};color:${K.ink};border-top:3px solid ${K.ink}">
    <div class="abs" style="left:0;right:0;top:-14px;height:14px;background:radial-gradient(circle at 8px 14px,${K.paper} 7px,transparent 7.5px) 0 0/16px 14px repeat-x;"></div>
    <div class="abs" style="left:18px;right:18px;top:22px;display:flex;justify-content:space-between;align-items:flex-start">
      <div><div class="mono" style="color:${K.tom};font-weight:700">Билет № 000417 · Вход свободный</div><div class="os" style="font-size:40px;line-height:.9;margin-top:5px;letter-spacing:-.01em">Настроить<br>волну</div></div>
      <div class="os" style="margin-top:4px;border:2.5px solid ${K.ink};padding:6px 10px 4px;font-size:15px;transform:rotate(3deg);display:flex;gap:6px;align-items:center">${icon('reset', 16, { sw: 2.4 })}Сбросить</div></div>
    <div class="abs" style="left:18px;right:10px;top:112px">
      ${sec('01', 'Занятие', 0, chip('Просыпаюсь', 0, K.lime, K.ink, 'sun') + chip('В дороге', 1, K.lime, K.ink, 'car') + chip('Работаю', 0, 0, 0, 'laptop') + chip('Тренируюсь', 0, 0, 0, 'dumbbell') + chip('Отдыхаю', 0, 0, 0, 'cup') + chip('Засыпаю', 0, 0, 0, 'moon'))}
      ${sec('02', 'Настроение', 0, chip('Бодрое') + chip('Весёлое') + chip('Спокойное', 1, K.pink, K.ink) + chip('Грустное'))}
      ${sec('03', 'Характер', 0, chip('Любимое', 1, K.tom, K.ink) + chip('Незнакомое') + chip('Популярное'))}
      ${sec('04', 'Язык', 0, chip('Русский', 1, K.cob, K.paper) + chip('Иностранный') + chip('Без слов'))}
    </div>
    <div class="abs" style="left:18px;right:18px;bottom:32px;height:56px;background:${K.ink};color:${K.lime};display:flex;align-items:center;justify-content:space-between;padding:0 20px;box-shadow:6px 6px 0 ${K.tom}"><span class="os" style="font-size:25px;letter-spacing:.02em">Применить и слушать</span><span style="display:flex">${icon('right', 30, { sw: 3 })}</span></div>
  </div>
  ${gestureBar(K.ink)}<div class="grain"></div><div class="grain2"></div>`;
  return page('Lyra · Афиша · Настройки волны', CSS, body, K.ink);
}

module.exports = { home, player, wave, meta: { stars: ST(K.lime), bg: K.cob } };
