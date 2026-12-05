package tools.vitruv.framework.vsum.branch.merge;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.vitruv.framework.vsum.branch.merge.IndirectConflictTracker.IndirectConflict;
import tools.vitruv.framework.vsum.branch.merge.IndirectConflictTracker.Side;
import tools.vitruv.framework.vsum.branch.merge.IndirectConflictTracker.WriteKind;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for {@link IndirectConflictTracker}.
 *
 * <p>Uses a dynamic metamodel with one class {@code Item} that has a single-valued
 * {@code name} and a multi-valued {@code tags} attribute. Each test seeds or replays a write
 * of one side and checks which overwrites by the other side are reported.
 */
class IndirectConflictTrackerTest {

    private static final String UUID = "uuid-1";
    private static final String NAME = UUID + "#name";
    private static final String TAGS = UUID + "#tags";

    private IndirectConflictTracker tracker;
    private EObject item;
    private Map<String, EObject> elements;

    @BeforeEach
    void setUp() {
        EcoreFactory factory = EcoreFactory.eINSTANCE;
        EAttribute name = factory.createEAttribute();
        name.setName("name");
        name.setEType(EcorePackage.Literals.ESTRING);
        EAttribute tags = factory.createEAttribute();
        tags.setName("tags");
        tags.setEType(EcorePackage.Literals.ESTRING);
        tags.setUpperBound(-1);
        EClass itemClass = factory.createEClass();
        itemClass.setName("Item");
        itemClass.getEStructuralFeatures().addAll(List.of(name, tags));
        EPackage pkg = factory.createEPackage();
        pkg.setName("test");
        pkg.setNsURI("http://test/indirect");
        pkg.getEClassifiers().add(itemClass);

        item = EcoreUtil.create(itemClass);
        elements = Map.of(UUID, item);
        tracker = new IndirectConflictTracker();
    }

    @Test
    @DisplayName("consequential write over the other side's original write is an INDIRECT_CONFLICT")
    void consequentialOverOriginalIsIndirectConflict() {
        setName("ours-user");
        tracker.recordWrite(NAME, Side.OURS, WriteKind.ORIGINAL);

        List<IndirectConflict> conflicts = replay(Side.THEIRS, Set.of(), Set.of(NAME), "theirs-derived");

        assertEquals(1, conflicts.size());
        IndirectConflict conflict = conflicts.get(0);
        assertEquals(MergeConflict.ConflictType.INDIRECT_CONFLICT, conflict.conflict().getType());
        assertEquals(UUID, conflict.conflict().getElementUuid());
        assertEquals("name", conflict.conflict().getConflictingFeature());
        assertEquals("ours-user", conflict.conflict().getOursValue());
        assertEquals("theirs-derived", conflict.conflict().getTheirsValue());
        assertEquals(NAME, conflict.footprint());
        assertEquals("ours-user", conflict.overwrittenValue());
    }

    @Test
    @DisplayName("original write over the other side's consequential write is a USER_VS_DERIVED_CONFLICT")
    void originalOverConsequentialIsUserVsDerivedConflict() {
        setName("ours-derived");
        tracker.recordWrite(NAME, Side.OURS, WriteKind.CONSEQUENTIAL);

        List<IndirectConflict> conflicts = replay(Side.THEIRS, Set.of(NAME), Set.of(), "theirs-user");

        assertEquals(1, conflicts.size());
        assertEquals(MergeConflict.ConflictType.USER_VS_DERIVED_CONFLICT,
                conflicts.get(0).conflict().getType());
        assertEquals("ours-derived", conflicts.get(0).conflict().getOursValue());
        assertEquals("theirs-user", conflicts.get(0).conflict().getTheirsValue());
    }

    @Test
    @DisplayName("the side roles are reported from the writer's perspective")
    void reportsValuesPerSide() {
        setName("theirs-user");
        tracker.recordWrite(NAME, Side.THEIRS, WriteKind.ORIGINAL);

        List<IndirectConflict> conflicts = replay(Side.OURS, Set.of(), Set.of(NAME), "ours-derived");

        assertEquals("ours-derived", conflicts.get(0).conflict().getOursValue());
        assertEquals("theirs-user", conflicts.get(0).conflict().getTheirsValue());
    }

    @Test
    @DisplayName("a write that keeps the value is not a conflict")
    void sameValueIsNoConflict() {
        setName("agreed");
        tracker.recordWrite(NAME, Side.OURS, WriteKind.ORIGINAL);

        assertTrue(replay(Side.THEIRS, Set.of(), Set.of(NAME), "agreed").isEmpty());
    }

    @Test
    @DisplayName("original over original is left to static direct conflict detection")
    void originalOverOriginalIsNotIndirect() {
        setName("ours-user");
        tracker.recordWrite(NAME, Side.OURS, WriteKind.ORIGINAL);

        assertTrue(replay(Side.THEIRS, Set.of(NAME), Set.of(), "theirs-user").isEmpty());
    }

    @Test
    @DisplayName("a side overwriting its own write is not a conflict")
    void sameSideIsNoConflict() {
        setName("ours-user");
        tracker.recordWrite(NAME, Side.OURS, WriteKind.ORIGINAL);

        assertTrue(replay(Side.OURS, Set.of(), Set.of(NAME), "ours-derived").isEmpty());
    }

    @Test
    @DisplayName("an overwritten footprint belongs to the writer afterwards")
    void overwriteTransfersOwnership() {
        setName("ours-user");
        tracker.recordWrite(NAME, Side.OURS, WriteKind.ORIGINAL);
        replay(Side.THEIRS, Set.of(), Set.of(NAME), "theirs-derived");

        assertTrue(replay(Side.THEIRS, Set.of(NAME), Set.of(), "theirs-user").isEmpty(),
                "THEIRS now owns the footprint, so its own later write is no conflict");
        assertEquals(1, replay(Side.OURS, Set.of(), Set.of(NAME), "ours-derived").size(),
                "an OURS consequential write over THEIRS' original write conflicts again");
    }

    @Test
    @DisplayName("multi-valued features are merged with set semantics and never conflict")
    void multiValuedFeatureIsIgnored() {
        tracker.recordWrite(TAGS, Side.OURS, WriteKind.ORIGINAL);

        Map<String, Object> before = tracker.snapshotOpposing(Side.THEIRS, elements);
        tags().add("theirs-derived");

        assertTrue(tracker.recordStep(Side.THEIRS, Set.of(), Set.of(TAGS), before, elements).isEmpty());
    }

    private List<IndirectConflict> replay(Side writer, Set<String> original, Set<String> consequential,
                                          String newName) {
        Map<String, Object> before = tracker.snapshotOpposing(writer, elements);
        setName(newName);
        return tracker.recordStep(writer, original, consequential, before, elements);
    }

    private void setName(String name) {
        item.eSet(item.eClass().getEStructuralFeature("name"), name);
    }

    @SuppressWarnings("unchecked")
    private List<Object> tags() {
        return (List<Object>) item.eGet(item.eClass().getEStructuralFeature("tags"));
    }
}
