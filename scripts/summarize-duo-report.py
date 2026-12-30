#!/usr/bin/env python3
"""Summarize a Voimathor problem report (.txt) for fast remote triage."""

from __future__ import annotations

import re
import sys
from pathlib import Path


def parse_sections(text: str) -> tuple[list[str], dict[str, list[str]]]:
    header: list[str] = []
    sections: dict[str, list[str]] = {}
    current: str | None = None
    for raw in text.splitlines():
        m = re.match(r"^-{4,}\s+(.+?)\s+-{4,}$", raw.strip())
        if m:
            current = m.group(1)
            sections.setdefault(current, [])
            continue
        if raw.startswith("========"):
            current = None
            continue
        if current is None:
            header.append(raw)
        else:
            sections[current].append(raw)
    return header, sections


def summarize(text: str) -> str:
    header, sections = parse_sections(text)
    out: list[str] = []

    meta_keys = (
        "Problem area:",
        "Expected:",
        "Device profile:",
        "Recording:",
        "App version:",
        "Model:",
        "SoC:",
        "Android:",
        "Build fingerprint:",
    )
    out.append("=== SUMMARY ===")
    for line in header:
        if any(line.startswith(k) for k in meta_keys):
            out.append(line)

    # Self-check
    checks = sections.get("Self-check", [])
    works = [c for c in checks if c.startswith("[WORKS]")]
    refused = [c for c in checks if c.startswith("[REFUSED]")]
    missing = [c for c in checks if c.startswith("[MISSING]")]
    out.append(f"\n=== SELF-CHECK ({len(works)} works, {len(refused)} refused, {len(missing)} missing) ===")
    for line in refused + missing:
        out.append("  " + line)
    if not refused and not missing and works:
        out.append("  All checks passed.")

    # Focus & windows
    focus = sections.get("Focus and windows (now)", [])
    if focus:
        out.append("\n=== FOCUS & WINDOWS ===")
        for line in focus[:12]:
            out.append("  " + line)

    # Root calls (highlight failures or slow calls >= 500ms)
    roots = sections.get("Root calls", [])
    bad_roots = [r for r in roots if "[OK " not in r and r != "None recorded"]
    slow_roots = []
    for r in roots:
        m = re.search(r"\[OK (\d+)ms\]", r)
        if m and int(m.group(1)) >= 500:
            slow_roots.append(r)
    out.append(f"\n=== ROOT CALLS ({len(roots)} logged, {len(bad_roots)} non-OK, {len(slow_roots)} slow >=500ms) ===")
    for line in (bad_roots + slow_roots)[-15:]:
        out.append("  " + line)

    # Exceptions & crashes
    exs = [e for e in sections.get("Non-fatal exceptions", []) if e and e != "None recorded"]
    crashes = [c for c in sections.get("Recent crashes", []) if c and c != "None saved"]
    if exs or crashes:
        out.append(f"\n=== EXCEPTIONS ({len(exs)}) & CRASHES ===")
        for line in exs[-10:]:
            out.append("  " + line)
        for line in crashes[:12]:
            out.append("  " + line)

    # Frame times
    frames = sections.get("Panel frame times", [])
    if frames:
        out.append("\n=== PANEL FRAMES ===")
        for line in frames:
            out.append("  " + line)

    # Buttons & lid
    buttons = [b for b in sections.get("Console button events", []) if b and b != "None recorded"]
    lids = [l for l in sections.get("Lid events", []) if l and l != "None recorded"]
    if buttons:
        out.append(f"\n=== CONSOLE BUTTONS (last {min(len(buttons), 12)} of {len(buttons)}) ===")
        for line in buttons[-12:]:
            out.append("  " + line)
    if lids:
        out.append(f"\n=== LID EVENTS ({len(lids)}) ===")
        for line in lids[-8:]:
            out.append("  " + line)

    # Recent events
    events = [e for e in sections.get("Recent events", []) if e and not e.startswith("None since")]
    if events:
        out.append(f"\n=== RECENT EVENTS (last {min(len(events), 15)} of {len(events)}) ===")
        for line in events[-15:]:
            out.append("  " + line)

    return "\n".join(out) + "\n"


def main(argv: list[str]) -> int:
    if len(argv) < 2:
        print("Usage: summarize-duo-report.py <report.txt | ->", file=sys.stderr)
        return 2
    src = argv[1]
    text = sys.stdin.read() if src == "-" else Path(src).read_text(encoding="utf-8", errors="replace")
    sys.stdout.write(summarize(text))
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
