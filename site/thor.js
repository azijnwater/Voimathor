// The drawn Thors: press the buttons, drag the sticks, close the lid. Without scripts they stay drawings.
(function () {
  "use strict";
  var still = matchMedia("(prefers-reduced-motion: reduce)");
  var KEYS = {
    arrowup: "up", arrowdown: "down", arrowleft: "left", arrowright: "right",
    x: "a", z: "b", s: "x", a: "y", enter: "start", shift: "select", h: "home", q: "ayn",
    i: "rs-up", k: "rs-down", j: "rs-left", l: "rs-right", c: "lights"
  };
  var KONAMI = "up up down down left right left right b a";
  var EFFECTS = ["Breathe", "Cycle", "Battery", "Temperature", "Static"];
  var HELP = "Arrow keys: d-pad. Z X A S: B A Y X. Enter and Shift: Start and Select. " +
    "I J K L: right stick. C: stick lights. Q: the AYN button.";

  function make(tag, cls, parent) {
    var node = document.createElement(tag);
    node.className = cls;
    parent.appendChild(node);
    return node;
  }

  document.querySelectorAll(".thor").forEach(function (fig, n) {
    var base = fig.querySelector(".thor-base");
    var lid = fig.querySelector(".thor-lid");
    var range = fig.querySelector(".compare-range");
    var play = lid ? fig : base;
    var held = {};
    var trail = [];
    var effect = 0;
    var toastTimer, voima;

    var toast = make("p", "thor-toast", fig);
    toast.setAttribute("role", "status");
    function say(text, ms) {
      toast.textContent = text;
      toast.classList.add("show");
      clearTimeout(toastTimer);
      toastTimer = setTimeout(function () { toast.classList.remove("show"); }, ms || 2600);
    }

    var help = make("span", "sr-only", fig);
    help.id = "thor-help-" + n;
    help.textContent = HELP;
    play.tabIndex = 0;
    play.classList.add("thor-play");
    play.setAttribute("role", "application");
    play.setAttribute("aria-label", "A Thor you can play with");
    play.setAttribute("aria-describedby", help.id);
    play.addEventListener("focus", function () { if (play.matches(":focus-visible")) say(HELP, 6000); });

    // The bottom screen of the open Thor cycles through Voimathor's panel and its themes on A and B.
    var screen = lid && base.querySelector(".screen img");
    var screens = [];
    if (screen) {
      screens.push({ src: screen.getAttribute("src"), alt: screen.alt, name: "Setup with Voima" });
      var panel = document.querySelector(".compare-after img");
      if (panel) screens.push({ src: panel.getAttribute("src"), alt: panel.alt, name: "Voimathor's panel" });
      document.querySelectorAll(".theme-strip li").forEach(function (li) {
        var img = li.querySelector("img");
        screens.push({ src: img.getAttribute("src"), alt: img.alt, name: li.textContent.trim() + " theme" });
      });
    }
    var shown = 0;
    function showScreen(i, label) {
      shown = (i + screens.length) % screens.length;
      screen.src = screens[shown].src;
      screen.alt = screens[shown].alt;
      say(label || screens[shown].name);
    }

    function slideTo(to) {
      var from = +range.value, start = performance.now();
      function step(now) {
        var t = still.matches ? 1 : Math.min(1, (now - start) / 450);
        range.value = from + (to - from) * (1 - Math.pow(1 - t, 3));
        range.dispatchEvent(new Event("input"));
        if (t < 1) requestAnimationFrame(step);
      }
      requestAnimationFrame(step);
    }

    function setLights(i) {
      effect = i % EFFECTS.length;
      fig.dataset.fx = EFFECTS[effect];
      say("Stick lights: " + EFFECTS[effect]);
    }

    function tilt(stick, x, y) {
      var len = Math.hypot(x, y);
      if (len > 1) { x /= len; y /= len; }
      stick.firstChild.style.setProperty("--sx", x.toFixed(3));
      stick.firstChild.style.setProperty("--sy", y.toFixed(3));
    }
    var rightStick = base.querySelector('[data-k="rs"]');
    function keyStick() {
      tilt(rightStick, (held["rs-right"] ? 1 : 0) - (held["rs-left"] ? 1 : 0),
        (held["rs-down"] ? 1 : 0) - (held["rs-up"] ? 1 : 0));
    }

    function act(k) {
      if (fig.classList.contains("closed")) { say("Asleep. Open the lid to wake it."); return; }
      trail = trail.concat(k).slice(-10);
      if (trail.join(" ") === KONAMI) { trail = []; seal(); return; }
      if ((k === "start" && held.select) || (k === "select" && held.start)) {
        fig.classList.remove("flash");
        void fig.offsetWidth;
        fig.classList.add("flash");
        say("Replay saved: the last 30 seconds");
        return;
      }
      if (k === "lights") setLights(effect + 1);
      if (range) {
        if (k === "left" || k === "right") slideTo(Math.max(0, Math.min(100, +range.value + (k === "left" ? -10 : 10))));
        if (k === "ayn") { slideTo(0); say("The AYN button opens Voimathor's panel"); }
        if (k === "home") { slideTo(100); say("Home"); }
      }
      if (screen) {
        if (k === "a") showScreen(shown + 1);
        if (k === "b") showScreen(shown - 1);
        if (k === "ayn") showScreen(1, "The AYN button opens Voimathor's panel");
        if (k === "home") showScreen(0, "Home");
      }
    }

    function press(k, down) {
      if (!!held[k] === down) return;
      held[k] = down;
      var node = base.querySelector('[data-k="' + k + '"]');
      if (node) node.classList.toggle("on", down);
      if (/^(up|down|left|right)$/.test(k)) base.querySelector(".dpad").dataset.tilt = down ? k : "";
      if (k.indexOf("rs-") === 0) keyStick();
      if (down) act(k);
    }

    function seal() {
      if (!voima) {
        voima = make("img", "voima-peek", fig);
        voima.src = "favicon.svg";
        voima.alt = "";
      }
      voima.classList.remove("show");
      void voima.offsetWidth;
      voima.classList.add("show");
      say("You found Voima!", 4000);
      setTimeout(function () { voima.classList.remove("show"); }, 4500);
    }

    // Buttons: pointer, touch and pen. Touch can still scroll the page from a button; that cancels the press.
    base.addEventListener("pointerdown", function (e) {
      var node = e.target.closest("[data-k]");
      if (!node || e.button > 0) return;
      var k = node.dataset.k;
      if (k === "ls" || k === "rs") return grab(node, e);
      press(k, true);
      function up() {
        press(k, false);
        removeEventListener("pointerup", up);
        removeEventListener("pointercancel", up);
      }
      addEventListener("pointerup", up);
      addEventListener("pointercancel", up);
    });

    // Sticks follow the pointer within their ring and spring back. A tap without a drag is a stick press.
    function grab(stick, e) {
      e.preventDefault();
      var box = stick.getBoundingClientRect();
      var cx = box.left + box.width / 2, cy = box.top + box.height / 2, r = box.width * .3;
      var moved = 0;
      stick.setPointerCapture(e.pointerId);
      stick.classList.add("held");
      function move(ev) {
        var x = (ev.clientX - cx) / r, y = (ev.clientY - cy) / r;
        moved = Math.max(moved, Math.hypot(x, y));
        tilt(stick, x, y);
      }
      function up() {
        stick.classList.remove("held");
        tilt(stick, 0, 0);
        stick.removeEventListener("pointermove", move);
        stick.removeEventListener("pointerup", up);
        stick.removeEventListener("pointercancel", up);
        if (moved < .25) act("lights");
      }
      stick.addEventListener("pointermove", move);
      stick.addEventListener("pointerup", up);
      stick.addEventListener("pointercancel", up);
    }

    play.addEventListener("keydown", function (e) {
      var k = KEYS[e.key.toLowerCase()];
      if (!k || e.target !== play || e.ctrlKey || e.metaKey || e.altKey) return;
      e.preventDefault();
      if (!e.repeat) press(k, true);
    });
    play.addEventListener("keyup", function (e) {
      var k = KEYS[e.key.toLowerCase()];
      if (k) press(k, false);
    });
    play.addEventListener("blur", function () { Object.keys(held).forEach(function (k) { press(k, false); }); });

    // The lid: the hinge, the lid itself or the button below fold it shut, and Voimathor puts the Thor to sleep.
    if (lid) {
      var button = make("button", "thor-lid-btn", fig);
      button.type = "button";
      var setLid = function (closed) {
        fig.classList.toggle("closed", closed);
        button.textContent = closed ? "Open the lid" : "Close the lid";
        say(closed ? "Sleeping: Wi-Fi and Bluetooth off, Battery Saver on" : "Welcome back. Everything is on again.", 3200);
      };
      var flip = function () { setLid(!fig.classList.contains("closed")); };
      button.textContent = "Close the lid";
      button.addEventListener("click", flip);
      lid.addEventListener("click", flip);
      fig.querySelector(".thor-hinge").addEventListener("click", flip);
    }

    // The light rings only animate while the Thor is on screen.
    if ("IntersectionObserver" in window) {
      new IntersectionObserver(function (entries) {
        fig.classList.toggle("awake", entries[0].isIntersecting);
      }).observe(fig);
    } else {
      fig.classList.add("awake");
    }
  });
})();
