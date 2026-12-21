const scheme = document.querySelector('.scheme');
const root = document.documentElement;
scheme.hidden = false;
scheme.setAttribute('aria-pressed', root.dataset.theme === 'dark');
scheme.addEventListener('click', () => {
  const dark = root.dataset.theme !== 'dark';
  root.dataset.theme = dark ? 'dark' : 'light';
  scheme.setAttribute('aria-pressed', dark);
  try { localStorage.setItem('voimathor-theme', root.dataset.theme); } catch {}
});
