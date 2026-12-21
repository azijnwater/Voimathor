import { paint } from './panel-draw.js';
import { palettes } from './panel-assets.js';
import { springs } from './springs.js';

const modes = ['Auto','Max','Balanced','Battery saver','Custom'];
const fan = ['Auto','Performance','Balanced','Quiet','Fixed speed',"Thor's own",'Off'];
const performanceIcons = ['qs_performance','height_performance_mode','performance_mode','normal_mode','memory'];
const fanIcons = ['fan_smart_mode','fan_sport_mode','fan_normal','fan_quiet_mode','fan_custom_mode','qs_fan_control','ban_on_use'];
const screens = ['Dual Screen','Top Only','Bottom Only'];
const speed = [32,57,41,23,50,51,0];

// The graph is a simulated run, independent of browser timing and video decoding.
export function readouts(seconds, rate, profile, fixed) {
  const warmth = t => Math.sin(t*.51)+.56*Math.sin(t*1.37);
  const load = Math.log2(rate/60);
  const temp = Math.round(63+4*load+1.6*warmth(seconds));
  const rpm = profile === 4 ? fixed : profile === 6 ? 0 :
    Math.round(speed[profile]+3*load+1.7*warmth(seconds-1.6));
  const frame = Math.floor(seconds*rate);
  const interval = 1000/rate;
  const samples = Array.from({length:96}, (_,i) => {
    const n = frame+i-95;
    const phase = n % (57*rate);
    const delay = phase === 9*rate ? 18 : phase === 32*rate ? 26 : phase === 48*rate ? 13 : 0;
    return interval*(1+.009*Math.sin(n*1.25)) + delay;
  });
  // Average the most recent half second. A slow frame briefly lowers the
  // counter, then stays on the graph as it scrolls past.
  const recent = samples.slice(-rate/2);
  const fps = Math.round(1000*recent.length / recent.reduce((sum,ms) => sum+ms,0));
  const slowest = Math.max(...recent);
  const pace = slowest > interval+5 ? slowest : interval;
  // Sample clocks and power together. Memory changes more slowly.
  const t = Math.floor(seconds*2)/2;
  const activity = warmth(t);
  const cpu = Math.round(595 + 130*load + 36*activity + 14*Math.sin(t*2.7));
  const gpu = Math.round(348 + 78*load + 18*activity + 9*Math.sin(t*1.8));
  const power = 7.38 + 1.65*load + .23*activity + .08*Math.sin(t*2.1);
  const ram = 5.83 + .053*Math.sin(t*.33) + .016*Math.sin(t*.83);
  return { temp, speed:rpm, samples, drift:seconds*rate-frame, pace, fps, cpu, gpu, power, ram };
}
const extraPages = [
  [['Wi-Fi','status_wifi_3'],['Bluetooth','bluetooth'],['Refresh Rate','qs_refresh_rate'],['Theme Mode','qs_theme_mode'],
    ['Media Mute','qs_mute'],['Night Light','qs_night_light'],['Force Landscape','landscape'],['System Vibration','qs_vibrate']],
  [['Direct Power Supply','qs_charging_separation'],['Charge Limit','qs_charge_limit'],['Key Mapper','qs_key_mapper'],
    ['Home Lock','qs_prevent_home'],['Keep Screen On','keep'],['Sleep Now','close_screen']],
];

export function previewPanel(thor, game, announce) {
  const panel = document.querySelector('#panel');
  const targets = document.querySelector('.targets');
  const rates = document.querySelector('.rates');
  const caps = [...rates.querySelectorAll('button')];
  const picker = document.querySelector('.themes fieldset');
  const themes = [...picker.querySelectorAll('input')];
  const legend = picker.querySelector('strong');
  const hub = document.querySelector('.hub strong');
  const rotor = document.querySelector('.rotor');
  const film = document.querySelector('#gameplay');
  const recents = new Map();
  let current = 0, prefs, profiles, page, tab, dialog, theme, message, toast = '', timer;
  let actions, draw;
  let seconds = 0;

  // One animation frame drives everything that moves on the panel. It stops when both copies are out of view, or when
  // nothing is moving.
  const visible = new Set();
  const motion = springs();
  const { glide } = motion;
  const ghost = document.createElement('canvas');
  let faded = -Infinity;
  let queued, painted = 0, changed = true, settled = false;

  // The readings run while the game does, or while someone is looking at the panel itself.
  function live() {
    return tab==='settings' && prefs.mode!==1 && !dialog && (!film.paused || visible.has(panel));
  }

  function wake() {
    if (queued || !visible.size || document.hidden) return;
    queued = requestAnimationFrame(frame);
  }

  function frame(now) {
    queued = null;
    if (!visible.size) return;
    const running = live();
    if (running && settled && !changed) {
      // Scrolling the graph needs no more than 60 frames a second, or 30 to match the game on the small model.
      const close = visible.has(panel) || thor.closest('dialog');
      if (now-painted < (close ? 14 : 30)) return wake();
    }
    if (running) seconds += Math.min(.1,Math.max(0,now-painted)/1000);
    if (changed) update();
    else render(now,running && settled && !message && !prefs['Night Light']);
    painted = now;
    thor.dispatchEvent(new CustomEvent('panelchange',{ detail:panel }));
    if (running || !settled) wake();
  }

  const watch = new IntersectionObserver(entries => {
    for (const e of entries) {
      if (e.isIntersecting) visible.add(e.target);
      else visible.delete(e.target);
    }
    changed = true;
    wake();
  });
  watch.observe(thor);
  watch.observe(panel);
  document.addEventListener('visibilitychange',wake);
  film.addEventListener('play',wake);

  // Keep a copy of the current picture and fade it out over the next one.
  function dissolve() {
    if (!visible.size) return;
    ghost.width = panel.width;
    ghost.height = panel.height;
    ghost.getContext('2d').drawImage(panel,0,0);
    faded = performance.now();
  }

  function reset() {
    prefs = { fan: 0, fixed: 50, hz: 60, mode: 0, muted: true, fahrenheit: false,
      brightness: [100,100,100], volume: [60,60,60], 'Wi-Fi': true, 'System Vibration': true };
    seconds = 0;
    profiles = game.games.map(() => ({ rate: 60, performance: 0 }));
    recents.clear();
    page = 0;
    setTheme(0);
  }

  function show(next) {
    if (tab) dissolve();
    tab = next;
    dialog = null;
    message = '';
    game.sleep(tab === 'off' || prefs.mode === 2, tab === 'off');
    update();
  }

  function home() {
    prefs.mode = 0;
    show('settings');
  }

  function setTheme(index) {
    theme = index;
    themes[index].checked = true;
    legend.textContent = themes[index].title;
    home();
  }

  function setRate(rate) {
    profiles[current] = { rate, performance: 0 };
    if (rate === 40 || rate === 120) prefs.hz = 120;
    dialog = null;
    page = 0;
    home();
  }

  function refresh() {
    prefs.hz = 180-prefs.hz;
    update();
  }

  function notify(value) {
    clearTimeout(timer);
    message = toast = value;
    announce(value);
    update();
    timer = setTimeout(() => { message = ''; update(); }, 1500);
  }

  function replay() {
    game.seek(-3);
    notify('Replay · 3 s');
  }

  function clearTasks() {
    const n = recents.size - Number(recents.has(current));
    recents.clear();
    if (dialog) dissolve();
    dialog = null;
    notify(n ? 'Cleared '+n+' background task'+(n === 1 ? '' : 's') : 'No background tasks to clear');
  }

  function turn(delta) {
    page = Math.max(0, Math.min(extraPages.length, page+delta));
    update();
  }

  // Everything the panel responds to, in the order a touch finds it. A round tile shows its own press.
  function area(label,x,y,w,h,run,options={}) {
    actions.push({ label,x,y,w,h,run,...options });
    const { round } = options;
    const down = round ? draw.press(label) : 0;
    if (down < .01) return;
    draw.ctx.globalAlpha = .09*down;
    draw.box(x,y,w,h,draw.ink,round);
    draw.ctx.globalAlpha = 1;
  }

  function slider(label,x,y,width,value,set,id,min=0) {
    const { ctx,box,text,icon,accent,ink,fourth,on } = draw;
    ctx.save();
    box(x,y,width,32,fourth,16);
    ctx.clip();
    // Under a finger the fill stays with it. A tap or an arrow key lets it slide over.
    const level = glide('slider '+label,value/100,touch?.sliding ? 90 : 24);
    box(x,y,width*level,32,accent);
    icon(id,x+18,y+16,18,draw.mix(ink,on,level*9-.9));
    ctx.restore();
    if (min) text(value+'%',x+width+28,y+17,14,ink,500);
    let last = value;
    const slide = u => {
      const next = Math.max(min,Math.min(100,Math.round(100*(u-x)/width)));
      if (next === last) return;
      set(last = next);
      changed = true;
      if (visible.size) wake();
      else update();
    };
    area(label,x,y-5,width,42,null,{ slide, value, min, set });
  }

  function open(content) {
    dissolve();
    if (!dialog) motion.set('sheet',.94);
    dialog = content;
    message = '';
    update();
  }

  function options(title,items,selected,select,icons=[]) {
    open(() => {
      const { box,text,arc,icon,ink,fourth,accent,soft } = draw;
      const fixed = title === 'Fan Control' && prefs.fan === 4;
      const step = Math.min(58, (fixed ? 340 : 390)/items.length);
      const h = 62+step*items.length+(fixed ? 46 : 0), top = (523-h)/2;
      sheet(title,top,h);
      items.forEach((value,i) => {
        const y = top+48+i*step, mid = y+step/2;
        if (i) box(154,y,292,1.3,fourth);
        if (icons[i]) icon(icons[i],167,mid,22,ink);
        const swatch = palettes[value];
        if (swatch) {
          box(156,mid-11,22,22,swatch.panelBackground,11);
          arc(167,mid,11,soft,1);
          box(162,mid-5,10,10,swatch.accent,5);
        }
        text(value,icons[i] || swatch ? 207 : 156,mid+1,15.7,ink,400,206,'left');
        arc(434,mid,10,selected === i ? accent : soft,2);
        if (selected === i) box(428,mid-6,12,12,accent,6);
        area(value,132,y,336,step,() => {
          // Mark the choice before the sheet fades away.
          selected = i;
          render(performance.now());
          dissolve();
          dialog = null;
          select(i);
          update();
        },{ checked: selected === i, round: 10 });
      });
      if (fixed) slider('Fan speed',156,top+h-51,242,prefs.fixed,n => prefs.fixed=n,'fan_normal',20);
    });
  }

  function sheet(title,top,h) {
    const { ctx,box,text,dialog:fill } = draw;
    box(0,0,600,523,'#0007');
    const size = glide('sheet',1,26);
    ctx.translate(300*(1-size),(top+h/2)*(1-size));
    ctx.scale(size,size);
    box(132,top,336,h,fill,22);
    text(title,300,top+27,18,draw.ink,700);
  }

  function chooseFan() {
    const items = profiles[current].performance === 1 ? fan.slice(0,-1) : fan;
    options('Fan Control',items,prefs.fan,i => {
      prefs.fan = i;
      if (i === 4) chooseFan();
    },fanIcons);
  }

  function clean() {
    open(() => {
      const { text,ink,accent } = draw;
      sheet('Close Background Apps',155,213);
      ['You may lose unsaved work. Apps playing','music or downloading files stay open if','they use a foreground service.'].forEach((line,i) =>
        text(line,300,222+i*21,15,ink,400,300));
      text('Cancel',202,328,16,accent,600);
      text('Close Apps',381,328,16,accent,600);
      area('Cancel',132,295,151,64,dismiss,{ round: 20 });
      area('Close Apps',283,295,185,64,clearTasks,{ round: 20 });
    });
  }

  function dismiss() {
    if (!dialog) return;
    dissolve();
    dialog = null;
    update();
  }

  function readings() {
    const sample = readouts(seconds,profiles[current].rate,prefs.fan,prefs.fixed);
    draw.counter(sample,prefs.hz);
    draw.readings(prefs.fahrenheit,sample);
  }

  // The tiles follow a finger sideways. Both ends give a little.
  const width = 331;
  function position() {
    if (!touch?.swiping) return glide('page',page,17);
    const at = touch.page-touch.dx/width, end = extraPages.length;
    return at < 0 ? at*.3 : at > end ? end+(at-end)*.3 : at;
  }

  function dashboard() {
    const { ctx,box,card,accent,soft,mix } = draw;
    readings();
    area('Refresh rate',19,51,221,226,refresh,{ round: 22 });
    area('Temperature',19,288,105,96,() => {
      prefs.fahrenheit = !prefs.fahrenheit;
      update();
    },{ round: 22 });
    box(250,51,331,226,card,22);
    const at = position();
    ctx.save();
    ctx.beginPath();
    ctx.rect(252,51,327,226);
    ctx.clip();
    for (let i=Math.max(0,Math.floor(at)); i<=Math.min(extraPages.length,Math.ceil(at)); i++) tiles(i,(i-at)*width);
    ctx.restore();
    if (Math.abs(page-at) >= 1) tiles(page,2*width);
    for (let i=0; i<=extraPages.length; i++) {
      box(397+i*15.5,264.5,7,7,mix(accent,soft,Math.abs(i-at)),4);
      area('Tile page '+(i+1),389.25+i*15.5,254,15.5,22,() => turn(i-page),{ pager:true, checked:page===i });
    }
  }

  function tiles(index,shift) {
    const profile = profiles[current];
    function button(i,label,id,caption,active,run) {
      const x = 300.5+i%4*77, y = i<4 ? 91.5 : 195.5;
      draw.tile(x+shift,y,id,caption,active,label);
      if (index === page) area(label,x-38.5,y-37,77,99,run,{ pager:true, checked:active });
    }
    if (index === 0) {
      button(0,'Performance','qs_performance',modes[profile.performance],true,() =>
        options('Performance Mode',modes,profile.performance,i => {
          profile.performance = i;
          if (i === 1 && prefs.fan === 6) prefs.fan = 0;
        },performanceIcons));
      button(1,'Fan','qs_fan_control',fan[prefs.fan],prefs.fan !== 6,chooseFan);
      button(2,'Frame target','qs_fps_target',profile.rate+' FPS',profile.performance === 0,() =>
        options('FPS Target',caps.map(b => b.textContent),caps.findIndex(b => parseInt(b.textContent) === profile.rate),
          i => setRate(parseInt(caps[i].textContent))));
      button(3,'Clean memory','qs_clean','Clean\nMemory',false,clean);
      button(4,'Instant replay','qs_instant_replay','Save 30 s',true,replay);
      button(5,'Microphone',prefs.muted ? 'micOff' : 'mic',prefs.muted ? 'Mic Muted' : 'Mute Mic',prefs.muted,() => {
        prefs.muted = !prefs.muted;
        update();
      });
      button(6,'Turn off displays','blank','Turn off\ndisplays',false,off);
      button(7,'Clear all tasks','qs_clear_tasks','Clear All\nTasks',false,clearTasks);
    } else {
      extraPages[index-1].forEach(([label,id],i) => {
        const actions = {
          'Theme Mode': () => options('Theme Mode',themes.map(t => t.title),theme,setTheme),
          'Refresh Rate': refresh,
          'Sleep Now': off,
        };
        const toggle = () => { prefs[label] = !prefs[label]; update(); };
        let caption = label, active = !!prefs[label];
        if (label === 'Refresh Rate') {
          caption = prefs.hz+' Hz';
          active = prefs.hz === 120;
        } else if (label === 'Theme Mode') {
          caption = themes[theme].title;
          active = true;
        } else if (label === 'Charge Limit' && active) {
          caption = '80% Charge Limit';
        }
        button(i,label,id,caption.replace(/ (?!.* )/,'\n'),active,actions[label] || toggle);
      });
    }
  }

  function mode() {
    const { box,tile,text,card } = draw;
    box(19,54,562,110,card,22);
    screens.forEach((name,i) => {
      const x = 138+i*162;
      tile(x,95,['dual_screen_display','just_screen_above','just_screen_below'][i],name,prefs.mode===i,name);
      area(name,x-72,56,144,106,() => {
        prefs.mode = i;
        show('mode');
      });
    });
    ['brightness','volume'].forEach((key,col) => {
      const x = 19+col*287, values = prefs[key];
      box(x,175,275,209,card,22);
      screens.forEach((name,i) => {
        const y = 201+i*66;
        const label = name.replace('Only','Screen');
        const [which,screen] = label.split(' ');
        text(which,x+40,y+1,12.5);
        text(screen,x+40,y+16,12.5);
        const id = key === 'brightness' ? (values[i] > 50 ? 2 : values[i] ? 1 : 0) : Math.ceil(values[i]*.03);
        slider(label+' '+key,x+76,y-8,179,values[i],n => {
          if (i===0) values.fill(n);
          else values[i]=n;
        },key+'_'+id);
      });
    });
  }

  function remember(index) {
    if (film.readyState < 2) return;
    const frame = document.createElement('canvas');
    frame.width = 320;
    frame.height = 180;
    frame.getContext('2d').drawImage(film,0,0,320,180);
    recents.set(index,frame);
  }

  function tasks() {
    remember(current);
    show('tasks');
  }

  function overview() {
    const { ctx,box,text,card } = draw;
    const items = [...recents].reverse();
    const w = Math.min(325,542/items.length-10);
    items.forEach(([index,frame],i) => {
      const x = 300-(w+10)*items.length/2+i*(w+10)+5;
      const h = w*9/16;
      box(x,190-h/2,w,h+58,card,16);
      ctx.drawImage(frame,x+6,196-h/2,w-12,h-6);
      text(game.games[index][0],x+w/2,218+h/2,16,draw.ink,500,w-14);
      area(game.games[index][0],x,190-h/2,w,h+58,() => {
        if (index!==current) game.choose(index);
        home();
      },{ round: 16 });
    });
    if (!items.length) text('No recent items',300,202,18);
  }

  // Draw the panel as it looks at this moment. While only the readings move, redraw just their cards.
  function render(now,readingsOnly = false) {
    motion.begin(now,{ full: !readingsOnly, snap: !visible.size });
    draw = paint(panel,themes[theme].title,{ glide, pressed: touch?.pressed });
    const { ctx,box,status,tile,text,bg,card } = draw;
    if (readingsOnly) {
      box(19,51,221,333,bg);
      box(250,288,331,96,bg);
      return readings();
    }
    actions = [];
    const black = tab==='off' || prefs.mode===1;
    box(0,0,600,523,black ? '#000' : bg);
    if (black) {
      area('Wake displays',0,0,600,523,home);
    } else {
      status(prefs['Wi-Fi'],prefs.Bluetooth);
      if (tab==='mode') mode();
      if (tab==='settings') dashboard();
      if (tab==='tasks') overview();
      box(19,395,562,110,card,22);
      ['Mode','Tasks','Settings'].forEach((label,i) => {
        const x = 169.5+i*130.5;
        tile(x,438,['screen_control','task_manage','system_set'][i],label,tab===label.toLowerCase(),label);
        area(label,x-65,396,130,108,[() => show('mode'),tasks,() => show('settings')][i]);
      });
      if (dialog) {
        actions = [];
        ctx.save();
        dialog();
        ctx.restore();
        area('Dismiss',0,0,600,523,dismiss);
      }
      const shown = glide('toast',message ? 1 : 0,message ? 30 : 18);
      if (shown > .01 && !dialog) {
        ctx.globalAlpha = Math.min(1,shown);
        box(110,346+14*(1-shown),380,46,'#111d',23);
        text(toast,300,370+14*(1-shown),16,'white',500,346);
        ctx.globalAlpha = 1;
      }
    }
    const warm = glide('warmth',prefs['Night Light'] ? 1 : 0,14);
    if (!black && warm > .01) {
      ctx.globalAlpha = warm;
      box(0,0,600,523,'#ff91202b');
      ctx.globalAlpha = 1;
    }
    const lit = glide('top screen',thor.hasAttribute('data-asleep') ? 0 : 1,20);
    const [,top,bottom] = prefs.brightness.map(n => .15 + .85*n/100);
    thor.screens = { top: top*lit, bottom, warm };
    const fade = 1-(now-faded)/190;
    if (fade > 0) {
      ctx.globalAlpha = Math.min(1,fade*fade*(3-2*fade));
      ctx.drawImage(ghost,0,0,600,523);
      ctx.globalAlpha = 1;
    }
    settled = !motion.moving && fade <= 0 && !touch?.pressed;
  }

  // Apply a change straight away, then let the animation frame finish any movement.
  function update() {
    changed = false;
    render(performance.now());
    const rate = profiles[current].rate;
    hub.textContent = rate;
    for (const button of caps) button.setAttribute('aria-pressed',parseInt(button.textContent)===rate);
    rotor.getAnimations()[0]?.updatePlaybackRate(rate/60);
    panel.style.filter = 'brightness('+thor.screens.bottom+')';
    syncTargets();
    panel.hidden = false;
    wake();
  }

  function syncTargets() {
    const before = [...targets.children].indexOf(document.activeElement);
    const nodes = actions.map(({label,x,y,w,h,run,slide,min,value,set,checked},i) => {
      const old = targets.children[i];
      const element = slide ? 'input' : 'button';
      const node = old?.localName === element && old.ariaLabel === label ? old : document.createElement(element);
      node.ariaLabel = label;
      const place = 'left:'+x/6+'%;top:'+y/5.23+'%;width:'+w/6+'%;height:'+h/5.23+'%';
      if (node.place !== place) node.style.cssText = node.place = place;
      if (slide) {
        node.type = 'range';
        node.min = min;
        node.max = 100;
        node.value = value;
        node.oninput = () => { set(Number(node.value)); update(); };
      } else {
        node.type = 'button';
        node.run = run;
        if (checked !== undefined) node.setAttribute('aria-pressed',checked);
      }
      return node;
    });
    if (nodes.every((node,i) => targets.children[i]===node) && nodes.length===targets.childElementCount) return;
    targets.replaceChildren(...nodes);
    if (before>=0) nodes[Math.min(before,nodes.length-1)].focus({preventScroll:true});
  }

  function off() { show('off'); }

  // Touches arrive in panel units from the flat preview and from the 3D model, so both feel the same.
  let touch;
  function press(x,y,mouse) {
    const target = hit(x,y);
    if (!target) return;
    touch = { target, x, y, start: x, dx: 0, last: [x,y], pressed: target.label, trail: [[performance.now(),x]] };
    if (target.slide && mouse) slide(x);
    wake();
  }

  function slide(x) {
    touch.sliding = true;
    touch.target.slide(x);
  }

  // Returns true while the panel follows the finger. The model has its own check for a finger that only wobbles.
  function move(x,y,sure) {
    if (!touch) return false;
    const { target } = touch;
    const dx = x-touch.x, dy = y-touch.y;
    touch.last = [x,y];
    if (!touch.sliding && !touch.swiping) {
      if (!sure && Math.hypot(dx,dy) < 5 || Math.abs(dx) <= Math.abs(dy) || !target.slide && !target.pager) return false;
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
    if (touch.sliding) slide(x);
    else {
      touch.dx = dx;
      touch.trail = [...touch.trail.filter(([t]) => performance.now()-t < 90),[performance.now(),x]];
      settled = false;
    }
    wake();
    return true;
  }

  // Let go. A tap acts here instead of waiting for the click, which browsers leave out right after a drag.
  function release(tap) {
    if (!touch) return;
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
      turn(step);
      still = !step && Math.abs(across) < 12;
    }
    touch = null;
    settled = false;
    wake();
    if (!tap || !still || hit(...last)?.label !== target.label) return;
    if (target.slide) target.slide(last[0]);
    else target.run();
  }

  function hit(x,y) {
    return actions.find(a => x>=a.x && x<a.x+a.w && y>=a.y && y<a.y+a.h);
  }

  function locate(e) {
    const r = targets.getBoundingClientRect();
    return [(e.clientX-r.left)/r.width*600,(e.clientY-r.top)/r.height*523];
  }
  let released = -Infinity;
  targets.onpointerdown = e => {
    if (!e.isPrimary || e.button) return;
    press(...locate(e),e.pointerType === 'mouse');
    if (touch?.sliding) targets.setPointerCapture(e.pointerId);
  };
  targets.onpointermove = e => {
    if (!e.isPrimary) return;
    if (!touch) targets.style.cursor = hit(...locate(e))?.slide ? 'ew-resize' : 'pointer';
    else if (move(...locate(e)) && !targets.hasPointerCapture(e.pointerId)) targets.setPointerCapture(e.pointerId);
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
  // Keyboards and screen readers click without a press.
  targets.onclick = e => {
    if (!e.detail || e.timeStamp-released > 700) e.target.run?.();
  };
  targets.onkeydown = e => {
    if (e.key==='Escape') { e.preventDefault(); dismiss(); }
  };
  thor.addEventListener('wake',home);
  thor.addEventListener('gamechange', e => {
    current = e.detail;
    show('settings');
  });
  thor.addEventListener('beforegamechange',() => remember(current));
  for (const button of caps) button.onclick = () => setRate(parseInt(button.textContent));
  themes.forEach((t,i) => { t.onchange = () => setTheme(i); });
  document.querySelector('.restart').onclick = reset;
  picker.hidden = rates.hidden = false;
  reset();
  document.fonts.load('400 14px Roboto').then(update);
  return { home,off,tasks,replay,hit,press,move,release,mode: () => show('mode'),
    cycle: step => setTheme((theme+step+themes.length)%themes.length) };
}
