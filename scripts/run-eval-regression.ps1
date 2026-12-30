$ErrorActionPreference = "Stop"

$RootDir = Split-Path -Parent $PSScriptRoot

# Clear live LLM credentials so the regression suite runs 100% offline with recorded responses.
Remove-Item Env:SKILLHUB_EVAL_LIVE_API_KEY -ErrorAction SilentlyContinue
Remove-Item Env:SKILLHUB_EVAL_LIVE_BASE_URL -ErrorAction SilentlyContinue
Remove-Item Env:SKILLHUB_EVAL_LIVE_MODEL -ErrorAction SilentlyContinue
Remove-Item Env:SKILLHUB_EVAL_LIVE_MODELS -ErrorAction SilentlyContinue
Remove-Item Env:SKILLHUB_EVAL_LIVE_OPENROUTER_TEST -ErrorAction SilentlyContinue
Remove-Item Env:OPENAI_API_KEY -ErrorAction SilentlyContinue

$RequiredTestFiles = @(
    "server/skillhub-domain/src/test/java/com/iflytek/skillhub/domain/eval/EvalDatasetTest.java",
    "server/skillhub-domain/src/test/java/com/iflytek/skillhub/domain/eval/EvalReportAndRunnerTypesTest.java",
    "server/skillhub-domain/src/test/java/com/iflytek/skillhub/domain/eval/EvalTaskStateMachineTest.java",
    "server/skillhub-domain/src/test/java/com/iflytek/skillhub/domain/eval/service/EvalDatasetValidatorTest.java",
    "server/skillhub-domain/src/test/java/com/iflytek/skillhub/domain/eval/service/EvalRuleEvaluatorTest.java",
    "server/skillhub-app/src/test/java/com/iflytek/skillhub/service/eval/SkillStageExtractorTest.java",
    "server/skillhub-app/src/test/java/com/iflytek/skillhub/service/eval/OpenAiCompatibleEvalModelClientTest.java",
    "server/skillhub-app/src/test/java/com/iflytek/skillhub/service/eval/RecordedEvalRunnerContractTest.java",
    "server/skillhub-app/src/test/java/com/iflytek/skillhub/service/eval/DockerOpenCodeEvalRunnerIntegrationTest.java",
    "server/skillhub-app/src/test/java/com/iflytek/skillhub/repository/EvalPersistenceTest.java",
    "server/skillhub-app/src/test/java/com/iflytek/skillhub/eval/EvalDatasetFlowIntegrationTest.java",
    "server/skillhub-app/src/test/java/com/iflytek/skillhub/eval/EvalTaskFlowIntegrationTest.java",
    "server/skillhub-app/src/test/java/com/iflytek/skillhub/eval/EvalLifecycleRecoveryIntegrationTest.java",
    "web/src/features/eval/skill-evaluation-panel.test.tsx",
    "web/src/features/notification/notification-session.test.ts",
    "web/src/i18n/ko-locale.test.ts",
    "web/src/i18n/ru-locale.test.ts",
    "web/src/app/analytics-manifest.test.ts"
)

$ExpectedSurefireReports = @(
    "server/skillhub-domain/target/surefire-reports/TEST-com.iflytek.skillhub.domain.eval.EvalDatasetTest.xml",
    "server/skillhub-domain/target/surefire-reports/TEST-com.iflytek.skillhub.domain.eval.EvalReportAndRunnerTypesTest.xml",
    "server/skillhub-domain/target/surefire-reports/TEST-com.iflytek.skillhub.domain.eval.EvalTaskStateMachineTest.xml",
    "server/skillhub-domain/target/surefire-reports/TEST-com.iflytek.skillhub.domain.eval.service.EvalDatasetValidatorTest.xml",
    "server/skillhub-domain/target/surefire-reports/TEST-com.iflytek.skillhub.domain.eval.service.EvalRuleEvaluatorTest.xml",
    "server/skillhub-app/target/surefire-reports/TEST-com.iflytek.skillhub.service.eval.SkillStageExtractorTest.xml",
    "server/skillhub-app/target/surefire-reports/TEST-com.iflytek.skillhub.service.eval.OpenAiCompatibleEvalModelClientTest.xml",
    "server/skillhub-app/target/surefire-reports/TEST-com.iflytek.skillhub.service.eval.RecordedEvalRunnerContractTest.xml",
    "server/skillhub-app/target/surefire-reports/TEST-com.iflytek.skillhub.service.eval.DockerOpenCodeEvalRunnerIntegrationTest.xml",
    "server/skillhub-app/target/surefire-reports/TEST-com.iflytek.skillhub.repository.EvalPersistenceTest.xml",
    "server/skillhub-app/target/surefire-reports/TEST-com.iflytek.skillhub.eval.EvalDatasetFlowIntegrationTest.xml",
    "server/skillhub-app/target/surefire-reports/TEST-com.iflytek.skillhub.eval.EvalTaskFlowIntegrationTest.xml",
    "server/skillhub-app/target/surefire-reports/TEST-com.iflytek.skillhub.eval.EvalLifecycleRecoveryIntegrationTest.xml"
)

foreach ($relPath in $RequiredTestFiles) {
    $fullPath = Join-Path $RootDir $relPath
    if (-not (Test-Path -LiteralPath $fullPath -PathType Leaf)) {
        throw "Required evaluation regression test file is missing: $relPath"
    }
}

foreach ($reportRel in $ExpectedSurefireReports) {
    $reportFull = Join-Path $RootDir $reportRel
    if (Test-Path -LiteralPath $reportFull) {
        Remove-Item -LiteralPath $reportFull -Force
    }
}

if (-not $env:TESTCONTAINERS_RYUK_DISABLED) {
    $env:TESTCONTAINERS_RYUK_DISABLED = "true"
}

function Remove-TestcontainersIfNeeded {
    if ($env:TESTCONTAINERS_RYUK_DISABLED -eq "true" -and (Get-Command docker -ErrorAction SilentlyContinue)) {
        $ids = @(docker ps -aq --filter "label=org.testcontainers=true" 2>$null)
        if ($ids.Count -gt 0) {
            docker rm -f @ids *> $null
        }
    }
}

try {
    Write-Host "=== [1/3] Backend domain, LLM client, runner contract & Docker OpenCode sandbox suite ==="
    Push-Location (Join-Path $RootDir "server")
    try {
        & .\mvnw.cmd -pl skillhub-domain,skillhub-infra,skillhub-app -am `
            "-Dsurefire.failIfNoSpecifiedTests=false" `
            "-Dtest=EvalDatasetTest,EvalReportAndRunnerTypesTest,EvalTaskStateMachineTest,EvalDatasetValidatorTest,EvalRuleEvaluatorTest,SkillStageExtractorTest,OpenAiCompatibleEvalModelClientTest,RecordedEvalRunnerContractTest,DockerOpenCodeEvalRunnerIntegrationTest" `
            test
        if ($LASTEXITCODE -ne 0) {
            throw "Backend domain & Docker runner regression tests failed with exit code $LASTEXITCODE"
        }
    } finally {
        Pop-Location
    }

    Write-Host "=== [2/3] Backend PostgreSQL persistence, dataset/task flow & lifecycle recovery suite ==="
    Push-Location (Join-Path $RootDir "server")
    try {
        & .\mvnw.cmd -pl skillhub-app -am `
            "-Dsurefire.failIfNoSpecifiedTests=false" `
            "-Dtest=EvalPersistenceTest,EvalDatasetFlowIntegrationTest,EvalTaskFlowIntegrationTest,EvalLifecycleRecoveryIntegrationTest" `
            test
        if ($LASTEXITCODE -ne 0) {
            throw "Backend PostgreSQL integration tests failed with exit code $LASTEXITCODE"
        }
    } finally {
        Pop-Location
    }

    foreach ($reportRel in $ExpectedSurefireReports) {
        $reportFull = Join-Path $RootDir $reportRel
        if (-not (Test-Path -LiteralPath $reportFull -PathType Leaf)) {
            throw "Expected Surefire report was not produced (test class skipped?): $reportRel"
        }
    }

    Write-Host "=== [3/3] Frontend evaluation, locale parity & analytics manifest suite ==="
    Push-Location (Join-Path $RootDir "web")
    try {
        & pnpm exec vitest run `
            src/features/eval/skill-evaluation-panel.test.tsx `
            src/features/notification/notification-session.test.ts `
            src/i18n/ko-locale.test.ts `
            src/i18n/ru-locale.test.ts `
            src/app/analytics-manifest.test.ts
        if ($LASTEXITCODE -ne 0) {
            throw "Frontend evaluation regression tests failed with exit code $LASTEXITCODE"
        }
    } finally {
        Pop-Location
    }

    Write-Host "Evaluation regression suite PASSED (all 13 backend + 5 frontend suites executed, zero real API keys required)."
} finally {
    Remove-TestcontainersIfNeeded
}
