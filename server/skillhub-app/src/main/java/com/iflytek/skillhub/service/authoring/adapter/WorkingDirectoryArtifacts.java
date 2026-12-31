package com.iflytek.skillhub.service.authoring.adapter;

import com.iflytek.skillhub.domain.authoring.runtime.TaskResult;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;
import java.util.Optional;

/**
 * Reads artifact files from a run's isolated working directory, confining all reads
 * (including symlink resolution) to the run workspace and bounding the number of bytes
 * loaded into memory. Shared by all runtime adapters.
 */
record WorkingDirectoryArtifacts(Path workingDirectory, int maxArtifactBytes) implements TaskResult.ArtifactResolver {

    static final int DEFAULT_MAX_ARTIFACT_BYTES = 1024 * 1024;
    private static final int READ_BUFFER_BYTES = 8192;

    WorkingDirectoryArtifacts {
        Objects.requireNonNull(workingDirectory, "workingDirectory must not be null");
        if (maxArtifactBytes <= 0) {
            throw new IllegalArgumentException("maxArtifactBytes must be positive");
        }
    }

    WorkingDirectoryArtifacts(Path workingDirectory) {
        this(workingDirectory, DEFAULT_MAX_ARTIFACT_BYTES);
    }

    @Override
    public Optional<byte[]> read(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            return Optional.empty();
        }
        try {
            Path candidate = Path.of(relativePath);
            if (candidate.isAbsolute()) {
                return Optional.empty();
            }
            Path realRoot = workingDirectory.toRealPath();
            Path resolved = realRoot.resolve(candidate).normalize();
            if (!resolved.startsWith(realRoot) || resolved.equals(realRoot)) {
                return Optional.empty();
            }
            Path realTarget = resolved.toRealPath();
            if (!realTarget.startsWith(realRoot) || realTarget.equals(realRoot)) {
                return Optional.empty();
            }
            BasicFileAttributes attributes = Files.readAttributes(
                    realTarget, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile() || attributes.size() > maxArtifactBytes) {
                return Optional.empty();
            }
            try (InputStream input = Files.newInputStream(realTarget, LinkOption.NOFOLLOW_LINKS)) {
                return readBounded(input, maxArtifactBytes);
            }
        } catch (IllegalArgumentException | IOException exception) {
            return Optional.empty();
        }
    }

    static Optional<byte[]> readBounded(InputStream input, int maxBytes) throws IOException {
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("maxBytes must be positive");
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream(Math.min(maxBytes, READ_BUFFER_BYTES));
        byte[] buffer = new byte[Math.min(maxBytes, READ_BUFFER_BYTES)];
        int total = 0;
        while (true) {
            long remaining = (long) maxBytes - total + 1L;
            int toRead = (int) Math.min(buffer.length, remaining);
            int read = input.read(buffer, 0, toRead);
            if (read < 0) {
                return Optional.of(output.toByteArray());
            }
            total += read;
            if (total > maxBytes) {
                return Optional.empty();
            }
            output.write(buffer, 0, read);
        }
    }
}
