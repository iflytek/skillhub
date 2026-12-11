## 1. Acceptance and existing-system baselines

- [x] 1.1 Freeze the versioned isolated directory, model-judged coordinates, language directions, identities, sources, labels and independent development split before holdout ranking. Check 40 positives, eight negative/ambiguous cases, distractors and six topics.
- [x] 1.2 Deliver `scripts/evaluate-skill-discovery.py` with per-question coordinates, directional Hit@5 and Recall@5/10, empty/false-positive counts, tool calls and latency percentiles. Verify scoring and failure propagation.
- [x] 1.3 Measure the original-task relevance baseline. Capture a fixed-model/fixed-prompt DSH trace and replay its keyword calls in order on the same snapshot and principal. Retain separate quality, call-count and latency reports.

## 2. Discovery API and shared eligibility

- [x] 2.1 Add the read-only contract, localized envelopes and reasons, session CSRF, READ token scope and authenticated search quota. Verify 400, 401, 403, 429 and 200 empty separately.
- [x] 2.2 Share current-source/namespace/visibility/installability SQL and bindings before limits, prioritize exact hits and recheck pinned published versions at projection. Preserve original search ordering and paging.
- [x] 2.3 Run focused controller, PostgreSQL discovery, token-scope and keyword regression tests. Exercise homonymous slugs, member/nonmember, PRIVATE author, hide/withdraw and unavailable latest. Evaluate lexical discovery in all four directions.

## 3. Semantic recall if any lexical direction misses the gate

- [x] 3.1 Provision opt-in pgvector initialization, validated embedding transport, explicit external-data disclosure, safe logging and normalization. Verify ordinary startup without provider/extension.
- [x] 3.2 Backfill, refresh and invalidate version/hash-guarded rows. Verify delayed writes, PRIVATE exclusion, generation readiness, cutover and rollback.
- [x] 3.3 Run filtered lexical/vector retrieval, threshold selection on development examples, stable fusion and retryable 503 behavior. Measure real model, SQL and end-to-end latency under recorded catalog/cache/concurrency conditions.

## 4. Web, DSH and CLI

- [x] 4.1 Update OpenAPI, generate types and implement market task mode, explicit submit, source and identity invalidation and detail/install navigation. Run `pnpm exec vitest run src/pages/search-discovery.test.tsx` in `web` and exercise the actual page.
- [x] 4.2 Implement authenticated DSH discovery, pinned selection refs, result rendering, history reopening, account/registry invalidation and existing confirmation. Run `bun test test/discover-tool.test.ts test/search-tool.test.ts` in `plugins/dsh` and verify in a real conversation.
- [x] 4.3 Register CLI discovery with filters, auth, text/JSON and failure handling. Run `bun test test/integration/discover-command.test.ts test/integration/search-command.test.ts` in `cli`. Update help, API and DSH tool documentation.

## 5. Release evidence

- [x] 5.1 Run the isolated READ-token evaluator on a fresh frozen holdout. V5 and final-order V6 passed ≥8/10 Hit@5 in each direction, returned empty on all unanswerable tasks, surfaced multiple plausible results on all ambiguous tasks, and returned no unauthorized coordinates.
- [x] 5.2 Verified matching API, marketplace, DSH and CLI ordered triples for `把开会时说好的事列成待办`. Cancelled the second pinned DSH result with zero install requests. Verified logout clearing and history reopening with and without team membership.
- [x] 5.3 Record catalog size, concurrency, cache state and inference/SQL latency on each evaluated deployment. Preserve measurements and failed quality gates alongside V5 evidence.

## 6. Public-corpus calibration

- [x] 6.1 Export frozen means from complete, publicly listed raw passage vectors. Validate model generation and dimensions at startup, normalize both query and passage with the same transform, and isolate calibrated generations by artifact digest.
- [x] 6.2 Freeze a second version of 48 unseen tasks and obtain independent Magpie judgments before calibration release evaluation. Retain the original failed release report and reuse the unchanged catalog, principal and development split.
- [x] 6.3 Evaluate the calibrated registry on the second holdout, compare actual consumer coordinates, cancel the selected DSH version and record permissions, rollback and latency. One ambiguous case failed the release gate in 5.1.

## 7. Candidate relevance filtering in the validation registry

- [x] 7.1 Apply a development-calibrated local pair filter to a bounded eligible shortlist and recheck access after inference. Verify indexed score handling, failure responses and revocation during scoring.
- [x] 7.2 Compare the selected model and unchanged embedding-only registry on the same fourth holdout. Record per-direction quality, rejection, ambiguity and latency. The candidate failed the release gate in 5.1.
- [x] 7.3 Compare local instruction-model selection with the calibrated BGE filter on the fixed development shortlist, alternative-action probes and v4 regressions. Record the quality and latency failures that kept the release gate open at this stage.

## 8. Task examples in semantic indexing

- [x] 8.1 Add opt-in versioned task examples to discovery passages. Verify extraction, generation isolation, freshness, rollback, eligibility and calibration export on PostgreSQL.
- [x] 8.2 Compare task-example recall and final relevance against the current index on frozen development data. The real-model comparison missed the no-answer and equivalent-skill criteria, so the release gate remained open at this stage.

## 9. Model-based task recommendations

- [x] 9.1 Add optional model selection on the shared discovery path, with current version evidence, explicit empty results, exact lookup and post-inference eligibility checks. Verify existing consumers and the model response boundary.
- [x] 9.2 Measure recommendation quality and latency on frozen candidate lists with a real model. Record the default-role deadline failures and the subsequent pinned Magpie gateway comparison before running V5 end to end.

## 10. Bounded task search pagination

- [x] 10.1 Separate the candidate window, model batch and response limit. Verify continuation beyond rank 20, empty intermediate pages and stale cursors.
- [x] 10.2 Expose continuation in the Web, DSH and CLI consumers while retaining installation confirmation and identity isolation.
