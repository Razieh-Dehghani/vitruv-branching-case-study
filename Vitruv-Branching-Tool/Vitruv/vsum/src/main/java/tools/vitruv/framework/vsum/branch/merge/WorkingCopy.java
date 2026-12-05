package tools.vitruv.framework.vsum.branch.merge;

import static edu.kit.ipd.sdq.commons.util.org.eclipse.emf.ecore.resource.ResourceSetUtil.withGlobalFactories;

import edu.kit.ipd.sdq.commons.util.org.eclipse.emf.ecore.resource.ResourceCopier;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import tools.vitruv.change.atomic.uuid.Uuid;
import tools.vitruv.change.atomic.uuid.UuidResolver;
import tools.vitruv.change.composite.description.VitruviusChange;
import tools.vitruv.change.composite.description.VitruviusChangeResolverFactory;
import tools.vitruv.change.composite.recording.ChangeRecorder;
import tools.vitruv.framework.vsum.internal.InternalVirtualModel;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * A working copy of all models of a VSUM in which changes are recorded. On {@link #commit()} the
 * recorded changes are propagated to the VSUM like changes made in a view, so they are
 * persisted and the Reactions keep the other models consistent.
 *
 * <p>The copy carries the VSUM's UUIDs, so its elements are found by UUID rather than by their
 * position in a model, and the UUID the commit gives a created element can be read afterwards.
 * Before the commit, a created element can be given the UUID it has on another branch, so it
 * keeps its identity across branches.
 */
final class WorkingCopy implements AutoCloseable {

    private final InternalVirtualModel vsum;
    private final ResourceSet resourceSet;
    private final UuidResolver uuidResolver;
    private final ChangeRecorder recorder;

    WorkingCopy(InternalVirtualModel vsum) {
        this.vsum = vsum;
        this.resourceSet = withGlobalFactories(new ResourceSetImpl());
        this.uuidResolver = UuidResolver.create(resourceSet);
        Map<Resource, Resource> copies =
                ResourceCopier.copyViewResources(vsum.getViewSourceModels(), resourceSet);
        vsum.getUuidResolver().resolveResources(copies, uuidResolver);
        this.recorder = new ChangeRecorder(resourceSet);
        recorder.addToRecording(resourceSet);
        recorder.beginRecording();
    }

    ResourceSet resourceSet() {
        return resourceSet;
    }

    /** The copy's elements, keyed by their UUID. */
    Map<String, EObject> elementsByUuid() {
        Map<String, EObject> elements = new HashMap<>();
        resourceSet.getAllContents().forEachRemaining(content -> {
            if (content instanceof EObject element && uuidResolver.hasUuid(element)) {
                elements.put(uuidResolver.getUuid(element).toString(), element);
            }
        });
        return elements;
    }

    /** The copy of an element of the VSUM, or {@code null} if the copy does not contain it. */
    EObject copyOf(EObject vsumElement) {
        UuidResolver vsumUuids = vsum.getUuidResolver();
        if (!vsumUuids.hasUuid(vsumElement)) return null;
        Uuid uuid = vsumUuids.getUuid(vsumElement);
        return uuidResolver.hasEObject(uuid) ? uuidResolver.getEObject(uuid) : null;
    }

    /** Whether an element of the copy already has the given UUID. */
    boolean containsUuid(Uuid uuid) {
        return uuidResolver.hasEObject(uuid);
    }

    /** Gives an element created in the copy the UUID it is committed and propagated under. */
    void assignUuid(EObject createdElement, Uuid uuid) {
        uuidResolver.registerEObject(uuid, createdElement);
    }

    /** The UUID of an element of the copy, which a created element has once it is committed. */
    Optional<String> uuidOf(EObject element) {
        return uuidResolver.hasUuid(element)
                ? Optional.of(uuidResolver.getUuid(element).toString())
                : Optional.empty();
    }

    void commit() {
        VitruviusChange<Uuid> change = VitruviusChangeResolverFactory.forUuids(uuidResolver)
                .assignIds(recorder.endRecording());
        vsum.propagateChange(change);
    }

    @Override
    public void close() {
        recorder.close();
    }
}
