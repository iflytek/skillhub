# Task discovery evaluation v1

This fixture contains synthetic skill metadata and tasks authored for the isolated evaluation. It includes public near matches, a team-only version with the same slug as a public version, and a private version. The frozen principal is `discovery-member`, a member of `team` and the author of the private skill. The search scope is all sources and all namespaces. Seed the isolated registry with the pinned coordinates, names, summaries, sources and visibility in `catalog.tsv`. Each row represents a published, download-ready version. Use the summary as the description, with no additional keywords or translated metadata. Other visible skills change the snapshot.

`holdout.tsv` and `development.tsv` are independent sets of task texts. `acceptable` lists space-separated `namespace/slug` coordinates. The two language columns identify task and metadata languages. `none` expects zero candidates. `ambiguous` expects at least two distinct labeled candidates. Positive labels may contain multiple acceptable coordinates.

## Freeze and replay

Before holdout replay, the configured Magpie model assigns all acceptable coordinates from the eligible catalog to each task. It sees shuffled metadata and task text with opaque identifiers. It receives no earlier labels, expected languages, case categories or ranking observations. Freeze its output in the split TSVs and record `labelStatus` and `labelModel` in `dataset.json`. Keep measured versions immutable. A new release holdout gets a new version after tuning against a failed gate.

From the repository root, validate the fixture without contacting any service.

```sh
export DISCOVERY_DATASET=scripts/fixtures/skill-discovery/v1/dataset.json
python3 scripts/evaluate-skill-discovery.py --dataset "$DISCOVERY_DATASET" --validate-only
```

Set `SKILLHUB_BASE_URL` to the isolated registry origin and supply `SKILLHUB_TOKEN` through the environment. The evaluator checks `whoami` and enumerates the visible directory before querying. The existing marketplace baseline receives the complete task with relevance ordering and size 10.

```sh
python3 scripts/evaluate-skill-discovery.py --dataset "$DISCOVERY_DATASET" --base-url "$SKILLHUB_BASE_URL" --mode lexical
```

For a transport check before holdout review, run the lexical command with `--split development`. Its report includes the status of the labels and does not evaluate the release gate. The holdout requires reviewed labels in every replay mode.

Use `dsh-prompt.txt` as the UTF-8 prompt template. Substitute the full task for `{task}` and start a fresh conversation for each case. Store the unchanged template including the trailing newline in the trace's `prompt` field. Pin the host/plugin versions and model revision when recording the trace.

Capture real DSH tool calls for each case under one fixed prompt and model revision. Store a JSON object with `snapshot`, `principal`, `source`, `namespace` matching the manifest, `caseFileSha256` matching the selected split, `modelRevision`, the complete evaluation `prompt`, and `turns` keyed by case ID. Every turn contains `queries` (the array of actual keyword arguments in invocation order, including repeated calls) and `elapsedMs` (wall time of that original turn). A turn that made no search calls has an empty array. Keep tokens and original conversation transcripts out of the capture. The current DSH tool searches all sources and namespaces and requests 20 results per call. Replay ranks candidates by first appearance for Hit/Recall and retains each call's ordered results. This measures exposure to the model across tool calls.

```sh
python3 scripts/evaluate-skill-discovery.py --dataset "$DISCOVERY_DATASET" --base-url "$SKILLHUB_BASE_URL" --mode dsh --trace "$DSH_TRACE"
```

For discovery, set `DISCOVERY_GENERATION` to the generation actually deployed (`lexical` for lexical-only discovery). Use `--split development` when adjusting thresholds. The default split is the release holdout.

```sh
python3 scripts/evaluate-skill-discovery.py --dataset "$DISCOVERY_DATASET" --base-url "$SKILLHUB_BASE_URL"
```

The JSON report includes full ordered coordinates, digests, call count, empty results, negative false positives, ambiguous misses, and per-direction mean Recall@5/10 and Hit@5. In DSH mode `requestMs` sums registry request times for a task, while `recordedTurnMs` includes original inference and host overhead. Percentiles use nearest rank. The serial replay spaces requests to respect the authenticated search quota and excludes that spacing from request timings. Keep cold/warm runs separate and collect database and inference spans from the evaluation deployment for segment-level performance. The fixed directory exercises quality and eligibility at this size only.

A discovery holdout below any quality threshold exits 1 after printing its report. Discovery records HTTP 503 per case under `unavailable`, continues the replay and exits 1 even if the relevance thresholds are met. Other HTTP errors, a wrong principal, snapshot drift, a stale version or an unauthorized candidate abort the run. Only successful empty responses count as empty results.
