#!/usr/bin/env python3
"""Scrub one ANSI screen capture before it joins the fixture corpus.

Usage:
  scrub-screen.py CAPTURE.ansi [OUT.ansi]
  scrub-screen.py --check CAPTURE.ansi

Without OUT, the scrubbed capture goes to stdout. The summary goes to
stderr (or stdout with OUT): one line per category with a count, never
the replaced value. Categories: key, token, email, home-path, ip,
hostname, name.

Patterns, applied in this order:
  key:        PEM key header/footer lines
  token:      bearer tokens, sk- keys, GitHub tokens, AWS access key ids,
              Slack tokens, UUIDs and long hex strings
  email:      addresses and user@host strings (ssh style included)
  home-path:  /home/<user>/..., /Users/<user>/..., ~/... paths
  ip:         dotted-quad IPv4 addresses

ANSI escape sequences are held out as sentinels while the patterns run, so a
match can never swallow a colour code or leave a half sequence behind.
  hostname:   names ending .local, .lan, .internal, .intra or .home.arpa
  name:       the USER/LOGNAME environment values and any --name NAME given
  token:      remaining long letter-and-digit runs (base64-ish secrets)

--check exits 1 when a capture still matches any pattern, so a fixture
can be verified without rewriting it.
"""

import os
import re
import sys

# (category, replacement, compiled pattern) applied in order.
RULES = [
    ("key", "[key]",
     re.compile(r"-----BEGIN [A-Z ]*KEY-----.*?(?:-----END [A-Z ]*KEY-----|\Z)", re.S)),
    ("token", "[token]",
     re.compile(r"(?:Bearer\s+|sk-|ghp_|gho_|github_pat_|AKIA|xox[baprs]-)[A-Za-z0-9_.\-/+=]+")),
    ("token", "[token]",
     re.compile(r"\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\b")),
    ("token", "[token]",
     re.compile(r"\b[0-9a-fA-F]{32,}\b")),
    ("email", "[email]",
     re.compile(r"[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+(?:\.[A-Za-z]{2,})?")),
    ("home-path", "[home]",
     re.compile(r"(?:/home|/Users)/[A-Za-z0-9._\-]+(?:/[^\s\"'`:;<>\[\](){}\x00]+)*")),
    ("home-path", "[home]",
     re.compile(r"~[A-Za-z0-9._\-]*/[^\s\"'`:;<>\[\](){}\x00]+")),
    ("ip", "[ip]",
     re.compile(r"\b(?:\d{1,3}\.){3}\d{1,3}\b")),
    ("hostname", "[host]",
     re.compile(r"\b[A-Za-z0-9\-]+(?:\.[A-Za-z0-9\-]+)*\.(?:local|lan|internal|intra|home\.arpa)\b")),
    ("token", "[token]",
     re.compile(r"(?=[A-Za-z0-9+/=_\-]{40,}\b)(?=[^\n]*[0-9])(?=[^\n]*[A-Za-z])[A-Za-z0-9+/=_\-]{40,}")),
]

ANSI = re.compile(r"\x1b(?:\[[0-9;?]*[ -/]*[@-~]|\][^\x07\x1b]*(?:\x07|\x1b\\))")


def protect_ansi(text):
    """Replace each escape sequence with a sentinel; returns (text, originals)."""
    originals = []

    def swap(match):
        originals.append(match.group(0))
        return f"\x00{len(originals) - 1}\x00"

    return ANSI.sub(swap, text), originals


def restore_ansi(text, originals):
    return re.sub(
        r"\x00(\d+)\x00",
        lambda m: originals[int(m.group(1))],
        text,
    )


def scrub(text, names):
    counts = {}
    text, originals = protect_ansi(text)
    for category, replacement, pattern in RULES:
        text, n = pattern.subn(replacement, text)
        if n:
            counts[category] = counts.get(category, 0) + n
    for name in names:
        if not name:
            continue
        text, n = re.subn(r"\b" + re.escape(name) + r"\b", "[name]", text, flags=re.I)
        if n:
            counts["name"] = counts.get("name", 0) + n
    return restore_ansi(text, originals), counts


def main(argv):
    check = False
    names = []
    paths = []
    i = 0
    while i < len(argv):
        arg = argv[i]
        if arg == "--check":
            check = True
        elif arg == "--name":
            i += 1
            if i >= len(argv):
                print("scrub-screen.py: --name needs a value", file=sys.stderr)
                return 2
            names.append(argv[i])
        elif arg in ("-h", "--help"):
            print(__doc__.strip().splitlines()[0])
            return 0
        else:
            paths.append(arg)
        i += 1
    if not paths or len(paths) > 2:
        print("usage: scrub-screen.py [--check] [--name NAME] CAPTURE.ansi [OUT.ansi]", file=sys.stderr)
        return 2
    for env in ("USER", "LOGNAME"):
        value = os.environ.get(env)
        if value and value not in names:
            names.append(value)
    try:
        with open(paths[0], encoding="utf-8", errors="replace") as handle:
            text = handle.read()
    except OSError as error:
        print(f"scrub-screen.py: cannot read {paths[0]}: {error.strerror}", file=sys.stderr)
        return 2
    scrubbed, counts = scrub(text, names)
    summary = "\n".join(f"{cat}: {counts[cat]}" for cat in sorted(counts)) or "clean: 0"
    if check:
        print(summary, file=sys.stderr)
        return 1 if counts else 0
    if len(paths) == 2:
        with open(paths[1], "w", encoding="utf-8") as handle:
            handle.write(scrubbed)
        print(summary)
    else:
        sys.stdout.write(scrubbed)
        print(summary, file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
