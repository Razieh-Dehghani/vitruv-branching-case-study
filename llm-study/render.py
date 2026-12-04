#!/usr/bin/env python3
"""Render exported merge states (see MergeStateExporter.java) into prompts for the language models.

Usage:
  python3 render.py --exports exports/anonymised --out prompts/anonymised

For every scenario, the first merge with status SUCCESS is used, i.e. the state the merge tool hands to the
engineers. The script writes prompts/<dataset>/<case>/
  C0.json, C1.json, C2.json  chat messages for the three conditions (see README.md)
  aliases.json               alias -> element ID (for scoring only, never sent to a model)
  meta.json                  touched element IDs, sizes, source export (for scoring and reporting)

Element IDs are replaced by opaque aliases E1, E2, ... in order of appearance, because several IDs used in the
tests describe the element or reveal that a CPR created it (suffix "_reaction").
"""
import argparse
import hashlib
import json
import pathlib
import re
import xml.etree.ElementTree as ET

XSI = "{http://www.w3.org/2001/XMLSchema-instance}type"
# CAD parameters that carry only (synthetic or confidential) geometry and no meaning for the task
GEOMETRY_PARAMS = {"volume", "surfaceArea", "size"}
# containment features that are rendered as nesting; all other XML attributes are attributes or references
SKIP_ATTRS = {"id"}
REF_ATTRS = {"source", "target", "behavior", "type", "classifier"}


# ---------------------------------------------------------------------------------------------------------------
# model loading
# ---------------------------------------------------------------------------------------------------------------
class Elem:
    __slots__ = ("key", "id", "type", "attrs", "refs", "children", "parent", "feature", "frag", "params", "model")

    def __init__(self):
        self.children, self.attrs, self.refs, self.params = [], {}, {}, []


def load_model(path, model_name):
    """Parse an XMI file; return (root, by_frag, by_key). Keys are domain IDs, made unique for duplicates."""
    root_x = ET.parse(path).getroot()
    by_frag, by_key, seen = {}, {}, {}

    def build(x, parent, feature, frag):
        e = Elem()
        e.model, e.parent, e.feature, e.frag = model_name, parent, feature, frag
        e.type = (x.get(XSI) or x.tag).split(":")[-1].split("}")[-1]
        if e.type == "namespaces":
            e.type = "Namespace"
        elif e.type in ("nestedPackages",):
            e.type = "Package"
        e.id = x.get("id") or f"{model_name}:{frag}"
        n = seen.get(e.id, 0)
        seen[e.id] = n + 1
        e.key = e.id if n == 0 else f"{e.id}#dup{n}"
        for k, v in x.attrib.items():
            k = k.split("}")[-1]
            if k in SKIP_ATTRS or k == "type" and v.startswith(("sysml:", "cad:")):
                continue
            if k in REF_ATTRS and v.startswith("/"):
                e.refs[k] = v
            elif k not in ("version",):
                e.attrs[k] = clean_value(v)
        by_frag[frag] = e
        by_key[e.key] = e
        counters = {}
        for c in x:
            feat = c.tag.split("}")[-1]
            i = counters.get(feat, 0)
            counters[feat] = i + 1
            ce = build(c, e, feat, f"{frag}/@{feat}.{i}")
            e.children.append(ce)
        return e

    root = build(root_x, None, None, "/0")
    # resolve references (EMF fragments: "//@a.0/@b.1" == "/0/@a.0/@b.1")
    for e in by_key.values():
        e.refs = {k: by_frag.get(norm_frag(v)) for k, v in e.refs.items()}
        e.refs = {k: v for k, v in e.refs.items() if v is not None}
    # CAD parameters are folded into their namespace
    for e in list(by_key.values()):
        if e.feature == "parameters":
            e.parent.params.append(e)
    return root, by_frag, by_key


def clean_value(v):
    """Multiplicities are serialised as Java object dumps; keep only their values (e.g. '2..2')."""
    vals = re.findall(r"\(value: ([^)]*)\)", v)
    if "Impl@" in v and vals:
        return "..".join(vals)
    return v


def norm_frag(f):
    f = f.split("#", 1)[-1]
    if f in ("", "/"):
        return "/0"
    if f.startswith("//"):
        return "/0/" + f[2:]
    return f


class State:
    """One V-SUM state: both models, correspondences and (optionally) UUID mapping."""

    def __init__(self, d, vsum_branch=None):
        d = pathlib.Path(d)
        self.models = {}
        self.by_key = {}
        for m in ("sysml", "cad"):
            root, by_frag, by_key = load_model(d / f"{m}.model", m)
            self.models[m] = (root, by_frag)
            self.by_key.update(by_key)
        self.corr = set()
        self.uuid = {}
        vdir = d / ".vitruvius" / "vsum"
        sub = None
        if vsum_branch and (vdir / vsum_branch).exists():
            sub = vdir / vsum_branch
        elif vdir.exists():
            subs = sorted(p for p in vdir.iterdir() if p.is_dir())
            sub = subs[0] if subs else None
        if sub is not None:
            cf = sub / "correspondences.correspondence"
            if cf.exists():
                self.corr = read_correspondences(cf, self)
            uf = sub / "uuid.uuid"
            if uf.exists():
                for line in uf.read_text().splitlines():
                    if "|" in line:
                        u, p = line.split("|", 1)
                        e = self.resolve_path(p)
                        if e is not None:
                            self.uuid[u] = e.key

    def resolve_path(self, p):
        m = re.search(r"/(sysml|cad)\.model#(.*)$", p)
        if not m:
            return None
        return self.models[m.group(1)][1].get(norm_frag(m.group(2)))


def read_correspondences(path, state):
    pairs = set()
    root = ET.parse(path).getroot()
    for c in root:
        left = [state.resolve_path(h.get("href")) for h in c if h.tag.endswith("leftEObjects")]
        right = [state.resolve_path(h.get("href")) for h in c if h.tag.endswith("rightEObjects")]
        for l in left:
            for r in right:
                # skip model/package-level correspondences, they say nothing about individual elements
                if l is None or r is None or l.parent is None or r.parent is None or l.type == "Package":
                    continue
                if l.model == "cad" and r.model == "sysml":
                    l, r = r, l
                pairs.add((l.key, r.key))
    return pairs


# ---------------------------------------------------------------------------------------------------------------
# original changes of a branch (from the change logs written by the merge tool)
# ---------------------------------------------------------------------------------------------------------------
def branch_changelogs(state_dir, base_dir):
    base = {p.relative_to(base_dir) for p in pathlib.Path(base_dir).glob(".vitruvius/changelogs/**/*.json")}
    out = []
    for p in sorted(pathlib.Path(state_dir).glob(".vitruvius/changelogs/**/*.json")):
        if p.relative_to(state_dir) not in base:
            out.append(json.loads(p.read_text()))
    return out


def original_footprint(changelogs, branch_state, base_state):
    """Return a set of ('create'|'delete'|feature, element key) for all original changes of a branch."""
    uuid2key = dict(base_state.uuid)
    uuid2key.update(branch_state.uuid)
    entries = [c for log in changelogs for fc in log.get("fileChanges", []) for c in fc.get("semanticChanges", [])]
    for c in entries:  # IDs given to newly created elements
        if c.get("feature") == "id" and c.get("to"):
            u = strip_uuid(c.get("elementUuid"))
            uuid2key.setdefault(u, c["to"])
    fp = set()
    for c in entries:
        if c.get("changeOrigin") not in (None, "original"):
            continue
        u = strip_uuid(c.get("elementUuid"))
        key = uuid2key.get(u)
        if key is None:
            e = branch_state.resolve_path(c.get("hierarchicalId", "")) or base_state.resolve_path(c.get("hierarchicalId", ""))
            key = e.key if e is not None else None
        if key is None:
            continue
        t = c.get("changeType")
        if t == "ELEMENT_CREATED":
            fp.add(("create", key))
        elif t == "ELEMENT_DELETED":
            fp.add(("delete", key))
        elif c.get("feature"):
            fp.add((c["feature"], key))
            # removing an element from a containment list deletes it
            if t == "REFERENCE_VALUE_REMOVED" and c.get("from"):
                k2 = uuid2key.get(strip_uuid(c["from"]))
                if k2:
                    fp.add(("delete", k2))
    return fp


def strip_uuid(u):
    if not u:
        return u
    m = re.match(r"Uuid\((.*)\)", u)
    return m.group(1) if m else u


# ---------------------------------------------------------------------------------------------------------------
# rendering
# ---------------------------------------------------------------------------------------------------------------
class Aliases:
    def __init__(self):
        self.k2a, self.a2k = {}, {}

    def __call__(self, key):
        if key not in self.k2a:
            a = f"E{len(self.k2a) + 1}"
            self.k2a[key], self.a2k[a] = a, key.split("#dup")[0]
        return self.k2a[key]


def q(v):
    return '"' + str(v).replace('"', "'") + '"'


def describe(e, A, with_refs=True):
    s = f"{A(e.key)} {e.type}"
    if "name" in e.attrs:
        s += f" {q(e.attrs['name'])}"
    other = {k: v for k, v in e.attrs.items() if k != "name"}
    if other:
        s += " " + " ".join(f"{k}={q(v)}" for k, v in sorted(other.items()))
    if with_refs and e.refs:
        if set(e.refs) >= {"source", "target"}:
            s += f" from {A(e.refs['source'].key)} to {A(e.refs['target'].key)}"
            rest = {k: v for k, v in e.refs.items() if k not in ("source", "target")}
        else:
            rest = e.refs
        s += "".join(f" {k}={A(v.key)}" for k, v in sorted(rest.items()))
    if e.params:
        ps = []
        for p in e.params:
            pname = p.attrs.get("name", "")
            if pname in GEOMETRY_PARAMS:
                continue
            val = p.attrs.get("value", "")
            ps.append(f"{pname}={q(val)}" if pname == "path" else f"{A(p.key)}:{pname}={q(val)}")
        if ps:
            s += " [" + ", ".join(ps) + "]"
    return s


def render_model(state, A):
    lines = []
    for m, title in (("sysml", "SysML model"), ("cad", "CAD model")):
        root = state.models[m][0]
        lines.append(f"### {title}")

        def walk(e, depth):
            if e.feature == "parameters":
                return
            lines.append("  " * depth + describe(e, A))
            for c in e.children:
                walk(c, depth + 1)

        walk(root, 0)
    return "\n".join(lines)


def render_corr(pairs, A, state):
    by_left = {}
    for l, r in sorted(pairs):
        by_left.setdefault(l, []).append(r)
    lines = []
    for l, rs in sorted(by_left.items(), key=lambda kv: int(A(kv[0])[1:])):
        lines.append(f"{A(l)} <-> " + ", ".join(A(r) for r in sorted(rs, key=lambda k: int(A(k)[1:]))))
    return "\n".join(lines) if lines else "(none)"


def diff_branch(base, br, fp, A):
    """Element-level differences base -> branch head, each marked O (engineer) or C (CPR)."""
    out, touched = [], set()

    def origin(kind, key):
        return "O" if (kind, key) in fp else "C"

    created = [k for k in br.by_key if k not in base.by_key]
    deleted = [k for k in base.by_key if k not in br.by_key]
    for k in created:
        e = br.by_key[k]
        if e.feature == "parameters" and e.parent.key in created:
            continue
        where = f" in {A(e.parent.key)}" if e.parent is not None else ""
        out.append(f"[{origin('create', k)}] created {describe(e, A)}{where}")
        touched.add(k)
    for k in deleted:
        e = base.by_key[k]
        if e.feature == "parameters" and e.parent.key in deleted:
            continue
        o = "O" if ("delete", k) in fp or (e.feature, e.parent.key if e.parent else None) in fp else "C"
        out.append(f"[{o}] deleted {describe(e, A, with_refs=False)}")
        touched.add(k)
    for k in br.by_key:
        if k not in base.by_key:
            continue
        a, b = base.by_key[k], br.by_key[k]
        for f in sorted(set(a.attrs) | set(b.attrs)):
            if a.attrs.get(f) != b.attrs.get(f):
                out.append(f"[{origin(f, k)}] changed {A(k)}.{f}: {q(a.attrs.get(f, ''))} -> {q(b.attrs.get(f, ''))}")
                touched.add(k)
        for f in sorted(set(a.refs) | set(b.refs)):
            ra, rb = a.refs.get(f), b.refs.get(f)
            if (ra.key if ra else None) != (rb.key if rb else None):
                out.append(f"[{origin(f, k)}] changed {A(k)}.{f}: {A(ra.key) if ra else '-'} -> {A(rb.key) if rb else '-'}")
                touched.add(k)
        pa = {p.attrs.get("name") for p in a.params}
        pb = {p.attrs.get("name") for p in b.params}
        if (pa - GEOMETRY_PARAMS) != (pb - GEOMETRY_PARAMS):
            touched.add(k)
    for l, r in sorted(br.corr - base.corr):
        out.append(f"[C] added correspondence {A(l)} <-> {A(r)}")
        touched.update((l, r))
    for l, r in sorted(base.corr - br.corr):
        out.append(f"[C] removed correspondence {A(l)} <-> {A(r)}")
        touched.update((l, r))
    return out, touched


INTRO = {
    "C0": "Below are the merged models.",
    "C1": ("Below are the merged models and the changes each branch made since the common base version. "
           "[O] marks a change an engineer made; [C] marks a change a consistency preservation rule (CPR) "
           "made automatically as a consequence."),
    "C2": ("Below are the merged models, the changes each branch made since the common base version, and the "
           "correspondences between SysML and CAD elements in the merged result. [O] marks a change an engineer "
           "made; [C] marks a change a consistency preservation rule (CPR) made automatically as a consequence. "
           "A correspondence links elements that the CPRs keep consistent."),
}


def pick_stage(case_dir):
    for st in sorted(case_dir.glob("merge*"), key=lambda p: int(p.name[5:])):
        meta = dict(l.split("=", 1) for l in (st / "meta.properties").read_text().splitlines() if "=" in l)
        if meta.get("status") == "SUCCESS":
            return st, meta
    return None, None


def base_vsum_branch(base_dir, base_sha):
    for p in pathlib.Path(base_dir).glob(".vitruvius/changelogs/*/json/*.json"):
        if base_sha.startswith(p.stem):
            return p.parent.parent.name
    return "main"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--exports", default="exports/anonymised")
    ap.add_argument("--out", default="prompts/anonymised")
    ap.add_argument("--system", default="prompt_system.txt")
    args = ap.parse_args()
    system = pathlib.Path(args.system).read_text().strip()

    for case_dir in sorted(p for p in pathlib.Path(args.exports).iterdir() if p.is_dir()):
        stage, meta = pick_stage(case_dir)
        if stage is None:
            print(f"{case_dir.name}: no successful merge exported, skipped")
            continue
        s = stage / "states"
        base = State(s / "base", base_vsum_branch(s / "base", meta["baseSha"]))
        src = State(s / "source", meta["source"])
        tgt = State(s / "target", meta["target"])
        merged = State(s / "merged", meta["target"])
        fp_src = original_footprint(branch_changelogs(s / "source", s / "base"), src, base)
        fp_tgt = original_footprint(branch_changelogs(s / "target", s / "base"), tgt, base)

        A = Aliases()
        model_txt = render_model(merged, A)          # aliases follow the order of the merged models
        d1, t1 = diff_branch(base, src, fp_src, A)
        d2, t2 = diff_branch(base, tgt, fp_tgt, A)
        corr_txt = render_corr(merged.corr, A, merged)

        sections = {
            "M": "## Merged models\n" + model_txt,
            "L": ("## Changes on branch 1 since the common base\n" + ("\n".join(d1) or "(none)") +
                  "\n\n## Changes on branch 2 since the common base\n" + ("\n".join(d2) or "(none)")),
            "K": "## Correspondences in the merged result (SysML <-> CAD)\n" + corr_txt,
        }
        conds = {"C0": ["M"], "C1": ["M", "L"], "C2": ["M", "L", "K"]}
        out = pathlib.Path(args.out) / case_dir.name
        out.mkdir(parents=True, exist_ok=True)
        sizes = {}
        for c, parts in conds.items():
            user = INTRO[c] + "\n\n" + "\n\n".join(sections[p] for p in parts) + \
                   "\n\nReport the semantic conflicts in the merged result as specified."
            msgs = [{"role": "system", "content": system}, {"role": "user", "content": user}]
            blob = json.dumps(msgs, ensure_ascii=False)
            (out / f"{c}.json").write_text(json.dumps(
                {"case": case_dir.name, "condition": c, "messages": msgs,
                 "sha256": hashlib.sha256(blob.encode()).hexdigest()}, indent=1, ensure_ascii=False))
            sizes[c] = len(blob)
        (out / "aliases.json").write_text(json.dumps(A.a2k, indent=0))
        (out / "meta.json").write_text(json.dumps({
            "case": case_dir.name, "export": str(stage), "status": meta.get("status"),
            "touched": sorted({k.split('#dup')[0] for k in t1 | t2}),
            "chars": sizes, "approx_tokens": {k: v // 4 for k, v in sizes.items()},
            "changes_branch1": len(d1), "changes_branch2": len(d2)}, indent=1))
        print(f"{case_dir.name}: {stage.name}  changes {len(d1)}/{len(d2)}  ~tokens C0={sizes['C0']//4} C2={sizes['C2']//4}")


if __name__ == "__main__":
    main()
