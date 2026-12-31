// The page in the other language opens at the same place, and the homepage remembers the choice.
const blocks = [...document.querySelectorAll('main section, .guide-page > *, footer')];

for (const link of document.querySelectorAll('.language')) link.addEventListener('click', () => {
  const at = Math.max(0, blocks.findLastIndex(block => block.getBoundingClientRect().top <= innerHeight/3));
  const { top, height } = blocks[at].getBoundingClientRect();
  try {
    localStorage.setItem('voimathor-language', link.hreflang.toLowerCase());
    sessionStorage.setItem('voimathor-place', JSON.stringify({ path: link.pathname, at, part: (innerHeight/3-top)/height, start: scrollY < 10 }));
  } catch {}
});

try {
  const place = JSON.parse(sessionStorage.getItem('voimathor-place'));
  sessionStorage.removeItem('voimathor-place');
  if (place?.path === location.pathname && !place.start && !location.hash) {
    const { top, height } = blocks[place.at].getBoundingClientRect();
    scrollTo({ top: scrollY+top+place.part*height-innerHeight/3, behavior: 'instant' });
  }
} catch {}

const picker = document.querySelector('.languages');
addEventListener('click', event => { if (!picker?.contains(event.target)) picker?.removeAttribute('open') });
addEventListener('keydown', event => {
  if (event.key !== 'Escape' || !picker?.open) return;
  picker.open = false;
  picker.querySelector('summary').focus();
});
