package tools.vitruv.framework.vsum.branch.merge;

import java.util.HashMap;
import java.util.Map;

/**
 * The UUIDs that elements created by a replay received in the target VSUM. The VSUM assigns new
 * UUIDs to created elements, so changes recorded on the source branch that refer to such an
 * element by its source UUID are translated to its target UUID.
 */
final class CreatedElementUuids {

    private final Map<String, String> targetUuidsBySourceUuid = new HashMap<>();

    void record(String sourceUuid, String targetUuid) {
        targetUuidsBySourceUuid.put(sourceUuid, targetUuid);
    }

    /** The target UUID of an element created by the replay, otherwise {@code uuid} itself. */
    String toTarget(String uuid) {
        return targetUuidsBySourceUuid.getOrDefault(uuid, uuid);
    }
}
