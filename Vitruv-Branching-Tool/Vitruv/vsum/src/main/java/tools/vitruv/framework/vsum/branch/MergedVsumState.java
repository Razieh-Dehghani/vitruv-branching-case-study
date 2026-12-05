package tools.vitruv.framework.vsum.branch;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import org.eclipse.emf.common.util.URI;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;

/**
 * Gives the target branch of a merge that Git made, e.g. with {@code git merge}, the V-SUM data
 * (UUIDs, correspondences) that belongs to the merged models.
 *
 * <p>Git merges the model files, but every branch keeps its own V-SUM data in
 * {@code .vitruvius/vsum/<branch>/}. If the merged models are the source branch's models, as
 * after a fast-forward, the source branch's V-SUM data belongs to them and is committed as the
 * target branch's. If they are the target branch's models, or the merge already committed V-SUM
 * data for the target branch, the target's V-SUM data belongs to them. Otherwise Git combined
 * model changes of both branches, and neither branch's V-SUM data belongs to the result.
 */
public class MergedVsumState {

  /** Whose V-SUM data belongs to the merged models. */
  public enum Owner { SOURCE, TARGET, NONE }

  private static final String VSUM_DIR = ".vitruvius/vsum/";
  private static final String MODELS_FILE = "models.models";

  private final Path repoRoot;
  private final CommittedVsumState committedVsumState;

  /**
   * Creates the merge state handling for the given repository.
   *
   * @param repoRoot the root directory of the Git repository
   */
  public MergedVsumState(Path repoRoot) {
    this.repoRoot = repoRoot.toAbsolutePath().normalize();
    this.committedVsumState = new CommittedVsumState(this.repoRoot);
  }

  /**
   * Commits the source branch's V-SUM data as the target branch's if the merged models are the
   * source branch's models.
   *
   * @param mergedCommit the merge commit, or for a fast-forward the source branch's tip
   * @param sourceBranch the branch that was merged in
   * @param targetBranch the branch that received the merge
   * @return whose V-SUM data belongs to the merged models
   * @throws IOException if {@code mergedCommit} is not a commit of the repository
   */
  public Owner update(String mergedCommit, String sourceBranch, String targetBranch)
      throws IOException, GitAPIException {
    try (Git git = Git.open(repoRoot.toFile());
         RevWalk walk = new RevWalk(git.getRepository())) {
      Repository repository = git.getRepository();
      ObjectId mergedId = repository.resolve(mergedCommit);
      if (mergedId == null) {
        throw new IOException("Unknown commit: " + mergedCommit);
      }
      RevCommit merged = walk.parseCommit(mergedId);
      RevCommit source = merged.getParentCount() > 1 ? walk.parseCommit(merged.getParent(1)) : merged;

      Set<String> models = modelPaths(repository, merged, targetBranch);
      models.addAll(modelPaths(repository, source, sourceBranch));
      if (sameObjects(repository, merged, source, models)) {
        committedVsumState.commit(git, source, sourceBranch, targetBranch);
        return Owner.SOURCE;
      }
      RevCommit target = walk.parseCommit(merged.getParent(0));
      boolean mergeKeptTargetModels = sameObjects(repository, merged, target, models);
      boolean mergeWroteTargetData =
          !sameObjects(repository, merged, target, Set.of(VSUM_DIR + targetBranch));
      return mergeKeptTargetModels || mergeWroteTargetData ? Owner.TARGET : Owner.NONE;
    }
  }

  /** The repository paths of the models listed in the branch's V-SUM data in the commit. */
  private Set<String> modelPaths(Repository repository, RevCommit commit, String branch)
      throws IOException {
    Set<String> paths = new HashSet<>();
    ObjectId modelsFile = objectAt(repository, commit, VSUM_DIR + branch + "/" + MODELS_FILE);
    if (modelsFile == null) {
      return paths;
    }
    String content = new String(repository.open(modelsFile).getBytes(), StandardCharsets.UTF_8);
    for (String line : content.split("\\R")) {
      if (line.isBlank()) {
        continue;
      }
      URI uri = URI.createURI(line.trim());
      if (!uri.isFile() || uri.isRelative()) {
        continue;
      }
      Path model = Path.of(uri.toFileString()).normalize();
      if (model.startsWith(repoRoot)) {
        paths.add(repoRoot.relativize(model).toString().replace('\\', '/'));
      }
    }
    return paths;
  }

  private static boolean sameObjects(Repository repository, RevCommit first, RevCommit second,
      Set<String> paths) throws IOException {
    for (String path : paths) {
      if (!Objects.equals(objectAt(repository, first, path), objectAt(repository, second, path))) {
        return false;
      }
    }
    return true;
  }

  private static ObjectId objectAt(Repository repository, RevCommit commit, String path)
      throws IOException {
    try (TreeWalk walk = TreeWalk.forPath(repository, path, commit.getTree())) {
      return walk == null ? null : walk.getObjectId(0);
    }
  }
}
