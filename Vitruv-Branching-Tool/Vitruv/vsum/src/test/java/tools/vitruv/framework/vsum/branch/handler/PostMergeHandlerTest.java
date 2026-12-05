package tools.vitruv.framework.vsum.branch.handler;

import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.vitruv.change.atomic.uuid.UuidResolver;
import tools.vitruv.change.correspondence.view.EditableCorrespondenceModelView;
import tools.vitruv.framework.vsum.branch.data.ValidationResult;
import tools.vitruv.framework.vsum.internal.InternalVirtualModel;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link PostMergeHandler}.
 *
 * <p>Tests cover null-parameter rejection, the validation flow with a mocked
 * {@link InternalVirtualModel}, and the conditional {@code reload()} call.
 */
@SuppressWarnings("unchecked")
class PostMergeHandlerTest {

    @TempDir
    Path repoRoot;

    private static final String SOURCE_BRANCH = "feature-x";
    private static final String TARGET_BRANCH = "master";

    private String headCommit;

    @BeforeEach
    void initGitRepository() throws Exception {
        try (var git = Git.init().setDirectory(repoRoot.toFile()).setInitialBranch(TARGET_BRANCH).call()) {
            Files.writeString(repoRoot.resolve("init.txt"), "initial");
            git.add().addFilepattern("init.txt").call();
            headCommit = git.commit().setMessage("Initial commit").setAllowEmpty(false).call().getName();
        }
    }

    @Test
    @DisplayName("Throws NullPointerException when virtualModel is null")
    void throwsWhenVirtualModelIsNull() {
        assertThrows(NullPointerException.class,
                () -> new PostMergeHandler(null, repoRoot));
    }

    @Test
    @DisplayName("Throws NullPointerException when repositoryRoot is null")
    void throwsWhenRepositoryRootIsNull() {
        assertThrows(NullPointerException.class,
                () -> new PostMergeHandler(mock(InternalVirtualModel.class), null));
    }

    @Test
    @DisplayName("performPostMerge throws NullPointerException when sourceBranch is null")
    void performPostMergeThrowsWhenSourceBranchIsNull() {
        var handler = new PostMergeHandler(validMockVsum(), repoRoot);
        assertThrows(NullPointerException.class,
                () -> handler.performPostMerge(headCommit, null, TARGET_BRANCH));
    }

    @Test
    @DisplayName("validate returns a valid result when the VirtualModel subsystems are accessible")
    void validateReturnsValidResultWithAccessibleSubsystems() {
        var handler = new PostMergeHandler(validMockVsum(), repoRoot);

        ValidationResult result = handler.validate();

        assertTrue(result.isValid());
    }

    @Test
    @DisplayName("validate returns an invalid result when the UUID resolver is null")
    void validateReturnsInvalidResultWhenUuidResolverIsNull() {
        var mockVsum = mock(InternalVirtualModel.class);
        when(mockVsum.getViewSourceModels()).thenReturn(List.of());
        when(mockVsum.getCorrespondenceModel()).thenReturn(mock(EditableCorrespondenceModelView.class));
        when(mockVsum.getUuidResolver()).thenReturn(null);

        var handler = new PostMergeHandler(mockVsum, repoRoot);
        ValidationResult result = handler.validate();

        assertFalse(result.isValid());
        assertFalse(result.getErrors().isEmpty());
    }

    @Test
    @DisplayName("performPostMerge returns a valid result and calls reload() when validation passes")
    void performPostMergeCallsReloadWhenValidationPasses() {
        var mockVsum = validMockVsum();
        var handler = new PostMergeHandler(mockVsum, repoRoot);

        ValidationResult result = handler.performPostMerge(headCommit, SOURCE_BRANCH, TARGET_BRANCH);

        assertTrue(result.isValid());
        verify(mockVsum, times(1)).reload();
    }

    @Test
    @DisplayName("performPostMerge warns and still reloads when the V-SUM data cannot be updated")
    void performPostMergeWarnsWhenVsumDataCannotBeUpdated() {
        var mockVsum = validMockVsum();
        var handler = new PostMergeHandler(mockVsum, repoRoot);

        ValidationResult result = handler.performPostMerge("no-such-commit", SOURCE_BRANCH, TARGET_BRANCH);

        assertTrue(result.isValid());
        assertTrue(result.getWarnings().stream().anyMatch(warning -> warning.contains("could not be updated")),
                "expected a warning about the V-SUM data, got " + result.getWarnings());
        verify(mockVsum, times(1)).reload();
    }

    @Test
    @DisplayName("performPostMerge does not call reload() when validation fails")
    void performPostMergeDoesNotCallReloadWhenValidationFails() {
        var mockVsum = mock(InternalVirtualModel.class);
        when(mockVsum.getViewSourceModels()).thenReturn(List.of());
        when(mockVsum.getCorrespondenceModel()).thenReturn(mock(EditableCorrespondenceModelView.class));
        when(mockVsum.getUuidResolver()).thenReturn(null);

        var handler = new PostMergeHandler(mockVsum, repoRoot);
        ValidationResult result = handler.performPostMerge(headCommit, SOURCE_BRANCH, TARGET_BRANCH);

        assertFalse(result.isValid());
        verify(mockVsum, never()).reload();
    }

    private static InternalVirtualModel validMockVsum() {
        var mockVsum = mock(InternalVirtualModel.class);
        when(mockVsum.getViewSourceModels()).thenReturn(List.of());
        when(mockVsum.getCorrespondenceModel()).thenReturn(mock(EditableCorrespondenceModelView.class));
        when(mockVsum.getUuidResolver()).thenReturn(mock(UuidResolver.class));
        return mockVsum;
    }
}
