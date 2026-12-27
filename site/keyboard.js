import { look, mix, contrast } from './panel-draw.js';
import { springs } from './springs.js';
import { say } from './words.js';

// The keyboard of the bottom screen, in its own pixels.
const WIDTH = 1240, HEIGHT = 1080, EDGE = 16, GAP = 11, BAR = 112, UNIT = (WIDTH-2*EDGE+GAP)/10;
const ROW = 150, PITCH = ROW+GAP, STRIP = BAR+(HEIGHT-BAR-(90+13+4*PITCH-GAP))/2, ROWS = STRIP+103;
const TILE = 2.30625, POPUP = 156;
const mouse = 'M6 10a6 6 0 0 1 12 0v4a6 6 0 0 1-12 0ZM12 4v6M6 10h12';
const icons = {
  type: ['M5 6h14a2.5 2.5 0 0 1 2.5 2.5v7.5a2.5 2.5 0 0 1-2.5 2.5H5a2.5 2.5 0 0 1-2.5-2.5V8.5A2.5 2.5 0 0 1 5 6ZM6.5 10h.01M10.2 10h.01M13.8 10h.01M17.5 10h.01M8 14.5h8'],
  game: ['M7.5 7h9a5 5 0 0 1 4.9 4l.9 4.5a2.3 2.3 0 0 1-4 1.9L16.5 15h-9l-1.8 2.4a2.3 2.3 0 0 1-4-1.9l.9-4.5a5 5 0 0 1 4.9-4ZM8.5 9.5v3M7 11h3M15.5 11h.01'],
  touchpad: ['M8.2 11V5.6a1.7 1.7 0 0 1 3.4 0V11m0-1.4a1.7 1.7 0 0 1 3.3.4v1.4a1.7 1.7 0 0 1 3.3.6v3.4c0 3.6-2 5.6-5.2 5.6-3 0-4.2-1.4-5.4-3.6l-2.2-4c-.9-1.7 1.3-3 2.5-1.5l.3.4'],
  close: ['M5 9l7 7 7-7'], shift: ['M12 4L4.5 12H8.5v7h7v-7h4Z'],
  back: ['M9 5.5h10a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H9L3 12ZM12 9.5l4.5 5M16.5 9.5L12 14.5'], enter: ['M19.5 6v4.5a3 3 0 0 1-3 3h-12M8.5 9.5l-4 4 4 4'],
  goback: ['M14.5 5.5L8 12l6.5 6.5'], home: ['M18.5 12a6.5 6.5 0 1 1-13 0a6.5 6.5 0 1 1 13 0Z'],
  recents: ['M8.5 6h7a2.5 2.5 0 0 1 2.5 2.5v7a2.5 2.5 0 0 1-2.5 2.5h-7a2.5 2.5 0 0 1-2.5-2.5v-7a2.5 2.5 0 0 1 2.5-2.5Z'],
  left: ['M19 12H5m5-5l-5 5 5 5'], right: ['M5 12h14m-5-5l5 5-5 5'], up: ['M12 19V5m-5 5l5-5 5 5'], down: ['M12 5v14m-5-5l5 5 5-5'],
  click: [mouse,'M6 10a6 6 0 0 1 6-6v6Z'], menu: [mouse,'M18 10a6 6 0 0 0-6-6v6Z'],
};
for (const paths of Object.values(icons)) paths.forEach((path,i) => { paths[i] = new Path2D(path); });
const accents = { e: 'éèêëēę', u: 'üúùûūů', i: 'íìîïī', o: 'öóòôøõœ', y: 'ýÿ', t: 'þť', r: 'ř', a: 'äåáàâãæą', s: 'ßšś', d: 'ðď', g: 'ğ', l: 'ł', z: 'žźż', c: 'çćč', n: 'ñńň' };

// ---- Where the keys are. An act that starts with a colon does something; any other is what the key types. ----

const at = (act, label, col, row, width = 1, more) => ({ act, label, x: EDGE+col*UNIT, y: ROWS+row*PITCH, w: width*UNIT-GAP, h: ROW, ...more });
const quiet = { quiet: true };
function strip(items) {
  const w = (WIDTH-2*EDGE+GAP)/items.length;
  return items.map((item,i) => ({ ...item, x: EDGE+i*w, y: STRIP, w: w-GAP, h: 90 }));
}
const row = (chars, n, from = 0) => [...chars].map((c,i) => at(c,c,from+i,n));
const letters = (chars, n, from) => row(chars,n,from).map((k,i) => ({ ...k, letter: true, others: [...(n ? [] : [String((i+1)%10)]),...(accents[k.act] || '')] }));
const backspace = at(':back','',8.5,2,1.5,{ icon: 'back', ...quiet });
const digits = strip([...'1234567890'].map(c => ({ act: c, label: c })));
const control = strip([...['Esc','Tab','Ctrl'].map(label => ({ act: ':'+label, label, ...quiet })),
  ...['left','up','down','right'].map(icon => ({ act: ':'+icon, icon, ...quiet }))]);
const foot = (page, label) => [at(':page '+page,label,0,3,1.5,quiet), at(',',',',1.5,3,1,{ others: [...'\'";:()'] }), at(' ','',2.5,3,4.5),
  at('.','.',7,3,1,{ others: [...'?!,:;-\'"'] }), at(':enter','',8,3,2,{ icon: 'enter', main: true })];
const typing = {
  letters: [...digits,...letters('qwertyuiop',0,0),...letters('asdfghjkl',1,.5),at(':shift','',0,2,1.5,{ icon: 'shift', ...quiet }),...letters('zxcvbnm',2,1.5),
    backspace,...foot('symbols','?123')],
  symbols: [...control,...row('1234567890',0),...row('@#€&_-+()/',1),at(':page more','=\\<',0,2,1.5,quiet),...row('*"\':;!?',2,1.5),backspace,...foot('letters','abc')],
  more: [...control,...row('~`|•√÷×§¶°',0),...row('$£¥^={}\\%±',1),at(':page symbols','?123',0,2,1.5,quiet),...row('[]<>©®™',2,1.5),backspace,...foot('letters','abc')],
};

function gameKeys(fn) {
  const unit = (WIDTH-2*EDGE+GAP)/12;
  const cell = (act, label, col, n, w = 1, more) => ({ act: ':'+act, label, x: EDGE+col*unit, y: 120+n*94, w: w*unit-GAP, h: 83, ...more });
  const chars = (s, col, n) => [...s].map((c,i) => cell(c,c.toUpperCase(),col+i,n));
  const sign = (icon, col, n, more) => cell(icon,'',col,n,1,{ icon, ...quiet, ...more });
  const latch = (name, col, n, w) => cell(name,name,col,n,w,{ latch: true, ...quiet });
  const top = fn ? Array.from({ length: 12 },(_,i) => cell('F'+(i+1),'F'+(i+1),i,0)) : [cell('Esc','Esc',0,0,1,quiet),...chars('1234567890',1,0),sign('back',11,0)];
  return [...top,cell('Tab','Tab',0,1,1,quiet),...chars('qwertyuiop',1,1),sign('enter',11,1,{ h: 177 }),latch('Fn',0,2,1.5),...chars('asdfghjkl',1.5,2),
    latch('Shift',0,3,2),...chars('zxcvbnm',2,3),sign('up',10,3),latch('Ctrl',0,4,1.5),latch('Alt',1.5,4,1.5),cell(' ','',3,4,6),
    sign('left',9,4),sign('down',10,4),sign('right',11,4),
    ...['click','menu'].map((icon,i) => ({ act: ':'+icon, icon, x: EDGE+i*139, y: 590, w: 128, h: 474, ...quiet }))];
}
const touchKeys = [...['click','menu'].map((icon,i) => ({ act: ':'+icon, icon, x: 16+i*610, y: 812, w: 598, h: 124, ...quiet })),
  ...['goback','home','recents'].map((icon,i) => ({ act: ':'+icon, icon, x: EDGE+i*403, y: 948, w: i === 2 ? 402 : 392, h: 116, ...quiet }))];
const pads = { type: [], game: [{ x: 294, y: 590, w: 827, h: 474 },{ x: 1132, y: 590, w: 92, h: 474, scroll: true }],
  touchpad: [{ x: 16, y: 120, w: 1092, h: 680 },{ x: 1120, y: 120, w: 104, h: 680, scroll: true }] };
const modes = ['type','game','touchpad'], titles = [say('Type'),say('Game'),say('Touchpad')];
const bar = [...modes.map((mode,i) => ({ act: ':mode '+i, icon: mode, x: EDGE+i*286.6, y: 14, w: 286.6, h: 92 })),{ act: ':close', icon: 'close', x: 1074, y: 14, w: 150, h: 92 }];
const inside = (r, x, y) => x >= r.x && x <= r.x+r.w && y >= r.y && y <= r.y+r.h;
const away = (k, x, y) => Math.hypot(Math.max(k.x-x,x-k.x-k.w,0),Math.max(k.y-y,y-k.y-k.h,0));
const nearest = (keys, x, y) => keys.reduce((best,k) => away(k,x,y) < away(best,x,y) ? k : best);
const clamp = (n, low, high) => Math.max(low,Math.min(high,n));

const replies = [say('Arf arf!'),say('Hi hi!'),say('Got any fish?'),say('Tell me more!')];

export function typeBelow(above, screen, thor, behind) {
  above.insertAdjacentHTML('beforeend',`<output aria-label="${say('Top screen')}"><span></span><i></i><span></span></output><img class="voima" src="${new URL('favicon.svg',import.meta.url)}" width="120" height="120" alt="">
    <svg class="fish" viewBox="0 0 44 26" aria-hidden="true"><path fill="#ff9f5f" d="M31 13 43 4v18Z"/><ellipse cx="18" cy="13" rx="17" ry="11" fill="#ffb067"/><circle cx="9" cy="10" r="2.2" fill="#1e2430"/></svg>
    <svg class="pointer" viewBox="0 0 24 28" aria-hidden="true"><path d="m3 2 17 15-8 1 4.5 8-3.5 1.5-4-8-6 5Z" fill="#fff" stroke="#10223c" stroke-width="2" stroke-linejoin="round"/></svg>`);
  screen.insertAdjacentHTML('beforeend',`<canvas width="${WIDTH}" height="${HEIGHT}" tabindex="0" role="group" aria-label="${say('Keyboard. Type to try it.')}"></canvas>`+
    bar.map((k,i) => `<button type="button" aria-label="${titles[i] || say('Close keyboard')}" style="left:${k.x/12.4}%;top:${k.y/10.8}%;width:${k.w/12.4}%;height:${k.h/10.8}%"></button>`).join(''));
  const canvas = screen.querySelector('canvas'), ctx = canvas.getContext('2d'), buttons = [...screen.querySelectorAll('button')];
  const [start,end] = above.querySelectorAll('span'), voima = above.querySelector('.voima'), fish = above.querySelector('.fish'), pointer = above.querySelector('.pointer');
  let mode = 0, page = 'letters', shift = 0, shiftAt = -Infinity, ctrl = false, open = true;
  let text = '', caret = 0, greeting = say('Say hi to Voima'), answers = 0;
  let c, keys = typing.letters;

  // ---- Drawing ----

  const motion = springs();
  let queued, visible = false, linger;
  function draw() {
    if (!queued && visible) queued = requestAnimationFrame(render);
  }
  new IntersectionObserver(([e]) => { visible = e.isIntersecting; draw(); }).observe(canvas);

  thor.addEventListener('themechange',({ detail: theme }) => {
    const l = look(theme), { bg, card, fourth, ink, dark, border, selected } = l;
    const lum = color => contrast(color,'#000000');
    // A key that would vanish on the background moves toward the text colour, just far enough to show.
    const edge = color => border ? color : Array.from({ length: 21 },(_,i) => mix(color,ink,i*.02)).find(made => contrast(made,bg) >= 1.12) || color;
    const key = dark ? edge(fourth) : lum(card) > lum(fourth) ? card : fourth;
    c = { ...l, key, function: edge(dark ? card : lum(selected) < lum(fourth) ? selected : fourth), popup: edge(selected),
      hint: [.4,.3,.2,.1].map(part => mix(ink,key,part)).find(made => contrast(made,key) >= 4.5) || ink };
    draw();
  });

  function box(x, y, w, h, color, r = 10*TILE, outlined) {
    ctx.beginPath();
    ctx.roundRect(x,y,w,h,Math.min(r,w/2,h/2));
    ctx.fillStyle = color;
    ctx.fill();
    if (!outlined || !c.border) return;
    ctx.beginPath();
    ctx.roundRect(x+.75,y+.75,w-1.5,h-1.5,Math.min(r,w/2,h/2)-.75);
    ctx.lineWidth = 1.5;
    ctx.strokeStyle = c.border;
    ctx.stroke();
  }
  function write(what, x, y, size, color, weight, room) {
    ctx.font = `${weight} ${size}px Roboto, sans-serif`;
    const w = ctx.measureText(what).width;
    if (w > room) {
      size *= room/w;
      ctx.font = `${weight} ${size}px Roboto, sans-serif`;
    }
    ctx.textAlign = 'center';
    ctx.fillStyle = color;
    ctx.fillText(what,x,y+size*.35);
  }
  function icon(name, x, y, size, color) {
    const [line,solid] = icons[name];
    ctx.save();
    ctx.translate(x-size/2,y-size/2);
    ctx.scale(size/24,size/24);
    ctx.lineWidth = 1.9;
    ctx.lineCap = ctx.lineJoin = 'round';
    ctx.strokeStyle = ctx.fillStyle = color;
    ctx.stroke(line);
    if (solid) ctx.fill(solid);
    ctx.restore();
  }

  const presses = new Map(), latches = new Map();
  const held = act => latches.get(act)?.on || latches.get(act)?.finger;
  const pressing = k => [...presses.values()].some(p => p.key?.act === k.act && p.key.x === k.x && p.key.y === k.y);
  const upper = () => shift > 0 || [...presses.values()].some(p => p.key?.act === ':shift');
  const shown = k => k.letter && upper() ? k.act.toUpperCase() : k.act;

  function drawKey(k) {
    const lit = k.main || pressing(k) || held(k.act) || k.act === ':shift' && upper() || k.act === ':Ctrl' && !k.latch && ctrl;
    box(k.x,k.y,k.w,k.h,lit ? c.accent : k.quiet ? c.function : c.key,undefined,!lit);
    const ink = lit ? c.on : c.ink, x = k.x+k.w/2, y = k.y+k.h/2;
    if (k.act === ' ' && [...presses.values()].some(p => p.key === k && p.steers)) {
      icon('left',x-70,y,48,ink);
      icon('right',x+70,y,48,ink);
    } else if (k.icon) icon(k.icon,x,y,54,ink);
    else if (k.label) write(k.letter ? shown(k) : k.label,x,y,k.quiet ? 32 : k.letter ? 58 : mode === 1 ? 40 : 48,ink,k.quiet ? 700 : 500,k.w-16);
    if (k.act === ':shift' && shift === 2) box(x-20,k.y+k.h-40,40,6,ink,3);
    if (latches.get(k.act)?.locked) box(x-20,k.y+k.h-17,40,6,ink,3);
    if (/\d/.test(k.others?.[0])) write(k.others[0],k.x+k.w-22,k.y+34-26*.35,26,lit ? ink : c.hint,900);
  }

  const rowLeft = k => clamp(k.x+k.w/2-52,16,WIDTH-16-k.others.length*104);
  function popup(k, picked) {
    const y = Math.max(k.y-POPUP-10,4), show = what => upper() ? what.toUpperCase() : what;
    if (picked < 0) {
      const w = Math.max(k.w+34,146), x = clamp(k.x+k.w/2-w/2,4,WIDTH-4-w);
      box(x,y,w,POPUP,c.accent,15*TILE);
      return write(shown(k),x+w/2,y+POPUP/2,92,c.on,900);
    }
    const left = rowLeft(k);
    box(left-8,y,k.others.length*104+16,POPUP,c.popup,15*TILE,true);
    k.others.forEach((other,i) => {
      if (i === picked) box(left+i*104+2,y+10,100,POPUP-20,c.accent,26);
      write(show(other),left+(i+.5)*104,y+POPUP/2,64,i === picked ? c.on : c.ink,900);
    });
  }

  function render(now) {
    queued = null;
    if (!c) return;
    motion.begin(now);
    const up = motion.glide('open',open ? 1 : 0,26), at = motion.glide('mode',mode,24);
    ctx.setTransform(1,0,0,1,0,0);
    ctx.textRendering = 'geometricPrecision';
    if (up < 1) {
      ctx.globalAlpha = 1;
      ctx.drawImage(behind,0,0,WIDTH,HEIGHT);
    }
    if (up > .002) {
      ctx.globalAlpha = Math.min(1,up);
      ctx.translate(0,(1-up)*HEIGHT*.16);
      ctx.fillStyle = c.bg;
      ctx.fillRect(0,-HEIGHT,WIDTH,3*HEIGHT);
      const shut = pressing(bar[3]);
      box(EDGE,14,286.6*3,92,c.card,46,true);
      box(EDGE+at*286.6+6,20,274.6,80,c.accent,40);
      modes.forEach((name,i) => {
        const color = mix(c.ink,c.on,1-Math.min(1,Math.abs(at-i))), middle = bar[i].x+143.3;
        ctx.font = '700 32px Roboto, sans-serif';
        const w = ctx.measureText(titles[i]).width, left = middle-(w+56)/2;
        icon(name,left+22,60,46,color);
        write(titles[i],left+56+w/2,59.8,32,color,900);
      });
      box(1074,14,150,92,shut ? c.accent : c.card,46,!shut);
      icon('close',1149,60,52,shut ? c.on : c.ink);
      for (const p of pads[modes[mode]]) box(p.x,p.y,p.w,p.h,c.card,20*TILE,true);
      keys.forEach(drawKey);
      if (!mode) {
        const typed = [...presses.values()].filter(p => p.key?.act.length === 1 && p.key.act !== ' ');
        typed.forEach(p => popup(p.key,p.other));
        if (!typed.length && linger) popup(linger,-1);
      }
      ctx.globalAlpha = 1;
    }
    if (motion.moving || !open) draw();
  }

  function refresh() {
    keys = mode === 0 ? typing[page] : mode === 1 ? gameKeys(held(':Fn')) : touchKeys;
    draw();
  }

  // ---- The top screen ----

  function tell() {
    start.textContent = text.slice(0,caret) || (text ? '' : greeting);
    end.textContent = text.slice(caret);
    start.parentElement.classList.toggle('empty',!text);
  }
  function hop() {
    // A hop on top of another one goes on from where Voima is.
    voima.animate([{ easing: 'cubic-bezier(.2,.6,.4,1)' }, { transform: 'translateY(-34%) rotate(-9deg)', easing: 'cubic-bezier(.5,0,.8,.5)' },
      { transform: 'rotate(5deg) scale(1.08,.9)', easing: 'ease-in-out' }, {}],480);
  }

  function type(what) {
    if (what === ':enter') {
      if (text) greeting = replies[answers++%replies.length];
      text = '';
      caret = 0;
      hop();
    } else if (what === ':back') {
      if (caret) text = text.slice(0,caret-1)+text.slice(caret--);
    } else if (ctrl && what === 'a') caret = text.length;
    else if (text.length < 200) {
      text = text.slice(0,caret)+what+text.slice(caret);
      caret += what.length;
    }
    if (shift === 1 && what !== ':back') shift = 0;
    ctrl = false;
    tell();
  }
  function steerCaret(step) {
    caret = clamp(caret+step,0,text.length);
    tell();
  }

  // The pointer, the fish and Voima are placed in fractions of the top screen.
  const spot = { pointer: [.3,.6], fish: [.52,.45], voima: [.9] };
  function put(name, x, y) {
    if (name === 'voima') {
      spot.voima = [clamp(x,.09,.91)];
      return voima.style.translate = 100*spot.voima[0]-90+'cqw';
    }
    spot[name] = [clamp(x,.02,.97),clamp(y,.05,.9)];
    const el = name === 'fish' ? fish : pointer;
    const [across,along] = spot[name].map(part => 100*part), half = name === 'fish' ? ' - 50%' : '';
    el.style.translate = `calc(${across}cqw${half}) calc(${along}cqh${half})`;
  }
  function steer(dx, dy) {
    put('pointer',spot.pointer[0]+dx/WIDTH*1.5,spot.pointer[1]+dy/HEIGHT*3);
  }
  function caught() {
    let x;
    do x = .06+.7*Math.random(); while (Math.abs(x-spot.fish[0]) < .2);
    put('fish',x,.25+.5*Math.random());
    hop();
  }
  function click(right) {
    pointer.animate([{},{ scale: .8, easing: 'ease-out' },{}],{ duration: 160, easing: 'ease-out' });
    if (right) return put('fish',...spot.pointer);
    const tip = pointer.getBoundingClientRect();
    const on = el => {
      const r = el.getBoundingClientRect();
      return tip.left > r.left-8 && tip.left < r.right+8 && tip.top > r.top-8 && tip.top < r.bottom+8;
    };
    if (on(fish)) caught();
    else if (on(voima)) hop();
  }

  // In a game the keys do what they usually do: Voima walks and jumps after the fish.
  let walking, stepped;
  const down = (...acts) => acts.some(act => [...presses.values()].some(p => p.key?.act === ':'+act));
  function walk(now) {
    walking = null;
    const way = down('d','right')-down('a','left');
    if (!way || mode !== 1) return;
    put('voima',spot.voima[0]+way*Math.min(40,now-stepped)*.00055);
    stepped = now;
    if (Math.abs(spot.voima[0]-spot.fish[0]) < .05) caught();
    walking = requestAnimationFrame(walk);
  }

  // ---- What the keys do ----

  function choose(next) {
    mode = next;
    release();
    buttons.forEach((button,i) => { if (i < 3) button.setAttribute('aria-pressed',i === mode); });
    above.classList.toggle('pointing',mode === 2);
    above.classList.toggle('playing',mode === 1);
    voima.style.translate = '';
    spot.voima = [.9];
    canvas.ariaLabel = [say('Keyboard. Type to try it.'),say('Game keyboard. A and D walk, the space bar jumps.'),say('Touchpad. Arrow keys move the pointer, Enter clicks.')][mode];
    refresh();
  }
  function close(shut) {
    open = !shut;
    release();
    buttons.forEach((button,i) => { button.hidden = shut && i < 3; });
    buttons[3].ariaLabel = shut ? say('Open keyboard') : say('Close keyboard');
    draw();
  }

  function press(id, x, y, now) {
    // The next finger is down before the last one lifted: that one's letter comes first.
    for (const p of presses.values()) if (p.key?.act.length === 1) finish(p);
    const pad = y > BAR && pads[modes[mode]].find(p => inside(p,x,y));
    if (pad) return presses.set(id,{ pad, x, y, from: now, far: 0 });
    let k;
    if (y < BAR) k = nearest(bar,x,y);
    else if (mode || y > STRIP-45 && y < ROWS+4*PITCH-GAP+45) {
      // The row comes first: beside the indented middle row, "q" is closer than "a", but nobody there means "q".
      const off = key => Math.max(key.y-y,y-key.y-key.h), least = Math.min(...keys.map(off).map(n => Math.max(0,n)));
      k = nearest(mode ? keys : keys.filter(key => Math.max(0,off(key)) === least),x,y);
    }
    if (!k) return;
    const p = { key: k, x, other: -1 };
    presses.set(id,p);
    begin(p,now);
  }

  function begin(p, now) {
    const { act, latch } = p.key;
    clearTimeout(p.timer);
    if (p.key.others?.length) p.timer = setTimeout(() => { p.other = 0; draw(); },320);
    if (latch) {
      const l = latches.get(act) || {}, again = l.on && !l.locked && now-l.at <= 350;
      latches.set(act,{ on: l.on, locked: l.locked || again, at: l.at, finger: true, since: now, ends: l.on && !again });
      return refresh();
    }
    for (const l of latches.values()) if (l.on || l.finger) l.used = true;
    if (act === ':back' && !mode) {
      const again = () => { type(':back'); p.timer = setTimeout(again,45); };
      type(':back');
      p.timer = setTimeout(again,400);
    }
    if (act === ':shift') {
      shift = shift === 2 ? 0 : now-shiftAt <= 350 ? 2 : shift ? 0 : 1;
      shiftAt = now;
    }
    if (act === ':Ctrl') ctrl = !ctrl;
    if (act === ':left' || act === ':right') if (!mode) steerCaret(act === ':left' ? -1 : 1);
    if (act.startsWith(':page ')) {
      page = act.slice(6);
      shift = 0;
      refresh();
    }
    if (act.startsWith(':mode ')) choose(Number(act.slice(6)));
    if (mode === 1) {
      if ([':w',':up',': '].includes(act)) hop();
      stepped = performance.now();
      walking ??= requestAnimationFrame(walk);
    }
    draw();
  }

  function move(id, x, y) {
    const p = presses.get(id);
    if (!p) return;
    if (p.pad) {
      const dx = x-p.x, dy = y-p.y;
      p.x = x;
      p.y = y;
      p.far += Math.hypot(dx,dy);
      if (p.far < 14) return;
      const fingers = [...presses.values()].filter(other => other.pad).length;
      if (p.pad.scroll || fingers > 1) put('fish',spot.fish[0],spot.fish[1]+dy/fingers/HEIGHT*2);
      else steer(dx*1.15,dy*1.15);
      return;
    }
    const { key: k } = p;
    if (p.other >= 0) p.other = clamp(Math.floor((x-rowLeft(k))/104),0,k.others.length-1);
    else if (k.act === ' ') {
      if (!p.steers && Math.abs(x-p.x) < 30) return;
      if (!p.steers) p.x = x;
      p.steers = true;
      const steps = Math.trunc((x-p.x)/30);
      p.x += steps*30;
      if (steps) steerCaret(steps);
    } else if (!p.done && k.act.length === 1 && away(k,x,y) > 26) {
      const next = nearest(keys,x,y);
      if (next === k || next.act.length > 1 || next.act === ' ') return;
      p.key = next;
      begin(p);
    }
    draw();
  }

  // Types what a finger was on. Only lifting it sends Enter or closes the keyboard.
  function finish(p, lifted) {
    clearTimeout(p.timer);
    const { act, others } = p.key;
    if (p.done) return;
    p.done = true;
    if (act.length === 1 && !p.steers) {
      const what = p.other >= 0 ? others[p.other] : act;
      type(upper() ? what.toUpperCase() : what);
    }
    if (lifted && act === ':enter' && !mode) type(act);
    if (lifted && act === ':close') close(true);
    p.other = -1;
  }

  function lift(id, now, up) {
    const p = presses.get(id);
    if (!p) return;
    presses.delete(id);
    if (p.pad) {
      if (up && now-p.from <= 220 && p.far < 14 && !p.pad.scroll) click();
      return;
    }
    if (p.key.latch) {
      const l = latches.get(p.key.act);
      l.finger = false;
      l.on = up && !l.ends && !l.used && now-l.since <= 300;
      if (!l.on) l.locked = false;
      l.at = now;
      return refresh();
    }
    if (up) {
      if (p.key.act.length === 1 && p.key.act !== ' ' && p.other < 0) {
        const last = linger = p.key;
        setTimeout(() => { if (linger === last) { linger = null; draw(); } },70);
      }
      finish(p,true);
      if (mode && p.key.act === ':click') click();
      if (mode && p.key.act === ':menu') click(true);
    } else clearTimeout(p.timer);
    let ended;
    for (const l of latches.values()) if (l.on && !l.locked && !l.finger && l.used) {
      l.on = false;
      ended = true;
    }
    if (ended) refresh();
    draw();
  }

  function release() {
    for (const p of presses.values()) clearTimeout(p.timer);
    presses.clear();
    latches.clear();
    linger = null;
  }

  const locate = e => {
    const r = canvas.getBoundingClientRect();
    return [(e.clientX-r.left)/r.width*WIDTH,(e.clientY-r.top)/r.height*HEIGHT];
  };
  let wake;
  canvas.onpointerdown = e => {
    if (e.button) return;
    canvas.setPointerCapture(e.pointerId);
    if (!open) wake = e.pointerId;
    else press(e.pointerId,...locate(e),e.timeStamp);
  };
  canvas.onpointermove = e => move(e.pointerId,...locate(e));
  canvas.onpointerup = e => {
    if (wake === e.pointerId) close(false);
    wake = null;
    lift(e.pointerId,e.timeStamp,true);
  };
  canvas.onpointercancel = e => { wake = null; lift(e.pointerId,e.timeStamp); };
  // A swipe over the keys scrolls the page. On the touchpad, and once a hold shows more letters, it belongs to the keyboard.
  canvas.addEventListener('touchmove',e => {
    if (e.cancelable && [...presses.values()].some(p => p.pad || p.other >= 0 || p.steers)) e.preventDefault();
  },{ passive: false });
  canvas.oncontextmenu = e => e.preventDefault();
  above.onclick = () => close(false);

  // A real keyboard types here too.
  let untap;
  canvas.onkeydown = e => {
    if (e.ctrlKey || e.metaKey || e.altKey || !open) return;
    const name = { Backspace: ':back', Enter: ':enter', ArrowLeft: ':left', ArrowRight: ':right', ArrowUp: ':up', ArrowDown: ':down' }[e.key] ||
      (e.key.length === 1 ? e.key : null);
    if (!name) return;
    e.preventDefault();
    if (mode === 2) {
      const way = { ':left': [-34,0], ':right': [34,0], ':up': [0,-28], ':down': [0,28] }[name];
      if (way) steer(...way);
      else if (name === ':enter' || name === ' ') click();
      return;
    }
    const act = mode ? ':'+name.replace(':','').toLowerCase() : name;
    if (!mode) {
      if (name === ':left' || name === ':right') return steerCaret(name === ':left' ? -1 : 1);
      if (name === ':up' || name === ':down') return;
      type(name);
    }
    const k = keys.find(k => k.act === act || k.act === act.toLowerCase());
    if (!k || e.repeat) return;
    presses.set('key',{ key: k, other: -1, done: true });
    if (mode) begin(presses.get('key'),e.timeStamp);
    clearTimeout(untap);
    if (!mode) untap = setTimeout(() => { presses.delete('key'); draw(); },110);
    draw();
  };
  canvas.onkeyup = canvas.onblur = () => { if (mode) { presses.delete('key'); draw(); } };
  buttons.forEach((button,i) => { button.onclick = () => i < 3 ? choose(i) : close(open); });
  document.fonts.load('700 32px Roboto').then(draw);

  put('pointer',...spot.pointer);
  put('fish',...spot.fish);
  tell();
  choose(0);
}
