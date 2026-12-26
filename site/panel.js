import { paint, mix, frame, cells, board, W, H, LINE } from './panel-draw.js';
import { editor, startLayout } from './panel-edit.js';
import { springs } from './springs.js';
import { say } from './words.js';

const modes = [say('Auto'),say('Battery saver'),say('Balanced'),say('Max'),say('Custom')];
const fan = [say('Auto'),say('Quiet'),say('Balanced'),say('Performance'),say('Your own speed')];
const modeIcons = ['qs_performance','normal_mode','performance_mode','height_performance_mode','memory'];
const fanIcons = ['fan_smart_mode','fan_quiet_mode','fan_normal','fan_sport_mode','fan_custom_mode'];
const captureIcons = ['just_screen_above','just_screen_below','dual_screen_display'];
const screens = [say('Dual Screen'),say('Top Screen'),say('Bottom Screen')];
const speed = [32,23,41,57];
const lights = [[say('Thor blue'),'#3f6bff'],[say('Ice'),'#00e6ff'],[say('Ember'),'#ff5a00','#ff1e00'],[say('White'),'#ffffff'],[say('Breathe'),'#3f6bff'],[say('Rainbow')],
  [say('Battery'),'#ff0000','#00ff00'],[say('Temperature'),'#0050ff','#a00000']];
const rainbow = ['#ff3b30','#ff9500','#ffcc00','#34c759','#00c7be','#007aff','#af52de','#ff3b30'];

// The readings are a simulated run, independent of browser timing and video decoding.
export function readouts(seconds, rate, profile, fixed) {
  const warmth = t => Math.sin(t*.51)+.56*Math.sin(t*1.37);
  const load = Math.log2(rate/60);
  const temp = Math.round(63+4*load+1.6*warmth(seconds));
  const rpm = profile === 4 ? fixed :
    Math.round(speed[profile]+3*load+1.7*warmth(seconds-1.6));
  const frame = Math.floor(seconds*rate);
  const interval = 1000/rate;
  // Average the most recent half second, so a slow frame briefly lowers the counter.
  const samples = Array.from({length:rate/2}, (_,i) => {
    const n = frame+i+1-rate/2;
    const phase = n % (57*rate);
    const delay = phase === 9*rate ? 90 : phase === 32*rate ? 130 : phase === 48*rate ? 60 : 0;
    return interval*(1+.009*Math.sin(n*1.25)) + delay;
  });
  const fps = Math.round(1000*samples.length / samples.reduce((sum,ms) => sum+ms,0));
  // Sample clocks and power together. Memory changes more slowly.
  const t = Math.floor(seconds*2)/2;
  const activity = warmth(t);
  const cpu = Math.round(595 + 130*load + 36*activity + 14*Math.sin(t*2.7));
  const gpu = Math.round(348 + 78*load + 18*activity + 9*Math.sin(t*1.8));
  const power = 7.38 + 1.65*load + .23*activity + .08*Math.sin(t*2.1);
  const ram = 5.83 + .053*Math.sin(t*.33) + .016*Math.sin(t*.83);
  return { temp, speed:rpm, samples, fps, cpu, gpu, power, ram };
}

export function previewPanel(thor, game, announce) {
  const rates = document.querySelector('.rates');
  const caps = [...rates.querySelectorAll('button')];
  const picker = document.querySelector('.themes fieldset');
  const themes = [...picker.querySelectorAll('input')];
  const legend = picker.querySelector('strong');
  const hub = document.querySelector('.hub strong');
  const rotor = document.querySelector('.rotor');
  const film = document.querySelector('#gameplay');
  const recents = new Map();
  let current = 0, theme = 0, off = false, prefs, profiles, layout;

  // The page shows one panel in more places. They share its settings and layout, and each has its own page open.
  const views = [];
  const changed = () => views.forEach(v => v.refresh());
  const black = () => off || prefs.mode === 1;

  let seconds = 0, ticked = 0;
  // The frame time's graph: 30 readings, two a second.
  let times;
  function run(now) {
    const before = Math.floor(seconds*2);
    seconds += Math.min(.25,Math.max(0,now-ticked)/1000);
    ticked = now;
    if (Math.floor(seconds*2) > before) times = [...times.slice(1),1000/readouts(seconds,profiles[current].rate,prefs.fan,prefs.fixed).fps];
  }

  function sleep() {
    game.sleep(off || prefs.mode === 2,off);
    changed();
  }

  function reset() {
    prefs = { fan: 0, fixed: 50, hz: 60, mode: 0, muted: false, fahrenheit: false, replay: true, join: false, sticks: true, light: 0,
      wifi: true, bluetooth: false, dnd: false, awake: false,
      brightness: [55,50,50,50], volume: [50,50,50], both: { brightness: false, volume: false } };
    seconds = 0;
    times = Array(30).fill(1000/60);
    profiles = game.games.map(() => ({ rate: 60, performance: 0 }));
    layout = startLayout();
    recents.clear();
    off = false;
    setTheme(0);
    for (const v of views) v.restart();
    sleep();
  }

  function setTheme(index) {
    theme = index;
    themes[index].checked = true;
    legend.textContent = themes[index].title;
    thor.dispatchEvent(new CustomEvent('themechange',{ detail: themes[index].value }));
    changed();
  }

  function setRate(rate) {
    profiles[current] = { rate, performance: 0 };
    prefs.hz = rate === 40 || rate === 120 ? 120 : 60;
    wake();
  }

  function wake() {
    off = false;
    prefs.mode = 0;
    sleep();
  }

  function remember(index) {
    if (film.readyState < 2) return;
    const frame = document.createElement('canvas');
    frame.width = 320;
    frame.height = 180;
    frame.getContext('2d').drawImage(film,0,0,320,180);
    recents.set(index,frame);
  }

  function view(canvas, targets, { arranging = false } = {}) {
    const main = !arranging;
    let page = 0, tab = 1, tasks = false, dialog, edit, message, toast = '', timer, closing, holding;
    let actions = [], draw, touch;

    // One animation frame drives everything that moves on the panel. It stops when the panel is out of view.
    const visible = new Set();
    const motion = springs();
    const { glide } = motion;
    const ghost = document.createElement('canvas');
    let faded = -Infinity;
    let queued, painted = 0, dirty = true, settled = false, shown;

    // The readings run while the game does, or while someone is looking at the panel itself.
    const live = () => !black() && !tasks && !dialog && (!film.paused || visible.has(canvas));

    function awake() {
      if (queued || !visible.size || document.hidden) return;
      queued = requestAnimationFrame(tick);
    }

    function tick(now) {
      queued = null;
      if (!visible.size) return;
      const running = live(), still = settled && !dirty;
      // While nothing moves, the numbers are all there is to look after.
      if (still && now-painted < 100) return awake();
      if (running) run(now);
      if (dirty) update();
      else if (!still || reading() !== shown) render(now);
      painted = now;
      if (running || !settled) awake();
    }

    function watch(element) {
      new IntersectionObserver(([e]) => {
        if (e.isIntersecting) visible.add(element);
        else visible.delete(element);
        dirty = true;
        awake();
      }).observe(element);
    }
    watch(canvas);
    if (main) watch(thor);
    document.addEventListener('visibilitychange',awake);
    film.addEventListener('play',awake);

    // Keep a copy of the current picture and fade it out over the next one.
    function dissolve() {
      if (!visible.size) return;
      ghost.width = canvas.width;
      ghost.height = canvas.height;
      ghost.getContext('2d').drawImage(canvas,0,0);
      faded = performance.now();
    }

    function show(next) {
      dissolve();
      tasks = next === 'tasks';
      if (!tasks) tab = next === 'mode' ? 0 : 1;
      dialog = edit = null;
      message = '';
      update();
    }

    function notify(value) {
      clearTimeout(timer);
      message = toast = value;
      announce(value);
      update();
      timer = setTimeout(() => { message = ''; update(); },1500);
    }

    function restart() {
      page = 0;
      tab = 1;
      tasks = false;
      dialog = edit = null;
      if (arranging) startEditing();
    }

    function startEditing() {
      dissolve();
      dialog = null;
      tasks = false;
      const store = { get layout() { return layout; }, set layout(next) { layout = next; changed(); }, get tab() { return tab; }, set tab(i) { tab = i; } };
      edit = editor(store);
      dirty = true;
    }

    function sample() {
      const data = readouts(seconds,profiles[current].rate,prefs.fan,prefs.fixed);
      return { ...data, times, hz: prefs.hz, temp: prefs.fahrenheit ? Math.round(data.temp*1.8+32)+'°F' : data.temp+'°C', speed: data.speed+'%' };
    }
    function reading() {
      const { fps, temp, speed, cpu, gpu, power, ram } = sample();
      return [fps,temp,speed,cpu,gpu,power.toFixed(2),ram.toFixed(2),Math.floor(seconds*2)].join();
    }

    // Everything the panel responds to, in the order a touch finds it. A round tile shows its own press.
    function area(label, { x, y, w, h }, run, options = {}) {
      actions.push({ label,x,y,w,h,run,...options });
      const { round } = options, down = round ? draw.press(label) : 0;
      if (down < .01) return;
      draw.ctx.globalAlpha = .09*down;
      draw.box(x,y,w,h,draw.ink,round);
      draw.ctx.globalAlpha = 1;
    }

    function slider(name, r, { id, value, set, min = 0, dimmed, upright }) {
      const quick = touch?.sliding && touch.target.label === name;
      if (quick) dimmed = false;
      draw.track(r,{ name, id, value, dimmed, upright, min, quick });
      let last = value;
      const slide = (u,v) => {
        const next = Math.max(min,Math.min(100,Math.round(100*(upright ? (r.y+r.h-v)/r.h : (u-r.x)/r.w))));
        if (next === last) return;
        set(last = next);
        changed();
      };
      area(name,{ x: r.x, y: r.y-4, w: r.w, h: r.h+8 },null,{ slide, value, min, set, upright });
    }

    // ---- The parts ----

    const level = (key, value) => key === 'brightness' ? value > 50 ? 2 : value > 0 ? 1 : 0 : value > 66 ? 3 : value > 33 ? 2 : value > 0 ? 1 : 0;
    function sliders(key, r) {
      const { x, y, w, h } = r, values = prefs[key];
      const rows = [...screens,...(key === 'brightness' ? [say('Stick lights')] : [])].map((label,i) => ({
        label, name: key === 'brightness' ? say('{what} brightness',{ what: label }) : say('{what} volume',{ what: label }), id: i === 3 ? 'qs_ambient_light' : key+'_'+level(key,values[i]), value: values[i], min: i === 3 ? 1 : 0,
        dimmed: i === 0 ? !prefs.both[key] : i === 3 && !prefs.sticks,
        set: n => {
          if (i === 0) values.fill(n,0,3);
          else values[i] = n;
          if (i < 3) prefs.both[key] = i === 0;
        },
      }));
      if (w < 130) return slider(rows[0].name,{ x: x+14, y: y+10, w: w-28, h: h-20 },{ ...rows[0], upright: true });
      const pad = h < 90 ? 4 : 10, room = h-2*pad;
      const fitting = rows.slice(0,Math.max(1,Math.floor(room/32))), tall = Math.min(room/fitting.length,52);
      const gap = (room-tall*fitting.length)/(fitting.length+1);
      fitting.forEach((row,i) => {
        const top = y+pad+gap+i*(tall+gap);
        row.label.split(' ').forEach((word,n,all) => draw.text(word,x+36,top+tall/2+(n-(all.length-1)/2)*13,11.3));
        slider(row.name,{ x: x+65, y: top+.19*tall, w: w-83, h: .62*tall },row);
      });
    }

    function screenModes({ x, y, w, h }) {
      const narrow = w/4 < 90, scale = Math.min(h/87.5,1);
      [[say('Dual Screen'),'dual_screen_display',say('Both')],[say('Top Only'),'just_screen_above',say('Top')],[say('Bottom Only'),'just_screen_below',say('Bottom')],[say('Swap Screens'),'qs_swap_screens',say('Swap')]].forEach(([name,id,short],i) => {
        const at = { x: x+i*w/4, y, w: w/4, h };
        draw.tile(at.x+at.w/2,y+h/2,{ id, label: narrow ? short : name, on: prefs.mode === i, name },scale,narrow ? w/4-6 : Math.max(w/4-30,46.8));
        area(name,at,() => {
          if (i === 3) return notify(prefs.mode ? say('Swap screens needs both screens on') : say('Nothing to swap'));
          prefs.mode = i;
          sleep();
        },{ checked: prefs.mode === i });
      });
    }

    const items = {
      performance: () => ({ id: 'qs_performance', label: modes[profiles[current].performance], on: true, name: say('Performance'), run: () =>
        options(say('Performance Mode'),modes,() => profiles[current].performance,i => { profiles[current].performance = i; },null,modeIcons) }),
      fan: () => ({ id: 'qs_fan_control', label: fan[prefs.fan], on: true, name: say('Fan'), run: chooseFan }),
      replay: () => ({ id: 'qs_instant_replay', label: prefs.replay ? say('Save 30 s') : say('Instant Replay'), on: prefs.replay, name: say('Instant replay'), run: replay, hold: replayOptions }),
      screenshot: () => ({ id: 'photo_camera', label: say('Screenshot'), name: say('Screenshot'), run: capture }),
      lights: () => ({ id: 'qs_ambient_light', label: say('Stick Lights'), on: prefs.sticks, name: say('Stick lights'), run: chooseLights }),
      clean: () => ({ id: 'qs_clean', label: say('Clean Memory'), name: say('Clean memory'), run: clean }),
      mic: () => ({ id: prefs.muted ? 'mic_off' : 'mic', label: prefs.muted ? say('Mic Muted') : say('Mute Mic'), on: prefs.muted, name: say('Mute mic'), run: flip('muted') }),
      off: () => ({ id: 'visibility_off', label: say('Turn off displays'), name: say('Turn off displays'), run: turnOff }),
      wifi: () => ({ id: 'wifi', label: say('Wi-Fi'), on: prefs.wifi, name: say('Wi-Fi'), run: flip('wifi') }),
      bluetooth: () => ({ id: 'bluetooth', label: say('Bluetooth'), on: prefs.bluetooth, name: say('Bluetooth'), run: flip('bluetooth') }),
      dnd: () => ({ id: 'do_not_disturb_on', label: say('Do Not Disturb'), on: prefs.dnd, name: say('Do not disturb'), run: flip('dnd') }),
      awake: () => ({ id: 'visibility', label: say('Keep Screen On'), on: prefs.awake, name: say('Keep screen on'), run: flip('awake') }),
    };
    const flip = key => () => { prefs[key] = !prefs[key]; changed(); };

    // The tiles follow a finger sideways. Both ends give a little.
    let width = 1;
    function position() {
      if (!touch?.swiping) return glide('page',page,17);
      const at = touch.page-touch.dx/width, end = layout.tiles.length-1;
      return at < 0 ? at*.3 : at > end ? end+(at-end)*.3 : at;
    }

    function tiles(r) {
      const { ctx } = draw, pages = layout.tiles, b = board(r,layout.grid), { x, y, w, h } = r;
      page = Math.min(page,pages.length-1);
      width = w;
      const at = position();
      ctx.save();
      ctx.beginPath();
      ctx.rect(x+1,y,w-2,h);
      ctx.clip();
      pages.forEach((ids,n) => ids.forEach((id,i) => {
        const spot = b.spot(i), item = items[id](), shift = (n-at)*w;
        if (Math.abs(shift) < w) draw.quickTile(b,spot.x+shift,spot.y,item);
        if (n === page) area(item.name,{ ...spot, w: b.w, h: b.h },item.run,{ pager: true, checked: item.on, hold: item.hold });
      }));
      ctx.restore();
      if (pages.length < 2) return;
      draw.dots(pages.length,at,x+w/2,y+.96*h);
      pages.forEach((_,i) => area(say('Tile page {n}',{ n: i+1 }),{ x: x+w/2+(i-pages.length/2)*14, y: y+h-22, w: 14, h: 22 },() => { page = i; update(); },
        { pager: true, checked: page === i }));
    }

    function face(id, r, inside) {
      const data = sample(), act = (...args) => { if (!edit) area(...args); };
      draw.plate(r);
      if (id === 'fps') {
        draw.fps(r,data);
        act(say('Refresh rate'),r,() => { prefs.hz = 180-prefs.hz; changed(); },{ round: 20, hold: startEditing });
      }
      if (id === 'tiles') (inside || tiles)(r);
      if (id === 'temp') {
        draw.stat(r,{ icon: 'temp', title: say('TEMP'), value: data.temp });
        act(say('Temperature'),r,flip('fahrenheit'),{ round: 20, hold: startEditing });
      }
      if (id === 'fan') draw.stat(r,{ icon: 'fan_normal', title: say('FAN'), value: data.speed });
      if (id === 'gauges') draw.gauges(r,data);
      if (id === 'line') draw.line(r,data);
      if (id === 'screens') screenModes(r);
      if (id === 'brightness' || id === 'volume') sliders(id,r);
    }

    // ---- Dialogs ----

    function open(content) {
      dissolve();
      clearTimeout(closing);
      dialog = content;
      message = '';
      update();
    }

    function dismiss() {
      if (!dialog) return;
      dissolve();
      clearTimeout(closing);
      dialog = null;
      update();
    }

    function sheet(title, inner) {
      const { box, text, DP } = draw, w = 301, h = Math.min(.9*H,32+16*LINE+inner), x = (W-w)/2, y = (H-h)/2;
      box(0,0,W,H,'#00000073');
      box(x,y,w,h,draw.sheet,18);
      text(title,W/2,y+12+16*LINE/2,16,{ weight: 700 });
      area(say('Dismiss'),{ x: 0, y: 0, w: W, h: H },dismiss,{ under: true });
      return { x, y: y+20+16*LINE, w, left: x+20, right: x+w-20, rule: v => box(x+16,v,w-32,DP,draw.fourth) };
    }

    // A list to pick from. The choice shows for a moment before the list goes.
    function options(title, names, chosen, select, foot, marks) {
      open(() => {
        const extra = foot?.() || 0, s = sheet(title,names.length*46+(names.length-1)*draw.DP+(extra ? extra+draw.DP : 0));
        names.forEach((name,i) => {
          const y = s.y+i*(46+draw.DP);
          if (i) s.rule(y-draw.DP);
          if (marks) draw.icon(marks[i],s.left+10,y+23,20,draw.ink);
          draw.text(name,s.left+(marks ? 34 : 0),y+23,14,{ align: 'left' });
          if (chosen) draw.check(s.right-9,y+23,chosen() === i);
          area(name,{ x: s.x, y, w: s.w, h: 46 },() => {
            select(i);
            changed();
            clearTimeout(closing);
            if (!chosen) dismiss();
            else if (!foot?.()) closing = setTimeout(dismiss,300);
          },{ checked: chosen && chosen() === i, round: 8 });
        });
        if (!extra) return;
        const y = s.y+names.length*(46+draw.DP);
        s.rule(y-draw.DP);
        foot(s,y);
      });
    }

    function row(label, s, y, on, run) {
      draw.text(label,s.left,y+21,13,{ weight: 500, align: 'left' });
      draw.toggle(s.right,y+21,glide('toggle '+label,on ? 1 : 0,30));
      area(label,{ x: s.x, y, w: s.w, h: 42 },run,{ checked: on, round: 8 });
    }

    function chooseFan() {
      options(say('Fan Control'),fan,() => prefs.fan,i => { prefs.fan = i; },(s,y) => {
        if (prefs.fan !== 4) return 0;
        if (s) {
          slider(say('Fan speed'),{ x: s.left+8, y: y+.19*46, w: s.w-40-70, h: .62*46 },{ id: 'fan_custom_progress', value: prefs.fixed, set: n => { prefs.fixed = n; }, min: 20 });
          draw.text(prefs.fixed+'%',s.right,y+23,13,{ weight: 700, align: 'right' });
        }
        return 46;
      },fanIcons);
    }

    function capture() {
      options(say('Capture Screenshot'),[say('Capture Top Screen'),say('Capture Bottom Screen'),say('Capture Both Screens')],null,() => setTimeout(notify,0,say('Screenshot saved')),(s,y) => {
        if (s) row(say('Join Both Screens'),s,y,prefs.join,flip('join'));
        return 42;
      },captureIcons);
    }

    function replay() {
      if (!prefs.replay) return flip('replay')();
      game.seek(-3);
      notify(say('Saved last 30 s'));
    }

    function replayOptions() {
      options(say('Instant Replay'),[say('Save last 30 s')],null,() => {
        prefs.replay = true;
        setTimeout(replay,0);
      },(s,y) => {
        if (s) {
          row(say('Keep recording'),s,y,prefs.replay,flip('replay'));
          draw.text(say('Turning off clears the unsaved replay'),s.left,y+49.5,11,{ color: draw.soft, align: 'left' });
        }
        return 63;
      });
    }

    function lamp(x, y, r, [,left,right = left], split) {
      const { ctx, arc, DP } = draw;
      if (!left) {
        const wheel = ctx.createConicGradient(0,x,y);
        rainbow.forEach((color,i) => wheel.addColorStop(i/7,color));
        draw.dot(x,y,r,wheel);
      } else {
        draw.dot(x,y,r,left);
        if (split) {
          ctx.beginPath();
          ctx.arc(x,y,r,-Math.PI/2,Math.PI/2);
          ctx.fillStyle = right;
          ctx.fill();
        }
      }
      arc(x,y,r-DP/2,draw.soft,DP);
    }

    function chooseLights() {
      open(() => {
        const { DP, text, accent, ink, box } = draw, s = sheet(say('Lights'),84+42+46*4+4*DP*6+22*DP+6*DP*3+2+42*DP), cw = (s.w-24-6*DP)/2;
        const look = lights[prefs.light];
        let y = s.y+4;
        [0,1].forEach(i => {
          const x = s.left+15*DP+i*38*DP;
          if (prefs.sticks) lamp(x,y+15*DP,15*DP,[look[0],look[1+i] || look[1]]);
          else draw.arc(x,y+15*DP,14*DP,draw.fourth,2*DP);
        });
        text(prefs.sticks ? look[0] : say('Lights off'),s.left+68*DP+14,y+15*DP,14,{ weight: 500, align: 'left' });
        y += 41*DP;
        s.rule(y);
        y += 5*DP;
        row(say('Sticks'),s,y,prefs.sticks,flip('sticks'));
        y += 42;
        text(say('Brightness'),s.left,y+21,13,{ weight: 500, align: 'left' });
        const wide = draw.measure(say('Brightness'),13,500)+4*DP+8;
        slider(say('Stick brightness'),{ x: s.left+wide, y: y+8, w: s.w-40-wide-8-64*DP, h: 26 },{ value: prefs.brightness[3], set: n => { prefs.brightness[3] = n; }, min: 1, dimmed: !prefs.sticks });
        text(prefs.brightness[3]+'%',s.right,y+21,13,{ align: 'right' });
        y += 42+4*DP;
        s.rule(y);
        y += 9*DP;
        lights.forEach((light,i) => {
          const at = { x: s.x+12+i%2*(cw+6*DP), y: y+Math.floor(i/2)*(46+6*DP), w: cw, h: 46 }, on = prefs.light === i;
          box(at.x,at.y,cw,46,draw.card,10*DP);
          if (on) draw.ring(at.x+.75*DP,at.y+.75*DP,cw-1.5*DP,46-1.5*DP,accent,1.5*DP,10*DP);
          lamp(at.x+10*DP+10,at.y+23,10,light,true);
          text(light[0],at.x+18*DP+20,at.y+23,14,{ color: ink, align: 'left', width: cw-34*DP-38 });
          draw.check(at.x+cw-10*DP-9,at.y+23,on);
          area(light[0],at,() => { prefs.light = i; prefs.sticks = true; changed(); },{ checked: on, round: 10*DP });
        });
        y += 4*46+22*DP;
        s.rule(y);
        y += 5*DP;
        text(say('Open Lights on top screen'),s.right,y+21,13,{ color: accent, weight: 500, align: 'right' });
        area(say('Open Lights on top screen'),{ x: s.x, y, w: s.w, h: 42 },dismiss,{ round: 8 });
      });
    }

    function clean() {
      open(() => {
        const { ctx, box, text, soft, accent, DP } = draw, w = 420, h = 18+17*LINE+12+54+16+DP+46, x = (W-w)/2, y = (H-h)/2;
        box(0,0,W,H,'#00000073');
        box(x,y,w,h,draw.sheet,18);
        text(say('Close Background Apps'),W/2,y+18+17*LINE/2,17,{ weight: 700 });
        say('You may lose unsaved work. Apps playing music or\ndownloading files stay open if they use a foreground\nservice.').split('\n').forEach((line,i) =>
          text(line,W/2,y+39+17*LINE+i*18,14,{ color: soft }));
        const rule = (gradient,...at) => {
          gradient.addColorStop(0,'#e4e4ed00');
          gradient.addColorStop(.5,'#e4e4ed88');
          gradient.addColorStop(1,'#e4e4ed00');
          box(...at,gradient);
        };
        const top = y+h-46;
        rule(ctx.createLinearGradient(x,0,x+w,0),x,top-DP,w,DP);
        rule(ctx.createLinearGradient(0,top,0,top+46),W/2,top,DP,46);
        text(say('Cancel'),x+w/4,top+23,15,{ weight: 500 });
        text(say('Close Apps'),x+.75*w,top+23,15,{ color: accent, weight: 700 });
        area(say('Cancel'),{ x, y: top, w: w/2, h: 46 },dismiss,{ round: 10 });
        area(say('Close apps'),{ x: W/2, y: top, w: w/2, h: 46 },() => {
          const n = recents.size-Number(recents.has(current));
          recents.clear();
          dismiss();
          notify(n > 1 ? say('Closed {n} background apps',{ n }) : n ? say('Closed 1 background app') : say('No background apps closed'));
        },{ round: 10 });
        area(say('Dismiss'),{ x: 0, y: 0, w: W, h: H },dismiss,{ under: true });
      });
    }

    function turnOff() {
      dissolve();
      off = true;
      sleep();
    }

    // ---- The rest of the screen ----

    function overview(f) {
      const { ctx, text } = draw, all = [...recents].reverse();
      const w = Math.min(290,f.w/all.length-10), h = w*9/16, y = f.y+(f.h-h-40)/2;
      all.forEach(([index,frame],i) => {
        const x = W/2-(w+10)*all.length/2+i*(w+10)+5, at = { x, y, w, h: h+40 };
        draw.plate(at);
        ctx.drawImage(frame,x+8,y+8,w-16,h-8);
        text(game.games[index][0],x+w/2,y+h+20,13,{ weight: 500, width: w-16 });
        area(game.games[index][0],at,() => {
          if (index !== current) game.choose(index);
          show('settings');
        },{ round: 20 });
      });
      if (!all.length) text(say('No recent items'),W/2,f.y+f.h/2,16);
    }

    function bar({ x, y, w, h }) {
      draw.plate({ x, y, w, h });
      const each = .82*w/4, left = x+.09*w;
      [[say('Mode'),'screen_control',!tasks && tab === 0,() => show('mode')],[say('Tasks'),'task_manage',tasks,() => { remember(current); show('tasks'); }],
        [say('Settings'),'system_set',!tasks && tab === 1,() => show('settings')],[say('Edit'),'nav_edit',false,startEditing]].forEach(([name,id,on,run],i) => {
        const at = { x: left+i*each, y: y+1, w: each, h: h-2 };
        draw.tile(at.x+each/2,y+h/2,{ id, label: name, on, name },1,each-16);
        area(name,at,run,{ checked: on });
      });
    }

    // Draw the panel as it looks at this moment.
    function render(now) {
      motion.begin(now,{ snap: !visible.size });
      draw = paint(canvas,themes[theme].value,{ glide, pressed: touch?.pressed });
      const { ctx, box, bg } = draw, f = frame(!!edit);
      let turning = false;
      actions = [];
      shown = reading();
      box(0,0,W,H,black() ? '#000000' : bg);
      if (black()) area(say('Wake displays'),{ x: 0, y: 0, w: W, h: H },() => { wake(); show('settings'); });
      else {
        draw.status(f,{ wifi: prefs.wifi, bluetooth: prefs.bluetooth, editing: !!edit });
        if (edit) {
          turning = edit.tick(now);
          edit.draw(draw,{ glide, motion },face,id => items[id]());
          actions = edit.targets(() => { dissolve(); edit = null; update(); });
        } else {
          const g = cells(f);
          if (tasks) overview(f);
          else for (const p of layout.pages[tab]) face(p.id,g.rect(p));
          bar(f.bar);
        }
        if (dialog) {
          actions = [];
          dialog();
          actions.sort((a,b) => !!a.under-!!b.under);
        }
        const up = glide('toast',message ? 1 : 0,message ? 30 : 18);
        if (up > .01 && !dialog) {
          const w = draw.measure(toast,14,500)+36, y = f.bar.y-46+12*(1-up);
          ctx.globalAlpha = up;
          box((W-w)/2,y,w,36,mix(draw.sheet,draw.accent,.12),18);
          draw.text(toast,W/2,y+18,14,{ weight: 500 });
          ctx.globalAlpha = 1;
        }
      }
      const fade = 1-(now-faded)/190;
      if (fade > 0) {
        ctx.globalAlpha = Math.min(1,fade*fade*(3-2*fade));
        ctx.drawImage(ghost,0,0,W,H);
        ctx.globalAlpha = 1;
      }
      if (main) {
        const lit = glide('top screen',thor.hasAttribute('data-asleep') ? 0 : 1,20);
        const [,top,bottom] = prefs.brightness.map(n => Math.min(1,.45+1.1*n/100));
        thor.screens = { top: top*lit, bottom };
        thor.dispatchEvent(new CustomEvent('panelchange',{ detail: canvas }));
      }
      settled = !motion.moving && fade <= 0 && !touch?.pressed && !turning;
    }

    // Apply a change straight away, then let the animation frame finish any movement.
    function update() {
      dirty = false;
      render(performance.now());
      canvas.style.filter = 'brightness('+Math.min(1,.45+1.1*prefs.brightness[2]/100)+')';
      syncTargets();
      canvas.hidden = false;
      awake();
    }

    function syncTargets() {
      const before = [...targets.children].indexOf(document.activeElement);
      const nodes = actions.map(({ label,x,y,w,h,run,slide,min,value,set,checked,part,keys,off,upright,under },i) => {
        const old = targets.children[i], element = slide ? 'input' : 'button';
        const node = old?.localName === element && (part ? old.part === part : old.ariaLabel === label && !old.part) ? old : document.createElement(element);
        node.ariaLabel = label;
        const place = `left:${100*x/W}%;top:${100*y/H}%;width:${100*w/W}%;height:${100*h/H}%`;
        if (node.place !== place) node.style.cssText = node.place = place;
        if (slide) {
          node.type = 'range';
          node.min = min;
          node.max = 100;
          node.value = value;
          if (upright) node.ariaOrientation = 'vertical';
          node.oninput = () => { set(Number(node.value)); changed(); };
        } else {
          node.type = 'button';
          Object.assign(node,{ run, part, keys });
          node.toggleAttribute('data-under',!!under);
          node.ariaDisabled = off ? 'true' : null;
          if (part) node.dataset.part = part;
          if (checked === undefined || checked === null) node.removeAttribute('aria-pressed');
          else node.setAttribute('aria-pressed',!!checked);
        }
        return node;
      });
      if (nodes.every((node,i) => targets.children[i] === node) && nodes.length === targets.childElementCount) return;
      const kept = targets.contains(document.activeElement) && document.activeElement.part;
      targets.replaceChildren(...nodes);
      if (before >= 0) (nodes.find(n => kept && n.part === kept) || nodes[Math.min(before,nodes.length-1)])?.focus({ preventScroll: true });
    }

    // ---- Touch ----

    // Touches arrive in panel units from the flat pictures and from the 3D model, so all of them feel the same.
    const hit = (x,y) => actions.find(a => x >= a.x && x < a.x+a.w && y >= a.y && y < a.y+a.h);

    function press(x, y, mouse) {
      const target = hit(x,y);
      clearTimeout(holding);
      if (edit && (!target || target.part)) {
        touch = { edit: true, x, y, last: [x,y] };
        touch.grabbed = edit.press(x,y,mouse ? 3 : 8) || mouse;
        // On the web page a quick swipe over the panel still scrolls. A short hold, or a sideways move, takes the part.
        if (!touch.grabbed && target) holding = setTimeout(() => { if (touch) touch.grabbed = true; },110);
        return;
      }
      if (!target) return;
      touch = { target, x, y, start: x, dx: 0, last: [x,y], pressed: target.label, trail: [[performance.now(),x]], grabbed: target.upright };
      if (target.slide && mouse) slide(x,y);
      if (target.hold) holding = setTimeout(() => {
        if (!touch?.pressed) return;
        touch = null;
        target.hold();
        update();
      },450);
      awake();
    }

    function slide(x, y) {
      touch.sliding = true;
      touch.target.slide(x,y);
    }

    // Returns true while the panel follows the finger. The model has its own check for a finger that only wobbles.
    function move(x, y, sure) {
      if (!touch) return false;
      touch.last = [x,y];
      if (touch.edit) {
        const across = Math.abs(x-touch.x), along = Math.abs(y-touch.y);
        if (!touch.grabbed && !sure) {
          if (Math.hypot(across,along) < 5) return false;
          if (across <= along) return release(), false;
        }
        touch.grabbed = true;
        const follows = edit.move(x,y,performance.now());
        settled = false;
        awake();
        return follows;
      }
      const { target } = touch, dx = x-touch.x, dy = y-touch.y;
      if (!touch.sliding && !touch.swiping) {
        const along = target.upright ? Math.abs(dy) > Math.abs(dx) : Math.abs(dx) > Math.abs(dy);
        if (!sure && Math.hypot(dx,dy) < 5) return false;
        clearTimeout(holding);
        if (!along || !target.slide && !(target.pager && layout.tiles.length > 1)) return false;
        touch.pressed = null;
        if (target.slide) touch.sliding = true;
        else {
          // Start from here, so the tiles don't jump by the distance it took to recognise a swipe.
          touch.x = x;
          touch.page = motion.value('page',page);
          touch.swiping = true;
          return true;
        }
      }
      if (touch.sliding) slide(x,y);
      else {
        touch.dx = dx;
        touch.trail = [...touch.trail.filter(([t]) => performance.now()-t < 90),[performance.now(),x]];
        settled = false;
      }
      awake();
      return true;
    }

    // Let go. A tap acts here instead of waiting for the click, which browsers leave out right after a drag.
    function release(tap) {
      clearTimeout(holding);
      if (!touch) return;
      if (touch.edit) {
        touch = null;
        edit?.release(tap);
        return update();
      }
      const { target,sliding,swiping,trail,start,last } = touch;
      let still = !sliding;
      if (swiping) {
        const at = position(), [then,x] = trail[0], across = last[0]-start;
        const speed = (x-last[0])/width/Math.max(16,performance.now()-then)*1000;
        const way = Math.abs(speed) > .5 ? Math.sign(speed) : Math.abs(across) > width*.2 ? -Math.sign(across) : 0;
        motion.set('page',at,Math.max(-9,Math.min(9,speed)));
        touch = null;
        // A quick flick back cancels the turn. A finger that barely slipped meant to tap.
        const step = way === -Math.sign(across) ? way : 0;
        page = Math.max(0,Math.min(layout.tiles.length-1,page+step));
        update();
        still = !step && Math.abs(across) < 12;
      }
      touch = null;
      settled = false;
      awake();
      if (!tap || !still || hit(...last)?.label !== target.label) return;
      if (target.slide) target.slide(...last);
      else target.run();
      update();
    }

    function locate(e) {
      const r = targets.getBoundingClientRect();
      return [(e.clientX-r.left)/r.width*W,(e.clientY-r.top)/r.height*H];
    }
    let released = -Infinity;
    targets.onpointerdown = e => {
      if (!e.isPrimary || e.button) return;
      press(...locate(e),e.pointerType === 'mouse');
      if (touch?.sliding || touch?.edit && e.pointerType === 'mouse') targets.setPointerCapture(e.pointerId);
    };
    targets.onpointermove = e => {
      if (!e.isPrimary) return;
      if (!touch) {
        const over = hit(...locate(e));
        targets.style.cursor = over?.part ? 'grab' : over?.slide ? over.upright ? 'ns-resize' : 'ew-resize' : over ? 'pointer' : '';
      } else if (move(...locate(e)) && !targets.hasPointerCapture(e.pointerId)) targets.setPointerCapture(e.pointerId);
    };
    targets.onpointerup = e => {
      if (!e.isPrimary || e.button) return;
      released = e.timeStamp;
      release(true);
    };
    targets.onpointercancel = () => release();
    targets.onpointerleave = e => {
      if (!targets.hasPointerCapture(e.pointerId)) release();
    };
    targets.addEventListener('touchmove',e => { if (touch?.grabbed || edit?.busy) e.preventDefault(); },{ passive: false });
    targets.oncontextmenu = e => e.preventDefault();
    // Keyboards and screen readers click without a press.
    targets.onclick = e => {
      if (e.detail && e.timeStamp-released <= 700 || !e.target.run || e.target.ariaDisabled) return;
      e.target.run();
      update();
    };
    targets.onkeydown = e => {
      const act = e.target.keys?.[e.key];
      if (e.key === 'Escape' && dialog) dismiss();
      else if (act) act();
      else return;
      e.preventDefault();
      update();
    };

    const refresh = () => {
      dirty = true;
      if (!visible.size) update();
      else awake();
    };
    const self = { refresh, restart, show, hit, press, move, release, replay, turnOff };
    views.push(self);
    return self;
  }

  const main = view(document.querySelector('#panel'),document.querySelector('#demo .targets'));
  view(document.querySelector('.arrange canvas'),document.querySelector('.arrange .targets'),{ arranging: true });
  const home = () => { wake(); main.show('settings'); };

  // The numbers beside the panel follow it.
  function tell() {
    const rate = profiles[current].rate;
    hub.textContent = rate;
    for (const button of caps) button.setAttribute('aria-pressed',parseInt(button.textContent) === rate);
    rotor.getAnimations()[0]?.updatePlaybackRate(rate/60);
  }
  views.push({ refresh: tell, restart() {} });

  thor.addEventListener('wake',home);
  thor.addEventListener('gamechange',e => {
    current = e.detail;
    main.show('settings');
    changed();
  });
  thor.addEventListener('beforegamechange',() => remember(current));
  for (const button of caps) button.onclick = () => setRate(parseInt(button.textContent));
  themes.forEach((t,i) => { t.onchange = () => setTheme(i); });
  document.querySelector('.restart').onclick = reset;
  picker.hidden = rates.hidden = false;
  reset();
  Promise.all([400,700].map(weight => document.fonts.load(weight+' 14px Roboto'))).then(changed);
  return { home, off: main.turnOff, tasks: () => { remember(current); main.show('tasks'); }, replay: main.replay, hit: main.hit, press: main.press, move: main.move, release: main.release,
    mode: () => { wake(); main.show('mode'); }, cycle: step => { home(); setTheme((theme+step+themes.length)%themes.length); } };
}
