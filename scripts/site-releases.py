"""Render both downloads, every published change since Stable and the homepage's sitemap date into the static site."""

import json
import os
import re
import sys
from datetime import datetime
from html import escape
from pathlib import Path
from urllib.request import Request, urlopen

ROOT = Path(__file__).resolve().parents[1]
REPO = "azijnwater/Voimathor"
BASE = f"https://github.com/{REPO}/releases"


def github(path=""):
    headers = {"User-Agent": "Voimathor-site"}
    if token := os.getenv("SITE_GITHUB_TOKEN"):
        headers["Authorization"] = f"Bearer {token}"
    with urlopen(Request(f"https://api.github.com/repos/{REPO}{path}", headers=headers), timeout=20) as response:
        return json.load(response)


def published():
    page = 1
    while True:
        rows = github(f"/releases?per_page=100&page={page}")
        yield from rows
        if len(rows) < 100:
            return
        page += 1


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


def date(row):
    stamp = row["published_at"]
    day = datetime.strptime(stamp[:10], "%Y-%m-%d")
    return f'<time datetime="{escape(stamp)}">{day:%b} {day.day}, {day.year}</time>'


def highlight(highlights, version):
    entry = highlights.get(version, "")
    return entry if isinstance(entry, str) else entry["summary"]


def download(row, name, highlights):
    tag = row["tag_name"]
    version = tag[1:]
    apk = f"Voimathor-{version}.apk"
    if not any(a["name"] == apk and a["state"] == "uploaded" for a in row["assets"]):
        raise ValueError(f"{tag} has no uploaded {apk}")
    return f'''
        <p class="stamp">{version} · {date(row)}</p>
        <p>{escape(highlight(highlights, version))}</p>
        <a class="download" href="{BASE}/download/{tag}/{apk}"><svg class="icon" aria-hidden="true"><use href="#arrow"/></svg>Download {name}</a>
        <a class="notes" href="{BASE}/tag/{tag}">Release notes</a>
    '''


def changes(stable, newer, highlights, changelog):
    if not newer:
        return '<p>Everything from the last nightlies is in Stable now.</p>'
    groups = []
    count = 0
    for row in newer:
        version = row["tag_name"][1:]
        entry = changelog[version]
        if not entry.get("nightly"):
            raise ValueError(f"Mark {version} as a nightly in changelog.json")
        copy = highlights.get(version, {})
        sections = []
        for title in ("New", "Settings", "Changes", "Fixes"):
            items = entry.get(title, [])
            if items:
                count += len(items)
                notes = copy.get(title) if isinstance(copy, dict) else None
                if not notes or len(notes) != len(items):
                    notes = [item["text"] for item in items]
                lines = "".join(f'<li>{escape(note)}</li>' for note in notes)
                sections.append(f"<h4>{title}</h4><ul>{lines}</ul>")
        if not sections:
            raise ValueError(f"Missing changes for {version}")
        summary = escape(highlight(highlights, version) or "See what changed")
        groups.append(f'''
          <details>
            <summary><span>Nightly {version} {date(row)}</span>{summary}</summary>
            {''.join(sections)}
          </details>''')
    label = "change" if count == 1 else "changes"
    return f'''<div class="history"><h3>What’s new in Nightly?</h3>
        <p>{count} {label} since Stable {stable["tag_name"][1:]}</p>
        <img src="art/constellation.svg" width="300" height="164" alt=""></div>
        <div class="timeline">{"".join(groups)}</div>'''


def star_count(stars):
    """Empty when the page is built offline from a saved release list, which has no stars."""
    if stars is None:
        return ""
    return (f'<a class="stars" href="https://github.com/{REPO}"><img src="art/star.svg" width="48" height="48" alt="">'
            f'<span><b>{stars:,}</b> GitHub star{"" if stars == 1 else "s"}</span></a>')


def render(template, rows, highlights, changelog, stars=None):
    stable, newer = channels(rows)
    nightly = download(newer[0], "Nightly", highlights) if newer else f'''
        <p class="stamp">Up to date with Stable</p>
        <p>There’s nothing newer to try yet. Install Stable and choose Nightly in System → Updates to get the next one.</p>
        <a class="download" href="#stable">Go to Stable</a>'''
    return (template.replace("<!-- stable version -->", stable["tag_name"][1:])
            .replace("<!-- stars -->", star_count(stars))
            .replace("<!-- stable -->", download(stable, "Stable", highlights))
            .replace("<!-- nightly -->", nightly)
            .replace("<!-- changes -->", changes(stable, newer, highlights, changelog)))


def sitemap(xml, rows):
    """The homepage changes with each release, so its date is the newer of the one in the file and the last release."""
    stable, newer = channels(rows)
    released = max(row["published_at"][:10] for row in [stable, *newer])
    home = r"(<loc>https://voimathor\.app/</loc>\s*<lastmod>)([\d-]+)"
    xml, count = re.subn(home, lambda m: m[1] + max(m[2], released), xml)
    if count != 1:
        raise ValueError("The sitemap needs one dated homepage entry")
    return xml


if __name__ == "__main__":
    site = Path(sys.argv[1])
    index = site / "index.html"
    highlights = json.loads((ROOT / "docs/releases/highlights.json").read_text())
    entries = json.loads((ROOT / "app/src/main/assets/changelog.json").read_text())
    offline = len(sys.argv) > 2
    rows = json.loads(Path(sys.argv[2]).read_text()) if offline else list(published())
    stars = None if offline else github()["stargazers_count"]
    index.write_text(render(index.read_text(), rows, highlights, {e["version"]: e for e in entries}, stars))
    pages = site / "sitemap.xml"
    pages.write_text(sitemap(pages.read_text(), rows))
