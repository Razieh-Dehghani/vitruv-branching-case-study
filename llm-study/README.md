# Semantic-conflict detection with language models (RQ4)

This folder contains everything needed to ask locally hosted language models whether a merged V-SUM still
contains *semantic* conflicts (duplicated concepts, redundant behaviour, contradictory intent) that the
structural merge does not report, and to score their answers against a fixed oracle.

The models only **detect and explain**; they never choose a side or resolve a conflict.

## Files

| File | Purpose |
|------|---------|
| `oracle.json` | Expected findings per scenario, fixed before any model was run |
| `prompt_system.txt` | System prompt, identical for all models, conditions and cases |
| `render.py` | Turns the exported merge states into prompts with opaque element aliases |
| `baseline.py` | Deterministic baseline (requirement R6: same type, similar name, created on both branches) |
| `run.py` | Sends the prompts to an OpenAI-compatible endpoint (KIT KI-Toolbox) and stores the raw answers |
| `unreported_conflicts.json` | Conflicts that the merge accepts without reporting them (A6, B7); see Metrics |
| `score.py` | Scores the answers and writes `scores.csv` and an aggregate-only `summary.json` |

## Conditions

| Condition | Input to the model |
|-----------|--------------------|
| `C0` | merged models only (what a state-based tool sees) |
| `C1` | C0 + the changes of both branches since the merge base, each marked as made by an engineer (O) or by a CPR (C) |
| `C2` | C1 + the correspondences between SysML and CAD elements |

## Steps

### 1. Export the merged states (Java, JDK 17)

```sh
cd case-study
./mvnw -B verify -DmergeExport.dir=$PWD/../llm-study/exports/anonymised
```

The export is inactive without `-DmergeExport.dir`. It writes, per scenario and per non-fast-forward merge,
`exports/<dataset>/<scenario>/merge<k>/` with `meta.properties` and `states/{base,source,target,merged}/`: the
merge base and both branch heads directly before the merge, and the working tree directly after it. The test
outcome (12 of 14 scenarios handled as expected) is not affected. `render.py` uses the first merge of each scenario that
returned `SUCCESS`, i.e. the state the tool hands to the engineers.

Origin marks in C1/C2 are derived as follows: every element-level difference between the merge base and a branch
head is marked `[O]` if the branch's change log contains an original change of that element and feature, and
`[C]` otherwise. Correspondence changes are always `[C]`.

For the **original (confidential) data**, run the same command on your machine with the original models in
`src/test/resources` and `-DmergeExport.dir=.../exports/original`. Nothing of it needs to leave your machine.

### 2. Render the prompts

```sh
cd llm-study
python3 render.py --exports exports/anonymised --out prompts/anonymised
```

For each scenario this writes `prompts/<dataset>/<case>/{C0,C1,C2}.json` (the chat messages) and
`aliases.json` (alias -> element ID; used only for scoring, never sent). Element IDs are replaced by opaque
aliases (`E1`, `E2`, ...), because some IDs in the tests describe the element or reveal that a CPR created it.

### 3. Run the models (KIT KI-Toolbox)

Use **only the models hosted at KIT** (local models). The external models of the KI-Toolbox send requests to
Microsoft Azure or Google Cloud and must not be used for the original data.

```sh
export KI_TOOLBOX_API_KEY=...   # KI-Toolbox > Settings > Account > API Key
python3 run.py --list-models     # shows the exact model IDs
python3 run.py --models <id1>,<id2>,<id3> --prompts prompts/anonymised --out runs/anonymised
```

Per prompt and model: one run at temperature 0 (main result) and 5 runs at temperature 0.7 (stability).
Answers are stored in `runs/<dataset>/<model>/<case>/<condition>/rep<k>.json`; interrupted runs resume.
If `/chat/completions` returns 404, add `--base https://ki-toolbox.scc.kit.edu/api/v1`.

Reasoning models can exhaust the token budget before they write the JSON (`finish_reason = length`). Such
answers are requested again with a larger budget; the cut-off answer is kept as `truncated-rep<k>.json`:

```sh
python3 run.py --models <id> --redo-truncated --max-tokens 16384
```

### 4. Baseline and scoring

```sh
python3 baseline.py --exports exports/anonymised --prompts prompts/anonymised --runs runs/anonymised
python3 score.py    --runs runs/anonymised --prompts prompts/anonymised --out results/anonymised
```

The baseline writes its answers into `runs/` as model `baseline-R6`, so `score.py` scores it together with the
language models. On the anonymised data it detects A4 and B6, misses B3 and raises two false alarms on A1.

### 5. What to hand back

- Anonymised dataset: `results/anonymised/` and `runs/anonymised/` may be shared.
- Original dataset: share **only** `results/original/summary.json`. It contains case IDs, counts and rates,
  but no element names, no prompts and no model answers.

## Metrics

Findings that name only elements neither branch changed are counted as **pre-existing**, not as false alarms:
the base models contain such issues (e.g. one CAD namespace that appears twice).

A reported finding **detects** an expected one if it names elements of at least two of its copies, and
**localises** it if it names elements of all copies. Every finding that matches no expected finding is a
**false alarm**; the negative scenarios and the similar-but-different elements in every model (front/rear
parts) measure them. Also reported: unparseable answers, aliases that do not exist (hallucinated IDs),
whether the CPR involvement of B6 is recognised, and in how many of the sampled runs each positive case is
detected (all of them = pass^k).

**Unreported conflicts** (`unreported_conflicts.json`): in A6 and B7 the merge returns `SUCCESS` although the
scenario expects a reported conflict. A finding that names elements of every group of such a conflict is counted as
`unreported_conflict` and not as a false alarm. The element sets come from the scenario definitions.
`results/<dataset>/unmatched_rep0.csv` lists every unmatched rep-0 finding with an automatic category and an
empty `manual_category` column for manual coding. It contains element names: do not share it for the original
data. An empty JSON object (`{}`) counts as "no findings".
