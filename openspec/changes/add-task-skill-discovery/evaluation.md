## Isolated catalog preflight

The baseline registry was built from `d476118473b37eae81586fbc9a20d628bfd07261` with `./mvnw -q -pl skillhub-app -am package -DskipTests` in `server`. Its JAR SHA-256 was `b1b25919b7f3e13a10fd121b9bd8a86b15a17300309b40bb6b6318879b3b31db`. A dedicated loopback instance used PostgreSQL 17.11, Redis 7.4.9 and local package storage. Built-in catalog initialization was disabled for this fixture.

All 26 synthetic packages went through the publication API. The setup assigned GitHub source flags and the private owner directly in the fixture database, then rebuilt the search index through the admin API. This exercises the marketplace's current source filter. GitHub ingestion itself was outside this check.

| Catalog observation | Observed |
| --- | ---: |
| Published, download-ready, unyanked latest versions | 26 |
| Indexed skills | 26 |
| PUBLIC / NAMESPACE_ONLY / PRIVATE | 24 / 1 / 1 |
| Visible to `discovery-member` with READ | 25 |
| Visible anonymously across all / platform / GitHub | 24 / 16 / 8 |

The `whoami` handle matched `discovery-member`. The account had no explicit platform role bindings. Enumeration matched every expected name, summary, visibility, source and version, including `team/minutes-to-actions` and excluding the member's own `vault/minutes-to-actions`. Authenticated downloads yielded ZIP files containing `SKILL.md` with the requested versions for `workshop/minutes-to-actions@1.1.0` and `team/minutes-to-actions@1.0.2`.

## Development transport check

`--mode lexical --split development` sent ten complete development tasks to `GET /api/web/skills` with `sort=relevance`, `size=10` and `source=all`. All ten HTTP requests succeeded and returned empty candidate lists. Under the proposed judgments, none of six positives produced a hit and all four no-answer cases returned empty. The run used concurrency one immediately after catalog enumeration and download checks. Caches were neither flushed nor instrumented. HTTP p50 was 86.98 ms and p95 was 229.05 ms. This run used ordinary search and made no model requests. [Per-task results](./lexical-development.json)

The configured Magpie default model (`codex/gpt-6.2-astra`) judged all 58 tasks in six stateless batches. Each batch received only 25 shuffled eligible coordinates, names and summaries, and shuffled tasks with batch-local numeric identifiers. It returned every acceptable coordinate per task, including empty sets. Its sets matched the frozen TSV sets for all 58 tasks. The preliminary development run was already recorded and its outputs were excluded from the judge input. All holdout judgments preceded the first holdout request. These labels measure agreement with a model on this fixture.

## Frozen holdout baseline

Using the same READ token and visible catalog, the existing marketplace relevance endpoint returned HTTP success and an empty list for all 48 original tasks. Each direction had 0/10 Hit@5 and zero Recall@5/10. The four unanswerable tasks had zero false positives and all four ambiguous cases missed. At concurrency one, request p50 was 58.36 ms and p95 was 105.05 ms. A separate literal display-name control (`Meeting follow-through`) retrieved `workshop/minutes-to-actions`, confirming that this identity could search the index. [Model verdicts and rubric](./model-judgments.json) · [Per-task results](./lexical-holdout.json)

## DSH capture and recovery

DSH `0.2.1-rc.2` ran the repository-built `@astron-team/skillhub-dsh` `0.7.0` against the isolated registry, with `codex/gpt-6.2-astra` served through Magpie. Each task started a fresh session using the pinned prompt, registry principal and cwd. The observer read completed session events, validated the reported model and successful tool results, and checkpointed each turn atomically. It recorded 216 keyword calls across 48 completed tasks. [Ordered calls and original turn times](./dsh-holdout-trace.json)

After 39 completed turns the registry JVM shut down with SIGTERM. Its log shows graceful shutdown, with no evidence identifying the sender. The replacement reused the original JAR, PostgreSQL, Redis, package storage and loopback address, and ran under the Java 21 container runtime. The original READ token resolved to the same principal and the complete 25-item visible catalog matched the frozen snapshot. The failed attempt at `zz10` contributed no result or timing. A fresh session repeated it and captured six successful search calls. All subsequent turns completed.

DSH replay Hit@5 was 10/10 en→en, 0/10 en→zh, 10/10 zh→en and 4/10 zh→zh. Three of four unanswerable tasks produced false positives. All four ambiguous tasks exposed multiple plausible candidates. Original turn p50/p95 were 28.94/62.97 seconds. Replayed registry requests totaled 108.96/178.09 ms per task at p50/p95, excluding pacing. [Full DSH replay](./dsh-holdout.json)

## Discovery lexical gate and adapters

The discovery endpoint returned HTTP 200 and empty lists on all 48 tasks, with 0/10 Hit@5 in each direction and four ambiguous misses. Request p50/p95 were 34.45/102.25 ms at concurrency one. This result activates the semantic recall work. [Per-task results](./discover-lexical.json)

With the same member account, Chromium 145.0.7632.6 and the built CLI showed `workshop/minutes-to-actions@1.1.0` followed by `team/minutes-to-actions@1.0.2` for the exact slug across all sources. Both detail links included their selected version. Chromium also verified the anonymous login link, explicit submission, stale-result clearing after changing source, and a successful empty result. CLI exercised the namespace and source filters, localized reasons, empty JSON output and nonzero authentication and validation exits.

The Magpie-driven DSH session submitted the Chinese task unchanged and received an empty lexical list. A second turn using the exact slug returned the same ordered coordinates as Web and CLI. Selecting result two opened an `awaiting-confirmation` receipt for `team/minutes-to-actions@1.0.2`.

Chromium reopened that DSH conversation, expanded the third turn and its tool result, and opened the installation dialog for version `1.0.2`. Clicking cancel closed the dialog. The browser observed zero `startInstall` requests. During an earlier attempt the isolated registry returned HTTP 500 from version resolution while its mounted JAR was being rebuilt. The successful verification used the restarted registry after its application-ready event.

## Local E5 release evaluation

The isolated registry used PostgreSQL 17 with pgvector 0.8.1 and `intfloat/multilingual-e5-base` revision `d128750597153bb5987e10b1c3493a34e5a4502a`. The ONNX weights matched SHA-256 `84a4d426f7e87a6bf5bf195f0bae2c4a7d15f675b23ca96f42fab8326d7a77aa`. ONNX Runtime 1.32.0 ran on CPU with four intra-op threads. Each input used the model tokenizer, a 512-token limit, attention-mask mean pooling and L2 normalization. The service listened on loopback. Among 26 catalog entries, the index contained 25 eligible versions. The development threshold of `0.8342661027424959` kept all four unanswerable tasks empty and retained two of six positive hits. [Calibration report](./discover-e5-calibration.json)

| Held-out task → metadata | Original full text Hit@5 | DSH rewrite Hit@5 | E5 plus lexical Hit@5 |
| --- | ---: | ---: | ---: |
| English → English | 0/10 | 10/10 | 2/10 |
| English → Chinese | 0/10 | 0/10 | 0/10 |
| Chinese → English | 0/10 | 10/10 | 1/10 |
| Chinese → Chinese | 0/10 | 4/10 | 10/10 |

The release gate failed. Of 48 requests, 22 returned empty. One of four no-answer tasks returned candidates and three of four ambiguous tasks missed multiple plausible candidates. All reports use the same frozen model judgments. The endpoint and market entry remain opt-in. [Versioned coordinates, Recall@5/10 and timings](./discover-e5-holdout.json)

The 48 registry requests ran serially after backfill and returned in 608.47 ms at p50 and 1208.65 ms at p95. A separate warm 12-sample run of the same Chinese meeting task measured inference HTTP p50/p95 of 182.43/450.31 ms and filtered exact-vector SQL execution p50/p95 of 6.84/41.47 ms with `EXPLAIN ANALYZE`. These SQL timings cover the vector channel and exclude planning and final projection. The frozen evaluation did not flush caches.

For `把开会时说好的事列成待办`, API, marketplace, CLI and a real Magpie DSH session returned `workshop/tongzhi`, `workshop/yicheng`, `workshop/jiaojie`, `workshop/yinzhang` and `workshop/queshi`, all at `1.0.0`, in that order. The top five missed the labeled meeting follow-through skills. Each marketplace link pinned its version. After logout and reload, the market showed the login action with no previous results. Chromium reopened the model's pending installation for the second result, verified `workshop/yicheng@1.0.0` and clicked cancel. The browser sent zero install-start requests and the project and user roots contained no installed skill files.

Real reads on the cloned database excluded the PRIVATE skill for its author and immediately excluded a team-only skill after membership revocation, hiding, yanking or disabling downloads. The index removed stale rows and rebuilt them on restoration. Updating the indexed text changed its hash. An unavailable new generation returned 503 while the previous generation served requests. After backfill, traffic could switch to the new instance. Disabling its inference endpoint returned 503, and switching back recovered the original ordered results.

During a delayed real passage-embedding call, PostgreSQL reported the concurrent hide transaction waiting on a lock. After the provider returned, the hide completed, a current discovery request returned zero team results and the index removed the affected skill from both generations.

A development-only diagnostic subtracted the mean public-document vector of the corresponding script group before normalizing. It used only published public metadata for the means and classified the development input text directly. It ranked the six development targets first or second and kept four no-answer tasks empty at a recalibrated threshold. This experiment has no fresh held-out measurement. A release using a different transform needs a separately versioned calibration and a newly frozen holdout.

## Calibrated generation and second holdout

The PostgreSQL export took a single snapshot of 24 currently public, installable versions, twelve in each script group. The team-only and PRIVATE versions did not contribute. The SHA-256 of the exact deployed calibration file was `f50eb078d96670def44f277a9a65a9e2ffd91ed92faca9d05b066a224bed5a2c`. Selecting the lowest threshold above the four development no-answer maxima (`0.15870347518780634`, including the safety margin) retained all six development positives. [Public calibration artifact](../../../scripts/fixtures/skill-discovery/v2/public-means.json) · [Development results](./calibrated-development.json)

The second holdout contains 40 positive tasks across four language directions, four no-answer cases and four ambiguous tasks. All 48 task strings differ from the original holdout. The same Magpie model labeled shuffled tasks against shuffled eligible catalog metadata in six stateless batches. It received no proposed labels, case kind, language direction, previous scores or candidate rankings. The new manifest pins the label file and reuses the original catalog, development split and prompt hashes. Judgments and fixture validation finished before the calibrated registry was started. [Second manifest](../../../scripts/fixtures/skill-discovery/v2/dataset.json) · [Blind judgments](./model-judgments-v2.json)

All four positive-task directions reached the release minimum on the second holdout. Calibrated Hit@5 was 10/10 English→English, 8/10 English→Chinese, 9/10 Chinese→English and 10/10 Chinese→Chinese. Every no-answer task returned an empty list. Three of the four ambiguous tasks surfaced multiple acceptable candidates. On `c48`, which accepts either missing-field inspection or duplicate-customer detection, only `workshop/chongfu@1.0.0` was returned. `workshop/queshi` was absent. The evaluation exited with status 1 and the release gate remains open. [All 48 results and model-labeled retrieval metrics](./calibrated-holdout-v2.json)

Replaying the unchanged raw E5 deployment on those same 48 tasks yielded Hit@5 of 9/10 English→English, 0/10 English→Chinese, 1/10 Chinese→English and 10/10 Chinese→Chinese. It returned candidates for one no-answer task and missed one ambiguous case. On the matched holdout, calibration increased positive-task hits from 20/40 to 37/40. [Raw E5 comparator on the second holdout](./raw-e5-holdout-v2.json)

For `把开会时说好的事列成待办`, API, marketplace, CLI and the real Magpie DSH session produced the same order: `workshop/minutes-to-actions@1.1.0`, `workshop/tongzhi@1.0.0`, `team/minutes-to-actions@1.0.2`, `workshop/yicheng@1.0.0`. The two accepted coordinates occupied ranks one and three. Chromium verified every marketplace link's pinned version and observed the results clear after logout. The DSH history confirmation pinned `workshop/tongzhi@1.0.0` for the second result. Cancel closed the dialog, produced zero install-start requests and left both installation roots empty.

The calibrated index held 25 current eligible versions. The private author's own private skill remained absent. Revoking team membership removed its result and restoring membership recovered the pinned version. Transactional test changes to restricted summaries left the exported means identical. Removing the public pool produced no calibration artifact. The raw instance still returned its original ordering when selected for rollback.

At concurrency one, end-to-end request latency across the 48 held-out tasks was 1.97 s at p50 and 3.61 s at p95. A separate warm 12-request sample measured inference HTTP at 484/902 ms p50/p95 and the filtered exact-vector SQL execution at 53/231 ms. The host ran other workloads during verification. These figures characterize the small verification catalog. [Split timing measurements](./calibrated-performance.json)

## Explicit alternatives and third holdout

The second holdout's `c48` is a historical regression case. Under full-task retrieval the missing-field skill ranked third before filtering, with cosine similarity 0.1022 against the frozen threshold of 0.1587. Encoding the missing-field option separately raised its similarity to 0.2939. An independent Chinese development task asking for redaction or watermarking showed the same loss: redaction scored 0.1337 on the full task and 0.2719 with the option included. On an English development task asking for either bird identification or wind estimation from a recording, the highest similarity across inputs was 0.1146.

API, CLI, marketplace and a real DSH session returned `workshop/chongfu@1.0.0`, then `workshop/queshi@1.0.0` on the historical task. Chromium checked both marketplace version links and that signing out cleared the list. DSH selected the second result, displayed its pinned version and cancelled with zero install-start requests. Private-author and namespace-filter checks passed. The exact slug `minutes-to-actions` and the ordinary task `把开会时说好的事列成待办` retained their full-task API order.

The third holdout uses 48 new task texts on the same snapshot. One set of model calls authored tasks from the scenario plan. Separate stateless calls to the same model judged shuffled tasks against eligible catalog metadata without the plan, prior labels or retrieval results. All 48 labels matched the recorded judgments. [Frozen dataset](../../../scripts/fixtures/skill-discovery/v3/dataset.json) · [Model judgments](./model-judgments-v3.json)

On the third holdout, the unchanged calibrated service and the explicit-alternatives candidate both hit 27 of 40 positive tasks at five: 7/10 English to English, 4/10 English to Chinese, 6/10 Chinese to English and 10/10 Chinese to Chinese. Neither service found multiple acceptable skills on any of the four ambiguous tasks. Only three result lists changed. The extra candidates on two positives did not improve Hit@5. On `v3-c43`, the new path returned a caption-localization skill for a request to remove recording noise or repair clipped peaks; full-task retrieval returned nothing. No-answer false positives increased from one to two out of four. The candidate repairs `c48` but fails the release gate and should not be promoted. [Full-task results](./full-task-holdout-v3.json) · [Explicit-alternatives results](./explicit-alternatives-holdout-v3.json)

## Local pair scoring and fourth holdout

The development set comprised the original 10 cases and the 60 bilingual diagnostic controls. Both local scoring models saw identical batches of up to 20 eligible candidates, in fused order. For each model the cutoff was the smallest representable double above the largest raw score on the 16 no-answer tasks. MiniLM retained a gold candidate in the first five for 16/54 positive tasks. BGE retained one for 44/54, with zero false positives on the same 16 negatives used for calibration. The BGE int8 artifact and its tokenizer were pinned before candidate evaluation. [MiniLM calibration](./pair-filter-mini-development.json) · [BGE calibration](./pair-filter-bge-development.json)

The fourth holdout contains 48 new texts. The assessor received shuffled catalog metadata and queries in separate model calls, without authoring plans or rankings. Eight positive slots cover targets that were previously distractors. All 48 blind judgments match the frozen fixture. Both registries used the same principal, catalog, eligible vectors, locale and source settings. [Dataset](../../../scripts/fixtures/skill-discovery/v4/dataset.json) · [Judgments](./model-judgments-v4.json) · [Embedding-only API results](./embedding-only-holdout-v4.json)

The embedding-only registry hit 8/10 en→en, 6/10 en→zh, 7/10 zh→en and 6/10 zh→zh. The BGE-filtered registry hit 6/10, 4/10, 3/10 and 7/10 respectively. Across the same 40 positive cases, the filter gained seven hits and lost fourteen. No-answer false positives fell from 4/4 to 0/4. Ambiguous cases with multiple accepted results increased from 1/4 to 2/4. Every positive direction fell short of 8/10. The filter remains opt-in for validation and release task 5.1 remains open. [Filtered API results](./pair-filter-holdout-v4.json)

The first filtered replay stopped on HTTP 503 when local CPU scoring exceeded the verification relay's 18-second timeout. A complete second replay used the same model, threshold and tasks and recorded all 48 API responses without a transport retry. Its request p50/p95 was 9.73/17.49 seconds; embedding-only was 1.72/3.17 seconds. During a separate in-flight test, the real scorer accepted a team-only version, membership was revoked before its response was released and final projection returned zero items. Restoring membership restored the original pinned result. The private author's version stayed excluded. An injected scoring failure returned 503 and restoring the model response recovered the result.

## Local instruction-model selection on fixed candidates

The development comparison uses the 70 tasks and twenty eligible candidates per task from the [BGE calibration](./pair-filter-bge-development.json). Qwen2.5-3B-Instruct Q4_K_M receives the task and shuffled candidate names and summaries with opaque integer IDs. It may select zero, one or multiple IDs. Results are restored to BGE order. The prompt and model are fixed across cases; labels and scores are withheld. Invalid outputs count as errors. Compare positive Hit@5, empty positives, no-answer false positives and coverage of both eligible meeting skills against the calibrated filter. Four bilingual alternative-action probes and two unsupported-action probes use the same eight preselected candidates. They measure selection on supplied candidates only.

The historical regression uses the actual embedding-only API lists for the fourteen v4 positive cases the pair filter emptied and the four v4 no-answer cases. Those lists have one to four candidates. Keep this diagnostic separate from development and release evidence. Record selector-only wall time on a single local CPU request stream; the existing filter has a 20-second HTTP deadline. Advancement requires improved development coverage while preserving rejection of unsupported tasks. Release still requires the independent registry evaluation in task 5.1.

On the 70 development tasks, the local selector hit 50/54 positives, returned candidates on 6/16 no-answer tasks, and returned both acceptable skills on 1/2 meeting variants. The existing BGE threshold hit 44/54, with 0/16 no-answer false positives and 0/2 variants returning both skills. BGE also reached 53/54 hits and 1/2 variants returning both skills at a cutoff that gave exactly six false positives in a post hoc sweep of the same development data. This matched comparison describes the observed trade-off without setting a new deployment cutoff.

All 70 development attempts exceeded the existing 20-second service deadline. Among 66 successful selector responses, wall-time p50 and p95 were 54.11 and 161.66 seconds. Four remaining attempts timed out at 240 seconds and count as failed requests. On the four alternative-action probes, the selector found at least one correct skill on each and both on two. Both unsupported-action probes returned empty. In the historical regression it recovered 4/14 lost positives, returned empty on the other ten and correctly returned empty on all four no-answer tasks. The historical lists were selected from already observed results.

The local selector failed the development rejection and latency criteria. Keep it out of the registry and leave release task 5.1 open. The [recorded results](./local-selector-fixed-candidates.json) contain all 94 observations, the fixed prompt, model revision and request settings.

## Task-example indexing smoke

Fifty focused Maven tests passed across discovery embeddings, filtering, retrieval and keyword indexing. An isolated PostgreSQL 17 smoke test applied the extraction migration before enabling pgvector 0.8.1. The actual indexer and discovery query ran with a local deterministic embedding endpoint and six skills. Only the enriched generation returned the pinned translation skill for the semantic-only query. The provider received bounded bilingual examples from eligible versions. Missing and malformed examples used the baseline passage. Stale input and superseded version IDs stopped matching before refresh. Rolling back reused the original generation without an embedding request. Both calibration exports grouped the actual passage inputs and the enriched export rejected a stale hash.

The smoke test established the indexing path. The real-model comparison follows below.

## Task examples with real multilingual E5

The same pinned multilingual E5 weights and actual discovery indexer built two generations on an isolated PostgreSQL 17 clone of the frozen catalog. Both used the same 25 eligible versions, lexical ranks, query inputs and fusion. The experiment added examples based on catalog descriptions before inspecting results. Six English public skills selected by alternating catalog position received an English example and the other 19 eligible skills received one in each language. This kept both Han and non-Han calibration groups populated. Public calibration group sizes changed from 12/12 to 18/6. The original generation reproduced the previously recorded calibration digest.

At the same deployed cosine cutoff of 0.15870347518780634, task examples improved paired-development Hit@5 from 43/48 to 45/48. Directional counts were 11/12→11/12 English→English, 10/12→12/12 English→Chinese, 10/12→10/12 Chinese→English and 12/12→12/12 Chinese→Chinese. Vector-only Hit@5 before thresholding rose from 47/48 to 48/48. Vector Hit@20 was 48/48 in both arms on this 25-candidate catalog. No-answer false positives fell from 8/12 to 7/12. When each arm set its own threshold using only the four original calibration negatives, the paired-development false positives were 8/12 and 9/12. At retrospective thresholds with zero false positives across all observed no-answer tasks, paired-development hits were 28/48 and 27/48. The retrospective comparison uses the observed negatives and supplies no release threshold.

At the common cutoff, both arms returned both acceptable options on the four explicit-alternative controls and returned fewer than two acceptable skills on both meeting variants with equivalent skills. Both contract-enforceability requests continued to return contract translation. Query embedding p50/p95 was 422/794 ms and 408/921 ms for the baseline and enriched generations, respectively, on a single CPU request stream. These timings cover embedding only.

The normal Java discovery query returned the same ordered coordinates as the replay on 12 sampled tasks per generation. Continued false positives and missed equivalent skills keep release task 5.1 open. A new release holdout was not run. [Per-case results and sample order checks](./task-examples-e5-development.json)

## Magpie selection with published version evidence

The configured Magpie default role selected from the same frozen 70 development lists, six fixed-list controls and 18 v4 regression lists used in the local instruction-model comparison. Development candidates were ordered by the prior BGE scores. Each request received the task, local candidate IDs, names, and the published description and leading `SKILL.md` body projected from PostgreSQL. The isolated catalog contained 26 skills and 25 eligible versions. No labels or scores were included in the model requests.

| Diagnostic | Cases | Positive Hit@5 | No-answer false positives | All acceptable skills on multi-answer cases |
| --- | ---: | ---: | ---: | ---: |
| Development | 70 | 54/54 | 0/16 | 2/2 |
| Fixed-list controls | 6 | 4/4 | 0/2 | 4/4 |
| Selected v4 regressions | 18 | 14/14 | 0/4 | — |

All 94 completed outputs passed candidate ID and verbatim evidence validation. The BGE threshold had previously hit 44/54 on the same development cases. With eight concurrent calls, model wall time on the 70 development tasks was 5.10 s p50 and 41.53 s p95. Fifteen exceeded the API's 20 s deadline, including 14 positive tasks. Counting only timely responses reduces positive Hit@5 to 40/54. A separate serial run of the original ten development cases measured 2.94 s p50 and 4.19 s p95 with every case below deadline.

On the packaged registry backed by PostgreSQL 17, Web, CLI and the DSH registry adapter each returned `workshop/minutes-to-actions@1.1.0` and the same supporting quote for `meeting action items`. Windows Chromium 158 over Ego Lite showed the localized evidence and a link pinned to version `1.1.0`. The first Web and CLI requests each reached the 20 s deadline and returned 503. Explicit retries succeeded. A slug lookup returned both visible versions without a model call. An unsupported task with no lexical candidate returned HTTP 200 and an empty list.

The live registry used lexical recall because the pinned E5 weights were unavailable locally and the artifact fetch timed out. The fixed-list run measured selection quality and latency on supplied candidates. Task 5.1 stayed open at this stage. [Per-case results and live API evidence](./magpie-selector-fixed-candidates.json)

## V5 calibrated qint8 E5 and Magpie gateway

Magpie authored 48 fresh task texts and labeled them in separate calls against the 25 eligible versions, without the intended labels or rankings. The manifest and judgments were frozen before the first V5 ranking. Ordinary search then returned 48 empty lists. [Frozen dataset](../../../scripts/fixtures/skill-discovery/v5/dataset.json) · [Blind labels](./model-judgments-v5.json) · [Ordinary search results](./lexical-holdout-v5.json)

The validation registry uses the official `model_qint8_avx512_vnni.onnx` for `intfloat/multilingual-e5-base` at revision `d128750597153bb5987e10b1c3493a34e5a4502a`. The weights matched SHA-256 `2523551878658b305550d8759443822dbfda9ed9c8012ef2c354ba2c5b9de503`. ONNX Runtime 1.32.0 ran locally on CPU. The quantized index generation has 25 eligible versions with means recalculated from 24 public versions. Raw and calibrated vectors use distinct generations. [Calibration artifact](../../../scripts/fixtures/skill-discovery/v5/public-means-qint8.json)

The selector used `codex/gpt-6.2-sol` via the configured Magpie gateway and the existing 20-second Java deadline. At four concurrent calls, all 54 fixed-list development positives hit, all 16 no-answer tasks returned empty, and every response arrived before deadline. Development selector p50 and p95 were 2.26 and 3.72 seconds. All four explicit-alternative controls returned both options and both unsupported controls returned empty. [Fixed-list comparison](./magpie-gateway-fixed-candidates.json)

The normal registry returned a hit on all six development positives and an empty result on all four development negatives. The 48-case V5 release replay then passed. Hit@5 was 10/10 in each language direction, mean Recall@5 and Recall@10 were 1.0 in every direction, all four no-answer cases returned empty, all four ambiguity cases returned multiple acceptable coordinates, and no request returned 503. The evaluator validated permissions and pinned versions against the frozen snapshot. The shortlist contained every acceptable candidate on all 40 positives. [Development replay](./qint8-magpie-development-v5.json) · [V5 release replay](./qint8-magpie-holdout-v5.json)

The release requests ran serially after backfill with caches unflushed. API p50 and p95 were 2.72 and 4.42 seconds. Selector p50 and p95 were 2.54 and 4.27 seconds. In ten separate warm requests of the same meeting task, local embedding HTTP p50 and p95 were 33.81 and 50.43 ms and filtered pgvector SQL execution p50 and p95 were 3.13 and 30.72 ms, excluding planning. These results measure the 26-skill fixture. [Segment measurements and candidate lists](./qint8-magpie-performance-v5.json)

## V6 stable recall order

Repeated requests for the same meeting task showed that the selector sometimes reversed the same two accepted skills even with an unchanged shortlist. The registry now retains the shortlist's recall order after model selection and the eligibility recheck. The caller applies its limit to the remaining pinned versions. A regression test reverses model output, removes the first eligible version before final projection, and verifies that the next version in recall order fills the result.

The same calibrated vector generation and pinned Magpie model ran against 48 fresh texts, labeled in blind calls before ranking. The final order passed V6 at 10/10 Hit@5 in every direction with mean Recall@5 and Recall@10 of 1.0 in each. All four unanswerable tasks returned empty, all four ambiguity cases had multiple acceptable results, and all 48 requests succeeded. At concurrency one after backfill with caches unflushed, API p50/p95 were 2.57/4.09 seconds. The ten-case development replay also retained six positive hits and four empty negative responses. [V6 frozen dataset](../../../scripts/fixtures/skill-discovery/v6/dataset.json) · [Blind labels](./model-judgments-v6.json) · [Development results](./qint8-magpie-development-v6.json) · [V6 release results](./qint8-magpie-holdout-v6.json)

The live membership test held a genuine Magpie response that selected the team-only version, revoked membership in a separate PostgreSQL statement and then released the response. Final projection returned zero team results. The same account could still discover the public version. Restoring membership recovered `team/minutes-to-actions@1.0.2`. The PRIVATE author saw zero private results and an anonymous request returned HTTP 401.

On Windows Chromium 158 through Ego Lite, the Web marketplace and DSH 0.2.2-rc.3 matched the API and CLI for `把开会时说好的事列成待办`. All four returned `workshop/minutes-to-actions@1.1.0` followed by `team/minutes-to-actions@1.0.2`. The Web detail links pinned both versions. After logout, the current-account endpoint returned HTTP 401 and reopening Task mode showed the sign-in action with the previous results cleared.

In the real DSH session, the second result opened a confirmation for `team/minutes-to-actions@1.0.2`. Cancel closed the dialog. The browser observed zero install-start requests, the registry received no package download, and the project contained no `SKILL.md`. After the DSH host restarted, explicitly reopening the historical result succeeded at `1.0.2` with the current membership. The same action returned an error without protected details after membership was removed. The test restored the original membership.

## Bounded continuation

A regression fixture places the first acceptable version at candidate rank 21. The first model batch returns no items and a cursor. The next page returns the pinned version, and a reordered candidate window rejects the previous cursor. The controller also preserves a cursor on an empty page and rejects out-of-range or non-integer windows.

On the 26-skill PostgreSQL validation instance with calibrated E5 and Magpie, the meeting task returned the public and team versions across two one-result API pages in 3.55 and 2.29 seconds. CLI continuation matched the exact-search API page. The DSH registry adapter consumed a cursor from the running API. Windows Chromium 158 submitted the same task and performed a second request with the market’s Load more button, preserving the pinned rows without duplicates. Revoking team membership between exact-search pages rejected the old cursor, and the fresh query returned only the public version. The original membership was restored after the test.

## Qwen3 embeddings and rerank on PostgreSQL 18 (2026-12-11)

This run replaced the prior E5 deployment with the platform's Qwen3 family served through Magpie. PostgreSQL 18.7 carried the `vector` extension; the 26-skill catalog was seeded directly as published, download-ready versions with search documents, and the Search READ token resolved to `discovery-member`. The embedding endpoint was `ds/Qwen3-Embedding-8B` (768 dimensions, revision `qwen3e8b-v1`, empty query and passage prefixes). The generation string was `ds/Qwen3-Embedding-8B|qwen3e8b-v1|768|||v1`.

Threshold-only sweeps on the ten development cases showed no separating value. Development positives were fully recalled at 0.45, but both no-answer cases returned candidates (one at 0.50). Raising the threshold to 0.55 kept one false positive and halved en→zh Recall@5; 0.60 halved en→zh and zh→en. The closest no-answer task ("Tune my six-string guitar from a microphone recording") scored 0.654 against `workshop/meeting-clock`, above the 0.527 best acceptable score of `workshop/gonggao`.

The optional pair filter closed that gap. A loopback adapter presented Magpie's `ds/Qwen3-Reranker-8B` as the `{query,texts,raw_scores}` contract, with a raw-score threshold of 0.05. Development then returned Recall@5 and Recall@10 of 1.0 in all four directions, zero negative false positives and four empty no-answer responses.

The frozen holdout, replayed once after fixing that configuration, reported 9/10 en→en Hit@5 and 10/10 in en→zh, zh→en and zh→zh, with Recall@5 and Recall@10 of 0.9/1.0/1.0/1.0. All no-answer cases returned empty, no ambiguity case missed, and every request succeeded. Request p50/p95 were 636/2113 ms at concurrency one, including embedding, pgvector recall and rerank. The rerank adapter is evaluation glue, not a product component; a deployment that needs the negative-rejection behavior must supply an equivalent filter endpoint or accept the threshold-only trade-off.
