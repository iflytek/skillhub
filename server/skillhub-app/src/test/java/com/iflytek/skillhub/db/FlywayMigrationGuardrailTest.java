package com.iflytek.skillhub.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class FlywayMigrationGuardrailTest {

    private static final Pattern VERSIONED_MIGRATION_PATTERN =
            Pattern.compile("^V(?<version>\\d+)__(?<description>.+)\\.(sql|java)$");

    @Test
    void versionedMigrations_mustUseUniqueVersions() throws IOException {
        Map<Integer, List<String>> versions = new LinkedHashMap<>();

        for (Path file : migrationFiles()) {
            Matcher matcher = VERSIONED_MIGRATION_PATTERN.matcher(file.getFileName().toString());
            if (!matcher.matches()) {
                continue;
            }
            int version = Integer.parseInt(matcher.group("version"));
            versions.computeIfAbsent(version, ignored -> new ArrayList<>())
                    .add(relativeToRepo(file));
        }

        List<String> duplicates = versions.entrySet().stream()
                .filter(entry -> entry.getValue().size() > 1)
                .map(entry -> "V" + entry.getKey() + " -> " + entry.getValue())
                .toList();

        assertThat(duplicates).isEmpty();
    }

    @Test
    void versionedMigrations_mustRemainContiguous() throws IOException {
        List<Integer> versions = migrationFiles().stream()
                .map(path -> VERSIONED_MIGRATION_PATTERN.matcher(path.getFileName().toString()))
                .filter(Matcher::matches)
                .map(matcher -> Integer.parseInt(matcher.group("version")))
                .sorted()
                .toList();

        List<String> gaps = new ArrayList<>();
        for (int expected = 1; expected <= versions.size(); expected++) {
            int actual = versions.get(expected - 1);
            if (actual != expected) {
                gaps.add("expected V" + expected + " but found V" + actual);
            }
        }

        assertThat(gaps).isEmpty();
    }

    @Test
    void migrationFiles_mustMatchFlywayVersionedNaming() throws IOException {
        List<String> invalidFiles = migrationFiles().stream()
                .map(path -> path.getFileName().toString())
                .filter(name -> !VERSIONED_MIGRATION_PATTERN.matcher(name).matches())
                .sorted()
                .toList();

        assertThat(invalidFiles).isEmpty();
    }

    @Test
    void systemAccountMigration_mustNotPromoteUsersWithApiTokens() throws IOException {
        String migration = Files.readString(migrationPath("V43__user_account_system_account.sql"));

        assertThat(migration).contains("FROM api_token");
        assertThat(migration).contains("api_token.user_id = user_account.id");
    }

    @Test
    void systemAccountMigration_mustNotPromoteUsersWithRolesOrNamespaceMemberships() throws IOException {
        String migration = Files.readString(migrationPath("V43__user_account_system_account.sql"));

        assertThat(migration).contains("FROM user_role_binding");
        assertThat(migration).contains("user_role_binding.user_id = user_account.id");
        assertThat(migration).contains("FROM namespace_member");
        assertThat(migration).contains("namespace_member.user_id = user_account.id");
    }

    @Test
    void systemAccountMigration_mustPromoteLegacyBuiltinPublisherSafely() throws IOException {
        String migration = Files.readString(migrationPath("V43__user_account_system_account.sql"));

        assertThat(migration).contains("SkillHub Built-in Publisher");
        assertThat(migration).contains("builtin-skill-publisher@example.invalid");
        assertThat(migration).contains("legacy_namespace.slug = 'global'");
        assertThat(migration).contains("legacy_member.role = 'OWNER'");
        assertThat(migration).contains("bad_member.user_id = user_account.id");
        assertThat(migration).contains("bad_namespace.slug <> 'global'");
    }

    private List<Path> migrationFiles() throws IOException {
        Path mainSources = repoRoot().resolve("server/skillhub-app/src/main");
        List<Path> files = new ArrayList<>();
        addMigrationFiles(mainSources.resolve("resources/db/migration"), ".sql", files);
        addMigrationFiles(mainSources.resolve("java/db/migration"), ".java", files);
        return files;
    }

    private void addMigrationFiles(Path root, String suffix, List<Path> files) throws IOException {
        if (!Files.isDirectory(root)) {
            return;
        }
        try (var stream = Files.list(root)) {
            stream.filter(path -> path.getFileName().toString().endsWith(suffix))
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .forEachOrdered(files::add);
        }
    }

    private Path repoRoot() {
        return Path.of("").toAbsolutePath().getParent().getParent();
    }

    private String relativeToRepo(Path file) {
        return repoRoot().relativize(file).toString();
    }

    private Path migrationPath(String fileName) {
        return repoRoot()
                .resolve("server")
                .resolve("skillhub-app")
                .resolve("src/main/resources/db/migration")
                .resolve(fileName);
    }
}
