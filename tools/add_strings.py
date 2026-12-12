#!/usr/bin/env python3
"""Adds or updates string resources in both languages (v1.4).

Usage:  python3 tools/add_strings.py strings.tsv
Each line of the TSV: key<TAB>Persian<TAB>English   (lines starting with # are skipped)

Persian goes to app/src/main/res/values-fa/strings.xml, English to app/src/main/res/values/strings.xml (the default
since v1.3.4). Existing keys are replaced in place, new keys are appended before </resources>. Values are escaped
for Android (& < > ' " and a leading @ / ?). tools/gen_strings.py is historical and no longer run.
"""
import html, os, re, sys

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "src", "main", "res")
FILES = {"fa": os.path.join(ROOT, "values-fa", "strings.xml"), "en": os.path.join(ROOT, "values", "strings.xml")}


def esc(v: str) -> str:
    v = html.escape(v, quote=False).replace("'", "\\'").replace('"', '\\"')
    if v.startswith("@") or v.startswith("?"):
        v = "\\" + v
    return v.replace("\n", "\\n")


def apply(path: str, rows):
    with open(path, encoding="utf-8") as f:
        text = f.read()
    for key, val in rows:
        line = f'    <string name="{key}">{esc(val)}</string>'
        pat = re.compile(r'^\s*<string name="' + re.escape(key) + r'"[^>]*>.*?</string>\s*$', re.M | re.S)
        if pat.search(text):
            text = pat.sub(lambda _m: line, text, count=1)
        else:
            text = text.replace("</resources>", line + "\n</resources>", 1)
    with open(path, "w", encoding="utf-8") as f:
        f.write(text)


def main():
    rows_fa, rows_en = [], []
    with open(sys.argv[1], encoding="utf-8") as f:
        for raw in f:
            raw = raw.rstrip("\n")
            if not raw.strip() or raw.startswith("#"):
                continue
            key, fa, en = raw.split("\t")
            rows_fa.append((key, fa))
            rows_en.append((key, en))
    apply(FILES["fa"], rows_fa)
    apply(FILES["en"], rows_en)
    print(f"{len(rows_fa)} strings written")


if __name__ == "__main__":
    main()
