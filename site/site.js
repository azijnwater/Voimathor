import { gameplay } from "./game.js";
import { previewPanel } from "./panel.js";
import { controls } from "./controls.js";

import "./scheme.js";
import "./header.js";

const thor = document.querySelector('#thor');
const feedback = document.querySelector('.feedback');
let timeout;
function announce(text) {
  clearTimeout(timeout);
  feedback.textContent = text;
  timeout = setTimeout(() => { feedback.textContent = ''; }, 1700);
}

const game = gameplay(thor, announce);
const panel = previewPanel(thor, game, announce);
controls(thor, panel, game);
