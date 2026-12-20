#!/usr/bin/env python3
"""Android strings from a gettext catalog, generated at build time.

The catalog lives in `po/<language>/org.kryptopass.android.po`. Each entry is
one Android resource: `msgctxt` is the resource name, `msgid` its text (the
source language, Spanish today), and for another language `msgstr` its
translation. Plural resources use `msgid_plural`, `msgstr[0]` and
`msgstr[1]`, written as Android's `one` and `other` quantities.

  i18n.py extract   Read `res/values/strings.xml` once and write the catalog.
  i18n.py generate  Write `strings.xml` for every catalog into `--out`.
  i18n.py check     Fail if the catalog cannot be generated or is malformed.

Android format specifiers (`%1$s`, `%1$d`) stay as they are: they are Android's
own format, not gettext's `%1`.
"""

import argparse
import os
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DOMAIN = "org.kryptopass.android"
SOURCE_LANGUAGE = "es"
STRINGS = ROOT / "app/src/main/res/values/strings.xml"
PO_DIR = ROOT / "po"

HEADER = """\
msgid ""
msgstr ""
"Project-Id-Version: KryptoPass Android\\n"
"Language: {language}\\n"
"Content-Type: text/plain; charset=UTF-8\\n"
"Plural-Forms: nplurals=2; plural=(n != 1);\\n"

"""


def po_quote(text: str) -> str:
    return (
        text.replace("\\", "\\\\")
        .replace('"', '\\"')
        .replace("\n", "\\n")
        .replace("\t", "\\t")
    )


def po_unquote(text: str) -> str:
    return (
        text.replace("\\n", "\n")
        .replace("\\t", "\t")
        .replace('\\"', '"')
        .replace("\\\\", "\\")
    )


def read_strings(path: Path):
    tree = ET.parse(path)
    entries = []
    for child in tree.getroot():
        if child.tag == "string":
            entries.append(
                {
                    "key": child.attrib["name"],
                    "text": child.text or "",
                    "plural": None,
                }
            )
        elif child.tag == "plurals":
            items = {item.attrib["quantity"]: (item.text or "") for item in child}
            entries.append(
                {
                    "key": child.attrib["name"],
                    "text": items.get("one", ""),
                    "plural": items.get("other", ""),
                }
            )
    return entries


def write_po(path: Path, language: str, entries) -> None:
    lines = [f'# KryptoPass Android strings, source language Spanish.\n', HEADER.format(language=language)]
    for entry in entries:
        lines.append(f'msgctxt "{po_quote(entry["key"])}"\n')
        lines.append(f'msgid "{po_quote(entry["text"])}"\n')
        if entry["plural"] is not None:
            lines.append(f'msgid_plural "{po_quote(entry["plural"])}"\n')
            lines.append('msgstr[0] ""\n')
            lines.append('msgstr[1] ""\n')
        else:
            lines.append('msgstr ""\n')
        lines.append("\n")
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text("".join(lines), encoding="utf-8")


def parse_po(path: Path):
    entries = []
    current = {}
    last_key = None
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line:
            if current:
                entries.append(current)
                current = {}
                last_key = None
            continue
        if line.startswith("#"):
            continue
        match = re.match(r'^(\w+(?:\[\d+\])?)\s+"(.*)"$', line)
        if match:
            key, value = match.group(1), po_unquote(match.group(2))
            current[key] = value
            last_key = key
            continue
        continuation = re.match(r'^"(.*)"$', line)
        if continuation and last_key is not None:
            current[last_key] += po_unquote(continuation.group(1))
            continue
        raise SystemExit(f"{path}: malformed line: {line!r}")
    if current:
        entries.append(current)
    parsed = []
    for entry in entries:
        if "msgctxt" not in entry and not entry.get("msgid"):
            continue
        if "msgctxt" not in entry:
            raise SystemExit(f"{path}: entry without msgctxt (resource name)")
        parsed.append(entry)
    return parsed


def xml_escape(text: str) -> str:
    return (
        text.replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
    )


def render(entries, translated: bool) -> str:
    out = [
        "<?xml version='1.0' encoding='utf-8'?>\n<resources>\n"
    ]
    for entry in entries:
        key = entry["msgctxt"]
        if "msgid_plural" in entry:
            forms = [
                entry.get("msgstr[0]", ""),
                entry.get("msgstr[1]", ""),
            ]
            if translated and all(form for form in forms):
                one, other = forms
            else:
                one, other = entry["msgid"], entry["msgid_plural"]
            out.append(f'  <plurals name="{key}">\n')
            out.append(f'    <item quantity="one">{xml_escape(one)}</item>\n')
            out.append(f'    <item quantity="other">{xml_escape(other)}</item>\n')
            out.append("  </plurals>\n")
        else:
            value = entry.get("msgstr", "") if translated else ""
            text = value if value else entry["msgid"]
            out.append(f'  <string name="{key}">{xml_escape(text)}</string>\n')
    out.append("</resources>\n")
    return "".join(out)


def locale_qualifier(language: str) -> str:
    if language == SOURCE_LANGUAGE:
        return "values"
    parts = language.split("_")
    if len(parts) == 1:
        return f"values-{parts[0]}"
    return f"values-{parts[0]}-r{parts[1]}"


def extract() -> None:
    entries = read_strings(STRINGS)
    write_po(PO_DIR / SOURCE_LANGUAGE / f"{DOMAIN}.po", SOURCE_LANGUAGE, entries)
    print(f"{len(entries)} texts -> po/{SOURCE_LANGUAGE}/{DOMAIN}.po")


def generate(out_dir: Path, check_only: bool = False) -> None:
    catalogs = sorted(PO_DIR.glob(f"*/{DOMAIN}.po"))
    if not catalogs:
        raise SystemExit(f"no catalogs under {PO_DIR}")
    for catalog in catalogs:
        language = catalog.parent.name
        entries = parse_po(catalog)
        keys = [entry["msgctxt"] for entry in entries]
        if len(keys) != len(set(keys)):
            raise SystemExit(f"{catalog}: duplicate resource name")
        translated = language != SOURCE_LANGUAGE
        content = render(entries, translated)
        # Android rejects several invalid XML characters; let ET parse it back.
        ET.fromstring(content)
        target = out_dir / locale_qualifier(language) / "strings.xml"
        if check_only:
            if target.exists() and target.read_text(encoding="utf-8") != content:
                raise SystemExit(f"{target} is out of date")
            continue
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(content, encoding="utf-8")
        print(f"{language}: {len(entries)} texts -> {target.relative_to(out_dir)}")


def main() -> None:
    parser = argparse.ArgumentParser()
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("extract")
    gen = sub.add_parser("generate")
    gen.add_argument("--out", type=Path, default=Path("build/generated/i18n/res"))
    gen.add_argument("--check", action="store_true")
    sub.add_parser("check")
    args = parser.parse_args()
    if args.command == "extract":
        extract()
    elif args.command == "generate":
        generate(args.out, args.check)
    elif args.command == "check":
        generate(Path("build/generated/i18n/res"), check_only=True)


if __name__ == "__main__":
    main()
