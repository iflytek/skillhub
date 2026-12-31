#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

# Force offline, keyless regression mode so recorded LLM responses traverse the
# exact same Dataset -> Task -> Runner -> RuleEvaluator -> Report pipeline.
unset SKILLHUB_EVAL_LIVE_API_KEY || true
unset SKILLHUB_EVAL_LIVE_BASE_URL || true
unset SKILLHUB_EVAL_LIVE_MODEL || true
unset SKILLHUB_EVAL_LIVE_MODELS || true
unset SKILLHUB_EVAL_LIVE_OPENROUTER_TEST || true
unset OPENAI_API_KEY || true

REQUIRED_TEST_FILES=(
  "server/skillhub-domain/src/test/java/com/iflytek/skillhub/domain/eval/EvalDatasetTest.java"
  "server/skillhub-domain/src/test/java/com/iflytek/skillhub/domain/eval/EvalReportAndRunnerTypesTest.java"
  "server/skillhub-domain/src/test/java/com/iflytek/skillhub/domain/eval/EvalTaskStateMachineTest.java"
  "server/skillhub-domain/src/test/java/com/iflytek/skillhub/domain/eval/service/EvalDatasetValidatorTest.java"
  "server/skillhub-domain/src/test/java/com/iflytek/skillhub/domain/eval/service/EvalRuleEvaluatorTest.java"
  "server/skillhub-app/src/test/java/com/iflytek/skillhub/service/eval/SkillStageExtractorTest.java"
  "server/skillhub-app/src/test/java/com/iflytek/skillhub/service/eval/OpenAiCompatibleEvalModelClientTest.java"
  "server/skillhub-app/src/test/java/com/iflytek/skillhub/service/eval/RecordedEvalRunnerContractTest.java"
  "server/skillhub-app/src/test/java/com/iflytek/skillhub/service/eval/DockerOpenCodeEvalRunnerIntegrationTest.java"
  "server/skillhub-app/src/test/java/com/iflytek/skillhub/repository/EvalPersistenceTest.java"
  "server/skillhub-app/src/test/java/com/iflytek/skillhub/eval/EvalDatasetFlowIntegrationTest.java"
  "server/skillhub-app/src/test/java/com/iflytek/skillhub/eval/EvalTaskFlowIntegrationTest.java"
  "server/skillhub-app/src/test/java/com/iflytek/skillhub/eval/EvalLifecycleRecoveryIntegrationTest.java"
  "web/src/features/eval/skill-evaluation-panel.test.tsx"
  "web/src/features/notification/notification-session.test.ts"
  "web/src/i18n/ko-locale.test.ts"
  "web/src/i18n/ru-locale.test.ts"
  "web/src/app/analytics-manifest.test.ts"
)

EXPECTED_SUREFIRE_REPORTS=(
  "server/skillhub-domain/target/surefire-reports/TEST-com.iflytek.skillhub.domain.eval.EvalDatasetTest.xml"
  "server/skillhub-domain/target/surefire-reports/TEST-com.iflytek.skillhub.domain.eval.EvalReportAndRunnerTypesTest.xml"
  "server/skillhub-domain/target/surefire-reports/TEST-com.iflytek.skillhub.domain.eval.EvalTaskStateMachineTest.xml"
  "server/skillhub-domain/target/surefire-reports/TEST-com.iflytek.skillhub.domain.eval.service.EvalDatasetValidatorTest.xml"
  "server/skillhub-domain/target/surefire-reports/TEST-com.iflytek.skillhub.domain.eval.service.EvalRuleEvaluatorTest.xml"
  "server/skillhub-app/target/surefire-reports/TEST-com.iflytek.skillhub.service.eval.SkillStageExtractorTest.xml"
  "server/skillhub-app/target/surefire-reports/TEST-com.iflytek.skillhub.service.eval.OpenAiCompatibleEvalModelClientTest.xml"
  "server/skillhub-app/target/surefire-reports/TEST-com.iflytek.skillhub.service.eval.RecordedEvalRunnerContractTest.xml"
  "server/skillhub-app/target/surefire-reports/TEST-com.iflytek.skillhub.service.eval.DockerOpenCodeEvalRunnerIntegrationTest.xml"
  "server/skillhub-app/target/surefire-reports/TEST-com.iflytek.skillhub.repository.EvalPersistenceTest.xml"
  "server/skillhub-app/target/surefire-reports/TEST-com.iflytek.skillhub.eval.EvalDatasetFlowIntegrationTest.xml"
  "server/skillhub-app/target/surefire-reports/TEST-com.iflytek.skillhub.eval.EvalTaskFlowIntegrationTest.xml"
  "server/skillhub-app/target/surefire-reports/TEST-com.iflytek.skillhub.eval.EvalLifecycleRecoveryIntegrationTest.xml"
)

for rel_path in "${REQUIRED_TEST_FILES[@]}"; do
  if [ ! -f "${ROOT_DIR}/${rel_path}" ]; then
    echo "ERROR: Required evaluation regression test file is missing: ${rel_path}" >&2
    exit 1
  fi
done

for report_path in "${EXPECTED_SUREFIRE_REPORTS[@]}"; do
  rm -f "${ROOT_DIR}/${report_path}"
done

cleanup_testcontainers() {
  if [ "${TESTCONTAINERS_RYUK_DISABLED:-true}" = "true" ] && command -v docker >/dev/null 2>&1; then
    ids="$(docker ps -aq --filter "label=org.testcontainers=true" 2>/dev/null || true)"
    if [ -n "${ids}" ]; then
      # shellcheck disable=SC2086
      docker rm -f ${ids} >/dev/null 2>&1 || true
    fi
  fi
}
trap cleanup_testcontainers EXIT

echo "=== [1/3] Backend domain, LLM client, runner contract & Docker OpenCode sandbox suite ==="
(
  cd "${ROOT_DIR}/server"
  ./mvnw -pl skillhub-domain,skillhub-infra,skillhub-app -am \
    "-Dsurefire.failIfNoSpecifiedTests=false" \
    "-Dtest=EvalDatasetTest,EvalReportAndRunnerTypesTest,EvalTaskStateMachineTest,EvalDatasetValidatorTest,EvalRuleEvaluatorTest,SkillStageExtractorTest,OpenAiCompatibleEvalModelClientTest,RecordedEvalRunnerContractTest,DockerOpenCodeEvalRunnerIntegrationTest" \
    test
)

echo "=== [2/3] Backend PostgreSQL persistence, dataset/task flow & lifecycle recovery suite ==="
(
  cd "${ROOT_DIR}/server"
  TESTCONTAINERS_RYUK_DISABLED="${TESTCONTAINERS_RYUK_DISABLED:-true}" \
    ./mvnw -pl skillhub-app -am \
    "-Dsurefire.failIfNoSpecifiedTests=false" \
    "-Dtest=EvalPersistenceTest,EvalDatasetFlowIntegrationTest,EvalTaskFlowIntegrationTest,EvalLifecycleRecoveryIntegrationTest" \
    test
)

for report_path in "${EXPECTED_SUREFIRE_REPORTS[@]}"; do
  if [ ! -f "${ROOT_DIR}/${report_path}" ]; then
    echo "ERROR: Expected Surefire report was not produced (test class skipped?): ${report_path}" >&2
    exit 1
  fi
done

echo "=== [3/3] Frontend evaluation, locale parity & analytics manifest suite ==="
(
  cd "${ROOT_DIR}/web"
  pnpm exec vitest run \
    src/features/eval/skill-evaluation-panel.test.tsx \
    src/features/notification/notification-session.test.ts \
    src/i18n/ko-locale.test.ts \
    src/i18n/ru-locale.test.ts \
    src/app/analytics-manifest.test.ts
)

echo "Evaluation regression suite PASSED (all 13 backend + 5 frontend suites executed, zero real API keys required)."
