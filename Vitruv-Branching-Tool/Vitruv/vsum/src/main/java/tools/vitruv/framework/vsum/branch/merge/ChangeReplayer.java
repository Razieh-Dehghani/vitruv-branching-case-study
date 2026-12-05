package tools.vitruv.framework.vsum.branch.merge;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import tools.vitruv.change.atomic.EChange;
import tools.vitruv.change.atomic.hid.HierarchicalId;
import tools.vitruv.change.atomic.uuid.Uuid;
import tools.vitruv.framework.vsum.internal.InternalVirtualModel;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Replays the transactions recorded on a branch onto a VSUM, one transaction per commit of a
 * {@link WorkingCopy}, so that the Reactions fire as they did on the branch.
 *
 * <p>An element created by the replay keeps the UUID it has on the source branch, so later
 * transactions, and later merges of the same branch, find it under that UUID. If the source
 * branch's UUID is not available, for example because the element no longer exists at the
 * source branch's tip, the element gets a new UUID and later transactions are translated to it.
 */
final class ChangeReplayer {

    private final InternalVirtualModel vsum;
    private final String modelUriPrefix;
    private final Map<String, Uuid> sourceUuids;
    private final CreatedElementUuids createdUuids = new CreatedElementUuids();

    /**
     * @param vsum        the VSUM to replay onto
     * @param modelDir    the directory the VSUM's models are stored in
     * @param sourceUuids the UUIDs of the source branch's elements, keyed by their string form
     */
    ChangeReplayer(InternalVirtualModel vsum, Path modelDir, Map<String, Uuid> sourceUuids) {
        this.vsum = vsum;
        this.modelUriPrefix = URI.createFileURI(modelDir.toAbsolutePath().toString()).toString();
        this.sourceUuids = sourceUuids;
    }

    /**
     * Replays one transaction.
     *
     * @return the replayed changes
     * @throws RuntimeException if a change cannot be applied, e.g. because its element does not
     *                          exist in the VSUM
     */
    List<EChange<HierarchicalId>> replay(List<SemanticChangeLog.ChangeDto> transaction) {
        ChangeDtoDeserializer deserializer = new ChangeDtoDeserializer(null, modelUriPrefix);
        List<EChange<HierarchicalId>> changes = deserializer.deserializeAll(transaction);
        if (changes.isEmpty()) return changes;

        try (WorkingCopy workingCopy = new WorkingCopy(vsum)) {
            ReflectiveChangeApplier applier = new ReflectiveChangeApplier(workingCopy, createdUuids);
            for (int i = 0; i < changes.size(); i++) {
                try {
                    applier.apply(changes.get(i));
                } catch (RuntimeException e) {
                    MergeTracer.trace("[REPLAY] Failed at change " + (i + 1) + "/" + changes.size()
                            + ": " + changes.get(i).getClass().getSimpleName() + " -- " + e.getMessage());
                    throw e;
                }
            }
            applier.applyHeldBackChanges();
            if (!applier.hasModified()) return changes;

            Map<String, String> createdElements = deserializer.createdElementSourceUuids();
            createdElements.forEach((placeholder, sourceUuid) ->
                    keepSourceUuid(workingCopy, applier.created(placeholder), sourceUuid));
            try {
                workingCopy.commit();
            } catch (RuntimeException e) {
                MergeTracer.trace("[REPLAY] commitChanges failed: " + e.getClass().getSimpleName()
                        + " -- " + e.getMessage());
                throw e;
            }
            createdElements.forEach((placeholder, sourceUuid) ->
                    workingCopy.uuidOf(applier.created(placeholder))
                            .ifPresent(targetUuid -> createdUuids.record(sourceUuid, targetUuid)));
        }
        return changes;
    }

    private void keepSourceUuid(WorkingCopy workingCopy, EObject createdElement, String sourceUuid) {
        Uuid uuid = sourceUuids.get(sourceUuid);
        if (uuid != null && !workingCopy.containsUuid(uuid)) {
            workingCopy.assignUuid(createdElement, uuid);
        }
    }
}
