#!/usr/bin/env python3
"""Compile Google Mozc OSS dictionary (BSD-3-Clause / IPAdic) into a compact UTF-8 gzipped asset
with real trained word costs and POS-derived verb/adjective stems for Panta Keyboard.

Output format (UTF-8, gzipped, one entry per line):
  N\t<reading>\t<cost>:<cat>:<surface>|...   (sorted lowest cost first, max 6 surfaces)
  V\t<stem>\t<tag>\t<cost>:<cand_stem>|...   (tag: I/A/IK/k/g/s/t/n/b/m/r/u)

Category codes:
  N = noun/other   P = particle   X = auxiliary   D = adverb
  V = verb         A = adjective  I = interj      E = proper noun
  S = suffix       F = prefix
"""

import glob
import gzip
import os
import re
import sys
import tempfile
import urllib.request

MOZC_BASE = "https://raw.githubusercontent.com/google/mozc/master/src/data/dictionary_oss"
OUT_PATH = os.path.join(os.path.dirname(os.path.dirname(__file__)), "app", "src", "main", "assets", "ja_dict.gz")

HIRAGANA_RE = re.compile(r"^[ぁ-んー]+$")
GODAN_END = {"う": "u", "く": "k", "ぐ": "g", "す": "s", "つ": "t", "ぬ": "n", "ぶ": "b", "む": "m", "る": "r"}
MAX_COST = 5700
MAX_PROPER_COST = 4300
MAX_SINGLE_NOUN_COST = 3600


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


def main() -> None:
    src_arg = sys.argv[1] if len(sys.argv) > 1 else "/tmp/mozc_dict"
    src_dir = ensure_sources(src_arg)

    pos: dict[str, str] = {}
    with open(os.path.join(src_dir, "id.def"), encoding="utf-8") as f:
        for line in f:
            sp = line.strip().split(" ", 1)
            if len(sp) == 2:
                pos[sp[0]] = sp[1]

    verbs: dict[tuple[str, str], dict[str, int]] = {}
    nouns: dict[str, dict[str, tuple[int, str]]] = {}

    for path in sorted(glob.glob(os.path.join(src_dir, "dictionary*.txt"))):
        with open(path, encoding="utf-8") as f:
            for line in f:
                sp = line.rstrip("\n").split("\t")
                if len(sp) < 5:
                    continue
                r, lid, rid, cost_s, surf = sp[0], sp[1], sp[2], sp[3], sp[4]
                cost = int(cost_s)
                if cost > MAX_COST or not HIRAGANA_RE.match(r) or len(r) > 14:
                    continue
                # Skip noisy entries containing delimiter chars used by our asset format
                if "|" in surf or "\t" in surf or ":" in surf:
                    continue

                pinfo = pos.get(lid, "")
                pr = pinfo.split(",")
                major = pr[0]
                sub = pr[1] if len(pr) > 1 else ""
                rinfo = pos.get(rid, "").split(",")

                # Skip fused noun+particle junk phrases (e.g. アイアンと)
                if major == "名詞" and rinfo[0] in ("助詞", "助動詞") and cost > 4300:
                    continue
                if major == "名詞" and sub == "固有名詞" and cost > MAX_PROPER_COST:
                    continue

                # Extract conjugated verb & i-adjective stems from base form (基本形)
                if major == "動詞" and sub == "自立" and len(r) >= 2 and len(surf) >= 2 and "基本形" in pinfo and lid == rid:
                    if "一段" in pinfo and r.endswith("る") and surf.endswith("る"):
                        stem, tag, cstem = r[:-1], "I", surf[:-1]
                        d = verbs.setdefault((stem, tag), {})
                        if cstem not in d or cost < d[cstem]:
                            d[cstem] = cost
                    elif "五段" in pinfo and r[-1] in GODAN_END and surf[-1] == r[-1]:
                        stem, tag, cstem = r[:-1], GODAN_END[r[-1]], surf[:-1]
                        if stem == "い" and surf == "行く":
                            tag = "IK"
                        d = verbs.setdefault((stem, tag), {})
                        if cstem not in d or cost < d[cstem]:
                            d[cstem] = cost
                elif major == "形容詞" and sub == "自立" and len(r) >= 2 and len(surf) >= 2 and "基本形" in pinfo and r.endswith("い") and surf.endswith("い"):
                    stem, tag, cstem = r[:-1], "A", surf[:-1]
                    d = verbs.setdefault((stem, tag), {})
                    if cstem not in d or cost < d[cstem]:
                        d[cstem] = cost

                # Skip noisy single-char entries
                if len(r) == 1 and major not in ("名詞", "助詞", "助動詞", "動詞", "形容詞"):
                    continue
                if len(r) == 1 and major == "名詞" and cost > MAX_SINGLE_NOUN_COST:
                    continue

                if major == "助詞":
                    cat = "P"
                elif major == "助動詞":
                    cat = "X"
                elif major == "副詞":
                    cat = "D"
                elif major == "動詞":
                    cat = "V"
                elif major == "形容詞":
                    cat = "A"
                elif major == "名詞" and sub == "固有名詞":
                    cat = "E"
                elif major == "名詞" and sub in ("接尾", "非自立"):
                    cat = "S"
                elif major == "感動詞":
                    cat = "I"
                elif major == "接頭詞":
                    cat = "F"
                else:
                    cat = "N"

                d = nouns.setdefault(r, {})
                prev = d.get(surf)
                if prev is None or cost < prev[0]:
                    d[surf] = (cost, cat)

    lines_out: list[str] = []
    for r in sorted(nouns):
        items = sorted(nouns[r].items(), key=lambda x: x[1][0])[:6]
        encoded = "|".join(f"{c}:{t}:{s}" for s, (c, t) in items)
        lines_out.append(f"N\t{r}\t{encoded}")

    for (stem, tag) in sorted(verbs):
        items = sorted(verbs[(stem, tag)].items(), key=lambda x: x[1])[:4]
        encoded = "|".join(f"{c}:{s}" for s, c in items)
        lines_out.append(f"V\t{stem}\t{tag}\t{encoded}")

    os.makedirs(os.path.dirname(OUT_PATH), exist_ok=True)
    payload = ("\n".join(lines_out) + "\n").encode("utf-8")
    with gzip.open(OUT_PATH, "wb", compresslevel=9) as f:
        f.write(payload)

    gz_size = os.path.getsize(OUT_PATH)
    print(f"Wrote {OUT_PATH}")
    print(f"  N readings: {len(nouns)}")
    print(f"  V stems:    {len(verbs)}")
    print(f"  Raw UTF-8:  {len(payload) / 1024:.1f} KB, Gzip: {gz_size / 1024:.1f} KB")


if __name__ == "__main__":
    main()
