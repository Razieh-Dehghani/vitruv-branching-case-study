package tools.vitruv.framework.vsum.branch;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for {@link CommittedVsumState}.
 */
class CommittedVsumStateTest {

    @TempDir
    Path repoRoot;

    private Git git;

    @BeforeEach
    void initRepository() throws Exception {
        git = Git.init().setDirectory(repoRoot.toFile()).setInitialBranch("main").call();
    }

    @AfterEach
    void closeRepository() {
        git.close();
    }

    @Test
    @DisplayName("replaces the target's V-SUM data with the data committed for the source")
    void replacesTargetDataWithCommittedSourceData() throws Exception {
        write(".vitruvius/vsum/feature/uuid.uuid", "feature-uuids");
        write(".vitruvius/vsum/feature/consistencymetadata/meta", "feature-meta");
        ObjectId commit = commitAll();
        write(".vitruvius/vsum/main/uuid.uuid", "stale-main-uuids");
        write(".vitruvius/vsum/main/stale-file", "stale");

        String targetDir = new CommittedVsumState(repoRoot)
                .copy(git.getRepository(), commit, "feature", "main");

        assertEquals(".vitruvius/vsum/main", targetDir);
        assertEquals("feature-uuids", read(".vitruvius/vsum/main/uuid.uuid"));
        assertEquals("feature-meta", read(".vitruvius/vsum/main/consistencymetadata/meta"));
        assertFalse(Files.exists(repoRoot.resolve(".vitruvius/vsum/main/stale-file")));
    }

    @Test
    @DisplayName("takes the committed data, not the source's working tree")
    void takesCommittedDataNotWorkingTree() throws Exception {
        write(".vitruvius/vsum/feature/uuid.uuid", "committed");
        ObjectId commit = commitAll();
        write(".vitruvius/vsum/feature/uuid.uuid", "uncommitted");

        new CommittedVsumState(repoRoot).copy(git.getRepository(), commit, "feature", "main");

        assertEquals("committed", read(".vitruvius/vsum/main/uuid.uuid"));
    }

    @Test
    @DisplayName("leaves the target's data unchanged when the commit holds no data for the source")
    void keepsTargetDataWithoutCommittedSourceData() throws Exception {
        write("model.xmi", "<model/>");
        ObjectId commit = commitAll();
        write(".vitruvius/vsum/main/uuid.uuid", "main-uuids");

        new CommittedVsumState(repoRoot).copy(git.getRepository(), commit, "feature", "main");

        assertEquals("main-uuids", read(".vitruvius/vsum/main/uuid.uuid"));
    }

    @Test
    @DisplayName("rebases relative correspondence links when the branch folders differ in depth")
    void rebasesCorrespondenceLinks() throws Exception {
        write(".vitruvius/vsum/feature/x/correspondences.correspondence",
                "<c href=\"../../../../example.model#/0\"/>");
        ObjectId commit = commitAll();

        new CommittedVsumState(repoRoot).copy(git.getRepository(), commit, "feature/x", "main");

        assertEquals("<c href=\"../../../example.model#/0\"/>",
                read(".vitruvius/vsum/main/correspondences.correspondence"));
    }

    @Test
    @DisplayName("commits the target's V-SUM data without other staged changes")
    void commitsOnlyTheTargetData() throws Exception {
        write(".vitruvius/vsum/feature/uuid.uuid", "feature-uuids");
        ObjectId commit = commitAll();
        write("notes.txt", "staged by the user");
        git.add().addFilepattern("notes.txt").call();

        new CommittedVsumState(repoRoot).commit(git, commit, "feature", "main");

        assertEquals("feature-uuids", committed(".vitruvius/vsum/main/uuid.uuid"));
        assertTrue(git.status().call().getAdded().contains("notes.txt"),
                "the user's staged change must stay staged");
    }

    @Test
    @DisplayName("creates no commit when the target already has the source's data")
    void createsNoCommitWithoutChanges() throws Exception {
        write(".vitruvius/vsum/feature/uuid.uuid", "uuids");
        write(".vitruvius/vsum/main/uuid.uuid", "uuids");
        ObjectId commit = commitAll();

        new CommittedVsumState(repoRoot).commit(git, commit, "feature", "main");

        assertEquals(commit, git.getRepository().resolve("HEAD"));
    }

    private String committed(String path) throws Exception {
        Repository repository = git.getRepository();
        try (RevWalk walk = new RevWalk(repository);
             TreeWalk tree = TreeWalk.forPath(repository, path,
                     walk.parseCommit(repository.resolve("HEAD")).getTree())) {
            return new String(repository.open(tree.getObjectId(0)).getBytes(), StandardCharsets.UTF_8);
        }
    }

    private void write(String path, String content) throws Exception {
        Path file = repoRoot.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private String read(String path) throws Exception {
        return Files.readString(repoRoot.resolve(path));
    }

    private ObjectId commitAll() throws Exception {
        git.add().addFilepattern(".").call();
        return git.commit().setMessage("commit").setAuthor("test", "test@test").call().getId();
    }
}
