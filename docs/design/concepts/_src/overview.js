const L = require('./lib');
const { star, starPathOnly } = L;
const INFO = {
  1: { name: 'Созвездие', tag: 'Lyra как карта звёздного неба: орбиты, нити-созвездия, свечение и звёздная пыль.', bg: '#070A14', fg: '#E9F0FF', accent: '#2EE6C5',
    pal: [['#070A14', 'Космос'], ['#2EE6C5', 'Лагуна'], ['#8B7CFF', 'Фиолет'], ['#FF8FC0', 'Нова'], ['#E9F0FF', 'Звёздная пыль']],
    fonts: 'Unbounded · Onest · JetBrains Mono', logo: (w) => star(w, [[0, '#2EE6C5'], [.5, '#4FB2F5'], [1, '#8B7CFF']]), logoBg: 'radial-gradient(circle at 70% 30%,#241d5c,#070A14 70%)' },
  2: { name: 'Афиша', tag: 'Концертный плакат: крупная типографика, контрастные поля цвета, зерно и «билеты».', bg: '#F1EBDD', fg: '#100F0E', accent: '#FF4A2A',
    pal: [['#100F0E', 'Чернила'], ['#F1EBDD', 'Бумага'], ['#FF4A2A', 'Томат'], ['#D4FF3D', 'Кислота'], ['#2A3BFF', 'Кобальт']],
    fonts: 'Oswald · Playfair Display · Onest · JetBrains Mono', logo: (w) => starPathOnly(w, '#D4FF3D'), logoBg: '#2A3BFF' },
  3: { name: 'Аура', tag: 'Жидкое стекло: цветные пятна из обложки, матовые слои с blur, мягкий объём и морфинг.', bg: '#130D1F', fg: '#fff', accent: '#FF3E96',
    pal: [['#130D1F', 'Слива'], ['#FF8A5C', 'Персик'], ['#FF3E96', 'Магента'], ['#5B4BFF', 'Индиго'], ['#2EE6C5', 'Лагуна']],
    fonts: 'Manrope', logo: (w) => star(w, [[0, '#FFC27A'], [.5, '#FF5FA2'], [1, '#8F6BFF']]), logoBg: 'radial-gradient(circle at 30% 20%,#FF8A5C,#FF3E96 45%,#5B4BFF)' },
};
exports.html = (C) => `<!doctype html><html lang="ru"><head><meta charset="utf-8"><style>
@import url(fonts/fonts.css);
*{box-sizing:border-box;margin:0;padding:0}
body{width:1476px;background:#0c0c10;color:#fff;font-family:Onest,sans-serif;padding:56px 64px 40px}
h1{font:300 40px Unbounded;letter-spacing:-.02em}
.sub{font:400 17px Onest;color:#9aa0b4;margin-top:10px;max-width:900px;line-height:1.5}
.row{margin-top:60px;padding-top:36px;border-top:1px solid rgba(255,255,255,.12)}
.hd{display:flex;gap:28px;align-items:center;margin-bottom:28px}
.lg{width:92px;height:92px;border-radius:26px;display:flex;align-items:center;justify-content:center;flex:none;box-shadow:0 14px 40px rgba(0,0,0,.5)}
.n{font:600 13px 'JetBrains Mono';color:#7d8398;letter-spacing:.14em}
.nm{font:700 34px Onest;letter-spacing:-.01em;margin-top:2px}
.tg{font:400 16px Onest;color:#b0b6c8;margin-top:6px;max-width:560px;line-height:1.45}
.pal{margin-left:auto;display:flex;gap:10px;align-items:flex-end}
.sw{width:84px}.sw i{display:block;height:46px;border-radius:12px;border:1px solid rgba(255,255,255,.15)}.sw b{display:block;font:600 11px 'JetBrains Mono';margin-top:6px;color:#c4c9d8}.sw span{font:400 11px Onest;color:#7d8398}
.ph{display:flex;gap:56px}.ph figure{width:412px}.ph img{width:412px;height:915px;display:block;border-radius:38px;box-shadow:0 30px 80px rgba(0,0,0,.6),0 0 0 1px rgba(255,255,255,.1)}
.ph figcaption{font:500 14px Onest;color:#8a90a4;margin-top:14px;text-align:center}
.ft{font:500 13px 'JetBrains Mono';color:#6f7589;margin-top:12px}
</style></head><body>
<h1>Lyra — три визуальных направления</h1>
<div class="sub">Структура экранов и поведение как у «Моей волны»: главная с героем, быстрые ссылки и полки, полноэкранный плеер, шторка настроек. Различаются визуальный язык, типографика, формы и движение. 412×915 dp.</div>
${C.map(c => { const i = INFO[c.n]; return `<div class="row"><div class="hd"><div class="lg" style="background:${i.logoBg}">${i.logo(58)}</div><div><div class="n">КОНЦЕПЦИЯ 0${c.n}</div><div class="nm">${i.name}</div><div class="tg">${i.tag}</div><div class="ft">${i.fonts}</div></div>
<div class="pal">${i.pal.map(([h, n]) => `<div class="sw"><i style="background:${h}"></i><b>${h}</b><span>${n}</span></div>`).join('')}</div></div>
<div class="ph">${['home', 'player', 'wave'].map((s, k) => `<figure><img src="${c.n}-${c.slug}/${s}.png"><figcaption>${['Главная · «Моя волна»', 'Полноэкранный плеер', 'Шторка настроек волны'][k]}</figcaption></figure>`).join('')}</div></div>`; }).join('')}
</body></html>`;
