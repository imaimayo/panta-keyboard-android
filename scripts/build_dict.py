#!/usr/bin/env python3
"""Compile SKK-JISYO.ML (GPL-2.0, skk-dev/dict) into a compact UTF-8 gzipped asset for Panta Keyboard.

Format (one entry per line, UTF-8, gzipped):
  N\t<reading>\t<cand1>|<cand2>|...          (okuri-nasi: nouns, compounds, adverbs, katakana)
  V\t<stem>\t<tag>\t<cand1>|<cand2>|...      (okuri-ari: verbs/adjectives; tag is SKK okuri char,
                                              or 'I' for ichidan verb, 'A' for i-adjective)
"""

import gzip
import os
import re
import sys
import urllib.request

SKK_URL = "https://raw.githubusercontent.com/skk-dev/dict/master/SKK-JISYO.ML"
OUT_PATH = os.path.join(os.path.dirname(os.path.dirname(__file__)), "app", "src", "main", "assets", "ja_dict.gz")

E_I_ROWS = set("いきしちにひみりぎじぢびぴえけせてねへめれげぜでべぺ")
OKURI_DROP = set("aiueokgsztdnhbpmrwyj")
HIRAGANA_RE = re.compile(r"^[ぁ-んー]+$")


def clean_candidates(raw_cands: str, limit: int = 8) -> list[str]:
    out = []
    seen = set()
    for part in raw_cands.strip().strip("/").split("/"):
        if not part:
            continue
        # Strip SKK annotation (;...)
        cand = part.split(";", 1)[0].strip()
        if not cand:
            continue
        # Skip Lisp expressions and numeric templates
        if cand.startswith("(") or "#" in cand:
            continue
        # Skip weird control/ascii-only duplicates
        if cand not in seen:
            seen.add(cand)
            out.append(cand)
            if len(out) >= limit:
                break
    return out


def classify_okuri_tag(stem: str, tag: str, cands: list[str]) -> str:
    if not stem or not cands:
        return tag
    first = cands[0]
    if tag == "r":
        # Ichidan verbs in SKK store the trailing vowel-row kana inside the candidate (e.g. たべr -> 食べ)
        if stem[-1] in E_I_ROWS and first.endswith(stem[-1]):
            return "I"
        return "r"
    if tag == "i":
        # i-adjective: most 'i' entries are i-adjectives unless candidate ends with い (which is godan-wa stem or rare)
        if not first.endswith("い"):
            return "A"
    if tag == "w":
        return "u"
    return tag


def main() -> None:
    src = sys.argv[1] if len(sys.argv) > 1 else None
    if src and os.path.exists(src):
        data = open(src, "rb").read()
    else:
        print(f"Downloading {SKK_URL} ...")
        data = urllib.request.urlopen(SKK_URL, timeout=30).read()

    text = data.decode("euc_jp", errors="replace")
    in_oa = False
    in_on = False

    n_map: dict[str, list[str]] = {}
    v_map: dict[tuple[str, str], list[str]] = {}

    for line in text.splitlines():
        if "okuri-ari entries" in line:
            in_oa, in_on = True, False
            continue
        if "okuri-nasi entries" in line:
            in_oa, in_on = False, True
            continue
        if not line or line.startswith(";") or " /" not in line:
            continue

        key, raw_val = line.split(" /", 1)
        if in_on:
            # Skip prefix/suffix markers '>' '<' for clean segmentation
            if not HIRAGANA_RE.match(key):
                continue
            cands = clean_candidates(raw_val, limit=8)
            if not cands:
                continue
            # Keep single-char okuri-nasi entries only if they have real kanji/katakana (avoid noisy single kana)
            if len(key) == 1:
                cands = [c for c in cands if c != key]
                if not cands:
                    continue
            n_map.setdefault(key, [])
            for c in cands:
                if c not in n_map[key] and len(n_map[key]) < 8:
                    n_map[key].append(c)
        elif in_oa:
            if len(key) < 2 or key[-1] not in OKURI_DROP:
                continue
            stem, raw_tag = key[:-1], key[-1]
            if not HIRAGANA_RE.match(stem):
                continue
            if raw_tag not in {"k", "g", "s", "t", "n", "b", "m", "r", "u", "w", "i", "z"}:
                continue
            cands = clean_candidates(raw_val, limit=6)
            if not cands:
                continue
            tag = classify_okuri_tag(stem, raw_tag, cands)
            vkey = (stem, tag)
            v_map.setdefault(vkey, [])
            if raw_tag == "w":
                # Keep 'u' candidates ahead of 'w' candidates (e.g. かu=買 before かw=変/代)
                for c in cands:
                    if c not in v_map[vkey] and len(v_map[vkey]) < 6:
                        v_map[vkey].append(c)
            else:
                merged = list(cands)
                for c in v_map[vkey]:
                    if c not in merged and len(merged) < 6:
                        merged.append(c)
                v_map[vkey] = merged[:6]

    os.makedirs(os.path.dirname(OUT_PATH), exist_ok=True)
    lines_out = []
    for reading in sorted(n_map):
        lines_out.append(f"N\t{reading}\t{'|'.join(n_map[reading])}")
    for (stem, tag) in sorted(v_map):
        lines_out.append(f"V\t{stem}\t{tag}\t{'|'.join(v_map[(stem, tag)])}")

    payload = ("\n".join(lines_out) + "\n").encode("utf-8")
    with gzip.open(OUT_PATH, "wb", compresslevel=9) as f:
        f.write(payload)

    gz_size = os.path.getsize(OUT_PATH)
    print(f"Wrote {OUT_PATH}")
    print(f"  N entries (nouns/compounds): {len(n_map)}")
    print(f"  V entries (verbs/adjs):      {len(v_map)}")
    print(f"  Raw UTF-8: {len(payload) / 1024:.1f} KB, Gzip: {gz_size / 1024:.1f} KB")


if __name__ == "__main__":
    main()
