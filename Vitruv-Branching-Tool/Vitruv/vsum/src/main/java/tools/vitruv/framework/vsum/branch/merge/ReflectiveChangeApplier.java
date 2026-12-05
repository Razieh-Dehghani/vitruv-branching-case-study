package tools.vitruv.framework.vsum.branch.merge;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;
import tools.vitruv.change.atomic.EChange;
import tools.vitruv.change.atomic.eobject.CreateEObject;
import tools.vitruv.change.atomic.eobject.DeleteEObject;
import tools.vitruv.change.atomic.feature.FeatureEChange;
import tools.vitruv.change.atomic.feature.attribute.InsertEAttributeValue;
import tools.vitruv.change.atomic.feature.attribute.RemoveEAttributeValue;
import tools.vitruv.change.atomic.feature.attribute.ReplaceSingleValuedEAttribute;
import tools.vitruv.change.atomic.feature.reference.InsertEReference;
import tools.vitruv.change.atomic.feature.reference.RemoveEReference;
import tools.vitruv.change.atomic.feature.reference.ReplaceSingleValuedEReference;
import tools.vitruv.change.atomic.hid.HierarchicalId;
import tools.vitruv.change.atomic.hid.internal.HierarchicalIdResolver;
import tools.vitruv.change.atomic.root.InsertRootEObject;
import tools.vitruv.change.atomic.root.RemoveRootEObject;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Applies deserialized changes of one transaction to the elements of a {@link WorkingCopy}.
 *
 * <p>Changes are applied with EMF's reflective API so that the working copy records them and
 * propagates them through the Reactions on commit. Elements are resolved by UUID, so changes apply
 * to the right element even if the target branch moved or reordered it. Only a change that records
 * no UUID for an element it changes or adds falls back to the recorded hierarchical path; elements
 * that are deleted or removed are resolved by UUID only, because their recorded path points to
 * whatever the source branch had at that position. Multi-valued features are merged with set
 * semantics: values are appended and removed by value, ignoring the recorded index.
 *
 * <p>A change log can set features of a created element before the element is added to its
 * container. Such changes are held back until the element is contained, because the working copy
 * records only changes of elements in its resources; otherwise they would not reach the VSUM.
 *
 * <p>Deleting an element also removes all references to it and to its contents, so the merged
 * model never refers to a deleted element. A change whose element no longer exists is skipped when
 * it removes something and fails otherwise.
 */
final class ReflectiveChangeApplier {

    private final WorkingCopy workingCopy;
    private final HierarchicalIdResolver idResolver;
    private final Map<String, EObject> elementsByUuid;
    private final CreatedElementUuids createdUuids;
    private final Map<String, EObject> createdByPlaceholder = new HashMap<>();
    private final Map<EObject, List<Runnable>> pendingUntilContained = new LinkedHashMap<>();
    private boolean applyingHeldBackChanges;
    private boolean modified;

    ReflectiveChangeApplier(WorkingCopy workingCopy, CreatedElementUuids createdUuids) {
        this.workingCopy = workingCopy;
        this.idResolver = HierarchicalIdResolver.create(workingCopy.resourceSet());
        this.elementsByUuid = workingCopy.elementsByUuid();
        this.createdUuids = createdUuids;
    }

    /** Whether any applied change modified the model. */
    boolean hasModified() {
        return modified;
    }

    /** The element created for a {@code CreateEObject} change with the given placeholder id. */
    EObject created(String placeholderId) {
        return createdByPlaceholder.get(placeholderId);
    }

    void apply(EChange<HierarchicalId> change) {
        if (change instanceof CreateEObject<HierarchicalId> create) {
            createdByPlaceholder.put(create.getAffectedElement().getId(),
                    EcoreUtil.create(create.getAffectedEObjectType()));
        } else if (change instanceof DeleteEObject<HierarchicalId> delete) {
            delete(delete);
        } else if (change instanceof ReplaceSingleValuedEAttribute<HierarchicalId, ?> replace) {
            set(replace, replace.getNewValue());
        } else if (change instanceof ReplaceSingleValuedEReference<HierarchicalId> replace) {
            set(replace, replace.getNewValue() == null ? null : existing(replace.getNewValue()));
        } else if (change instanceof InsertEAttributeValue<HierarchicalId, ?> insert) {
            add(insert, insert.getNewValue());
        } else if (change instanceof InsertEReference<HierarchicalId> insert) {
            add(insert, existing(insert.getNewValue()));
        } else if (change instanceof RemoveEAttributeValue<HierarchicalId, ?> remove) {
            remove(remove, remove.getOldValue());
        } else if (change instanceof RemoveEReference<HierarchicalId> remove) {
            remove(remove, resolveByIdentity(remove.getOldValue()));
        } else if (change instanceof InsertRootEObject<HierarchicalId> insert) {
            insertRoot(insert);
        } else if (change instanceof RemoveRootEObject<HierarchicalId> remove) {
            removeRoot(remove);
        } else {
            throw new UnsupportedOperationException("Cannot replay change of type " + change.eClass().getName());
        }
    }

    private void delete(DeleteEObject<HierarchicalId> change) {
        EObject element = resolveByIdentity(change.getAffectedElement());
        if (element == null) return;
        List<EObject> deleted = new ArrayList<>(List.of(element));
        element.eAllContents().forEachRemaining(deleted::add);
        EcoreUtil.UsageCrossReferencer.findAll(deleted, workingCopy.resourceSet())
                .forEach(ReflectiveChangeApplier::removeUsages);
        EcoreUtil.remove(element);
        modified = true;
    }

    private static void removeUsages(EObject target, Collection<EStructuralFeature.Setting> usages) {
        for (EStructuralFeature.Setting usage : List.copyOf(usages)) {
            EStructuralFeature feature = usage.getEStructuralFeature();
            if (feature.isChangeable() && !feature.isDerived()) {
                EcoreUtil.remove(usage, target);
            }
        }
    }

    private void set(FeatureEChange<HierarchicalId, ?> change, Object value) {
        EObject element = existing(change.getAffectedElement());
        if (deferUntilContained(element, () -> set(change, value))) return;
        EStructuralFeature feature = featureOf(element, change);
        if (Objects.equals(element.eGet(feature), value)) return;
        element.eSet(feature, value);
        modified = true;
        applyChangesOfContainedElements();
    }

    @SuppressWarnings("unchecked")
    private void add(FeatureEChange<HierarchicalId, ?> change, Object value) {
        EObject element = existing(change.getAffectedElement());
        if (deferUntilContained(element, () -> add(change, value))) return;
        List<Object> values = (List<Object>) element.eGet(featureOf(element, change));
        if (values.contains(value)) return;
        values.add(value);
        modified = true;
        applyChangesOfContainedElements();
    }

    @SuppressWarnings("unchecked")
    private void remove(FeatureEChange<HierarchicalId, ?> change, Object value) {
        EObject element = resolve(change.getAffectedElement());
        if (element == null || value == null) return;
        List<Object> values = (List<Object>) element.eGet(featureOf(element, change));
        if (values.remove(value)) {
            modified = true;
        }
    }

    private void insertRoot(InsertRootEObject<HierarchicalId> change) {
        EObject root = existing(change.getNewValue());
        List<EObject> roots = idResolver.getResource(URI.createURI(change.getUri())).getContents();
        if (roots.contains(root)) return;
        roots.add(root);
        modified = true;
        applyChangesOfContainedElements();
    }

    private void removeRoot(RemoveRootEObject<HierarchicalId> change) {
        EObject root = resolveByIdentity(change.getOldValue());
        if (root == null || root.eResource() == null) return;
        root.eResource().getContents().remove(root);
        modified = true;
    }

    /**
     * Holds back a change of an element created in this transaction that is not contained in a
     * resource yet.
     *
     * @return whether the change was held back
     */
    private boolean deferUntilContained(EObject element, Runnable change) {
        if (applyingHeldBackChanges || element.eResource() != null
                || !createdByPlaceholder.containsValue(element)) return false;
        pendingUntilContained.computeIfAbsent(element, e -> new ArrayList<>()).add(change);
        return true;
    }

    /** Applies the held-back changes of all elements that are contained by now. */
    private void applyChangesOfContainedElements() {
        for (EObject element : List.copyOf(pendingUntilContained.keySet())) {
            if (element.eResource() == null) continue;
            List<Runnable> changes = pendingUntilContained.remove(element);
            if (changes != null) changes.forEach(Runnable::run);
        }
    }

    /**
     * Applies the changes still held back at the end of a transaction, i.e. changes of created
     * elements that the transaction never added to a container.
     */
    void applyHeldBackChanges() {
        applyingHeldBackChanges = true;
        try {
            List<Runnable> changes = new ArrayList<>();
            pendingUntilContained.values().forEach(changes::addAll);
            pendingUntilContained.clear();
            changes.forEach(Runnable::run);
        } finally {
            applyingHeldBackChanges = false;
        }
    }

    private static EStructuralFeature featureOf(EObject element, FeatureEChange<HierarchicalId, ?> change) {
        EStructuralFeature feature = change.getAffectedFeature();
        if (element.eClass().getEStructuralFeature(feature.getName()) == null) {
            throw new IllegalStateException("Feature '" + feature.getName()
                    + "' is not valid on " + element.eClass().getName()
                    + " (expected " + feature.getEContainingClass().getName() + ")");
        }
        return feature;
    }

    private EObject existing(HierarchicalId id) {
        EObject element = resolve(id);
        if (element == null) {
            throw new IllegalStateException("Element not found in the target model: " + id);
        }
        return element;
    }

    private EObject resolve(HierarchicalId id) {
        EObject element = resolveByIdentity(id);
        if (element != null || id == null || !isResourcePath(id)) return element;
        try {
            return idResolver.getEObject(id);
        } catch (IllegalStateException e) {
            return null;
        }
    }

    /** Resolves an element created in this transaction or identified by its UUID. */
    private EObject resolveByIdentity(HierarchicalId id) {
        if (id == null) return null;
        EObject created = createdByPlaceholder.get(id.getId());
        if (created != null) return created;
        return elementsByUuid.get(createdUuids.toTarget(id.getId()));
    }

    private static boolean isResourcePath(HierarchicalId id) {
        return id.getId().contains("#");
    }
}
