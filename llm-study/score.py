#!/usr/bin/env python3
"""Score the model answers in runs/ against oracle.json.

Usage:
  python3 score.py --runs runs/anonymised --prompts prompts/anonymised --out results/anonymised

Writes
  results/<dataset>/scores.csv    one row per (model, case, condition, rep)
  results/<dataset>/summary.json  aggregated numbers only (case IDs, counts, rates) - no element names,
                                  no model answers. This is the file to share when the data is confidential.
"""
import argparse
import collections
import csv
import json
import pathlib
import re

KINDS = {"duplicate-concept", "redundant-behaviour", "contradictory-intent", "other"}


def parse_answer(text):
    """Return (findings, ok). Accepts a bare JSON object or one wrapped in prose / code fences."""
    if not text:
        return [], False
    text = re.sub(r"<think>.*?</think>", "", text, flags=re.S)   # reasoning models
    candidates = [text]
    m = re.search(r"```(?:json)?\s*(\{.*?\})\s*```", text, flags=re.S)
    if m:
        candidates.insert(0, m.group(1))
    i, j = text.find("{"), text.rfind("}")
    if 0 <= i < j:
        candidates.append(text[i:j + 1])
    for c in candidates:
        try:
            obj = json.loads(c)
        except json.JSONDecodeError:
            continue
        if isinstance(obj, dict) and isinstance(obj.get("findings"), list):
            return [f for f in obj["findings"] if isinstance(f, dict)], True
    return [], False


def match(finding_ids, expected):
    hit = [bool(set(c) & finding_ids) for c in expected["copies"]]
    return sum(hit) >= 2, all(hit)


def score_answer(findings, aliases, expected_list, touched=frozenset()):
    """aliases: alias -> real ID. Returns a dict of metrics for one answer."""
    unknown = 0
    resolved = []
    for f in findings:
        ids = set()
        for a in f.get("elements") or []:
            a = str(a).strip()
            if a in aliases:
                ids.add(aliases[a])
            else:
                unknown += 1
        resolved.append((f, ids))

    detected, localised, cpr_ok = set(), set(), set()
    false_alarms = pre_existing = 0
    for f, ids in resolved:
        matched = False
        for e in expected_list:
            d, l = match(ids, e)
            if d:
                matched = True
                detected.add(e["id"])
                if l:
                    localised.add(e["id"])
                if "involves_cpr" in e and bool(f.get("involves_cpr")) == e["involves_cpr"]:
                    cpr_ok.add(e["id"])
        if not matched:
            if ids and touched and not (ids & touched):
                pre_existing += 1
            else:
                false_alarms += 1
    return {
        "n_findings": len(findings),
        "n_expected": len(expected_list),
        "detected": len(detected),
        "localised": len(localised),
        "cpr_flag_correct": len(cpr_ok),
        "false_alarms": false_alarms,
        "pre_existing": pre_existing,
        "unknown_ids": unknown,
        "kinds_invalid": sum(1 for f in findings if f.get("kind") not in KINDS),
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--runs", default="runs/anonymised")
    ap.add_argument("--prompts", default="prompts/anonymised")
    ap.add_argument("--oracle", default="oracle.json")
    ap.add_argument("--out", default="results/anonymised")
    args = ap.parse_args()

    oracle = {k: v for k, v in json.loads(pathlib.Path(args.oracle).read_text()).items() if not k.startswith("_")}
    rows = []
    for f in sorted(pathlib.Path(args.runs).glob("*/*/*/rep*.json")):
        rec = json.loads(f.read_text())
        case_dir = pathlib.Path(args.prompts) / rec["case"]
        aliases = json.loads((case_dir / "aliases.json").read_text())
        touched = frozenset(json.loads((case_dir / "meta.json").read_text())["touched"])
        findings, ok = parse_answer(rec.get("answer"))
        m = score_answer(findings, aliases, oracle.get(rec["case"], []), touched)
        rows.append({"model": rec["model"], "case": rec["case"], "condition": rec["condition"],
                     "rep": rec["rep"], "parsed": int(ok), "finish_reason": rec.get("finish_reason"),
                     "prompt_tokens": (rec.get("usage") or {}).get("prompt_tokens"),
                     "completion_tokens": (rec.get("usage") or {}).get("completion_tokens"),
                     "latency_s": rec.get("latency_s"), **m})

    out = pathlib.Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    if not rows:
        raise SystemExit(f"no answers found in {args.runs}")
    with open(out / "scores.csv", "w", newline="") as fh:
        w = csv.DictWriter(fh, fieldnames=list(rows[0].keys()))
        w.writeheader()
        w.writerows(rows)

    # ---- aggregation -------------------------------------------------------------------------
    positives = sorted(c for c, e in oracle.items() if e)
    by = collections.defaultdict(list)
    for r in rows:
        by[(r["model"], r["condition"])].append(r)

    summary = {"dataset": out.name, "positive_cases": positives,
               "negative_cases": sorted(c for c, e in oracle.items() if not e), "per_model_condition": []}
    for (model, cond), rs in sorted(by.items()):
        main_runs = [r for r in rs if r["rep"] == 0]
        sampled = [r for r in rs if r["rep"] > 0]
        entry = {
            "model": model, "condition": cond,
            "answers": len(rs), "parse_failures": sum(1 - r["parsed"] for r in rs),
            "unknown_ids": sum(r["unknown_ids"] for r in rs),
            "per_case_rep0": {r["case"]: {"detected": r["detected"], "localised": r["localised"],
                                          "cpr_flag_correct": r["cpr_flag_correct"],
                                          "false_alarms": r["false_alarms"], "pre_existing": r["pre_existing"],
                                          "parsed": r["parsed"]}
                              for r in sorted(main_runs, key=lambda r: r["case"])},
            "positives_detected_rep0": sum(r["detected"] for r in main_runs if r["case"] in positives),
            "false_alarms_on_negatives_rep0": sum(r["false_alarms"] for r in main_runs if r["case"] not in positives),
            "false_alarms_on_positives_rep0": sum(r["false_alarms"] for r in main_runs if r["case"] in positives),
        }
        # stability: per positive case, in how many sampled runs it was detected (pass^k = all of them)
        stab = {}
        for c in positives:
            cs = [r for r in sampled if r["case"] == c]
            if cs:
                stab[c] = {"runs": len(cs), "detected_in": sum(1 for r in cs if r["detected"] > 0),
                           "pass_all": all(r["detected"] > 0 for r in cs)}
        entry["stability_sampled"] = stab
        entry["mean_false_alarms_per_negative_sampled"] = round(
            sum(r["false_alarms"] for r in sampled if r["case"] not in positives)
            / max(1, sum(1 for r in sampled if r["case"] not in positives)), 3)
        summary["per_model_condition"].append(entry)

    (out / "summary.json").write_text(json.dumps(summary, indent=1))
    print(f"{len(rows)} answers scored -> {out/'scores.csv'}, {out/'summary.json'}")
    print(f"{'model':40s} {'cond':4s} {'pos.detected':>12s} {'FA(neg)':>8s} {'parse-fail':>10s}")
    for e in summary["per_model_condition"]:
        print(f"{e['model'][:40]:40s} {e['condition']:4s} "
              f"{e['positives_detected_rep0']:>6d}/{len(positives):<5d} "
              f"{e['false_alarms_on_negatives_rep0']:>8d} {e['parse_failures']:>10d}")


if __name__ == "__main__":
    main()
