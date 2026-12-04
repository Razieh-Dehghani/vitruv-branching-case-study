package tools.vitruv.branchingcasestudy.vsum.util.base;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.revwalk.filter.RevFilter;
import org.eclipse.jgit.treewalk.TreeWalk;

/**
 * Exports the state of the V-SUM directly after a merge, for the semantic-conflict detection study (llm-study/).
 *
 * <p>Inactive unless the system property {@code mergeExport.dir} is set, e.g.
 * {@code ./mvnw verify -DmergeExport.dir=/abs/path/exports}. Normal test runs are not affected.
 *
 * <p>Layout: {@code <dir>/<scenario>/merge<k>/} with
 * <ul>
 *   <li>{@code meta.properties}: scenario, stage, merge status, source and target branch, commit SHAs;</li>
 *   <li>{@code states/base/}, {@code states/source/}, {@code states/target/}: the committed trees of the merge base and of
 *       both branch heads directly before the merge (models, correspondences, change logs, Vitruvius metadata);</li>
 *   <li>{@code states/merged/}: the working tree directly after the merge, without {@code .git}.</li>
 * </ul>
 * Call {@link #beforeMerge} directly before and {@link #export} directly after each merge.
 */
public final class MergeStateExporter {

    public static final String PROPERTY = "mergeExport.dir";

    private static final Map<String, Integer> STAGES = new HashMap<>();

    private MergeStateExporter() {}

    public static boolean isActive() {
        String dir = System.getProperty(PROPERTY);
        return dir != null && !dir.isBlank();
    }

    /** Pending stage directory and meta data per scenario, written by beforeMerge and completed by export. */
    private static final Map<String, Path> PENDING = new HashMap<>();
    private static final Map<String, String> PENDING_META = new HashMap<>();

    /**
     * Exports the merge base and both branch heads. Must be called directly before the merge.
     *
     * @param git          the Git handle of the test
     * @param scenarioId   scenario ID as in the paper, e.g. "A4" or "B6"
     * @param sourceBranch the branch that will be merged into the checked-out branch
     */
    public static void beforeMerge(Git git, String scenarioId, String sourceBranch) {
        if (!isActive()) return;
        try {
            int stage = STAGES.merge(scenarioId, 1, Integer::sum);
            Path out = Path.of(System.getProperty(PROPERTY)).resolve(scenarioId).resolve("merge" + stage);
            deleteRecursively(out);
            Files.createDirectories(out);

            Repository repo = git.getRepository();
            String targetBranch = repo.getBranch();
            ObjectId source = repo.resolve("refs/heads/" + sourceBranch);
            ObjectId target = repo.resolve("refs/heads/" + targetBranch);
            ObjectId base;
            try (RevWalk walk = new RevWalk(repo)) {
                walk.setRevFilter(RevFilter.MERGE_BASE);
                walk.markStart(walk.parseCommit(source));
                walk.markStart(walk.parseCommit(target));
                RevCommit b = walk.next();
                base = b != null ? b.getId() : null;
            }
            dumpTree(repo, base, out.resolve("states/base"));
            dumpTree(repo, source, out.resolve("states/source"));
            dumpTree(repo, target, out.resolve("states/target"));

            PENDING.put(scenarioId, out);
            PENDING_META.put(scenarioId, "scenario=" + scenarioId + "\n"
                + "stage=merge" + stage + "\n"
                + "source=" + sourceBranch + "\n"
                + "target=" + targetBranch + "\n"
                + "sourceSha=" + source.getName() + "\n"
                + "targetSha=" + target.getName() + "\n"
                + "baseSha=" + (base != null ? base.getName() : "") + "\n");
        } catch (Exception e) {
            // The export must never influence the outcome of a scenario.
            System.err.println("[MergeStateExporter] pre-merge export of " + scenarioId + " failed: " + e);
        }
    }

    /**
     * Exports the merged working tree. Must be called directly after the merge. Fast-forward merges merge nothing,
     * so their pre-merge export is removed again.
     *
     * @param repoRoot   the repository / V-SUM storage folder of the test
     * @param scenarioId scenario ID as in the paper
     * @param status     the merge status returned by the merge manager, as string
     */
    public static void export(Path repoRoot, String scenarioId, String status) {
        if (!isActive()) return;
        Path out = PENDING.remove(scenarioId);
        String meta = PENDING_META.remove(scenarioId);
        if (out == null) return;
        try {
            if ("FAST_FORWARD".equals(status)) {
                deleteRecursively(out);
                return;
            }
            copyWorktree(repoRoot, out.resolve("states/merged"));
            Files.writeString(out.resolve("meta.properties"), meta + "status=" + status + "\n", StandardCharsets.UTF_8);
        } catch (Exception e) {
            System.err.println("[MergeStateExporter] export of " + scenarioId + " failed: " + e);
        }
    }

    private static void deleteRecursively(Path p) throws IOException {
        if (!Files.exists(p)) return;
        try (Stream<Path> paths = Files.walk(p)) {
            for (Path q : (Iterable<Path>) paths.sorted(Comparator.reverseOrder())::iterator) Files.delete(q);
        }
    }

    private static void copyWorktree(Path from, Path to) throws IOException {
        try (Stream<Path> paths = Files.walk(from)) {
            for (Path p : (Iterable<Path>) paths::iterator) {
                Path rel = from.relativize(p);
                if (rel.toString().isEmpty() || rel.startsWith(".git")) continue;
                Path target = to.resolve(rel.toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(target);
                } else {
                    Files.createDirectories(target.getParent());
                    Files.copy(p, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    /** Writes all files of the tree of the given commit to the target directory. */
    private static void dumpTree(Repository repo, ObjectId commitId, Path to) throws IOException {
        Files.createDirectories(to);
        if (commitId == null) return;
        try (RevWalk walk = new RevWalk(repo); TreeWalk tw = new TreeWalk(repo)) {
            RevCommit commit = walk.parseCommit(commitId);
            tw.addTree(commit.getTree());
            tw.setRecursive(true);
            while (tw.next()) {
                Path target = to.resolve(tw.getPathString());
                Files.createDirectories(target.getParent());
                try (OutputStream os = Files.newOutputStream(target)) {
                    repo.open(tw.getObjectId(0)).copyTo(os);
                }
            }
        }
    }
}
