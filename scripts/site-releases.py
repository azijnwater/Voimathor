"""Render the three downloads, every published change since Stable and the homepages' sitemap dates into the static site, in each language."""

import json
import os
import re
import shutil
import subprocess
import sys
import time
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime
from html import escape
from pathlib import Path
from urllib.error import URLError
from urllib.request import Request, urlopen

sys.dont_write_bytecode = True
sys.path.insert(0, str(Path(__file__).parent))
from site_languages import PAGES, languages, publish  # noqa: E402

ROOT = Path(__file__).resolve().parents[1]
REPO = "azijnwater/Voimathor"
BASE = f"https://github.com/{REPO}/releases"


class English:
    highlights = None

    def text(self, english, **values):
        return english.format(**values) if values else english

    def date(self, day):
        return f"{day:%b} {day.day}, {day.year}"


ENGLISH = English()


def _token():
    token = os.getenv("SITE_GITHUB_TOKEN") or os.getenv("GITHUB_TOKEN")
    if token or os.getenv("CI"):
        return token
    try:
        res = subprocess.run(["gh", "auth", "token"], capture_output=True, text=True, timeout=3)
        if res.returncode == 0:
            return res.stdout.strip() or None
    except (OSError, subprocess.SubprocessError):
        pass
    return None


def github(path="", token=None):
    headers = {"User-Agent": "Voimathor-site"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    with urlopen(Request(f"https://api.github.com/repos/{REPO}{path}", headers=headers), timeout=20) as response:
        return json.load(response)


def published(token=None):
    page = 1
    while True:
        rows = github(f"/releases?per_page=100&page={page}", token=token)
        yield from rows
        if len(rows) < 100:
            return
        page += 1


def _cache_path():
    if custom := os.getenv("SITE_CACHE_FILE"):
        return Path(custom)
    base = Path(os.getenv("XDG_CACHE_HOME") or (Path.home() / ".cache"))
    return base / "voimathor" / "site-releases.json"


def _read_cache(path):
    try:
        data = json.loads(path.read_text())
        if isinstance(data, dict) and isinstance(data.get("rows"), list):
            return data["rows"], data.get("stars"), float(data.get("fetched_at", 0))
    except (OSError, ValueError, TypeError):
        pass
    return None


def _write_cache(path, rows, stars):
    try:
        path.parent.mkdir(parents=True, exist_ok=True)
        tmp = path.with_suffix(f".tmp.{os.getpid()}")
        tmp.write_text(json.dumps({"fetched_at": time.time(), "rows": rows, "stars": stars}))
        os.replace(tmp, path)
    except OSError:
        pass


def load_releases(saved=None):
    """Load releases and star count from a saved file, a fresh local cache, or the GitHub API."""
    if saved:
        stars = os.environ.get("SITE_STARS")
        return json.loads(Path(saved).read_text()), (int(stars) if stars else None)

    use_cache = not os.getenv("CI") and not os.getenv("SITE_NO_CACHE")
    ttl = float(os.getenv("SITE_CACHE_TTL", "300"))
    cache_file = _cache_path() if use_cache else None
    cached = _read_cache(cache_file) if cache_file else None
    if cached is not None and (time.time() - cached[2]) < ttl:
        return cached[0], cached[1]

    token = _token()
    try:
        with ThreadPoolExecutor(max_workers=2) as pool:
            rows_fut = pool.submit(lambda: list(published(token=token)))
            repo_fut = pool.submit(github, "", token)
            rows = rows_fut.result()
            stars = repo_fut.result()["stargazers_count"]
    except (OSError, URLError) as err:
        if cached is not None:
            print(f"site-releases: GitHub fetch failed ({err}); using cached releases from {cache_file}", file=sys.stderr)
            return cached[0], cached[1]
        raise

    if cache_file:
        _write_cache(cache_file, rows, stars)
    return rows, stars


def channels(rows):
    releases = {}
    for row in rows:
        if row["draft"] or not row["published_at"] or not re.fullmatch(r"v\d+\.\d+\.\d+", row["tag_name"]):
            continue
        version = row["tag_name"][1:]
        releases[tuple(map(int, version.split(".")))] = row
    stable = max(key for key, row in releases.items() if not row["prerelease"])
    newer = [releases[key] for key in sorted(releases, reverse=True) if key > stable]
    return releases[stable], newer


TEST_TARGETS = (
    ("lite", "thor-lite", "Thor Lite", "Lite test"),
    ("duo", "retroid-duo", "Retroid Pocket Duo", "Duo test"),
)


def lite(rows, language=ENGLISH):
    """The newest experimental test builds (Thor Lite and Retroid Pocket Duo). Each has its own tag prefix."""
    blocks = []
    for prefix, suffix, device, button in TEST_TARGETS:
        found = [
            row for row in rows
            if not row["draft"] and row["published_at"] and re.fullmatch(rf"{prefix}-\d+\.\d+\.\d+", row["tag_name"])
        ]
        if not found:
            continue
        row = max(found, key=lambda r: tuple(map(int, r["tag_name"][len(prefix) + 1:].split("."))))
        version = row["tag_name"][len(prefix) + 1:]
        tag = row["tag_name"]
        apk = f"Voimathor-{version}-{suffix}.apk"
        if not any(a["name"] == apk and a["state"] == "uploaded" for a in row["assets"]):
            raise ValueError(f"{tag} has no uploaded {apk}")
        label = language.text("Download {name}", name=language.text(button))
        blocks.append(f'''
          <div class="test-build">
            <h4>{escape(device)}</h4>
            <p class="stamp">{version} · {date(row, language)}</p>
            <a class="download" href="{BASE}/download/{tag}/{apk}"><svg class="icon" aria-hidden="true"><use href="#arrow"/></svg>{label}</a>
            <a class="notes" href="{BASE}/tag/{tag}">{language.text("Release notes")}</a>
          </div>''')
    if not blocks:
        return f'''
        <a class="download" href="{BASE}">{language.text("See every release")}</a>'''
    return f'<div class="test-builds">{"".join(blocks)}\n        </div>'


def date(row, language=ENGLISH):
    stamp = row["published_at"]
    day = datetime.strptime(stamp[:10], "%Y-%m-%d")
    return f'<time datetime="{escape(stamp)}">{language.date(day)}</time>'


def highlight(highlights, version, language=ENGLISH):
    """The version's sentence as HTML. One that isn't translated yet shows in English and says so to screen readers."""
    def sentence(entry):
        return escape(entry if isinstance(entry, str) else entry["summary"])

    english = sentence(highlights.get(version, ""))
    if language.highlights is None or not english:
        return english
    if version in language.highlights:
        return sentence(language.highlights[version])
    return f'<span lang="en">{english}</span>'


def download(row, version, apk, name, summary, language=ENGLISH):
    tag = row["tag_name"]
    if not any(a["name"] == apk and a["state"] == "uploaded" for a in row["assets"]):
        raise ValueError(f"{tag} has no uploaded {apk}")
    return f'''
        <p class="stamp">{version} · {date(row, language)}</p>
        <p>{summary}</p>
        <a class="download" href="{BASE}/download/{tag}/{apk}"><svg class="icon" aria-hidden="true"><use href="#arrow"/></svg>{language.text("Download {name}", name=name)}</a>
        <a class="notes" href="{BASE}/tag/{tag}">{language.text("Release notes")}</a>
    '''


def regular(row, name, highlights, language=ENGLISH):
    version = row["tag_name"][1:]
    return download(row, version, f"Voimathor-{version}.apk", language.text(name), highlight(highlights, version, language), language)


def changes(stable, newer, highlights, changelog, language=ENGLISH):
    if not newer:
        return ''
    groups = []
    count = 0
    for row in newer:
        version = row["tag_name"][1:]
        entry = changelog[version]
        if not entry.get("nightly"):
            raise ValueError(f"Mark {version} as a nightly in changelog.json")
        translated = (language.highlights or {}).get(version, {})
        copy = highlights.get(version, {})
        sections = []
        for title in ("New", "Settings", "Changes", "Fixes"):
            items = entry.get(title, [])
            if items:
                count += len(items)
                own = translated.get(title) if isinstance(translated, dict) else None
                notes = own or (copy.get(title) if isinstance(copy, dict) else None)
                if not notes or len(notes) != len(items):
                    own, notes = None, [item["text"] for item in items]
                lines = "".join(f'<li>{escape(note)}</li>' for note in notes)
                english = "" if own or language is ENGLISH else ' lang="en"'
                sections.append(f"<h4>{language.text(title)}</h4><ul{english}>{lines}</ul>")
        if not sections:
            raise ValueError(f"Missing changes for {version}")
        summary = highlight(highlights, version, language) or language.text("See what changed")
        groups.append(f'''
          <details>
            <summary><span>{language.text("Nightly")} {version} {date(row, language)}</span>{summary}</summary>
            {''.join(sections)}
          </details>''')
    since = "{count} change since Stable {version}" if count == 1 else "{count} changes since Stable {version}"
    return f'''<div class="history"><h3>{language.text("What’s new in Nightly?")}</h3>
        <p>{language.text(since, count=count, version=stable["tag_name"][1:])}</p>
        <img src="art/constellation.svg" width="300" height="164" alt=""></div>
        <div class="timeline">{"".join(groups)}</div>'''


def tally(rows, stars, language=ENGLISH):
    """The stars, unless a saved release list is used offline, and every APK download over all releases."""
    downloads = sum(a["download_count"] for row in rows for a in row["assets"] if a["name"].endswith(".apk"))
    liked = "" if stars is None else language.text(
        "<b>{count}</b> GitHub star" if stars == 1 else "<b>{count}</b> GitHub stars", count=f"{stars:,}")
    liked = liked and (
        f'<a class="stars" href="https://github.com/{REPO}"><img src="art/star.svg" width="48" height="48" alt="">'
        f'<span>{liked}</span></a>')
    fetched = language.text("{count} download" if downloads == 1 else "{count} downloads", count=f"{downloads:,}")
    return (f'{liked}<a href="#downloads"><svg class="icon" aria-hidden="true" viewBox="0 0 24 24"><use href="#arrow"/></svg>'
            f'{fetched}</a>')


def render(template, rows, highlights, changelog, stars=None, language=ENGLISH):
    stable, newer = channels(rows)
    if newer:
        nightly = regular(newer[0], "Nightly", highlights, language)
    else:
        version = stable["tag_name"][1:]
        nightly = download(stable, version, f"Voimathor-{version}.apk", version,
                           language.text("Nothing newer than Stable yet. Install it, then choose Nightly in System → Updates."), language)
    return (template.replace("<!-- stable version -->", stable["tag_name"][1:])
            .replace("<!-- tally -->", tally(rows, stars, language))
            .replace("<!-- stable -->", regular(stable, "Stable", highlights, language))
            .replace("<!-- nightly -->", nightly)
            .replace("<!-- lite -->", lite(rows, language))
            .replace("<!-- changes -->", changes(stable, newer, highlights, changelog, language)))


def sitemap(xml, rows):
    """The homepages change with each release, so their date is the newer of the one in the file and the last release."""
    stable, newer = channels(rows)
    released = max(row["published_at"][:10] for row in [stable, *newer])
    home = r"(<loc>https://voimathor\.app/(?:[a-z-]+/)?</loc>\s*<lastmod>)([\d-]+)"
    xml, count = re.subn(home, lambda m: m[1] + max(m[2], released), xml)
    if not count:
        raise ValueError("The sitemap needs a dated homepage entry")
    return xml


def main(site, saved=None):
    highlights = json.loads((ROOT / "docs/releases/highlights.json").read_text())
    entries = json.loads((ROOT / "app/src/main/assets/changelog.json").read_text())
    changelog = {e["version"]: e for e in entries}
    rows, stars = load_releases(saved)

    known = languages(site)
    for name in PAGES:
        english = (site / name).read_text()
        folders = {None: ENGLISH, **({"en": ENGLISH} if name == "index.html" else {}), **{language.code: language for language in known}}
        for code, language in folders.items():
            page = english if language is ENGLISH else language.page(english)
            page = publish(render(page, rows, highlights, changelog, stars, language), name, code, known)
            (site / (code or "")).mkdir(exist_ok=True)
            (site / (code or "") / name).write_text(page)
    pages = site / "sitemap.xml"
    pages.write_text(sitemap(pages.read_text(), rows))

    sources = [path.read_text() for path in site.glob("*.js")]
    missing = []
    for language in known:
        for text in language.check_scripts(sources):
            if text in Path(__file__).read_text():
                continue
            print(f"site-releases: {language.code} has a text nothing uses: {text!r}", file=sys.stderr)
        missing += [f"{language.code} has no text for {text!r}" for text in language.missing]
    shutil.rmtree(site / "languages")
    for line in missing:
        print("site-releases:", line, file=sys.stderr)
    # The live site goes up with the English text in its place. At home it has to be fixed first.
    if missing and not os.environ.get("CI"):
        sys.exit("site-releases: add the texts above in site/languages/")


if __name__ == "__main__":
    main(Path(sys.argv[1]), *sys.argv[2:3])
