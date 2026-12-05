package tools.vitruv.framework.vsum.branch.merge;

import java.util.List;

/**
 * Strategy for resolving merge conflicts.
 * Receives a list of conflicts and returns resolutions (ours or theirs per conflict).
 *
 * <p>For {@link MergeConflict.ConflictType#MODIFY_MODIFY} conflicts, OURS keeps the
 * target branch's value for the conflicting feature; THEIRS accepts the source branch's value.
 *
 * <p>For deletion conflicts ({@link MergeConflict.ConflictType#DELETE_MODIFY} and
 * {@link MergeConflict.ConflictType#MODIFY_DELETE}), OURS/THEIRS applies to the entire
 * element, not a single feature. A modification includes making another element refer to the
 * element. Choosing OURS for a DELETE_MODIFY conflict keeps the target branch's state (element
 * deleted, the source's references to it dropped); choosing THEIRS brings the element back as it
 * was in the common ancestor and applies the source branch's changes. For a MODIFY_DELETE
 * conflict, OURS keeps the element; THEIRS deletes it and removes all references to it.
 *
 * <p>Each resolution names the UUID of the conflict's element; {@link #chooseAllOurs()} and
 * {@link #chooseAllTheirs()} use {@link MergeConflict#getElementId()}, which UUID-based
 * conflicts set to that UUID.
 */
@FunctionalInterface
public interface ConflictResolutionProvider {

    /**
     * Resolves the given conflicts by choosing OURS or THEIRS for each.
     *
     * @param conflicts the detected merge conflicts
     * @return one resolution per conflict
     */
    List<ConflictResolution> resolve(List<MergeConflict> conflicts);

    /**
     * Returns a provider that always chooses OURS (keep target branch values).
     */
    static ConflictResolutionProvider chooseAllOurs() {
        return conflicts -> conflicts.stream()
                .map(c -> new ConflictResolution(c.getElementId(),
                        ConflictResolution.Choice.OURS))
                .toList();
    }

    /**
     * Returns a provider that always chooses THEIRS (accept source branch values).
     */
    static ConflictResolutionProvider chooseAllTheirs() {
        return conflicts -> conflicts.stream()
                .map(c -> new ConflictResolution(c.getElementId(),
                        ConflictResolution.Choice.THEIRS))
                .toList();
    }
}
