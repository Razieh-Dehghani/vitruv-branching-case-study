package tools.vitruv.framework.vsum.branch.merge;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for {@link ConflictResolutions}.
 */
class ConflictResolutionsTest {

    private final MergeConflict linkConflict = new MergeConflict("link",
            MergeConflict.ConflictType.MODIFY_MODIFY, "link", "protocol", null, "p2", "p3");
    private final MergeConflict protocolConflict = new MergeConflict("p2",
            MergeConflict.ConflictType.DELETE_MODIFY, "p2", null, null, null, null);

    @Test
    @DisplayName("Conflicts are matched to the resolution naming their element")
    void matchesResolutionsByElement() {
        var resolutions = ConflictResolutions.of(List.of(linkConflict, protocolConflict), List.of(
                new ConflictResolution("p2", ConflictResolution.Choice.THEIRS),
                new ConflictResolution("link", ConflictResolution.Choice.OURS)));

        assertEquals(List.of(linkConflict), resolutions.resolvedWith(ConflictResolution.Choice.OURS));
        assertEquals(List.of(protocolConflict), resolutions.resolvedWith(ConflictResolution.Choice.THEIRS));
        assertTrue(resolutions.unresolved().isEmpty());
    }

    @Test
    @DisplayName("A conflict without a resolution is unresolved")
    void conflictWithoutResolutionIsUnresolved() {
        var resolutions = ConflictResolutions.of(List.of(linkConflict, protocolConflict), List.of(
                new ConflictResolution("link", ConflictResolution.Choice.OURS)));

        assertEquals(List.of(protocolConflict), resolutions.unresolved());
    }

    @Test
    @DisplayName("The built-in providers resolve every conflict")
    void builtInProvidersResolveEveryConflict() {
        List<MergeConflict> conflicts = List.of(linkConflict, protocolConflict);

        assertEquals(conflicts, ConflictResolutions.of(conflicts,
                ConflictResolutionProvider.chooseAllOurs().resolve(conflicts))
                .resolvedWith(ConflictResolution.Choice.OURS));
        assertEquals(conflicts, ConflictResolutions.of(conflicts,
                ConflictResolutionProvider.chooseAllTheirs().resolve(conflicts))
                .resolvedWith(ConflictResolution.Choice.THEIRS));
    }
}
