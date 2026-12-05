package tools.vitruv.framework.vsum.branch.merge;

import tools.vitruv.framework.vsum.branch.merge.SemanticChangeLog.ChangeDto;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Removes the source branch's changes that belong to conflicts resolved in favour of the target
 * branch (OURS), so that replaying the remaining changes keeps the target's side of each conflict.
 *
 * <ul>
 *   <li>{@code MODIFY_MODIFY}: the source's writes to the conflicting feature; for a
 *       multi-valued reference only those adding or removing the conflicting element.</li>
 *   <li>{@code DELETE_MODIFY} (target deleted the element): the source's changes to the element
 *       and the source's changes making other elements refer to it.</li>
 *   <li>{@code MODIFY_DELETE} (source deleted the element): the source's changes that delete or
 *       unlink the element, including the deletion of an ancestor that would remove it too.</li>
 * </ul>
 */
final class OursResolutionFilter {

    private final Predicate<ChangeDto> dropped;

    /**
     * @param oursConflicts the conflicts resolved with OURS
     * @param theirsDtos    all changes of the source branch
     */
    OursResolutionFilter(List<MergeConflict> oursConflicts, List<ChangeDto> theirsDtos) {
        this.dropped = oursConflicts.stream()
                .map(conflict -> belongsTo(conflict, theirsDtos))
                .reduce(Predicate::or)
                .orElse(dto -> false);
    }

    List<ChangeDto> filter(List<ChangeDto> theirsDtos) {
        return theirsDtos.stream().filter(dropped.negate()).toList();
    }

    private static Predicate<ChangeDto> belongsTo(MergeConflict conflict, List<ChangeDto> theirsDtos) {
        String uuid = conflict.getElementUuid();
        return switch (conflict.getType()) {
            case MODIFY_MODIFY -> dto -> uuid.equals(dto.affectedElementUuid)
                    && Objects.equals(conflict.getConflictingFeature(), dto.featureName)
                    && (!dto.isReferenceListChange()
                        || Objects.equals(conflict.getTheirsValue(), dto.listElement()));
            case DELETE_MODIFY -> dto -> uuid.equals(dto.affectedElementUuid)
                    || uuid.equals(dto.referencedElement());
            case MODIFY_DELETE -> {
                Set<String> removed = elementsWhoseDeletionRemoves(uuid, theirsDtos);
                yield dto -> removed.contains(dto.affectedElementUuid)
                        || removed.contains(dto.detachedElement());
            }
            default -> dto -> false;
        };
    }

    private static Set<String> elementsWhoseDeletionRemoves(String uuid, List<ChangeDto> theirsDtos) {
        Set<String> elements = new HashSet<>();
        elements.add(uuid);
        for (ChangeDto dto : theirsDtos) {
            if (dto.cascadeDeletedUuids != null && dto.cascadeDeletedUuids.contains(uuid)) {
                elements.add(dto.affectedElementUuid);
            }
        }
        return elements;
    }
}
