package tools.vitruv.framework.vsum.branch.merge;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EDataType;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;

import tools.vitruv.change.atomic.EChange;
import tools.vitruv.change.atomic.TypeInferringAtomicEChangeFactory;
import tools.vitruv.change.atomic.eobject.CreateEObject;
import tools.vitruv.change.atomic.eobject.DeleteEObject;
import tools.vitruv.change.atomic.eobject.EobjectFactory;
import tools.vitruv.change.atomic.hid.HierarchicalId;
import tools.vitruv.change.atomic.root.InsertRootEObject;
import tools.vitruv.change.atomic.root.RemoveRootEObject;
import tools.vitruv.change.atomic.root.RootFactory;

/**
 * Reconstructs live {@link EChange}<{@link HierarchicalId}> objects from serialized
 * {@link SemanticChangeLog.ChangeDto} entries.
 *
 * <p>Follows the same construction patterns as {@code AtomicEChangeCopier.copyOld()} --
 * creates empty EChange instances via EMF factories and sets their fields from the DTO.
 * The resulting EChanges can be passed to
 * {@code VitruviusChangeResolverFactory.forHierarchicalIds(resourceSet).resolveAndApply()}
 * for resolution and application.
 *
 * <p>EClass resolution is done by scanning {@code EPackage.Registry.INSTANCE} for the
 * class name. For the prototype, this works because our metamodel class names are unique.
 */
public class ChangeDtoDeserializer {

    private static final Logger LOGGER = LogManager.getLogger(ChangeDtoDeserializer.class);
    private static final TypeInferringAtomicEChangeFactory FACTORY =
            TypeInferringAtomicEChangeFactory.getInstance();

    private static final String UNKNOWN_UUID = "unknown";
    private static final String PLACEHOLDER_PREFIX = "created-in-transaction:";

    private final String sourceUriPrefix;
    private final String targetUriPrefix;
    private int createCounter = 0;
    // Maps original DTO element IDs to the placeholder ids of newly created objects
    private final Map<String, String> createdElementPlaceholders = new HashMap<>();
    private final Map<String, String> createdElementSourceUuids = new HashMap<>();

    /**
     * @param sourceUriPrefix URI prefix in the captured HierarchicalIds (from the source branch)
     * @param targetUriPrefix URI prefix in the target VSUM's resources
     */
    public ChangeDtoDeserializer(String sourceUriPrefix, String targetUriPrefix) {
        this.sourceUriPrefix = sourceUriPrefix;
        this.targetUriPrefix = targetUriPrefix;
    }

    /** Deserializes without URI normalization (same-dir usage). */
    public ChangeDtoDeserializer() {
        this(null, null);
    }

    /**
     * Deserializes a list of DTOs into live EChange objects.
     */
    public List<EChange<HierarchicalId>> deserializeAll(List<SemanticChangeLog.ChangeDto> dtos) {
        List<EChange<HierarchicalId>> changes = new ArrayList<>();
        for (SemanticChangeLog.ChangeDto dto : dtos) {
            try {
                changes.add(deserialize(dto));
            } catch (Exception e) {
                LOGGER.error("Failed to deserialize DTO: {} -- {}", dto, e.getMessage());
                throw new IllegalStateException("Cannot deserialize change DTO: " + dto, e);
            }
        }
        return changes;
    }

    /**
     * The source-branch UUIDs of the elements created by the deserialized changes, keyed by the
     * placeholder id of their {@link CreateEObject} change.
     */
    public Map<String, String> createdElementSourceUuids() {
        return Map.copyOf(createdElementSourceUuids);
    }

    @SuppressWarnings("unchecked")
    public EChange<HierarchicalId> deserialize(SemanticChangeLog.ChangeDto dto) {
        return switch (dto.changeType) {
            case "CreateEObject" -> deserializeCreate(dto);
            case "DeleteEObject" -> deserializeDelete(dto);
            case "InsertRootEObject" -> deserializeInsertRoot(dto);
            case "RemoveRootEObject" -> deserializeRemoveRoot(dto);
            case "InsertEReference" -> deserializeInsertReference(dto);
            case "RemoveEReference" -> deserializeRemoveReference(dto);
            case "ReplaceSingleValuedEReference" -> deserializeReplaceReference(dto);
            case "InsertEAttributeValue" -> deserializeInsertAttribute(dto);
            case "RemoveEAttributeValue" -> deserializeRemoveAttribute(dto);
            case "ReplaceSingleValuedEAttribute" -> deserializeReplaceAttribute(dto);
            default -> throw new IllegalArgumentException("Unknown change type: " + dto.changeType);
        };
    }

    /**
     * A created element has no id in the target yet, so it is identified by a placeholder id until
     * the replay creates it. Placeholders have their own namespace so that they can never be
     * mistaken for an id recorded in a changelog.
     */
    private EChange<HierarchicalId> deserializeCreate(SemanticChangeLog.ChangeDto dto) {
        CreateEObject<HierarchicalId> c = EobjectFactory.eINSTANCE.createCreateEObject();
        String placeholder = PLACEHOLDER_PREFIX + createCounter++;
        c.setAffectedElement(new HierarchicalId(placeholder));
        c.setAffectedEObjectType(resolveEClass(eClassName(dto)));
        // Remember mapping: original DTO ID → placeholder (for subsequent InsertEReference).
        // Store both the file-based HID and the UUID because InsertEReference.newValueId
        // is a UUID (from SemanticChangeEntryToChangeDtoConverter), not a file HID.
        if (dto.affectedElementId != null) {
            createdElementPlaceholders.put(dto.affectedElementId, placeholder);
        }
        if (hasUuid(dto)) {
            createdElementPlaceholders.put(dto.affectedElementUuid, placeholder);
            createdElementSourceUuids.put(placeholder, dto.affectedElementUuid);
        }
        return c;
    }

    /**
     * A deleted element is identified by its UUID only: its recorded position refers to the source
     * branch's model at recording time, where a different element may sit in the target.
     */
    private EChange<HierarchicalId> deserializeDelete(SemanticChangeLog.ChangeDto dto) {
        requireUuid(dto);
        DeleteEObject<HierarchicalId> c = EobjectFactory.eINSTANCE.createDeleteEObject();
        c.setAffectedElement(affected(dto));
        c.setAffectedEObjectType(resolveEClass(eClassName(dto)));
        return c;
    }

    /**
     * affectedEObjectType is populated by Tural's serializer but not by our
     * SemanticChangeEntryToChangeDtoConverter; fall back to affectedEClassName.
     */
    private static String eClassName(SemanticChangeLog.ChangeDto dto) {
        return dto.affectedEObjectType != null ? dto.affectedEObjectType : dto.affectedEClassName;
    }

    private EChange<HierarchicalId> deserializeInsertRoot(SemanticChangeLog.ChangeDto dto) {
        InsertRootEObject<HierarchicalId> c = RootFactory.eINSTANCE.createInsertRootEObject();
        c.setNewValue(hidOrPlaceholder(dto.newValueId));
        c.setUri(normalizeUri(dto.resourceUri));
        c.setIndex(dto.index);
        return c;
    }

    /** A removed root is identified by its UUID only, like a deleted element. */
    private EChange<HierarchicalId> deserializeRemoveRoot(SemanticChangeLog.ChangeDto dto) {
        requireUuid(dto);
        RemoveRootEObject<HierarchicalId> c = RootFactory.eINSTANCE.createRemoveRootEObject();
        c.setOldValue(hidOrPlaceholder(dto.affectedElementUuid));
        c.setUri(normalizeUri(dto.resourceUri));
        c.setIndex(dto.index);
        return c;
    }

    @SuppressWarnings("unchecked")
    private EChange<HierarchicalId> deserializeInsertReference(SemanticChangeLog.ChangeDto dto) {
        EReference ref = resolveReference(dto.affectedEClassName, dto.featureName);
        return (EChange<HierarchicalId>) (EChange<?>) FACTORY.createInsertReferenceChange(
                affected(dto), ref, hidOrPlaceholder(dto.newValueId), dto.index);
    }

    @SuppressWarnings("unchecked")
    private EChange<HierarchicalId> deserializeRemoveReference(SemanticChangeLog.ChangeDto dto) {
        EReference ref = resolveReference(dto.affectedEClassName, dto.featureName);
        return (EChange<HierarchicalId>) (EChange<?>) FACTORY.createRemoveReferenceChange(
                affected(dto), ref, hidOrPlaceholder(dto.oldValueId), dto.index);
    }

    @SuppressWarnings("unchecked")
    private EChange<HierarchicalId> deserializeReplaceReference(SemanticChangeLog.ChangeDto dto) {
        EReference ref = resolveReference(dto.affectedEClassName, dto.featureName);
        return (EChange<HierarchicalId>) (EChange<?>) FACTORY.createReplaceSingleReferenceChange(
                affected(dto), ref, hidOrPlaceholder(dto.oldValueId), hidOrPlaceholder(dto.newValueId));
    }

    @SuppressWarnings("unchecked")
    private EChange<HierarchicalId> deserializeInsertAttribute(SemanticChangeLog.ChangeDto dto) {
        EAttribute attr = resolveAttribute(dto.affectedEClassName, dto.featureName);
        Object value = convertValue(dto.newLiteralValue, attr);
        return (EChange<HierarchicalId>) (EChange<?>) FACTORY.createInsertAttributeChange(
                affected(dto), attr, dto.index, value);
    }

    @SuppressWarnings("unchecked")
    private EChange<HierarchicalId> deserializeRemoveAttribute(SemanticChangeLog.ChangeDto dto) {
        EAttribute attr = resolveAttribute(dto.affectedEClassName, dto.featureName);
        Object value = convertValue(dto.oldLiteralValue, attr);
        return (EChange<HierarchicalId>) (EChange<?>) FACTORY.createRemoveAttributeChange(
                affected(dto), attr, dto.index, value);
    }

    @SuppressWarnings("unchecked")
    private EChange<HierarchicalId> deserializeReplaceAttribute(SemanticChangeLog.ChangeDto dto) {
        EAttribute attr = resolveAttribute(dto.affectedEClassName, dto.featureName);
        Object oldVal = convertValue(dto.oldLiteralValue, attr);
        Object newVal = convertValue(dto.newLiteralValue, attr);
        return (EChange<HierarchicalId>) (EChange<?>) FACTORY.createReplaceSingleAttributeChange(
                affected(dto), attr, oldVal, newVal);
    }

    /**
     * The affected element by its UUID, which stays valid when the target branch moved the
     * element; by its hierarchical path only if the change does not record a UUID.
     */
    private HierarchicalId affected(SemanticChangeLog.ChangeDto dto) {
        return hasUuid(dto) ? hidOrPlaceholder(dto.affectedElementUuid) : hid(dto.affectedElementId);
    }

    private static boolean hasUuid(SemanticChangeLog.ChangeDto dto) {
        return dto.affectedElementUuid != null && !UNKNOWN_UUID.equals(dto.affectedElementUuid);
    }

    private static void requireUuid(SemanticChangeLog.ChangeDto dto) {
        if (!hasUuid(dto)) {
            throw new IllegalStateException("Cannot replay " + dto.changeType + " of "
                    + dto.affectedElementId + ": the changelog records no UUID for the element");
        }
    }

    /**
     * Resolves an ID to a HierarchicalId using the normalized resource-based path.
     * Used for affectedElement in feature/attribute changes (element is already in a resource).
     */
    private HierarchicalId hid(String idString) {
        if (idString == null) return null;
        return new HierarchicalId(normalizeId(idString));
    }

    /**
     * Resolves an ID, returning the placeholder id if the element is created by this transaction.
     * Used for newValue/oldValue in reference changes (element may not be in a resource yet).
     */
    private HierarchicalId hidOrPlaceholder(String idString) {
        if (idString == null) return null;
        String placeholder = createdElementPlaceholders.get(idString);
        if (placeholder != null) {
            return new HierarchicalId(placeholder);
        }
        return new HierarchicalId(normalizeId(idString));
    }

    /**
     * Normalizes a HierarchicalId string so it resolves against the target VSUM's resources.
     * Extracts the model filename + fragment from the source ID and reconstructs with
     * the target URI prefix, since the source IDs contain absolute paths from a
     * different temp directory.
     */
    private String normalizeId(String id) {
        if (id == null || targetUriPrefix == null) return id;
        if (!id.contains("file:")) return id; // only normalize file URIs, not UUIDs or placeholders

        // Split on # to separate resource URI from fragment
        int hashIdx = id.indexOf('#');
        String resourcePart = hashIdx >= 0 ? id.substring(0, hashIdx) : id;
        String fragment = hashIdx >= 0 ? id.substring(hashIdx) : "";

        // Extract just the filename from the resource URI
        int lastSlash = resourcePart.lastIndexOf('/');
        if (lastSlash >= 0) {
            String fileName = resourcePart.substring(lastSlash + 1);
            return targetUriPrefix + "/" + fileName + fragment;
        }
        return id;
    }

    private String normalizeUri(String uri) {
        if (uri == null || targetUriPrefix == null) return uri;
        if (!uri.contains("file:")) return uri;

        int lastSlash = uri.lastIndexOf('/');
        if (lastSlash >= 0) {
            String fileName = uri.substring(lastSlash + 1);
            return targetUriPrefix + "/" + fileName;
        }
        return uri;
    }

    private EClass resolveEClass(String className) {
        if (className == null) {
            throw new IllegalArgumentException("Cannot resolve null class name");
        }
        for (Object value : EPackage.Registry.INSTANCE.values()) {
            EPackage pkg = null;
            if (value instanceof EPackage p) {
                pkg = p;
            } else if (value instanceof EPackage.Descriptor desc) {
                try {
                    pkg = desc.getEPackage();
                } catch (Exception e) {
                    continue;
                }
            }
            if (pkg != null) {
                EClassifier classifier = pkg.getEClassifier(className);
                if (classifier instanceof EClass eClass) {
                    return eClass;
                }
            }
        }
        throw new IllegalStateException("EClass not found in EPackage registry: " + className);
    }

    private EAttribute resolveAttribute(String className, String featureName) {
        EClass eClass = resolveEClass(className);
        EStructuralFeature feature = eClass.getEStructuralFeature(featureName);
        if (feature instanceof EAttribute attr) return attr;
        throw new IllegalStateException("EAttribute '%s' not found on %s".formatted(featureName, className));
    }

    private EReference resolveReference(String className, String featureName) {
        EClass eClass = resolveEClass(className);
        EStructuralFeature feature = eClass.getEStructuralFeature(featureName);
        if (feature instanceof EReference ref) return ref;
        throw new IllegalStateException("EReference '%s' not found on %s".formatted(featureName, className));
    }

    /**
     * Converts a DTO value (which Gson may have deserialized as Double for numbers)
     * back to the correct type for the attribute.
     */
    private Object convertValue(Object raw, EAttribute attr) {
        if (raw == null) return null;
        EDataType type = attr.getEAttributeType();
        String stringValue = raw.toString();
        // Gson deserializes all numbers as Double. Convert to int string if the target type is integer.
        String typeName = type.getName();
        if (raw instanceof Double d && ("EInt".equals(typeName) || "EIntegerObject".equals(typeName)
                || "int".equals(typeName) || "Integer".equals(typeName))) {
            stringValue = String.valueOf(d.intValue());
        }
        return EcoreUtil.createFromString(type, stringValue);
    }
}
