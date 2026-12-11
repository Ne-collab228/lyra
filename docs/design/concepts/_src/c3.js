// Концепция 3 — «Аура» (жидкое стекло)
const L = require('./lib');
const { icon, iconFill, star, starPathOnly, sparkle, statusBar, gestureBar, cv, page, rng, uid } = L;

const A = { base: '#130D1F', peach: '#FF8A5C', mag: '#FF3E96', ind: '#5B4BFF', lag: '#2EE6C5', vio: '#9A6BFF', text: '#FFFFFF' };
const STARS = [[0, '#FFC27A'], [0.5, '#FF5FA2'], [1, '#8F6BFF']];

function blobs(list) {
  return list.map(([x, y, r, c, o = .8]) => `<div class="abs" style="left:${x - r}px;top:${y - r}px;width:${2 * r}px;height:${2 * r}px;border-radius:50%;background:radial-gradient(circle at 50% 50%,${c} 0%,${c} 35%,transparent 72%);opacity:${o};filter:blur(34px)"></div>`).join('');
}

const CSS = `
.screen{background:${A.base};color:#fff;font-family:Manrope,sans-serif}
.abs{position:absolute}
.glass{background:linear-gradient(155deg,rgba(255,255,255,.17),rgba(255,255,255,.06) 55%,rgba(255,255,255,.10));border:1px solid rgba(255,255,255,.2);border-top-color:rgba(255,255,255,.42);border-left-color:rgba(255,255,255,.3);backdrop-filter:blur(26px) saturate(1.5);-webkit-backdrop-filter:blur(26px) saturate(1.5);box-shadow:0 18px 40px -12px rgba(10,4,30,.55),inset 0 1px 0 rgba(255,255,255,.28),inset 0 -8px 18px rgba(255,255,255,.03)}
.glass2{background:rgba(255,255,255,.09);border:1px solid rgba(255,255,255,.16);border-top-color:rgba(255,255,255,.3);backdrop-filter:blur(20px) saturate(1.4);box-shadow:inset 0 1px 0 rgba(255,255,255,.2)}
.noise{position:absolute;inset:0;pointer-events:none;opacity:.07;mix-blend-mode:overlay;background-image:url("data:image/svg+xml;utf8,<svg xmlns='http://www.w3.org/2000/svg' width='180' height='180'><filter id='n'><feTurbulence type='fractalNoise' baseFrequency='.8' numOctaves='2'/><feColorMatrix values='0 0 0 0 1  0 0 0 0 1  0 0 0 0 1  0 0 0 1 0'/></filter><rect width='100%' height='100%' filter='url(%23n)'/></svg>")}
.row{display:flex;align-items:center}
@keyframes drift{0%,100%{transform:translate(0,0) scale(1)}50%{transform:translate(10px,-8px) scale(1.06)}}
@keyframes drift2{0%,100%{transform:translate(0,0) scale(1.05)}50%{transform:translate(-12px,8px) scale(.96)}}
.d1{animation:drift 9s ease-in-out infinite}.d2{animation:drift2 11s ease-in-out infinite}
.nav{position:absolute;left:14px;right:14px;bottom:20px;height:62px;border-radius:31px;z-index:30;display:flex;padding:0 8px;align-items:center}
.nav div{flex:1;height:48px;border-radius:24px;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:2px;font:600 10px Manrope;color:rgba(255,255,255,.62)}
.nav div.on{color:#fff;background:linear-gradient(135deg,rgba(255,138,92,.85),rgba(255,62,150,.8) 60%,rgba(154,107,255,.8));box-shadow:0 8px 24px -4px rgba(255,62,150,.7),inset 0 1px 0 rgba(255,255,255,.5)}
.mini{position:absolute;left:14px;right:14px;bottom:92px;height:60px;border-radius:30px;z-index:31;display:flex;align-items:center;gap:11px;padding:0 10px 0 8px;overflow:hidden}
.mini .cov{width:44px;height:44px;border-radius:15px;flex:none;box-shadow:0 6px 16px rgba(0,0,0,.35)}
.mini b{display:block;font:700 14px Manrope}.mini span{font:500 12px Manrope;color:rgba(255,255,255,.65)}
`;

function nav(on = 0) {
  const it = [['wave', 'Главная'], ['search', 'Поиск'], ['library', 'Коллекция'], ['profile', 'Профиль']];
  return `<div class="nav glass">${it.map((x, i) => `<div class="${i === on ? 'on' : ''}">${icon(x[0], 22, { sw: 1.8 })}<span>${x[1]}</span></div>`).join('')}</div>`;
}
function mini() {
  return `<div class="mini glass"><div class="abs" style="left:-20px;top:-30px;width:120px;height:120px;opacity:.5;filter:blur(24px)">${cv('roof')}</div><div class="cov" style="position:relative">${cv('roof')}</div><div style="flex:1;min-width:0;position:relative"><b>Танцы на крыше</b><span>Мария Лето</span></div>
  <div style="position:relative;display:flex">${icon('heart', 22, { sw: 1.8 })}</div><div style="position:relative;width:40px;height:40px;border-radius:50%;background:#fff;display:flex;align-items:center;justify-content:center;box-shadow:0 6px 18px rgba(255,255,255,.35)">${iconFill('pause', 17, '#1a0f2b')}</div>
  <div class="abs" style="left:22px;right:22px;bottom:0;height:3px;border-radius:2px;background:rgba(255,255,255,.2)"><i style="display:block;width:41%;height:100%;border-radius:2px;background:#fff;box-shadow:0 0 8px #fff"></i></div></div>`;
}

// «капля»-орб с жидкими границами
function orb(size, seed = 1, id = uid('orb')) {
  const R = rng(seed);
  return `<svg width="${size}" height="${size}" viewBox="0 0 200 200" style="overflow:visible"><defs>
   <filter id="${id}" x="-30%" y="-30%" width="160%" height="160%"><feGaussianBlur stdDeviation="9"/><feColorMatrix values="1 0 0 0 0  0 1 0 0 0  0 0 1 0 0  0 0 0 22 -10"/></filter>
   <radialGradient id="${id}h" cx=".32" cy=".22" r=".8"><stop offset="0" stop-color="#fff" stop-opacity=".75"/><stop offset=".35" stop-color="#fff" stop-opacity=".08"/><stop offset="1" stop-color="#000" stop-opacity=".28"/></radialGradient>
   <linearGradient id="${id}g" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#FFB06B"/><stop offset=".45" stop-color="#FF4F9B"/><stop offset="1" stop-color="#6A55FF"/></linearGradient></defs>
   <g filter="url(#${id})"><circle cx="100" cy="100" r="62" fill="url(#${id}g)"/><circle cx="148" cy="70" r="30" fill="#FF8A5C"/><circle cx="60" cy="140" r="34" fill="#7B5BFF"/><circle cx="150" cy="142" r="26" fill="#FF3E96"/><circle cx="52" cy="62" r="22" fill="#FFB36B"/></g>
   <g style="mix-blend-mode:soft-light" opacity=".0"></g>
   <path d="M100 38c33 0 60 27 60 62s-27 62-60 62-62-27-62-62 29-62 62-62z" fill="url(#${id}h)" opacity=".55" transform="rotate(-18 100 100)"/></svg>`;
}

// ---------- HOME ----------
function home() {
  const tile = (ic, label, sub, w, h, tint, ex = '') => `<div class="glass" style="width:${w}px;height:${h}px;border-radius:28px;position:relative;overflow:hidden;flex:none;${ex}"><div class="abs" style="inset:0;background:radial-gradient(120px 90px at 0% 100%,${tint},transparent 70%);opacity:.7"></div>${h > 90 ? `<div class="abs" style="left:16px;top:14px;width:38px;height:38px;border-radius:50%;background:rgba(255,255,255,.18);display:flex;align-items:center;justify-content:center;box-shadow:inset 0 1px 0 rgba(255,255,255,.4)">${icon(ic, 20, { sw: 1.8 })}</div><div class="abs" style="left:16px;bottom:14px"><div style="font:300 38px/1 Manrope;letter-spacing:-.03em">${sub}</div><div style="font:600 14px Manrope;margin-top:3px">${label}</div></div>` : `<div class="abs row" style="inset:0;padding:0 ${w < 130 ? 12 : 14}px;gap:9px;${w < 130 ? 'flex-direction:column;justify-content:center;align-items:flex-start;gap:6px' : ''}">${icon(ic, 21, { sw: 1.8 })}<span style="font:600 ${w < 130 ? 13 : 14}px Manrope">${label}</span></div>`}</div>`;
  const body = `${blobs([[40, 210, 190, A.peach, .75], [380, 110, 160, A.mag, .7], [340, 520, 210, A.ind, .7], [30, 760, 150, A.lag, .32], [230, 860, 170, A.vio, .5]])}
  <div class="noise"></div>${statusBar()}
  <div class="abs row" style="left:22px;right:18px;top:38px;justify-content:space-between"><div><div style="font:500 13px Manrope;opacity:.7">Добрый вечер</div><div style="font:800 24px/1.1 Manrope;letter-spacing:-.02em;margin-top:2px">Алексей</div></div>
   <div class="row" style="gap:9px"><div class="glass" style="width:42px;height:42px;border-radius:50%;display:flex;align-items:center;justify-content:center">${icon('bell', 20, { sw: 1.7 })}</div><div style="width:42px;height:42px;border-radius:50%;background:linear-gradient(135deg,#FFB06B,#FF3E96);display:flex;align-items:center;justify-content:center;font:800 16px Manrope;box-shadow:0 8px 20px -4px rgba(255,62,150,.7),inset 0 1px 0 rgba(255,255,255,.5)">А</div></div></div>
  <div class="abs glass2" style="left:22px;top:92px;height:38px;border-radius:19px;padding:3px;display:flex;font:600 13.5px Manrope"><div style="padding:0 18px;border-radius:16px;display:flex;align-items:center;background:rgba(255,255,255,.95);color:#2a1740;box-shadow:0 4px 14px rgba(255,255,255,.3)">Для вас</div><div style="padding:0 18px;display:flex;align-items:center;opacity:.75">Тренды</div></div>
  <!-- hero -->
  <div class="abs glass" style="left:14px;right:14px;top:144px;height:300px;border-radius:40px;overflow:hidden">
    <div class="abs d1" style="left:128px;top:-30px">${orb(250, 1)}</div>
    <div class="abs" style="left:176px;top:26px;opacity:.92;filter:drop-shadow(0 6px 20px rgba(80,20,120,.45))">${star(130, [[0, 'rgba(255,255,255,.95)'], [1, 'rgba(255,255,255,.62)']])}</div>
    <div class="abs" style="left:22px;top:20px;height:28px;padding:0 12px 0 9px;border-radius:14px;display:flex;align-items:center;gap:6px;font:600 11.5px Manrope;background:rgba(255,255,255,.16);border:1px solid rgba(255,255,255,.25)"><span style="width:7px;height:7px;border-radius:50%;background:${A.lag};box-shadow:0 0 8px ${A.lag}"></span>В эфире</div>
    <div class="abs" style="left:22px;bottom:78px"><div style="font:800 34px/1 Manrope;letter-spacing:-.03em">Моя волна</div><div style="font:500 14px Manrope;opacity:.8;margin-top:8px">В дороге · Спокойное · Любимое</div></div>
    <div class="abs row" style="left:22px;right:22px;bottom:20px;justify-content:space-between">
      <div class="glass2 row" style="height:46px;padding:0 20px 0 16px;border-radius:23px;gap:9px;font:700 14.5px Manrope;background:rgba(255,255,255,.2)">${icon('sliders', 19, { sw: 1.9 })}Настроить</div>
      <div style="width:64px;height:64px;border-radius:50%;background:#fff;display:flex;align-items:center;justify-content:center;box-shadow:0 14px 34px -6px rgba(255,255,255,.5),0 0 0 8px rgba(255,255,255,.16)">${iconFill('play', 26, '#2a1240', '', 'margin-left:3px')}</div></div>
  </div>
  <!-- quick -->
  <div class="abs" style="left:14px;right:14px;top:458px">
   <div class="row" style="gap:10px;align-items:flex-start">${tile('heart', 'Мне нравится', '312', 178, 126, 'rgba(255,62,150,.9)')}<div style="display:flex;flex-direction:column;gap:8px">${tile('history', 'История', '', 170, 59, 'rgba(255,255,255,.4)')}${tile('download', 'Скачанное', '', 170, 59, 'rgba(46,230,197,.7)')}</div></div>
   <div class="row" style="gap:8px;margin-top:8px">${tile('library', 'Плейлисты', '', 117, 74, 'rgba(154,107,255,.8)')}${tile('album', 'Альбомы', '', 117, 74, 'rgba(255,138,92,.8)')}${tile('profile', 'Артисты', '', 117, 74, 'rgba(46,230,197,.6)')}</div></div>
  <div class="abs row" style="left:24px;right:20px;top:686px;justify-content:space-between"><div style="font:800 20px Manrope;letter-spacing:-.02em">Слушать снова</div><div style="width:30px;height:30px;border-radius:50%" class="glass2 row" ><span style="margin:0 auto;display:flex">${icon('right', 17)}</span></div></div>
  <div class="abs row" style="left:24px;top:730px;gap:14px;align-items:flex-start">
   ${['stations', 'coast', 'rib', 'mint'].map((k, i) => { const s = i % 2 ? 108 : 124; return `<div style="position:relative;flex:none;margin-top:${i % 2 ? 8 : 0}px"><div class="abs" style="left:6px;top:14px;width:${s - 12}px;height:${s - 12}px;border-radius:30px;overflow:hidden;filter:blur(18px);opacity:.75">${cv(k)}</div><div class="cov" style="position:relative;width:${s}px;height:${s}px;border-radius:30px;box-shadow:inset 0 1px 0 rgba(255,255,255,.5);outline:1px solid rgba(255,255,255,.22)">${cv(k)}<div class="abs" style="inset:0;background:linear-gradient(145deg,rgba(255,255,255,.28),transparent 45%)"></div></div></div>`; }).join('')}
  </div>
  ${mini()}${nav(0)}${gestureBar()}`;
  return page('Lyra · Аура · Главная', CSS, body, A.base);
}

// ---------- PLAYER ----------
function player() {
  const body = `<div class="abs" style="inset:-80px;filter:blur(60px) saturate(1.9);opacity:.95;transform:scale(1.2)">${cv('roof')}</div>
  <div class="abs" style="inset:0;background:linear-gradient(180deg,rgba(20,8,30,.25),rgba(20,8,30,.62) 55%,rgba(14,6,24,.88))"></div>
  ${blobs([[360, 760, 170, A.mag, .5], [20, 520, 140, A.ind, .45]])}
  <div class="noise"></div>${statusBar()}
  <div class="abs row" style="left:14px;right:14px;top:36px;height:44px;justify-content:space-between">
    <div class="glass2" style="width:42px;height:42px;border-radius:50%;display:flex;align-items:center;justify-content:center">${icon('down', 24, { sw: 2 })}</div>
    <div class="glass2 row" style="height:38px;padding:0 15px 0 11px;border-radius:19px;gap:8px;font:700 13px Manrope"><span style="display:flex;color:#FFC27A">${icon('wave', 19, { sw: 2 })}</span>Моя волна<span style="opacity:.5;font-weight:500">В дороге</span></div>
    <div class="glass2" style="width:42px;height:42px;border-radius:50%;display:flex;align-items:center;justify-content:center">${icon('sliders', 19, { sw: 1.9 })}</div></div>
  <div class="abs" style="left:38px;top:108px;width:336px;height:336px">
    <div class="abs" style="left:14px;top:40px;width:308px;height:308px;border-radius:52px;overflow:hidden;filter:blur(34px);opacity:.9">${cv('roof')}</div>
    <div class="cov abs" style="inset:0;border-radius:46px;box-shadow:0 30px 60px -16px rgba(0,0,0,.55),inset 0 1px 0 rgba(255,255,255,.6);outline:1px solid rgba(255,255,255,.3)">${cv('roof')}<div class="abs" style="inset:0;background:linear-gradient(135deg,rgba(255,255,255,.38),rgba(255,255,255,0) 40%,rgba(255,255,255,0) 70%,rgba(255,255,255,.12))"></div></div>
    <div class="abs glass2 row" style="right:14px;bottom:14px;height:34px;padding:0 12px;border-radius:17px;gap:6px;font:700 12px Manrope;background:rgba(20,10,30,.35)">${starPathOnly(14, '#fff')}Любимое</div></div>
  <div class="abs row" style="left:28px;right:24px;top:470px;justify-content:space-between;align-items:flex-start"><div><div style="font:800 28px/1.1 Manrope;letter-spacing:-.025em">Танцы на крыше</div><div style="font:500 17px Manrope;opacity:.7;margin-top:6px">Мария Лето</div></div>
    <div class="glass row" style="width:48px;height:48px;border-radius:50%;margin-top:2px"><span style="margin:0 auto;display:flex;color:#FF7AB0">${icon('heart', 23, { sw: 1.9, fill: '#FF7AB0' })}</span></div></div>
  <div class="abs" style="left:28px;right:28px;top:552px">
    <div style="position:relative;height:10px;border-radius:5px;background:rgba(255,255,255,.2);box-shadow:inset 0 1px 2px rgba(0,0,0,.3)"><div style="width:41%;height:100%;border-radius:5px;background:linear-gradient(90deg,#FFC27A,#fff);box-shadow:0 0 16px rgba(255,255,255,.7)"></div><div style="position:absolute;left:41%;top:-7px;margin-left:-12px;width:24px;height:24px;border-radius:50%;background:radial-gradient(circle at 35% 30%,#fff,#fde7f3);box-shadow:0 6px 16px rgba(0,0,0,.4),0 0 0 5px rgba(255,255,255,.18)"></div></div>
    <div class="row" style="justify-content:space-between;margin-top:14px;font:600 12.5px Manrope;opacity:.75"><span>1:23</span><span>−2:22</span></div></div>
  <div class="abs glass row" style="left:14px;right:14px;top:626px;height:100px;border-radius:50px;justify-content:space-between;padding:0 22px">
    <div style="width:44px;display:flex;justify-content:center;opacity:.8">${icon('dislike', 24, { sw: 1.8 })}</div>
    <div style="display:flex;opacity:.95">${iconFill('prev', 30, '#fff')}</div>
    <div style="width:76px;height:76px;border-radius:50%;background:linear-gradient(160deg,#fff,#ffe3f0);display:flex;align-items:center;justify-content:center;box-shadow:0 16px 40px -6px rgba(255,255,255,.55),0 0 0 8px rgba(255,255,255,.14),inset 0 -6px 12px rgba(255,120,170,.3)">${iconFill('pause', 32, '#2a1240')}</div>
    <div style="display:flex">${iconFill('next', 30, '#fff')}</div>
    <div style="width:44px;display:flex;justify-content:center;opacity:.8">${icon('queue', 24, { sw: 1.8 })}</div></div>
  <div class="abs glass2 row" style="left:14px;right:14px;top:748px;height:64px;border-radius:32px;gap:12px;padding:0 18px 0 9px"><div class="cov" style="width:46px;height:46px;border-radius:16px;flex:none">${cv('mint')}</div><div style="flex:1"><div style="font:600 11px Manrope;opacity:.55;letter-spacing:.06em;text-transform:uppercase">Дальше в волне</div><div style="font:700 15px Manrope;margin-top:2px">Тёплый свет <span style="font-weight:500;opacity:.65">· Кассета</span></div></div>${icon('right', 20, { sw: 2 })}</div>
  <div class="abs glass2 row" style="left:40px;right:40px;bottom:36px;height:48px;border-radius:24px;justify-content:space-around">${[['lyrics', 'Текст'], ['download', 'Скачать'], ['share', 'Поделиться']].map(([i, l]) => `<div class="row" style="gap:7px;font:600 13px Manrope;opacity:.9">${icon(i, 19, { sw: 1.8 })}${l}</div>`).join('')}</div>
  ${gestureBar()}`;
  return page('Lyra · Аура · Плеер', CSS, body, A.base);
}

// ---------- WAVE SHEET ----------
function wave() {
  const chip = (txt, on, ic) => `<div class="row" style="display:inline-flex;height:40px;padding:0 15px 0 ${ic ? 11 : 16}px;border-radius:20px;gap:7px;margin:0 7px 8px 0;font:${on ? 700 : 600} 14.5px Manrope;${on ? `background:linear-gradient(135deg,#FFA666,#FF3E96 60%,#8F6BFF);box-shadow:0 10px 26px -6px rgba(255,62,150,.8),inset 0 1px 0 rgba(255,255,255,.55);border:1px solid rgba(255,255,255,.35)` : `background:rgba(255,255,255,.08);border:1px solid rgba(255,255,255,.16);border-top-color:rgba(255,255,255,.28);box-shadow:inset 0 1px 0 rgba(255,255,255,.12)`}">${ic ? icon(ic, 19, { sw: 1.8, style: on ? '' : 'opacity:.75' }) : ''}${txt}</div>`;
  const sec = (title, hint, chips) => `<div style="margin-top:12px"><div class="row" style="justify-content:space-between;margin-bottom:8px"><span style="font:800 17px Manrope;letter-spacing:-.01em">${title}</span><span style="font:500 12px Manrope;opacity:.5">${hint}</span></div>${chips}</div>`;
  const body = `${blobs([[40, 210, 190, A.peach, .75], [380, 110, 160, A.mag, .7], [340, 520, 210, A.ind, .7], [30, 760, 150, A.lag, .32]])}
  <div class="noise"></div>${statusBar()}
  <div class="abs" style="left:14px;right:14px;top:34px;height:240px;border-radius:40px;overflow:hidden;opacity:.7"><div class="abs" style="left:128px;top:-10px">${orb(250, 1)}</div><div class="abs" style="left:176px;top:40px;opacity:.9">${star(130, [[0, 'rgba(255,255,255,.95)'], [1, 'rgba(255,255,255,.62)']])}</div></div>
  <div class="abs" style="inset:0;background:rgba(20,8,34,.28)"></div>
  <div class="abs" style="left:0;right:0;top:100px;bottom:0;border-radius:42px 42px 0 0;background:linear-gradient(180deg,rgba(255,255,255,.2),rgba(255,255,255,.09) 30%,rgba(40,22,70,.5));border:1px solid rgba(255,255,255,.22);border-top-color:rgba(255,255,255,.5);backdrop-filter:blur(40px) saturate(1.6);box-shadow:0 -20px 60px rgba(20,0,40,.4),inset 0 1px 0 rgba(255,255,255,.4)">
    <div class="abs" style="left:50%;margin-left:-22px;top:10px;width:44px;height:5px;border-radius:3px;background:rgba(255,255,255,.4)"></div>
    <div class="abs row" style="left:24px;right:22px;top:32px;justify-content:space-between;align-items:center"><div><div style="font:800 26px/1.1 Manrope;letter-spacing:-.03em">Настроить волну</div><div style="font:500 13px Manrope;opacity:.65;margin-top:5px">Подстраивается плавно, без пауз</div></div>
      <div class="glass2 row" style="height:36px;padding:0 14px 0 11px;border-radius:18px;gap:6px;font:600 13px Manrope">${icon('reset', 16, { sw: 2 })}Сбросить</div></div>
    <div class="abs" style="left:24px;right:12px;top:100px">
      ${sec('Занятие', 'выберите одно', chip('Просыпаюсь', 0, 'sun') + chip('В дороге', 1, 'car') + chip('Работаю', 0, 'laptop') + chip('Тренируюсь', 0, 'dumbbell') + chip('Отдыхаю', 0, 'cup') + chip('Засыпаю', 0, 'moon'))}
      ${sec('Настроение', '', chip('Бодрое') + chip('Весёлое') + chip('Спокойное', 1) + chip('Грустное'))}
      ${sec('Характер', '', chip('Любимое', 1) + chip('Незнакомое') + chip('Популярное'))}
      ${sec('Язык', '', chip('Русский', 1) + chip('Иностранный') + chip('Без слов'))}
    </div>
    <div class="abs row" style="left:20px;right:20px;bottom:36px;height:58px;border-radius:29px;justify-content:center;gap:10px;background:linear-gradient(160deg,#fff,#ffe6f1);color:#2a1240;font:800 16.5px Manrope;box-shadow:0 18px 40px -8px rgba(255,255,255,.5),0 0 0 6px rgba(255,255,255,.12),inset 0 -6px 12px rgba(255,120,170,.25)">${iconFill('play', 17, '#2a1240')}Применить и слушать</div>
  </div>${gestureBar()}`;
  return page('Lyra · Аура · Настройки волны', CSS, body, A.base);
}

module.exports = { home, player, wave, meta: { stars: STARS, bg: A.base } };
