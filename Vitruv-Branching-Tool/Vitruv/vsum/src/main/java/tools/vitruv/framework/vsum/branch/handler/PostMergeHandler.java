package tools.vitruv.framework.vsum.branch.handler;

import static com.google.common.base.Preconditions.checkNotNull;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.jgit.api.errors.GitAPIException;
import tools.vitruv.change.atomic.uuid.UuidResolver;
import tools.vitruv.change.correspondence.Correspondence;
import tools.vitruv.change.correspondence.view.EditableCorrespondenceModelView;
import tools.vitruv.framework.vsum.branch.BranchManager;
import tools.vitruv.framework.vsum.branch.MergedVsumState;
import tools.vitruv.framework.vsum.branch.data.ValidationResult;
import tools.vitruv.framework.vsum.branch.util.MergeResultFile;
import tools.vitruv.framework.vsum.internal.InternalVirtualModel;

/**
 * Handles post-merge operations: validates the merged VSUM state, detects conflict markers,
 * and generates merge metadata.
 *
 * <p>{@link tools.vitruv.framework.vsum.branch.MergeManager} commits the V-SUM data (UUIDs,
 * correspondences) that belongs to the merged models as part of the merge. A merge made by Git,
 * e.g. with {@code git merge}, does not, so this handler gives the target branch that data via
 * {@link MergedVsumState} before it reloads the VirtualModel.
 */
public class PostMergeHandler {

  private static final Logger LOGGER = LogManager.getLogger(PostMergeHandler.class);

  private static final List<String> CONFLICT_MARKERS = List.of("<<<<<<<", "=======", ">>>>>>>");

  private final InternalVirtualModel virtualModel;

  private final BranchManager branchManager;

  private final MergedVsumState mergedVsumState;

  /**
   * Creates a post-merge handler for the given VirtualModel and repository root.
   *
   * @param virtualModel   the VirtualModel to validate after a merge, must not be null.
   * @param repositoryRoot the root directory of the Git repository, must not be null.
   */
  public PostMergeHandler(InternalVirtualModel virtualModel, Path repositoryRoot) {
    this.virtualModel = checkNotNull(virtualModel, "virtual model must not be null");
    this.branchManager = new BranchManager(
        checkNotNull(repositoryRoot, "repository root must not be null"));
    this.mergedVsumState = new MergedVsumState(repositoryRoot);
  }

  /**
   * Performs all post-merge V-SUM operations in sequence:
   * <ol>
   *   <li>Validates the merged V-SUM state.</li>
   *   <li>If valid: gives the target branch the V-SUM data that belongs to the merged models
   *       and reloads the model.</li>
   *   <li>Marks the source branch as merged regardless of validation outcome.</li>
   * </ol>
   *
   * @param mergedCommit the merge commit, or for a fast-forward the source branch's tip.
   * @param sourceBranch the branch that was merged in.
   * @param targetBranch the branch that received the merge.
   * @return the validation result from step 1, with a warning if no branch's V-SUM data
   *     belongs to the merged models.
   */
  public ValidationResult performPostMerge(String mergedCommit, String sourceBranch,
      String targetBranch) {
    checkNotNull(mergedCommit, "mergedCommit must not be null");
    checkNotNull(sourceBranch, "sourceBranch must not be null");
    checkNotNull(targetBranch, "targetBranch must not be null");

    ValidationResult result = validate();

    if (result.isValid()) {
      result = withVsumDataOfMergedModels(result, mergedCommit, sourceBranch, targetBranch);
      try {
        LOGGER.info("Reloading VirtualModel to reflect merged state");
        virtualModel.reload();
        LOGGER.info("VirtualModel reloaded successfully after merge");
      } catch (Exception e) {
        LOGGER.warn("Failed to reload VirtualModel after merge: {}", e.getMessage());
      }
    } else {
      LOGGER.warn("Merged state has inconsistencies - skipping reload. "
          + "Resolve conflicts and commit the resolution.");
    }

    try {
      branchManager.markAsMerged(sourceBranch);
    } catch (Exception e) {
      LOGGER.warn("Failed to mark branch '{}' as MERGED (non-critical): {}",
          sourceBranch, e.getMessage());
    }

    return result;
  }

  private ValidationResult withVsumDataOfMergedModels(ValidationResult result,
      String mergedCommit, String sourceBranch, String targetBranch) {
    String warning;
    try {
      if (mergedVsumState.update(mergedCommit, sourceBranch, targetBranch)
          != MergedVsumState.Owner.NONE) {
        return result;
      }
      warning = "Git merged model changes of both '" + sourceBranch + "' and '" + targetBranch
          + "', so the V-SUM data (UUIDs, correspondences) of '" + targetBranch
          + "' does not cover the elements merged in from '" + sourceBranch
          + "'. Merge such branches with the Vitruvius merge instead of git merge.";
    } catch (IOException | GitAPIException e) {
      LOGGER.warn("Failed to update the V-SUM data after the merge: {}", e.getMessage());
      warning = "The V-SUM data of '" + targetBranch + "' could not be updated after the merge: "
          + e.getMessage();
    }
    List<String> warnings = new ArrayList<>(result.getWarnings());
    warnings.add(warning);
    return ValidationResult.successWithWarnings(warnings);
  }

  /**
   * Validates the merged VirtualModel state. Returns a {@link ValidationResult} capturing
   * any errors (conflict markers, unresolved proxies, inaccessible subsystems) and warnings.
   *
   * @return the validation result collected from all post-merge checks.
   */
  public ValidationResult validate() {
    LOGGER.info("Starting post-merge VirtualModel validation");
    List<String> errors = new ArrayList<>();
    List<String> warnings = new ArrayList<>();

    try {
      validateResourcesLoadable(errors, warnings);
      validateNoConflictMarkers(errors);
      validateNoProxies(errors);
      validateCorrespondences(errors, warnings);
      validateUuidResolver(errors);
    } catch (Exception e) {
      errors.add("Post-merge validation failed with unexpected exception: " + e.getMessage());
      LOGGER.error("Unexpected post-merge validation error", e);
    }

    ValidationResult result;
    if (!errors.isEmpty()) {
      result = warnings.isEmpty()
          ? ValidationResult.failure(errors)
          : ValidationResult.failureWithWarnings(errors, warnings);
    } else if (!warnings.isEmpty()) {
      result = ValidationResult.successWithWarnings(warnings);
    } else {
      result = ValidationResult.success();
    }
    LOGGER.info("Post-merge VirtualModel validation completed: valid={}, errors={}, warnings={}",
        result.isValid(), errors.size(), warnings.size());
    return result;
  }

  /**
   * Writes merge metadata to the given result file.
   *
   * @param mergeResultFile  the file to write metadata to.
   * @param mergeCommitSha   the SHA of the merge commit.
   * @param sourceBranch     the branch that was merged in.
   * @param targetBranch     the branch that received the merge.
   * @param result           the validation result for the merged state.
   * @param conflictingFiles relative paths of files with conflict markers.
   * @throws IOException if writing the metadata file fails.
   */
  public void generateMergeMetadata(MergeResultFile mergeResultFile, String mergeCommitSha,
      String sourceBranch, String targetBranch, ValidationResult result,
      List<String> conflictingFiles) throws IOException {
    mergeResultFile.writeMetadata(mergeCommitSha, sourceBranch, targetBranch,
        result, conflictingFiles);
  }

  private void validateUuidResolver(List<String> errors) {
    try {
      UuidResolver resolver = virtualModel.getUuidResolver();
      if (resolver == null) {
        errors.add("UUID resolver is null after merge");
        return;
      }
    } catch (Exception e) {
      errors.add("Failed to access UUID resolver after merge: " + e.getMessage());
      LOGGER.error("UUID resolver access failed after merge", e);
    }
  }

  private void validateCorrespondences(List<String> errors, List<String> warnings) {
    try {
      EditableCorrespondenceModelView<Correspondence> corrModel =
          virtualModel.getCorrespondenceModel();
      if (corrModel == null) {
        errors.add("Correspondence model is null after merge");
        return;
      }
    } catch (Exception e) {
      errors.add("Failed to access correspondence model after merge: " + e.getMessage());
      LOGGER.error("Correspondence model access failed after merge", e);
    }
  }

  private void validateNoProxies(List<String> errors) {
    Collection<Resource> resources = virtualModel.getViewSourceModels();
    if (resources == null) {
      return;
    }
    int proxyCount = 0;
    for (Resource resource : resources) {
      if (!resource.isLoaded()) {
        continue;
      }
      TreeIterator<EObject> iterator = resource.getAllContents();
      while (iterator.hasNext()) {
        EObject object = iterator.next();
        if (object.eIsProxy()) {
          errors.add("Unresolved proxy object after merge: " + EcoreUtil.getURI(object)
              + " in resource " + resource.getURI());
          proxyCount++;
        }
        for (EReference ref : object.eClass().getEAllReferences()) {
          if (!ref.isContainment()) {
            Object value = object.eGet(ref, false);
            if (value instanceof EObject && ((EObject) value).eIsProxy()) {
              errors.add("Unresolved reference '" + ref.getName() + "' after merge in "
                  + EcoreUtil.getURI(object));
              proxyCount++;
            } else if (value instanceof Collection) {
              for (Object item : (Collection<?>) value) {
                if (item instanceof EObject && ((EObject) item).eIsProxy()) {
                  errors.add("Unresolved reference in collection '" + ref.getName()
                      + "' after merge in " + EcoreUtil.getURI(object));
                  proxyCount++;
                }
              }
            }
          }
        }
      }
    }
    if (proxyCount > 0) {
      LOGGER.warn("Found {} unresolved proxies after merge", proxyCount);
    }
  }

  private void validateResourcesLoadable(List<String> errors, List<String> warnings) {
    Collection<Resource> resources = virtualModel.getViewSourceModels();
    if (resources == null || resources.isEmpty()) {
      warnings.add("No model resources found in VSUM after merge");
      return;
    }

    for (Resource resource : resources) {
      try {
        if (!resource.isLoaded()) {
          resource.load(Collections.emptyMap());
        }
        for (Resource.Diagnostic error : resource.getErrors()) {
          errors.add("Resource parse error in " + resource.getURI() + ": "
              + error.getMessage() + " (line " + error.getLine() + ")");
        }
        for (Resource.Diagnostic warning : resource.getWarnings()) {
          warnings.add("Resource warning in " + resource.getURI()
              + ": " + warning.getMessage());
        }
      } catch (IOException e) {
        errors.add("Cannot load resource " + resource.getURI()
            + " after merge: " + e.getMessage());
        LOGGER.error("Failed to load resource after merge: {}", resource.getURI(), e);
      } catch (Exception e) {
        errors.add("Unexpected error loading " + resource.getURI()
            + " after merge: " + e.getMessage());
        LOGGER.error("Unexpected error loading resource after merge: {}", resource.getURI(), e);
      }
    }
  }

  private void validateNoConflictMarkers(List<String> errors) {
    Collection<Resource> resources = virtualModel.getViewSourceModels();
    if (resources == null) {
      return;
    }
    for (Resource resource : resources) {
      // only check file-based URIs
      if (resource.getURI() == null || !resource.getURI().isFile()) {
        continue;
      }
      Path resourcePath = Path.of(resource.getURI().toFileString());
      if (!Files.exists(resourcePath)) {
        continue;
      }
      try {
        String content = Files.readString(resourcePath);
        for (String marker : CONFLICT_MARKERS) {
          if (content.contains(marker)) {
            errors.add("Git conflict marker '" + marker + "' found in model file: "
                + resourcePath.getFileName()
                + ". Resolve the conflict and commit the resolution.");
            // report only the first marker per file to avoid duplicate errors.
            break;
          }
        }
      } catch (IOException e) {
        LOGGER.warn("Could not read resource file for conflict marker check: {}",
            resourcePath, e);
      }
    }
  }
}
