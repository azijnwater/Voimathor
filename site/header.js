// Give the header a background once it leaves the top, and mark the section being read.
const header = document.querySelector('.top');
new IntersectionObserver(([entry]) => {
  header.toggleAttribute('data-stuck', !entry.isIntersecting);
}).observe(document.querySelector('.horizon'));

const links = new Map([...header.querySelectorAll('nav a[href^="#"]')].map(a => [document.querySelector(a.hash), a]));
const reading = new Set();
const watch = new IntersectionObserver(entries => {
  for (const { target, isIntersecting } of entries) {
    if (isIntersecting) reading.add(target);
    else reading.delete(target);
  }
  for (const [section, link] of links) {
    if (reading.has(section)) link.setAttribute('aria-current', 'true');
    else link.removeAttribute('aria-current');
  }
}, { rootMargin: '-45% 0px -55%' });
for (const section of links.keys()) watch.observe(section);
