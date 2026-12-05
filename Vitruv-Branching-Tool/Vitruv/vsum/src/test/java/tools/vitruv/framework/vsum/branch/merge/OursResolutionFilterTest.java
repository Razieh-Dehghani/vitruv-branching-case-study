package tools.vitruv.framework.vsum.branch.merge;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.vitruv.framework.vsum.branch.merge.SemanticChangeLog.ChangeDto;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for {@link OursResolutionFilter}: for each conflict type, exactly the source
 * branch's changes that belong to the conflict are removed.
 */
class OursResolutionFilterTest {

    private static ChangeDto change(String changeType, String uuid, String feature,
                                    String oldValueId, String newValueId) {
        var dto = new ChangeDto();
        dto.changeType = changeType;
        dto.affectedElementUuid = uuid;
        dto.featureName = feature;
        dto.oldValueId = oldValueId;
        dto.newValueId = newValueId;
        return dto;
    }

    private static MergeConflict conflict(MergeConflict.ConflictType type, String uuid, String feature,
                                          String theirsValue) {
        return new MergeConflict(uuid, type, uuid, feature, null, null, theirsValue);
    }

    private static List<ChangeDto> filter(MergeConflict conflict, List<ChangeDto> theirs) {
        return new OursResolutionFilter(List.of(conflict), theirs).filter(theirs);
    }

    @Test
    @DisplayName("MODIFY_MODIFY removes the source's writes to the conflicting feature only")
    void modifyModifyRemovesConflictingFeature() {
        ChangeDto conflicting = change("ReplaceSingleValuedEReference", "link", "protocol", "p1", "p3");
        ChangeDto otherFeature = change("ReplaceSingleValuedEAttribute", "link", "name", null, null);
        ChangeDto otherElement = change("ReplaceSingleValuedEReference", "link2", "protocol", "p1", "p3");

        List<ChangeDto> kept = filter(conflict(MergeConflict.ConflictType.MODIFY_MODIFY, "link", "protocol", "p3"),
                List.of(conflicting, otherFeature, otherElement));

        assertEquals(List.of(otherFeature, otherElement), kept);
    }

    @Test
    @DisplayName("MODIFY_MODIFY on a reference list removes only the changes of the conflicting element")
    void modifyModifyOnListRemovesConflictingElementOnly() {
        ChangeDto removeC2 = change("RemoveEReference", "link", "components", "c2", null);
        ChangeDto insertC2 = change("InsertEReference", "link", "components", null, "c2");
        ChangeDto insertC3 = change("InsertEReference", "link", "components", null, "c3");

        List<ChangeDto> kept = filter(conflict(MergeConflict.ConflictType.MODIFY_MODIFY, "link", "components", "c2"),
                List.of(removeC2, insertC2, insertC3));

        assertEquals(List.of(insertC3), kept);
    }

    @Test
    @DisplayName("DELETE_MODIFY removes the source's changes to the element and references to it")
    void deleteModifyRemovesChangesAndReferences() {
        ChangeDto rename = change("ReplaceSingleValuedEAttribute", "p2", "name", null, null);
        ChangeDto linkToP2 = change("ReplaceSingleValuedEReference", "link", "protocol", "p1", "p2");
        ChangeDto linkAwayFromP2 = change("ReplaceSingleValuedEReference", "link2", "protocol", "p2", "p3");

        List<ChangeDto> kept = filter(conflict(MergeConflict.ConflictType.DELETE_MODIFY, "p2", null, null),
                List.of(rename, linkToP2, linkAwayFromP2));

        assertEquals(List.of(linkAwayFromP2), kept);
    }

    @Test
    @DisplayName("MODIFY_DELETE removes the source's changes that delete or unlink the element")
    void modifyDeleteRemovesDeletion() {
        ChangeDto removeFromContainer = change("RemoveEReference", "system", "protocols", "p2", null);
        ChangeDto delete = change("DeleteEObject", "p2", null, null, null);
        ChangeDto unlink = change("ReplaceSingleValuedEReference", "link", "protocol", "p2", null);
        ChangeDto relink = change("ReplaceSingleValuedEReference", "link2", "protocol", "p2", "p3");

        List<ChangeDto> kept = filter(conflict(MergeConflict.ConflictType.MODIFY_DELETE, "p2", null, null),
                List.of(removeFromContainer, delete, unlink, relink));

        assertEquals(List.of(relink), kept);
    }

    @Test
    @DisplayName("MODIFY_DELETE of a contained element also keeps the ancestor whose deletion would remove it")
    void modifyDeleteKeepsDeletedAncestor() {
        ChangeDto removeParent = change("RemoveEReference", "system", "components", "parent", null);
        ChangeDto deleteParent = change("DeleteEObject", "parent", null, null, null);
        deleteParent.cascadeDeletedUuids = List.of("child");
        ChangeDto unrelated = change("DeleteEObject", "other", null, null, null);

        List<ChangeDto> kept = filter(conflict(MergeConflict.ConflictType.MODIFY_DELETE, "child", null, null),
                List.of(removeParent, deleteParent, unrelated));

        assertEquals(List.of(unrelated), kept);
    }

    @Test
    @DisplayName("Without conflicts resolved with OURS all changes are kept")
    void noConflictsKeepsEverything() {
        List<ChangeDto> theirs = List.of(change("DeleteEObject", "p2", null, null, null));
        assertEquals(theirs, new OursResolutionFilter(List.of(), theirs).filter(theirs));
    }
}
