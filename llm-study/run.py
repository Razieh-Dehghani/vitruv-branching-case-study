#!/usr/bin/env python3
"""Send the rendered prompts to an OpenAI-compatible chat endpoint and store the raw answers.

Only the Python standard library is used.

Usage:
  export KI_TOOLBOX_API_KEY=...            # API key from the KI-Toolbox (Settings > Account > API Key)
  python3 run.py --list-models
  python3 run.py --models <id1>,<id2> --prompts prompts/anonymised --out runs/anonymised

For every prompt file prompts/<dataset>/<case>/<condition>.json and every model, the script performs
  - one run at temperature 0               (rep 0, main result)
  - --reps further runs at --temperature   (reps 1..n, stability)
and writes runs/<dataset>/<model>/<case>/<condition>/rep<k>.json with the request parameters, the raw
answer text, token usage and latency. Existing files are skipped, so an interrupted run can be resumed.
"""
import argparse
import json
import os
import pathlib
import sys
import time
import urllib.error
import urllib.request

DEFAULT_BASE = "https://ki-toolbox.scc.kit.edu/api"


def http(method, url, key, body=None, timeout=600):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, method=method, headers={
        "Authorization": f"Bearer {key}",
        "Content-Type": "application/json",
    })
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode())


def list_models(base, key):
    for path in ("/models", "/v1/models"):
        try:
            res = http("GET", base + path, key)
            items = res.get("data", res if isinstance(res, list) else [])
            return path, [m.get("id") for m in items]
        except urllib.error.HTTPError as e:
            last = e
    raise SystemExit(f"could not list models at {base}: {last}")


NO_JSON_MODE = set()   # models for which the endpoint rejected response_format


def chat(base, key, model, messages, temperature, json_mode, seed, max_tokens):
    body = {"model": model, "messages": messages, "temperature": temperature, "max_tokens": max_tokens}
    if seed is not None:
        body["seed"] = seed
    if json_mode and model not in NO_JSON_MODE:
        body["response_format"] = {"type": "json_object"}
    for attempt in range(6):
        try:
            t0 = time.time()
            res = http("POST", base + "/chat/completions", key, body)
            return body, res, time.time() - t0
        except urllib.error.HTTPError as e:
            msg = e.read().decode(errors="replace")[:500]
            if e.code == 400 and json_mode and "response_format" in body:
                # endpoint or model does not support JSON mode: retry without, the prompt still asks for JSON
                body.pop("response_format")
                NO_JSON_MODE.add(model)
                print(f"    {model}: JSON mode not supported, continuing without", file=sys.stderr)
                continue
            if e.code in (429, 500, 502, 503, 504):
                wait = 20 * (attempt + 1)
                print(f"    HTTP {e.code}, retry in {wait}s: {msg[:120]}", file=sys.stderr)
                time.sleep(wait)
                continue
            raise SystemExit(f"HTTP {e.code} for {model}: {msg}")
        except (urllib.error.URLError, TimeoutError) as e:
            wait = 20 * (attempt + 1)
            print(f"    {e}, retry in {wait}s", file=sys.stderr)
            time.sleep(wait)
    raise SystemExit("giving up after repeated errors")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default=os.environ.get("KI_TOOLBOX_BASE", DEFAULT_BASE),
                    help="base URL of the OpenAI-compatible API (default: %(default)s); "
                         "if /chat/completions gives 404, try <base>/v1")
    ap.add_argument("--list-models", action="store_true")
    ap.add_argument("--models", help="comma-separated model IDs as returned by --list-models")
    ap.add_argument("--prompts", default="prompts/anonymised")
    ap.add_argument("--out", default="runs/anonymised")
    ap.add_argument("--conditions", default="C0,C1,C2")
    ap.add_argument("--cases", default="", help="comma-separated case IDs; default: all")
    ap.add_argument("--reps", type=int, default=5, help="additional sampled runs per prompt")
    ap.add_argument("--temperature", type=float, default=0.7, help="temperature of the sampled runs")
    ap.add_argument("--max-tokens", type=int, default=4096)
    ap.add_argument("--no-json-mode", action="store_true")
    ap.add_argument("--redo-truncated", action="store_true",
                    help="re-request answers that were cut off (finish_reason=length) with a smaller max_tokens "
                         "than --max-tokens; the cut-off answer is kept as truncated-rep<k>.json")
    args = ap.parse_args()

    key = os.environ.get("KI_TOOLBOX_API_KEY")
    if not key:
        raise SystemExit("set KI_TOOLBOX_API_KEY")
    base = args.base.rstrip("/")

    if args.list_models:
        path, ids = list_models(base, key)
        print(f"models at {base}{path}:")
        for i in ids:
            print("  ", i)
        return

    if not args.models:
        raise SystemExit("--models is required")
    conditions = args.conditions.split(",")
    wanted = set(filter(None, args.cases.split(",")))
    prompt_files = sorted(p for p in pathlib.Path(args.prompts).glob("*/*.json")
                          if p.stem in conditions and (not wanted or p.parent.name in wanted))
    if not prompt_files:
        raise SystemExit(f"no prompts found in {args.prompts}; run render.py first")

    for model in args.models.split(","):
        safe = model.replace("/", "_").replace(":", "_")
        for pf in prompt_files:
            prompt = json.loads(pf.read_text())
            for rep in range(args.reps + 1):
                out = pathlib.Path(args.out) / safe / pf.parent.name / pf.stem / f"rep{rep}.json"
                if out.exists():
                    if not args.redo_truncated:
                        continue
                    old = json.loads(out.read_text())
                    if old.get("finish_reason") != "length" or old["request"].get("max_tokens", 0) >= args.max_tokens:
                        continue
                    out.rename(out.with_name("truncated-" + out.name))
                temp = 0.0 if rep == 0 else args.temperature
                print(f"{model}  {pf.parent.name}  {pf.stem}  rep{rep}  T={temp}")
                body, res, latency = chat(base, key, model, prompt["messages"], temp,
                                          not args.no_json_mode, seed=rep, max_tokens=args.max_tokens)
                choice = (res.get("choices") or [{}])[0]
                record = {
                    "model": model,
                    "model_reported": res.get("model"),
                    "case": pf.parent.name,
                    "condition": pf.stem,
                    "rep": rep,
                    "request": {k: v for k, v in body.items() if k != "messages"},
                    "json_mode": "response_format" in body,
                    "prompt_sha256": prompt["sha256"],
                    "answer": (choice.get("message") or {}).get("content"),
                    "finish_reason": choice.get("finish_reason"),
                    "usage": res.get("usage"),
                    "latency_s": round(latency, 2),
                    "timestamp": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
                }
                out.parent.mkdir(parents=True, exist_ok=True)
                out.write_text(json.dumps(record, indent=1, ensure_ascii=False))


if __name__ == "__main__":
    main()
