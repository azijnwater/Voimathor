"""Turn the site's English pages into its other languages.

Every file in site/languages/ is a language: its code in small letters is the file's name and the folder the pages go in. It lists
the text for each English one, under `pages` for the HTML and under `scripts` for the demos. In `pages` a link,
bold text or key keeps its tag without the attributes. `title|` in front of a text means the page's own title.
"""

import json
import re
from html import escape
from pathlib import Path

HOME = "https://voimathor.app/"
PAGES = ("index.html", "thor-temperatures.html")
ENGLISH = {"code": "en", "name": "English", "lang": "en", "locale": "en_US"}

TOKEN = re.compile(r"<!--.*?-->|<[^>]+>|[^<]+", re.S)
TAG = re.compile(r"<(/?)([a-z][a-z0-9]*)")
INLINE = {"a", "b", "strong", "span", "kbd"}
BLOCK = {"p", "h1", "h2", "h3", "li", "summary", "figcaption", "legend", "th", "td"}
SPOKEN = re.compile(r'(\s(?:alt|title|aria-label)=")([^"]+)(")')
CARD = re.compile(r'<meta (?:name|property)="(?:description|(?:og|twitter):(?:title|description|image:alt))" content="([^"]*)"')
ADDRESS = re.compile(r'(\s(?:href|src|poster|data-top)=")([^"]*)(")')
DATA_TEXT = {"description", "headline", "softwareRequirements", "featureList"}
SAY = re.compile(r"\bsay\('((?:[^'\\]|\\.)*)'")


def tag(token):
    found = TAG.match(token)
    return (found[2], bool(found[1])) if found else (None, False)


class Language:
    def __init__(self, path):
        words = json.loads(path.read_text())
        self.code, self.name, self.lang, self.locale = path.stem, words["name"], words["lang"], words["locale"]
        self.pages, self.scripts, self.months = words["pages"], words["scripts"], words["date"]
        notes = path.parent / "highlights" / path.name
        self.highlights = json.loads(notes.read_text()) if notes.exists() else {}
        # Pictures with text in them, under the name of the English one.
        self.shots = {shot.name for shot in (path.parents[1] / "shots" / path.stem).glob("*")}
        self.missing, self.used = [], set()

    def text(self, english, words=None, **values):
        """The text in this language, or the English one, noted as missing."""
        words = self.pages if words is None else words
        if english in words:
            self.used.add(english)
        elif english not in self.missing:
            self.missing.append(english)
        return words.get(english, english).format(**values) if values else words.get(english, english)

    def date(self, day):
        return self.months.format(year=day.year, month=day.month, day=day.day)

    def markup(self, tokens):
        """Translate one run of text with its inline tags. The tags get their attributes back in the order they had."""
        inner = "".join(tokens)
        body = inner.strip()
        if not re.search(r"[A-Za-z]", re.sub(r"<[^>]+>|&\w+;|\d (?:FPS|°C)", "", body)):
            return inner
        opened = {}
        for token in tokens:
            name, closing = tag(token)
            if name and not closing:
                opened.setdefault(name, []).append(token)
        plain = re.sub(r"\s+", " ", re.sub(r"<([a-z]+)[^>]*>", r"<\1>", body))
        words = self.text(plain)
        if sorted(re.findall(r"</?[a-z]+>", words)) != sorted(re.findall(r"</?[a-z]+>", plain)):
            raise ValueError(f"{self.code}: the tags differ in {plain!r}")
        words = re.sub(r"<([a-z]+)>", lambda m: opened[m[1]].pop(0), words)
        start = len(inner) - len(inner.lstrip())
        return inner[:start] + words + inner[start + len(body):]

    def body(self, html):
        tokens, out, i = TOKEN.findall(html), [], 0
        while i < len(tokens):
            token = tokens[i]
            name, closing = tag(token)
            out.append(token)
            i += 1
            if closing or not name:
                if not token.startswith("<"):
                    out[-1] = self.markup([token])
            elif name in ("script", "style"):
                while tag(tokens[i]) != (name, True):
                    out.append(tokens[i])
                    i += 1
            elif name == "title":
                out.append(escape(self.text("title|" + tokens[i]), quote=False))
                i += 1
            elif name in BLOCK:
                end = i
                while tag(tokens[end])[0] in INLINE or not tokens[end].startswith("<"):
                    end += 1
                if tag(tokens[end]) == (name, True):
                    out.append(self.markup(tokens[i:end]))
                    i = end
        return "".join(out)

    def data(self, block):
        def walk(value, key=None):
            if isinstance(value, dict):
                return {k: walk(v, k) for k, v in value.items()}
            if isinstance(value, list):
                return [walk(v, key) for v in value]
            if key in DATA_TEXT:
                return self.text(value)
            return value

        page = walk(json.loads(block))
        for node in page.get("@graph", [page]):
            if node["@type"] != "WebSite":
                node["inLanguage"] = self.lang
                for key in ("url", "mainEntityOfPage"):
                    if key in node:
                        node[key] = node[key].replace(HOME, f"{HOME}{self.code}/")
        return json.dumps(page, indent=2, ensure_ascii=False)

    def page(self, html):
        """The page's own text. Its addresses and its place among the languages are set by `publish`."""
        def card(m):
            label = "title|" if ":title" in m[0] else ""
            return m[0].replace(f'"{m[1]}"', f'"{self.text(label + m[1])}"')

        html = self.body(html)
        html = CARD.sub(card, html)
        html = SPOKEN.sub(lambda m: m[1] + self.text(m[2]) + m[3], html)
        html = re.sub(r'(<script type="application/ld\+json">\n)(.*?)(\n</script>)', lambda m: m[1] + self.data(m[2]) + m[3], html, flags=re.S)
        words = json.dumps(self.scripts, ensure_ascii=False, separators=(",", ":")).replace("<", "\\u003c")
        html = html.replace('<html lang="en">', f'<html lang="{self.lang}">')
        return html.replace("</head>", f'<script type="application/json" id="words">{words}</script>\n</head>')

    def check_scripts(self, sources):
        """Note what the demos say without a translation, and return the entries nothing uses."""
        said = {re.sub(r"\\n", "\n", text).replace("\\'", "'") for source in sources for text in SAY.findall(source)}
        for text in sorted(said):
            self.text(text, self.scripts)
        return [text for text in self.pages if text not in self.used] + [text for text in self.scripts if text not in said]


def languages(site):
    return [Language(path) for path in sorted((site / "languages").glob("*.json"))]


def address(name, code=None):
    return (f"/{code}/" if code else "/") + ("" if name == "index.html" else name)


def publish(html, name, code, known):
    """Put the switch, the addresses of the other languages and working links in a page that goes in the folder `code`.

    The English homepage is there twice. / follows the choice someone made earlier, and /en/ is always English.
    """
    everyone = [ENGLISH] + [vars(language) for language in known]
    here = next(language for language in everyone if language["code"] == (code or "en"))

    def home(language, chosen=False):
        english = language["code"] == "en"
        return address(name, None if english and not (chosen and name == "index.html") else language["code"])

    head = [f'<link rel="alternate" hreflang="{other["lang"]}" href="{HOME.rstrip("/")}{home(other)}">' for other in everyone]
    head.append(f'<link rel="alternate" hreflang="x-default" href="{HOME}{"" if name == "index.html" else name}">')
    head.append(f'<meta property="og:locale" content="{here["locale"]}">')
    switch = []
    for other in everyone:
        if other is here:
            switch.append(f'<span aria-current="true">{other["name"]}</span>')
        else:
            head.append(f'<link rel="prefetch" href="{home(other, True)}">')
            switch.append(f'<a class="language" lang="{other["lang"]}" hreflang="{other["lang"]}" href="{home(other, True)}">{other["name"]}</a>')
    # Its name is in English on every page, so someone who opened the wrong language can find the way back.
    picker = f"""<details class="languages">
      <summary aria-label="Language"><svg class="icon" viewBox="0 0 24 24" aria-hidden="true"><circle cx="12" cy="12" r="9"/><path d="M3 12h18M12 3c5 5 5 13 0 18M12 3c-5 5-5 13 0 18"/></svg></summary>
      <div>{"".join(switch)}</div>
    </details>"""
    if name == "index.html" and not code:
        head.insert(0, f"""<script>
try {{
  const chosen = localStorage.getItem('voimathor-language');
  if ({json.dumps([language.code for language in known])}.includes(chosen)) location.replace('/' + chosen + '/' + location.search + location.hash);
}} catch {{}}
</script>""")
    html = html.replace("<!-- languages -->", "\n".join(head)).replace("<!-- language switch -->", picker)
    if not code:
        return html

    own = HOME.rstrip("/") + home(here)
    html = re.sub(r'(<link rel="canonical" href=")[^"]*', lambda m: m[1] + own, html)
    html = re.sub(r'(<meta property="og:url" content=")[^"]*', lambda m: m[1] + HOME.rstrip("/") + address(name, code), html)

    def link(m):
        to = m[2]
        if to == "/" or to.startswith("/#"):
            to = f"/{code}{to}"
        elif not re.match(r"[a-z]+:|[/#]", to) and not (to in PAGES and code != "en"):
            if to.removeprefix("shots/") in here.get("shots", ()):
                to = f"shots/{code}/" + to.removeprefix("shots/")
            to = "../" + to
        return m[1] + to + m[3]

    return ADDRESS.sub(link, html)
