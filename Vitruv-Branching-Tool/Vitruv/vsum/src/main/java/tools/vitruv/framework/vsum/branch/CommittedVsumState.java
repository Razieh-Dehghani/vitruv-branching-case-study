package tools.vitruv.framework.vsum.branch;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.eclipse.jgit.treewalk.filter.PathFilter;
import tools.vitruv.framework.vsum.helper.VsumFileSystemLayout;

/**
 * Writes the V-SUM data committed for one branch ({@code .vitruvius/vsum/<branch>/}: model list,
 * UUIDs, correspondences, consistency metadata) to the working tree as the V-SUM data of another
 * branch.
 *
 * <p>A merge that makes a branch's models equal to another branch's models must also give it that
 * branch's V-SUM data, otherwise the models are loaded with UUIDs and correspondences that do not
 * belong to them. The data is read from a commit rather than from the working tree, so it is the
 * state that belongs to the committed models.
 */
final class CommittedVsumState {

  private static final Logger LOGGER = LogManager.getLogger(CommittedVsumState.class);
  private static final String VSUM_DIR = ".vitruvius/vsum/";

  private final Path repoRoot;

  CommittedVsumState(Path repoRoot) {
    this.repoRoot = repoRoot;
  }

  /**
   * Replaces the V-SUM data of {@code targetBranch} in the working tree with the data committed
   * for {@code sourceBranch} in {@code commit}. Leaves the target's data unchanged if the commit
   * holds no V-SUM data for {@code sourceBranch}.
   *
   * @return the repository-relative directory of the target's V-SUM data
   */
  String copy(Repository repository, ObjectId commit, String sourceBranch, String targetBranch)
      throws IOException {
    Map<String, byte[]> files = committedFiles(repository, commit, sourceBranch);
    Path sourceDir = repoRoot.resolve(VSUM_DIR + sourceBranch);
    Path targetDir = repoRoot.resolve(VSUM_DIR + targetBranch);
    if (!files.isEmpty()) {
      deleteDirectory(targetDir);
      for (Map.Entry<String, byte[]> file : files.entrySet()) {
        Path target = targetDir.resolve(file.getKey());
        Files.createDirectories(target.getParent());
        Files.write(target, file.getValue());
      }
      VsumFileSystemLayout.rebaseCorrespondenceHrefs(sourceDir, targetDir);
    }
    return VSUM_DIR + targetBranch;
  }

  /**
   * Writes the V-SUM data committed for {@code sourceBranch} in {@code commit} as the target
   * branch's V-SUM data and stages it, including deleted files.
   *
   * @return the repository-relative directory of the target's V-SUM data
   */
  String stage(Git git, ObjectId commit, String sourceBranch, String targetBranch)
      throws IOException, GitAPIException {
    String targetDir = copy(git.getRepository(), commit, sourceBranch, targetBranch);
    git.add().addFilepattern(targetDir).call();
    git.add().setUpdate(true).addFilepattern(targetDir).call();
    return targetDir;
  }

  /**
   * Commits the V-SUM data committed for {@code sourceBranch} in {@code commit} as the target
   * branch's V-SUM data, for a merge that took over the source branch's models unchanged.
   * Commits nothing if the target already has this data.
   */
  void commit(Git git, ObjectId commit, String sourceBranch, String targetBranch)
      throws IOException, GitAPIException {
    String targetDir = stage(git, commit, sourceBranch, targetBranch);
    if (!git.status().addPath(targetDir).call().hasUncommittedChanges()) {
      return;
    }
    git.commit()
        .setOnly(targetDir)
        .setMessage("[vitruvius] V-SUM state of '" + targetBranch + "' after merging '"
            + sourceBranch + "'\n\nVitruvius-System: true")
        .setNoVerify(true)
        .call();
    LOGGER.info("Committed V-SUM state of '{}' taken over from '{}'", targetBranch, sourceBranch);
  }

  /** The files of the branch's V-SUM data in the commit, by their path relative to its folder. */
  private static Map<String, byte[]> committedFiles(Repository repository, ObjectId commit,
      String branch) throws IOException {
    String folder = VSUM_DIR + branch;
    Map<String, byte[]> files = new LinkedHashMap<>();
    try (RevWalk walk = new RevWalk(repository);
         TreeWalk tree = new TreeWalk(repository)) {
      tree.addTree(walk.parseCommit(commit).getTree());
      tree.setRecursive(true);
      tree.setFilter(PathFilter.create(folder));
      while (tree.next()) {
        String relativePath = tree.getPathString().substring(folder.length() + 1);
        files.put(relativePath, repository.open(tree.getObjectId(0)).getBytes());
      }
    }
    return files;
  }

  private static void deleteDirectory(Path directory) throws IOException {
    if (!Files.exists(directory)) {
      return;
    }
    try (Stream<Path> paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.delete(path);
      }
    }
  }
}
