export function legends() {
  const atlas = document.createElement("canvas");
  atlas.width = 512;
  atlas.height = 256;
  const ctx = atlas.getContext("2d");
  ctx.textAlign = "center";
  ctx.textBaseline = "middle";
  ctx.font = "bold 72px sans-serif";
  for (const [i, mark] of ["X", "A", "B", "Y"].entries()) {
    ctx.fillText(mark, i*128+64, 67);
  }
  ctx.font = "49px sans-serif";
  ctx.fillText("TF CARD", 128, 195);
  ctx.fillText("AYN", 384, 195);
  return atlas;
}

export const vertex = `#version 300 es
layout(location=0) in vec3 position;
layout(location=1) in vec3 normal;
layout(location=2) in float surface;
layout(location=3) in float occlusion;
uniform mat3 camera;
uniform vec4 pressed;
uniform vec4 frame;
uniform float distanceToEye;
out vec3 point, viewPoint, viewNormal;
out float shade;
flat out int material;

void main() {
  point = position / 256.;
  vec3 posed = point;
  if (pressed.z != 0. && surface >= 4. && surface <= 7.) {
    float radius = surface == 4. ? 9. : surface == 7. ? 12. : 4.4;
    if (distance(point.xy, pressed.xy) < radius) {
      if (surface == 4.) posed.xy += pressed.zw;
      else posed.z -= .86;
    }
  }
  viewPoint = camera * (posed - vec3(0.,17.,20.));
  viewNormal = camera * normal / 127.;
  shade = occlusion / 255.;
  material = int(surface);
  float w = 1. - viewPoint.z / distanceToEye;
  gl_Position = vec4((viewPoint.xy - frame.xy*w) * frame.zw, -viewPoint.z/185., w);
}`;

export const fragment = `#version 300 es
precision highp float;
in vec3 point, viewPoint, viewNormal;
in float shade;
flat in int material;
uniform sampler2D poster, panel, marks;
uniform vec2 brightness;
uniform float warmth;
uniform float distanceToEye;
out vec4 color;

const int CASE = 0, DECK = 1, PANEL = 2, SOCKET = 3, STICK = 4, KEY = 5, SMALL = 6;
const int DPAD = 7, CARD = 8, WELL = 9, LID = 10, GLASS = 11, TOP = 12;
const int PORT = 13, SPEAKER = 14;

float falloff(float inner, float outer, float d) {
  return 1. - smoothstep(inner, outer, d);
}

void main() {
  int m = material;
  vec3 n = normalize(viewNormal);
  vec3 eye = normalize(vec3(0.,0.,distanceToEye) - viewPoint);
  vec3 reflection = reflect(-eye,n);
  float rim = pow(1. - clamp(dot(eye,n),0.,1.), 3.);
  vec2 p = point.xy;
  bool right = p.x > 0.;
  vec2 stick = p - (right ? vec2(55.85,61.34) : vec2(-57.1,32.73));
  vec2 pad = p - (right ? vec2(57.05,32.9) : vec2(-55.85,61.37));
  float d = length(stick);

  // The cover glass reflects the softbox across the bezel and active display.
  float sweep = viewPoint.x - .38*viewPoint.y + 38.*reflection.x;
  float softbox = falloff(4.,66.,abs(sweep+34.));
  float window = smoothstep(-1.,1.,sweep+51.)*falloff(0.,53.,sweep+51.);
  if (m == GLASS || m == TOP || m == PANEL) {
    vec3 screen = vec3(.024,.022,.035);
    if (m == TOP) {
      float acrossLid = -.5*(p.y-4.) + .8660254*(point.z-3.5);
      screen = texture(poster, vec2(.5+p.x/132.8,(83.8-acrossLid)/74.7),-.35).rgb;
      screen = mix(screen,vec3(1.,.57,.125),.17*warmth);
    }
    if (m == PANEL) screen = texture(panel,(p-vec2(-37.15,14.37))/vec2(74.3,64.7),-.5).rgb;
    screen *= m == TOP ? brightness.x : brightness.y;
    if (m == TOP) screen += vec3(.024,.022,.035)*max(0.,1.-7.*brightness.x);
    float sheen = (m == PANEL ? .028 : .082)*(softbox+.36*window) + .11*rim;
    color = vec4(mix(screen*(1.-.45*rim),vec3(1.,.96,.9),sheen), 1.);
    return;
  }

  vec3 key = normalize(vec3(-.60,.91,.72) - viewPoint*.0029);
  vec3 edge = normalize(vec3(.74,.52,-.72));
  float diffuse = max(dot(n,key),0.);
  float back = max(dot(n,edge),0.);
  float gloss = pow(max(dot(n,normalize(eye+key)),0.),38.);
  float glint = pow(max(dot(n,normalize(eye+edge)),0.),28.);
  vec3 light = mix(vec3(.753,.745,.749),vec3(.804,.794,.792),.5+.5*n.y);
  light += diffuse*vec3(.225,.227,.232) + back*vec3(.13,.14,.155);
  float spec = .116*gloss + .113*glint + .025*softbox + .07*rim;
  vec3 base = vec3(1.);
  float ao = 1. - .44*shade;

  if (m == DECK || m == WELL) {
    float band = p.y + .15*p.x - .0032*p.x*p.x + 21.*reflection.x;
    float glossEdge = smoothstep(23.,24.,band);
    ao = .865 + .135*glossEdge - .225*exp(-abs(p.y-9.)*.23);
    spec += .05*softbox + .04*glossEdge;
    vec2 shift = vec2(1.15,1.3);
    vec2 small = vec2(abs(p.x)-46.4,abs(p.y-49.15)-32.85);
    ao *= 1. - .27*falloff(2.2,5.2,length(small-.46*shift));
    vec2 q = abs(pad-.66*shift);
    vec2 arm = vec2(max(q.x,q.y),min(q.x,q.y));
    float button = right ? length(arm-vec2(8.35,0.)) : max(arm.y,arm.x-6.5);
    ao *= 1. - .36*falloff(3.,6.15,button);
    ao *= 1. - .10*falloff(11.9,13.4,d);
    ao *= 1. - .055*falloff(12.1,14.5,length(pad));
  }
  if (m == SOCKET) {
    ao = 1. - .57*shade;
    if (point.z < -3.2) base = vec3(1.,.935,.84);
  }
  if (m == STICK) {
    float a = atan(stick.y,stick.x)*42.;
    float grip = sin(a+point.z*6.)*sin(a-point.z*6.);
    base = vec3(.635,.63,.625) + .095*grip*smoothstep(5.9,6.65,d);
    base *= 1. - .23*exp(-abs(d-5.62)*5.);
    base *= .27 + .73*smoothstep(-2.6,-.9,point.z);
    spec *= .5;
  }
  if (m == KEY) {
    vec2 centers[4] = vec2[4](vec2(57.05,24.56),vec2(65.5,33.05),
                              vec2(57.05,41.05),vec2(48.6,32.9));
    int i = abs(pad.x) > abs(pad.y) ? (pad.x > 0. ? 1 : 3) : (pad.y > 0. ? 2 : 0);
    vec2 uv = clamp((p-centers[i])/7.8+.5,0.,1.);
    base *= 1. - .47*texture(marks,(vec2(i,0)+uv)*vec2(.25,.5),-.45).a;
    ao *= .98;
  }
  if (m == SMALL) ao = 1. - .32*shade;
  if (m == DPAD) {
    vec2 q = abs(pad);
    float groove = abs(q.x-q.y);
    ao *= 1. - .19*falloff(.05,.4,groove);
    float mark = max(abs(max(q.x,q.y)-6.8)-.91,min(q.x,q.y)+.79*(max(q.x,q.y)-7.83));
    ao *= 1. - .14*falloff(.0,.27,abs(mark));
  }
  if (m == CARD) {
    vec2 uv = (vec2(p.x-39.32,-point.z-7.08)/vec2(18.,5.3)+.5);
    base *= 1. - .38*texture(marks,(clamp(uv,0.,1.)+vec2(0,1))*.5).a;
  }
  if (m == LID) {
    if (point.z > 8.) spec += .092*softbox;
    else ao *= 1. - .12*exp(-abs(abs(p.x)-53.4)*2.);
  }
  if (m == CASE && p.y > 84. && p.y < 90. && abs(p.x) < 5.5 && point.z > 1.) {
    vec2 uv = (p-vec2(0.,87.2))/vec2(11.,5.4)+.5;
    base *= .83 - .20*texture(marks,(clamp(uv,0.,1.)+1.)*.5).a;
  }
  if (m == PORT) base *= .18;
  if (m == SPEAKER) base *= .46;
  vec3 paint = (base*light + spec)*ao;
  vec3 excess = max(paint-.946,vec3(0.));
  color = vec4(min(paint,vec3(.946))+.054*(1.-exp(-excess/.054)),1.);
}`;
