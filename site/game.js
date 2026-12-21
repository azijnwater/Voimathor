const games = [
  ['Hollow Knight: Silksong', 'silksong'],
  ['Skate 3', 'skate'],
  ['The Legend of Zelda: Breath of the Wild', 'wild'],
  ['The Witcher 3: Wild Hunt', 'witcher'],
];

export function gameplay(thor, announce) {
  const film = document.querySelector('#gameplay');
  const controls = document.querySelectorAll('.playback');
  const visible = new Set();
  let selected = 0;
  let paused = false;

  function update() {
    const asleep = thor.hasAttribute('data-asleep');
    for (const button of controls) {
      button.hidden = false;
      button.toggleAttribute('data-paused', paused || asleep);
      button.setAttribute('aria-label', paused || asleep ? 'Play gameplay' : 'Pause gameplay');
    }
    if (paused || asleep || document.hidden || !visible.size) {
      film.pause();
      return;
    }
    film.play().catch(error => {
      if (error.name === 'AbortError') return;
      paused = true;
      update();
    });
  }

  function sleep(off, both) {
    thor.toggleAttribute('data-both-off', both);
    thor.toggleAttribute('data-asleep', off);
    thor.dispatchEvent(new Event('controlchange'));
    update();
  }

  function wake() {
    if (thor.hasAttribute('data-asleep')) thor.dispatchEvent(new Event('wake'));
  }

  function toggle() {
    paused = !paused && !thor.hasAttribute('data-asleep');
    wake();
    update();
  }

  function choose(index) {
    wake();
    thor.dispatchEvent(new Event('beforegamechange'));
    selected = (index + games.length) % games.length;
    const [name, file] = games[selected];
    film.src = 'play/' + file + '.mp4';
    thor.dispatchEvent(new CustomEvent('gamechange', { detail: selected }));
    film.setAttribute('aria-label', name + ' gameplay');
    paused = false;
    update();
    announce(name);
  }

  function seek(seconds) {
    if (!Number.isFinite(film.duration)) return;
    film.currentTime = (film.currentTime + seconds + film.duration) % film.duration;
  }

  const next = (step = 1) => choose(selected + step);
  const watch = new IntersectionObserver(entries => {
    for (const entry of entries) {
      if (entry.isIntersecting) visible.add(entry.target);
      else visible.delete(entry.target);
    }
    update();
  });
  watch.observe(thor);
  watch.observe(film);
  document.addEventListener('visibilitychange', update);
  for (const button of controls) button.addEventListener('click', toggle);
  document.querySelector('.next').addEventListener('click', () => next());
  film.src = 'play/' + games[0][1] + '.mp4';
  film.setAttribute('aria-label', games[0][0] + ' gameplay');
  return { games, next, choose, toggle, seek, sleep };
}
