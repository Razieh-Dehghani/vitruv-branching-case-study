package tools.vitruv.framework.vsum.branch.merge;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Detects indirect conflicts while branch changes are replayed: an original change of one
 * branch and a consequential change (written by a Reaction) of the other branch competing for
 * the same single-valued element-feature.
 *
 * <p>The tracker remembers, per {@code uuid#feature} footprint, which branch side wrote it last
 * and whether that write was original or consequential. Around each replayed step the caller
 * snapshots the footprints owned by the opposing side ({@link #snapshotOpposing}) and reports the
 * step afterwards ({@link #recordStep}). A footprint whose value changed, where the new write and
 * the previous write differ in kind, is an indirect conflict. Neither write wins implicitly: the
 * conflict is reported and the caller decides how it is resolved.
 *
 * <p>Original-vs-original overlaps are direct conflicts and are detected statically by
 * {@link UuidConflictDetector}. Multi-valued features are merged with set semantics by the
 * replay, so only single-valued features can be overwritten.
 */
final class IndirectConflictTracker {

    /** The branch a write belongs to, using the ours (target) / theirs (source) convention. */
    enum Side {
        OURS, THEIRS;

        Side opposite() {
            return this == OURS ? THEIRS : OURS;
        }
    }

    /** Whether a write was made by a user or derived by a Reaction. */
    enum WriteKind { ORIGINAL, CONSEQUENTIAL }

    /**
     * An indirect conflict together with the value the overwritten side held before the
     * conflicting write, so that the overwritten side can be restored if it is chosen.
     */
    record IndirectConflict(MergeConflict conflict, String footprint, Object overwrittenValue) {}

    private record Write(Side side, WriteKind kind) {}

    private final Map<String, Write> lastWrites = new HashMap<>();

    /** Records that {@code side} wrote {@code footprint}, e.g. to seed changes not replayed. */
    void recordWrite(String footprint, Side side, WriteKind kind) {
        lastWrites.put(footprint, new Write(side, kind));
    }

    /**
     * Snapshots the current values of all footprints last written by the side opposing
     * {@code writer}. Call before replaying a step of {@code writer}.
     */
    Map<String, Object> snapshotOpposing(Side writer, Map<String, EObject> elementsByUuid) {
        Map<String, Object> snapshot = new HashMap<>();
        lastWrites.forEach((footprint, write) -> {
            if (write.side() == writer.opposite()) {
                Footprint.parse(footprint, elementsByUuid)
                        .ifPresent(fp -> snapshot.put(footprint, fp.value()));
            }
        });
        return snapshot;
    }

    /**
     * Records a replayed step of {@code writer} and returns the indirect conflicts it caused.
     *
     * @param writer                  the side whose changes were replayed
     * @param originalFootprints      footprints the step's original changes write
     * @param consequentialFootprints footprints the step's Reactions wrote
     * @param before                  the snapshot taken by {@link #snapshotOpposing} before the step
     * @param elementsByUuid          the model elements after the step
     */
    List<IndirectConflict> recordStep(Side writer,
                                      Set<String> originalFootprints,
                                      Set<String> consequentialFootprints,
                                      Map<String, Object> before,
                                      Map<String, EObject> elementsByUuid) {
        List<IndirectConflict> conflicts = new ArrayList<>();
        Set<String> overwritten = new HashSet<>();

        before.forEach((footprint, previousValue) -> Footprint.parse(footprint, elementsByUuid)
                .filter(fp -> !Objects.equals(fp.value(), previousValue))
                .ifPresent(fp -> {
                    overwritten.add(footprint);
                    WriteKind kind = originalFootprints.contains(footprint)
                            ? WriteKind.ORIGINAL : WriteKind.CONSEQUENTIAL;
                    Write previous = lastWrites.get(footprint);
                    if (previous.kind() != kind) {
                        conflicts.add(new IndirectConflict(
                                toMergeConflict(fp, writer, previous.kind(), previousValue),
                                footprint, previousValue));
                    }
                }));

        for (String footprint : consequentialFootprints) {
            recordWrite(footprint, writer, WriteKind.CONSEQUENTIAL);
        }
        for (String footprint : overwritten) {
            if (!originalFootprints.contains(footprint)) {
                recordWrite(footprint, writer, WriteKind.CONSEQUENTIAL);
            }
        }
        for (String footprint : originalFootprints) {
            recordWrite(footprint, writer, WriteKind.ORIGINAL);
        }
        return conflicts;
    }

    private static MergeConflict toMergeConflict(Footprint fp, Side writer,
                                                 WriteKind overwrittenKind, Object overwrittenValue) {
        MergeConflict.ConflictType type = overwrittenKind == WriteKind.ORIGINAL
                ? MergeConflict.ConflictType.INDIRECT_CONFLICT
                : MergeConflict.ConflictType.USER_VS_DERIVED_CONFLICT;
        Object oursValue = writer == Side.OURS ? fp.value() : overwrittenValue;
        Object theirsValue = writer == Side.THEIRS ? fp.value() : overwrittenValue;
        return new MergeConflict(fp.uuid(), type, fp.uuid(), fp.feature().getName(),
                null, String.valueOf(oursValue), String.valueOf(theirsValue));
    }

    /** A {@code uuid#feature} footprint resolved to a single-valued feature of an existing element. */
    private record Footprint(String uuid, EObject element, EStructuralFeature feature) {

        static Optional<Footprint> parse(String footprint, Map<String, EObject> elementsByUuid) {
            String[] parts = footprint.split("#", 2);
            if (parts.length != 2) return Optional.empty();
            EObject element = elementsByUuid.get(parts[0]);
            if (element == null) return Optional.empty();
            EStructuralFeature feature = element.eClass().getEStructuralFeature(parts[1]);
            if (feature == null || feature.isMany()) return Optional.empty();
            return Optional.of(new Footprint(parts[0], element, feature));
        }

        Object value() {
            return element.eGet(feature);
        }
    }
}
