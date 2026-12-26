// A page in another language carries the words for these scripts. The English page has none and uses the text as written.
const list = document.getElementById('words');
const words = list ? JSON.parse(list.textContent) : {};

export const say = (text, values = {}) => (words[text] ?? text).replace(/\{(\w+)\}/g,(_,name) => values[name]);
