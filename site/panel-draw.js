import { icons, palettes } from './panel-assets.js';

icons.mic = [24,24,[['M12 14a3 3 0 0 0 3-3V5a3 3 0 0 0-6 0v6a3 3 0 0 0 3 3z M5 11h2a5 5 0 0 0 10 0h2a7 7 0 0 1-6 6.93V22h-2v-4.07A7 7 0 0 1 5 11']]];
icons.micOff = [24,24,[['M19 11h-1.7c0 .74-.16 1.43-.43 2.05l1.23 1.23A6.7 6.7 0 0 0 19 11zm-4 .17V5a3 3 0 0 0-6 0v.17l6 6zM4.27 3 3 4.27l6.01 6.01V11a3 3 0 0 0 4.35 2.68l1.66 1.66A5.31 5.31 0 0 1 6.7 11H5a7 7 0 0 0 6 6.93V22h2v-4.07a7 7 0 0 0 3.24-1.37L19.73 20 21 18.73z']]];
icons.blank = [24,24,[['M2 4.27 3.27 3 21 20.73 19.73 22l-3.1-3.1C10.8 21.3 4 18.4 1 12a12 12 0 0 1 4.4-5.06L2 4.27zm5.58 4.8A5 5 0 0 0 14.93 16.42l-1.46-1.46a3 3 0 0 1-4.43-4.43zM8.2 5.66C14 3.6 20.5 6.25 23 12a12 12 0 0 1-3.18 4.31l-3.17-3.17A5 5 0 0 0 10.86 7.35z']]];
icons.memory = [24,24,[['M5 5h14v14H5z M9 9h6v6H9z M9 2v3m6-3v3M9 19v3m6-3v3M2 9h3m-3 6h3M19 9h3m-3 6h3',2]]];
icons.keep = [24,24,[['M1 12Q12 -2 23 12Q12 26 1 12Z M16 12a4 4 0 1 1-8 0 4 4 0 1 1 8 0Z']]];
for (const [, , paths] of Object.values(icons)) {
  for (const path of paths) path[0] = new Path2D(path[0]);
}

const channel = (hex,i) => parseInt(hex.slice(i,i+2),16);
function blend(from, to, part) {
  if (part <= 0) return from;
  if (part >= 1) return to;
  return 'rgb('+[1,3,5].map(i => Math.round(channel(from,i)+(channel(to,i)-channel(from,i))*part))+')';
}

export function paint(canvas, theme, { glide, pressed } = { glide: (_,goal) => goal }) {
  const ctx = canvas.getContext('2d');
  ctx.setTransform(canvas.width/600,0,0,canvas.height/523,0,0);
  const colors = palettes[theme];
  const { primaryBackground: bg, panelBackground: card, primary: ink, secondary: soft, fourth, accent } = colors;
  const on = ['Voimathor','Sakura'].includes(theme) ? '#ffffff' : bg;

  function box(x,y,w,h,fill,r=0) {
    ctx.beginPath();
    ctx.roundRect(x,y,w,h,r);
    ctx.fillStyle = fill;
    ctx.fill();
    if (fill === card && colors.cardBorder && r >= 20) {
      ctx.strokeStyle = colors.cardBorder;
      ctx.lineWidth = 1;
      ctx.stroke();
    }
  }

  function arc(x,y,r,color,thickness,part=1) {
    ctx.beginPath();
    ctx.arc(x,y,r,-Math.PI/2,Math.PI*(2*part-.5));
    ctx.lineWidth = thickness;
    ctx.strokeStyle = color;
    ctx.stroke();
  }

  function text(value,x,y,size,color=ink,weight=400,width=560,align='center') {
    ctx.font = weight+' '+size+'px Roboto, sans-serif';
    ctx.fillStyle = color;
    ctx.textAlign = align;
    ctx.textBaseline = 'middle';
    ctx.fillText(value,x,y,width);
  }

  function icon(id,x,y,size,color) {
    const [w,h,paths] = icons[id];
    const scale = size/Math.max(w,h);
    ctx.save();
    ctx.translate(x-w*scale/2,y-h*scale/2);
    ctx.scale(scale,scale);
    ctx.strokeStyle = ctx.fillStyle = color;
    for (const [path,stroke,cap,join,alpha] of paths) {
      ctx.globalAlpha = alpha ?? 1;
      if (!stroke) ctx.fill(path,'evenodd');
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
  function press(name) {
    return glide('press '+name,pressed === name ? 1 : 0,pressed === name ? 60 : 20);
  }

  function tile(x,y,id,label,active,name) {
    const lit = glide('lit '+name,active ? 1 : 0), down = press(name);
    const r = 28-1.7*down;
    box(x-r,y-r,2*r,2*r,blend(fourth,accent,lit),r);
    icon(id,x,y,29-1.7*down,blend(soft,on,lit));
    if (down > .01) {
      ctx.globalAlpha = .17*down;
      box(x-r,y-r,2*r,2*r,active ? on : ink,r);
      ctx.globalAlpha = 1;
    }
    const lines = label.split('\n');
    lines.forEach((line,i) => text(line,x,y+44.5+(i-(lines.length-1)/2)*14,12.25,blend(soft,ink,lit),400,74));
  }

  function status(wifi,bluetooth) {
    text('16:14',48,22,17,ink,500);
    if (wifi) {
      text('1.9 KB/s',435,22,17,ink,500);
      icon('status_wifi_3',488,20,20,ink);
    }
    if (bluetooth) icon('bluetooth',wifi ? 385 : 488,20,19,ink);
    box(514,13,27,15,ink,2);
    box(515.5,14.5,24,12,bg,1);
    box(517,16,20,9,ink);
    box(511,17,2,7,ink);
    text('96%',561,22,17,ink,500);
    text('3 h 15 min left',545,41,11.5,soft);
  }

  function counter({ fps, samples, drift, pace },hz) {
    box(19,51,221,226,card,22);
    const w = hz === 120 ? 145 : 134;
    box(129.5-w/2,71,w,28,accent,14);
    text(hz+' HZ MODE',129.5,86,17.5,on,600);
    const offset = fps >= 100 ? 19 : 0;
    text(fps,108,170,68,ink,700);
    text('FPS',174+offset,182,17.5);
    // A slow frame lifts the scale. Ease it so the whole line doesn't jump.
    const max = glide('scale',Math.max(...samples,1000/hz)*1.3,9,true);
    const y = ms => 250-31*ms/max;
    const line = new Path2D();
    const step = 185/(samples.length-2);
    const end = samples.at(-2)+(samples.at(-1)-samples.at(-2))*drift;
    line.moveTo(37,y(samples[0]+(samples[1]-samples[0])*drift));
    for (let i=1; i<samples.length-1; i++) line.lineTo(37+step*(i-drift),y(samples[i]));
    line.lineTo(222,y(end));
    ctx.lineWidth = 1.5;
    ctx.strokeStyle = ink;
    ctx.stroke(line);
    line.lineTo(222,250);
    line.lineTo(37,250);
    ctx.fillStyle = accent+'38';
    ctx.fill(line);
    ctx.setLineDash([4,3]);
    ctx.strokeStyle = ink+'88';
    ctx.lineWidth = .75;
    ctx.beginPath();
    ctx.moveTo(37,y(1000/hz));
    ctx.lineTo(222,y(1000/hz));
    ctx.stroke();
    ctx.setLineDash([]);
    box(220,y(end)-2,4,4,ink,2);
    text(Math.round(pace)+' ms',129,260,14.5,soft);
  }

  function readings(fahrenheit,{speed,temp,cpu,gpu,power,ram}) {
    box(19,288,105,96,card,22);
    box(135,288,105,96,card,22);
    box(250,288,331,96,card,22);
    icon('temp',50,317,17,'#e39c30');
    icon('fan_normal',165,317,18,soft);
    text('TEMP',89,315,11.5,soft);
    text('FAN',208,315,11.5,soft);
    text(fahrenheit ? Math.round(temp*1.8+32)+'°F' : temp+'°C',66,353,24,ink,500);
    text(speed+'%',178,353,24,ink,500);
    const gauges = [
      ['CPU',cpu,'MHz','#4a8ff0',cpu/3200], ['GPU',gpu,'MHz','#2ba6cb',gpu/719],
      ['PWR',power.toFixed(2),'W','#d97b1a',power/25], ['RAM',ram.toFixed(2),'GB','#2e9e63',ram/16],
    ];
    gauges.forEach(([title,value,unit,color,part],i) => {
      const x = 302+i*75.7;
      arc(x,336,32.5,ink+'16',4);
      arc(x,336,32.5,color+'96',4,glide('gauge '+title,part,9,true));
      box(x-2,301.5,4,4,ink,2);
      text(title,x,317,8.5,soft);
      text(value,x,338,17.5,ink,500);
      text(unit,x,357,8.5,soft);
    });
  }

  return { ctx, box, arc, icon, text, tile, press, mix: blend, status, counter, readings, bg, card, ink, soft, fourth,
    accent, on, dialog: colors.dialogBackground || card };
}
