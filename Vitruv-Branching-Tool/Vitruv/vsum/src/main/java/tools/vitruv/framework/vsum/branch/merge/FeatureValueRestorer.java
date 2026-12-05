package tools.vitruv.framework.vsum.branch.merge;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import tools.vitruv.framework.vsum.internal.InternalVirtualModel;

import java.util.Map;

/**
 * Writes single-valued feature values back into a VSUM, used to apply the resolution of an
 * indirect conflict in favour of the side whose value was overwritten during replay.
 *
 * <p>The values are written through a {@link WorkingCopy} and committed like replayed
 * changes, so they are persisted and propagated through the Reactions.
 */
final class FeatureValueRestorer {

    private FeatureValueRestorer() {}

    /**
     * @param vsum               the VSUM to write into
     * @param valuesByFootprint  {@code uuid#feature} footprints mapped to the value to restore;
     *                           {@link EObject} values must be elements of {@code vsum}
     */
    static void restore(InternalVirtualModel vsum, Map<String, Object> valuesByFootprint) {
        if (valuesByFootprint.isEmpty()) return;

        try (WorkingCopy workingCopy = new WorkingCopy(vsum)) {
            Map<String, EObject> elementsByUuid = workingCopy.elementsByUuid();
            valuesByFootprint.forEach((footprint, value) -> {
                String[] parts = footprint.split("#", 2);
                EObject element = existing(elementsByUuid.get(parts[0]), footprint);
                EStructuralFeature feature = element.eClass().getEStructuralFeature(parts[1]);
                element.eSet(feature, value instanceof EObject referenced
                        ? existing(workingCopy.copyOf(referenced), footprint)
                        : value);
            });
            workingCopy.commit();
        }
    }

    private static EObject existing(EObject element, String footprint) {
        if (element == null) {
            throw new IllegalStateException(
                    "Cannot restore " + footprint + ": element no longer exists in the merged model");
        }
        return element;
    }
}
