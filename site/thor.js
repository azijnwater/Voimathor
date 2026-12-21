import { vertex, fragment, legends } from "./model/finish.js";

const canvas = document.getElementById("thor");
const gl = canvas.getContext("webgl2", { alpha: true, antialias: true, powerPreference: "low-power" });
const home = { yaw: 23, elevation: 44, zoom: 1, x: 0, y: 0 };
const distance = 530;

// Adapted from NZVengeance's open AYN Thor (CC BY 4.0), https://www.printables.com/model/1964696
// The two counts precede 12-byte vertices, hull indices and triangle indices.
async function device() {
  const response = await fetch(new URL("./model/thor.bin", import.meta.url));
  if (!response.ok) throw Error(response.statusText);
  const bytes = await new Response(response.body.pipeThrough(new DecompressionStream("gzip"))).arrayBuffer();
  const [count, corners] = new Uint32Array(bytes, 0, 2);
  const vertices = new Uint8Array(bytes, 8, count*12);
  const indices = new Uint16Array(bytes, 8 + vertices.byteLength + corners*2);
  return { vertices, indices };
}

function frame({ yaw, elevation, zoom, x, y }, aspect) {
  const rad = Math.PI / 180;
  const s = Math.sin(yaw*rad), c = Math.cos(yaw*rad);
  const h = Math.sin(elevation*rad), v = Math.cos(elevation*rad);
  // Tilt the open handheld first, then turn it around the upright axis of
  // the screen. A horizontal drag keeps the hinge level at every angle.
  const camera = [c,0,-s, s*v,-h,c*v, s*h,v,c*h];

  const scale = 2 * zoom / Math.max(198, 208/aspect);
  const bounds = [-2*x*aspect/scale, 2*y/scale, scale/aspect, scale];
  function project(x, y, z) {
    y -= 17;
    z -= 20;
    const w = 1 - (camera[2]*x + camera[5]*y + camera[8]*z)/distance;
    return [(camera[0]*x + camera[3]*y)/w,
            (camera[1]*x + camera[4]*y + camera[7]*z)/w, w];
  }

  function projectPoint(x, y, z) {
    // Undo the axis change in the mesh packer for CAD-space picking.
    const [u,b,w] = project(x, y+44.95, 9-z);
    return [.5 + (u-bounds[0])*bounds[2]/2, .5 - (b-bounds[1])*bounds[3]/2, w];
  }
  return { camera, bounds, projectPoint };
}

function renderer(model) {
  const program = gl.createProgram();
  for (const [type, source] of [[gl.VERTEX_SHADER, vertex], [gl.FRAGMENT_SHADER, fragment]]) {
    const shader = gl.createShader(type);
    gl.shaderSource(shader, source);
    gl.compileShader(shader);
    gl.attachShader(program, shader);
    gl.deleteShader(shader);
  }
  gl.linkProgram(program);
  if (!gl.getProgramParameter(program, gl.LINK_STATUS)) throw Error(gl.getProgramInfoLog(program));
  gl.useProgram(program);
  gl.enable(gl.DEPTH_TEST);
  gl.bindBuffer(gl.ARRAY_BUFFER, gl.createBuffer());
  gl.bufferData(gl.ARRAY_BUFFER, model.vertices, gl.STATIC_DRAW);
  gl.bindBuffer(gl.ELEMENT_ARRAY_BUFFER, gl.createBuffer());
  gl.bufferData(gl.ELEMENT_ARRAY_BUFFER, model.indices, gl.STATIC_DRAW);
  const layout = [[3,gl.SHORT,0], [3,gl.BYTE,6], [1,gl.UNSIGNED_BYTE,9], [1,gl.UNSIGNED_BYTE,10]];
  for (const [i, [size, type, offset]] of layout.entries()) {
    gl.enableVertexAttribArray(i);
    gl.vertexAttribPointer(i, size, type, false, 12, offset);
  }
  const uniform = name => gl.getUniformLocation(program, name);
  gl.uniform1f(uniform("distanceToEye"), distance);
  const pressLocation = uniform("pressed");
  const brightness = uniform("brightness"), warmth = uniform("warmth");
  const cameraLocation = uniform("camera"), frameLocation = uniform("frame");
  const textures = ["poster", "panel", "marks"].map((name, i) => {
    gl.uniform1i(uniform(name), i);
    return { texture: gl.createTexture() };
  });
  function upload(i, image) {
    gl.activeTexture(gl.TEXTURE0 + i);
    const slot = textures[i];
    gl.bindTexture(gl.TEXTURE_2D, slot.texture);
    const movie = image instanceof HTMLVideoElement;
    // Replacing a canvas in place is cheap. For a video it makes the browser copy each frame through memory.
    if (!movie && slot.width === image.width && slot.height === image.height) {
      gl.texSubImage2D(gl.TEXTURE_2D, 0, 0, 0, gl.RGBA, gl.UNSIGNED_BYTE, image);
    } else {
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, movie ? gl.LINEAR : gl.LINEAR_MIPMAP_LINEAR);
      gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, image);
      slot.width = movie ? 0 : image.width;
      slot.height = image.height;
    }
    if (!movie) gl.generateMipmap(gl.TEXTURE_2D);
  }
  let projection;
  function draw(view) {
    const aspect = canvas.width/canvas.height;
    if (!projection || projection.view !== view || projection.aspect !== aspect) {
      projection = { view, aspect, ...frame(view, aspect) };
    }
    const { camera, bounds, projectPoint } = projection;
    gl.uniform4fv(pressLocation, canvas.press || [0,0,0,0]);
    const { top, bottom, warm } = canvas.screens || { top: 1, bottom: 1, warm: 0 };
    gl.uniform2f(brightness, top, bottom);
    gl.uniform1f(warmth, warm);
    gl.viewport(0, 0, canvas.width, canvas.height);
    gl.uniformMatrix3fv(cameraLocation, false, camera);
    gl.uniform4fv(frameLocation, bounds);
    gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT);
    gl.drawElements(gl.TRIANGLES, model.indices.length, gl.UNSIGNED_SHORT, 0);
    canvas.projectPoint = projectPoint;
    canvas.deckFacing = camera[8] > .07;
  }
  return { upload, draw };
}

async function photo(src) {
  const img = new Image();
  img.src = src;
  await img.decode();
  return img;
}

async function start() {
  let gpu, panel, visible = false;

  function setPanel(image) {
    panel = image;
    if (!gpu || !visible) return;
    gpu.upload(1, panel);
    drawNow();
  }
  // The panel sends this from its animation frame. Draw in the same one, so the model never trails the panel.
  canvas.addEventListener("panelchange", event => setPanel(event.detail));
  canvas.addEventListener("webglcontextlost", event => {
    event.preventDefault();
    delete canvas.dataset.ready;
    gpu = null;
  });

  const [mesh, poster] = await Promise.all([
    device(), photo(canvas.dataset.top),
  ]);
  const labels = legends();
  const video = document.querySelector("#gameplay");
  const preview = document.querySelector('#panel');
  panel ??= preview;
  let hasVideoFrame = false;
  let view = home;
  let flight;
  let queued = false, waiting = false;
  let sized = false;

  function redraw() {
    queued = true;
    if (waiting) return;
    waiting = true;
    requestAnimationFrame(now => {
      waiting = false;
      if (flight) advance(now);
      if (queued) drawNow();
      if (flight) redraw();
    });
  }

  function drawNow() {
    if (!sized || !gpu || !canvas.width || !canvas.height || gl.isContextLost()) return;
    queued = false;
    gpu.draw(view);
    if (!canvas.dataset.ready && gl.getError() === gl.NO_ERROR) canvas.dataset.ready = "true";
  }

  // Buttons and keys glide to the next view. A drag takes over at once.
  function fly(to) {
    flight = { from: view, to, start: performance.now() };
    redraw();
  }
  function advance(now) {
    const { from, to, start } = flight;
    const t = Math.min(1, Math.max(0, now-start)/280), part = 1-(1-t)**3;
    view = t === 1 ? to : Object.fromEntries(Object.keys(to).map(key => [key, from[key]+(to[key]-from[key])*part]));
    if (t === 1) flight = null;
    queued = true;
  }
  function take(next) {
    flight = null;
    view = next;
    redraw();
  }

  function restore() {
    if (gl.isContextLost()) return;
    gpu = renderer(mesh);
    gpu.upload(0, hasVideoFrame && video.readyState >= video.HAVE_CURRENT_DATA ? video : poster);
    gpu.upload(1, panel);
    gpu.upload(2, labels);
    redraw();
  }
  canvas.addEventListener("webglcontextrestored", restore);
  restore();

  if (video) {
    let callback;
    function frameAvailable() {
      if (!visible || video.error || video.readyState < video.HAVE_CURRENT_DATA) return;
      gpu?.upload(0, video);
      hasVideoFrame = true;
      redraw();
      scheduleFrame();
    }
    function scheduleFrame() {
      if (!visible || video.paused || video.ended || callback !== undefined) return;
      callback = video.requestVideoFrameCallback?.(() => {
        callback = undefined;
        frameAvailable();
      });
    }
    video.addEventListener("playing", scheduleFrame);
    video.addEventListener("seeked", frameAvailable);
    video.addEventListener("emptied", () => {
      if (callback !== undefined) video.cancelVideoFrameCallback(callback);
      callback = undefined;
    });
    if (!video.requestVideoFrameCallback) video.addEventListener("timeupdate", frameAvailable);
    video.addEventListener("error", () => {
      hasVideoFrame = false;
      gpu?.upload(0, poster);
      redraw();
    });
    new IntersectionObserver(([entry]) => {
      visible = entry.isIntersecting;
      if (visible) {
        setPanel(panel);
        frameAvailable();
      }
      else if (callback !== undefined) {
        video.cancelVideoFrameCallback(callback);
        callback = undefined;
      }
    }).observe(canvas);
  }

  new ResizeObserver(([entry]) => {
    const { width, height } = entry.contentRect;
    const ratio = Math.min(devicePixelRatio, 2, 1500/Math.max(width,height));
    canvas.width = Math.round(width*ratio);
    canvas.height = Math.round(height*ratio);
    sized = true;
    // Resizing clears the canvas. Fill it before the browser paints.
    drawNow();
  }).observe(canvas);

  const clamp = (n, limit) => Math.min(limit, Math.max(-limit, n));
  function rotated(view, dx, dy) {
    return { ...view, yaw: view.yaw+dx, elevation: Math.max(8, Math.min(88, view.elevation+dy)) };
  }
  function zoomed(view, factor, u = 0, v = .23*Math.min(1,canvas.width/canvas.height), dx = 0, dy = 0) {
    const zoom = Math.min(3.6, Math.max(1, view.zoom*factor));
    const k = zoom/view.zoom;
    const limit = (zoom-1)/2;
    const x = clamp((view.x-u)*k + u + dx, limit);
    const y = clamp((view.y-v)*k + v + dy, limit);
    return { ...view, zoom, x, y };
  }
  const goal = () => flight?.to ?? view;
  const zoomBy = (...by) => take(zoomed(view, ...by));
  const zoomTo = factor => fly(zoomed(goal(), factor));
  const rotate = (dx, dy) => fly(rotated(goal(), dx, dy));
  // Turn back the short way after several full turns.
  function reset() {
    view = { ...view, yaw: home.yaw + ((view.yaw-home.yaw+180)%360+360)%360 - 180 };
    fly(home);
  }
  const viewer = document.querySelector('.viewer');
  const dialog = document.querySelector('#inspect');
  const expand = document.querySelector('.expand');
  const slot = viewer.parentElement;
  expand.onclick = () => {
    if (dialog.open) return dialog.close();
    dialog.append(viewer);
    expand.ariaLabel = 'Close enlarged view';
    dialog.showModal();
    if (view.zoom === 1 && canvas.clientHeight > canvas.clientWidth) zoomBy(1.13,0,0);
    canvas.focus({ preventScroll: true });
  };
  dialog.addEventListener('close', () => {
    slot.append(viewer);
    expand.ariaLabel = 'Enlarge Thor';
    expand.focus({ preventScroll: true });
  });
  dialog.onclick = event => { if (event.target === dialog) dialog.close(); };
  document.querySelector('.reset').onclick = reset;
  document.querySelector('.closer').onclick = () => zoomTo(1.45);
  document.querySelector('.farther').onclick = () => zoomTo(1/1.45);
  canvas.addEventListener("controlchange", redraw);
  canvas.addEventListener("wheel", event => {
    if (!dialog.open && !event.ctrlKey && document.activeElement !== canvas) return;
    if (view.zoom === 1 && event.deltaY > 0 && !dialog.open && !event.ctrlKey) return;
    event.preventDefault();
    const r = canvas.getBoundingClientRect();
    const delta = event.deltaY * (event.deltaMode ? 16 : 1);
    zoomBy(Math.exp(-delta*.002), event.offsetX/r.width-.5, event.offsetY/r.height-.5);
  }, { passive: false });
  canvas.navigation = {
    zoomBy,
    turn(dx,dy) { take(rotated(view,dx*155/view.zoom,dy*90/view.zoom)); },
  };
  canvas.addEventListener("keydown", event => {
    if (event.altKey || event.ctrlKey || event.metaKey) return;
    switch (event.key) {
      case "ArrowLeft": rotate(-8,0); break;
      case "ArrowRight": rotate(8,0); break;
      case "ArrowUp": rotate(0,-6); break;
      case "ArrowDown": rotate(0,6); break;
      case "+":
      case "=": zoomTo(1.45); break;
      case "-": zoomTo(1/1.45); break;
      case "0":
      case "Home":
      case "Enter": reset(); break;
      case "Escape":
        if (dialog.open) return;
        reset();
        break;
      default: return;
    }
    event.preventDefault();
  });
}

if (gl) start().catch(error => console.warn("Thor preview unavailable", error));
