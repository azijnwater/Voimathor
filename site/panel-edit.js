import { START, PARTS, COLUMNS, ROWS, place, pulled, stretch, add, tileGrid } from './panel-grid.js';
import { board, cells, frame } from './panel-draw.js';
import { say } from './words.js';

const names = { fps: say('Frame rate'), tiles: say('Tiles'), temp: say('Temperature'), fan: say('Fan'), gauges: say('Gauges'), line: say('Readings'), screens: say('Screen modes'),
  brightness: say('Brightness'), volume: say('Volume') };
const starter = [['performance','fan','replay','screenshot','lights','clean','mic','off'],['wifi','bluetooth','dnd','awake']];
export const startLayout = () => ({ pages: START, grid: [4,2], tiles: starter });

const { min, max, round, abs, hypot } = Math;
const clamp = (n,low,high) => max(low,min(high,n));
const tilesOn = pages => pages.flat().find(p => p.id === 'tiles');
const perPage = ({ grid }) => grid[0]*grid[1];
const inside = (r,x,y) => r && x >= r.x && x < r.x+r.w && y >= r.y && y < r.y+r.h;
const same = (a,b) => JSON.stringify(a) === JSON.stringify(b);

function chunk(tiles, size) {
  const all = tiles.flat(), out = [];
  for (let i=0; i<all.length; i+=size) out.push(all.slice(i,i+size));
  return out;
}

const withPages = (layout, pages) => ({ ...layout, pages, grid: tileGrid(layout.grid,tilesOn(layout.pages),tilesOn(pages)) });
const without = (page, id) => page.filter(p => p.id !== id);
const put = (pages, i, page) => pages.map((p,j) => i === j ? page : p);

// Arranging the panel. `store.layout` is what it shows and `store.tab` the page: 0 for Mode, 1 for Settings.
export function editor(store) {
  const f = frame(true), g = cells(f), undo = [];
  let selected, chosen, draft, tilePage = 0, tiles = store.layout.tiles;
  let held, touch, before;

  const now = () => draft || store.layout;
  const rectOf = id => { const p = now().pages[store.tab].find(p => p.id === id); return p && g.rect(p); };
  const boxOf = rect => board(rect,now().grid,true);
  const shownTiles = () => perPage(now()) === perPage(store.layout) ? tiles : chunk(tiles,perPage(now()));

  function save(layout) {
    if (same(layout,store.layout)) return;
    undo.push(store.layout);
    if (perPage(layout) !== perPage(store.layout)) layout.tiles = chunk(layout.tiles,perPage(layout));
    store.layout = layout;
    tiles = layout.tiles;
    tilePage = clamp(tilePage,0,tiles.length-1);
  }

  function takeBack() {
    if (!undo.length) return;
    store.layout = undo.pop();
    tiles = store.layout.tiles;
    chosen = null;
    tilePage = clamp(tilePage,0,tiles.length-1);
    if (!store.layout.pages.flat().some(p => p.id === selected)) selected = null;
  }

  // ---- Where the finger is ----

  const handles = r => {
    const side = { l: [r.x,r.y+r.h/2], t: [r.x+r.w/2,r.y], r: [r.x+r.w,r.y+r.h/2], b: [r.x+r.w/2,r.y+r.h] };
    if (min(r.w,r.h) < 120) return side;
    return { ...side, lt: [r.x,r.y], tr: [r.x+r.w,r.y], lb: [r.x,r.y+r.h], rb: [r.x+r.w,r.y+r.h] };
  };

  // The numbered pages at the foot of the open tile box, and the plus that adds one.
  function spots(r) {
    const count = min(8,tiles.length+1), w = min(56,(r.w-16)/count), left = r.x+(r.w-w*count)/2;
    const all = Array.from({ length: count },(_,i) => ({ x: left+i*w+3, y: r.y+r.h-41, w: w-6, h: 33 }));
    const at = (x,y) => inside({ x: left, y: r.y+r.h-46, w: w*count, h: 54 },x,y) ? clamp(Math.trunc((x-left)/w),0,count-1) : -1;
    return { all, at };
  }

  // Returns whether the finger is on something that moves, so the web page leaves it alone.
  function press(x, y, slop) {
    const r = rectOf(selected);
    touch = { x, y, slop };
    if (r) {
      const inset = min(selected === 'tiles' ? 6 : 14,min(r.w,r.h)*.16);
      if (!inside({ x: r.x+inset, y: r.y+inset, w: r.w-2*inset, h: r.h-2*inset },x,y)) {
        const [edge,[u,v]] = Object.entries(handles(r)).sort(([,a],[,b]) => hypot(a[0]-x,a[1]-y)-hypot(b[0]-x,b[1]-y))[0];
        if (hypot(u-x,v-y) <= 24) {
          before = store.layout;
          touch.edge = edge;
          return true;
        }
      }
      if (selected === 'tiles' && inside(r,x,y)) {
        const b = boxOf(r);
        touch.nearPages = y > r.y+r.h-42;
        if (y-r.y < b.height) touch.tile = tiles[tilePage]?.[b.indexAt(x,y)];
      }
    }
    touch.part = store.layout.pages[store.tab].find(p => inside(g.rect(p),x,y));
    return false;
  }

  function lift(x, y) {
    before = store.layout;
    const { part, tile } = touch;
    if (tile) {
      const r = rectOf('tiles'), b = boxOf(r), i = b.indexAt(touch.x,touch.y), spot = b.spot(i);
      held = { tile, hold: [spot.x+b.w/2-touch.x,spot.y+b.h/2-touch.y], from: tiles, index: i };
      chosen = null;
    } else {
      selected = part.id;
      chosen = null;
      held = { part, home: g.rect(part), from: store.tab, col: part.x, row: part.y };
    }
    held.zone = 0;
    held.x = x;
  }

  function move(x, y, time) {
    if (!touch) return false;
    if (touch.edge) {
      const page = before.pages[store.tab], was = page.find(p => p.id === selected);
      const next = pulled(was,touch.edge,round((x-touch.x)/g.w),round((y-touch.y)/g.h));
      if (same(next,touch.last)) return true;
      touch.last = next;
      const room = stretch(page,was,next,touch.edge);
      if (room) draft = withPages(before,put(before.pages,store.tab,room));
      return true;
    }
    if (!held) {
      if (!touch.part) return false;
      if (hypot(x-touch.x,y-touch.y) <= touch.slop) return true;
      lift(x,y);
    }
    held.x = x;
    held.y = y;
    if (held.tile) moveTile(x,y,time);
    else movePart(x,y,time);
    return true;
  }

  // Resting at the side, or on a page number, turns the page after a moment.
  function turning(x, zone, time) {
    if (!zone) held.away = true;
    const side = held.away || abs(x-touch.x) > 8 ? zone : 0;
    if (side !== held.zone) {
      held.zone = side;
      held.since = time;
    }
  }

  const steady = (at, last) => abs(at-last) < .65 ? last : round(at);
  function show(pages, key) {
    held.key = key;
    if (pages) draft = withPages(before,pages);
  }

  function movePart(x, y, time) {
    const { part, home } = held, other = 1-held.from, bar = y > f.y+f.h+12, toPage = bar && x < f.x+f.w/2;
    const pages = before.pages.map(p => without(p,part.id));
    held.at = [home.x+x-touch.x,home.y+y-touch.y];
    held.removing = bar && !toPage;
    held.toPage = toPage;
    if (toPage) store.tab = other;
    turning(x,bar ? 0 : x < f.x+22 && store.tab ? -1 : x > f.x+f.w-22 && !store.tab ? 1 : 0,time);
    held.col = steady((held.at[0]-f.x)/g.w,held.col);
    held.row = steady((held.at[1]-f.y)/g.h,held.row);
    const to = store.tab, col = clamp(held.col,0,COLUMNS-part.w), row = clamp(held.row,0,ROWS-part.h);
    const key = bar ? toPage ? 'page' : 'off' : [to,col,row].join();
    if (key === held.key) return;
    if (held.removing) return show(pages,key);
    const room = toPage ? add(pages[to],part.id,part) : place(pages[to],{ ...part, x: col, y: row },to === held.from && part);
    show(room && put(pages,to,room),key);
  }

  // The held tile at a place on the page that shows. On a full page the last tile takes the place it came from.
  function sort(index) {
    const { tile, from } = held, start = from.findIndex(page => page.includes(tile)), hole = from[start].indexOf(tile);
    const out = Array.from({ length: max(from.length,tiles.length) },(_,i) => (from[i] || []).filter(id => id !== tile));
    const page = out[tilePage];
    if (start !== tilePage && page.length >= perPage(store.layout)) out[start].splice(min(hole,out[start].length),0,page.pop());
    page.splice(clamp(index,0,page.length),0,tile);
    tiles = out;
  }

  function tileToPage(to) {
    if (to === tiles.length && tiles.at(-1).every(id => id === held.tile)) to--;
    if (to < 0 || to > tiles.length || to === tilePage && tiles[to].includes(held.tile)) return;
    if (to === tiles.length) tiles = [...tiles,[]];
    tilePage = to;
    held.index = -1;
    sort(Infinity);
  }

  function moveTile(x, y, time) {
    const r = rectOf('tiles'), b = boxOf(r), spot = spots(r).at(x,y);
    const [u,v] = held.at = [x+held.hold[0],y+held.hold[1]];
    held.spot = spot;
    held.removing = spot < 0 && y > f.y+f.h+12;
    turning(x,spot >= 0 ? 10+spot : held.removing ? 0 : x < r.x+10 ? -1 : x > r.x+r.w-10 ? 1 : 0,time);
    if (spot >= 0 || held.removing || held.zone) return;
    const last = held.index >= 0 && b.spot(held.index);
    if (!last || abs(u-last.x-b.w/2) >= .65*b.w || abs(v-last.y-b.h/2) >= .65*b.h) held.index = b.indexAt(u,v);
    sort(held.index);
  }

  // Called on every frame while something is held at a side.
  function tick(time) {
    if (!held?.zone) return false;
    const { zone } = held, wait = held.part ? 350 : zone >= 10 ? 180 : 600;
    if (time-held.since < wait) return true;
    held.since = time;
    if (held.part) store.tab = clamp(store.tab+zone,0,1);
    else tileToPage(zone >= 10 ? zone-10 : tilePage+zone);
    if (held.part) movePart(held.x,held.y,time);
    return true;
  }

  function release(keep) {
    if (!touch) return;
    const { tile, part, edge, nearPages } = touch;
    touch = null;
    if (held?.tile) {
      if (keep && held.spot >= 0) tileToPage(held.spot);
      let next = held.removing ? tiles.map(page => page.filter(id => id !== held.tile)) : tiles;
      while (next.length > held.from.length && !next.at(-1).length) next = next.slice(0,-1);
      if (!keep || !next.flat().length) tiles = held.from;
      else save({ ...store.layout, tiles: next });
      tilePage = clamp(tilePage,0,tiles.length-1);
    } else if (held || edge) {
      if (keep && draft) save(draft);
      if (held && !keep) store.tab = held.from;
      if (keep && held?.removing) selected = null;
    } else if (keep) {
      if (tile) chosen = chosen === tile ? null : tile;
      else if (chosen && part?.id === 'tiles') chosen = null;
      else if (!nearPages) {
        selected = part && part.id !== selected ? part.id : null;
        chosen = null;
      }
    }
    held = draft = null;
  }

  function remove(id) {
    save(withPages(store.layout,store.layout.pages.map(page => without(page,id))));
    selected = null;
  }

  // One step with the arrow keys: the nearest place in that direction where the part can go.
  function nudge(id, dx, dy) {
    const page = store.layout.pages[store.tab], part = page.find(p => p.id === id);
    for (let i=1; i<COLUMNS; i++) {
      const to = { ...part, x: part.x+i*dx, y: part.y+i*dy };
      if (to.x < 0 || to.y < 0 || to.x+to.w > COLUMNS || to.y+to.h > ROWS) return;
      const room = place(without(page,id),to,part), p = room?.find(p => p.id === id);
      if (!p || (p.x-part.x)*dx+(p.y-part.y)*dy <= 0) continue;
      return save(withPages(store.layout,put(store.layout.pages,store.tab,room)));
    }
  }

  // ---- What it looks like ----

  function draw(d, { glide, motion }, face, item) {
    const { ctx, box, ring, accent } = d, { pages } = now();
    const shown = pages[store.tab], dropping = held?.part && shown.find(p => p.id === held.part.id);
    if (dropping) {
      const r = g.rect(dropping);
      box(r.x,r.y,r.w,r.h,accent+'29',20);
      ctx.setLineDash([7,6]);
      ctx.lineCap = 'butt';
      ring(r.x,r.y,r.w,r.h,accent+'b3',2,20);
      ctx.setLineDash([]);
    }
    const parts = Object.keys(PARTS).map(id => shown.find(p => p.id === id)).filter(p => p && p.id !== held?.part?.id);
    const rects = parts.map(p => [p.id,Object.fromEntries(Object.entries(g.rect(p)).map(([side,n]) => [side,glide(`part ${store.tab} ${p.id} ${side}`,n,20)]))]);
    for (const [id,r] of rects) {
      face(id,r,held?.part?.id !== id && id === 'tiles' ? () => drawTiles(d,glide,r,item) : null);
      if (id !== selected) ring(r.x,r.y,r.w,r.h,accent+'59',1.5,20);
    }
    const r = !held?.part && rects.find(([id]) => id === selected)?.[1];
    if (r) {
      ring(r.x,r.y,r.w,r.h,accent,3,20);
      for (const [edge,[x,y]] of Object.entries(handles(r))) {
        const [w,h] = edge.length > 1 ? [17,17] : 'lr'.includes(edge) ? [11,32] : [32,11];
        box(x-w/2,y-h/2,w,h,'#ffffff',9);
        ring(x-w/2,y-h/2,w,h,accent,3.5,9);
      }
      if (selected === 'tiles') pageBar(d,r);
    }
    if (held?.zone && held.part) box(held.zone < 0 ? f.x : f.x+f.w-7,f.y,7,f.h,accent+'99',4);
    if (held?.tile && held.at) {
      const b = boxOf(rectOf('tiles')), [x,y] = held.at;
      grown(ctx,x,y,glide('held',held.removing ? .7 : 1.12,30),() => d.quickTile(b,x-b.w/2,y-b.h/2,item(held.tile)));
    }
    bar(d);
    if (held?.part && held.at) {
      const { id } = held.part, size = g.rect(dropping || held.part), [x,y] = held.at;
      const w = glide(`part ${store.tab} ${id} w`,size.w,20), h = glide(`part ${store.tab} ${id} h`,size.h,20);
      // Letting go, the card travels on from here.
      motion.set(`part ${store.tab} ${id} x`,x);
      motion.set(`part ${store.tab} ${id} y`,y);
      ctx.globalAlpha = held.removing ? .8 : 1;
      grown(ctx,x+w/2,y+h/2,glide('held',held.removing ? .45 : 1.04,30),() => {
        const r = { x, y, w, h };
        face(id,r,id === 'tiles' ? () => drawTiles(d,glide,r,item) : null);
        ring(x,y,w,h,accent+(id === selected ? '00' : '59'),1.5,20);
      });
      ctx.globalAlpha = 1;
    }
    if (!held) motion.set('held',1);
  }

  function grown(ctx, x, y, scale, run) {
    ctx.save();
    ctx.translate(x*(1-scale),y*(1-scale));
    ctx.scale(scale,scale);
    run();
    ctx.restore();
  }

  function drawTiles(d, glide, r, item) {
    const open = selected === 'tiles', all = shownTiles(), b = board(r,now().grid,open), { ctx } = d;
    ctx.save();
    ctx.beginPath();
    ctx.roundRect(r.x,r.y,r.w,r.h,20);
    ctx.clip();
    all.forEach((page,n) => page.forEach((id,i) => {
      const to = b.spot(i);
      const x = r.x+glide(`tile ${id} x`,to.x-r.x+(n-tilePage)*r.w,22), y = r.y+glide(`tile ${id} y`,to.y-r.y,22);
      if (id === held?.tile || x > r.x+r.w || x+b.w < r.x) return;
      if (id === chosen) d.ring(x+3,y+5,b.w-6,b.h-10,d.accent,2.5,16);
      d.quickTile(b,x,y,item(id));
    }));
    ctx.restore();
    if (open && !all[tilePage]?.length) d.text(say('Empty page. Drag a tile here.'),r.x+r.w/2,r.y+r.h/2,13,{ color: d.soft });
    if (!open && all.length > 1) d.dots(all.length,tilePage,r.x+r.w/2,r.y+.96*r.h);
  }

  function pageBar(d, r) {
    const { all } = spots(r);
    all.forEach((s,i) => {
      const plus = i === tiles.length, lit = i === tilePage || held?.spot === i;
      d.box(s.x,s.y,s.w,s.h,lit ? d.accent : held?.tile ? d.accent+'38' : d.fourth,17);
      d.text(plus ? '+' : i+1,s.x+s.w/2,s.y+s.h/2,16,{ color: lit ? d.on : plus ? d.accent : d.ink, weight: 700 });
    });
  }

  const segment = { x: f.bar.x+12, y: f.bar.y+(f.bar.h-46)/2, w: f.bar.w-24-172, h: 46 };
  const undoAt = { x: segment.x+segment.w+8, y: segment.y, w: 70, h: 46 }, doneAt = { x: undoAt.x+78, y: segment.y, w: 86, h: 46 };
  const tabAt = i => ({ x: segment.x+4+i*(segment.w-8)/2, y: segment.y+4, w: (segment.w-8)/2, h: 38 });

  function bar(d) {
    const { x, y, w, h } = f.bar, { ctx, box, text } = d;
    if (held) {
      const red = '#c8412f', part = held.part, half = part ? (w-8)/2 : w;
      if (part) {
        d.plate({ x, y, w: half, h },d.accent+(held.toPage ? '' : '29'));
        text(say('Move to {page}',{ page: [say('Settings'),say('Mode')][held.from] }),x+half/2,y+h/2,16,{ color: held.toPage ? d.on : d.ink, weight: 700 });
      }
      d.plate({ x: x+w-half, y, w: half, h },red+(held.removing ? '' : '29'));
      return text(say('Remove'),x+w-half/2,y+h/2,16,{ color: held.removing ? '#ffffff' : d.dark ? '#ff9c8c' : red, weight: 700 });
    }
    d.plate(f.bar);
    box(segment.x,segment.y,segment.w,segment.h,d.fourth,14);
    [say('Mode'),say('Settings')].forEach((name,i) => {
      const t = tabAt(i);
      if (i === store.tab) box(t.x,t.y,t.w,t.h,d.card,12);
      text(name,t.x+t.w/2,t.y+t.h/2,15,{ weight: 600 });
    });
    ctx.globalAlpha = undo.length ? 1 : .35;
    text(say('Undo'),undoAt.x+35,undoAt.y+23,15,{ color: d.accent, weight: 600 });
    ctx.globalAlpha = 1;
    box(doneAt.x,doneAt.y,doneAt.w,doneAt.h,d.accent,12);
    text(say('Done'),doneAt.x+43,doneAt.y+23,15,{ color: d.on, weight: 600 });
  }

  // What can be tapped, or reached with a keyboard. The parts themselves take drags instead.
  function targets(done) {
    const out = [], r = rectOf(selected);
    const button = (label, at, run, more) => out.push({ label, ...at, run, round: 12, ...more });
    if (r && selected === 'tiles') spots(r).all.forEach((s,i) => button(i === tiles.length ? say('Add a tile page') : say('Tiles, page {n}',{ n: i+1 }),s,() => {
      if (i === tiles.length) tiles = [...tiles,[]];
      tilePage = i;
      chosen = null;
    },{ round: 17, checked: i === tilePage }));
    [say('Mode'),say('Settings')].forEach((name,i) => button(say('{name} page',{ name }),tabAt(i),() => { store.tab = i; selected = chosen = null; },{ checked: store.tab === i }));
    button(say('Undo'),undoAt,takeBack,{ off: !undo.length });
    button(say('Done'),doneAt,done);
    for (const p of store.layout.pages[store.tab]) out.push({ label: say('{part}, column {x}, row {y}, {w} by {h}',{ part: names[p.id], x: p.x+1, y: p.y+1, w: p.w, h: p.h }), ...g.rect(p), part: p.id,
      run: () => { selected = selected === p.id ? null : p.id; chosen = null; }, checked: selected === p.id,
      keys: { ArrowLeft: () => nudge(p.id,-1,0), ArrowRight: () => nudge(p.id,1,0), ArrowUp: () => nudge(p.id,0,-1), ArrowDown: () => nudge(p.id,0,1),
        Delete: () => remove(p.id), Backspace: () => remove(p.id) } });
    return out;
  }

  return { press, move, release, tick, draw, targets, get busy() { return !!held; }, get moving() { return held?.part?.id; } };
}
