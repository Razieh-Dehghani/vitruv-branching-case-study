package tools.vitruv.framework.vsum.branch.merge;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevSort;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.EmptyTreeIterator;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.eclipse.jgit.treewalk.filter.AndTreeFilter;
import org.eclipse.jgit.treewalk.filter.PathFilter;
import org.eclipse.jgit.treewalk.filter.TreeFilter;

import tools.vitruv.change.interaction.InteractionResultProvider;
import tools.vitruv.change.propagation.ChangePropagationSpecification;
import tools.vitruv.framework.vsum.VirtualModelBuilder;
import tools.vitruv.framework.vsum.internal.InternalVirtualModel;

/**
 * Utility to load VSUM state from a specific Git commit.
 * Used by the semantic merge engine to instantiate the target branch state.
 */
public class GitStateLoader {

    private static final Logger LOGGER = LogManager.getLogger(GitStateLoader.class);
    private static final String VSUM_DATA_DIR = ".vitruvius/vsum";
    private static final String MODELS_FILE = "models.models";
    private static final String UUID_FILE = "uuid.uuid";
    private static final String CORRESPONDENCE_FILE = "correspondences.correspondence";

    private final Path repoRoot;

    public GitStateLoader(Path repoRoot) {
        this.repoRoot = repoRoot;
    }

    /**
     * Checks out the files of a specific commit into a temporary directory, from which
     * {@link #loadVsumFromDir} can load the commit's VSUM.
     *
     * <p>A commit holds the VSUM data of several branches ({@code .vitruvius/vsum/<branch>/}), but
     * only one of them belongs to the commit's models. The directory is made a git repository on
     * that branch, because the VSUM loads the data of the branch its folder's repository is on.
     *
     * @param commitSha the commit to load
     * @param tempDir   the temporary directory to check out into
     * @throws IOException     if file operations fail
     * @throws GitAPIException if Git operations fail
     */
    public void checkoutStateAtCommit(String commitSha, Path tempDir) throws IOException, GitAPIException {
        LOGGER.info("Checking out state at commit {} into {}", commitSha.substring(0, 7), tempDir);

        // Use JGit to read the commit's tree and extract files to tempDir.
        // This avoids clone conflicts when the source repo has open file handles.
        Optional<String> vsumBranch;
        try (Git git = Git.open(repoRoot.toFile());
             RevWalk walk = new RevWalk(git.getRepository())) {
            var repo = git.getRepository();
            RevCommit revCommit = walk.parseCommit(repo.resolve(commitSha));

            try (var treeWalk = new TreeWalk(repo)) {
                treeWalk.addTree(revCommit.getTree());
                treeWalk.setRecursive(true);
                while (treeWalk.next()) {
                    String path = treeWalk.getPathString();
                    Path outFile = tempDir.resolve(path);
                    Files.createDirectories(outFile.getParent());

                    var objectId = treeWalk.getObjectId(0);
                    var loader = repo.open(objectId);
                    Files.write(outFile, loader.getBytes());
                }
            }
            vsumBranch = vsumBranchOf(repo, walk, revCommit);
        }
        initStateRepository(tempDir, vsumBranch.orElse(null));
    }

    /**
     * The branch whose VSUM data belongs to the models of a commit: every commit of a branch
     * commits that branch's VSUM data together with its models, so it is the branch whose VSUM
     * data the commit, or its nearest ancestor that changed any VSUM data, changed.
     */
    private static Optional<String> vsumBranchOf(Repository repo, RevWalk walk, RevCommit commit)
            throws IOException {
        walk.reset();
        walk.sort(RevSort.TOPO);
        walk.markStart(commit);
        for (RevCommit candidate : walk) {
            Optional<String> branch = vsumBranchChangedBy(repo, walk, candidate);
            if (branch.isPresent()) {
                return branch;
            }
        }
        return Optional.empty();
    }

    private static Optional<String> vsumBranchChangedBy(Repository repo, RevWalk walk, RevCommit commit)
            throws IOException {
        try (TreeWalk diff = new TreeWalk(repo)) {
            if (commit.getParentCount() > 0) {
                diff.addTree(walk.parseCommit(commit.getParent(0)).getTree());
            } else {
                diff.addTree(new EmptyTreeIterator());
            }
            diff.addTree(commit.getTree());
            diff.setRecursive(true);
            diff.setFilter(AndTreeFilter.create(PathFilter.create(VSUM_DATA_DIR), TreeFilter.ANY_DIFF));
            while (diff.next()) {
                Path changed = Path.of(diff.getPathString());
                String fileName = changed.getFileName().toString();
                if (fileName.equals(MODELS_FILE) || fileName.equals(UUID_FILE)) {
                    return Optional.of(Path.of(VSUM_DATA_DIR).relativize(changed.getParent())
                            .toString().replace('\\', '/'));
                }
            }
        }
        return Optional.empty();
    }

    /**
     * Makes the state directory a git repository on the given branch, with one commit, so that
     * the VSUM can resolve its branch when it is loaded from the directory.
     *
     * @param branch the branch, or {@code null} for git's default branch if the state holds no
     *               VSUM data
     */
    private static void initStateRepository(Path stateDir, String branch) throws IOException {
        try (Git stateGit = Git.init()
                .setDirectory(stateDir.toFile())
                .setInitialBranch(branch)
                .call()) {
            stateGit.add().addFilepattern(".").call();
            stateGit.commit()
                    .setMessage("merge-engine-init")
                    .setAllowEmpty(true)
                    .setAuthor("vitruvius-merge", "merge@vitruvius")
                    .call();
        } catch (GitAPIException e) {
            throw new IOException("failed to init scratch git repo in " + stateDir + ": " + e.getMessage(), e);
        }
    }

    private long countFiles(Path dir) throws IOException {
        try (var stream = Files.walk(dir)) {
            return stream.filter(Files::isRegularFile).count();
        }
    }

    /**
     * Creates a fresh VirtualModel from a VSUM stored on disk.
     *
     * @param vsumFolder a folder prepared by {@link #checkoutStateAtCommit}, or a copy of one,
     *                   containing the models and the VSUM data
     * @param specs      the change propagation specifications to register
     * @return an initialized InternalVirtualModel
     */
    public static InternalVirtualModel loadVsumFromDir(
            Path vsumFolder,
            Collection<ChangePropagationSpecification> specs,
            InteractionResultProvider interactionProvider) throws IOException {
        // Fix models.models and uuid.uuid in the BranchAwareVirtualModel layout
        // (.vitruvius/vsum/<branch>/) so the VSUM can find its model resources.
        relocateAllVsumData(vsumFolder);

        VirtualModelBuilder builder = new VirtualModelBuilder()
                .withStorageFolder(vsumFolder)
                .withUserInteractorForResultProvider(interactionProvider);
        for (ChangePropagationSpecification spec : specs) {
            builder.withChangePropagationSpecifications(spec);
        }
        return builder.buildAndInitialize();
    }

    /**
     * Fixes the per-branch VSUM data files in {@code .vitruvius/vsum/BRANCH/} so that
     * absolute URIs from the original directory are rewritten to reference the
     * actual {@code vsumFolder}. Branch names may contain {@code /}, so every folder holding a
     * model list is a branch's data folder.
     */
    private static void relocateAllVsumData(Path vsumFolder) throws IOException {
        Path vitruviusVsumDir = vsumFolder.resolve(VSUM_DATA_DIR);
        if (!Files.isDirectory(vitruviusVsumDir)) return;

        List<Path> branchDirs;
        try (var stream = Files.walk(vitruviusVsumDir)) {
            branchDirs = stream.filter(dir -> Files.isRegularFile(dir.resolve(MODELS_FILE))).toList();
        }
        for (Path branchDir : branchDirs) {
            relocateVsumData(branchDir, vsumFolder);
        }
    }

    /**
     * Installs the VSUM data (model list, UUIDs, correspondences) of the VSUM loaded from
     * {@code vsumFolder} as the VSUM data of {@code branch} in {@code repoRoot}, so that the models
     * copied from {@code vsumFolder} are loaded with the UUIDs and correspondences that belong to
     * them.
     *
     * @param vsumFolder a folder prepared by {@link #checkoutStateAtCommit}
     * @return the repository-relative paths of the written files
     */
    public static List<String> installVsumData(Path vsumFolder, Path repoRoot, String branch) throws IOException {
        String vsumBranch;
        try (Git git = Git.open(vsumFolder.toFile())) {
            vsumBranch = git.getRepository().getBranch();
        }
        Path source = vsumFolder.resolve(VSUM_DATA_DIR).resolve(vsumBranch);
        Path target = repoRoot.resolve(VSUM_DATA_DIR).resolve(branch);
        Files.createDirectories(target);
        List<String> written = new java.util.ArrayList<>();
        for (String fileName : List.of(MODELS_FILE, UUID_FILE, CORRESPONDENCE_FILE)) {
            Path file = source.resolve(fileName);
            if (!Files.exists(file)) continue;
            Files.copy(file, target.resolve(fileName), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            written.add(repoRoot.relativize(target.resolve(fileName)).toString().replace('\\', '/'));
        }
        relocateVsumData(target, repoRoot);
        return written;
    }

    /** Rewrites the URIs in a branch's VSUM data so they reference the models in {@code folder}. */
    private static void relocateVsumData(Path branchDir, Path folder) throws IOException {
        String folderUri = org.eclipse.emf.common.util.URI.createFileURI(
                folder.toAbsolutePath().toString()).toString();
        fixModelsFile(branchDir.resolve(MODELS_FILE), folder, folderUri);
        fixUuidFile(branchDir.resolve(UUID_FILE), folderUri);
        fixCorrespondenceFile(branchDir.resolve(CORRESPONDENCE_FILE), folderUri);
    }

    /**
     * Rewrites model resource URIs in a models.models file so they point to
     * files in {@code vsumFolder} instead of the original (stale) directory.
     */
    private static void fixModelsFile(Path modelsFile, Path vsumFolder, String folderUri) throws IOException {
        if (!Files.exists(modelsFile)) return;
        List<String> oldLines = Files.readAllLines(modelsFile);
        List<String> modelUris = new java.util.ArrayList<>();
        for (String oldLine : oldLines) {
            if (oldLine.isBlank()) continue;
            String fileName = oldLine.substring(oldLine.lastIndexOf('/') + 1);
            Path modelFile = vsumFolder.resolve(fileName);
            if (Files.exists(modelFile)) {
                modelUris.add(org.eclipse.emf.common.util.URI.createFileURI(
                        modelFile.toAbsolutePath().toString()).toString());
            }
        }
        Files.writeString(modelsFile, String.join(java.lang.System.lineSeparator(), modelUris)
                + java.lang.System.lineSeparator());
    }

    /** Rewrites uuid.uuid so HierarchicalId file URIs reference the new vsumFolder. */
    private static void fixUuidFile(Path uuidFile, String folderUri) throws IOException {
        if (!Files.exists(uuidFile)) return;
        List<String> lines = Files.readAllLines(uuidFile);
        List<String> fixedLines = new java.util.ArrayList<>();
        boolean changed = false;
        for (String line : lines) {
            if (line.isBlank()) continue;
            String fixed = line;
            if (line.contains("|") && line.contains("file:")) {
                String[] parts = line.split("\\|", 2);
                if (parts.length == 2) {
                    String idPart = parts[1];
                    int hashIdx = idPart.indexOf('#');
                    String resourceUri = hashIdx >= 0 ? idPart.substring(0, hashIdx) : idPart;
                    String fragment = hashIdx >= 0 ? idPart.substring(hashIdx) : "";
                    int lastSlash = resourceUri.lastIndexOf('/');
                    if (lastSlash >= 0) {
                        String fileName = resourceUri.substring(lastSlash + 1);
                        fixed = parts[0] + "|" + folderUri + "/" + fileName + fragment;
                        changed = true;
                    }
                }
            }
            fixedLines.add(fixed);
        }
        if (changed) {
            Files.writeString(uuidFile, String.join(java.lang.System.lineSeparator(), fixedLines)
                    + java.lang.System.lineSeparator());
        }
    }

    /** Rewrites href URIs in correspondences.correspondence to reference the new vsumFolder. */
    private static void fixCorrespondenceFile(Path corrFile, String folderUri) throws IOException {
        if (!Files.exists(corrFile)) return;
        String content = Files.readString(corrFile);
        String fixed = content.replaceAll(
                "file:/+[^\"]*?/([^/\"]+)(#[^\"]*)?\"",
                folderUri + "/$1$2\"");
        if (!fixed.equals(content)) {
            Files.writeString(corrFile, fixed);
        }
    }

    /**
     * Finds the merge base (common ancestor) of two commits using JGit.
     *
     * @param commit1 first commit SHA
     * @param commit2 second commit SHA
     * @return the merge base commit SHA, or null if none found
     */
    public String findMergeBase(String commit1, String commit2) throws IOException {
        try (Git git = Git.open(repoRoot.toFile());
             RevWalk walk = new RevWalk(git.getRepository())) {

            ObjectId id1 = git.getRepository().resolve(commit1);
            ObjectId id2 = git.getRepository().resolve(commit2);

            if (id1 == null || id2 == null) {
                throw new IOException("Cannot resolve commits: " + commit1 + " or " + commit2);
            }

            RevCommit rev1 = walk.parseCommit(id1);
            RevCommit rev2 = walk.parseCommit(id2);

            walk.setRevFilter(org.eclipse.jgit.revwalk.filter.RevFilter.MERGE_BASE);
            walk.markStart(rev1);
            walk.markStart(rev2);

            RevCommit mergeBase = walk.next();
            if (mergeBase == null) {
                LOGGER.warn("No merge base found between {} and {}", commit1, commit2);
                return null;
            }

            String baseSha = mergeBase.getName();
            LOGGER.info("Merge base between {} and {} is {}",
                    commit1.substring(0, 7), commit2.substring(0, 7), baseSha.substring(0, 7));
            return baseSha;
        }
    }

    /**
     * Returns the commits reachable from {@code tipSha} but not from {@code baseSha}, parents
     * before their children.
     */
    public List<String> commitsBetween(String baseSha, String tipSha) throws IOException {
        try (Git git = Git.open(repoRoot.toFile());
             RevWalk walk = new RevWalk(git.getRepository())) {
            walk.sort(RevSort.TOPO, true);
            walk.sort(RevSort.REVERSE, true);
            walk.markStart(walk.parseCommit(ObjectId.fromString(tipSha)));
            walk.markUninteresting(walk.parseCommit(ObjectId.fromString(baseSha)));
            List<String> commits = new java.util.ArrayList<>();
            for (RevCommit commit : walk) {
                commits.add(commit.getName());
            }
            return commits;
        }
    }

    /**
     * Creates a temporary directory for loading a commit's state.
     */
    public static Path createTempDir(String prefix) throws IOException {
        return Files.createTempDirectory(prefix);
    }
}
