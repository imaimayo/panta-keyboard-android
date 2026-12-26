#!/usr/bin/env python3
"""Compile Google Mozc OSS dictionary (BSD-3-Clause / IPAdic) into an ultra-fast,
compact binary gzipped asset (`PBD1`) with standalone-ranked costs and POS-derived
verb/adjective stems for Panta Keyboard.

Binary format (`app/src/main/assets/ja_dict.gz`, little-endian):
  - Header:
      4B magic: b"PBD1"
      u32 n_count, u32 total_cands, u32 v_count, u32 total_ventries
      u8  max_noun_len, u8 max_verb_stem_len
  - Nouns (sorted by reading in UTF-16 code-unit order):
      u32 n_key_utf8_len + bytes[n_key_utf8_len]
      u8  n_key_lens[n_count]              (UTF-16 char lengths)
      u8  n_cand_counts[n_count]           (1..20 candidates per reading)
      u32 c_surf_utf8_len + bytes[c_surf_utf8_len]
      u8  c_surf_lens[total_cands]         (UTF-16 char lengths)
      i16 c_costs[total_cands]             (standalone-ranked cost, clamped 0..32000)
      u8  c_cats[total_cands]              (ASCII: N/P/X/D/V/A/E/S/F/I)
  - Verb/Adjective stems (sorted by stem in UTF-16 code-unit order):
      u32 v_key_utf8_len + bytes[v_key_utf8_len]
      u8  v_key_lens[v_count]              (UTF-16 char lengths)
      u8  v_entry_counts[v_count]          (1..6 entries per stem)
      u32 ve_surf_utf8_len + bytes[ve_surf_utf8_len]
      u8  ve_surf_lens[total_ventries]     (UTF-16 char lengths)
      i16 ve_costs[total_ventries]
      u8  ve_tags[total_ventries]          (index into TAGS)
"""

import glob
import gzip
import os
import re
import struct
import sys
import tempfile
import urllib.request

MOZC_BASE = "https://raw.githubusercontent.com/google/mozc/master/src/data/dictionary_oss"
OUT_PATH = os.path.join(os.path.dirname(os.path.dirname(__file__)), "app", "src", "main", "assets", "ja_dict.gz")

HIRAGANA_RE = re.compile(r"^[ぁ-んー]+$")
GODAN_END = {"う": "u", "く": "k", "ぐ": "g", "す": "s", "つ": "t", "ぬ": "n", "ぶ": "b", "む": "m", "る": "r"}
TAGS = ["I", "A", "IK", "k", "g", "s", "t", "n", "b", "m", "r", "u"]
TAG_IDX = {t: i for i, t in enumerate(TAGS)}

# Un-standalone Mozc conjugation fragments skipped from the exact N lookup table
# (conjugated verb/adjective forms are generated cleanly by the inflection engine).
BAD_STANDALONE_FORMS = (
    "未然形", "未然ウ接続", "未然レル接続", "ガル接続", "文語基本形", "文語・",
    "仮定縮約", "体言接続特殊", "命令ｅ", "命令ろ", "命令ｉ", "命令ｙｏ", "仮定形",
)

MAX_COST = 7500
MAX_VERB_COST = 5800
MAX_PROPER_COST = 4200
MAX_CANDS_PER_READING = 20
MAX_ENTRIES_PER_STEM = 6


def ensure_sources(src_dir: str) -> str:
    if os.path.exists(os.path.join(src_dir, "id.def")) and os.path.exists(os.path.join(src_dir, "dictionary00.txt")):
        return src_dir
    tmp = tempfile.mkdtemp(prefix="mozc_src_")
    print(f"Downloading Mozc OSS dictionary into {tmp} ...")
    urllib.request.urlretrieve(f"{MOZC_BASE}/id.def", os.path.join(tmp, "id.def"))
    for i in range(10):
        name = f"dictionary{i:02d}.txt"
        urllib.request.urlretrieve(f"{MOZC_BASE}/{name}", os.path.join(tmp, name))
    return tmp


def utf16_len(s: str) -> int:
    return len(s.encode("utf-16-le")) // 2


def standalone_penalty(r: str, pinfo: str, pr: list[str]) -> int | None:
    major = pr[0]
    sub = pr[1] if len(pr) > 1 else ""
    sub2 = pr[2] if len(pr) > 2 else ""

    if major in ("動詞", "形容詞", "助動詞") and any(bf in pinfo for bf in BAD_STANDALONE_FORMS):
        return None

    if major == "名詞":
        if sub == "固有名詞":
            return 1700 if sub2 in ("人名", "組織", "地域") else 1100
        if sub in ("非自立", "接尾"):
            return 2400
        if sub in ("一般", "サ変接続", "形容動詞語幹", "副詞可能", "代名詞", "数", "接尾可能"):
            return 0
        return 450
    if major == "動詞":
        if sub == "非自立":
            return 2600
        if "基本形" in pinfo:
            return 0
        if "連用" in pinfo:
            return 1800
        return 1400
    if major == "形容詞":
        if sub == "非自立":
            return 2600
        if "基本形" in pinfo:
            return 0
        return 1300
    if major == "接頭詞":
        return 1600
    if major == "感動詞":
        return 1500
    if major == "助詞":
        return 150
    if major == "助動詞":
        return 1600 if len(r) >= 3 else 250
    if major in ("副詞", "接続詞", "連体詞"):
        return 0
    return 500


def cat_of(pr: list[str]) -> int:
    major = pr[0]
    sub = pr[1] if len(pr) > 1 else ""
    if major == "助詞":
        return ord("P")
    if major == "助動詞":
        return ord("X")
    if major == "副詞":
        return ord("D")
    if major == "動詞":
        return ord("V")
    if major == "形容詞":
        return ord("A")
    if major == "名詞" and sub == "固有名詞":
        return ord("E")
    if major == "名詞" and sub in ("接尾", "非自立"):
        return ord("S")
    if major == "感動詞":
        return ord("I")
    if major == "接頭詞":
        return ord("F")
    return ord("N")


def main() -> None:
    src_arg = sys.argv[1] if len(sys.argv) > 1 else "/tmp/mozc_dict"
    src_dir = ensure_sources(src_arg)

    pos: dict[str, str] = {}
    with open(os.path.join(src_dir, "id.def"), encoding="utf-8") as f:
        for line in f:
            sp = line.strip().split(" ", 1)
            if len(sp) == 2:
                pos[sp[0]] = sp[1]

    verbs: dict[str, dict[tuple[int, str], int]] = {}
    nouns: dict[str, dict[str, tuple[int, int]]] = {}
    max_n = 1
    max_v = 1

    for path in sorted(glob.glob(os.path.join(src_dir, "dictionary*.txt"))):
        with open(path, encoding="utf-8") as f:
            for line in f:
                sp = line.rstrip("\n").split("\t")
                if len(sp) < 5:
                    continue
                r, lid, rid, cost_s, surf = sp[0], sp[1], sp[2], sp[3], sp[4]
                cost = int(cost_s)
                if cost > MAX_COST or not HIRAGANA_RE.match(r) or len(r) > 14 or not surf:
                    continue
                s_u16 = utf16_len(surf)
                if s_u16 == 0 or s_u16 > 200:
                    continue

                pinfo = pos.get(lid, "")
                pr = pinfo.split(",")
                major = pr[0]
                sub = pr[1] if len(pr) > 1 else ""
                rinfo = pos.get(rid, "").split(",")

                # Skip fused noun+particle junk phrases
                if major == "名詞" and rinfo[0] in ("助詞", "助動詞") and cost > 4200:
                    continue
                if major == "名詞" and sub == "固有名詞" and cost > MAX_PROPER_COST:
                    continue

                # Extract conjugated verb & i-adjective stems from base form (基本形)
                if cost <= MAX_VERB_COST and major == "動詞" and sub == "自立" and len(r) >= 2 and len(surf) >= 2 and "基本形" in pinfo and lid == rid:
                    if "一段" in pinfo and r.endswith("る") and surf.endswith("る"):
                        stem, tag, cstem = r[:-1], "I", surf[:-1]
                        if len(stem) <= 10 and utf16_len(cstem) <= 200:
                            d = verbs.setdefault(stem, {})
                            key = (TAG_IDX[tag], cstem)
                            if key not in d or cost < d[key]:
                                d[key] = cost
                            if len(stem) > max_v:
                                max_v = len(stem)
                    elif "五段" in pinfo and r[-1] in GODAN_END and surf[-1] == r[-1]:
                        stem, tag, cstem = r[:-1], GODAN_END[r[-1]], surf[:-1]
                        if stem == "い" and surf == "行く":
                            tag = "IK"
                        if len(stem) <= 10 and utf16_len(cstem) <= 200:
                            d = verbs.setdefault(stem, {})
                            key = (TAG_IDX[tag], cstem)
                            if key not in d or cost < d[key]:
                                d[key] = cost
                            if len(stem) > max_v:
                                max_v = len(stem)
                elif cost <= MAX_VERB_COST and major == "形容詞" and sub == "自立" and len(r) >= 2 and len(surf) >= 2 and "基本形" in pinfo and r.endswith("い") and surf.endswith("い"):
                    stem, tag, cstem = r[:-1], "A", surf[:-1]
                    if len(stem) <= 10 and utf16_len(cstem) <= 200:
                        d = verbs.setdefault(stem, {})
                        key = (TAG_IDX[tag], cstem)
                        if key not in d or cost < d[key]:
                            d[key] = cost
                        if len(stem) > max_v:
                            max_v = len(stem)

                # Filter noisy single-char entries while preserving everyday single-kanji nouns
                if len(r) == 1 and major not in ("名詞", "助詞", "助動詞", "動詞", "形容詞"):
                    continue
                if len(r) == 1 and major == "名詞" and sub != "一般" and cost > 3600:
                    continue

                pen = standalone_penalty(r, pinfo, pr)
                if pen is None:
                    continue

                rank_cost = cost + pen
                # Mild preference for kanji/katakana over raw hiragana when both exist
                if surf == r and major not in ("助詞", "助動詞", "副詞", "接続詞", "連体詞", "感動詞"):
                    rank_cost += 1200
                rank_cost = max(0, min(32000, rank_cost))

                cat = cat_of(pr)
                d = nouns.setdefault(r, {})
                prev = d.get(surf)
                if prev is None or rank_cost < prev[0]:
                    d[surf] = (rank_cost, cat)
                if len(r) > max_n:
                    max_n = len(r)

    # Sort keys in exact UTF-16 code-unit order (identical to Java/Kotlin Char ordering)
    n_keys = sorted(nouns.keys())
    v_keys = sorted(verbs.keys())

    n_key_bytes = bytearray()
    n_key_lens = bytearray()
    n_cand_counts = bytearray()
    c_surf_bytes = bytearray()
    c_surf_lens = bytearray()
    c_costs = bytearray()
    c_cats = bytearray()
    total_cands = 0

    for r in n_keys:
        items = sorted(nouns[r].items(), key=lambda x: x[1][0])[:MAX_CANDS_PER_READING]
        n_key_bytes.extend(r.encode("utf-8"))
        n_key_lens.append(utf16_len(r))
        n_cand_counts.append(len(items))
        for surf, (rcost, cat) in items:
            c_surf_bytes.extend(surf.encode("utf-8"))
            c_surf_lens.append(utf16_len(surf))
            c_costs.extend(struct.pack("<h", rcost))
            c_cats.append(cat)
            total_cands += 1

    v_key_bytes = bytearray()
    v_key_lens = bytearray()
    v_entry_counts = bytearray()
    ve_surf_bytes = bytearray()
    ve_surf_lens = bytearray()
    ve_costs = bytearray()
    ve_tags = bytearray()
    total_ve = 0

    for stem in v_keys:
        items = sorted(verbs[stem].items(), key=lambda x: x[1])[:MAX_ENTRIES_PER_STEM]
        v_key_bytes.extend(stem.encode("utf-8"))
        v_key_lens.append(utf16_len(stem))
        v_entry_counts.append(len(items))
        for (tag_i, cstem), vcost in items:
            ve_surf_bytes.extend(cstem.encode("utf-8"))
            ve_surf_lens.append(utf16_len(cstem))
            ve_costs.extend(struct.pack("<h", max(0, min(32000, vcost))))
            ve_tags.append(tag_i)
            total_ve += 1

    blob = bytearray()
    blob.extend(b"PBD1")
    blob.extend(struct.pack("<IIIIBB", len(n_keys), total_cands, len(v_keys), total_ve, min(14, max_n), min(10, max_v)))

    blob.extend(struct.pack("<I", len(n_key_bytes)))
    blob.extend(n_key_bytes)
    blob.extend(n_key_lens)
    blob.extend(n_cand_counts)
    blob.extend(struct.pack("<I", len(c_surf_bytes)))
    blob.extend(c_surf_bytes)
    blob.extend(c_surf_lens)
    blob.extend(c_costs)
    blob.extend(c_cats)

    blob.extend(struct.pack("<I", len(v_key_bytes)))
    blob.extend(v_key_bytes)
    blob.extend(v_key_lens)
    blob.extend(v_entry_counts)
    blob.extend(struct.pack("<I", len(ve_surf_bytes)))
    blob.extend(ve_surf_bytes)
    blob.extend(ve_surf_lens)
    blob.extend(ve_costs)
    blob.extend(ve_tags)

    os.makedirs(os.path.dirname(OUT_PATH), exist_ok=True)
    with gzip.open(OUT_PATH, "wb", compresslevel=9) as f:
        f.write(blob)

    gz_size = os.path.getsize(OUT_PATH)
    print(f"Wrote {OUT_PATH} (PBD1)")
    print(f"  N readings: {len(n_keys)} ({total_cands} candidates)")
    print(f"  V stems:    {len(v_keys)} ({total_ve} entries)")
    print(f"  Raw binary: {len(blob) / 1024:.1f} KB, Gzip: {gz_size / 1024:.1f} KB")


if __name__ == "__main__":
    main()
