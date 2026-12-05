package tools.vitruv.framework.vsum.branch.merge;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * The choices a {@link ConflictResolutionProvider} made for a list of conflicts. A resolution
 * belongs to the conflicts whose element UUID it names.
 */
final class ConflictResolutions {

    private final List<MergeConflict> conflicts;
    private final Map<String, ConflictResolution.Choice> choicesByElement;

    private ConflictResolutions(List<MergeConflict> conflicts,
                                Map<String, ConflictResolution.Choice> choicesByElement) {
        this.conflicts = List.copyOf(conflicts);
        this.choicesByElement = choicesByElement;
    }

    static ConflictResolutions of(List<MergeConflict> conflicts, List<ConflictResolution> resolutions) {
        return new ConflictResolutions(conflicts, resolutions.stream()
                .collect(Collectors.toMap(ConflictResolution::elementUuid, ConflictResolution::choice,
                        (first, second) -> first)));
    }

    /** The conflicts the provider made no choice for. */
    List<MergeConflict> unresolved() {
        return conflicts.stream().filter(c -> choiceOf(c).isEmpty()).toList();
    }

    /** The conflicts resolved with {@code choice}. */
    List<MergeConflict> resolvedWith(ConflictResolution.Choice choice) {
        return conflicts.stream().filter(c -> choiceOf(c).filter(choice::equals).isPresent()).toList();
    }

    private Optional<ConflictResolution.Choice> choiceOf(MergeConflict conflict) {
        return Optional.ofNullable(choicesByElement.get(conflict.getElementUuid()));
    }
}
