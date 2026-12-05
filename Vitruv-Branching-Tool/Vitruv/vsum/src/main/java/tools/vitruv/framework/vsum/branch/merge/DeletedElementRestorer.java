package tools.vitruv.framework.vsum.branch.merge;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.Resource;
import tools.vitruv.change.atomic.EChange;
import tools.vitruv.change.atomic.TypeInferringAtomicEChangeFactory;
import tools.vitruv.change.atomic.eobject.CreateEObject;
import tools.vitruv.change.atomic.eobject.EobjectFactory;
import tools.vitruv.change.atomic.root.InsertRootEObject;
import tools.vitruv.change.atomic.root.RootFactory;
import tools.vitruv.change.atomic.uuid.Uuid;
import tools.vitruv.change.atomic.uuid.UuidResolver;
import tools.vitruv.change.composite.description.VitruviusChangeFactory;
import tools.vitruv.framework.vsum.internal.InternalVirtualModel;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Brings elements that the target branch deleted back into the target VSUM, as they were in the
 * common ancestor, so that the source branch's changes to them can be replayed.
 *
 * <p>Each element is restored together with its contents and keeps its UUID, so changes
 * recorded on the source branch resolve to it. Missing ancestors are restored without their
 * other contents. References to elements that exist neither in the target nor among the restored
 * elements are left out. The restoration is propagated like any other change, so it is persisted
 * and the Reactions keep the other models consistent.
 */
final class DeletedElementRestorer {

    private static final TypeInferringAtomicEChangeFactory FACTORY =
            TypeInferringAtomicEChangeFactory.getInstance();
    private static final int APPEND = -1;

    private final InternalVirtualModel ancestor;
    private final InternalVirtualModel target;

    DeletedElementRestorer(InternalVirtualModel ancestor, InternalVirtualModel target) {
        this.ancestor = ancestor;
        this.target = target;
    }

    void restore(Collection<String> uuids) {
        Map<String, EObject> ancestorElements = SemanticMergeEngine.buildUuidMap(ancestor);
        Set<EObject> restored = new LinkedHashSet<>();
        for (String uuid : uuids) {
            EObject element = ancestorElements.get(uuid);
            if (element == null) {
                throw new IllegalStateException(
                        "Cannot restore " + uuid + ": the element does not exist in the common ancestor");
            }
            collect(element, restored);
        }
        if (restored.isEmpty()) return;

        List<EChange<Uuid>> changes = new ArrayList<>();
        restored.forEach(element -> changes.add(creation(element)));
        restored.forEach(element -> changes.add(placement(element)));
        restored.forEach(element -> changes.addAll(attributeValues(element)));
        restored.forEach(element -> changes.addAll(referenceValues(element, restored)));
        target.propagateChange(VitruviusChangeFactory.getInstance().createTransactionalChange(changes));
    }

    private void collect(EObject element, Set<EObject> restored) {
        if (existsInTarget(element) || restored.contains(element)) return;
        collectAncestors(element.eContainer(), restored);
        restored.add(element);
        element.eAllContents().forEachRemaining(content -> {
            if (!existsInTarget(content)) restored.add(content);
        });
    }

    private void collectAncestors(EObject container, Set<EObject> restored) {
        if (container == null || existsInTarget(container) || restored.contains(container)) return;
        collectAncestors(container.eContainer(), restored);
        restored.add(container);
    }

    private boolean existsInTarget(EObject ancestorElement) {
        return target.getUuidResolver().hasEObject(uuidOf(ancestorElement));
    }

    private Uuid uuidOf(EObject ancestorElement) {
        return ancestor.getUuidResolver().getUuid(ancestorElement);
    }

    private EChange<Uuid> creation(EObject element) {
        CreateEObject<Uuid> creation = EobjectFactory.eINSTANCE.createCreateEObject();
        creation.setAffectedElement(uuidOf(element));
        creation.setAffectedEObjectType(element.eClass());
        return creation;
    }

    private EChange<Uuid> placement(EObject element) {
        EObject container = element.eContainer();
        if (container == null) {
            return rootPlacement(element);
        }
        EReference containment = element.eContainmentFeature();
        return containment.isMany()
                ? FACTORY.createInsertReferenceChange(uuidOf(container), containment, uuidOf(element), APPEND)
                : FACTORY.createReplaceSingleReferenceChange(uuidOf(container), containment, null, uuidOf(element));
    }

    private EChange<Uuid> rootPlacement(EObject element) {
        String fileName = element.eResource().getURI().lastSegment();
        Resource resource = target.getViewSourceModels().stream()
                .filter(candidate -> fileName.equals(candidate.getURI().lastSegment()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "Cannot restore " + uuidOf(element) + ": no model " + fileName + " in the target"));
        InsertRootEObject<Uuid> placement = RootFactory.eINSTANCE.createInsertRootEObject();
        placement.setNewValue(uuidOf(element));
        placement.setResource(resource);
        placement.setUri(resource.getURI().toString());
        placement.setIndex(resource.getContents().size());
        return placement;
    }

    private List<EChange<Uuid>> attributeValues(EObject element) {
        List<EChange<Uuid>> changes = new ArrayList<>();
        for (EAttribute attribute : element.eClass().getEAllAttributes()) {
            if (!isRestorable(element, attribute)) continue;
            if (attribute.isMany()) {
                List<?> values = (List<?>) element.eGet(attribute);
                for (int i = 0; i < values.size(); i++) {
                    changes.add(FACTORY.createInsertAttributeChange(uuidOf(element), attribute, i, values.get(i)));
                }
            } else {
                changes.add(FACTORY.createReplaceSingleAttributeChange(uuidOf(element), attribute,
                        attribute.getDefaultValue(), element.eGet(attribute)));
            }
        }
        return changes;
    }

    @SuppressWarnings("unchecked")
    private List<EChange<Uuid>> referenceValues(EObject element, Set<EObject> restored) {
        List<EChange<Uuid>> changes = new ArrayList<>();
        for (EReference reference : element.eClass().getEAllReferences()) {
            if (reference.isContainment() || reference.isContainer() || !isRestorable(element, reference)) {
                continue;
            }
            List<EObject> values = reference.isMany()
                    ? (List<EObject>) element.eGet(reference)
                    : List.of((EObject) element.eGet(reference));
            for (EObject value : values) {
                if (!ancestor.getUuidResolver().hasUuid(value)
                        || !restored.contains(value) && !existsInTarget(value)) {
                    continue;
                }
                changes.add(reference.isMany()
                        ? FACTORY.createInsertReferenceChange(uuidOf(element), reference, uuidOf(value), APPEND)
                        : FACTORY.createReplaceSingleReferenceChange(uuidOf(element), reference, null, uuidOf(value)));
            }
        }
        return changes;
    }

    private static boolean isRestorable(EObject element, EStructuralFeature feature) {
        return feature.isChangeable() && !feature.isDerived() && !feature.isTransient()
                && element.eIsSet(feature);
    }
}
