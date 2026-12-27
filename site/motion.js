import Lenis from './lenis.js';

const viewer = document.querySelector('#inspect');
const lenis = new Lenis({
  autoRaf: true,
  lerp: .16,
  respectReducedMotion: false,
  virtualScroll: ({ event }) => !event.defaultPrevented && !viewer?.open && !event.shiftKey,
});

// Leave fragment history, keyboard focus and the sticky header offset to the browser.
window.addEventListener('click', event => {
  if (event.target.closest('a[href^="#"]')) lenis.reset();
});
if (viewer) {
  new MutationObserver(() => viewer.open ? lenis.stop() : lenis.start())
    .observe(viewer, { attributes: true, attributeFilter: ['open'] });
}

// Each illustration travels from -1 at the bottom of the viewport to 1 at the top.
// The bay starts at rest and the footer settles into place at the end of the page.
const scenes = [...document.querySelectorAll(
  '.bay, .breeze, .panel, .night, .daylight, .starlight, .worksite, .parcel, .guide, footer'
)];

function paint() {
  const height = innerHeight;
  const boxes = scenes.map(scene => scene.getBoundingClientRect());
  scenes.forEach((scene, i) => {
    const { top, bottom, height: size } = boxes[i];
    if (bottom < 0 || top > height) return;
    let progress = (height - top - bottom) / (height + size);
    if (scene.matches('.bay')) progress = Math.max(0, -top / size);
    if (scene.matches('footer')) progress = Math.min(0, (height - bottom) / size);
    scene.style.setProperty('--travel', progress.toFixed(5));
  });
}

// What moves on its own waits while its part of the page is out of sight.
const away = new IntersectionObserver(entries => {
  for (const { target, isIntersecting } of entries) target.toggleAttribute('data-away', !isIntersecting);
});
for (const part of document.querySelectorAll('main > section, footer')) away.observe(part);

window.addEventListener('scroll', paint, { passive: true });
window.addEventListener('resize', paint);
new ResizeObserver(paint).observe(document.body);
paint();
