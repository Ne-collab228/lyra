// Концепция 1 — «Созвездие»
const L = require('./lib');
const { icon, iconFill, star, sparkle, statusBar, gestureBar, cv, page, rng } = L;

const C = { void: '#070A14', deep: '#0B1022', text: '#E9F0FF', dim: '#8D9AB8', lag: '#2EE6C5', vio: '#8B7CFF', nova: '#FF8FC0', line: 'rgba(170,196,255,.20)' };
const STARS = [[0, C.lag], [0.5, '#4FB2F5'], [1, C.vio]];

function dust(seed = 4, n = 110, w = 412, h = 915, sp = 5) {
  const R = rng(seed); let s = '';
  for (let i = 0; i < n; i++) {
    const x = R() * w, y = R() * h, r = R() < 0.1 ? 1.5 : R() < 0.4 ? 1 : 0.6, o = 0.25 + R() * 0.6;
    const col = R() < 0.18 ? C.lag : R() < 0.3 ? '#b8a9ff' : '#dfe9ff';
    s += `<circle cx="${x.toFixed(1)}" cy="${y.toFixed(1)}" r="${r}" fill="${col}" opacity="${o.toFixed(2)}"/>`;
  }
  for (let i = 0; i < sp; i++) s += `<g transform="translate(${(R() * w).toFixed(0)} ${(R() * h).toFixed(0)})" opacity=".7"><path d="M0-6C.5-1.500 1.500-.5 6 0 1.500.5.500 1.500 0 6-.5 1.500-1.500.5-6 0-1.500-.5-.5-1.500 0-6z" fill="#e9f0ff"/></g>`;
  return `<svg class="dust" width="${w}" height="${h}" viewBox="0 0 ${w} ${h}">${s}</svg>`;
}

const CSS = `
body{background:${C.void}}
.screen{background:
 radial-gradient(420px 340px at 88% 6%,rgba(139,124,255,.28),transparent 70%),
 radial-gradient(380px 360px at -8% 34%,rgba(46,230,197,.16),transparent 70%),
 radial-gradient(500px 420px at 70% 96%,rgba(139,124,255,.20),transparent 70%),${C.void};color:${C.text};font-family:Onest,sans-serif}
.dust{position:absolute;inset:0;pointer-events:none}
.mono{font-family:'JetBrains Mono',monospace;font-size:10px;letter-spacing:.14em;text-transform:uppercase;color:${C.dim}}
.abs{position:absolute}
.hair{border:1px solid ${C.line}}
.glass{background:linear-gradient(160deg,rgba(255,255,255,.08),rgba(255,255,255,.025));border:1px solid rgba(190,210,255,.16);backdrop-filter:blur(14px)}
.disp{font-family:Unbounded,sans-serif}
.nav{position:absolute;left:0;right:0;bottom:0;height:72px;background:linear-gradient(0deg,rgba(7,10,20,.97) 55%,rgba(7,10,20,0));display:flex;justify-content:space-around;padding:10px 12px 0;z-index:30}
.nav div{display:flex;flex-direction:column;align-items:center;gap:5px;font:500 10px Onest;color:${C.dim};width:78px;position:relative}
.nav div.on{color:${C.text}}
.nav div.on::after{content:'';position:absolute;top:-10px;width:26px;height:2px;border-radius:2px;background:linear-gradient(90deg,${C.lag},${C.vio});box-shadow:0 0 12px ${C.lag}}
.nav div.on svg{filter:drop-shadow(0 0 6px rgba(46,230,197,.7));color:${C.lag}}
.mini{position:absolute;left:12px;right:12px;bottom:74px;height:58px;border-radius:30px;z-index:31;display:flex;align-items:center;gap:12px;padding:0 14px 0 7px;background:linear-gradient(100deg,rgba(40,34,96,.78),rgba(14,22,48,.82));border:1px solid rgba(160,180,255,.22);box-shadow:0 10px 30px rgba(0,0,0,.5)}
.mini .ring{position:relative;width:44px;height:44px;flex:none}
.mini .ring .cov{position:absolute;inset:5px;border-radius:50%}
.mini .t{flex:1;min-width:0}
.mini .t b{display:block;font:600 14px Onest;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.mini .t span{font:400 12px Onest;color:${C.dim}}
@keyframes spin{to{transform:rotate(360deg)}}
@keyframes twinkle{0%,100%{opacity:.35}50%{opacity:1}}
@keyframes pulse{0%,100%{transform:scale(1);opacity:.55}50%{transform:scale(1.12);opacity:.9}}
.orbit{transform-origin:206px 148px;animation:spin 90s linear infinite}
.orbit.r{animation-direction:reverse;animation-duration:140s}
.tw{animation:twinkle 3.2s ease-in-out infinite}
.pul{animation:pulse 4s ease-in-out infinite;transform-origin:center}
`;

function nav(on = 0) {
  const items = [['wave', 'Главная'], ['search', 'Поиск'], ['library', 'Коллекция'], ['profile', 'Профиль']];
  return `<div class="nav">${items.map((it, i) => `<div class="${i === on ? 'on' : ''}">${icon(it[0], 24, { sw: 1.6 })}<span>${it[1]}</span></div>`).join('')}</div>`;
}
function mini(pct = .38) {
  const r = 20, c = 2 * Math.PI * r;
  return `<div class="mini"><div class="ring"><svg width="44" height="44" viewBox="0 0 44 44" style="position:absolute;inset:0;transform:rotate(-90deg)"><circle cx="22" cy="22" r="${r}" fill="none" stroke="rgba(255,255,255,.14)" stroke-width="2"/><circle cx="22" cy="22" r="${r}" fill="none" stroke="${C.lag}" stroke-width="2" stroke-linecap="round" stroke-dasharray="${(c * pct).toFixed(1)} ${c}" style="filter:drop-shadow(0 0 4px ${C.lag})"/></svg><div class="cov">${cv('night')}</div></div>
  <div class="t"><b>Ночной рейс</b><span>Радио Луна</span></div>${icon('heart', 22, { sw: 1.6, color: C.nova })}<div style="width:38px;height:38px;border-radius:50%;background:linear-gradient(135deg,${C.lag},${C.vio});display:flex;align-items:center;justify-content:center">${iconFill('pause', 18, '#071018')}</div></div>`;
}

// ---------- HOME ----------
function home() {
  // орбиты
  const nodes = [
    { a: -160, o: 0, cov: 'tram', s: 40 }, { a: -35, o: 0, cov: 'stations', s: 34 },
    { a: 40, o: 1, cov: 'coast', s: 30 }, { a: 150, o: 1, cov: 'glow', s: 38 },
    { a: 205, o: 2, cov: 'dusk', s: 26 }, { a: -120, o: 0, cov: 'bloom', s: 28 },
  ];
  const orb = [[178, 112], [128, 82], [84, 54]];
  const HY = 100, rot = -14 * Math.PI / 180;
  const pt = (n) => { const [rx, ry] = orb[n.o]; const t = n.a * Math.PI / 180; const x = rx * Math.cos(t), y = ry * Math.sin(t); return [206 + x * Math.cos(rot) - y * Math.sin(rot), 148 + x * Math.sin(rot) + y * Math.cos(rot)]; };
  const pts = nodes.map(pt);
  const links = [[0, 5], [5, 1], [1, 2], [2, 4], [4, 3], [3, 0], [5, 4]];
  const hero = `<svg class="abs" style="left:0;top:${HY}px" width="412" height="300" viewBox="0 0 412 300" overflow="visible">
   <defs><radialGradient id="hg" cx=".5" cy=".5" r=".5"><stop offset="0" stop-color="${C.vio}" stop-opacity=".55"/><stop offset=".55" stop-color="${C.lag}" stop-opacity=".12"/><stop offset="1" stop-color="${C.lag}" stop-opacity="0"/></radialGradient>
   <linearGradient id="lk" x1="0" y1="1" x2="1" y2="0"><stop offset="0" stop-color="${C.lag}"/><stop offset="1" stop-color="${C.vio}"/></linearGradient></defs>
   <circle cx="206" cy="148" r="150" fill="url(#hg)" class="pul"/>
   <g transform="rotate(-14 206 148)">
   ${orb.map(([rx, ry], i) => `<ellipse cx="206" cy="148" rx="${rx}" ry="${ry}" fill="none" stroke="rgba(180,205,255,${.22 - i * .04})" stroke-width="1" ${i === 1 ? 'stroke-dasharray="2 6"' : i === 2 ? 'stroke-dasharray="1 4"' : ''}/>`).join('')}
   </g>
   ${links.map(([a, b]) => `<path d="M${pts[a][0].toFixed(1)} ${pts[a][1].toFixed(1)}L${pts[b][0].toFixed(1)} ${pts[b][1].toFixed(1)}" stroke="rgba(190,215,255,.38)" stroke-width=".8"/>`).join('')}
   ${pts.map(([x, y], i) => `<g class="tw" style="animation-delay:${i * .5}s"><circle cx="${x.toFixed(1)}" cy="${y.toFixed(1)}" r="${nodes[i].s / 2 + 3}" fill="none" stroke="rgba(190,215,255,.35)" stroke-width=".8"/></g>`).join('')}
   </svg>
   ${pts.map(([x, y], i) => `<div class="abs cov" style="left:${(x - nodes[i].s / 2).toFixed(1)}px;top:${(HY + y - nodes[i].s / 2).toFixed(1)}px;width:${nodes[i].s}px;height:${nodes[i].s}px;border-radius:50%;box-shadow:0 0 18px rgba(139,124,255,.45)">${cv(nodes[i].cov)}</div>`).join('')}
   <div class="abs" style="left:${206 - 74}px;top:${HY + 148 - 73}px;filter:drop-shadow(0 0 22px rgba(46,230,197,.45)) drop-shadow(0 0 40px rgba(139,124,255,.5))">${star(148, STARS)}</div>
   <div class="abs" style="left:${206 - 74 + 148 * .56 - 25}px;top:${HY + 148 - 73 + 146 * .40 - 25}px;width:50px;height:50px;border-radius:50%;background:rgba(8,12,28,.82);border:1px solid rgba(255,255,255,.35);display:flex;align-items:center;justify-content:center;box-shadow:0 0 24px rgba(8,12,28,.7)">${iconFill('play', 22, '#fff', '', 'margin-left:2px')}</div>`;

  const qlNodes = [['heart', 'Мне нравится', 62, 14, C.nova], ['history', 'История', 206, 38, C.lag], ['download', 'Скачанное', 350, 6, C.lag], ['library', 'Плейлисты', 350, 108, C.vio], ['album', 'Альбомы', 206, 124, C.vio], ['profile', 'Артисты', 62, 100, C.lag]];
  const qlLinks = [[0, 1], [1, 2], [2, 3], [3, 4], [4, 5], [5, 0], [1, 4]];
  const ql = `<div class="abs" style="left:0;top:470px;width:412px;height:200px">
  <svg class="abs" width="412" height="190" style="left:0;top:0">${qlLinks.map(([a, b]) => `<path d="M${qlNodes[a][2]} ${qlNodes[a][3] + 22}L${qlNodes[b][2]} ${qlNodes[b][3] + 22}" stroke="rgba(190,215,255,.26)" stroke-width=".8" stroke-dasharray="${(a + b) % 3 ? '' : '3 4'}"/>`).join('')}</svg>
  ${qlNodes.map(([ic, lb, x, y, col]) => `<div class="abs" style="left:${x - 40}px;top:${y}px;width:80px;text-align:center"><div class="glass" style="width:44px;height:44px;border-radius:50%;margin:0 auto;display:flex;align-items:center;justify-content:center;color:${col};box-shadow:0 0 20px ${col}22">${icon(ic, 21, { sw: 1.6 })}</div><div style="font:500 11.5px Onest;margin-top:7px;color:${C.text}">${lb}</div></div>`).join('')}
  </div>`;

  const body = `${dust(7)}${statusBar()}
  <div class="abs" style="left:24px;top:40px"><div class="mono" style="letter-spacing:.1em;text-transform:none;font-size:12px;font-family:Onest;color:${C.dim}">Добрый вечер,</div><div class="disp" style="font-weight:300;font-size:23px;margin-top:3px;letter-spacing:-.01em">Алексей</div></div>
  <div class="abs glass" style="right:20px;top:42px;width:40px;height:40px;border-radius:50%;display:flex;align-items:center;justify-content:center;color:${C.text}">${icon('bell', 19)}</div>
  <div class="abs glass" style="right:68px;top:42px;width:40px;height:40px;border-radius:50%;display:flex;align-items:center;justify-content:center;font:600 14px Unbounded;color:${C.lag}">А</div>
  <div class="abs" style="left:24px;top:98px;display:flex;gap:22px;align-items:center;font:500 14px Onest"><span style="position:relative">Для вас<i style="position:absolute;left:0;right:0;bottom:-8px;height:2px;border-radius:2px;background:linear-gradient(90deg,${C.lag},${C.vio})"></i></span><span style="color:${C.dim}">Тренды</span></div>
  ${hero}
  <div class="abs" style="left:24px;top:394px;right:24px">
    <div class="mono" style="color:${C.lag}">Эфир · 21:40 · в сети 2 418</div>
    <div class="disp" style="font-weight:300;font-size:32px;line-height:1.05;margin-top:7px;letter-spacing:-.02em">Моя волна</div>
    <div style="font:400 13px Onest;color:${C.dim};margin-top:7px">В дороге<span style="color:${C.vio};margin:0 7px">✦</span>Спокойное<span style="color:${C.vio};margin:0 7px">✦</span>Любимое</div>
  </div>
  <div class="abs" style="right:24px;top:418px;height:44px;padding:0 18px 0 14px;border-radius:22px;display:flex;align-items:center;gap:9px;font:600 13.5px Onest;background:linear-gradient(#0A0E1E,#0A0E1E) padding-box,linear-gradient(120deg,${C.lag},${C.vio}) border-box;border:1.2px solid transparent;box-shadow:0 0 22px rgba(46,230,197,.2)"><span style="color:${C.lag}">${icon('sliders', 19)}</span>Настроить</div>
  ${ql}
  <div class="abs" style="left:24px;top:682px;right:24px;display:flex;justify-content:space-between;align-items:flex-end"><div><div class="mono">02 / Продолжить</div><div class="disp" style="font-weight:400;font-size:18px;margin-top:6px">Слушать снова</div></div>${icon('right', 20, { color: C.dim })}</div>
  <div class="abs" style="left:24px;top:736px;display:flex;gap:16px;align-items:flex-start">
   ${[['glow', 92], ['coast', 78], ['rib', 92], ['mint', 70]].map(([k, s], i) => `<div style="margin-top:${i % 2 ? 10 : 0}px"><div class="cov" style="width:${s}px;height:${s}px;border-radius:50%;box-shadow:0 8px 30px rgba(0,0,0,.5);outline:1px solid rgba(190,210,255,.18);outline-offset:4px">${cv(k)}</div></div>`).join('')}
  </div>
  ${mini()}${nav(0)}${gestureBar()}`;
  return page('Lyra · Созвездие · Главная', CSS, body, C.void);
}

// ---------- PLAYER ----------
function player() {
  const cx = 206, cy = 262, R = 160;
  const pct = .38, ang = -90 + 360 * pct, ax = cx + R * Math.cos(ang * Math.PI / 180), ay = cy + R * Math.sin(ang * Math.PI / 180);
  const circ = 2 * Math.PI * R;
  const ticks = Array.from({ length: 120 }, (_, i) => { const t = i / 120 * 2 * Math.PI - Math.PI / 2; const r1 = R + 9, r2 = R + (i % 10 === 0 ? 15 : 12); return `<path d="M${(cx + r1 * Math.cos(t)).toFixed(1)} ${(cy + r1 * Math.sin(t)).toFixed(1)}L${(cx + r2 * Math.cos(t)).toFixed(1)} ${(cy + r2 * Math.sin(t)).toFixed(1)}" stroke="rgba(190,215,255,${i / 120 < pct ? .55 : .18})" stroke-width="${i % 10 === 0 ? 1.4 : 1}"/>`; }).join('');
  // спутник (следующий трек)
  const sa = 128 * Math.PI / 180, sx = cx + R * Math.cos(sa), sy = cy + R * Math.sin(sa);
  const nextRow = [['rib', 'Танцы на крыше', 'Мария Лето'], ['mint', 'Тёплый свет', 'Кассета'], ['waves', 'Между станций', 'Северный Ветер'], ['dusk', 'Город не спит', 'Hotel Dacha']];
  const body = `<div class="abs" style="inset:0;background:radial-gradient(520px 420px at 50% 30%,rgba(106,76,255,.45),transparent 70%),radial-gradient(300px 260px at 20% 52%,rgba(46,230,197,.14),transparent 70%)"></div>${dust(11, 130, 412, 915, 2)}${statusBar()}
  <div class="abs" style="left:14px;right:14px;top:36px;height:44px;display:flex;align-items:center;justify-content:space-between">
    <div style="width:40px;height:40px;display:flex;align-items:center;justify-content:center">${icon('down', 26)}</div>
    <div style="text-align:center"><div class="mono" style="color:${C.lag}">✦ Моя волна</div><div style="font:500 12.5px Onest;margin-top:4px;color:${C.dim}">В дороге · Спокойное</div></div>
    <div class="glass" style="width:40px;height:40px;border-radius:50%;display:flex;align-items:center;justify-content:center;color:${C.lag}">${icon('sliders', 19)}</div></div>
  <svg class="abs" style="left:0;top:0" width="412" height="520" viewBox="0 0 412 520">
   <defs><linearGradient id="pg" x1="0" y1="1" x2="1" y2="0"><stop offset="0" stop-color="${C.lag}"/><stop offset="1" stop-color="${C.vio}"/></linearGradient></defs>
   ${ticks}
   <circle cx="${cx}" cy="${cy}" r="${R}" fill="none" stroke="rgba(190,215,255,.16)" stroke-width="1"/>
   <circle cx="${cx}" cy="${cy}" r="${R}" fill="none" stroke="url(#pg)" stroke-width="2.4" stroke-linecap="round" stroke-dasharray="${(circ * pct).toFixed(1)} ${circ}" transform="rotate(-90 ${cx} ${cy})" style="filter:drop-shadow(0 0 6px ${C.lag})"/>
   <circle cx="${ax.toFixed(1)}" cy="${ay.toFixed(1)}" r="14" fill="${C.lag}" opacity=".18"/></svg>
  <div class="abs" style="left:${ax - 11}px;top:${ay - 11}px;filter:drop-shadow(0 0 8px ${C.lag})">${sparkle(22, '#fff')}</div>
  <div class="abs cov" style="left:${cx - 134}px;top:${cy - 134}px;width:268px;height:268px;border-radius:50%;box-shadow:0 0 0 6px rgba(255,255,255,.04),0 24px 70px rgba(80,60,220,.55),0 0 100px rgba(139,124,255,.35)">${cv('tram')}</div>
  <div class="abs cov" style="left:${sx - 19}px;top:${sy - 19}px;width:38px;height:38px;border-radius:50%;outline:2px solid ${C.void};box-shadow:0 0 0 3.500px rgba(190,215,255,.4),0 0 20px rgba(139,124,255,.6)">${cv('rib')}</div>
  <div class="abs" style="left:24px;right:24px;top:444px;display:flex;align-items:flex-start;justify-content:space-between">
    <div><div class="disp" style="font-weight:400;font-size:25px;letter-spacing:-.02em;line-height:1.1">Последний<br>трамвай</div><div style="font:400 15px Onest;color:${C.dim};margin-top:9px;display:flex;align-items:center;gap:6px">Тихие Города ${icon('right', 15, { color: C.dim })}</div></div>
    <div style="display:flex;gap:10px;margin-top:2px"><div class="glass" style="width:44px;height:44px;border-radius:50%;display:flex;align-items:center;justify-content:center;color:${C.nova};box-shadow:0 0 22px rgba(255,143,192,.28)">${icon('heart', 21, { fill: C.nova })}</div></div>
  </div>
  <div class="abs" style="left:24px;right:24px;top:538px;display:flex;justify-content:space-between" ><span class="mono" style="color:${C.text}">01:23</span><span class="mono">−02:22</span></div>
  <div class="abs" style="left:24px;right:24px;top:566px;display:flex;align-items:center;justify-content:space-between">
    <div style="width:44px;height:44px;display:flex;align-items:center;justify-content:center;color:${C.dim}">${icon('dislike', 23)}</div>
    <div style="width:48px;height:48px;display:flex;align-items:center;justify-content:center">${iconFill('prev', 28, C.text)}</div>
    <div style="width:74px;height:74px;border-radius:50%;background:linear-gradient(135deg,${C.lag},${C.vio});display:flex;align-items:center;justify-content:center;box-shadow:0 0 0 7px rgba(139,124,255,.14),0 0 44px rgba(46,230,197,.4)">${iconFill('pause', 30, '#061018')}</div>
    <div style="width:48px;height:48px;display:flex;align-items:center;justify-content:center">${iconFill('next', 28, C.text)}</div>
    <div style="width:44px;height:44px;display:flex;align-items:center;justify-content:center;color:${C.dim}">${icon('queue', 23)}</div>
  </div>
  <div class="abs" style="left:24px;right:24px;top:668px;height:1px;background:linear-gradient(90deg,transparent,${C.line},transparent)"></div>
  <div class="abs" style="left:24px;right:24px;top:688px"><div class="mono" style="display:flex;justify-content:space-between"><span>Дальше в волне</span><span style="color:${C.lag}">4 из ∞</span></div>
   <svg class="abs" width="364" height="20" style="left:0;top:48px"><path d="M26 10C80 0 100 20 150 10S250 0 300 10" fill="none" stroke="rgba(190,215,255,.3)" stroke-dasharray="2 4"/></svg>
   <div style="display:flex;justify-content:space-between;margin-top:20px">${nextRow.map(([k, t, a], i) => `<div style="width:86px;text-align:center"><div class="cov" style="width:${[52, 46, 52, 44][i]}px;height:${[52, 46, 52, 44][i]}px;border-radius:50%;margin:${[0, 4, 0, 6][i]}px auto 0;outline:1px solid rgba(190,215,255,.3);outline-offset:3px">${cv(k)}</div><div style="font:500 11px Onest;margin-top:${[11, 7, 11, 5][i] + 3}px;white-space:nowrap">${t}</div><div style="font:400 10.5px Onest;color:${C.dim};margin-top:2px">${a}</div></div>`).join('')}</div></div>
  <div class="abs" style="left:24px;right:24px;bottom:34px;display:flex;justify-content:space-between;color:${C.dim}">
    ${[['lyrics', 'Текст'], ['download', 'Скачать'], ['share', 'Поделиться'], ['more', 'Ещё']].map(([i, l]) => `<div style="display:flex;align-items:center;gap:7px;font:500 12px Onest">${icon(i, 18)}${l}</div>`).join('')}</div>
  ${gestureBar()}`;
  return page('Lyra · Созвездие · Плеер', CSS, body, C.void);
}

// ---------- WAVE SHEET ----------
function wave() {
  const chip = (txt, on, ic) => `<div style="height:40px;padding:0 15px 0 ${ic ? 11 : 16}px;border-radius:20px;display:inline-flex;align-items:center;gap:8px;font:${on ? 600 : 500} 14px Onest;margin:0 8px 10px 0;${on ? `background:linear-gradient(#10172F,#10172F) padding-box,linear-gradient(120deg,${C.lag},${C.vio}) border-box;border:1.3px solid transparent;box-shadow:0 0 24px rgba(46,230,197,.28);color:#fff` : `border:1px solid rgba(180,200,255,.18);background:rgba(255,255,255,.03);color:#C5D0EA`}">${ic ? `<span style="color:${on ? C.lag : C.dim};display:flex">${icon(ic, 18, { sw: 1.6 })}</span>` : ''}${txt}${on ? `<span style="margin-left:-1px;color:${C.lag};display:flex">${sparkle(11, C.lag)}</span>` : ''}</div>`;
  const sec = (n, title, chips) => `<div style="margin-top:20px"><div class="mono" style="display:flex;gap:10px;align-items:center"><span style="color:${C.lag}">${n}</span><span>${title}</span><i style="flex:1;height:1px;background:linear-gradient(90deg,${C.line},transparent)"></i></div><div style="margin-top:13px">${chips}</div></div>`;
  const body = `${dust(7)}${statusBar()}
  <div class="abs" style="inset:0;opacity:.5;filter:blur(2px)">
   <div class="abs" style="left:24px;top:40px"><div class="disp" style="font-weight:300;font-size:23px">Алексей</div></div>
   <div class="abs" style="left:${206 - 74}px;top:${122 + 75}px;opacity:.8">${star(148, STARS)}</div>
   ${[['tram', 40, 96, 170], ['stations', 34, 300, 200], ['glow', 38, 70, 280]].map(([k, s, x, y]) => `<div class="abs cov" style="left:${x}px;top:${y}px;width:${s}px;height:${s}px;border-radius:50%">${cv(k)}</div>`).join('')}</div>
  <div class="abs" style="inset:0;background:rgba(4,6,14,.62)"></div>
  <div class="abs" style="left:0;right:0;top:118px;bottom:0;border-radius:30px 30px 0 0;background:radial-gradient(360px 220px at 100% 0%,rgba(139,124,255,.3),transparent 70%),radial-gradient(300px 220px at 0% 30%,rgba(46,230,197,.10),transparent 70%),#0A0E20;border-top:1px solid rgba(180,200,255,.22);box-shadow:0 -20px 60px rgba(120,100,255,.25);overflow:hidden">
   ${dust(21, 60, 412, 800, 0)}
   <div class="abs" style="left:50%;margin-left:-20px;top:10px;width:40px;height:4px;border-radius:2px;background:rgba(190,210,255,.3)"></div>
   <div class="abs" style="left:24px;right:24px;top:30px;display:flex;justify-content:space-between;align-items:center">
     <div style="display:flex;align-items:center;gap:12px"><div style="filter:drop-shadow(0 0 10px rgba(46,230,197,.55))">${star(40, STARS)}</div><div><div class="disp" style="font-weight:300;font-size:21px;letter-spacing:-.01em">Настроить волну</div><div style="font:400 12px Onest;color:${C.dim};margin-top:4px">Меняется на лету, без пауз</div></div></div>
     <div style="display:flex;align-items:center;gap:6px;color:${C.dim};font:500 13px Onest">${icon('reset', 16)}Сбросить</div></div>
   <div class="abs" style="left:24px;right:12px;top:100px">
    ${sec('01', 'Занятие', chip('Просыпаюсь', 0, 'sun') + chip('В дороге', 1, 'car') + chip('Работаю', 0, 'laptop') + chip('Тренируюсь', 0, 'dumbbell') + chip('Отдыхаю', 0, 'cup') + chip('Засыпаю', 0, 'moon'))}
    ${sec('02', 'Настроение', chip('Бодрое', 0) + chip('Весёлое', 0) + chip('Спокойное', 1) + chip('Грустное', 0))}
    ${sec('03', 'Характер', chip('Любимое', 1) + chip('Незнакомое', 0) + chip('Популярное', 0))}
    ${sec('04', 'Язык', chip('Русский', 1) + chip('Иностранный', 0) + chip('Без слов', 0))}
   </div>
   <div class="abs" style="left:20px;right:20px;bottom:36px;height:56px;border-radius:28px;background:linear-gradient(110deg,${C.lag},#4FB2F5 50%,${C.vio});display:flex;align-items:center;justify-content:center;gap:10px;font:700 16px Onest;color:#06101A;box-shadow:0 10px 40px rgba(46,230,197,.35),0 0 60px rgba(139,124,255,.3)">${iconFill('play', 18, '#06101A')}Применить и слушать</div>
  </div>${gestureBar()}`;
  return page('Lyra · Созвездие · Настройки волны', CSS, body, C.void);
}

module.exports = { home, player, wave, meta: { stars: STARS, bg: C.void } };
