package tools.vitruv.framework.vsum.branch;

import org.eclipse.emf.common.util.URI;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.MergeCommand;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for {@link MergedVsumState}. Each test starts from a base commit on main with two
 * models, from which the branch feature is created.
 */
class MergedVsumStateTest {

    private static final String MAIN_UUIDS = ".vitruvius/vsum/main/uuid.uuid";

    @TempDir
    Path repoRoot;

    private Git git;

    @BeforeEach
    void createBaseCommit() throws Exception {
        git = Git.init().setDirectory(repoRoot.toFile()).setInitialBranch("main").call();
        write("a.model", "a-base");
        write("b.model", "b-base");
        writeVsumData("main", "main-uuids");
        commit("base");
        git.branchCreate().setName("feature").call();
    }

    @AfterEach
    void closeRepository() {
        git.close();
    }

    @Test
    @DisplayName("a fast-forward commits the source's V-SUM data as the target's")
    void fastForwardTakesSourceData() throws Exception {
        onFeature(() -> {
            write("a.model", "a-feature");
            writeVsumData("feature", "feature-uuids");
            commit("feature: change a");
        });
        git.merge().include(git.getRepository().resolve("feature")).call();

        MergedVsumState.Owner owner = update();

        assertEquals(MergedVsumState.Owner.SOURCE, owner);
        assertEquals("feature-uuids", committed(MAIN_UUIDS));
    }

    @Test
    @DisplayName("a merge commit that took over the source's models takes over its V-SUM data")
    void mergeOfSourceModelsTakesSourceData() throws Exception {
        onFeature(() -> {
            write("a.model", "a-feature");
            writeVsumData("feature", "feature-uuids");
            commit("feature: change a");
        });
        write("README", "only a non-model file changed on main");
        commit("main: add README");
        mergeFeature();

        MergedVsumState.Owner owner = update();

        assertEquals(MergedVsumState.Owner.SOURCE, owner);
        assertEquals("feature-uuids", committed(MAIN_UUIDS));
    }

    @Test
    @DisplayName("a merge commit that kept the target's models keeps its V-SUM data")
    void mergeOfTargetModelsKeepsTargetData() throws Exception {
        onFeature(() -> {
            write("README", "only a non-model file changed on feature");
            commit("feature: add README");
        });
        write("a.model", "a-main");
        writeVsumData("main", "main-uuids-2");
        commit("main: change a");
        mergeFeature();

        MergedVsumState.Owner owner = update();

        assertEquals(MergedVsumState.Owner.TARGET, owner);
        assertEquals("main-uuids-2", committed(MAIN_UUIDS));
    }

    @Test
    @DisplayName("a merge commit that combined model changes of both branches matches no V-SUM data")
    void mergeOfBothBranchesModelsMatchesNoData() throws Exception {
        changeModelsOnBothBranches();
        mergeFeature();

        MergedVsumState.Owner owner = update();

        assertEquals(MergedVsumState.Owner.NONE, owner);
        assertEquals("main-uuids-2", committed(MAIN_UUIDS));
    }

    @Test
    @DisplayName("a merge commit that wrote the target's V-SUM data keeps it")
    void mergeThatWroteTargetDataKeepsIt() throws Exception {
        changeModelsOnBothBranches();
        git.merge().include(git.getRepository().resolve("feature"))
                .setFastForward(MergeCommand.FastForwardMode.NO_FF).setCommit(false).call();
        writeVsumData("main", "merged-uuids");
        commit("merge feature with its V-SUM data");

        MergedVsumState.Owner owner = update();

        assertEquals(MergedVsumState.Owner.TARGET, owner);
        assertEquals("merged-uuids", committed(MAIN_UUIDS));
    }

    @Test
    @DisplayName("an unknown commit is rejected")
    void rejectsUnknownCommit() {
        assertThrows(IOException.class,
                () -> new MergedVsumState(repoRoot).update("no-such-commit", "feature", "main"));
    }

    private void changeModelsOnBothBranches() throws Exception {
        onFeature(() -> {
            write("b.model", "b-feature");
            writeVsumData("feature", "feature-uuids");
            commit("feature: change b");
        });
        write("a.model", "a-main");
        writeVsumData("main", "main-uuids-2");
        commit("main: change a");
    }

    private MergedVsumState.Owner update() throws Exception {
        String head = git.getRepository().resolve("HEAD").getName();
        return new MergedVsumState(repoRoot).update(head, "feature", "main");
    }

    private void mergeFeature() throws Exception {
        git.merge().include(git.getRepository().resolve("feature"))
                .setFastForward(MergeCommand.FastForwardMode.NO_FF).setMessage("merge feature").call();
    }

    private void onFeature(GitAction action) throws Exception {
        git.checkout().setName("feature").call();
        action.run();
        git.checkout().setName("main").call();
    }

    private void writeVsumData(String branch, String uuids) throws Exception {
        String models = URI.createFileURI(repoRoot.resolve("a.model").toString()) + "\n"
                + URI.createFileURI(repoRoot.resolve("b.model").toString()) + "\n";
        write(".vitruvius/vsum/" + branch + "/models.models", models);
        write(".vitruvius/vsum/" + branch + "/uuid.uuid", uuids);
    }

    private void write(String path, String content) throws Exception {
        Path file = repoRoot.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private void commit(String message) throws Exception {
        git.add().addFilepattern(".").call();
        git.commit().setMessage(message).setAuthor("test", "test@test").call();
    }

    private String committed(String path) throws Exception {
        Repository repository = git.getRepository();
        try (RevWalk walk = new RevWalk(repository);
             TreeWalk tree = TreeWalk.forPath(repository, path,
                     walk.parseCommit(repository.resolve("HEAD")).getTree())) {
            return new String(repository.open(tree.getObjectId(0)).getBytes(), StandardCharsets.UTF_8);
        }
    }

    @FunctionalInterface
    private interface GitAction {
        void run() throws Exception;
    }
}
