#!/usr/bin/env python3
"""Deterministic baseline for requirement R6: report pairs of elements that
  - were created on different branches since the merge base,
  - both exist in the merged result,
  - have the same metaclass, and
  - have similar names (normalised, difflib ratio >= --threshold).
The output is written in the same format as run.py, as model "baseline-R6", condition "C2", rep 0, so that
score.py scores it like a language model:

  python3 baseline.py --exports exports/anonymised --prompts prompts/anonymised --runs runs/anonymised
"""
import argparse
import difflib
import json
import pathlib
import re

import sys
sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import render  # noqa: E402


def norm(name):
    name = re.sub(r"(?<=[a-z])(?=[A-Z])", " ", name or "")
    return re.sub(r"[^a-z0-9]+", " ", name.lower()).replace(" asm", "").strip()


def created(base, br):
    return {k for k in br.by_key if k not in base.by_key and br.by_key[k].feature != "parameters"}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--exports", default="exports/anonymised")
    ap.add_argument("--prompts", default="prompts/anonymised")
    ap.add_argument("--runs", default="runs/anonymised")
    ap.add_argument("--threshold", type=float, default=0.8)
    args = ap.parse_args()

    for case_dir in sorted(p for p in pathlib.Path(args.exports).iterdir() if p.is_dir()):
        stage, meta = render.pick_stage(case_dir)
        if stage is None:
            continue
        s = stage / "states"
        base = render.State(s / "base", render.base_vsum_branch(s / "base", meta["baseSha"]))
        src = render.State(s / "source", meta["source"])
        tgt = render.State(s / "target", meta["target"])
        merged = render.State(s / "merged", meta["target"])
        k2a = {v: k for k, v in json.loads((pathlib.Path(args.prompts) / case_dir.name / "aliases.json").read_text()).items()}

        c1 = [merged.by_key[k] for k in created(base, src) if k in merged.by_key]
        c2 = [merged.by_key[k] for k in created(base, tgt) if k in merged.by_key]
        findings = []
        for a in c1:
            for b in c2:
                if a.type != b.type or a.key == b.key:
                    continue
                na, nb = norm(a.attrs.get("name")), norm(b.attrs.get("name"))
                if na and nb and difflib.SequenceMatcher(None, na, nb).ratio() >= args.threshold:
                    findings.append({"elements": [k2a.get(a.key.split("#dup")[0]), k2a.get(b.key.split("#dup")[0])],
                                     "kind": "duplicate-concept", "involves_cpr": True,
                                     "explanation": f"same type {a.type}, similar names, created on different branches"})
        out = pathlib.Path(args.runs) / "baseline-R6" / case_dir.name / "C2" / "rep0.json"
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(json.dumps({"model": "baseline-R6", "case": case_dir.name, "condition": "C2", "rep": 0,
                                   "answer": json.dumps({"findings": findings}), "usage": None}, indent=1))
        print(f"{case_dir.name}: {len(findings)} finding(s)")


if __name__ == "__main__":
    main()
