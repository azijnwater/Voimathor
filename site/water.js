// The water of the bay answers the pointer: rings where it moves, and a splash where it is pressed.
const bay = document.querySelector('.bay');
const coast = bay?.querySelector('.coast');

if (coast) {
  // A layer of its own: in the dark theme the coast is blended into the sky, and white would vanish in it.
  const surface = document.createElement('div');
  surface.className = 'water';
  coast.after(surface);
  let last = { x: 0, y: 0 };

  function ring(x, y, size, delay = 0) {
    const mark = document.createElement('i');
    mark.className = 'ripple';
    mark.style.cssText = `left:${x}px;top:${y}px;--size:${size}px;animation-delay:${delay}ms`;
    mark.addEventListener('animationend', () => mark.remove());
    surface.append(mark);
  }

  function drops(x, y) {
    for (let i = 0; i < 7; i++) {
      const drop = document.createElement('i');
      drop.className = 'drop';
      const side = (i - 3) / 3;
      drop.style.cssText = `left:${x}px;top:${y}px;--x:${side * 34}px;--y:${-30 - 26 * (1 - Math.abs(side))}px`;
      drop.addEventListener('animationend', () => drop.remove());
      surface.append(drop);
    }
  }

  // The sea lies between the mountains and the snow, and nothing on the page itself counts as water.
  function water(event) {
    if (event.target.closest('a, button, canvas, .controls, .intro')) return null;
    const box = coast.getBoundingClientRect();
    const x = event.clientX - box.left;
    const y = event.clientY - box.top;
    return y > box.height * .42 && y < box.height * .72 ? { x, y, depth: y / box.height } : null;
  }

  bay.addEventListener('pointermove', event => {
    const at = water(event);
    if (!at || Math.hypot(at.x - last.x, at.y - last.y) < 34 || surface.childElementCount > 24) return;
    last = at;
    ring(at.x, at.y, 84 * at.depth);
  }, { passive: true });

  bay.addEventListener('pointerdown', event => {
    const at = water(event);
    if (!at) return;
    ring(at.x, at.y, 150 * at.depth);
    ring(at.x, at.y, 240 * at.depth, 130);
    drops(at.x, at.y);
  }, { passive: true });
}
