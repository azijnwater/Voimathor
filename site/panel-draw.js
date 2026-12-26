import { icons, palettes } from './panel-assets.js';
import { say } from './words.js';

// The bottom screen is 1240 by 1080 pixels. The app lays its panel out in units of 1/160 inch, and so does this.
const PX = 2.30625;
export const W = 1240/PX, H = 1080/PX, GAP = 10;
const DP = 1.5/PX;
// Roboto's line box, to centre text the way Android does.
const ASCENT = .9277, DESCENT = .2441, LINE = ASCENT+DESCENT;
export { LINE };

for (const [, , paths] of Object.values(icons)) for (const path of paths) path[0] = new Path2D(path[0]);

const channels = hex => [1,3,5].map(i => parseInt(hex.slice(i,i+2),16));
export function mix(from, to, part) {
  if (part <= 0) return from;
  if (part >= 1) return to;
  const a = channels(from), b = channels(to);
  return '#'+a.map((n,i) => Math.round(n+(b[i]-n)*part).toString(16).padStart(2,'0')).join('');
}
const luminance = hex => channels(hex).map(n => n/255).map(n => n <= .04045 ? n/12.92 : ((n+.055)/1.055)**2.4)
  .reduce((sum,n,i) => sum+n*[.2126,.7152,.0722][i],0);
export const contrast = (a,b) => {
  const [low,high] = [luminance(a),luminance(b)].sort((x,y) => x-y);
  return (high+.05)/(low+.05);
};

// A theme's colours, with the ones the app works out from them.
export function look(theme) {
  const c = palettes[theme], { primaryBackground: bg, panelBackground: card, fourth, primary: ink, secondary: soft, accent } = c;
  const dark = luminance(bg) < .2, deep = dark ? bg : ink;
  return { bg, card, fourth, ink, soft, accent, dark, border: c.cardBorder, selected: c.panelBackgroundSelected,
    on: contrast(deep,accent) > contrast('#ffffff',accent) ? deep : '#ffffff',
    sheet: dark ? c.dialogBackground || fourth : card, dimmed: dark ? '#ffffff2e' : '#0000001a',
    rings: [c.cpuBase,c.gpuBase,c.pwrBase,c.ramBase].map(color => color || accent) };
}

const clamp = (n,low,high) => Math.max(low,Math.min(high,n));

// Where everything goes. Outside the editor the app keeps a little room to shift its picture, which spares the screen.
export function frame(editing) {
  const dx = editing ? 0 : 3*DP, dy = editing ? 0 : 2*DP;
  const x = 15+dx, w = W-2*x, y = 60*DP+5+dy;
  return { x, y, w, h: H-y-5-117.5-dy, status: dy+26*DP, bar: { x, y: H-dy-112.5, w, h: 97.5 } };
}
export function cells(page) {
  const w = (page.w+GAP)/10, h = (page.h+GAP)/10;
  return { w, h, rect: p => ({ x: page.x+p.x*w, y: page.y+p.y*h, w: p.w*w-GAP, h: p.h*h-GAP }) };
}

// How the tile box divides its card. Open in the editor, it has its page numbers at the foot.
export function board({ x, y, w, h }, [columns,rows], open) {
  const height = open ? h-42 : h*.92, cell = { w: (w-20)/columns, h: height/rows };
  const spot = i => ({ x: x+10+i%columns*cell.w, y: y+Math.floor(i/columns)*cell.h });
  const indexAt = (u,v) => clamp(Math.trunc((v-y)/cell.h),0,rows-1)*columns+clamp(Math.trunc((u-x-10)/cell.w),0,columns-1);
  return { ...cell, height, spot, indexAt };
}

export function paint(canvas, theme, { glide, pressed } = { glide: (_,goal) => goal }) {
  const ctx = canvas.getContext('2d');
  ctx.setTransform(canvas.width/W,0,0,canvas.height/H,0,0);
  // Without this a browser rounds the width of small letters.
  ctx.textRendering = 'geometricPrecision';
  const c = look(theme);
  const { card, fourth, ink, soft, accent, on } = c;

  function box(x, y, w, h, fill, r = 0) {
    ctx.beginPath();
    ctx.roundRect(x,y,w,h,Math.min(r,w/2,h/2));
    ctx.fillStyle = fill;
    ctx.fill();
  }

  function ring(x, y, w, h, color, thickness, r) {
    ctx.beginPath();
    ctx.roundRect(x,y,w,h,Math.min(r,w/2,h/2));
    ctx.lineWidth = thickness;
    ctx.strokeStyle = color;
    ctx.stroke();
  }

  function plate({ x, y, w, h }, fill = card) {
    box(x,y,w,h,fill,20);
    if (c.border) ring(x+DP/2,y+DP/2,w-DP,h-DP,c.border,DP,20-DP/2);
  }

  function dot(x, y, r, fill) {
    ctx.beginPath();
    ctx.arc(x,y,r,0,2*Math.PI);
    ctx.fillStyle = fill;
    ctx.fill();
  }

  function arc(x, y, r, color, thickness, part = 1) {
    ctx.beginPath();
    ctx.arc(x,y,r,-Math.PI/2,Math.PI*(2*part-.5));
    ctx.lineWidth = thickness;
    ctx.lineCap = 'round';
    ctx.strokeStyle = color;
    ctx.stroke();
  }

  // Text whose line box is centred on y.
  const font = (size,weight) => { ctx.font = `${weight} ${size}px Roboto, sans-serif`; };
  function text(value, x, y, size, { color = ink, weight = 400, align = 'center', width } = {}) {
    font(size,weight);
    ctx.fillStyle = color;
    ctx.textAlign = align;
    ctx.fillText(value,x,y+(ASCENT-DESCENT)/2*size,width);
  }
  function measure(value, size, weight = 400) {
    font(size,weight);
    return ctx.measureText(value).width;
  }

  // Up to two lines, the second cut short when it doesn't fit. Chinese can break after any character.
  function lines(value, size, width) {
    const out = [''];
    for (const word of value.match(/\s*(?:\p{Script=Han}|[^\s\p{Script=Han}]+)/gu)) {
      const longer = (out.at(-1)+word).trim();
      if (!out.at(-1) || measure(longer,size) <= width) out[out.length-1] = longer;
      else if (out.length < 2) out.push(word.trim());
      else { out[1] += word; break; }
    }
    return out.map(line => {
      if (measure(line,size) <= width) return line;
      while (line && measure(line+'…',size) > width) line = line.slice(0,-1);
      return line.trimEnd()+'…';
    });
  }

  function icon(id, x, y, size, color) {
    const [w,h,paths] = icons[id], scale = size/Math.max(w,h);
    ctx.save();
    ctx.translate(x-w*scale/2,y-h*scale/2);
    ctx.scale(scale,scale);
    ctx.strokeStyle = ctx.fillStyle = color;
    for (const [path,stroke,cap,join,alpha] of paths) {
      ctx.globalAlpha = alpha ?? 1;
      if (!stroke) ctx.fill(path);
      else {
        ctx.lineWidth = stroke;
        ctx.lineCap = cap || 'butt';
        ctx.lineJoin = join || 'miter';
        ctx.stroke(path);
      }
    }
    ctx.restore();
  }

  // How far a control is pressed in, from 0 to 1.
  const press = name => name ? glide('press '+name,pressed === name ? 1 : 0,pressed === name ? 60 : 20) : 0;

  // A round button with its name, centred on x and y.
  function tile(x, y, { id, label, on: active, name }, scale = 1, width = 72.5) {
    const lit = name ? glide('lit '+name,active ? 1 : 0) : +!!active, down = press(name);
    const r = 25.25*scale*(1-.06*down), mid = y-10.5*scale;
    dot(x,mid,r,mix(fourth,accent,lit));
    icon(id,x,mid,26*scale*(1-.06*down),mix(soft,on,lit));
    if (down > .01) {
      ctx.globalAlpha = .17*down;
      dot(x,mid,r,active ? on : ink);
      ctx.globalAlpha = 1;
    }
    const size = 11*Math.min(scale,1.1), rows = lines(label,size,width);
    rows.forEach((line,i) => text(line,x,y+29.25*scale+(i-(rows.length-1)/2)*size*12.5/11,size,{ color: mix(soft,ink,lit) }));
  }

  function quickTile(cell, x, y, item) {
    tile(x+cell.w/2,y+cell.h/2,item,clamp(Math.min(cell.h*.92/87.5,cell.w*.8/50.5),.6,1.25),cell.w*.94);
  }

  function status({ status: y, x: left }, { wifi, bluetooth, editing }) {
    const percent = measure('96%',15,700), battery = percent+29, below = measure(say('3 h 15 min left'),10);
    // The time left is the wider of the two, so the battery sits a little further in.
    const middle = W-left-Math.max(battery,below)/2, right = middle+battery/2, x = right-battery, top = y-7;
    text('16:14',left+6,y,15,{ weight: 700, align: 'left' });
    text('96%',right,y,15,{ weight: 700, align: 'right' });
    box(x,y-3.15,1.75,6.3,ink,.87);
    ring(x+2.59,top+.98,21.71,12.04,ink,1.4,.87);
    box(x+4.55+17.79*.04,top+2.94,17.79*.96,8.12,soft,.43);
    text(say('3 h 15 min left'),middle,y+18.4,10,{ color: soft });
    if (wifi) icon('status_wifi_3',x-18.5,y,17,ink);
    if (bluetooth) icon('bluetooth',x-(wifi ? 45 : 18),y,16,ink);
    if (!editing) return;
    const w = measure(say('Editing'),11,600)+31, start = (W-w)/2;
    box(start,y-9.5,w,19,accent+'24',10);
    ring(start+DP/2,y-9.5+DP/2,w-DP,19-DP,accent+'66',DP,10);
    dot(start+13,y,3,accent);
    text(say('Editing'),start+21,y,11,{ color: accent, weight: 600, align: 'left' });
  }

  // The last half minute, a reading twice a second, from nothing to well above the slowest.
  function pace(x, y, w, h, times, target) {
    const top = Math.max(...times,target)*1.3, at = ms => y+h*(1-ms/top), color = mix(accent,ink,.35);
    const line = new Path2D();
    times.forEach((ms,i) => line.lineTo(x+i*w/(times.length-1),at(ms)));
    ctx.lineWidth = 2*DP;
    ctx.lineCap = 'butt';
    ctx.lineJoin = 'miter';
    ctx.strokeStyle = color;
    ctx.stroke(line);
    line.lineTo(x+w,y+h);
    line.lineTo(x,y+h);
    ctx.fillStyle = accent+'38';
    ctx.fill(line);
    ctx.beginPath();
    ctx.setLineDash([5*DP,4*DP]);
    ctx.moveTo(x,at(target));
    ctx.lineTo(x+w,at(target));
    ctx.lineWidth = DP;
    ctx.strokeStyle = ink+'8c';
    ctx.stroke();
    ctx.setLineDash([]);
    dot(x+w,at(times.at(-1)),2.5*DP,color);
  }

  function fps({ x, y, w, h }, { fps: rate, hz, times }) {
    const roomy = h >= 130 && w >= 120;
    if (roomy) {
      const label = say('{hz} HZ MODE',{ hz }), wide = measure(label,16,600)+30, mid = y+.15*h, tall = 16*LINE+6;
      box(x+(w-wide)/2,mid-tall/2,wide,tall,accent,25);
      text(label,x+w/2,mid,16,{ color: on, weight: 600 });
      const chart = .46*.3*h, start = y+.7*h+(.3*h-chart-13*LINE)/2;
      pace(x+16,start,w-32,chart,times,1000/hz);
      text(say('{n} ms',{ n: Math.round(times.at(-1)) }),x+w/2,start+chart+13*LINE/2,13,{ color: soft });
    }
    const top = roomy ? .3*h : 0, tall = roomy ? .4*h : h;
    const full = measure(rate,.75*tall,700)+10+measure('FPS',.2*tall);
    const scale = clamp((w-10)/full,.5,1), size = .75*tall*scale, unit = .2*tall*scale;
    const start = x+(w-full*scale)/2, mid = y+top+tall/2;
    text(rate,start,mid,size,{ weight: 700, align: 'left' });
    // The unit stands on the same line as the number.
    text('FPS',start+full*scale,mid+(ASCENT-DESCENT)/2*(size-unit),unit,{ align: 'right' });
  }

  function stat({ x, y, w, h }, { icon: id, title, value }) {
    if (h < 70) {
      const start = x+(w-24-measure(value,20,500))/2;
      icon(id,start+9,y+h/2,18,soft);
      return text(value,start+24,y+h/2,20,{ weight: 500, align: 'left' });
    }
    const size = Math.min(w,h), mark = size*(id === 'temp' ? .2 : .19), [vw,vh] = icons[id], fit = mark/Math.max(vw,vh);
    icon(id,x+.2*w+mark/2,y+.2*h+mark/2,Math.max(vw,vh)*fit,soft);
    text(title,x+.8*w,y+.2*h+.06*LINE*size,.12*size,{ color: soft, align: 'right' });
    text(value,x+.2*w,y+.8*h-.125*LINE*size,.25*size,{ weight: 500, align: 'left' });
  }

  function gauges({ x, y, w, h }, { cpu, gpu, power, ram }) {
    const all = [['CPU',String(cpu),'MHz',cpu/3200],['GPU',String(gpu),'MHz',gpu/719],
      [say('PWR'),power.toFixed(2),'W',power/25],['RAM',ram.toFixed(2),'GB',ram/16]];
    const columns = w/h > 1.9 ? 4 : 2, pad = h < 70 ? 6 : 12;
    const cw = (w-2*pad)/columns, ch = (h-2*pad)/(4/columns), d = Math.min(cw,ch), line = .055*d;
    all.forEach(([title,value,unit,part],i) => {
      const u = x+pad+(i%columns+.5)*cw, v = y+pad+(Math.floor(i/columns)+.5)*ch, r = (d-line)/2;
      arc(u,v,r,fourth,line);
      arc(u,v,r,c.rings[i]+'96',line,glide('gauge '+title,part,9,true));
      dot(u,v-r,line*.425,ink);
      text(title,u,v-.28*d,.13*d,{ color: soft });
      text(value,u,v,.25*d,{ weight: 500 });
      text(unit,u,v+.271*d,.13*d,{ color: soft });
    });
  }

  function line({ x, y, w, h }, { temp, speed, cpu, gpu, power, ram }) {
    const items = [[say('TEMP'),temp],[say('FAN'),speed],['CPU',cpu+' MHz'],['GPU',gpu+' MHz'],[say('PWR'),power.toFixed(2)+' W'],['RAM',ram.toFixed(2)+' GB']]
      .map(([name,value]) => [name,value,measure(name,10),measure(value,13,500)]);
    const gap = (w-16-items.reduce((sum,[,,a,b]) => sum+a+4+b,0))/(items.length+1);
    let u = x+8+gap;
    for (const [name,value,a,b] of items) {
      text(name,u,y+h/2,10,{ color: soft, align: 'left' });
      text(value,u+a+4,y+h/2,13,{ weight: 500, align: 'left' });
      u += a+b+4+gap;
    }
  }

  // A slider's track. The words beside it belong to the row it is in.
  function track({ x, y, w, h }, { name, id, value, dimmed, upright, min = 0, quick }) {
    ctx.save();
    ctx.beginPath();
    ctx.roundRect(x,y,w,h,Math.min(15,w/2,h/2));
    ctx.clip();
    box(x,y,w,h,fourth);
    // Under a finger the fill stays with it. A tap or an arrow key lets it slide over.
    const level = glide('slider '+name,value/100,quick ? 90 : 24), fill = dimmed ? c.dimmed : accent;
    if (upright) box(x,y+h*(1-level),w,h*level,fill);
    else box(x,y,w*level,h,fill);
    if (min > 1) box(x,y,w*min/100,h,ink+'14');
    if (id) {
      const size = upright ? Math.min(w*.36,26) : h*.55;
      icon(id,upright ? x+w/2 : x+7.5+size/2,upright ? y+h-10-size/2 : y+h/2,size,value >= 12 && !dimmed ? on : ink);
    }
    ctx.restore();
  }

  function dots(count, at, x, y) {
    for (let i=0; i<count; i++) dot(x+(i-(count-1)/2)*14,y,3,mix(accent,soft,Math.abs(i-at)));
  }

  function check(x, y, checked) {
    if (!checked) return arc(x,y,7.38,ink,1.44);
    dot(x,y,9,accent);
    ctx.beginPath();
    ctx.moveTo(x-4.14,y+.18);
    ctx.lineTo(x-1.26,y+3.06);
    ctx.lineTo(x+4.32,y-2.7);
    ctx.lineWidth = 1.98;
    ctx.lineCap = ctx.lineJoin = 'round';
    ctx.strokeStyle = on;
    ctx.stroke();
  }

  function toggle(x, y, lit) {
    box(x-38,y-10,38,20,mix(fourth,accent,lit),10);
    if (lit < 1) ring(x-38+DP/2,y-10+DP/2,38-DP,20-DP,mix(soft,accent,lit),DP,10);
    dot(x-28+18*lit,y,8,mix(soft,on,lit));
  }

  return { ctx, ...c, box, ring, plate, dot, arc, icon, text, measure, press, tile, quickTile, status, fps, stat, gauges, line, track, dots, check, toggle, DP };
}
