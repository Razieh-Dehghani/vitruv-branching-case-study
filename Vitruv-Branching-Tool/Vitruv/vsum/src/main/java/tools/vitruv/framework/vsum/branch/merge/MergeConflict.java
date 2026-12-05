package tools.vitruv.framework.vsum.branch.merge;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

import tools.vitruv.change.atomic.EChange;
import tools.vitruv.change.atomic.hid.HierarchicalId;

/**
 * Represents a semantic conflict detected during three-way merge.
 * A conflict occurs when both branches modify the same model element
 * (identified by UUID) in incompatible ways since the common ancestor.
 *
 * <p>Conflict types include modification conflicts ({@link ConflictType#MODIFY_MODIFY}),
 * deletion conflicts ({@link ConflictType#DELETE_MODIFY}, {@link ConflictType#MODIFY_DELETE}),
 * indirect/derived conflicts ({@link ConflictType#INDIRECT_CONFLICT},
 * {@link ConflictType#USER_VS_DERIVED_CONFLICT},
 * {@link ConflictType#BIDIRECTIONAL_INDIRECT_CONFLICT}, {@link ConflictType#INTERLEAVING_CONFLICT}),
 * and replay failures ({@link ConflictType#REPLAY_APPLICABILITY}).
 */
public class MergeConflict {

    public enum ConflictType {
        /** Both branches modify the same element's attribute(s), direct user-vs-user conflict. */
        MODIFY_MODIFY,
        /** Target branch deletes an element that source branch modifies. */
        DELETE_MODIFY,
        /** Source branch deletes an element that target branch modifies. */
        MODIFY_DELETE,
        /** Consequential change of one branch overwrites an original change of the other branch. */
        INDIRECT_CONFLICT,
        /** Original change of one branch overwrites a consequential change of the other branch. */
        USER_VS_DERIVED_CONFLICT,
        /** Both merge directions produce indirect conflicts, true semantic conflict. */
        BIDIRECTIONAL_INDIRECT_CONFLICT,
        /** No commit interleaving was found that avoids indirect conflicts, true semantic conflict. */
        INTERLEAVING_CONFLICT,
        /**
         * Replay failed because a target element no longer exists (e.g., deleted or
         * cascade-deleted on the target branch). This is a runtime-detected conflict:
         * the static UUID-based detection in {@link UuidConflictDetector} did not catch
         * the conflict (e.g., because the deletion was a cascade from a parent element
         * whose UUID differs from the modified child's UUID). The directed merge catches
         * the replay exception and reports this conflict type instead of crashing.
         */
        REPLAY_APPLICABILITY;

        /**
         * Whether this type describes an original change and a consequential change
         * competing for the same element-feature. Neither side wins implicitly; such a
         * conflict blocks the merge until it is resolved.
         */
        public boolean isIndirect() {
            return this == INDIRECT_CONFLICT
                    || this == USER_VS_DERIVED_CONFLICT
                    || this == BIDIRECTIONAL_INDIRECT_CONFLICT;
        }
    }

    private final String elementId;
    private final ConflictType type;
    private final List<EChange<HierarchicalId>> oursChanges;
    private final List<EChange<HierarchicalId>> theirsChanges;

    // UUID-based conflict detail fields (populated by UUID conflict detector)
    private final String elementUuid;
    private final String conflictingFeature;
    private final String baseValue;
    private final String oursValue;
    private final String theirsValue;

    /** EChange-based constructor (used by state-based conflict detection). */
    public MergeConflict(String elementId, ConflictType type,
                         List<EChange<HierarchicalId>> oursChanges,
                         List<EChange<HierarchicalId>> theirsChanges) {
        this(elementId, type, oursChanges, theirsChanges, null, null, null, null, null);
    }

    /** UUID-based constructor (used by changelog-based conflict detection). */
    public MergeConflict(String elementId, ConflictType type,
                         String elementUuid, String conflictingFeature,
                         String baseValue, String oursValue, String theirsValue) {
        this(elementId, type, List.of(), List.of(),
                elementUuid, conflictingFeature, baseValue, oursValue, theirsValue);
    }

    private MergeConflict(String elementId, ConflictType type,
                          List<EChange<HierarchicalId>> oursChanges,
                          List<EChange<HierarchicalId>> theirsChanges,
                          String elementUuid, String conflictingFeature,
                          String baseValue, String oursValue, String theirsValue) {
        this.elementId = Objects.requireNonNull(elementId, "elementId must not be null");
        this.type = Objects.requireNonNull(type, "type must not be null");
        this.oursChanges = Collections.unmodifiableList(List.copyOf(oursChanges));
        this.theirsChanges = Collections.unmodifiableList(List.copyOf(theirsChanges));
        this.elementUuid = elementUuid;
        this.conflictingFeature = conflictingFeature;
        this.baseValue = baseValue;
        this.oursValue = oursValue;
        this.theirsValue = theirsValue;
    }

    public String getElementId() { return elementId; }
    public ConflictType getType() { return type; }
    public List<EChange<HierarchicalId>> getOursChanges() { return oursChanges; }
    public List<EChange<HierarchicalId>> getTheirsChanges() { return theirsChanges; }

    /** UUID of the conflicting element (null if from state-based detection). */
    public String getElementUuid() { return elementUuid; }
    /** Feature name that conflicts (e.g., "name"). */
    public String getConflictingFeature() { return conflictingFeature; }
    /** Value of the feature in the common ancestor. */
    public String getBaseValue() { return baseValue; }
    /** Value of the feature on the target branch. */
    public String getOursValue() { return oursValue; }
    /** Value of the feature on the source branch. */
    public String getTheirsValue() { return theirsValue; }

    @Override
    public String toString() {
        if (elementUuid != null) {
            return "MergeConflict{uuid=%s, type=%s, feature=%s, base='%s', ours='%s', theirs='%s'}"
                    .formatted(elementUuid, type, conflictingFeature, baseValue, oursValue, theirsValue);
        }
        return "MergeConflict{element=%s, type=%s, ours=%d changes, theirs=%d changes}"
                .formatted(elementId, type, oursChanges.size(), theirsChanges.size());
    }
}
