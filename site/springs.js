// Values that settle smoothly. A drawing asks for each one by name on every frame. When its goal moves, the spring
// carries on from its current position and speed, so a quick second tap never causes a jump.
const rest = .0015;

export function springs() {
  const all = new Map();
  let now = 0, count = 0, still = false;
  const state = { moving: false, begin, glide, set, value };

  // A value skipped by the previous full drawing starts at its goal. So does everything while the panel is out of view.
  function begin(time, { full = true, snap = false } = {}) {
    now = time;
    still = snap;
    if (full) count++;
    state.moving = false;
  }

  function at({ offset, speed, pull, start }) {
    const t = Math.max(0,now-start)/1000, b = speed+pull*offset, fade = Math.exp(-pull*t);
    return { offset: (offset+b*t)*fade, speed: (b-pull*(offset+b*t))*fade };
  }

  function set(key, position, speed = 0) {
    all.set(key,{ goal: position, offset: 0, speed, pull: 1, start: now, seen: count, loose: true });
  }

  function value(key, fallback) {
    const s = all.get(key);
    return s ? s.goal+at(s).offset : fallback;
  }

  // Background movement, such as a gauge following its reading, doesn't count as moving.
  function glide(key, goal, pull = 24, background = false) {
    let s = all.get(key);
    if (!s || still || s.seen < count-1) {
      set(key,goal);
      return goal;
    }
    if (s.goal !== goal || s.loose) {
      const p = at(s);
      s = { goal, offset: s.goal+p.offset-goal, speed: p.speed, pull, start: now };
      all.set(key,s);
    }
    s.seen = count;
    const p = at(s);
    if (Math.abs(p.offset)+Math.abs(p.speed)/s.pull < rest) {
      s.offset = s.speed = 0;
      return goal;
    }
    if (!background) state.moving = true;
    return goal+p.offset;
  }
  return state;
}
