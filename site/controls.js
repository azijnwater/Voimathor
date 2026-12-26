import { W, H } from './panel-draw.js';

function screenPoint(project, x, y, corners, beyond) {
  // Undo the perspective divide on the plane of the glass.
  const [[ax,ay,aw],[bx,by,bw],[cx,cy,cw]] = corners.map(p => project(...p));
  const a = (ax-x)*aw, b = (ay-y)*aw;
  const u = (bx-x)*bw - a, v = (by-y)*bw - b;
  const s = (cx-x)*cw - a, t = (cy-y)*cw - b;
  const det = u*t - s*v;
  if (det <= 0) return;
  const i = (s*b - t*a)/det, j = (v*a - u*b)/det;
  if (beyond || i >= 0 && i <= 1 && j >= 0 && j <= 1) return [i,j];
}

const deck = [[-37.15,-30.58,9.204], [37.15,-30.58,9.204], [-37.15,34.12,9.715]];
const lid = [[-66.4,-82.74,-67.14], [66.4,-82.74,-67.14], [-66.4,-45.39,-2.45]];

export function controls(thor, panel, game) {
  const next = () => game.next();
  const previous = () => game.next(-1);
  const theme = () => panel.cycle(1);
  const back = () => panel.cycle(-1);
  const tasks = () => panel.tasks();
  const power = () => thor.hasAttribute('data-asleep') ? panel.home() : panel.off();
  const keys = [
    [65.5,-11.9,6.8, next],
    [57.05,-3.9,6.8, previous],
    [57.05,-20.4,6.8, panel.replay],
    [48.6,-12,6.8, theme],
    [-55.85,9.5,6.8, panel.mode],
    [-55.85,23.2,6.8, panel.home],
    [-62.6,16.4,6.8, back],
    [-49.15,16.4,6.8, theme],
    [-46.4,-28.6,7.5, tasks],
    [46.4,-28.6,7.5, game.toggle],
    [-46.4,37.1,8, panel.home],
    [46.4,37.1,8, panel.mode],
    [0,42,7, panel.home],
    [-18.6,48,16, power],
    [-57.1,-12.2,6.8, panel.replay, 'seek'],
    [55.85,16.4,7.1, theme, 'theme'],
  ].map(([x,y,z,run,stick]) => ({ x,y,z,run,stick }));

  function pick(event) {
    if (!thor.projectPoint) return;
    const rect = thor.getBoundingClientRect();
    const x = (event.clientX - rect.left)/rect.width;
    const y = (event.clientY - rect.top)/rect.height;
    const project = thor.projectPoint;
    const xy = screenPoint(project,x,y,deck);
    if (thor.hasAttribute('data-both-off')) return { run: panel.home };
    if (xy) {
      const target = panel.hit(xy[0]*W,xy[1]*H);
      if (target) return { ...target, panel: xy.map((n,i) => n*[W,H][i]) };
    }
    if (screenPoint(project,x,y,lid)) return { run: next };
    if (!thor.deckFacing) return;
    const [left] = project(-75,0,9), [right] = project(75,0,9);
    const scale = Math.abs(right-left)*rect.width/150;
    if (scale < rect.width/450) return;
    let best, closest = Infinity;
    for (const key of keys) {
      const [u,v] = project(key.x,key.y,key.z);
      const distance = Math.hypot((u-x)*rect.width,(v-y)*rect.height);
      if (distance < closest && distance < Math.max(10,scale*(key.stick ? 9 : 5))) {
        closest = distance;
        best = key;
      }
    }
    return best;
  }

  const pointers = new Map();
  let down;
  function press(value) {
    thor.press = value;
    thor.dispatchEvent(new Event('controlchange'));
  }
  thor.addEventListener('contextmenu', event => event.preventDefault());
  thor.addEventListener('pointerdown', event => {
    if (!thor.navigation || ![0,2].includes(event.button) || pointers.size >= 2) return;
    thor.setPointerCapture(event.pointerId);
    pointers.set(event.pointerId,event);
    if (pointers.size === 2) {
      if (down?.target?.panel) panel.release();
      down = null;
      press(null);
      return;
    }
    const pan = event.shiftKey || event.button === 2;
    const target = pan ? null : pick(event);
    down = { target, x: event.clientX, y: event.clientY, pan, steps: 0 };
    if (keys.includes(target)) press([target.x,target.y+44.95,1,0]);
    if (target?.panel) panel.press(...target.panel,event.pointerType === 'mouse');
  });

  thor.addEventListener('pointermove', event => {
    const last = pointers.get(event.pointerId);
    if (!last) return;
    pointers.set(event.pointerId,event);
    const r = thor.getBoundingClientRect();
    const nav = thor.navigation;
    if (pointers.size === 2) {
      const other = [...pointers.values()].find(p => p !== event);
      const span = p => Math.max(8,Math.hypot(p.clientX-other.clientX,p.clientY-other.clientY));
      nav.zoomBy(span(event)/span(last), ((last.clientX+other.clientX)/2-r.left)/r.width-.5,
        ((last.clientY+other.clientY)/2-r.top)/r.height-.5,
        (event.clientX-last.clientX)/r.width/2,(event.clientY-last.clientY)/r.height/2);
      return;
    }
    // Lifting one finger after a pinch must not spin the model or tap a key.
    if (!down) return;
    const dx = event.clientX-down.x, dy = event.clientY-down.y;
    const key = down.target;
    // A fingertip rolls a little during a tap.
    if (!down.moved && Math.hypot(dx,dy) < (event.pointerType === 'touch' ? 9 : 5)) return;
    const u = (event.clientX-(down.moved ? last.clientX : down.x))/r.width;
    const v = (event.clientY-(down.moved ? last.clientY : down.y))/r.height;
    if (!down.moved) {
      down.moved = true;
      if (key && !key.stick) press(null);
    }
    if (down.pan) return nav.zoomBy(1,0,0,u,v);
    if (key?.panel) {
      const p = screenPoint(thor.projectPoint,(event.clientX-r.left)/r.width,(event.clientY-r.top)/r.height,deck,true);
      if (!p || panel.move(p[0]*W,p[1]*H,true)) return;
      // Not a slide or a swipe, so turn the Thor instead.
      panel.release();
      down.target = null;
      return nav.turn(u,v);
    }
    if (!key?.stick) return nav.turn(u,v);
    const scale = 3/Math.max(14,Math.hypot(dx,dy));
    press([key.x,key.y+44.95,dx*scale || .001,dy*scale]);
    const steps = Math.trunc((Math.abs(dx) >= Math.abs(dy) ? dx : -dy)/18);
    if (steps === down.steps) return;
    if (key.stick === 'seek') game.seek((steps-down.steps)*.5);
    else panel.cycle(Math.sign(steps-down.steps));
    down.steps = steps;
  });

  function release(event) {
    if (!pointers.delete(event.pointerId) || !down) return;
    const up = event.type === 'pointerup';
    const { target, moved } = down;
    down = null;
    if (keys.includes(target)) press(null);
    if (target?.panel) panel.release(up);
    else if (up && !moved) target?.run();
  }
  for (const type of ['pointerup','pointercancel','lostpointercapture']) thor.addEventListener(type, release);
  thor.addEventListener('keydown', event => {
    if (event.altKey || event.ctrlKey || event.metaKey) return;
    const action = { a: next, b: previous, x: panel.replay, y: theme, ' ': game.toggle, q: panel.home }[event.key.toLowerCase()];
    if (action) {
      event.preventDefault();
      action();
    }
  });
}
