package com.iflytek.skillhub.service.authoring.adapter;

import com.iflytek.skillhub.config.AuthoringProperties;
import com.iflytek.skillhub.domain.authoring.runtime.AssertionEvaluator;
import com.iflytek.skillhub.domain.authoring.runtime.RuntimeEventSink;
import com.iflytek.skillhub.domain.authoring.runtime.RuntimeExecutionContext;
import com.iflytek.skillhub.domain.authoring.service.ScriptEnvironmentPolicy;
import com.iflytek.skillhub.domain.authoring.spec.AssertionSpec;
import com.iflytek.skillhub.domain.authoring.spec.TaskType;
import com.iflytek.skillhub.domain.authoring.spec.ValidationTaskSpec;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorkingDirectoryArtifactsTest {

    @TempDir
    Path tempRoot;

    @Test
    void readsRegularFilesInsideWorkspace() throws Exception {
        Path workspace = Files.createDirectory(tempRoot.resolve("run-1"));
        Files.writeString(workspace.resolve("summary.txt"), "ok");
        Files.createDirectories(workspace.resolve("out/nested"));
        Files.writeString(workspace.resolve("out/nested/result.json"), "{\"ok\":true}");

        var artifacts = new WorkingDirectoryArtifacts(workspace, 64);

        assertThat(artifacts.read("summary.txt"))
                .contains("ok".getBytes(StandardCharsets.UTF_8));
        assertThat(artifacts.read("out/nested/result.json"))
                .contains("{\"ok\":true}".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void rejectsTraversalAbsoluteBlankAndSiblingPrefixPaths() throws Exception {
        Path workspace = Files.createDirectory(tempRoot.resolve("run-1"));
        Path sibling = Files.createDirectory(tempRoot.resolve("run-1-other"));
        Path outside = tempRoot.resolve("outside.txt");
        Files.writeString(outside, "secret-outside");
        Files.writeString(sibling.resolve("secret.txt"), "secret-sibling");
        Files.createDirectory(workspace.resolve("nested"));

        var artifacts = new WorkingDirectoryArtifacts(workspace, 64);

        assertThat(artifacts.read(null)).isEmpty();
        assertThat(artifacts.read("")).isEmpty();
        assertThat(artifacts.read("   ")).isEmpty();
        assertThat(artifacts.read(".")).isEmpty();
        assertThat(artifacts.read("nested")).isEmpty();
        assertThat(artifacts.read("../outside.txt")).isEmpty();
        assertThat(artifacts.read("nested/../../outside.txt")).isEmpty();
        assertThat(artifacts.read("../run-1-other/secret.txt")).isEmpty();
        assertThat(artifacts.read(outside.toAbsolutePath().toString())).isEmpty();
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void rejectsFileAndDirectorySymlinksEscapingWorkspace() throws Exception {
        Path workspace = Files.createDirectory(tempRoot.resolve("run-1"));
        Path outsideDir = Files.createDirectory(tempRoot.resolve("outside-dir"));
        Path outsideFile = outsideDir.resolve("secret.txt");
        Files.writeString(outsideFile, "top-secret");

        Files.createSymbolicLink(workspace.resolve("escape-file.txt"), outsideFile);
        Files.createSymbolicLink(workspace.resolve("escape-dir"), outsideDir);
        Files.createSymbolicLink(workspace.resolve("broken-link.txt"), workspace.resolve("missing.txt"));

        var artifacts = new WorkingDirectoryArtifacts(workspace, 64);

        assertThat(artifacts.read("escape-file.txt")).isEmpty();
        assertThat(artifacts.read("escape-dir/secret.txt")).isEmpty();
        assertThat(artifacts.read("broken-link.txt")).isEmpty();
    }

    @Test
    void enforcesMaxArtifactBytesBoundary() throws Exception {
        Path workspace = Files.createDirectory(tempRoot.resolve("run-1"));
        byte[] exact = new byte[32];
        byte[] oversized = new byte[33];
        Files.write(workspace.resolve("exact.bin"), exact);
        Files.write(workspace.resolve("oversized.bin"), oversized);

        var artifacts = new WorkingDirectoryArtifacts(workspace, 32);

        assertThat(artifacts.read("exact.bin")).contains(exact);
        assertThat(artifacts.read("oversized.bin")).isEmpty();
        assertThatThrownBy(() -> new WorkingDirectoryArtifacts(workspace, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void readBoundedStopsReadingAtLimitPlusOneWithoutDrainingStream() throws Exception {
        AtomicInteger bytesServed = new AtomicInteger();
        InputStream infiniteStream = new InputStream() {
            @Override
            public int read() {
                bytesServed.incrementAndGet();
                return 'a';
            }

            @Override
            public int read(byte[] b, int off, int len) {
                int chunk = Math.min(len, 16);
                for (int i = 0; i < chunk; i++) {
                    b[off + i] = 'a';
                }
                bytesServed.addAndGet(chunk);
                return chunk;
            }
        };

        Optional<byte[]> result = WorkingDirectoryArtifacts.readBounded(infiniteStream, 32);

        assertThat(result).isEmpty();
        assertThat(bytesServed.get()).isEqualTo(33);
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void scriptExecutionRejectsEscapingSymlinkAndOversizedArtifacts() throws Exception {
        Path workspace = Files.createDirectory(tempRoot.resolve("run-exec"));
        Path outsideSecret = tempRoot.resolve("host-secret.txt");
        Files.writeString(outsideSecret, "do-not-read");
        Files.writeString(workspace.resolve("produce.sh"), """
                printf 'ok' > bounded.txt
                printf '012345678901234567890123456789012' > oversized.txt
                ln -s "%s" escaped.txt
                """.formatted(outsideSecret.toAbsolutePath()));

        var properties = new AuthoringProperties();
        properties.setMaxArtifactBytes(16);
        properties.getLocalScript().setExecutionMode(AuthoringProperties.ScriptExecutionMode.INLINE);
        var adapter = new LocalScriptRuntimeAdapter(
                properties,
                List.of(new InlineScriptCommandBuilder()),
                new ScriptEnvironmentPolicy(List::of));

        var context = new RuntimeExecutionContext(1L, workspace, Map.of("interpreter", "sh"), List.of(), null);
        var task = new ValidationTaskSpec("artifacts", "", TaskType.SCRIPT,
                "produce.sh", List.of(), null, 5_000, List.of());
        var sink = new RuntimeEventSink() {
            @Override public void agentMessage(String taskName, String content) { }
            @Override public void toolCall(String taskName, String tool, String argumentsJson) { }
            @Override public void toolResult(String taskName, String tool, String summaryJson) { }
            @Override public void log(String taskName, String stream, String line) { }
        };

        var result = adapter.execute(context, task, sink);
        var evaluator = new AssertionEvaluator();

        assertThat(evaluator.evaluate(List.of(new AssertionSpec("artifact_exists", Map.of("path", "bounded.txt"))), result))
                .isEmpty();
        assertThat(evaluator.evaluate(List.of(new AssertionSpec("artifact_exists", Map.of("path", "escaped.txt"))), result))
                .hasSize(1);
        assertThat(evaluator.evaluate(List.of(new AssertionSpec("artifact_exists", Map.of("path", "oversized.txt"))), result))
                .hasSize(1);
    }
}
