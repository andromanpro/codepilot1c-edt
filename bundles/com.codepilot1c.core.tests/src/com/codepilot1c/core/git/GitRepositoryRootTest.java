package com.codepilot1c.core.git;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.google.gson.JsonObject;
import com.google.gson.JsonArray;
import com.google.gson.Gson;
import com.codepilot1c.core.jira.JiraCommitHistory;

/** Actual Git operations; the eval runner supplies an EDT cache with a stale parent mapping. */
public class GitRepositoryRootTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private Path parent;
    private Path child;
    private GitService service;

    @Before public void prepare() throws Exception {
        parent = temporary.newFolder("parent").toPath();
        git(parent, "init");
        child = Files.createDirectories(parent.resolve("nested"));
        git(child, "init");
        System.setProperty("codepilot.test.cached.repo", parent.toString());
        service = new GitService(() -> child);
    }

    @After public void clearCacheFixture() {
        System.clearProperty("codepilot.test.cached.repo");
    }

    @Test public void committedFileReadsExactLocalObjectsAndLeavesDirtyWorktreeAlone() throws Exception {
        git(child, "config", "user.name", "Test User");
        git(child, "config", "user.email", "test@example.com");
        git(child, "config", "core.autocrlf", "false");
        git(child, "config", "commit.gpgsign", "false");
        Path template = Files.createDirectories(child.resolve("src/CommonTemplates/Print")).resolve("Template.mxlx");
        String path = "src/CommonTemplates/Print/Template.mxlx";
        Files.writeString(template, "Base template\n", StandardCharsets.UTF_8);
        git(child, "add", path);
        git(child, "commit", "-m", "Base template");
        String base = git(child, "rev-parse", "HEAD").strip();
        Files.writeString(template, "Head template\n", StandardCharsets.UTF_8);
        git(child, "add", path);
        git(child, "commit", "-m", "Head template");
        String head = git(child, "rev-parse", "HEAD").strip();
        Files.writeString(template, "Manual edit\n", StandardCharsets.UTF_8);
        var context = new GitContextResolution("Fixture", child, child, child, "test");

        assertEquals("Base template\n", service.committedFile(context, base, path, 1024));
        assertEquals("Head template\n", service.committedFile(context, head, path, 1024));
        assertThrows(GitToolException.class, () -> service.committedFile(context, "HEAD", path, 1024));
        assertThrows(GitToolException.class, () -> service.committedFile(context, base, path, 1));
        assertEquals("Manual edit\n", Files.readString(template, StandardCharsets.UTF_8));
        assertEquals(head, git(child, "rev-parse", "HEAD").strip());
    }

    @Test public void historyDistinguishesVerifiedDeliveryFromAnOlderLineAndAnEditedBuffer() throws Exception {
        configureIdentity();
        String path = "src/CommonModules/Итоги/Module.bsl";
        Path source = child.resolve(path);
        Files.createDirectories(source.getParent());
        String first = "Функция Итог()\n    Возврат 1;\nКонецФункции\n";
        String second = first.replace("1;", "2;");
        String initial = commitSource(path, first, "Initial module");
        String accepted = commitSource(path, second, "Accepted change");
        Path workspace = temporary.newFolder("history").toPath();
        Path report = record(workspace, accepted, path, digest(second), "First review");
        var git = new GitService(() -> child, () -> null, () -> new JiraCommitHistory(workspace));

        var full = git.inspect("history-test", GitOperation.LINE_HISTORY, null,
                Map.of("file_path", path, "line", 2, "head_ref", accepted));
        assertEquals("verified_source_and_delivery", full.get("evidence").getAsString());
        assertEquals(accepted, full.getAsJsonObject("origin").get("commit").getAsString());
        assertEquals("TEST-1", full.getAsJsonArray("deliveries").get(0).getAsJsonObject().get("jira_key").getAsString());
        var partial = git.inspect("history-test", GitOperation.LINE_HISTORY, null, Map.of("file_path", path, "line", 1));
        assertEquals("commit_only", partial.get("evidence").getAsString());
        assertEquals(initial, partial.getAsJsonObject("origin").get("commit").getAsString());

        String originalReceipt = Files.readString(report);
        String candidate = commitSource(path, second.replace("2;", "3;"), "Candidate");
        var review = git.inspect("history-test", GitOperation.REVIEW_SINCE_ACCEPTANCE, null, Map.of("head_ref", candidate));
        assertEquals(accepted, review.get("base_commit").getAsString());
        assertEquals("First review", review.getAsJsonObject("previous_review_report").get("markdown").getAsString());
        assertEquals(1, review.getAsJsonArray("changed_paths").size());
        assertEquals(originalReceipt, Files.readString(report));

        assertThrows(GitToolException.class, () -> git.inspect("history-test", GitOperation.LINE_HISTORY, null,
                Map.of("file_path", "../Module.bsl", "line", 1)));
        assertThrows(GitToolException.class, () -> git.inspect("history-test", GitOperation.LINE_HISTORY, null,
                Map.of("file_path", path, "line", 2.5)));
        var stale = assertThrows(GitToolException.class,
                () -> git.inspectSelectedLine("history-test", null, path, 2, "Редакция в буфере"));
        assertEquals(GitErrorCode.SOURCE_CHANGED, stale.getCode());
    }

    @Test public void repeatReviewSkipsUnrelatedHistoryAndDoesNotCertifyADifferentBlob() throws Exception {
        configureIdentity();
        String path = "src/Module.bsl";
        Files.createDirectories(child.resolve("src"));
        String base = commitSource(path, "Сообщить(1);\n", "Base");
        String side = commitSource(path, "Сообщить(2);\n", "Side commit");
        git(child, "checkout", "-b", "candidate", base);
        String head = commitSource(path, "Сообщить(3);\n", "Candidate");
        Path workspace = temporary.newFolder("other-history").toPath();
        record(workspace, side, path, digest("Сообщить(2);\n"), "Separate branch");
        var git = new GitService(() -> child, () -> null, () -> new JiraCommitHistory(workspace));
        var missing = git.inspect("history-test", GitOperation.REVIEW_SINCE_ACCEPTANCE, null, Map.of("head_ref", head));
        assertEquals("no_verified_ancestor", missing.get("baseline_status").getAsString());
        record(workspace, head, path, digest("Сообщить(9);\n"), "Conflicting file version");
        var history = git.inspect("history-test", GitOperation.LINE_HISTORY, null, Map.of("file_path", path, "line", 1));
        assertEquals("verified_commit_delivery_source_unconfirmed", history.get("evidence").getAsString());
    }

    private void configureIdentity() throws Exception {
        git(child, "config", "user.name", "Test User");
        git(child, "config", "user.email", "test@example.com");
        git(child, "config", "core.autocrlf", "false");
        git(child, "config", "commit.gpgsign", "false");
    }

    private String commitSource(String path, String content, String subject) throws Exception {
        Files.writeString(child.resolve(path), content, StandardCharsets.UTF_8);
        git(child, "add", "--", path);
        git(child, "commit", "-m", subject);
        return git(child, "rev-parse", "HEAD").strip();
    }

    private Path record(Path workspace, String commit, String source, String hash, String report) throws Exception {
        String job = "80353801-2f19-4e31-b68b-789bff36dfe1";
        String scope = digest(child.toRealPath().toString());
        JsonObject sources = new JsonObject();
        sources.addProperty(source, hash);
        JsonArray files = new JsonArray();
        files.add(source);
        JsonObject notes = new JsonObject();
        notes.addProperty("job_id", job);
        notes.addProperty("accepted_at", "2026-12-03T08:00:00Z");
        notes.addProperty("artifact_sha256", digest("accepted artifact"));
        notes.addProperty("markdown", report);
        notes.add("changed_source_sha256", sources);
        notes.add("confirmed_changed_files", files);
        var receipt = new JiraCommitHistory.Receipt(scope, commit, "https://git.example.test/team/repo/commit/" + commit,
                "TEST-1", "https://team.atlassian.net/browse/TEST-1", "a".repeat(64),
                "[EDF-" + "b".repeat(32) + "-delivery]", "c".repeat(64), notes);
        Path directory = Files.createDirectories(workspace.resolve("jira-commit-history").resolve(scope));
        return Files.writeString(directory.resolve(commit + "-" + job + ".json"), new Gson().toJson(receipt));
    }

    private static String digest(String text) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    @Test public void nestedRepositoryWinsOverCachedParent() throws Exception {
        assertRoot(child, child);
    }

    @Test public void nestedSubdirectoryResolvesNearestRepository() throws Exception {
        assertRoot(Files.createDirectories(child.resolve("src/modules")), child);
    }

    @Test public void relativePathUsesContextProject() throws Exception {
        assertRoot(Path.of("."), child);
    }

    @Test public void projectWithoutOwnRepositoryUsesParent() throws Exception {
        assertRoot(Files.createDirectories(parent.resolve("other-project/src")), parent);
    }

    @Test public void linkedWorktreeGitFileResolvesItsOwnRoot() throws Exception {
        git(child, "config", "user.name", "Test User");
        git(child, "config", "user.email", "test@example.com");
        Files.writeString(child.resolve("seed.txt"), "seed");
        git(child, "add", "seed.txt");
        git(child, "commit", "-m", "Seed");
        Path worktree = parent.resolve("linked");
        git(child, "worktree", "add", "-b", "linked", worktree.toString());
        assertTrue(Files.isRegularFile(worktree.resolve(".git")));
        assertRoot(worktree, worktree);
    }

    @Test public void mutationStagesOnlyTheSelectedRepository() throws Exception {
        Files.writeString(child.resolve("selected.txt"), "nested");
        Files.writeString(parent.resolve("selected.txt"), "parent");
        service.mutate("root-test-add", GitOperation.ADD, child, Map.of("paths", java.util.List.of("selected.txt")));
        assertEquals("selected.txt", git(child, "diff", "--cached", "--name-only").trim());
        assertEquals("", git(parent, "diff", "--cached", "--name-only").trim());
    }

    @Test public void unrelatedDirectoryRejectsCachedRepository() throws Exception {
        Path outside = temporary.newFolder("outside").toPath();
        try {
            service.inspect("root-test-invalid", GitOperation.STATUS, outside, Map.of());
            fail("A stale cache must not authorize Git operations on another repository");
        } catch (GitToolException expected) {
            assertTrue(expected.getMessage().contains("not a git repository"));
        }
    }

    private void assertRoot(Path input, Path expected) throws Exception {
        JsonObject result = service.inspect("root-test", GitOperation.STATUS, input, Map.of());
        Path actual = Path.of(result.get("repo_root").getAsString());
        assertEquals(expected.toRealPath(), actual.toRealPath());
    }

    private static String git(Path directory, String... arguments) throws Exception {
        java.util.List<String> command = new java.util.ArrayList<>();
        command.add("git");
        command.addAll(java.util.List.of(arguments));
        Process process = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(output, 0, process.waitFor());
        return output;
    }
}
