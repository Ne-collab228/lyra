// Общая библиотека для мокапов Lyra: звезда, иконки, обложки, статус-бар.
const fs = require('fs'), path = require('path');
const P = JSON.parse(fs.readFileSync(path.join(__dirname, 'star-path.json')));

// ---------- PRNG ----------
function rng(seed) { let s = seed >>> 0 || 1; return () => ((s = Math.imul(s ^ (s >>> 15), 1 | s) + 0x6D2B79F5 | 0), ((s ^ (s >>> 7)) >>> 0) / 4294967296); }

// ---------- Звезда Lyra ----------
// viewBox звезды: bbox исходного контура
const SB = P.bbox; // [x0,y0,x1,y1]
const STAR_VB = `${SB[0]} ${SB[1]} ${SB[2] - SB[0]} ${SB[3] - SB[1]}`;
let _id = 0; const uid = (p = 'u') => `${p}${++_id}`;
// star(w, stops, {angle}) -> inline svg. stops: [[0,'#..'],[1,'#..']]; направление: слева-снизу -> справа-сверху
function star(w, stops, opt = {}) {
  const id = uid('sg');
  const h = w * (SB[3] - SB[1]) / (SB[2] - SB[0]);
  const x1 = SB[0], y1 = SB[3], x2 = SB[2], y2 = SB[1];
  const fill = opt.fill || `url(#${id})`;
  return `<svg class="${opt.cls || ''}" style="${opt.style || ''}" width="${w}" height="${h.toFixed(1)}" viewBox="${STAR_VB}" xmlns="http://www.w3.org/2000/svg"><defs><linearGradient id="${id}" gradientUnits="userSpaceOnUse" x1="${x1}" y1="${y1}" x2="${x2}" y2="${y2}">${(stops || []).map(s => `<stop offset="${s[0]}" stop-color="${s[1]}"/>`).join('')}</linearGradient></defs><path d="${P.raw}" fill="${fill}" ${opt.stroke ? `stroke="${opt.stroke}" stroke-width="${opt.sw || 8}" fill-opacity="${opt.fo ?? 0}"` : ''}/></svg>`;
}
function starPathOnly(w, fill, cls = '', style = '') {
  const h = w * (SB[3] - SB[1]) / (SB[2] - SB[0]);
  return `<svg class="${cls}" style="${style}" width="${w}" height="${h.toFixed(1)}" viewBox="${STAR_VB}"><path d="${P.raw}" fill="${fill}"/></svg>`;
}
// четырёхлучевая «искра»
function sparkle(size, color, cls = '', style = '') {
  return `<svg class="${cls}" style="${style}" width="${size}" height="${size}" viewBox="-10 -10 20 20"><path d="M0-10C.8-3 3-.8 10 0 3 .8.8 3 0 10-.8 3-3 .8-10 0-3-.8-.8-3 0-10z" fill="${color}"/></svg>`;
}

// ---------- Иконки (24px, линейные) ----------
const I = {
  heart: 'M12 20.4S4.6 15.9 4.6 10.2A4.2 4.2 0 0 1 12 7.7a4.2 4.2 0 0 1 7.4 2.5c0 5.700-7.400 10.200-7.400 10.200z',
  play: 'M8.200 5.300v13.400l10.800-6.700z',
  pause: 'M7 5h3.400v14H7zM13.600 5H17v14h-3.400z',
  next: 'M6 6l9.500 6L6 18zM17.500 6H20v12h-2.500z',
  prev: 'M18 6l-9.500 6L18 18zM6.500 6H4v12h2.500z',
  shuffle: 'M3 7h3.300c2 0 3.200 1 4.300 2.700l2.600 3.600c1.100 1.700 2.300 2.700 4.300 2.700H21M3 17h3.300c2 0 3.200-1 4.300-2.700M13.200 10.700C14.300 9 15.500 8 17.500 8H21M18.500 5.500L21 8l-2.500 2.500M18.500 13.500L21 16l-2.500 2.500',
  repeat: 'M4 11V9.500A2.500 2.500 0 0 1 6.500 7H19M16 4l3 3-3 3M20 13v1.500a2.500 2.500 0 0 1-2.500 2.500H5M8 20l-3-3 3-3',
  queue: 'M4 6.500h12M4 11.500h12M4 16.500h6.500M15.500 14v6.500l5-3.250z',
  lyrics: 'M5 5.500h14a1 1 0 0 1 1 1v8.500a1 1 0 0 1-1 1h-6.800L8 19.500V16H5a1 1 0 0 1-1-1V6.500a1 1 0 0 1 1-1zM8 9.500h8M8 12.500h5',
  download: 'M12 4v11M7.500 10.500L12 15l4.500-4.500M5 19.500h14',
  share: 'M12 15V4M8 7.500L12 3.500l4 4M7 11H6a1.500 1.500 0 0 0-1.500 1.500v6A1.500 1.500 0 0 0 6 20h12a1.500 1.500 0 0 0 1.500-1.500v-6A1.500 1.500 0 0 0 18 11h-1',
  search: 'M16 16l4.500 4.500M11 4.500a6.500 6.500 0 1 0 0 13 6.500 6.500 0 0 0 0-13z',
  home: 'M4 11l8-6.500L20 11v8a1 1 0 0 1-1 1h-4.500v-5.500h-5V20H5a1 1 0 0 1-1-1z',
  library: 'M5 5v14M9.500 5v14M14 6.500l4.800 12.500',
  profile: 'M12 5a3.500 3.500 0 1 0 0 7 3.500 3.500 0 0 0 0-7zM5 20c.8-3.600 3.600-5.500 7-5.500s6.200 1.900 7 5.500',
  sliders: 'M4 7h8M17 7h3M4 17h3M12 17h8M14.500 4.800a2.200 2.200 0 1 0 0 4.400 2.200 2.200 0 0 0 0-4.400zM9.500 14.800a2.200 2.200 0 1 0 0 4.400 2.200 2.200 0 0 0 0-4.400z',
  history: 'M4 12a8 8 0 1 0 2.400-5.700M4 4.800v4.700h4.700M12 8v4.500l3 1.800',
  down: 'M6 9.500l6 6 6-6',
  right: 'M9.500 6l6 6-6 6',
  more: 'M12 6.200v.01M12 12v.01M12 17.800v.01',
  dislike: 'M14 4H7a1.500 1.500 0 0 0-1.500 1.200l-1.200 6A1.500 1.500 0 0 0 5.800 13H10l-.8 4a1.800 1.800 0 0 0 3.200 1.400L16 13V4zM16 4h3.500v9H16',
  wave: 'M3 9c2.500-3 4.500 3 7 0s4.500 3 7 0c1.500-1.500 2.500-1.500 4 0M3 15c2.500-3 4.500 3 7 0s4.500 3 7 0c1.500-1.500 2.500-1.500 4 0',
  album: 'M12 4a8 8 0 1 0 0 16 8 8 0 0 0 0-16zM12 10.200a1.800 1.800 0 1 0 0 3.600 1.800 1.800 0 0 0 0-3.600z',
  bell: 'M6 16.500V11a6 6 0 0 1 12 0v5.500l1.500 1.500h-15zM10 20.500h4',
  note: 'M9 17.500V6l10-2v11.500M9 17.500a2.500 2.500 0 1 1-5 0 2.500 2.500 0 0 1 5 0zM19 15.500a2.500 2.500 0 1 1-5 0 2.500 2.500 0 0 1 5 0z',
  sun: 'M12 8a4 4 0 1 0 0 8 4 4 0 0 0 0-8zM12 3v2M12 19v2M3 12h2M19 12h2M5.600 5.600L7 7M17 17l1.400 1.400M5.600 18.400L7 17M17 7l1.400-1.400',
  car: 'M5 16.500V12l1.800-4.500a1.500 1.500 0 0 1 1.400-1h7.600a1.500 1.500 0 0 1 1.400 1L19 12v4.500M4 12h16M7.500 16.500v2M16.500 16.500v2M7.500 14.300v.01M16.500 14.300v.01',
  laptop: 'M5.500 6h13a1 1 0 0 1 1 1v8h-15V7a1 1 0 0 1 1-1zM3 18.500h18',
  dumbbell: 'M6.500 8v8M17.500 8v8M3.500 10v4M20.500 10v4M6.500 12h11',
  cup: 'M5 9h11v5a4 4 0 0 1-4 4H9a4 4 0 0 1-4-4zM16 10.500h1.500a2 2 0 0 1 0 4H16M8 4.500v2M12 4.500v2',
  moon: 'M19.500 14.500A8 8 0 0 1 9.500 4.500a8 8 0 1 0 10 10z',
  close: 'M6 6l12 12M18 6L6 18',
  check: 'M5 12.500l4.500 4.500L19 7.500',
  plus: 'M12 5v14M5 12h14',
  reset: 'M4 12a8 8 0 1 1 2.400 5.700M4 19.200v-4.700h4.700',
  spark: 'M12 3C12.800 9 15 11.200 21 12c-6 .8-8.200 3-9 9-.8-6-3-8.200-9-9 6-.8 8.200-3 9-9z',
  clock: 'M12 4a8 8 0 1 0 0 16 8 8 0 0 0 0-16zM12 8v4.500l3 1.500',
  mic: 'M12 4a3 3 0 0 0-3 3v5a3 3 0 0 0 6 0V7a3 3 0 0 0-3-3zM6 11.500a6 6 0 0 0 12 0M12 17.500V21',
  globe: 'M12 4a8 8 0 1 0 0 16 8 8 0 0 0 0-16zM4 12h16M12 4c2.500 2.500 3.500 5 3.500 8s-1 5.500-3.500 8c-2.500-2.500-3.500-5-3.500-8s1-5.500 3.500-8z',
  fire: 'M12 3c.5 3.500 4.500 5.500 4.500 10a4.500 4.500 0 0 1-9 0c0-1.800.8-3 1.800-4 .2 1.200.8 1.800 1.500 2 0-3 .2-5.500 1.200-8z',
  leaf: 'M5 19c0-9 5-14 14-14 0 9-5 14-14 14zM5 19l7-7',
  star: 'M12 3.500l2.600 5.600 6.100.7-4.500 4.200 1.200 6L12 17l-5.400 3 1.200-6-4.500-4.200 6.100-.7z',
};
function icon(name, size = 24, o = {}) {
  const sw = o.sw ?? 1.7, color = o.color || 'currentColor', fill = o.fill || 'none';
  return `<svg class="${o.cls || ''}" style="${o.style || ''}" width="${size}" height="${size}" viewBox="0 0 24 24" fill="${fill}" stroke="${color}" stroke-width="${sw}" stroke-linecap="round" stroke-linejoin="round"><path d="${I[name]}"/></svg>`;
}
function iconFill(name, size = 24, color = 'currentColor', cls = '', style = '') {
  return `<svg class="${cls}" style="${style}" width="${size}" height="${size}" viewBox="0 0 24 24" fill="${color}" stroke="${color}" stroke-width="1.2" stroke-linejoin="round" stroke-linecap="round"><path d="${I[name]}"/></svg>`;
}

// ---------- Системные панели ----------
function statusBar(color = '#fff') {
  return `<div class="sb" style="color:${color}"><span class="sb-t">21:40</span><span class="sb-r">
  <svg width="17" height="12" viewBox="0 0 17 12" fill="${color}"><rect x="0" y="8" width="3" height="4" rx=".8"/><rect x="4.600" y="5.500" width="3" height="6.500" rx=".8"/><rect x="9.200" y="3" width="3" height="9" rx=".8"/><rect x="13.800" y="0" width="3" height="12" rx=".8"/></svg>
  <svg width="16" height="12" viewBox="0 0 16 12" fill="none" stroke="${color}" stroke-width="1.700" stroke-linecap="round"><path d="M1 4.200a10 10 0 0 1 14 0M3.500 6.800a6.500 6.500 0 0 1 9 0M6 9.300a3 3 0 0 1 4 0"/></svg>
  <svg width="26" height="12" viewBox="0 0 26 12" fill="none"><rect x=".5" y=".5" width="22" height="11" rx="3.200" stroke="${color}" opacity=".6"/><rect x="2" y="2" width="15" height="8" rx="2" fill="${color}"/><rect x="23.500" y="4" width="2" height="4" rx="1" fill="${color}" opacity=".6"/></svg></span></div>`;
}
function gestureBar(color = '#fff') { return `<div class="gb"><i style="background:${color}"></i></div>`; }

// ---------- Обложки (генеративные) ----------
// kinds: sun, orbits, mesh, ribbons, bauhaus, halftone, waves, skyline, bloom, grid, tide
function cover(kind, c, seed = 1) {
  const R = rng(seed * 977 + 13), id = uid('cv');
  const [a, b, d, e] = c;
  const open = `<svg viewBox="0 0 100 100" width="100%" height="100%" preserveAspectRatio="xMidYMid slice" xmlns="http://www.w3.org/2000/svg" style="display:block">`;
  const lg = (n, x1, y1, x2, y2, s1, s2) => `<linearGradient id="${id}${n}" x1="${x1}" y1="${y1}" x2="${x2}" y2="${y2}"><stop offset="0" stop-color="${s1}"/><stop offset="1" stop-color="${s2}"/></linearGradient>`;
  let body = '';
  switch (kind) {
    case 'sun': {
      body = `<defs>${lg('s', 0, 0, 0, 1, a, b)}${lg('u', 0, 0, 0, 1, d, e)}<clipPath id="${id}c"><circle cx="50" cy="48" r="26"/></clipPath></defs>
      <rect width="100" height="100" fill="url(#${id}s)"/><circle cx="50" cy="48" r="26" fill="url(#${id}u)"/>
      <g clip-path="url(#${id}c)" fill="${a}">${[0, 1, 2, 3, 4, 5].map(i => `<rect x="20" y="${52 + i * 4.600}" width="60" height="${0.8 + i * 0.7}"/>`).join('')}</g>
      <rect y="74" width="100" height="26" fill="${b}"/><rect y="74" width="100" height=".8" fill="${e}" opacity=".7"/>
      <g stroke="${e}" stroke-width=".5" opacity=".35">${[78, 82, 87, 93].map(y => `<path d="M0 ${y}H100"/>`).join('')}</g>`; break;
    }
    case 'orbits': {
      body = `<defs>${lg('s', 0, 0, 1, 1, a, b)}<radialGradient id="${id}r" cx=".35" cy=".35"><stop offset="0" stop-color="${e}"/><stop offset="1" stop-color="${d}"/></radialGradient></defs>
      <rect width="100" height="100" fill="url(#${id}s)"/>
      ${[44, 36, 28, 20].map((r, i) => `<circle cx="${50 + i * 3}" cy="${52 - i * 2}" r="${r}" fill="none" stroke="${i % 2 ? e : d}" stroke-width="${0.5 + i * 0.3}" opacity="${0.35 + i * 0.15}"/>`).join('')}
      <circle cx="62" cy="38" r="12" fill="url(#${id}r)"/>`; break;
    }
    case 'mesh': {
      body = `<defs><filter id="${id}f" x="-50%" y="-50%" width="200%" height="200%"><feGaussianBlur stdDeviation="11"/></filter></defs>
      <rect width="100" height="100" fill="${a}"/><g filter="url(#${id}f)"><circle cx="${20 + R() * 20}" cy="${20 + R() * 15}" r="30" fill="${b}"/><circle cx="${65 + R() * 20}" cy="${40 + R() * 20}" r="30" fill="${d}"/><circle cx="${30 + R() * 30}" cy="${85}" r="28" fill="${e}"/></g>`; break;
    }
    case 'ribbons': {
      let s = '';
      for (let i = 0; i < 7; i++) { const y = 8 + i * 14; s += `<path d="M-5 ${y + 12}C20 ${y - 14} 45 ${y + 30} 70 ${y} S105 ${y + 10} 110 ${y - 6}V120H-5z" fill="${[b, d, e, a, b, d, e][i]}" opacity="${0.55 + (i % 3) * 0.15}"/>`; }
      body = `<rect width="100" height="100" fill="${a}"/>${s}`; break;
    }
    case 'bauhaus': {
      body = `<rect width="100" height="100" fill="${a}"/>
      <path d="M0 0h50v50A50 50 0 0 1 0 0z" fill="${b}" transform="translate(0 0)"/><path d="M100 0v50H50A50 50 0 0 1 100 0z" fill="${d}"/>
      <circle cx="25" cy="75" r="25" fill="${e}"/><path d="M50 100V50h50a50 50 0 0 1-50 50z" fill="${b}"/><circle cx="25" cy="75" r="9" fill="${a}"/>`; break;
    }
    case 'halftone': {
      let s = '';
      for (let y = 0; y < 14; y++) for (let x = 0; x < 14; x++) { const cx = 4 + x * 7.2, cy = 4 + y * 7.2; const t = Math.hypot(cx - 70, cy - 35) / 80; const r = Math.max(0.3, 3.600 * (1 - t) ** 1.2); s += `<circle cx="${cx.toFixed(1)}" cy="${cy.toFixed(1)}" r="${r.toFixed(2)}"/>`; }
      body = `<rect width="100" height="100" fill="${a}"/><g fill="${b}">${s}</g><circle cx="70" cy="35" r="10" fill="${d}"/>`; break;
    }
    case 'waves': {
      let s = '';
      for (let i = 0; i < 9; i++) { const y = 20 + i * 9; s += `<path d="M0 ${y}C16 ${y - 10} 30 ${y + 10} 50 ${y}S84 ${y - 10} 100 ${y}V100H0z" fill="${[b, d, e][i % 3]}" opacity="${0.35 + i * 0.07}"/>`; }
      body = `<defs>${lg('s', 0, 0, 0, 1, a, b)}</defs><rect width="100" height="100" fill="url(#${id}s)"/>${s}`; break;
    }
    case 'skyline': {
      let s = ''; let x = 0;
      while (x < 100) { const w = 7 + R() * 9, h = 20 + R() * 45; s += `<rect x="${x.toFixed(1)}" y="${(100 - h).toFixed(1)}" width="${(w - 1).toFixed(1)}" height="${h.toFixed(1)}" fill="${R() > .5 ? d : e}"/>`; for (let k = 0; k < 6; k++) if (R() > .45) s += `<rect x="${(x + 1.500 + (k % 2) * 3).toFixed(1)}" y="${(100 - h + 4 + Math.floor(k / 2) * 6).toFixed(1)}" width="1.600" height="2.600" fill="${a}" opacity=".9"/>`; x += w; }
      body = `<defs>${lg('s', 0, 0, 0, 1, a, b)}</defs><rect width="100" height="100" fill="url(#${id}s)"/><circle cx="72" cy="26" r="9" fill="${e}" opacity=".9"/>${s}`; break;
    }
    case 'bloom': {
      let s = ''; for (let i = 0; i < 8; i++) s += `<ellipse cx="50" cy="30" rx="9" ry="24" fill="${[b, d, e][i % 3]}" opacity=".72" transform="rotate(${i * 45} 50 50)"/>`;
      body = `<rect width="100" height="100" fill="${a}"/>${s}<circle cx="50" cy="50" r="6" fill="${a}"/>`; break;
    }
    case 'grid': {
      let s = ''; for (let i = 0; i < 6; i++) for (let j = 0; j < 6; j++) { const k = (i * 7 + j * 3 + seed) % 5; if (k < 3) s += `<rect x="${6 + i * 15}" y="${6 + j * 15}" width="13" height="13" rx="${k === 0 ? 6.5 : k === 1 ? 2 : 0}" fill="${[b, d, e][k]}"/>`; }
      body = `<rect width="100" height="100" fill="${a}"/>${s}`; break;
    }
    case 'tide': {
      body = `<defs>${lg('s', 0, 0, 1, 1, a, b)}<radialGradient id="${id}g" cx=".5" cy=".5" r=".5"><stop offset="0" stop-color="${e}"/><stop offset="1" stop-color="${e}" stop-opacity="0"/></radialGradient></defs>
      <rect width="100" height="100" fill="url(#${id}s)"/><circle cx="50" cy="55" r="46" fill="url(#${id}g)" opacity=".8"/>
      <path d="M0 60C20 45 35 75 55 60S85 50 100 62V100H0z" fill="${d}" opacity=".85"/><path d="M0 72C25 58 40 85 62 72S90 66 100 76V100H0z" fill="${a}" opacity=".7"/>`; break;
    }
    default: body = `<rect width="100" height="100" fill="${a}"/>`;
  }
  return open + body + '</svg>';
}

// ---------- Контент ----------
const COVERS = {
  tram: ['skyline', ['#2a1b5e', '#ff7a5c', '#4b2e8f', '#ffd36e'], 3],
  stations: ['sun', ['#ff9a62', '#b43d7a', '#ffd58a', '#7a2a7e'], 1],
  roof: ['bauhaus', ['#f4e9d2', '#ff5a3c', '#1f3bd6', '#f2b705'], 2],
  glow: ['mesh', ['#13213f', '#2ee6c5', '#8b7cff', '#ff7ab6'], 4],
  night: ['orbits', ['#0f1a3f', '#6a4cff', '#2ee6c5', '#e9f3ff'], 5],
  coast: ['tide', ['#0a2f4a', '#35c4d0', '#0f6f7e', '#ffe6a8'], 6],
  dots: ['halftone', ['#ff4b2b', '#2a0d3a', '#ffd23f', '#fff'], 7],
  bloom: ['bloom', ['#1b2a2f', '#ff8fb3', '#ffd36e', '#7fe3c8'], 8],
  rib: ['ribbons', ['#241046', '#ff6b9a', '#7b5bff', '#ffb36b'], 9],
  waves: ['waves', ['#0b1c3a', '#3a7bff', '#2ee6c5', '#8b7cff'], 10],
  grid: ['grid', ['#17142b', '#ff8a4c', '#8b7cff', '#2ee6c5'], 11],
  mint: ['mesh', ['#0e3b3a', '#9af0c8', '#f5e9a8', '#4ab5a2'], 12],
  ember: ['sun', ['#2b0f24', '#ff5a3c', '#ffb347', '#d6336c'], 13],
  dusk: ['waves', ['#3a1552', '#ff7a8a', '#ffb88c', '#8b7cff'], 14],
  moss: ['bloom', ['#10281f', '#5bd68b', '#c8f169', '#2ee6c5'], 15],
  cobalt: ['grid', ['#0d1b6b', '#2b4bff', '#ffd23f', '#ff7ab6'], 16],
};
const cv = (k) => cover(COVERS[k][0], COVERS[k][1], COVERS[k][2]);

const BASE_CSS = `
@import url(../fonts/fonts.css);
*{box-sizing:border-box;margin:0;padding:0}
html,body{width:412px;height:915px;overflow:hidden;background:#000;-webkit-font-smoothing:antialiased}
.screen{position:relative;width:412px;height:915px;overflow:hidden}
.sb{position:absolute;left:0;right:0;top:0;height:30px;padding:8px 22px 0 24px;display:flex;justify-content:space-between;align-items:center;font:600 12px/1 Onest,sans-serif;z-index:50}
.sb-r{display:flex;gap:6px;align-items:center}
.gb{position:absolute;left:0;right:0;bottom:0;height:22px;display:flex;justify-content:center;align-items:flex-end;padding-bottom:7px;z-index:50}
.gb i{display:block;width:120px;height:4px;border-radius:2px;opacity:.55}
.cov{overflow:hidden}
.cov svg{width:100%;height:100%}
@media (prefers-reduced-motion:reduce){*{animation:none!important}}
`;
function page(title, css, body, bg = '#000') {
  return `<!doctype html><html lang="ru"><head><meta charset="utf-8"><title>${title}</title><meta name="viewport" content="width=412,height=915"><style>${BASE_CSS}${css}</style></head><body style="background:${bg}"><div class="screen">${body}</div></body></html>`;
}

module.exports = { rng, star, starPathOnly, sparkle, icon, iconFill, I, statusBar, gestureBar, cover, cv, COVERS, page, uid, P };
