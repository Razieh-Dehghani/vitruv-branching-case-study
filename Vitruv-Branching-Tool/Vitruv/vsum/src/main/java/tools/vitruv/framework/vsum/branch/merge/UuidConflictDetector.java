package tools.vitruv.framework.vsum.branch.merge;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import tools.vitruv.framework.vsum.branch.merge.SemanticChangeLog.ChangeDto;

/**
 * Detects semantic conflicts between two branches' changelogs using UUID-based
 * element identity. This avoids the false positives of position-based matching
 * (EMFCompare) because UUIDs are stable across branches for elements that
 * existed in the common ancestor.
 *
 * <p>Conflict rules:
 * <ul>
 *   <li>Both branches set the same single-valued attribute or reference of the same element
 *       (by UUID) to different values → MODIFY_MODIFY</li>
 *   <li>One branch adds an element to a multi-valued reference, the other removes the same
 *       element from it → MODIFY_MODIFY</li>
 *   <li>One branch deletes an element, the other modifies it or makes another element refer
 *       to it → DELETE_MODIFY / MODIFY_DELETE</li>
 *   <li>Both branches add new elements (different UUIDs) → NOT a conflict</li>
 *   <li>Both branches insert into the same list → NOT a conflict (additive)</li>
 * </ul>
 *
 * <p>Reference values are compared by the UUID of the referenced element, attribute values by
 * their literal value. Every conflict is identified by the UUID of its element.
 *
 * <h3>Deletion detection</h3>
 * "Deleted" UUIDs are extracted from three sources:
 * <ol>
 *   <li><b>Explicit {@code DeleteEObject}</b> -- the UUID is directly on the DTO.</li>
 *   <li><b>{@code RemoveEReference} / {@code RemoveRootEObject}</b> -- containment removal
 *       is a semantic deletion. The removed child's UUID is found by matching the
 *       {@code oldValueId} (HierarchicalId) against other DTOs in the same changelog.</li>
 *   <li><b>Cascade-deleted children</b> -- UUIDs from {@link SemanticChangeLog.ChangeDto#cascadeDeletedUuids},
 *       populated at changelog capture time by {@link ChangeLogCapture} walking
 *       {@code eAllContents()} of the removed element. This covers EMF containment
 *       cascade: when a parent is removed, all children are implicitly deleted, but
 *       their UUIDs differ from the parent's UUID and would otherwise go undetected.</li>
 * </ol>
 */
public class UuidConflictDetector {

    private static final Logger LOGGER = LogManager.getLogger(UuidConflictDetector.class);

    /**
     * Detects conflicts by comparing two sets of changelog DTOs.
     *
     * @param oursDtos   changes from the target branch (ours)
     * @param theirsDtos changes from the source branch (theirs)
     * @return list of conflicts (empty if none)
     */
    public List<MergeConflict> detectConflicts(List<ChangeDto> oursDtos, List<ChangeDto> theirsDtos) {
        MergeTracer.trace("[CONFLICT DETECTION] UUID-based conflict detection starting...");
        MergeTracer.trace("  Ours modifications: " + oursDtos.size() + " DTOs");
        MergeTracer.trace("  Theirs modifications: " + theirsDtos.size() + " DTOs");

        // Group modifications by UUID+feature (only ReplaceSingleValued changes can conflict)
        Map<String, ChangeDto> oursModifications = extractModifications(oursDtos);
        Map<String, ChangeDto> theirsModifications = extractModifications(theirsDtos);

        // Collect deleted element UUIDs
        Set<String> oursDeleted = extractDeletedUuids(oursDtos);
        Set<String> theirsDeleted = extractDeletedUuids(theirsDtos);

        // Collect modified element UUIDs (any change type)
        Set<String> oursModifiedUuids = extractModifiedUuids(oursDtos);
        Set<String> theirsModifiedUuids = extractModifiedUuids(theirsDtos);

        List<MergeConflict> conflicts = new ArrayList<>();

        // 1. MODIFY_MODIFY: same UUID+feature changed by both branches
        Set<String> overlapping = new HashSet<>(oursModifications.keySet());
        overlapping.retainAll(theirsModifications.keySet());

        for (String key : overlapping) {
            ChangeDto ours = oursModifications.get(key);
            ChangeDto theirs = theirsModifications.get(key);

            // If same value → both made identical change, no conflict
            if (!Objects.equals(ours.writtenValue(), theirs.writtenValue())) {
                String uuid = ours.affectedElementUuid;
                conflicts.add(new MergeConflict(
                        uuid,
                        MergeConflict.ConflictType.MODIFY_MODIFY,
                        uuid, ours.featureName,
                        ours.isReferenceChange() ? ours.oldValueId : String.valueOf(ours.oldLiteralValue),
                        ours.writtenValue(),
                        theirs.writtenValue()
                ));
            }
        }

        // 1b. MODIFY_MODIFY: one branch adds an element to a reference list, the other removes it
        Map<String, Set<String>> oursListOperations = extractListOperations(oursDtos);
        Map<String, Set<String>> theirsListOperations = extractListOperations(theirsDtos);
        Set<String> listConflicts = new HashSet<>();
        for (Map.Entry<String, Set<String>> ours : oursListOperations.entrySet()) {
            Set<String> theirs = theirsListOperations.get(ours.getKey());
            if (theirs != null && !theirs.equals(ours.getValue())) {
                listConflicts.add(ours.getKey());
            }
        }
        for (String key : listConflicts) {
            String[] parts = key.split("#", 3);
            conflicts.add(new MergeConflict(
                    parts[0],
                    MergeConflict.ConflictType.MODIFY_MODIFY,
                    parts[0], parts[1], null, parts[2], parts[2]
            ));
        }

        // 2. DELETE_MODIFY: ours deleted, theirs modified
        for (String deletedUuid : oursDeleted) {
            if (theirsModifiedUuids.contains(deletedUuid)) {
                conflicts.add(new MergeConflict(
                        deletedUuid,
                        MergeConflict.ConflictType.DELETE_MODIFY,
                        deletedUuid, null, null, null, null
                ));
            }
        }

        // 3. MODIFY_DELETE: theirs deleted, ours modified
        for (String deletedUuid : theirsDeleted) {
            if (oursModifiedUuids.contains(deletedUuid)) {
                conflicts.add(new MergeConflict(
                        deletedUuid,
                        MergeConflict.ConflictType.MODIFY_DELETE,
                        deletedUuid, null, null, null, null
                ));
            }
        }

        if (conflicts.isEmpty()) {
            LOGGER.debug("No UUID-based conflicts detected");
            MergeTracer.trace("[CONFLICT DETECTION] Result: no direct conflicts");
        } else {
            LOGGER.info("Detected {} UUID-based conflicts", conflicts.size());
            MergeTracer.trace("[CONFLICT DETECTION] Result: " + conflicts.size() + " direct conflict(s) found");
        }

        return conflicts;
    }

    /**
     * Extracts single-valued attribute/reference modifications keyed by UUID+feature.
     */
    private Map<String, ChangeDto> extractModifications(List<ChangeDto> dtos) {
        Map<String, ChangeDto> mods = new HashMap<>();
        for (ChangeDto dto : dtos) {
            if (dto.affectedElementUuid == null) continue;
            if (dto.changeType.startsWith("ReplaceSingleValued") && dto.featureName != null) {
                String key = dto.affectedElementUuid + "#" + dto.featureName;
                mods.put(key, dto);
            }
        }
        return mods;
    }

    /**
     * Groups the multi-valued reference changes by {@code uuid#feature#element} and records
     * whether the element was inserted, removed, or both.
     */
    private Map<String, Set<String>> extractListOperations(List<ChangeDto> dtos) {
        Map<String, Set<String>> operations = new HashMap<>();
        for (ChangeDto dto : dtos) {
            if (dto.affectedElementUuid == null || dto.featureName == null) continue;
            String element = dto.listElement();
            if (element == null) continue;
            operations.computeIfAbsent(dto.affectedElementUuid + "#" + dto.featureName + "#" + element,
                    key -> new HashSet<>()).add(dto.changeType);
        }
        return operations;
    }

    /**
     * Extracts UUIDs of elements deleted by this branch's changes.
     * Includes:
     * <ul>
     *   <li>Explicit {@code DeleteEObject} changes</li>
     *   <li>{@code RemoveEReference} / {@code RemoveRootEObject} (containment removal = semantic deletion)</li>
     *   <li>Cascade-deleted children: UUIDs from {@code cascadeDeletedUuids} on each DTO,
     *       populated at changelog capture time by walking the containment tree</li>
     * </ul>
     */
    private Set<String> extractDeletedUuids(List<ChangeDto> dtos) {
        Set<String> deleted = new HashSet<>();
        for (ChangeDto dto : dtos) {
            if (dto.affectedElementUuid == null) continue;
            if ("DeleteEObject".equals(dto.changeType)) {
                deleted.add(dto.affectedElementUuid);
            }
            // RemoveEReference from a containment feature removes the child element.
            // The oldValueId contains the HierarchicalId of the removed element --
            // we need to find its UUID from other DTOs in the same changelog.
            if (("RemoveEReference".equals(dto.changeType) || "RemoveRootEObject".equals(dto.changeType))
                    && dto.oldValueId != null) {
                for (ChangeDto other : dtos) {
                    if (other.affectedElementUuid != null
                            && other.affectedElementId != null
                            && other.affectedElementId.equals(dto.oldValueId)) {
                        deleted.add(other.affectedElementUuid);
                        break;
                    }
                }
            }
            // Cascade-deleted children: when a parent is removed, EMF implicitly
            // removes all contained children. Their UUIDs were captured at changelog
            // capture time by walking eAllContents() of the removed element.
            if (dto.cascadeDeletedUuids != null) {
                deleted.addAll(dto.cascadeDeletedUuids);
            }
        }
        return deleted;
    }

    /**
     * Extracts UUIDs of all elements this branch depends on: the elements it modifies (any change
     * type except Create and Delete) and the elements it makes other elements refer to.
     */
    private Set<String> extractModifiedUuids(List<ChangeDto> dtos) {
        Set<String> modified = new HashSet<>();
        for (ChangeDto dto : dtos) {
            if (dto.affectedElementUuid != null && !"CreateEObject".equals(dto.changeType)
                    && !"DeleteEObject".equals(dto.changeType)) {
                modified.add(dto.affectedElementUuid);
            }
            if (dto.referencedElement() != null) {
                modified.add(dto.referencedElement());
            }
        }
        return modified;
    }
}
