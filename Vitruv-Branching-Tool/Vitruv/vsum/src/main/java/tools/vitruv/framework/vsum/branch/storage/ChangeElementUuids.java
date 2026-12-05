package tools.vitruv.framework.vsum.branch.storage;

import tools.vitruv.change.atomic.EChange;
import tools.vitruv.change.atomic.eobject.EObjectAddedEChange;
import tools.vitruv.change.atomic.eobject.EObjectExistenceEChange;
import tools.vitruv.change.atomic.eobject.EObjectSubtractedEChange;
import tools.vitruv.change.atomic.feature.FeatureEChange;
import tools.vitruv.change.atomic.uuid.Uuid;

/**
 * The UUIDs of the elements an atomic change involves: the element it changes, the element it
 * removes or replaces, and the element it adds. Taken from the UUID form of the propagated change,
 * so they are also known for elements the change deleted or detached, which a lookup after the
 * change can no longer resolve. A UUID is {@code null} where the change involves no such element.
 */
public record ChangeElementUuids(String affectedElement, String oldValue, String newValue) {

  /** Reads the UUIDs from the UUID form of a change. */
  public static ChangeElementUuids of(EChange<Uuid> change) {
    return new ChangeElementUuids(affectedElementOf(change), oldValueOf(change), newValueOf(change));
  }

  private static String affectedElementOf(EChange<Uuid> change) {
    if (change instanceof FeatureEChange<Uuid, ?> featureChange) {
      return asString(featureChange.getAffectedElement());
    }
    if (change instanceof EObjectExistenceEChange<Uuid> existenceChange) {
      return asString(existenceChange.getAffectedElement());
    }
    return null;
  }

  private static String oldValueOf(EChange<Uuid> change) {
    return change instanceof EObjectSubtractedEChange<Uuid> subtraction
        ? asString(subtraction.getOldValue()) : null;
  }

  private static String newValueOf(EChange<Uuid> change) {
    return change instanceof EObjectAddedEChange<Uuid> addition
        ? asString(addition.getNewValue()) : null;
  }

  private static String asString(Uuid uuid) {
    return uuid != null ? uuid.toString() : null;
  }
}
