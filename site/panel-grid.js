// How the parts of the bottom panel share a page of ten by ten cells, by the app's own rules.
export const COLUMNS = 10, ROWS = 10;
// The smallest size of each part and the one it starts with.
export const PARTS = {
  fps: [2,2,4,7], tiles: [2,3,6,7], temp: [2,2,2,3], fan: [2,2,2,3], gauges: [3,2,6,3], line: [6,1,10,1],
  screens: [5,3,10,4], brightness: [2,2,5,6], volume: [2,2,5,6],
};
const HOME_PULL = 1.7, SHRINK_COST = .6;

export const read = text => text ? text.split(';').map(entry => {
  const [id,...n] = entry.split(',');
  const [x,y,w,h] = n.map(Number);
  return { id, x, y, w, h };
}) : [];
// The Mode page, then the Settings page.
export const START = [read('screens,0,0,10,4;brightness,0,4,5,6;volume,5,4,5,6'),
  read('fps,0,0,4,7;tiles,4,0,6,7;temp,0,7,2,3;fan,2,7,2,3;gauges,4,7,6,3')];

const { min, max, hypot } = Math;
const clamp = (n,low,high) => max(low,min(high,n));
const minW = p => PARTS[p.id][0], minH = p => PARTS[p.id][1];
const area = p => p.w*p.h;
const fits = p => p.w >= minW(p) && p.h >= minH(p);
const overlap = (a,b) => a.x < b.x+b.w && b.x < a.x+a.w && a.y < b.y+b.h && b.y < a.y+a.h;
const largest = parts => parts.reduce((best,p) => !best || area(p) > area(best) ? p : best,null);
const split = (parts,test) => [parts.filter(test),parts.filter(p => !test(p))];

// Places the loose parts around the fixed ones, each as near to where it was as it gets.
function settleOnce(fixed, loose, shrink) {
  const out = [...fixed];
  for (const p of [...loose].sort((a,b) => area(b)-area(a))) {
    let best, least = Infinity;
    for (let w=p.w; w>=(shrink ? min(minW(p),p.w) : p.w); w--) for (let h=p.h; h>=(shrink ? min(minH(p),p.h) : p.h); h--) {
      for (let y=0; y<=ROWS-h; y++) for (let x=0; x<=COLUMNS-w; x++) {
        const cost = hypot(x+w/2-p.x-p.w/2,y+h/2-p.y-p.h/2)+(area(p)-w*h)*SHRINK_COST;
        if (cost >= least) continue;
        const c = { id: p.id, x, y, w, h };
        if (out.some(o => overlap(o,c))) continue;
        [best,least] = [c,cost];
      }
    }
    if (!best) return null;
    out.push(best);
  }
  return out;
}

function settle(fixed, loose, shrink) {
  let parts = loose;
  while (true) {
    const found = settleOnce(fixed,parts,shrink);
    if (found || !shrink) return found;
    const p = largest(parts.filter(p => p.w > minW(p) || p.h > minH(p)));
    if (!p) return null;
    const lower = p.h > minH(p) && (p.w <= minW(p) || p.h >= p.w);
    parts = parts.map(o => o === p ? lower ? { ...p, h: p.h-1 } : { ...p, w: p.w-1 } : o);
  }
}

// Puts a part down on the page and makes room for it. `from` is where it came from.
export function place(page, moved, from) {
  const others = page.filter(p => p.id !== moved.id);
  const slide = m => {
    const [hits,rest] = split(others,p => overlap(p,m));
    if (!hits.length) return [m,...others];
    return settle([m,...rest],hits,false) || settle([m],others,false);
  };
  const there = slide(moved);
  if (there) return there;

  const near = [];
  for (let y=0; y<=ROWS-moved.h; y++) for (let x=0; x<=COLUMNS-moved.w; x++) {
    const d = hypot((x-moved.x)/moved.w,(y-moved.y)/moved.h);
    if (d > 0 && d <= 1) near.push([from && x === from.x && y === from.y ? d*HOME_PULL : d,{ ...moved, x, y }]);
  }
  for (const [,spot] of near.sort((a,b) => a[0]-b[0])) {
    const room = slide(spot);
    if (room) return room;
  }

  const [hits,rest] = split(others,p => overlap(p,moved));
  const under = largest(hits);
  if (from && under && area(under) < area(moved)*2.6 && area(moved) < area(under)*2.6) {
    const swapped = { ...under, id: moved.id }, back = { ...from, id: under.id };
    if (fits(swapped) && fits(back)) return [swapped,back,...others.filter(p => p !== under)];
  }
  const small = { ...moved, w: max(minW(moved),min(moved.w,3)), h: max(minH(moved),min(moved.h,3)) };
  return settle([moved,...rest],hits,true) || settle([moved],others,false) || settle([moved],others,true) ||
    settle([small,...others.filter(p => !overlap(p,small))],others.filter(p => overlap(p,small)),true) || settle([small],others,true);
}

// A part with an edge pulled by some cells. An edge is any of the letters l, t, r and b.
export function pulled(p, edge, dx, dy) {
  let { x, y, w, h } = p;
  const right = x+w, bottom = y+h;
  if (edge.includes('r')) w = clamp(w+dx,minW(p),COLUMNS-x);
  if (edge.includes('b')) h = clamp(h+dy,minH(p),ROWS-y);
  if (edge.includes('l')) { x = clamp(x+dx,0,right-minW(p)); w = right-x; }
  if (edge.includes('t')) { y = clamp(y+dy,0,bottom-minH(p)); h = bottom-y; }
  return { id: p.id, x, y, w, h };
}

// Resizes a part. The ones along that edge give way, and grow along when it moves back.
export function stretch(page, was, now, edge) {
  const others = page.filter(p => p.id !== was.id);
  const [l,t,r,b] = [...'ltrb'].map(side => edge.includes(side));
  const right = p => p.x+p.w, bottom = p => p.y+p.h;
  const out = [now];
  let clear = true;
  for (const o of others) {
    if (overlap(o,now)) {
      const cuts = [];
      if (r && right(o) > right(now)) cuts.push({ ...o, x: right(now), w: right(o)-right(now) });
      if (l && o.x < now.x) cuts.push({ ...o, w: now.x-o.x });
      if (b && bottom(o) > bottom(now)) cuts.push({ ...o, y: bottom(now), h: bottom(o)-bottom(now) });
      if (t && o.y < now.y) cuts.push({ ...o, h: now.y-o.y });
      const cut = largest(cuts.filter(c => fits(c) && !overlap(c,now)));
      if (!cut) { clear = false; break; }
      out.push(cut);
      continue;
    }
    const beside = o.y >= was.y && bottom(o) <= bottom(was), stacked = o.x >= was.x && right(o) <= right(was);
    if (r && beside && o.x === right(was) && right(now) < right(was)) out.push({ ...o, x: right(now), w: right(o)-right(now) });
    else if (l && beside && right(o) === was.x && now.x > was.x) out.push({ ...o, w: now.x-o.x });
    else if (b && stacked && o.y === bottom(was) && bottom(now) < bottom(was)) out.push({ ...o, y: bottom(now), h: bottom(o)-bottom(now) });
    else if (t && stacked && bottom(o) === was.y && now.y > was.y) out.push({ ...o, h: now.y-o.y });
    else out.push(o);
  }
  if (clear && out.every((p,i) => out.slice(i+1).every(o => !overlap(p,o)))) return out;
  const [hits,rest] = split(others,p => overlap(p,now));
  return settle([now,...rest],hits,true);
}

function firstFree(page, id, w, h) {
  for (let y=0; y<=ROWS-h; y++) for (let x=0; x<=COLUMNS-w; x++) {
    const p = { id, x, y, w, h };
    if (!page.some(o => overlap(o,p))) return [...page,p];
  }
}

// The page with a part added: at its own size where that fits, else smaller, else with the others making room.
export function add(page, id, size) {
  const [smallW,smallH,w,h] = PARTS[id];
  const same = size && firstFree(page,id,size.w,size.h);
  if (same) return same;
  for (let i=w; i>=smallW; i--) for (let j=h; j>=smallH; j--) {
    const found = firstFree(page,id,i,j);
    if (found) return found;
  }
  return place(page,{ id, x: 0, y: ROWS-smallH, w: max(smallW,min(w,4)), h: smallH });
}

// Tiles keep about the same size when their box changes, so another number of them fits.
export function tileGrid([columns,rows], was, now) {
  if (!was || !now || was.w === now.w && was.h === now.h) return [columns,rows];
  return [clamp(Math.round(columns*now.w/was.w),1,Math.floor(now.w/2)+1),clamp(Math.round(rows*now.h/was.h),1,clamp(Math.floor(now.h/3),1,4))];
}
