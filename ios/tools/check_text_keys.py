#!/usr/bin/env python3
"""Every text key used by the app (tr("…")) exists in Italian and English (like TextKeysTest of Android).
Run from ios/: python3 tools/check_text_keys.py"""
import pathlib
import re
import sys

root = pathlib.Path(__file__).resolve().parents[1]
catalogs = "".join(p.read_text(encoding="utf-8") for p in (root / "NoxCore/Sources/NoxCore/I18n").glob("*Strings.swift"))
used = set()
for source in (root / "NoxApp").rglob("*.swift"):
    used |= set(re.findall(r'\btr\("([A-Za-z0-9]+)"', source.read_text(encoding="utf-8")))
missing = []
for key in sorted(used):
    if len(re.findall(r'"%s":' % re.escape(key), catalogs)) < 2:
        missing.append(key)
if missing:
    print("Text keys missing in one of the languages:", ", ".join(missing))
    sys.exit(1)
print(f"{len(used)} text keys, all in Italian and English")
