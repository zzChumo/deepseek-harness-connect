#!/usr/bin/env python3
"""Generate the desktop resource layer from the Android res tree.

The Windows port must use the project's *own* strings, fonts and icons rather than a
re-typed copy, so this script reads `app/src/main/res` and emits:

  desktop/src/main/kotlin/com/labteto/dshmobile/R.kt
      the `R.string.*` / `R.plurals.*` / `R.font.*` / `R.drawable.*` ids the UI sources
      already reference (generated, never hand-edited);
  desktop/src/main/kotlin/com/labteto/dshmobile/desktop/res/DshResourceTables.kt
      id -> name / file tables used by the desktop resource loaders;
  desktop/src/main/resources/dsh-res/strings.json
      every string (all 11 locales, default = `values/`) plus every plural group;
  desktop/src/main/resources/dsh-res/font/*.ttf
      the seven Geist faces from res/font;
  desktop/src/main/resources/dsh-res/drawable/*.png
      bitmaps from res/drawable-nodpi (the mascot mark).

Run it from anywhere:  python3 desktop/tools/gen_desktop_res.py
"""
import json
import os
import re
import shutil
import sys
import xml.etree.ElementTree as ET

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
RES = os.path.join(ROOT, "app", "src", "main", "res")
# Upstream 0.20.0 moved the Geist fonts (and the mascot drawable's Compose-Resources twin) into
# :sharedUi; the Android res tree no longer has a font/ directory, so the desktop resources are
# generated from there as a fallback.
SHARED_RES = os.path.join(ROOT, "sharedUi", "src", "commonMain", "composeResources")
KT_OUT = os.path.join(ROOT, "desktop", "src", "main", "kotlin")
RES_OUT = os.path.join(ROOT, "desktop", "src", "main", "resources", "dsh-res")

# values/ -> en, values-ar -> ar, values-zh-rCN -> zh-CN
def locale_of(dirname):
    if dirname == "values":
        return "en"
    tag = dirname[len("values-"):]
    return tag.replace("-r", "-")

LOCALES = {}
for entry in sorted(os.listdir(RES)):
    full = os.path.join(RES, entry)
    if not os.path.isdir(full) or not entry.startswith("values"):
        continue
    if entry == "values-night":
        continue
    LOCALES[locale_of(entry)] = full

def unescape(s):
    out = []
    i = 0
    while i < len(s):
        c = s[i]
        if c == "\\" and i + 1 < len(s):
            n = s[i + 1]
            if n in ("'", '"', "\\"):
                out.append(n)
                i += 2
                continue
            if n == "n":
                out.append("\n")
                i += 2
                continue
            if n == "t":
                out.append("\t")
                i += 2
                continue
            if n == "u" and i + 5 < len(s):
                try:
                    out.append(chr(int(s[i + 2:i + 6], 16)))
                    i += 6
                    continue
                except ValueError:
                    pass
            out.append(n)
            i += 2
            continue
        out.append(c)
        i += 1
    s = "".join(out)
    # A leading+trailing quote pair in values/ means "keep the whitespace as written".
    if len(s) >= 2 and s[0] == '"' and s[-1] == '"':
        s = s[1:-1]
    return s

def text_of(elem):
    return unescape("".join(elem.itertext()))

strings = {}   # locale -> name -> value
plurals = {}   # locale -> name -> quantity -> value
for loc, path in LOCALES.items():
    strings.setdefault(loc, {})
    plurals.setdefault(loc, {})
    for name in sorted(os.listdir(path)):
        if not name.endswith(".xml"):
            continue
        try:
            tree = ET.parse(os.path.join(path, name))
        except ET.ParseError as exc:
            print(f"skip unparseable {path}/{name}: {exc}", file=sys.stderr)
            continue
        for elem in tree.getroot():
            tag = elem.tag.split("}")[-1]
            if tag == "string" and elem.get("name"):
                strings[loc][elem.get("name")] = text_of(elem)
            elif tag == "plurals" and elem.get("name"):
                items = {}
                for item in elem:
                    if item.tag.split("}")[-1] != "item":
                        continue
                    q = item.get("quantity")
                    if q:
                        items[q] = text_of(item)
                plurals[loc][elem.get("name")] = items

all_strings = sorted({n for m in strings.values() for n in m})
all_plurals = sorted({n for m in plurals.values() for n in m})

fonts_dir = os.path.join(RES, "font")
if not os.path.isdir(fonts_dir) or not os.listdir(fonts_dir):
    fonts_dir = os.path.join(SHARED_RES, "font")
font_files = sorted(f for f in os.listdir(fonts_dir) if f.endswith(".ttf")) if os.path.isdir(fonts_dir) else []
font_names = [os.path.splitext(f)[0] for f in font_files]

images = []
for sub in ("drawable-nodpi", "drawable"):
    d = os.path.join(RES, sub)
    if not os.path.isdir(d):
        continue
    for f in sorted(os.listdir(d)):
        if f.endswith((".png", ".jpg", ".jpeg", ".webp")):
            images.append((sub, f, os.path.splitext(f)[0]))
drawable_names = sorted({name for _, _, name in images} | {"ic_notification_whale", "ic_launcher_foreground"})

SID = {n: 1000 + i for i, n in enumerate(all_strings)}
PID = {n: 2000 + i for i, n in enumerate(all_plurals)}
FID = {n: 3000 + i for i, n in enumerate(font_names)}
DID = {n: 4000 + i for i, n in enumerate(drawable_names)}

def kotlin_map(name, mapping):
    body = ",\n".join(f'        {k} to "{v}"' for k, v in mapping.items())
    return f"internal val {name}: Map<Int, String> = mapOf(\n{body}\n    )\n"

os.makedirs(os.path.join(KT_OUT, "com", "labteto", "dshmobile", "desktop", "res"), exist_ok=True)
os.makedirs(os.path.join(KT_OUT, "com", "labteto", "dshmobile"), exist_ok=True)
os.makedirs(os.path.join(RES_OUT, "font"), exist_ok=True)
os.makedirs(os.path.join(RES_OUT, "drawable"), exist_ok=True)

# R.kt
r_lines = ["package com.labteto.dshmobile",
           "",
           "/**",
           " * Generated by desktop/tools/gen_desktop_res.py from app/src/main/res.",
           " * Do not edit by hand: rerun the generator when Android resources change.",
           " */",
           "public object R {"]
for kind, mapping in (("string", SID), ("plurals", PID), ("font", FID), ("drawable", DID)):
    r_lines.append(f"    public object {kind} {{")
    for n, i in mapping.items():
        r_lines.append(f"        public const val {n}: Int = {i}")
    r_lines.append("    }")
r_lines.append("}")
with open(os.path.join(KT_OUT, "com", "labteto", "dshmobile", "R.kt"), "w", encoding="utf-8") as f:
    f.write("\n".join(r_lines) + "\n")

# DshResourceTables.kt
tables = ["package com.labteto.dshmobile.desktop.res",
          "",
          "/**",
          " * Generated by desktop/tools/gen_desktop_res.py. Maps the generated R ids back to the",
          " * resource names/files that live under desktop/src/main/resources/dsh-res.",
          " */"]
tables.append(kotlin_map("stringIds", {SID[n]: n for n in all_strings}))
tables.append(kotlin_map("pluralIds", {PID[n]: n for n in all_plurals}))
tables.append(kotlin_map("fontFiles", {FID[n]: f"font/{n}.ttf" for n in font_names}))
tables.append(kotlin_map("imageFiles", {DID[name]: f"drawable/{fname}" for _, fname, name in images}))
with open(os.path.join(KT_OUT, "com", "labteto", "dshmobile", "desktop", "res", "DshResourceTables.kt"),
          "w", encoding="utf-8") as f:
    f.write("\n".join(tables) + "\n")

# strings.json: ids as strings so it is a plain JSON map
payload = {"strings": {}, "plurals": {}}
all_locales = sorted(set(strings) | set(plurals))
for loc in all_locales:
    sm = {str(SID[n]): v for n, v in strings.get(loc, {}).items() if n in SID}
    pm = {str(PID[n]): q for n, q in plurals.get(loc, {}).items() if n in PID}
    if sm:
        payload["strings"][loc] = sm
    if pm:
        payload["plurals"][loc] = pm
with open(os.path.join(RES_OUT, "strings.json"), "w", encoding="utf-8") as f:
    json.dump(payload, f, ensure_ascii=False, separators=(",", ":"))
    f.write("\n")

for sub, fname, name in images:
    shutil.copyfile(os.path.join(RES, sub, fname), os.path.join(RES_OUT, "drawable", fname))
for fname in font_files:
    shutil.copyfile(os.path.join(fonts_dir, fname), os.path.join(RES_OUT, "font", fname))

print(f"locales      : {len(all_locales)} -> {', '.join(all_locales)}")
print(f"strings      : {len(SID)}")
print(f"plurals      : {len(PID)}")
print(f"fonts        : {len(FID)}")
print(f"drawables    : {len(DID)} (bitmaps copied: {len(images)})")
print(f"strings.json : {os.path.getsize(os.path.join(RES_OUT, 'strings.json'))} bytes")
