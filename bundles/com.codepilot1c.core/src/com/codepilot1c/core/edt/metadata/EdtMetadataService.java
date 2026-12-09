package com.codepilot1c.core.edt.metadata;

import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Locale;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.LinkedHashSet;
import java.util.IdentityHashMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.Platform;
import org.eclipse.emf.common.util.EMap;
import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EDataType;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EEnumLiteral;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.bm.core.IBmCrossReference;
import com._1c.g5.v8.bm.core.IBmEngine;
import com._1c.g5.v8.bm.core.BmNameAlreadyInUseException;
import com._1c.g5.v8.bm.core.IBmNamespace;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmPlatformTransaction;
import com._1c.g5.v8.dt.rights.IRightInfosService;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmPlatformGlobalEditingContext;
import com._1c.g5.v8.derived.IDerivedDataManager;
import com._1c.g5.v8.dt.core.filesystem.IQualifiedNameFilePathConverter;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.core.platform.IExternalObjectProject;
import com._1c.g5.v8.dt.core.platform.IDependentProject;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.form.model.AbstractDataPath;
import com._1c.g5.v8.dt.form.model.AbstractFormAttribute;
import com._1c.g5.v8.dt.form.model.AutoCommandBar;
import com._1c.g5.v8.dt.form.model.Button;
import com._1c.g5.v8.dt.form.model.CommandHandler;
import com._1c.g5.v8.dt.form.model.CommandBarHolder;
import com._1c.g5.v8.dt.form.model.DataPath;
import com._1c.g5.v8.dt.form.model.DynamicListExtInfo;
import com._1c.g5.v8.dt.form.model.EventHandler;
import com._1c.g5.v8.dt.form.model.EventHandlerContainer;
import com._1c.g5.v8.dt.form.model.EventHandlerExtension;
import com._1c.g5.v8.dt.form.model.ExtendedMethodCallType;
import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.form.model.FormAttribute;
import com._1c.g5.v8.dt.form.model.FormAttributeColumn;
import com._1c.g5.v8.dt.form.model.FormChildrenGroup;
import com._1c.g5.v8.dt.form.model.FormCommand;
import com._1c.g5.v8.dt.form.model.FormVisualEntity;
import com._1c.g5.v8.dt.form.model.ExtensionAdoptedProperty;
import com._1c.g5.v8.dt.form.model.FormCommandHandlerContainer;
import com._1c.g5.v8.dt.form.model.FormFactory;
import com._1c.g5.v8.dt.form.model.FormPackage;
import com._1c.g5.v8.dt.form.model.FormField;
import com._1c.g5.v8.dt.form.model.FormStandardCommand;
import com._1c.g5.v8.dt.form.model.FormStandardCommandSource;
import com._1c.g5.v8.dt.form.model.FieldExtInfo;
import com._1c.g5.v8.dt.form.model.HtmlFieldExtInfo;
import com._1c.g5.v8.dt.form.model.ManagedFormFieldType;
import com._1c.g5.v8.dt.form.model.ButtonGroupExtInfo;
import com._1c.g5.v8.dt.form.model.CommandBarExtInfo;
import com._1c.g5.v8.dt.form.model.ColumnGroupExtInfo;
import com._1c.g5.v8.dt.form.model.FormGroup;
import com._1c.g5.v8.dt.form.model.GroupExtInfo;
import com._1c.g5.v8.dt.form.model.ManagedFormButtonType;
import com._1c.g5.v8.dt.form.model.ManagedFormGroupType;
import com._1c.g5.v8.dt.form.model.PageGroupExtInfo;
import com._1c.g5.v8.dt.form.model.ReportFormExtInfo;
import com._1c.g5.v8.dt.form.model.PagesGroupExtInfo;
import com._1c.g5.v8.dt.form.model.PopupGroupExtInfo;
import com._1c.g5.v8.dt.form.model.UsualGroupExtInfo;
import com._1c.g5.v8.dt.form.model.UsualGroupRepresentation;
import com._1c.g5.v8.dt.form.model.FormItem;
import com._1c.g5.v8.dt.form.model.FormItemContainer;
import com._1c.g5.v8.dt.form.model.Table;
import com._1c.g5.v8.dt.form.model.TooltipContainer;
import com._1c.g5.v8.dt.form.model.Titled;
import com._1c.g5.v8.dt.form.model.Visible;
import com._1c.g5.v8.dt.mcore.Command;
import com._1c.g5.v8.dt.mcore.CommandGroup;
import com._1c.g5.v8.dt.form.service.item.FormNewItemDescriptor;
import com._1c.g5.v8.dt.form.service.item.IFormItemManagementService;
import com._1c.g5.v8.dt.form.service.FormObjectCounterpartSearcherFactory;
import com._1c.g5.v8.dt.form.service.datasourceinfo.IDataSourceInfoAssociationService;
import com._1c.g5.v8.dt.mcore.DateQualifiers;
import com._1c.g5.v8.dt.mcore.DateFractions;
import com._1c.g5.v8.dt.mcore.Event;
import com._1c.g5.v8.dt.mcore.FontDef;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.ColorRef;
import com._1c.g5.v8.dt.mcore.FieldSource;
import com._1c.g5.v8.dt.mcore.SourceType;
import com._1c.g5.v8.dt.mcore.Picture;
import com._1c.g5.v8.dt.mcore.PictureRef;
import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.mcore.PaletteColor;
import com._1c.g5.v8.dt.mcore.NamedElement;
import com._1c.g5.v8.dt.mcore.NumberQualifiers;
import com._1c.g5.v8.dt.mcore.NumberValue;
import com._1c.g5.v8.dt.mcore.StringQualifiers;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.mcore.util.McoreUtil;
import com._1c.g5.v8.dt.metadata.common.ApplicationUsePurpose;
import com._1c.g5.v8.dt.metadata.mdclass.BasicFeature;
import com._1c.g5.v8.dt.metadata.mdclass.AbstractForm;
import com._1c.g5.v8.dt.metadata.mdclass.BasicForm;
import com._1c.g5.v8.dt.metadata.mdclass.CommonPicture;
import com._1c.g5.v8.dt.metadata.mdclass.ExternalReport;
import com._1c.g5.v8.dt.metadata.mdclass.Report;
import com._1c.g5.v8.dt.metadata.mdclass.Role;
import com._1c.g5.v8.dt.metadata.mdclass.StandardAttribute;
import com._1c.g5.v8.dt.md.resource.StandardAttributeUtil;
import com._1c.g5.v8.dt.rights.model.RoleDescription;
import com._1c.g5.v8.dt.metadata.mdclass.BasicTemplate;
import com._1c.g5.v8.dt.metadata.mdclass.CompatibilityMode;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.DataProcessor;
import com._1c.g5.v8.dt.metadata.mdclass.Document;
import com._1c.g5.v8.dt.metadata.mdclass.FormType;
import com._1c.g5.v8.dt.metadata.mdclass.HTTPMethod;
import com._1c.g5.v8.dt.metadata.mdclass.URLTemplate;
import com._1c.g5.v8.dt.metadata.mdclass.TemplateType;
import com._1c.g5.v8.dt.metadata.mdclass.AdjustableBoolean;
import com._1c.g5.v8.dt.metadata.mdclass.BasicCommand;
import com._1c.g5.v8.dt.platform.core.typeinfo.TypeDescriptionInfoWithTypeInfo;
import com._1c.g5.v8.dt.platform.core.typeinfo.TypeInfo;
import com._1c.g5.v8.dt.platform.core.typeinfo.TypeProviderService;
import com._1c.g5.v8.dt.platform.version.Version;
import com._1c.g5.v8.dt.metadata.mdclass.ScriptVariant;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.md.extension.adopt.IModelObjectAdopter;
import com._1c.g5.v8.dt.moxel.Cell;
import com._1c.g5.v8.dt.moxel.Column;
import com._1c.g5.v8.dt.moxel.Columns;
import com._1c.g5.v8.dt.moxel.Merge;
import com._1c.g5.v8.dt.moxel.MoxelFactory;
import com._1c.g5.v8.dt.moxel.MoxelResourceMxl;
import com.codepilot1c.core.edt.compare.SpreadsheetMergeCodec;
import com._1c.g5.v8.dt.moxel.NamedItemCells;
import com._1c.g5.v8.dt.moxel.Rect;
import com._1c.g5.v8.dt.moxel.Row;
import com._1c.g5.v8.dt.moxel.RowsArea;
import com._1c.g5.v8.dt.moxel.SpreadsheetDocument;
import com.codepilot1c.core.edt.forms.AdoptedFormAppearanceVerification;
import com.codepilot1c.core.edt.forms.BslHandlerStubGenerator;
import com.codepilot1c.core.edt.forms.BslHandlerStubGenerator.TargetContext;
import com.codepilot1c.core.edt.forms.BslHandlerStubWriter;
import com.codepilot1c.core.edt.forms.BslHandlerStubWriter.StubWriteOutcome;
import com.codepilot1c.core.edt.forms.CreateFormRequest;
import com.codepilot1c.core.edt.forms.CreateFormResult;
import com.codepilot1c.core.edt.forms.EventHandlerTargetResolver;
import com.codepilot1c.core.edt.forms.EventHandlerTargetResolver.ResolvedEvent;
import com.codepilot1c.core.edt.forms.ExtendedMethodCallTypeResolver;
import com.codepilot1c.core.edt.forms.FormHandlerRegionResolver;
import com.codepilot1c.core.edt.forms.FormItemInformationEventCatalog;
import com.codepilot1c.core.edt.forms.FormModuleRegion;
import com.codepilot1c.core.edt.forms.FormOwnerStrategy;
import com.codepilot1c.core.edt.forms.FormRecipeMode;
import com.codepilot1c.core.edt.forms.FormRecipePartialFailureException;
import com.codepilot1c.core.edt.forms.FormRecipePartialFailureException.BmState;
import com.codepilot1c.core.edt.forms.FormRecipePartialFailureException.FailurePhase;
import com.codepilot1c.core.edt.forms.FormRecipePartialFailureException.RollbackStatus;
import com.codepilot1c.core.edt.forms.FormRecipePartialFailureException.SerializedModelState;
import com.codepilot1c.core.edt.forms.FormRecipeRequest;
import com.codepilot1c.core.edt.forms.FormRecipeResult;
import com.codepilot1c.core.edt.forms.HandlerStubReport;
import com.codepilot1c.core.edt.forms.FormUsage;
import com.codepilot1c.core.edt.forms.HandlerStubKind;
import com.codepilot1c.core.edt.forms.HandlerRegionTarget;
import com.codepilot1c.core.edt.forms.InspectFormLayoutRequest;
import com.codepilot1c.core.edt.forms.InspectFormLayoutResult;
import com.codepilot1c.core.edt.forms.ModuleFileWriter;
import com.codepilot1c.core.edt.forms.FormBindingDiagnostics;
import com.codepilot1c.core.edt.forms.ModuleFileWriter.IFileModuleFileWriter;
import com.codepilot1c.core.edt.forms.FormCommandUpdate;
import com.codepilot1c.core.edt.forms.UpdateFormModelRequest;
import com.codepilot1c.core.edt.forms.UpdateFormModelResult;
import com.codepilot1c.core.edt.BmObjectHelper;
import com.codepilot1c.core.logging.LogSanitizer;
import com.codepilot1c.core.logging.VibeLogger;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.osgi.framework.Bundle;

/**
 * Service for EDT BM metadata creation.
 */
public class EdtMetadataService {

    private static final String RU_LANGUAGE = "ru"; //$NON-NLS-1$
    private static final long CONFIG_SERIALIZATION_WAIT_MS = 30_000L;
    private static final long CONFIG_SERIALIZATION_POLL_MS = 500L;
    private static final long EXPORT_DERIVED_WAIT_MS = Long.getLong("codepilot1c.edt.export.wait.ms", 120_000L); //$NON-NLS-1$
    private static final String EXPORT_SEGMENT_OBJECTS = "EXP_O"; //$NON-NLS-1$
    private static final String EXPORT_SEGMENT_BLOBS = "EXP_B"; //$NON-NLS-1$
    private static final String FORM_EXTENSION_SEGMENT = "FORM_EXT"; //$NON-NLS-1$
    private static final long FORM_MATERIALIZATION_POLL_MS =
            Long.getLong("codepilot1c.edt.form.materialization.poll.ms", 500L); //$NON-NLS-1$
    private static final String EN_LANGUAGE = "en"; //$NON-NLS-1$
    private static final String FORM_BUNDLE_ID = "com._1c.g5.v8.dt.form"; //$NON-NLS-1$
    private static final String PLATFORM_BUNDLE_ID = "com._1c.g5.v8.dt.platform"; //$NON-NLS-1$
    private static final String RIGHTS_BUNDLE_ID = "com._1c.g5.v8.dt.rights"; //$NON-NLS-1$
    private static final String RIGHTS_PLUGIN_CLASS = "com._1c.g5.v8.dt.rights.RightsPlugin"; //$NON-NLS-1$
    private static final String FORM_GENERATOR_CLASS = "com._1c.g5.v8.dt.form.generator.IFormGenerator"; //$NON-NLS-1$
    private static final String FORM_FIELD_GENERATOR_CLASS = "com._1c.g5.v8.dt.form.generator.IFormFieldGenerator"; //$NON-NLS-1$
    private static final String FORM_FIELD_INFO_CLASS = "com._1c.g5.v8.dt.form.generator.FormFieldInfo"; //$NON-NLS-1$
    private static final String FORM_GENERATOR_TYPE_CLASS = "com._1c.g5.v8.dt.form.generator.FormType"; //$NON-NLS-1$
    private static final String VERSION_CLASS = "com._1c.g5.v8.dt.platform.version.Version"; //$NON-NLS-1$
    private static final String DEFAULT_BASIC_FEATURE_TYPE = "String"; //$NON-NLS-1$
    private static final String COMMON_MODULE_PREFIX = "CommonModule."; //$NON-NLS-1$
    private static final VibeLogger.CategoryLogger LOG = VibeLogger.forClass(EdtMetadataService.class);
    private static final Map<String, String> ATTRIBUTE_NAME_ALIASES = createAttributeNameAliases();
    private static final Map<String, String> TOP_LEVEL_PROPERTY_ALIASES = createTopLevelPropertyAliases();
    private static final Map<String, Set<String>> RESERVED_ATTRIBUTE_FALLBACK = createReservedAttributeFallback();
    private static final Set<String> FORBIDDEN_FORM_ATTRIBUTE_TYPE_PREFIXES = Set.of(
            "array", "map", "массив", "соответствие"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    private static final String FORM_ATTRIBUTE_NOT_FOUND_RECOVERY =
            "recovery_hint={inspect_form_layout:true, next_step:'create_or_upsert_form_attribute_first_or_use_correct_name', tool:'apply_form_recipe.attributes'}"; //$NON-NLS-1$
    private static final String FORM_ATTRIBUTE_TYPE_RECOVERY =
            "recovery_hint={inspect_type_candidates:true, avoid_blind_guess:'SpreadsheetDocument/ТабличныйДокумент', next_step:'use_supported_attribute_type_or_visual_field_widget'}"; //$NON-NLS-1$
    private static final Set<String> FORM_MUTATION_META_KEYS = Set.of(
            "op", //$NON-NLS-1$
            "name", //$NON-NLS-1$
            "itemname", //$NON-NLS-1$
            "itemid", //$NON-NLS-1$
            "parentitemname", //$NON-NLS-1$
            "parentitemid", //$NON-NLS-1$
            "index", //$NON-NLS-1$
            "set", //$NON-NLS-1$
            "properties", //$NON-NLS-1$
            "action", //$NON-NLS-1$
            "commandname", //$NON-NLS-1$
            "command" //$NON-NLS-1$
    );

    private final EdtMetadataGateway gateway;
    private final FormConditionalAppearanceSupport formConditionalAppearance;
    private final EdtNativeCreation nativeCreation;
    private final MetadataProjectReadinessChecker readinessChecker;
    private final FormOwnerStrategy formOwnerStrategy;
    private final CommandGroupResolver commandGroupResolver;
    private final EventHandlerTargetResolver eventHandlerTargetResolver;
    private final ModuleFileWriter moduleFileWriter;
    private final ExtendedMethodCallTypeResolver extendedMethodCallTypeResolver;

    private record TypeSpec(
            String typeQuery,
            Integer stringLength,
            Boolean stringFixed,
            Integer numberPrecision,
            Integer numberScale,
            Boolean numberNonNegative,
            DateFractions dateFractions
    ) {
        static TypeSpec of(String typeQuery) {
            return new TypeSpec(typeQuery, null, null, null, null, null, null);
        }
    }

    public EdtMetadataService() {
        this(new EdtMetadataGateway());
    }

    public EdtMetadataService(EdtMetadataGateway gateway) {
        this(gateway, new EventHandlerTargetResolver(
                new FormItemInformationEventCatalog(gateway::getFormItemInformationService)));
    }

    /**
     * Test/DI-injection constructor: accepts an {@link EventHandlerTargetResolver}
     * instance (e.g. one backed by a fake {@code EventHandlerCatalog}), so event-handler
     * wiring stays unit-testable without a live EDT/BM/OSGi session.
     */
    EdtMetadataService(EdtMetadataGateway gateway, EventHandlerTargetResolver eventHandlerTargetResolver) {
        this(gateway, eventHandlerTargetResolver, new IFileModuleFileWriter());
    }

    /**
     * Test/DI-injection constructor: additionally accepts a {@link ModuleFileWriter}
     * seam (e.g. an in-memory fake), so the post-export BSL handler-stub write
     * (07-03, STUB-01/STUB-06) stays unit-testable without a live workspace {@code IFile}.
     */
    EdtMetadataService(
            EdtMetadataGateway gateway,
            EventHandlerTargetResolver eventHandlerTargetResolver,
            ModuleFileWriter moduleFileWriter) {
        this.gateway = gateway;
        this.formConditionalAppearance = new FormConditionalAppearanceSupport(gateway);
        this.nativeCreation = new EdtNativeCreation(gateway);
        this.readinessChecker = new MetadataProjectReadinessChecker(gateway);
        this.formOwnerStrategy = FormOwnerStrategy.defaultStrategy();
        this.commandGroupResolver = new CommandGroupResolver();
        this.eventHandlerTargetResolver = eventHandlerTargetResolver;
        this.moduleFileWriter = moduleFileWriter;
        this.extendedMethodCallTypeResolver = new ExtendedMethodCallTypeResolver();
    }

    public boolean isEdtAvailable() {
        return gateway.isEdtAvailable();
    }

    private String resolvePlatformVersionString(IProject project) {
        Object version = gateway.resolvePlatformVersion(project);
        return version == null ? null : version.toString();
    }

    /** Detached native defaults, optionally alongside actual metadata properties. */
    public Map<String,Object> inspectCreationDefaults(String projectName,String targetFqn,String className,Set<String> fields) {
        IProject project=gateway.resolveProject(projectName);
        if(project==null || !project.isAccessible()){throw new MetadataOperationException(MetadataOperationCode.METADATA_NOT_FOUND,"Project is not accessible: "+projectName,false);}
        readinessChecker.ensureReady(project);
        return executeRead(project, tx -> nativeCreation.inProject(project, () -> {
            MdObject target=null;EObject owner=null;EClass type=null;
            if(targetFqn!=null && !targetFqn.isBlank()) {
                Configuration configuration=gateway.getConfigurationProvider().getConfiguration(project);
                Configuration mapped=tx.toTransactionObject(configuration);
                target=resolvePropertyTarget(mapped==null?configuration:mapped,targetFqn);
                if(target==null){throw new MetadataOperationException(MetadataOperationCode.METADATA_NOT_FOUND,"Metadata not found: "+targetFqn,false);}
                type=target.eClass();owner=target.eContainer();
                if(owner instanceof Configuration){owner=null;}
            } else {
                Object classifier=com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage.eINSTANCE.getEClassifier(className);
                if(!(classifier instanceof EClass c) || c.isAbstract()){throw new IllegalArgumentException("Specify a concrete EDT mdclass class_name or target_fqn");}
                type=c;
            }
            EObject defaults=nativeCreation.create(type,owner);
            Map<String,Object> out=new LinkedHashMap<>();
            out.put("project",projectName);out.put("class_name",type.getName());out.put("strategy","edt-project-aware-model-factory");
            out.put("platform_version",resolvePlatformVersionString(project));
            out.put("native_defaults",EdtCreationProperties.inspect(defaults,fields));
            if(target!=null){out.put("actual",EdtCreationProperties.inspect(target,fields));}
            out.put("persisted_xml_checked",false);
            out.put("note","Effective values and model_is_set are distinct from serialized presence. Compare exported XML separately; differences from defaults can be intentional overrides.");
            return out;
        }));
    }

    public MetadataOperationResult createMetadata(CreateMetadataRequest request) {
        String opId = LogSanitizer.newId("edt-create"); //$NON-NLS-1$
        long startedAt = System.currentTimeMillis();
        LOG.info("[%s] createMetadata START project=%s kind=%s name=%s", // $NON-NLS-1$
                opId, request.projectName(), request.kind(), request.name());
        request.validate();
        gateway.ensureMutationRuntimeAvailable();
        IProject project = requireProject(request.projectName());
        readinessChecker.ensureReady(project);
        if (request.kind() == MetadataKind.PALETTE_COLOR) {
            requirePaletteColorPlatform(project);
        }
        LOG.debug("[%s] Project is ready: %s", opId, project.getName()); //$NON-NLS-1$
        repairConfigurationMissingUuids(project, opId);

        IConfigurationProvider configurationProvider = gateway.getConfigurationProvider();
        Configuration configuration = configurationProvider.getConfiguration(project);
        boolean externalProject = isExternalProject(project);
        if (configuration == null && !externalProject) {
            LOG.error("[%s] Configuration is null for project=%s", opId, request.projectName()); //$NON-NLS-1$
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                    "Cannot resolve project configuration", false); //$NON-NLS-1$
        }

        String fqn = request.kind().getFqnPrefix() + "." + request.name(); //$NON-NLS-1$
        LOG.debug("[%s] Target FQN: %s", opId, fqn); //$NON-NLS-1$

        Map<String, TypeItem> topLevelPropertyTypes = preResolveTopLevelPropertyTypes(project, request.properties());
        final Map<String, TypeItem> capturedTopLevelPropertyTypes = topLevelPropertyTypes;
        final String platformVersion = resolvePlatformVersionString(project);

        executeWrite(project, transaction -> {
            LOG.debug("[%s] Transaction started for createMetadata", opId); //$NON-NLS-1$
            Configuration txConfiguration = transaction.toTransactionObject(configuration);
            if (txConfiguration == null) {
                LOG.error("[%s] Failed to map configuration into transaction", opId); //$NON-NLS-1$
                throw new MetadataOperationException(
                        MetadataOperationCode.EDT_TRANSACTION_FAILED,
                        "Cannot access configuration in BM transaction", false); //$NON-NLS-1$
            }

            if (existsTopLevel(txConfiguration, request.kind(), request.name())) {
                LOG.warn("[%s] Metadata already exists: %s", opId, fqn); //$NON-NLS-1$
                throw new MetadataOperationException(
                        MetadataOperationCode.METADATA_ALREADY_EXISTS,
                        "Metadata object already exists: " + fqn, false); //$NON-NLS-1$
            }

            MdObject object = createTopLevelObject(request.kind());
            LOG.debug("[%s] Created object instance: %s", opId, object.eClass().getName()); //$NON-NLS-1$
            setCommonProperties(object, request.name(), request.synonym(), request.comment(), txConfiguration);
            // Languages are contained by Configuration, not independent BM top objects.
            MdObject txObject = request.kind() == MetadataKind.LANGUAGE
                    ? object : attachTopLevelObject(transaction, project, object, fqn);
            LOG.debug("[%s] Attached top object by FQN=%s", opId, fqn); //$NON-NLS-1$
            ensureUuidsRecursively(txObject, opId, fqn);
            // Keep eager link for immediate in-memory visibility in EDT UI.
            addTopLevelObject(txConfiguration, request.kind(), txObject);
            nativeCreation.fillReferences(txObject);
            applyTopLevelProperties(
                    txConfiguration,
                    txObject,
                    request.kind(),
                    request.properties(),
                    transaction,
                    capturedTopLevelPropertyTypes,
                    platformVersion,
                    opId,
                    fqn);
            if (request.kind() == MetadataKind.COMMON_FORM) {
                initializeFormIfNeeded(txObject);
                populateFormContent(project, transaction, txConfiguration, txObject, txConfiguration, FormUsage.AUXILIARY, opId);
            }
            LOG.debug("[%s] Eager linked object into Configuration collections", opId); //$NON-NLS-1$
            LOG.debug("[%s] Transaction steps completed for %s", opId, fqn); //$NON-NLS-1$
            return null;
        });
        if (request.kind() != MetadataKind.LANGUAGE) {
            rebindTopLevelIntoConfiguration(project, request.kind(), request.name(), fqn, opId);
        }
        boolean derivedDataReady = forceExportTopLevelObject(project,
                request.kind() == MetadataKind.LANGUAGE ? "Configuration" : fqn, opId);
        if (request.kind() != MetadataKind.LANGUAGE) {
            verifyTopLevelPersisted(project, fqn, opId);
        }
        verifyConfigurationEntryPersisted(project, request.kind(), fqn, opId);
        refreshProjectSafely(project);
        LOG.info("[%s] createMetadata SUCCESS in %s fqn=%s derivedDataReady=%s", opId, // $NON-NLS-1$
                LogSanitizer.formatDuration(System.currentTimeMillis() - startedAt),
                fqn,
                Boolean.valueOf(derivedDataReady));

        String message = derivedDataReady
                ? "Metadata object created successfully" //$NON-NLS-1$
                : "Metadata object created successfully. Derived-data recomputation is still in progress, " //$NON-NLS-1$
                        + "so the project may briefly report PROJECT_NOT_READY; re-run reads " //$NON-NLS-1$
                        + "(scan_metadata_index/get_diagnostics) shortly. Do NOT recreate this object."; //$NON-NLS-1$
        return new MetadataOperationResult(
                true,
                request.projectName(),
                request.kind().name(),
                request.name(),
                fqn,
                message);
    }

    public CreateFormResult createForm(CreateFormRequest request) {
        String opId = LogSanitizer.newId("edt-form"); //$NON-NLS-1$
        long startedAt = System.currentTimeMillis();
        request.validate();
        FormUsage effectiveUsage = resolveEffectiveFormUsage(request.ownerFqn(), request.name(), request.usage());
        String effectiveName = resolveEffectiveFormName(request.ownerFqn(), request.name(), effectiveUsage);
        IProject project = requireProject(request.projectName());
        boolean externalProject = isExternalProject(project);
        boolean bindAsDefault = resolveDefaultBinding(request.setAsDefault(), effectiveUsage, request.ownerFqn(), externalProject);
        LOG.info("[%s] createForm START project=%s owner=%s name=%s usage=%s setAsDefault=%s", // $NON-NLS-1$
                opId,
                request.projectName(),
                request.ownerFqn(),
                effectiveName,
                effectiveUsage,
                bindAsDefault);
        gateway.ensureMutationRuntimeAvailable();
        readinessChecker.ensureReady(project);
        repairConfigurationMissingUuids(project, opId);

        IConfigurationProvider configurationProvider = gateway.getConfigurationProvider();
        Configuration configuration = configurationProvider.getConfiguration(project);
        if (configuration == null && !externalProject) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                    "Cannot resolve project configuration", false); //$NON-NLS-1$
        }

        String formFqn = request.ownerFqn() + ".Form." + effectiveName; //$NON-NLS-1$
        final FormUsage capturedUsage = effectiveUsage;
        final boolean capturedBindAsDefault = bindAsDefault;
        final String capturedName = effectiveName;

        executeWrite(project, transaction -> {
            Configuration txConfiguration = toTransactionConfigurationOrNull(transaction, configuration);
            if (txConfiguration == null && !externalProject) {
                throw new MetadataOperationException(
                        MetadataOperationCode.EDT_TRANSACTION_FAILED,
                        "Cannot access configuration in BM transaction", false); //$NON-NLS-1$
            }

            MdObject owner = resolveOwnerForMutation(project, transaction, txConfiguration, request.ownerFqn());
            if (owner == null) {
                throw new MetadataOperationException(
                        MetadataOperationCode.METADATA_PARENT_NOT_FOUND,
                        "Owner not found: " + request.ownerFqn(), false); //$NON-NLS-1$
            }
            validateReservedChildName(owner, MetadataChildKind.FORM, capturedName);
            MdObject form = createFormByParent(owner);
            setCommonProperties(form, capturedName, request.synonym(), request.comment(), txConfiguration);
            initializeFormForRequest(form, request);
            ensureUuidsRecursively(form, opId, formFqn);
            try {
                addChildToParent(owner, form, MetadataChildKind.FORM);
            } catch (MetadataOperationException e) {
                if (e.getCode() == MetadataOperationCode.METADATA_ALREADY_EXISTS) {
                    throw new MetadataOperationException(
                            MetadataOperationCode.FORM_ALREADY_EXISTS,
                            "Form already exists: " + formFqn, false, e); //$NON-NLS-1$
                }
                throw e;
            }
            nativeCreation.fillReferences(form);
            populateFormContent(project, transaction, owner, form, txConfiguration, capturedUsage, opId);
            ensureUuidsRecursively(form, opId, formFqn);
            if (capturedBindAsDefault) {
                bindDefaultForm(owner, form, capturedUsage, opId);
            }
            ensureUuidsRecursively(owner, opId, request.ownerFqn());
            LOG.debug("[%s] createForm transaction ownerClass=%s formClass=%s usage=%s bindDefault=%s", // $NON-NLS-1$
                    opId,
                    owner.eClass().getName(),
                    form.eClass().getName(),
                    capturedUsage,
                    capturedBindAsDefault);
            return null;
        });

        String topLevelFqn = extractTopLevelFqn(formFqn);
        forceExportTopLevelObject(project, topLevelFqn, opId);
        verifyObjectPersisted(project, formFqn, opId);

        FormArtifactPaths artifacts = waitForFormMaterialization(
                project,
                request.ownerFqn(),
                effectiveName,
                request.effectiveWaitMs(),
                opId);
        refreshProjectSafely(project);
        LOG.info("[%s] createForm SUCCESS in %s form=%s", opId, //$NON-NLS-1$
                LogSanitizer.formatDuration(System.currentTimeMillis() - startedAt),
                formFqn);

        return new CreateFormResult(
                request.ownerFqn(),
                formFqn,
                capturedUsage,
                capturedBindAsDefault,
                true,
                artifacts.formAbsolutePath(),
                artifacts.moduleAbsolutePath(),
                artifacts.diagnostics());
    }

    public Map<String, Object> copyManagedForm(String projectName, String sourceFqn, String targetOwnerFqn,
            String name, String expectedPlan, boolean allowSupportedObjectEdit) {
        String[] sourceParts = sourceFqn.split("\\.", -1);
        String[] targetParts = targetOwnerFqn.split("\\.", -1);
        if (sourceParts.length != 4 || !"Form".equalsIgnoreCase(sourceParts[2]) || targetParts.length != 2
                || !MetadataNameValidator.isValidName(sourceParts[1]) || !MetadataNameValidator.isValidName(sourceParts[3])
                || !MetadataNameValidator.isValidName(targetParts[1]) || !MetadataNameValidator.isValidName(name)) {
            throw new MetadataOperationException(MetadataOperationCode.INVALID_FORM_USAGE,
                    "Use Kind.Owner.Form.Name, Kind.TargetOwner and a valid new form name", false);
        }
        String sourceOwnerFqn = sourceParts[0] + "." + sourceParts[1];
        IProject project = requireProject(projectName);
        readinessChecker.ensureReady(project);
        Configuration configuration = gateway.getConfigurationProvider().getConfiguration(project);
        String sourceMdo = formOwnerMdoPath(project, sourceOwnerFqn);
        String targetMdo = formOwnerMdoPath(project, targetOwnerFqn);
        if (sourceMdo == null || targetMdo == null || configuration == null || project.getLocation() == null) {
            throw new MetadataOperationException(MetadataOperationCode.METADATA_NOT_FOUND,
                    "Both owners must belong to the selected EDT configuration or extension project", false);
        }
        String opId = LogSanitizer.newId("copy-managed-form");
        if (expectedPlan == null) {
            return executeRead(project, tx -> planManagedFormCopy(project,
                    toTransactionConfigurationOrNull(tx, configuration), sourceOwnerFqn,
                    sourceFqn, sourceMdo, targetOwnerFqn, targetMdo, name,
                    allowSupportedObjectEdit).response("preview"));
        }
        gateway.ensureMutationRuntimeAvailable();
        SupportLockGuard.checkWorkspaceFile(project.getFile(targetMdo), allowSupportedObjectEdit,
                "copy_managed_form");
        var committed = executeWrite(project, tx -> {
            var plan = planManagedFormCopy(project, toTransactionConfigurationOrNull(tx, configuration), sourceOwnerFqn, sourceFqn,
                    sourceMdo, targetOwnerFqn, targetMdo, name, allowSupportedObjectEdit);
            if (!expectedPlan.equals(plan.sha256()) || !plan.modelPlan().unresolved().isEmpty()) {
                throw new MetadataOperationException(MetadataOperationCode.INVALID_METADATA_CHANGE,
                        "Form copy preview changed or has unresolved bindings. Inspect the current preview.", true);
            }
            BasicForm target = (BasicForm) createFormByParent(plan.targetOwner());
            target.setName(plan.targetName());
            target.setFormType(FormType.MANAGED);
            target.getSynonym().putAll(plan.source().getMdForm().getSynonym());
            target.getUsePurposes().clear();
            target.getUsePurposes().addAll(plan.source().getMdForm().getUsePurposes());
            initializeFormIfNeeded(target);
            ensureUuidsRecursively(target, opId, plan.targetFqn());
            addChildToParent(plan.targetOwner(), target, MetadataChildKind.FORM);
            nativeCreation.fillReferences(target);
            Form copied = (Form) ManagedFormCopy.copy(plan.source(), plan.modelPlan());
            copied.setMdForm(target);
            try {
                linkGeneratedFormToTransaction(project, tx, target, copied, opId);
            } catch (ReflectiveOperationException failure) {
                throw new MetadataOperationException(MetadataOperationCode.EDT_TRANSACTION_FAILED,
                        "EDT could not attach the copied form", false, failure);
            }
            return new PublishedFormCopy(plan.response("model_committed"), plan.targetFqn(), plan.targetFile(),
                    plan.targetModule(), plan.moduleBytes());
        });
        var out = new LinkedHashMap<>(committed.response());
        try {
            if (!forceExportTopLevelObject(project, targetOwnerFqn, opId)) {
                out.put("status", "export_pending");
                return out;
            }
            verifyObjectPersisted(project, committed.targetFqn(), opId);
            readFormCopyFile(project, committed.targetFile(), true);
            if (committed.moduleBytes() != null) {
                formCopyPath(project, committed.targetModule());
                committed.targetModule().getParent().refreshLocal(IResource.DEPTH_ONE, null);
                try (var source = new ByteArrayInputStream(committed.moduleBytes())) {
                    committed.targetModule().create(source, IResource.NONE, null);
                }
                byte[] observed = readFormCopyFile(project, committed.targetModule(), true);
                if (!java.util.Arrays.equals(committed.moduleBytes(), observed)) {
                    throw new IllegalStateException("The copied module does not match the saved source bytes");
                }
            }
            out.put("status", "copied");
            return out;
        } catch (IOException | CoreException | RuntimeException failure) {
            out.put("status", "model_committed_artifacts_unverified");
            out.put("diagnostic", LogSanitizer.redactSecrets(failure.getMessage()));
            return out;
        }
    }

    private PlannedFormCopy planManagedFormCopy(IProject project,
            Configuration current, String sourceOwnerFqn, String sourceFqn,
            String sourceMdo, String targetOwnerFqn, String targetMdo, String name, boolean allowSupportedObjectEdit) {
        if (current == null) {
            throw new MetadataOperationException(MetadataOperationCode.PROJECT_NOT_READY,
                    "EDT configuration is not available in the current transaction. Check edt_ready and retry the preview.", true);
        }
        MdObject sourceOwner = resolveByFqn(current, sourceOwnerFqn);
        MdObject targetOwner = resolveByFqn(current, targetOwnerFqn);
        MdObject sourceObject = resolveByFqn(current, sourceFqn);
        if (sourceOwner == null || targetOwner == null || !(sourceObject instanceof BasicForm sourceMeta)) {
            throw new MetadataOperationException(MetadataOperationCode.METADATA_NOT_FOUND,
                    "Source form or target owner is missing from this project", false);
        }
        Form source = resolveManagedFormModel(sourceMeta, sourceFqn);
        if (isAdoptedTarget(source)) {
            throw new MetadataOperationException(MetadataOperationCode.UNSUPPORTED_IN_EXTENSION,
                    "The source form is adopted. Select its owning project to copy its managed content.", false);
        }
        String targetName = name;
        String prefix = current.getNamePrefix();
        if (readFeatureValue(targetOwner, "objectBelonging") == ObjectBelonging.ADOPTED
                && prefix != null && !prefix.isBlank() && !name.startsWith(prefix)) {
            targetName = prefix + name;
        }
        validateReservedChildName(targetOwner, MetadataChildKind.FORM, targetName);
        String targetFqn = targetOwnerFqn + ".Form." + targetName;
        IFile targetForm = formCopyFile(project, targetMdo, targetName, "Form.form");
        IFile targetModule = formCopyFile(project, targetMdo, targetName, "Module.bsl");
        if (resolveByFqn(current, targetFqn) != null || formCopyFileExists(project, targetForm)
                || formCopyFileExists(project, targetModule)) {
            throw new MetadataOperationException(MetadataOperationCode.FORM_ALREADY_EXISTS,
                    "A form or module already occupies " + targetFqn, false);
        }
        IFile sourceModule = formCopyFile(project, sourceMdo, sourceMeta.getName(), "Module.bsl");
        byte[] module = readFormCopyFile(project, sourceModule, false);
        var relations = ManagedFormCopy.plan(source, sourceOwner, targetOwner);
        String moduleSha = module == null ? "" : ManagedFormCopy.hash(module);
        String digest = com.codepilot1c.core.edt.infobase.InfobasePaths.hash(new com.google.gson.Gson().toJson(List.of(
                project.getLocationURI().toString(), sourceFqn, targetFqn, ManagedFormCopy.formRevision(source),
                ManagedFormCopy.formRevision(sourceMeta),
                ManagedFormCopy.formRevision(targetOwner), moduleSha, relations.unresolved(), relations.remappedReferences(),
                allowSupportedObjectEdit)));
        return new PlannedFormCopy(source, targetOwner, targetName, targetFqn, targetForm, targetModule,
                relations, module, moduleSha, digest);
    }

    private static IFile formCopyFile(IProject project, String ownerMdo, String name, String file) {
        return project.getFile(org.eclipse.core.runtime.Path.fromPortableString(ownerMdo).removeLastSegments(1)
                .append("Forms").append(name).append(file));
    }

    private String formOwnerMdoPath(IProject project, String ownerFqn) {
        String resource = resolveOwnerMdoWorkspacePath(project, ownerFqn);
        if (resource != null) return resource;
        String folder = tryMapTopFolder(topKindFromFqn(ownerFqn));
        String name = topNameFromFqn(ownerFqn);
        return folder == null || name == null ? null : "src/" + folder + "/" + name + "/" + name + ".mdo";
    }

    private static boolean formCopyFileExists(IProject project, IFile file) {
        return Files.exists(formCopyPath(project, file), java.nio.file.LinkOption.NOFOLLOW_LINKS);
    }

    private static Path formCopyPath(IProject project, IFile file) {
        if (file.getLocation() == null || file.isLinked(IResource.CHECK_ANCESTORS)) {
            throw new MetadataOperationException(MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "Form artifact must be a local file in the selected project: " + file.getProjectRelativePath(), false);
        }
        Path root = project.getLocation().toFile().toPath().toAbsolutePath().normalize();
        Path path = file.getLocation().toFile().toPath().toAbsolutePath().normalize();
        if (!path.startsWith(root)) throw new IllegalArgumentException("Form artifact left the selected project");
        for (Path parent = path; parent != null && !parent.equals(root); parent = parent.getParent()) {
            if (Files.isSymbolicLink(parent)) throw new IllegalArgumentException("Form artifacts cannot be symbolic links");
        }
        return path;
    }

    private static byte[] readFormCopyFile(IProject project, IFile file, boolean required) {
        Path path = formCopyPath(project, file);
        if (!required && Files.notExists(path)) return null;
        try (InputStream stream = Files.newInputStream(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            int limit = 8 * 1024 * 1024;
            byte[] bytes = stream.readNBytes(limit + 1);
            if (bytes.length > limit) throw new IOException("Form artifact exceeds 8 MiB");
            return bytes;
        } catch (IOException failure) {
            throw new MetadataOperationException(MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Cannot verify form artifact " + file.getProjectRelativePath(), true, failure);
        }
    }

    private record PlannedFormCopy(Form source, MdObject targetOwner, String targetName, String targetFqn,
            IFile targetFile, IFile targetModule, ManagedFormCopy.Plan modelPlan, byte[] moduleBytes,
            String moduleSha256, String sha256) {
        Map<String, Object> response(String status) {
            List<ManagedFormCopy.Finding> findings = modelPlan.unresolved();
            return Map.of("status", status, "target_form_fqn", targetFqn, "plan_sha256", sha256,
                    "can_apply", findings.isEmpty(), "remapped_references", modelPlan.remappedReferences(),
                    "unresolved_count", findings.size(), "unresolved_references", findings.stream().limit(32).toList(),
                    "module_present", moduleBytes != null, "module_sha256", moduleSha256);
        }
    }

    private record PublishedFormCopy(Map<String, Object> response, String targetFqn, IFile targetFile,
            IFile targetModule, byte[] moduleBytes) { }

    public UpdateFormModelResult updateFormModel(UpdateFormModelRequest request) {
        String opId = LogSanitizer.newId("edt-form-model"); //$NON-NLS-1$
        long startedAt = System.currentTimeMillis();
        request.validate();
        LOG.info("[%s] updateFormModel START project=%s form=%s operations=%d", //$NON-NLS-1$
                opId,
                request.projectName(),
                request.formFqn(),
                Integer.valueOf(request.operations().size()));
        gateway.ensureMutationRuntimeAvailable();
        IProject project = requireProject(request.projectName());
        boolean externalProject = isExternalProject(project);
        readinessChecker.ensureReady(project);
        checkFormPaletteColorPlatform(project, request.operations());
        repairConfigurationMissingUuids(project, opId);

        IConfigurationProvider configurationProvider = gateway.getConfigurationProvider();
        Configuration configuration = configurationProvider.getConfiguration(project);
        if (configuration == null && !externalProject) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                    "Cannot resolve project configuration", false); //$NON-NLS-1$
        }

        List<PendingStub> pendingStubs = new ArrayList<>();
        FormLayoutChanges layout = executeWrite(project, transaction -> {
            Configuration txConfiguration = toTransactionConfigurationOrNull(transaction, configuration);
            MdObject resolved = resolveObjectForTransaction(project, transaction, txConfiguration, request.formFqn());
            if (!(resolved instanceof BasicForm basicForm)) {
                throw new MetadataOperationException(
                        MetadataOperationCode.METADATA_NOT_FOUND,
                        "Form metadata not found: " + request.formFqn(), false); //$NON-NLS-1$
            }
            Form formModel = resolveManagedFormModel(basicForm, request.formFqn());
            Set<String> appearanceTargets = new LinkedHashSet<>();
            List<String> applied = applyFormModelOperations(
                    formModel, request.operations(), pendingStubs, txConfiguration, project, transaction, appearanceTargets);
            ensureUuidsRecursively(basicForm, opId, request.formFqn());
            return new FormLayoutChanges(applied, formPersistence(formModel, appearanceTargets));
        });

        List<String> operationSummaries = layout.summaries();
        String topLevelFqn = extractTopLevelFqn(request.formFqn());
        boolean persisted = persistFormChanges(project, topLevelFqn, layout.persistence(), opId);
        verifyObjectPersisted(project, request.formFqn(), opId);

        // PHASE C (07-03, STUB-06): BSL handler stub write, strictly AFTER the BM
        // export/verify above — never inside the executeWrite transaction that
        // committed the model slot.
        StubPhaseOutcome stubOutcome = StubPhaseOutcome.empty();
        if (!pendingStubs.isEmpty()) {
            try {
                stubOutcome = writeHandlerStubsDetailed(
                        project, configuration, request.formFqn(), topLevelFqn, pendingStubs, opId);
            } catch (MetadataOperationException e) {
                StubPhaseFailureException failure = e instanceof StubPhaseFailureException stubFailure
                        ? stubFailure
                        : StubPhaseFailureException.unknown(e);
                // mutate_form_model does not create attributes: zeroes are measured facts,
                // not placeholder values.
                throw formRecipePartialFailure(
                        e,
                        request.formFqn(),
                        externalProject,
                        0, 0, 0,
                        operationSummaries.size(),
                        pendingStubs.stream().map(PendingStub::handlerName).toList(),
                        failure.written(),
                        failure.skippedExisting(),
                        failure.phase(),
                        failure.failedHandler(),
                        failure.rollback().status(),
                        failure.rollback().bmState(),
                        failure.rollback().serializedModelState());
            }
        }

        refreshProjectSafely(project);
        LOG.info("[%s] updateFormModel SUCCESS in %s form=%s operations=%d stubsWritten=%d stubsSkipped=%d", //$NON-NLS-1$
                opId,
                LogSanitizer.formatDuration(System.currentTimeMillis() - startedAt),
                request.formFqn(),
                Integer.valueOf(operationSummaries.size()),
                Integer.valueOf(stubOutcome.written().size()),
                Integer.valueOf(stubOutcome.skippedExisting().size()));

        return new UpdateFormModelResult(
                request.projectName(),
                request.formFqn(),
                operationSummaries.size(),
                operationSummaries,
                stubOutcome.toReport(),
                !persisted);
    }

    /**
     * Post-export tail (07-03, STUB-06): for each pending event or command-action stub,
     * ensures {@code Module.bsl}
     * exists (createIfMissing, Pitfall 4), generates + writes the BSL handler stub via
     * {@link BslHandlerStubWriter}, and on {@link StubWriteOutcome#WRITE_FAILURE} attempts
     * compensating {@link #rollbackHandlerSlot} or {@link #rollbackCommandSlot} + re-export.
     * The thrown failure records
     * whether compensation actually removed/exported the slot; it never assumes rollback.
     * {@link StubWriteOutcome#SKIPPED_EXISTING_WARN} appends a warning summary only — the
     * model slot stays wired, NO rollback (Pitfall 3).
     */
    private StubPhaseOutcome writeHandlerStubsDetailed(
            IProject project,
            Configuration configuration,
            String formFqn,
            String topLevelFqn,
            List<PendingStub> pendingStubs,
            String opId) {
        List<String> written = new ArrayList<>();
        List<String> skippedExisting = new ArrayList<>();
        List<PendingStub> awaitingStub = new ArrayList<>(pendingStubs);
        ScriptVariant variant;
        String modulePath;
        try {
            variant = resolveScriptVariant(configuration);
            modulePath = ensureFormModulePath(project, formFqn, opId);
        } catch (RuntimeException e) {
            MetadataOperationException cause = asMetadataOperationException(e, "Cannot prepare form module"); //$NON-NLS-1$
            RollbackAttempt rollback = compensatePendingStubs(
                    project, configuration, formFqn, topLevelFqn, awaitingStub, opId, cause);
            throw stubPhaseFailure(
                    cause, FailurePhase.ENSURE_MODULE, "", written, skippedExisting, rollback); //$NON-NLS-1$
        }
        BslHandlerStubGenerator generator = new BslHandlerStubGenerator();
        BslHandlerStubWriter stubWriter = new BslHandlerStubWriter(moduleFileWriter);
        for (PendingStub pending : pendingStubs) {
            BslHandlerStubGenerator.StubText stub;
            StubWriteOutcome outcome;
            HandlerRegionTarget region;
            if (pending.kind() == HandlerStubKind.COMMAND_ACTION) {
                region = HandlerRegionTarget.of(FormModuleRegion.FORM_COMMAND_EVENT_HANDLERS);
                try {
                    stub = generator.generateCommandAction(pending.handlerName(), variant);
                    outcome = stubWriter.write(modulePath, pending.handlerName(), stub, variant, region);
                } catch (RuntimeException e) {
                    MetadataOperationException cause = asMetadataOperationException(e, "Cannot write command handler stub"); //$NON-NLS-1$
                    RollbackAttempt rollback = compensatePendingStubs(
                            project, configuration, formFqn, topLevelFqn, awaitingStub, opId, cause);
                    throw stubPhaseFailure(
                            cause,
                            FailurePhase.WRITE_STUB,
                            pending.handlerName(),
                            written,
                            skippedExisting,
                            rollback);
                }
            } else {
                FreshEventContext freshEvent;
                try {
                    freshEvent = resolveFreshEventContext(project, configuration, formFqn, pending);
                } catch (RuntimeException e) {
                    MetadataOperationException cause = asMetadataOperationException(e, "Cannot verify event handler binding"); //$NON-NLS-1$
                    RollbackAttempt rollback = compensatePendingStubs(
                            project, configuration, formFqn, topLevelFqn, awaitingStub, opId, cause);
                    throw stubPhaseFailure(
                            cause,
                            FailurePhase.RESOLVE_EVENT,
                            pending.handlerName(),
                            written,
                            skippedExisting,
                            rollback);
                }
                region = freshEvent.region();
                try {
                    stub = generator.generate(
                            freshEvent.event(), pending.handlerName(), variant, pending.targetContext());
                    outcome = stubWriter.write(modulePath, pending.handlerName(), stub, variant, region);
                } catch (RuntimeException e) {
                    MetadataOperationException cause = asMetadataOperationException(e, "Cannot write event handler stub"); //$NON-NLS-1$
                    RollbackAttempt rollback = compensatePendingStubs(
                            project, configuration, formFqn, topLevelFqn, awaitingStub, opId, cause);
                    throw stubPhaseFailure(
                            cause,
                            FailurePhase.WRITE_STUB,
                            pending.handlerName(),
                            written,
                            skippedExisting,
                            rollback);
                }
            }
            switch (outcome) {
                case WRITTEN -> written.add(pending.handlerName());
                case SKIPPED_EXISTING_WARN -> {
                    LOG.warn("[%s] Handler procedure '%s' already exists; leaving untouched", //$NON-NLS-1$
                            opId, pending.handlerName());
                    skippedExisting.add(pending.handlerName());
                }
                case WRITE_FAILURE -> {
                    LOG.error("[%s] Stub write failed for handler '%s'; attempting handler-slot compensation", //$NON-NLS-1$
                            opId, pending.handlerName());
                    MetadataOperationException cause = new MetadataOperationException(
                            MetadataOperationCode.EDT_TRANSACTION_FAILED,
                            "Stub write failed for handler '" + pending.handlerName() + "'", true); //$NON-NLS-1$ //$NON-NLS-2$
                    RollbackAttempt rollback = compensatePendingStubs(
                            project, configuration, formFqn, topLevelFqn, awaitingStub, opId, cause);
                    MetadataOperationException failure = stubWriteFailure(pending.handlerName(), rollback);
                    failure.addSuppressed(cause);
                    throw stubPhaseFailure(
                            failure,
                            FailurePhase.WRITE_STUB,
                            pending.handlerName(),
                            written,
                            skippedExisting,
                            rollback);
                }
                default -> throw new IllegalStateException("Unhandled StubWriteOutcome: " + outcome); //$NON-NLS-1$
            }
            // WRITTEN and SKIPPED are valid paired states and must not be rolled back
            // if processing of a later handler fails.
            awaitingStub.remove(0);
        }
        return new StubPhaseOutcome(written, skippedExisting);
    }

    private MetadataOperationException asMetadataOperationException(RuntimeException failure, String message) {
        if (failure instanceof MetadataOperationException metadataFailure) {
            return metadataFailure;
        }
        return new MetadataOperationException(
                MetadataOperationCode.EDT_TRANSACTION_FAILED,
                message + ": " + failure.getMessage(), true, failure); //$NON-NLS-1$
    }

    private RollbackAttempt compensatePendingStubs(
            IProject project,
            Configuration configuration,
            String formFqn,
            String topLevelFqn,
            List<PendingStub> pendingStubs,
            String opId,
            RuntimeException originalFailure) {
        RollbackAttempt last = RollbackAttempt.notAttempted();
        for (int index = pendingStubs.size() - 1; index >= 0; index--) {
            PendingStub pending = pendingStubs.get(index);
            try {
                last = compensateHandlerSlot(
                        project, configuration, formFqn, topLevelFqn, pending, opId);
                if (last.failure() != null) {
                    originalFailure.addSuppressed(last.failure());
                }
            } catch (RuntimeException rollbackFailure) {
                originalFailure.addSuppressed(rollbackFailure);
                MetadataOperationException rollbackError = asMetadataOperationException(
                        rollbackFailure, "Handler compensation failed"); //$NON-NLS-1$
                last = new RollbackAttempt(
                        RollbackStatus.FAILED,
                        BmState.UNKNOWN,
                        SerializedModelState.INITIAL_EXPORT_VERIFIED,
                        rollbackError);
            }
        }
        return last;
    }

    private StubPhaseFailureException stubPhaseFailure(
            MetadataOperationException cause,
            FailurePhase phase,
            String failedHandler,
            List<String> written,
            List<String> skippedExisting,
            RollbackAttempt rollback
    ) {
        return new StubPhaseFailureException(
                cause,
                phase,
                failedHandler,
                written,
                skippedExisting,
                rollback != null ? rollback : RollbackAttempt.notAttempted());
    }

    private RollbackAttempt compensateHandlerSlot(
            IProject project,
            Configuration configuration,
            String formFqn,
            String topLevelFqn,
            PendingStub pending,
            String opId
    ) {
        // Event upserts carry a pre-mutation snapshot and are always safe to undo:
        // a new tuple is removed, an existing tuple is restored in place.
        if (pending.kind() == HandlerStubKind.COMMAND_ACTION) {
            return compensateHandlerSlot(
                    pending.createdHandlerSlot(),
                    pending.handlerName(),
                    opId,
                    () -> compensateCreatedCommandSlot(
                            project, configuration, formFqn, topLevelFqn, pending, opId));
        }
        return compensateHandlerSlot(
                true,
                pending.handlerName(),
                opId,
                () -> compensateCreatedHandlerSlot(
                        project, configuration, formFqn, topLevelFqn, pending, opId));
    }

    RollbackAttempt compensateHandlerSlot(
            boolean createdHandlerSlot,
            String handlerName,
            String opId,
            Supplier<RollbackAttempt> safeCompensation
    ) {
        if (!createdHandlerSlot) {
            LOG.warn("[%s] Handler-slot compensation not attempted for '%s': " //$NON-NLS-1$
                    + "the operation updated an existing handler slot", opId, handlerName); //$NON-NLS-1$
            return new RollbackAttempt(
                    RollbackStatus.NOT_ATTEMPTED_UNSAFE,
                    BmState.INITIAL_COMMIT_REMAINS,
                    SerializedModelState.INITIAL_EXPORT_VERIFIED,
                    null);
        }
        return safeCompensation.get();
    }

    private RollbackAttempt compensateCreatedHandlerSlot(
            IProject project,
            Configuration configuration,
            String formFqn,
            String topLevelFqn,
            PendingStub pending,
            String opId
    ) {
        RollbackMutationResult mutationResult;
        try {
            mutationResult = rollbackHandlerSlot(project, configuration, formFqn, pending, opId);
        } catch (MetadataOperationException e) {
            LOG.error("[%s] Handler-slot compensation failed for '%s': %s", //$NON-NLS-1$
                    opId, pending.handlerName(), e.getMessage());
            return new RollbackAttempt(
                    RollbackStatus.FAILED,
                    BmState.UNKNOWN,
                    SerializedModelState.INITIAL_EXPORT_VERIFIED,
                    e);
        }
        if (mutationResult == RollbackMutationResult.FORM_NOT_FOUND) {
            return new RollbackAttempt(
                    RollbackStatus.FORM_NOT_FOUND,
                    BmState.UNKNOWN,
                    SerializedModelState.INITIAL_EXPORT_VERIFIED,
                    null);
        }
        if (mutationResult == RollbackMutationResult.SLOT_NOT_FOUND) {
            return new RollbackAttempt(
                    RollbackStatus.SLOT_NOT_FOUND,
                    BmState.HANDLER_ABSENCE_CONFIRMED,
                    SerializedModelState.INITIAL_EXPORT_VERIFIED,
                    null);
        }
        try {
            forceExportTopLevelObject(project, topLevelFqn, opId);
            verifyObjectPersisted(project, formFqn, opId);
            return new RollbackAttempt(
                    RollbackStatus.REMOVED_AND_EXPORTED,
                    BmState.HANDLER_REMOVED,
                    SerializedModelState.ROLLBACK_EXPORT_VERIFIED,
                    null);
        } catch (MetadataOperationException e) {
            LOG.error("[%s] Handler slot removed for '%s', but rollback export failed: %s", //$NON-NLS-1$
                    opId, pending.handlerName(), e.getMessage());
            return new RollbackAttempt(
                    RollbackStatus.REMOVED_EXPORT_FAILED,
                    BmState.HANDLER_REMOVED,
                    SerializedModelState.ROLLBACK_EXPORT_FAILED,
                    e);
        }
    }

    private RollbackAttempt compensateCreatedCommandSlot(
            IProject project,
            Configuration configuration,
            String formFqn,
            String topLevelFqn,
            PendingStub pending,
            String opId
    ) {
        RollbackMutationResult mutationResult;
        try {
            mutationResult = rollbackCommandSlot(project, configuration, formFqn, pending, opId);
        } catch (MetadataOperationException e) {
            LOG.error("[%s] Command-slot compensation failed for '%s': %s", //$NON-NLS-1$
                    opId, pending.commandName(), e.getMessage());
            return new RollbackAttempt(
                    RollbackStatus.FAILED,
                    BmState.UNKNOWN,
                    SerializedModelState.INITIAL_EXPORT_VERIFIED,
                    e);
        }
        if (mutationResult != RollbackMutationResult.REMOVED) {
            return mapCommandRollbackMutation(mutationResult, pending.commandName(), opId);
        }
        try {
            forceExportTopLevelObject(project, topLevelFqn, opId);
            verifyObjectPersisted(project, formFqn, opId);
            return new RollbackAttempt(
                    RollbackStatus.REMOVED_AND_EXPORTED,
                    BmState.HANDLER_REMOVED,
                    SerializedModelState.ROLLBACK_EXPORT_VERIFIED,
                    null);
        } catch (MetadataOperationException e) {
            LOG.error("[%s] Command slot removed for '%s', but rollback export failed: %s", //$NON-NLS-1$
                    opId, pending.commandName(), e.getMessage());
            return new RollbackAttempt(
                    RollbackStatus.REMOVED_EXPORT_FAILED,
                    BmState.HANDLER_REMOVED,
                    SerializedModelState.ROLLBACK_EXPORT_FAILED,
                    e);
        }
    }

    RollbackAttempt mapCommandRollbackMutation(
            RollbackMutationResult mutationResult, String commandName, String opId) {
        return switch (mutationResult) {
            case SLOT_NOT_FOUND -> new RollbackAttempt(
                    RollbackStatus.SLOT_NOT_FOUND,
                    BmState.HANDLER_ABSENCE_CONFIRMED,
                    SerializedModelState.INITIAL_EXPORT_VERIFIED,
                    null);
            case FORM_NOT_FOUND -> new RollbackAttempt(
                    RollbackStatus.FORM_NOT_FOUND,
                    BmState.UNKNOWN,
                    SerializedModelState.INITIAL_EXPORT_VERIFIED,
                    null);
            case SLOT_REFERENCED -> {
                LOG.warn("[%s] Command-slot compensation not attempted for '%s': command is referenced by a button", //$NON-NLS-1$
                        opId, commandName);
                yield new RollbackAttempt(
                        RollbackStatus.NOT_ATTEMPTED_UNSAFE,
                        BmState.INITIAL_COMMIT_REMAINS,
                        SerializedModelState.INITIAL_EXPORT_VERIFIED,
                        null);
            }
            case REMOVED -> throw new IllegalArgumentException(
                    "REMOVED command rollback requires export verification"); //$NON-NLS-1$
        };
    }

    MetadataOperationException stubWriteFailure(String handlerName, RollbackAttempt rollback) {
        return new MetadataOperationException(
                MetadataOperationCode.EDT_TRANSACTION_FAILED,
                "Stub write failed for handler '" + handlerName + "'" //$NON-NLS-1$ //$NON-NLS-2$
                        + "; rollback_status=" + rollback.status().name(), //$NON-NLS-1$
                true,
                rollback.failure());
    }

    /**
     * Ensures the form's {@code Module.bsl} exists (Pitfall 4: the very-first mutation on a
     * fresh form must not fail with file-not-found) and returns its workspace-relative path.
     */
    private String ensureFormModulePath(IProject project, String formFqn, String opId) {
        ModuleArtifactResult result = ensureModuleArtifact(new EnsureModuleArtifactRequest(
                project.getName(), formFqn, ModuleArtifactKind.MODULE, true, "")); //$NON-NLS-1$
        LOG.debug("[%s] ensureFormModulePath resolved path=%s (created=%s)", //$NON-NLS-1$
                opId, result.modulePath(), Boolean.valueOf(result.created()));
        return result.modulePath();
    }

    /**
     * Re-resolves a FRESH {@code Event} for stub generation (directive/signature source),
     * completely independent of the original (by-now-committed) transaction's object graph
     * (Pitfall 2) — re-runs the exact same target/container/event resolution
     * {@link #wireEventHandler} used, via a fresh read-only {@code executeRead}.
     */
    private FreshEventContext resolveFreshEventContext(
            IProject project, Configuration configuration, String formFqn, PendingStub pending) {
        return executeRead(project, tx -> {
            Configuration txConfiguration = toTransactionConfigurationOrNull(tx, configuration);
            MdObject resolved = resolveObjectForTransaction(
                    project, asPlatformTransaction(tx), txConfiguration, formFqn);
            if (!(resolved instanceof BasicForm basicForm)) {
                throw new MetadataOperationException(
                        MetadataOperationCode.METADATA_NOT_FOUND,
                        "Form metadata not found: " + formFqn, false); //$NON-NLS-1$
            }
            Form formModel = resolveManagedFormModel(basicForm, formFqn);
            FormVisualEntity target = resolveEventHandlerFormItem(formModel, pending.operation());
            ResolvedEvent resolvedEvent = eventHandlerTargetResolver.resolveEvent(target, pending.eventName());
            EventHandler persistedHandler = findExistingHandler(
                    resolvedEvent.owner(), resolvedEvent.event(), pending.adopted(), pending.callType());
            if (persistedHandler == null || !pending.handlerName().equals(persistedHandler.getName())) {
                throw new MetadataOperationException(
                        MetadataOperationCode.EDT_TRANSACTION_FAILED,
                        "Event handler binding is not visible after commit: event=" + pending.eventName() //$NON-NLS-1$
                                + ", handler=" + pending.handlerName(), //$NON-NLS-1$
                        true);
            }
            HandlerRegionTarget region = new FormHandlerRegionResolver().resolve(resolvedEvent.owner());
            return new FreshEventContext(resolvedEvent.event(), region);
        });
    }

    /**
     * Compensating transaction (STUB-01 "both or neither"): re-resolves the Form/container/
     * handler completely FRESH inside a NEW {@code executeWrite} — never closing over the
     * original transaction's (now-stale) object references (Pitfall 2) — and removes the
     * just-created handler slot. Callers must not invoke this for an upsert that changed an
     * existing slot because removing it would not restore the pre-recipe state.
     */
    private RollbackMutationResult rollbackHandlerSlot(
            IProject project, Configuration configuration, String formFqn, PendingStub pending, String opId) {
        return executeWrite(project, transaction -> {
            Configuration txConfiguration = toTransactionConfigurationOrNull(transaction, configuration);
            MdObject resolved = resolveObjectForTransaction(project, transaction, txConfiguration, formFqn);
            if (!(resolved instanceof BasicForm basicForm)) {
                LOG.warn("[%s] rollbackHandlerSlot: form metadata not found: %s", opId, formFqn); //$NON-NLS-1$
                return RollbackMutationResult.FORM_NOT_FOUND;
            }
            Form formModel = resolveManagedFormModel(basicForm, formFqn);
            FormVisualEntity target = resolveEventHandlerFormItem(formModel, pending.operation());
            ResolvedEvent resolvedEvent = eventHandlerTargetResolver.resolveEvent(target, pending.eventName());
            EventHandler existing = findExistingHandler(
                    resolvedEvent.owner(), resolvedEvent.event(), pending.adopted(), pending.callType());
            if (existing == null && !pending.previousState().existed()) {
                LOG.warn("[%s] rollbackHandlerSlot: handler slot not found form=%s event=%s", //$NON-NLS-1$
                        opId, formFqn, pending.eventName());
                return RollbackMutationResult.SLOT_NOT_FOUND;
            }
            restoreHandlerSnapshot(
                    resolvedEvent.owner(), resolvedEvent.event(),
                    pending.adopted(), pending.callType(), pending.previousState());
            return RollbackMutationResult.REMOVED;
        });
    }

    /** Restores one handler mutation from its pre-commit snapshot. Package-visible for tests. */
    void restoreHandlerSnapshot(
            EventHandlerContainer owner,
            Event event,
            boolean adopted,
            ExtendedMethodCallType callType,
            HandlerMutationSnapshot previousState) {
        EventHandler current = findExistingHandler(owner, event, adopted, callType);
        if (!previousState.existed()) {
            if (current != null) {
                owner.getHandlers().remove(current);
            }
            return;
        }

        boolean currentIsExtension = current instanceof EventHandlerExtension;
        if (current == null || currentIsExtension != previousState.extensionHandler()) {
            if (current != null) {
                owner.getHandlers().remove(current);
            }
            current = previousState.extensionHandler()
                    ? FormFactory.eINSTANCE.createEventHandlerExtension()
                    : FormFactory.eINSTANCE.createEventHandler();
            current.setEvent(event);
            owner.getHandlers().add(current);
        }
        current.setName(previousState.handlerName());
        if (current instanceof EventHandlerExtension extensionHandler) {
            extensionHandler.setCallType(previousState.callType());
        }
    }

    /**
     * Removes a just-created command only when no button references it. Both the form and
     * command are resolved afresh inside this compensating write transaction; no EMF
     * reference from the committed mutation transaction is reused.
     */
    private RollbackMutationResult rollbackCommandSlot(
            IProject project, Configuration configuration, String formFqn, PendingStub pending, String opId) {
        return executeWrite(project, transaction -> {
            Configuration txConfiguration = toTransactionConfigurationOrNull(transaction, configuration);
            MdObject resolved = resolveObjectForTransaction(project, transaction, txConfiguration, formFqn);
            if (!(resolved instanceof BasicForm basicForm)) {
                LOG.warn("[%s] rollbackCommandSlot: form metadata not found: %s", opId, formFqn); //$NON-NLS-1$
                return RollbackMutationResult.FORM_NOT_FOUND;
            }
            Form formModel = resolveManagedFormModel(basicForm, formFqn);
            FormCommand target = findFormCommandByName(formModel, pending.commandName());
            if (target == null) {
                LOG.warn("[%s] rollbackCommandSlot: command slot not found form=%s command=%s", //$NON-NLS-1$
                        opId, formFqn, pending.commandName());
                return RollbackMutationResult.SLOT_NOT_FOUND;
            }
            if (isCommandReferenced(formModel, target)) {
                LOG.warn("[%s] rollbackCommandSlot: command is referenced form=%s command=%s", //$NON-NLS-1$
                        opId, formFqn, pending.commandName());
                return RollbackMutationResult.SLOT_REFERENCED;
            }
            formModel.getFormCommands().remove(target);
            return RollbackMutationResult.REMOVED;
        });
    }

    boolean isCommandReferenced(Form formModel, FormCommand target) {
        if (formModel == null || target == null) {
            return false;
        }
        TreeIterator<EObject> iterator = formModel.eAllContents();
        while (iterator.hasNext()) {
            EObject object = iterator.next();
            if (!(object instanceof Button button)) {
                continue;
            }
            Command referenced = button.getCommandName();
            if (referenced == target) {
                return true;
            }
            if (referenced instanceof FormCommand referencedCommand
                    && target.getName() != null
                    && referencedCommand.getName() != null
                    && target.getName().equalsIgnoreCase(referencedCommand.getName())) {
                return true;
            }
        }
        return false;
    }

    public FormRecipeResult applyFormRecipe(FormRecipeRequest request) {
        String opId = LogSanitizer.newId("edt-form-recipe"); //$NON-NLS-1$
        long startedAt = System.currentTimeMillis();
        request.validate();
        FormRecipeMode mode = FormRecipeMode.fromOptionalString(request.mode());
        String ownerFqn = asString(request.ownerFqn());
        String requestedFormFqn = asString(request.formFqn());
        FormUsage usage = FormUsage.fromOptionalString(request.usage());
        String requestedName = asString(request.name());

        if ((ownerFqn == null || ownerFqn.isBlank()) && requestedFormFqn != null && !requestedFormFqn.isBlank()) {
            ownerFqn = extractTopLevelFqn(requestedFormFqn);
        }
        if ((requestedName == null || requestedName.isBlank()) && requestedFormFqn != null && !requestedFormFqn.isBlank()) {
            requestedName = formNameFromFqn(requestedFormFqn);
        }

        gateway.ensureMutationRuntimeAvailable();
        IProject project = requireProject(request.projectName());
        readinessChecker.ensureReady(project);
        checkFormPaletteColorPlatform(project, request.layoutOperations());
        repairConfigurationMissingUuids(project, opId);

        IConfigurationProvider configurationProvider = gateway.getConfigurationProvider();
        Configuration configuration = configurationProvider.getConfiguration(project);
        final boolean externalProject = isExternalProject(project);
        if (configuration == null && !externalProject) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                    "Cannot resolve project configuration", false); //$NON-NLS-1$
        }
        if (configuration == null) {
            LOG.warn("[%s] applyFormRecipe uses external-object resolution project=%s form=%s", //$NON-NLS-1$
                    opId, request.projectName(), requestedFormFqn);
        }

        String formFqn = requestedFormFqn;
        FormUsage effectiveUsage = fitUsageToOwner(topKindFromFqn(ownerFqn), usage, true);
        String effectiveName = requestedName;
        if (formFqn == null || formFqn.isBlank()) {
            effectiveUsage = resolveEffectiveFormUsage(ownerFqn, requestedName, usage);
            effectiveName = resolveEffectiveFormName(ownerFqn, requestedName, effectiveUsage);
            formFqn = ownerFqn + ".Form." + effectiveName; //$NON-NLS-1$
        }
        FormUsage usageForDefault = effectiveUsage != null
                ? effectiveUsage
                : resolveEffectiveFormUsage(ownerFqn, effectiveName, usage);

        LOG.info("[%s] applyFormRecipe START project=%s form=%s mode=%s attributes=%d layoutOps=%d", //$NON-NLS-1$
                opId,
                request.projectName(),
                formFqn,
                mode.name(),
                Integer.valueOf(request.attributes() == null ? 0 : request.attributes().size()),
                Integer.valueOf(request.layoutOperations() == null ? 0 : request.layoutOperations().size()));

        final String lookupFormFqn = formFqn;
        boolean formExists = executeRead(project, tx -> {
            IBmPlatformTransaction platformTx = asPlatformTransaction(tx);
            Configuration txConfiguration = toTransactionConfigurationOrNull(tx, configuration);
            MdObject resolved = resolveObjectForTransaction(project, platformTx, txConfiguration, lookupFormFqn);
            return Boolean.valueOf(resolved instanceof BasicForm);
        }).booleanValue();

        if (!formExists) {
            if (mode == FormRecipeMode.UPDATE) {
                throw new MetadataOperationException(
                        MetadataOperationCode.METADATA_NOT_FOUND,
                        "Form metadata not found: " + formFqn, false); //$NON-NLS-1$
            }
            if (ownerFqn == null || ownerFqn.isBlank()) {
                throw new MetadataOperationException(
                        MetadataOperationCode.METADATA_PARENT_NOT_FOUND,
                        "owner_fqn is required to create form", false); //$NON-NLS-1$
            }
            CreateFormRequest createRequest = new CreateFormRequest(
                    request.projectName(),
                    ownerFqn,
                    effectiveName,
                    effectiveUsage,
                    request.managed(),
                    request.setAsDefault(),
                    request.synonym(),
                    request.comment(),
                    request.waitMs());
            CreateFormResult created = createForm(createRequest);
            formFqn = created.formFqn();
        } else if (mode == FormRecipeMode.CREATE) {
            throw new MetadataOperationException(
                    MetadataOperationCode.FORM_ALREADY_EXISTS,
                    "Form already exists: " + formFqn, false); //$NON-NLS-1$
        }

        boolean hasAttributes = request.attributes() != null && !request.attributes().isEmpty();
        boolean hasLayoutOps = request.layoutOperations() != null && !request.layoutOperations().isEmpty();
        if (!hasAttributes && !hasLayoutOps) {
            return new FormRecipeResult(
                    request.projectName(),
                    formFqn,
                    0,
                    0,
                    0,
                    0,
                    List.of(),
                    HandlerStubReport.empty());
        }

        Map<String, TypeItem> preResolvedTypes = preResolveTypeStrings(
                project, collectFormAttributeTypeStrings(request.attributes()));

        final String applyFormFqn = formFqn;
        final String applyOwnerFqn = ownerFqn;
        final List<PendingStub> pendingStubs = new ArrayList<>();
        FormRecipeApplyResult applyResult = executeWrite(project, transaction -> {
            Configuration txConfiguration = toTransactionConfigurationOrNull(transaction, configuration);
            MdObject resolved = resolveObjectForTransaction(project, transaction, txConfiguration, applyFormFqn);
            if (!(resolved instanceof BasicForm basicForm)) {
                throw new MetadataOperationException(
                        MetadataOperationCode.METADATA_NOT_FOUND,
                        "Form metadata not found: " + applyFormFqn, false); //$NON-NLS-1$
            }
            Form formModel = resolveManagedFormModel(basicForm, applyFormFqn);
            applyFormRootPropertiesIfNeeded(basicForm, request);
            try (FormRecipeDataSourceCache cache = FormRecipeDataSourceCache.open(formModel, hasAttributes)) {
                FormAttributeRecipeStats stats = hasAttributes
                        ? applyFormAttributeRecipe(formModel, request.attributes(), mode, transaction, preResolvedTypes, txConfiguration)
                        : new FormAttributeRecipeStats();
                cache.refresh();
                Set<String> appearanceTargets = new LinkedHashSet<>();
                List<String> summaries = hasLayoutOps
                        ? applyFormModelOperations(
                                formModel, request.layoutOperations(), pendingStubs, txConfiguration, project,
                                transaction, appearanceTargets)
                        : List.of();
                if (Boolean.TRUE.equals(request.setAsDefault())) {
                    boolean bindDefault = resolveDefaultBinding(Boolean.TRUE, usageForDefault, applyOwnerFqn, externalProject);
                    if (bindDefault) {
                        MdObject owner = resolveOwnerForMutation(project, transaction, txConfiguration, applyOwnerFqn);
                        if (owner == null) {
                            throw new MetadataOperationException(
                                    MetadataOperationCode.METADATA_PARENT_NOT_FOUND,
                                    "Owner not found for default form binding: " + applyOwnerFqn, false); //$NON-NLS-1$
                        }
                        bindDefaultForm(owner, basicForm, usageForDefault, opId);
                        ensureUuidsRecursively(owner, opId, applyOwnerFqn);
                    }
                }
                ensureUuidsRecursively(basicForm, opId, applyFormFqn);
                return new FormRecipeApplyResult(stats, summaries, formPersistence(formModel, appearanceTargets));
            }
        });

        String topLevelFqn = extractTopLevelFqn(formFqn);
        boolean persisted = persistFormChanges(project, topLevelFqn, applyResult.persistence(), opId);
        verifyObjectPersisted(project, formFqn, opId);

        // PHASE C (07-03, STUB-06): write BSL handler stubs strictly after the
        // model transaction has committed and its export has been verified.
        StubPhaseOutcome stubOutcome = StubPhaseOutcome.empty();
        if (!pendingStubs.isEmpty()) {
            try {
                stubOutcome = writeHandlerStubsDetailed(
                        project, configuration, formFqn, topLevelFqn, pendingStubs, opId);
            } catch (MetadataOperationException e) {
                StubPhaseFailureException failure = e instanceof StubPhaseFailureException stubFailure
                        ? stubFailure
                        : StubPhaseFailureException.unknown(e);
                throw formRecipePartialFailure(
                        e,
                        formFqn,
                        externalProject,
                        applyResult.stats().created(),
                        applyResult.stats().updated(),
                        applyResult.stats().removed(),
                        applyResult.layoutSummaries().size(),
                        pendingStubs.stream().map(PendingStub::handlerName).toList(),
                        failure.written(),
                        failure.skippedExisting(),
                        failure.phase(),
                        failure.failedHandler(),
                        failure.rollback().status(),
                        failure.rollback().bmState(),
                        failure.rollback().serializedModelState());
            }
        }
        refreshProjectSafely(project);
        LOG.info("[%s] applyFormRecipe SUCCESS in %s form=%s stubsWritten=%d stubsSkipped=%d", opId, //$NON-NLS-1$
                LogSanitizer.formatDuration(System.currentTimeMillis() - startedAt),
                formFqn,
                Integer.valueOf(stubOutcome.written().size()),
                Integer.valueOf(stubOutcome.skippedExisting().size()));

        return new FormRecipeResult(
                request.projectName(),
                formFqn,
                applyResult.stats().created(),
                applyResult.stats().updated(),
                applyResult.stats().removed(),
                applyResult.layoutSummaries().size(),
                applyResult.layoutSummaries(),
                stubOutcome.toReport(),
                !persisted);
    }

    /**
     * Builds the shared partial stub-tail contract for both form mutation tools.
     * For {@code mutate_form_model}, the three attribute counters are measured zeroes.
     */
    static FormRecipePartialFailureException formRecipePartialFailure(
            MetadataOperationException cause,
            String formFqn,
            boolean externalProject,
            int attributesCreated,
            int attributesUpdated,
            int attributesRemoved,
            int layoutOperationsInitiallyCommitted,
            List<String> handlerSlotsInitiallyCommitted,
            List<String> handlerStubsWritten,
            List<String> handlerStubsSkippedExisting,
            FailurePhase failurePhase,
            String failedHandler,
            RollbackStatus rollbackStatus,
            BmState bmState,
            SerializedModelState serializedModelState
    ) {
        return new FormRecipePartialFailureException(
                cause.getCode(),
                cause.getMessage(),
                cause.isRecoverable(),
                formFqn,
                externalProject,
                attributesCreated,
                attributesUpdated,
                attributesRemoved,
                layoutOperationsInitiallyCommitted,
                handlerSlotsInitiallyCommitted,
                handlerStubsWritten,
                handlerStubsSkippedExisting,
                failurePhase,
                failedHandler,
                rollbackStatus,
                bmState,
                serializedModelState,
                cause);
    }

    private void applyFormRootPropertiesIfNeeded(BasicForm form, FormRecipeRequest request) {
        if (form == null || request == null) {
            return;
        }
        String synonym = asString(request.synonym());
        String comment = asString(request.comment());
        if ((synonym == null || synonym.isBlank()) && (comment == null || comment.isBlank())) {
            return;
        }
        setCommonProperties(form, form.getName(), synonym, comment);
    }

    /** Supplies the same resolved form as layout inspection, in a native rollback-only transaction. */
    public <T> T withFormPreview(String projectName, String formFqn, java.util.function.Function<FormPreviewContext, T> render) {
        IProject project = requireProject(projectName);
        readinessChecker.ensureReady(project);
        var manager = gateway.getBmModelManager();
        var model = manager.getModel(project);
        if (model == null) {
            throw new MetadataOperationException(MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                    "No EDT model for project " + projectName, false);
        }
        Configuration configuration = gateway.getConfigurationProvider().getConfiguration(project);
        var version = gateway.resolvePlatformVersion(project);
        return model.executeAndRollback(new com._1c.g5.v8.bm.integration.AbstractBmTask<T>("Offscreen form preview") {
            @Override
            public T execute(IBmTransaction tx, org.eclipse.core.runtime.IProgressMonitor monitor) {
                var txConfiguration = toTransactionConfigurationOrNull(tx, configuration);
                var object = resolveObjectForTransaction(project, asPlatformTransaction(tx), txConfiguration, formFqn);
                if (!(object instanceof BasicForm basicForm)) {
                    throw new MetadataOperationException(MetadataOperationCode.METADATA_NOT_FOUND,
                            "Form metadata not found: " + formFqn, false);
                }
                var compatibility = txConfiguration == null ? null : txConfiguration.getCompatibilityMode();
                return render.apply(new FormPreviewContext(tx, resolveManagedFormModel(basicForm, formFqn),
                        model, manager, version, compatibility));
            }
        });
    }

    public record FormPreviewContext(IBmTransaction transaction, Form form,
            com._1c.g5.v8.bm.integration.IBmModel model, IBmModelManager manager,
            com._1c.g5.v8.dt.platform.version.Version version,
            com._1c.g5.v8.dt.metadata.mdclass.CompatibilityMode compatibility) { }

    /** Checks saved appearance properties of borrowed forms before loading an extension. */
    public String findAdoptedFormAppearanceMismatch(IProject project) {
        readinessChecker.ensureReady(project);
        Configuration configuration = gateway.getConfigurationProvider().getConfiguration(project);
        if (configuration == null) {
            throw new MetadataOperationException(MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                    "Cannot resolve extension configuration for form verification", true); //$NON-NLS-1$
        }
        return executeRead(project, tx -> {
            Configuration current = tx.toTransactionObject(configuration);
            Set<MdObject> owners = new LinkedHashSet<>(current.getContent());
            for (MetadataKind kind : MetadataKind.values()) {
                owners.addAll(MetadataConfigurationCollections.topLevelForKind(current, kind));
            }
            for (MdObject owner : owners) {
                if (owner instanceof BasicForm form) {
                    String mismatch = findAdoptedFormAppearanceMismatch(project, form);
                    if (mismatch != null) {
                        return mismatch;
                    }
                } else {
                    var forms = owner.eClass().getEStructuralFeature("forms"); //$NON-NLS-1$
                    if (forms == null || !(owner.eGet(forms) instanceof List<?> children)) {
                        continue;
                    }
                    for (Object child : children) {
                        if (!(child instanceof BasicForm form)) {
                            continue;
                        }
                        String mismatch = findAdoptedFormAppearanceMismatch(project, form);
                        if (mismatch != null) {
                            return mismatch;
                        }
                    }
                }
            }
            return null;
        });
    }

    private String findAdoptedFormAppearanceMismatch(IProject project, BasicForm metadata) {
        return metadata.getObjectBelonging() == ObjectBelonging.ADOPTED && metadata.getForm() instanceof Form form
                ? AdoptedFormAppearanceVerification.findMismatch(project, form) : null;
    }

    public InspectFormLayoutResult inspectFormLayout(InspectFormLayoutRequest request) {
        String opId = LogSanitizer.newId("edt-form-inspect"); //$NON-NLS-1$
        long startedAt = System.currentTimeMillis();
        request.validate();
        LOG.info("[%s] inspectFormLayout START project=%s form=%s", //$NON-NLS-1$
                opId,
                request.projectName(),
                request.formFqn());
        IProject project = requireProject(request.projectName());
        readinessChecker.ensureReady(project);

        IConfigurationProvider configurationProvider = gateway.getConfigurationProvider();
        Configuration configuration = configurationProvider.getConfiguration(project);
        if (configuration == null && tryResolveExternalProject(project) == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                    "Cannot resolve project configuration", false); //$NON-NLS-1$
        }

        InspectFormLayoutResult result = executeRead(project, tx -> {
            IBmPlatformTransaction platformTx = asPlatformTransaction(tx);
            Configuration txConfiguration = toTransactionConfigurationOrNull(tx, configuration);
            MdObject resolved = resolveObjectForTransaction(project, platformTx, txConfiguration, request.formFqn());
            if (!(resolved instanceof BasicForm basicForm)) {
                throw new MetadataOperationException(
                        MetadataOperationCode.METADATA_NOT_FOUND,
                        "Form metadata not found: " + request.formFqn(), false); //$NON-NLS-1$
            }
            Form formModel = resolveManagedFormModel(basicForm, request.formFqn());
            if (request.propertyQuery() != null) {
                return inspectFormPropertyReference(request, basicForm, formModel);
            }
            Map<String, Object> formProperties = collectFormRootProperties(
                    formModel,
                    request.includeProperties(),
                    request.includeTitles());
            if (request.includeConditionalAppearance()) {
                formProperties.put("conditionalAppearance", formConditionalAppearance.inspect(formModel, project));
            }
            if (request.checkBindings()) {
                var paths = formDataSourceService();
                var bindings = FormBindingDiagnostics.inspect(project, formModel, path -> {
                    var property = paths.findPropertyInfo(formModel, toDataPath(path, "form binding"));
                    return property == null ? null : dataPathToString(
                            property.getDataPath(com._1c.g5.v8.dt.metadata.mdclass.ScriptVariant.ENGLISH));
                });
                formProperties.put("bindingDiagnostics", bindings);
            }
            FormInspectState state = new FormInspectState(request.effectiveMaxItems());
            List<InspectFormLayoutResult.FormItemNode> nodes = collectFormItemNodes(
                    formModel,
                    null,
                    "/" + safeForPath(basicForm.getName()), //$NON-NLS-1$
                    0,
                    request,
                    state);
            String mutationHint = buildFormMutationHint(request.formFqn());
            List<InspectFormLayoutResult.FormCommandNode> commandNodes = collectFormCommandNodes(formModel);
            return new InspectFormLayoutResult(
                    request.projectName(),
                    request.formFqn(),
                    basicForm.getName(),
                    formProperties,
                    state.visited(),
                    state.truncated(),
                    mutationHint,
                    nodes,
                    commandNodes);
        });

        LOG.info("[%s] inspectFormLayout SUCCESS in %s form=%s items=%d truncated=%s", //$NON-NLS-1$
                opId,
                LogSanitizer.formatDuration(System.currentTimeMillis() - startedAt),
                request.formFqn(),
                Integer.valueOf(result.totalItems()),
                Boolean.valueOf(result.truncated()));
        return result;
    }

    private InspectFormLayoutResult inspectFormPropertyReference(InspectFormLayoutRequest request,
            BasicForm basicForm, Form formModel) {
        var query = request.propertyQuery();
        FormItem item = query.itemId() == null ? null : findFormItem(formModel, query.itemId(), null);
        if (query.itemId() != null && item == null) {
            throw new MetadataOperationException(MetadataOperationCode.METADATA_NOT_FOUND,
                    "Form item not found: " + request.formFqn() + " item_id=" + query.itemId(), false);
        }
        var reference = FormPropertyReference.inspect(item == null ? formModel : item, query);
        return new InspectFormLayoutResult(request.projectName(), request.formFqn(), basicForm.getName(),
                Map.of("propertyReference", reference), 0, Boolean.TRUE.equals(reference.get("truncated")), List.of());
    }

    public MetadataOperationResult addMetadataChild(AddMetadataChildRequest request) {
        String opId = LogSanitizer.newId("edt-child"); //$NON-NLS-1$
        long startedAt = System.currentTimeMillis();
        LOG.info("[%s] addMetadataChild START project=%s parent=%s kind=%s name=%s", // $NON-NLS-1$
                opId, request.projectName(), request.parentFqn(), request.childKind(), request.name());
        request.validate();
        if (request.childKind() == MetadataChildKind.FORM) {
            CreateFormRequest formRequest = createFormRequestFromAddChild(request);
            CreateFormResult formResult = createForm(formRequest);
            LOG.info("[%s] addMetadataChild FORM routed to createForm in %s fqn=%s", opId, //$NON-NLS-1$
                    LogSanitizer.formatDuration(System.currentTimeMillis() - startedAt),
                    formResult.formFqn());
            return formResult.toMetadataOperationResult(
                    request.projectName(),
                    extractNameFromFqn(formResult.formFqn()));
        }
        gateway.ensureMutationRuntimeAvailable();
        IProject project = requireProject(request.projectName());
        readinessChecker.ensureReady(project);
        LOG.debug("[%s] Project is ready: %s", opId, project.getName()); //$NON-NLS-1$
        repairConfigurationMissingUuids(project, opId);

        IConfigurationProvider configurationProvider = gateway.getConfigurationProvider();
        Configuration configuration = configurationProvider.getConfiguration(project);
        final boolean externalProject = isExternalProject(project);
        if (configuration == null && !externalProject) {
            LOG.error("[%s] Configuration is null for project=%s", opId, request.projectName()); //$NON-NLS-1$
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                    "Cannot resolve project configuration", false); //$NON-NLS-1$
        }

        Map<String, TypeItem> preResolvedTypes = preResolveChildTypes(project, request);
        final Map<String, TypeItem> capturedTypes = preResolvedTypes;

        ChildCreation creation = executeWrite(project, transaction -> {
            LOG.debug("[%s] Transaction started for addMetadataChild", opId); //$NON-NLS-1$
            if (externalProject && supportsExternalChild(request.childKind())) {
                return createGenericChildInExternalProject(project, request, transaction, capturedTypes);
            }
            if (configuration == null) {
                if (!externalProject) {
                    throw new MetadataOperationException(
                            MetadataOperationCode.EDT_TRANSACTION_FAILED,
                            "Cannot access configuration in BM transaction", false); //$NON-NLS-1$
                }
                return createGenericChildInExternalProject(project, request, transaction, capturedTypes);
            }
            Configuration txConfiguration = transaction.toTransactionObject(configuration);
            if (txConfiguration == null) {
                LOG.error("[%s] Failed to map configuration into transaction", opId); //$NON-NLS-1$
                throw new MetadataOperationException(
                        MetadataOperationCode.EDT_TRANSACTION_FAILED,
                        "Cannot access configuration in BM transaction", false); //$NON-NLS-1$
            }
            return createGenericChild(txConfiguration, request, transaction, capturedTypes);
        });
        String childFqn = creation.firstFqn();
        List<String> createdFqns = creation.batchItems().isEmpty() ? List.of(childFqn)
                : creation.batchItems().stream().filter(MetadataOperationResult.ChildBatchItem::created)
                        .map(MetadataOperationResult.ChildBatchItem::fqn).toList();
        verifyObjectsPersisted(project, createdFqns, opId);

        List<String> templateArtifactPaths = new ArrayList<>();
        List<String> unconfirmedTemplateArtifacts = new ArrayList<>();
        Set<String> pendingArtifacts = new HashSet<>(createdFqns);
        for (TemplateArtifact.Requested template : TemplateArtifact.requestedTemplates(request)) {
            String templateFqn = buildChildFqn(request.parentFqn(), MetadataChildKind.TEMPLATE, template.name());
            if (!pendingArtifacts.remove(templateFqn)) {
                continue;
            }
            String artifactPath = ensureTemplateArtifact(
                    project, request.parentFqn(), template.name(), template.type(), opId);
            if (artifactPath != null) {
                templateArtifactPaths.add(artifactPath);
            } else if (template.artifact().hasFile()) {
                unconfirmedTemplateArtifacts.add(template.name() + " (" + template.artifact().fileName() + ")"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }

        LOG.info("[%s] addMetadataChild SUCCESS in %s fqn=%s", opId, // $NON-NLS-1$
                LogSanitizer.formatDuration(System.currentTimeMillis() - startedAt),
                childFqn);

        StringBuilder message = new StringBuilder("Metadata child object created successfully"); //$NON-NLS-1$
        if (!templateArtifactPaths.isEmpty()) {
            message.append(". Template artifact: ").append(String.join(", ", templateArtifactPaths)); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!unconfirmedTemplateArtifacts.isEmpty()) {
            // The metadata exists either way; a silent success here is what hid broken artifacts.
            message.append(". WARNING: template content file not confirmed for ") //$NON-NLS-1$
                    .append(String.join(", ", unconfirmedTemplateArtifacts)) //$NON-NLS-1$
                    .append(", see vibe.log [").append(opId).append(']'); //$NON-NLS-1$
        }
        return new MetadataOperationResult(
                true,
                request.projectName(),
                request.childKind().name(),
                extractNameFromFqn(childFqn),
                childFqn,
                message.toString(),
                creation.batchItems());
    }

    private Form resolveManagedFormModel(BasicForm basicForm, String formFqn) {
        if (basicForm.getForm() == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "Form model is not initialized for: " + formFqn, false); //$NON-NLS-1$
        }
        if (!(basicForm.getForm() instanceof Form formModel)) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "Unsupported form model type: " + basicForm.getForm().getClass().getName(), false); //$NON-NLS-1$
        }
        return formModel;
    }

    /**
     * Applies form-model operations and threads every {@code add_event_handler}/
     * {@code set_event_handler} and {@code add_command}/{@code create_command} into
     * {@code pendingStubs}. Both {@code updateFormModel} and {@code applyFormRecipe}
     * consume these records in their shared post-export tail, strictly after
     * {@code forceExportTopLevelObject}/{@code verifyObjectPersisted} (STUB-06).
     * {@code add_button} and {@code remove_event_handler} record nothing.
     */
    private List<String> applyFormModelOperations(
            Form formModel, List<Map<String, Object>> operations, List<PendingStub> pendingStubs,
            Configuration configuration) {
        return applyFormModelOperations(formModel, operations, pendingStubs, configuration, null, null,
                new LinkedHashSet<>());
    }

    private List<String> applyFormModelOperations(
            Form formModel, List<Map<String, Object>> operations, List<PendingStub> pendingStubs,
            Configuration configuration, IProject project, IBmPlatformTransaction transaction,
            Set<String> appearanceTargets) {
        List<String> summaries = new ArrayList<>();
        int operationIndex = 1;
        for (Map<String, Object> operation : operations) {
            String rawOp = asString(operation.get("op")); //$NON-NLS-1$
            // Early validation: detect common LLM hallucinations and give actionable errors
            validateFormOperationParams(operation, rawOp);
            String op = normalizeToken(rawOp);
            switch (op) {
                case "setformprops", "setformproperties", "setform" -> {
                    Map<String, Object> set = extractOperationSet(operation);
                    if (set.isEmpty()) {
                        throw new MetadataOperationException(
                                MetadataOperationCode.INVALID_METADATA_CHANGE,
                                "set_form_props operation requires non-empty 'set' or 'properties' map", false); //$NON-NLS-1$
                    }
                    for (Map.Entry<String, Object> entry : set.entrySet()) {
                        if ("conditionalappearance".equals(normalizeToken(entry.getKey()))) { //$NON-NLS-1$
                            String appearanceFqn = formConditionalAppearance.replace(
                                    formModel, entry.getValue(), project, transaction, isAdoptedTarget(formModel));
                            // A batch can replace the same resource repeatedly and finish by detaching it.
                            appearanceTargets.clear();
                            appearanceTargets.add(formModel.bmGetFqn());
                            if (appearanceFqn != null) {
                                appearanceTargets.add(appearanceFqn);
                            }
                        }
                    }
                    applyFormPropertySet(formModel, stripMapKeysIgnoreCase(set, "conditionalAppearance")); //$NON-NLS-1$
                    summaries.add("set_form_props[" + operationIndex + "]"); //$NON-NLS-1$ //$NON-NLS-2$
                }
                case "addgroup", "creategroup" -> {
                    FormItemContainer parentContainer = resolveTargetContainer(formModel, operation);
                    String name = asString(getMapValueIgnoreCase(operation, "name")); //$NON-NLS-1$
                    if (!MetadataNameValidator.isValidName(name)) {
                        throw new MetadataOperationException(
                                MetadataOperationCode.INVALID_METADATA_NAME,
                                "Invalid group name: " + name, false); //$NON-NLS-1$
                    }
                    Map<String, Object> set = asMap(operation.get("set")); //$NON-NLS-1$
                    rejectTableAsAddGroupType(operation, set, name);
                    ManagedFormGroupType groupType = resolveRequestedGroupType(operation, set);
                    Integer index = asOptionalInteger(operation.get("index"), "index"); //$NON-NLS-1$ //$NON-NLS-2$
                    FormGroup group = addGroupItem(
                            formModel,
                            parentContainer,
                            operation,
                            name,
                            groupType,
                            index,
                            gateway.getFormItemManagementService());
                    Map<String, Object> effectiveSet = stripMapKeysIgnoreCase(set, "name", "group_type"); //$NON-NLS-1$ //$NON-NLS-2$
                    if (!effectiveSet.isEmpty()) {
                        applyFormPropertySet(group, effectiveSet, formModel, configuration);
                    }
                    applyDefaultVisibility(group, effectiveSet);
                    ensureFormGroupExtInfo(group);
                    summaries.add("add_group[" + operationIndex + "]: name=" + group.getName() + ", id=" //$NON-NLS-1$ //$NON-NLS-2$
                            + safeItemId(group)); //$NON-NLS-1$
                }
                case "addfield", "createfield" -> {
                    FormItemContainer parentContainer = resolveTargetContainer(formModel, operation);
                    String name = asString(getMapValueIgnoreCase(operation, "name")); //$NON-NLS-1$
                    if (!MetadataNameValidator.isValidName(name)) {
                        throw new MetadataOperationException(
                                MetadataOperationCode.INVALID_METADATA_NAME,
                                "Invalid field name: " + name, false); //$NON-NLS-1$
                    }
                    Map<String, Object> set = extractAddFieldSet(operation);
                    rejectTableIncompatibleFieldType(parentContainer, set, name);
                    Integer index = asOptionalInteger(operation.get("index"), "index"); //$NON-NLS-1$ //$NON-NLS-2$
                    Object fieldDataPathValue = getMapValueIgnoreCase(set, "data_path"); //$NON-NLS-1$
                    if (fieldDataPathValue == null) {
                        fieldDataPathValue = getMapValueIgnoreCase(set, "dataPath"); //$NON-NLS-1$
                    }
                    FormField field = addFieldItem(
                            formModel,
                            parentContainer,
                            operation,
                            name,
                            fieldDataPathValue,
                            index,
                            gateway.getFormItemManagementService());
                    Map<String, Object> effectiveSet = stripMapKeysIgnoreCase(set, "name"); //$NON-NLS-1$
                    if (!effectiveSet.isEmpty()) {
                        applyFormPropertySet(field, stripMapKeysIgnoreCase(effectiveSet, "choiceParameters", "choiceParameterLinks"),
                                formModel, configuration); //$NON-NLS-1$ //$NON-NLS-2$
                    }
                    ensureFormFieldExtInfo(field);
                    applyFormChoices(formModel, field, effectiveSet, configuration);
                    applyDefaultVisibility(field, effectiveSet);
                    summaries.add("add_field[" + operationIndex + "]: name=" + field.getName() + ", id=" //$NON-NLS-1$ //$NON-NLS-2$
                            + safeItemId(field)); //$NON-NLS-1$
                }
                case "addtable", "createtable" -> {
                    FormItemContainer parentContainer = resolveTargetContainer(formModel, operation);
                    String name = asString(getMapValueIgnoreCase(operation, "name")); //$NON-NLS-1$
                    if (!MetadataNameValidator.isValidName(name)) {
                        throw new MetadataOperationException(
                                MetadataOperationCode.INVALID_METADATA_NAME,
                                "Invalid table name: " + name, false); //$NON-NLS-1$
                    }
                    Object dataPathValue = getMapValueIgnoreCase(operation, "data_path"); //$NON-NLS-1$
                    if (dataPathValue == null) {
                        dataPathValue = getMapValueIgnoreCase(operation, "dataPath"); //$NON-NLS-1$
                    }
                    Integer index = asOptionalInteger(operation.get("index"), "index"); //$NON-NLS-1$ //$NON-NLS-2$
                    Table table = addTableItem(
                            formModel,
                            parentContainer,
                            operation,
                            name,
                            dataPathValue,
                            index,
                            gateway.getFormItemManagementService());
                    Map<String, Object> set = extractAddFieldSet(operation);
                    Map<String, Object> effectiveSet = stripMapKeysIgnoreCase(
                            set, "name", "type", "data_path", "datapath"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                    if (!effectiveSet.isEmpty()) {
                        applyFormPropertySet(table, effectiveSet);
                    }
                    applyDefaultVisibility(table, effectiveSet);
                    summaries.add("add_table[" + operationIndex + "]: name=" + table.getName() + ", id=" //$NON-NLS-1$ //$NON-NLS-2$
                            + safeItemId(table)); //$NON-NLS-1$
                }
                case "setitemprops", "setitem", "updateitem", "set" -> {
                    FormItem item = resolveRequiredItem(formModel, operation);
                    Map<String, Object> set = extractOperationSet(operation);
                    if (set.isEmpty()) {
                        throw new MetadataOperationException(
                                MetadataOperationCode.INVALID_METADATA_CHANGE,
                                "set_item operation requires non-empty 'set' or 'properties' map", false); //$NON-NLS-1$
                    }
                    rejectTableAsSetItemType(operation, set, item);
                    applyFormPropertySet(item, stripMapKeysIgnoreCase(set, "choiceParameters", "choiceParameterLinks"),
                            formModel, configuration); //$NON-NLS-1$ //$NON-NLS-2$
                    if (item instanceof FormField) {
                        ensureFormFieldExtInfo((FormField) item);
                    }
                    applyFormChoices(formModel, item, set, configuration);
                    summaries.add("set_item[" + operationIndex + "]: id=" + item.getId()); //$NON-NLS-1$ //$NON-NLS-2$
                }
                case "removeitem", "deleteitem" -> {
                    FormItem item = resolveRequiredItem(formModel, operation);
                    FormItemContainer parent = findParentContainer(formModel, item);
                    if (parent == null) {
                        throw new MetadataOperationException(
                                MetadataOperationCode.INVALID_METADATA_CHANGE,
                                "Cannot remove root form container item", false); //$NON-NLS-1$
                    }
                    parent.getItems().remove(item);
                    summaries.add("remove_item[" + operationIndex + "]: id=" + item.getId()); //$NON-NLS-1$ //$NON-NLS-2$
                }
                case "setcommand", "setformcommand", "setcommandprops" -> {
                    FormCommandUpdate update = FormCommandUpdate.parse(operation);
                    FormCommand command = resolveFormCommand(formModel, update);
                    applyFormPropertySet(command, update.properties());
                    summaries.add("set_command[" + operationIndex + "]: name=" + command.getName()); //$NON-NLS-1$
                }
                case "moveitem" -> {
                    FormItem item = resolveRequiredItem(formModel, operation);
                    FormItemContainer source = findParentContainer(formModel, item);
                    if (source == null) {
                        throw new MetadataOperationException(
                                MetadataOperationCode.INVALID_METADATA_CHANGE,
                                "Cannot move root form container item", false); //$NON-NLS-1$
                    }
                    FormItemContainer target = resolveTargetContainer(formModel, operation);
                    source.getItems().remove(item);
                    insertItemIntoContainer(target, item, asOptionalInteger(operation.get("index"), "index")); //$NON-NLS-1$ //$NON-NLS-2$
                    summaries.add("move_item[" + operationIndex + "]: id=" + item.getId()); //$NON-NLS-1$ //$NON-NLS-2$
                }
                case "addcommand", "createcommand" -> {
                    String name = asString(getMapValueIgnoreCase(operation, "name")); //$NON-NLS-1$
                    if (!MetadataNameValidator.isValidName(name)) {
                        throw new MetadataOperationException(
                                MetadataOperationCode.INVALID_METADATA_NAME,
                                "Invalid command name: " + name, false); //$NON-NLS-1$
                    }
                    // Check for duplicate command name
                    for (FormCommand existing : formModel.getFormCommands()) {
                        if (existing != null && name.equalsIgnoreCase(existing.getName())) {
                            throw new MetadataOperationException(
                                    MetadataOperationCode.METADATA_ALREADY_EXISTS,
                                    "Form command already exists: " + name, false); //$NON-NLS-1$
                        }
                    }
                    String actionHandler = asString(getMapValueIgnoreCase(operation, "action")); //$NON-NLS-1$
                    if (actionHandler == null || actionHandler.isBlank()) {
                        actionHandler = name; // Default handler name = command name
                    }
                    if (!MetadataNameValidator.isValidName(actionHandler)) {
                        throw new MetadataOperationException(
                                MetadataOperationCode.INVALID_METADATA_NAME,
                                "Invalid command action handler name: " + actionHandler, false); //$NON-NLS-1$
                    }
                    FormCommand formCommand = addCommandToForm(formModel, name, actionHandler, operation);
                    pendingStubs.add(PendingStub.forCommandAction(
                            operation, formCommand.getName(), actionHandler));
                    summaries.add("add_command[" + operationIndex + "]: name=" + formCommand.getName() //$NON-NLS-1$ //$NON-NLS-2$
                            + ", id=" + formCommand.getId() + ", action=" + actionHandler); //$NON-NLS-1$ //$NON-NLS-2$
                }
                case "addbutton", "createbutton" -> {
                    FormItemContainer parentContainer = resolveButtonParentContainer(formModel, operation);
                    String name = asString(getMapValueIgnoreCase(operation, "name")); //$NON-NLS-1$
                    if (!MetadataNameValidator.isValidName(name)) {
                        throw new MetadataOperationException(
                                MetadataOperationCode.INVALID_METADATA_NAME,
                                "Invalid button name: " + name, false); //$NON-NLS-1$
                    }
                    // Resolve the command reference
                    String commandRef = asString(getMapValueIgnoreCase(operation, "command_name")); //$NON-NLS-1$
                    if (commandRef == null) {
                        commandRef = asString(getMapValueIgnoreCase(operation, "command")); //$NON-NLS-1$
                    }
                    Command resolvedCommand = null;
                    if (commandRef != null && !commandRef.isBlank()) {
                        resolvedCommand = findFormCommandByName(formModel, commandRef);
                        if (resolvedCommand == null) {
                            throw new MetadataOperationException(
                                    MetadataOperationCode.METADATA_NOT_FOUND,
                                    "Form command not found: \"" + commandRef //$NON-NLS-1$
                                            + "\". Use add_command first to create it.", false); //$NON-NLS-1$
                        }
                    }
                    Integer index = asOptionalInteger(operation.get("index"), "index"); //$NON-NLS-1$ //$NON-NLS-2$
                    Button button = addButtonItem(
                            formModel,
                            parentContainer,
                            operation,
                            name,
                            resolvedCommand,
                            index,
                            gateway.getFormItemManagementService());
                    Map<String, Object> set = extractOperationSet(operation);
                    Map<String, Object> effectiveSet = stripMapKeysIgnoreCase(set, "name", "title", "command_name", "command"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                    if (!effectiveSet.isEmpty()) {
                        applyFormPropertySet(button, effectiveSet);
                    }
                    applyDefaultVisibility(button, effectiveSet);
                    summaries.add("add_button[" + operationIndex + "]: name=" + button.getName() //$NON-NLS-1$ //$NON-NLS-2$
                            + ", id=" + safeItemId(button) //$NON-NLS-1$
                            + (commandRef != null ? ", command=" + commandRef : "")); //$NON-NLS-1$ //$NON-NLS-2$
                }
                case "addhandler", "sethandler" -> {
                    String event = asString(getMapValueIgnoreCase(operation, "event"));
                    if (event == null) {
                        throw new MetadataOperationException(MetadataOperationCode.INVALID_METADATA_CHANGE,
                                "add_handler requires an event", false);
                    }
                    String name = asString(getMapValueIgnoreCase(operation, "name"));
                    EventHandler handler = wireEventHandler(formModel, Map.of(
                            "target", "form", "event", event, "handler_name", name == null ? event : name)).handler();
                    summaries.add("add_handler[" + operationIndex + "]: event=" + handler.getEvent().getName()
                            + ", name=" + handler.getName());
                }
                case "addeventhandler", "seteventhandler" -> {
                    WiredEventHandler wired = wireEventHandler(formModel, operation);
                    EventHandler handler = wired.handler();
                    pendingStubs.add(PendingStub.forEventHandler(
                            operation,
                            handler.getEvent().getName(),
                            handler.getName(),
                            wired.targetContext(),
                            wired.adopted(),
                            wired.callType(),
                            wired.previousState()));
                    StringBuilder summary = new StringBuilder("add_event_handler[") //$NON-NLS-1$
                            .append(operationIndex)
                            .append("]: event=") //$NON-NLS-1$
                            .append(handler.getEvent().getName())
                            .append(", handler=") //$NON-NLS-1$
                            .append(handler.getName());
                    if (wired.adopted()) {
                        summary.append(", call_type=").append(wired.callType().getLiteral()); //$NON-NLS-1$
                        summary.append(", base_handler_exists=").append(wired.baseHandlerExists()); //$NON-NLS-1$
                    }
                    summaries.add(summary.toString());
                }
                case "removeeventhandler" -> {
                    FormVisualEntity target = resolveEventHandlerFormItem(formModel, operation);
                    String requestedEvent = asString(getMapValueIgnoreCase(operation, "event")); //$NON-NLS-1$
                    ResolvedEvent resolvedEvent = eventHandlerTargetResolver.resolveEvent(target, requestedEvent);
                    Event event = resolvedEvent.event();
                    boolean adopted = isAdoptedTarget(formModel);
                    ExtendedMethodCallType callType = adopted
                            ? extendedMethodCallTypeResolver.resolve(
                                    asString(getMapValueIgnoreCase(operation, "call_type"))) //$NON-NLS-1$
                            : null;
                    EventHandler existing = findExistingHandler(
                            resolvedEvent.owner(), event, adopted, callType);
                    if (existing != null) {
                        resolvedEvent.owner().getHandlers().remove(existing);
                    }
                    StringBuilder summary = new StringBuilder("remove_event_handler[") //$NON-NLS-1$
                            .append(operationIndex)
                            .append("]: event=") //$NON-NLS-1$
                            .append(event.getName());
                    if (adopted) {
                        summary.append(", call_type=").append(callType.getLiteral()); //$NON-NLS-1$
                    }
                    summaries.add(summary.toString());
                }
                default -> throw new MetadataOperationException(
                        MetadataOperationCode.INVALID_METADATA_CHANGE,
                        "Unsupported form operation: " + rawOp, false); //$NON-NLS-1$
            }
            operationIndex++;
        }
        return summaries;
    }

    /**
     * Resolves the target {@link FormVisualEntity} for an event-handler operation.
     * If {@code target=="form"} (or no item reference is present), the {@code Form}
     * root itself is returned — {@code resolveRequiredItem} cannot provide this since
     * {@code Form} does not implement {@link FormItem}, only {@link FormVisualEntity}.
     * Otherwise the resolution delegates to {@link #resolveRequiredItem}.
     */
    private FormVisualEntity resolveEventHandlerFormItem(Form formModel, Map<String, Object> operation) {
        String target = asString(getMapValueIgnoreCase(operation, "target")); //$NON-NLS-1$
        boolean explicitFormTarget = target != null && "form".equalsIgnoreCase(target); //$NON-NLS-1$
        boolean noItemReference = target == null
                && getMapValueIgnoreCase(operation, "item_id") == null //$NON-NLS-1$
                && getMapValueIgnoreCase(operation, "id") == null //$NON-NLS-1$
                && getMapValueIgnoreCase(operation, "item_name") == null //$NON-NLS-1$
                && getMapValueIgnoreCase(operation, "name") == null; //$NON-NLS-1$
        if (explicitFormTarget || noItemReference) {
            return formModel;
        }
        return resolveRequiredItem(formModel, operation);
    }

    /**
     * Upsert implementation shared by {@code add_event_handler} and
     * {@code set_event_handler}. Native identity is {@code (owner,eventName)}. Adopted
     * identity mirrors EDT {@code ModelUtils}: {@code (owner,eventName,callType)}, so
     * BEFORE and AFTER handlers may coexist while an exact tuple is updated in place.
     *
     * <p>Extension-adoption branch (EXT-01/EXT-02/EXT-03, Phase 8): if the form's owning
     * {@code BasicForm} is {@link ObjectBelonging#ADOPTED} (a single uniform signal reached
     * via {@code formModel.getMdForm()} — NOT a per-item {@code ExtensionAdoptedProperty}
     * check, since {@code Table} does not implement it), the created handler is an
     * {@link EventHandlerExtension} with an explicit-or-resolved
     * {@link ExtendedMethodCallType} (never relying on the EMF-unset implicit default),
     * and a {@code baseHandlerExists} observability flag is computed via the adopter's
     * reverse lookup ({@link IModelObjectAdopter#getSource}). A NATIVE target continues to
     * get a plain {@link EventHandler} exactly as Phase 6 — unchanged.</p>
     *
     * <p>EXT-03 note: no {@code generateExternalPropertyFqn}/{@code attachTopObject} call is
     * added here — this SUPERSEDES the CONTEXT.md suggestion to reuse that mechanism.
     * {@code resolveManagedFormModel} (already used by the caller to resolve
     * {@code formModel}) already resolves the correct, already-adopted, already-materialized
     * {@code Form} via {@code basicForm.getForm()} — the SAME path base config uses. The
     * external-property FQN mechanism is a form-CREATION-time concern
     * (see {@code createForm}/{@code linkGeneratedFormToTransaction}), not an event-wiring
     * concern, per D-RESEARCH Pattern 3.</p>
     */
    private WiredEventHandler wireEventHandler(Form formModel, Map<String, Object> operation) {
        FormVisualEntity target = resolveEventHandlerFormItem(formModel, operation);
        String requestedEvent = asString(getMapValueIgnoreCase(operation, "event")); //$NON-NLS-1$
        ResolvedEvent resolvedEvent = eventHandlerTargetResolver.resolveEvent(target, requestedEvent);
        EventHandlerContainer owner = resolvedEvent.owner();
        Event event = resolvedEvent.event();
        String handlerName = asString(getMapValueIgnoreCase(operation, "handler_name")); //$NON-NLS-1$
        if (handlerName == null || handlerName.isBlank()) {
            handlerName = defaultHandlerName(target, event);
        }
        if (!MetadataNameValidator.isValidName(handlerName)) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_NAME,
                    "Invalid event handler name: " + handlerName, false); //$NON-NLS-1$
        }
        boolean adopted = isAdoptedTarget(formModel);
        ExtendedMethodCallType requestedCallType = extendedMethodCallTypeResolver.resolve(
                asString(getMapValueIgnoreCase(operation, "call_type"))); //$NON-NLS-1$
        EventHandler handler = findExistingHandler(owner, event, adopted, requestedCallType);
        HandlerMutationSnapshot previousState = HandlerMutationSnapshot.capture(handler);
        if (handler == null) {
            handler = createHandlerForTarget(adopted, requestedCallType);
            handler.setEvent(event);
            owner.getHandlers().add(handler);
        }
        handler.setName(handlerName);
        boolean baseExists = adopted && baseHandlerExists(formModel, operation, event);
        TargetContext targetContext = target instanceof Form
                ? TargetContext.FORM
                : TargetContext.VISUAL_ITEM;
        return new WiredEventHandler(
                handler, requestedCallType, adopted, baseExists, targetContext, previousState);
    }

    /**
     * EClass auto-detection (EXT-01): a single boolean check on data already in scope,
     * uniform across {@code Form}/{@code FormField}/{@code Table} (D-RESEARCH Pattern 1).
     */
    private boolean isAdoptedTarget(Form formModel) {
        BasicForm mdForm = formModel.getMdForm();
        return mdForm != null && mdForm.getObjectBelonging() == ObjectBelonging.ADOPTED;
    }

    private EventHandler createHandlerForTarget(boolean adopted, ExtendedMethodCallType callType) {
        if (adopted) {
            EventHandlerExtension extensionHandler = FormFactory.eINSTANCE.createEventHandlerExtension();
            extensionHandler.setCallType(callType);
            return extensionHandler;
        }
        return FormFactory.eINSTANCE.createEventHandler();
    }

    /**
     * Base-handler-exists detection (EXT-02): resolves the BASE configuration's
     * corresponding form via {@link IModelObjectAdopter#getSource} (the reverse of
     * {@code getAdopted}), re-runs {@link #resolveEventHandlerFormItem} against it to reach
     * the same-shape container, then checks for a handler matching the wired event's NAME —
     * never by {@code Event} object reference, since the base side resolves a separate
     * {@code Event} instance for the same event name (Pitfall 5). This flag is OBSERVABILITY
     * only; it never gates or changes the resolved {@code call_type}.
     *
     * <p>If the {@link IModelObjectAdopter} service itself is unavailable (e.g. a headless
     * unit-test double with no live {@code VibeCorePlugin}, or a genuinely degraded EDT
     * runtime), this resolves to {@code false} rather than failing the whole wiring
     * operation — the flag is best-effort observability, not a hard dependency of EXT-01's
     * primary EClass/call_type behavior.</p>
     */
    private boolean baseHandlerExists(Form adoptedFormModel, Map<String, Object> operation, Event event) {
        BasicForm adoptedBasicForm = adoptedFormModel.getMdForm();
        if (adoptedBasicForm == null) {
            return false;
        }
        BasicForm baseBasicForm;
        try {
            baseBasicForm = gateway.getModelObjectAdopter().getSource(adoptedBasicForm);
        } catch (MetadataOperationException e) {
            if (e.getCode() == MetadataOperationCode.EDT_SERVICE_UNAVAILABLE) {
                return false;
            }
            throw e;
        }
        if (baseBasicForm == null || baseBasicForm.getForm() == null) {
            return false;
        }
        if (!(baseBasicForm.getForm() instanceof Form baseFormModel)) {
            return false;
        }
        FormVisualEntity baseTarget;
        try {
            baseTarget = resolveEventHandlerFormItem(baseFormModel, operation);
        } catch (RuntimeException e) {
            // The base side may not (yet) have the same-shape item resolvable (e.g. a
            // brand-new adopted-only item) — base_handler_exists is observability only,
            // never a hard failure of the wiring operation itself.
            return false;
        }
        ResolvedEvent baseEvent;
        try {
            baseEvent = eventHandlerTargetResolver.resolveEvent(baseTarget, event.getName());
        } catch (RuntimeException e) {
            return false;
        }
        return containsHandlerForEventName(baseEvent.owner(), event.getName());
    }

    /**
     * Pure name-matching helper (Pitfall 5): whether {@code container} already has a
     * handler for the event whose {@code getName()} String-equals {@code eventName}.
     * Factored out so it is unit-testable headlessly (no live BM transaction) against a
     * pre-seeded base-side fixture, independent of the live {@code getSource} lookup.
     */
    private boolean containsHandlerForEventName(EventHandlerContainer container, String eventName) {
        if (eventName == null) {
            return false;
        }
        for (EventHandler handler : container.getHandlers()) {
            if (handler != null && handler.getEvent() != null && eventName.equals(handler.getEvent().getName())) {
                return true;
            }
        }
        return false;
    }

    private EventHandler findExistingHandler(
            EventHandlerContainer container,
            Event event,
            boolean adopted,
            ExtendedMethodCallType callType) {
        String eventName = event != null ? event.getName() : null;
        if (eventName == null) {
            return null;
        }
        for (EventHandler handler : container.getHandlers()) {
            if (handler == null || handler.getEvent() == null
                    || !eventName.equals(handler.getEvent().getName())) {
                continue;
            }
            if (!adopted) {
                return handler;
            }
            if (handler instanceof EventHandlerExtension extensionHandler
                    && extensionHandler.getCallType() == callType) {
                return extensionHandler;
            }
        }
        return null;
    }

    /**
     * Carries {@link #wireEventHandler}'s applied handler plus the resolved/observability
     * facts the {@code add_event_handler}/{@code set_event_handler} summary echoes for
     * adopted targets (EXT-01/EXT-02). For NATIVE targets, {@code callType} is still resolved
     * (validated) but never applied/echoed — {@code adopted} is {@code false}.
     */
    private record WiredEventHandler(
            EventHandler handler,
            ExtendedMethodCallType callType,
            boolean adopted,
            boolean baseHandlerExists,
            TargetContext targetContext,
            HandlerMutationSnapshot previousState) {
    }

    /** Snapshot required to reverse a post-commit add/upsert without losing prior state. */
    record HandlerMutationSnapshot(
            boolean existed,
            boolean extensionHandler,
            String handlerName,
            ExtendedMethodCallType callType) {

        static HandlerMutationSnapshot capture(EventHandler handler) {
            if (handler == null) {
                return new HandlerMutationSnapshot(false, false, null, null);
            }
            boolean extension = handler instanceof EventHandlerExtension;
            ExtendedMethodCallType previousCallType = extension
                    ? ((EventHandlerExtension) handler).getCallType()
                    : null;
            return new HandlerMutationSnapshot(true, extension, handler.getName(), previousCallType);
        }
    }

    /**
     * A recorded event-handler upsert or newly-created command action awaiting its
     * post-export BSL stub write (07-03, STUB-06).
     *
     * <p>{@code operation}, the event's EN name, or the command name are retained instead
     * of live transaction-scoped EMF references. The stub tail and compensation can thus
     * re-resolve their target completely fresh after the initial transaction commits
     * (Pitfall 2). Exactly one of {@code eventName}/{@code commandName} is populated, as
     * required by {@code kind}.</p>
     *
     * <p>{@code handlerName} is the already-validated handler procedure name (validated
     * upstream by {@code MetadataNameValidator.isValidName} in {@link #wireEventHandler}
     * or the command-operation branch — not re-validated here or downstream, per V5).
     * {@code createdHandlerSlot} is the
     * safety proof for destructive compensation: an existing upsert is never removed.
     * Command actions always set it because duplicate command names are rejected before
     * registration, so the recorded command was created by this operation.</p>
     */
    private record PendingStub(
            HandlerStubKind kind,
            Map<String, Object> operation,
            String eventName,
            String commandName,
            String handlerName,
            TargetContext targetContext,
            boolean adopted,
            ExtendedMethodCallType callType,
            HandlerMutationSnapshot previousState,
            boolean createdHandlerSlot) {

        PendingStub {
            if (kind == HandlerStubKind.EVENT_HANDLER && (eventName == null || commandName != null)) {
                throw new IllegalArgumentException("EVENT_HANDLER stub requires eventName and no commandName"); //$NON-NLS-1$
            }
            if (kind == HandlerStubKind.COMMAND_ACTION && (commandName == null || eventName != null)) {
                throw new IllegalArgumentException("COMMAND_ACTION stub requires commandName and no eventName"); //$NON-NLS-1$
            }
        }

        /** Compatibility constructor retained for command-stub invariant tests. */
        private PendingStub(
                HandlerStubKind kind,
                Map<String, Object> operation,
                String eventName,
                String commandName,
                String handlerName,
                boolean createdHandlerSlot) {
            this(
                    kind,
                    operation,
                    eventName,
                    commandName,
                    handlerName,
                    kind == HandlerStubKind.COMMAND_ACTION ? TargetContext.COMMAND : TargetContext.FORM,
                    false,
                    null,
                    HandlerMutationSnapshot.capture(null),
                    createdHandlerSlot);
        }

        private static PendingStub forEventHandler(
                Map<String, Object> operation,
                String eventName,
                String handlerName,
                TargetContext targetContext,
                boolean adopted,
                ExtendedMethodCallType callType,
                HandlerMutationSnapshot previousState) {
            return new PendingStub(
                    HandlerStubKind.EVENT_HANDLER,
                    operation,
                    eventName,
                    null,
                    handlerName,
                    targetContext,
                    adopted,
                    callType,
                    previousState,
                    !previousState.existed());
        }

        private static PendingStub forCommandAction(
                Map<String, Object> operation, String commandName, String handlerName) {
            return new PendingStub(
                    HandlerStubKind.COMMAND_ACTION,
                    operation,
                    null,
                    commandName,
                    handlerName,
                    TargetContext.COMMAND,
                    false,
                    null,
                    HandlerMutationSnapshot.capture(null),
                    true);
        }
    }

    private record FreshEventContext(Event event, HandlerRegionTarget region) {
    }

    private record StubPhaseOutcome(
            List<String> written,
            List<String> skippedExisting
    ) {
        private static StubPhaseOutcome empty() {
            return new StubPhaseOutcome(List.of(), List.of());
        }

        private HandlerStubReport toReport() {
            return new HandlerStubReport(written, skippedExisting);
        }
    }

    private enum RollbackMutationResult {
        REMOVED,
        SLOT_NOT_FOUND,
        FORM_NOT_FOUND,
        SLOT_REFERENCED
    }

    record RollbackAttempt(
            RollbackStatus status,
            BmState bmState,
            SerializedModelState serializedModelState,
            MetadataOperationException failure
    ) {
        private static RollbackAttempt notAttempted() {
            return new RollbackAttempt(
                    RollbackStatus.NOT_ATTEMPTED,
                    BmState.INITIAL_COMMIT_REMAINS,
                    SerializedModelState.INITIAL_EXPORT_VERIFIED,
                    null);
        }
    }

    private static final class StubPhaseFailureException extends MetadataOperationException {

        private static final long serialVersionUID = 1L;

        private final FailurePhase phase;
        private final String failedHandler;
        private final List<String> written;
        private final List<String> skippedExisting;
        private final RollbackAttempt rollback;

        private StubPhaseFailureException(
                MetadataOperationException cause,
                FailurePhase phase,
                String failedHandler,
                List<String> written,
                List<String> skippedExisting,
                RollbackAttempt rollback
        ) {
            super(cause.getCode(), cause.getMessage(), cause.isRecoverable(), cause);
            this.phase = phase != null ? phase : FailurePhase.UNKNOWN;
            this.failedHandler = failedHandler != null ? failedHandler : ""; //$NON-NLS-1$
            this.written = List.copyOf(written);
            this.skippedExisting = List.copyOf(skippedExisting);
            this.rollback = rollback != null ? rollback : RollbackAttempt.notAttempted();
        }

        private static StubPhaseFailureException unknown(MetadataOperationException cause) {
            return new StubPhaseFailureException(
                    cause,
                    FailurePhase.UNKNOWN,
                    "", //$NON-NLS-1$
                    List.of(),
                    List.of(),
                    RollbackAttempt.notAttempted());
        }

        private FailurePhase phase() {
            return phase;
        }

        private String failedHandler() {
            return failedHandler;
        }

        private List<String> written() {
            return written;
        }

        private List<String> skippedExisting() {
            return skippedExisting;
        }

        private RollbackAttempt rollback() {
            return rollback;
        }
    }

    /**
     * Deterministic fallback handler name: {@code {ItemOrForm}{EventNameEn}} PascalCase.
     * The event-name portion is derived ONLY from the resolved {@link Event#getName()}
     * (the EN name) — never a hardcoded literal (EVT-04).
     */
    private String defaultHandlerName(FormVisualEntity target, Event event) {
        String itemPart;
        if (target instanceof NamedElement namedElement && namedElement.getName() != null
                && !namedElement.getName().isBlank()) {
            itemPart = pascalCase(namedElement.getName());
        } else {
            itemPart = "Form"; //$NON-NLS-1$
        }
        String eventPart = pascalCase(event.getName());
        return itemPart + eventPart;
    }

    private String pascalCase(String value) {
        if (value == null || value.isBlank()) {
            return ""; //$NON-NLS-1$
        }
        return Character.toUpperCase(value.charAt(0)) + value.substring(1);
    }

    private Map<String, Object> extractOperationSet(Map<String, Object> operation) {
        if (operation == null || operation.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> merged = new LinkedHashMap<>();
        Map<String, Object> properties = asMap(operation.get("properties")); //$NON-NLS-1$
        if (!properties.isEmpty()) {
            merged.putAll(properties);
        }
        Map<String, Object> set = asMap(operation.get("set")); //$NON-NLS-1$
        if (!set.isEmpty()) {
            merged.putAll(set);
        }
        return merged;
    }

    private Map<String, Object> extractAddFieldSet(Map<String, Object> operation) {
        if (operation == null || operation.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> set = new LinkedHashMap<>(extractOperationSet(operation));
        for (Map.Entry<String, Object> entry : operation.entrySet()) {
            String key = entry.getKey();
            if (key == null || key.isBlank()) {
                continue;
            }
            String normalizedKey = normalizeToken(key);
            if (FORM_MUTATION_META_KEYS.contains(normalizedKey)) {
                continue;
            }
            set.putIfAbsent(key, entry.getValue());
        }
        Object fieldType = removeMapValueIgnoreCase(set, "field_type", "fieldType"); //$NON-NLS-1$ //$NON-NLS-2$
        if (fieldType != null && !hasMapKeyIgnoreCase(set, "type")) { //$NON-NLS-1$
            set.put("type", fieldType); //$NON-NLS-1$
        }
        return set;
    }

    private FormGroup addGroupItem(
            Form formModel,
            FormItemContainer parentContainer,
            Map<String, Object> operation,
            String name,
            ManagedFormGroupType groupType,
            Integer index,
            IFormItemManagementService itemManagementService) {
        FormNewItemDescriptor descriptor = buildFormNewItemDescriptor(operation, name);
        if (itemManagementService != null) {
            if (index != null && index.intValue() >= 0 && index.intValue() <= parentContainer.getItems().size()) {
                return itemManagementService.addGroup(parentContainer, index.intValue(), groupType, formModel, descriptor);
            }
            return itemManagementService.addGroup(parentContainer, groupType, formModel, descriptor);
        }
        FormGroup group = FormFactory.eINSTANCE.createFormGroup();
        group.setId(nextFormItemId(formModel));
        group.setName(name);
        applyTitleValue(group, getMapValueIgnoreCase(operation, "title")); //$NON-NLS-1$
        applySimpleFeatureValue(group, "type", groupType.name()); //$NON-NLS-1$
        insertItemIntoContainer(parentContainer, group, index);
        return group;
    }

    private FormField addFieldItem(
            Form formModel,
            FormItemContainer parentContainer,
            Map<String, Object> operation,
            String name,
            Object dataPathValue,
            Integer index,
            IFormItemManagementService itemManagementService) {
        FormNewItemDescriptor descriptor = buildFormNewItemDescriptor(operation, name);
        boolean atIndex = index != null && index.intValue() >= 0
                && index.intValue() <= parentContainer.getItems().size();
        if (itemManagementService != null) {
            // When the field is bound to a data path, pass it to EDT so it picks the widget by
            // the attribute's type (Boolean -> CheckBoxField, etc.) — exactly like dragging the
            // attribute onto the form. The path-less overload always yields a plain InputField.
            AbstractDataPath path = dataPathValue != null ? toDataPath(dataPathValue, "data_path") : null; //$NON-NLS-1$
            if (path != null) {
                return atIndex
                        ? itemManagementService.addField(parentContainer, path, index.intValue(), formModel, descriptor)
                        : itemManagementService.addField(parentContainer, path, formModel, descriptor);
            }
            return atIndex
                    ? itemManagementService.addField(parentContainer, index.intValue(), formModel, descriptor)
                    : itemManagementService.addField(parentContainer, formModel, descriptor);
        }
        FormField field = FormFactory.eINSTANCE.createFormField();
        field.setId(nextFormItemId(formModel));
        field.setName(name);
        applyTitleValue(field, getMapValueIgnoreCase(operation, "title")); //$NON-NLS-1$
        insertItemIntoContainer(parentContainer, field, index);
        return field;
    }

    /**
     * Adds a visual {@code Table} item via EDT's form item service. When {@code data_path} points to
     * a collection attribute (ValueTable/ValueTree or a tabular section), {@code createColumns=true}
     * makes EDT auto-generate the column fields from that attribute — the same result as dragging the
     * attribute onto the form. A simple {@code add_field} cannot do this (a table is a distinct item
     * kind, not a FormField type).
     */
    private Table addTableItem(
            Form formModel,
            FormItemContainer parentContainer,
            Map<String, Object> operation,
            String name,
            Object dataPathValue,
            Integer index,
            IFormItemManagementService itemManagementService) {
        if (itemManagementService == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                    "Form item management service is unavailable; cannot create a form table.", false); //$NON-NLS-1$
        }
        FormNewItemDescriptor descriptor = buildFormNewItemDescriptor(operation, name);
        boolean atIndex = index != null && index.intValue() >= 0 && index.intValue() <= parentContainer.getItems().size();
        if (dataPathValue != null) {
            AbstractDataPath path = toDataPath(dataPathValue, "data_path"); //$NON-NLS-1$
            if (atIndex) {
                return itemManagementService.addTable(parentContainer, path, true, index.intValue(), formModel, descriptor);
            }
            return itemManagementService.addTable(parentContainer, path, true, formModel, descriptor);
        }
        if (atIndex) {
            return itemManagementService.addTable(parentContainer, index.intValue(), formModel, descriptor);
        }
        return itemManagementService.addTable(parentContainer, formModel, descriptor);
    }

    private FormCommand addCommandToForm(
            Form formModel,
            String name,
            String actionHandler,
            Map<String, Object> operation) {
        FormCommand formCommand = nativeCreation.createForm(FormPackage.Literals.FORM_COMMAND,formModel);
        formCommand.setName(name);
        // Assign a unique command ID (separate namespace from form items, but we reuse nextFormItemId for safety)
        int cmdId = nextFormCommandId(formModel);
        formCommand.setId(cmdId);
        // Set title
        applyTitleValue(formCommand, getMapValueIgnoreCase(operation, "title")); //$NON-NLS-1$
        // If no title was set, use command name as default title
        if (formCommand.getTitle().isEmpty()) {
            formCommand.getTitle().put(RU_LANGUAGE, name);
        }
        assignFormCommandAction(formCommand, actionHandler);
        // Apply optional properties
        Map<String, Object> set = extractOperationSet(operation);
        Object modifiesStoredData = getMapValueIgnoreCase(set, "modifiesStoredData"); //$NON-NLS-1$
        if (modifiesStoredData instanceof Boolean b) {
            formCommand.setModifiesStoredData(b.booleanValue());
        }
        formModel.getFormCommands().add(formCommand);
        return formCommand;
    }

    private void assignFormCommandAction(FormCommand command, String handlerName) {
        FormCommandHandlerContainer container;
        if (command.getAction() instanceof FormCommandHandlerContainer current) {
            container = current;
        } else if (command.getAction() == null) {
            container = FormFactory.eINSTANCE.createFormCommandHandlerContainer();
            command.setAction(container);
        } else {
            throw new MetadataOperationException(MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "The form command uses a different action type", false); //$NON-NLS-1$
        }
        if (container.getHandler() == null) {
            container.setHandler(FormFactory.eINSTANCE.createCommandHandler());
        }
        container.getHandler().setName(handlerName);
    }

    private FormCommand resolveFormCommand(Form formModel, FormCommandUpdate update) {
        if (update.id() == null) {
            FormCommand command = findFormCommandByName(formModel, update.name());
            if (command != null) {
                return command;
            }
        } else {
            for (FormCommand command : formModel.getFormCommands()) {
                if (command.getId() == update.id().intValue()
                        && (update.name() == null || update.name().equalsIgnoreCase(command.getName()))) {
                    return command;
                }
            }
        }
        throw new MetadataOperationException(MetadataOperationCode.METADATA_NOT_FOUND,
                "Form command not found for name=" + update.name() + ", id=" + update.id(), false); //$NON-NLS-1$
    }

    private Button addButtonItem(
            Form formModel,
            FormItemContainer parentContainer,
            Map<String, Object> operation,
            String name,
            Command command,
            Integer index,
            IFormItemManagementService itemManagementService) {
        FormNewItemDescriptor descriptor = buildFormNewItemDescriptor(operation, name);
        if (itemManagementService != null && command != null) {
            try {
                Button button;
                if (index != null && index.intValue() >= 0 && index.intValue() <= parentContainer.getItems().size()) {
                    button = itemManagementService.addButton(parentContainer, index.intValue(), command, null, formModel, descriptor);
                } else {
                    button = itemManagementService.addButton(parentContainer, command, null, formModel, descriptor);
                }
                button.setName(name);
                applyTitleValue(button, getMapValueIgnoreCase(operation, "title")); //$NON-NLS-1$
                return button;
            } catch (Exception e) {
                throw new MetadataOperationException(MetadataOperationCode.EDT_TRANSACTION_FAILED,"Native EDT button creation failed; no manual fallback was applied",false,e);
            }
        }
        // Manual / fallback path
        Button button = FormFactory.eINSTANCE.createButton();
        button.setId(nextFormItemId(formModel));
        button.setName(name);
        applyTitleValue(button, getMapValueIgnoreCase(operation, "title")); //$NON-NLS-1$
        if (command != null) {
            button.setCommandName(command);
        }
        // Resolve button type
        ManagedFormButtonType buttonType = resolveButtonType(operation);
        button.setType(buttonType);
        insertItemIntoContainer(parentContainer, button, index);
        return button;
    }

    private FormCommand findFormCommandByName(Form formModel, String name) {
        if (formModel == null || name == null) {
            return null;
        }
        for (FormCommand cmd : formModel.getFormCommands()) {
            if (cmd != null && name.equalsIgnoreCase(cmd.getName())) {
                return cmd;
            }
        }
        return null;
    }

    private int nextFormCommandId(Form formModel) {
        int maxId = 0;
        for (FormCommand cmd : formModel.getFormCommands()) {
            if (cmd != null) {
                maxId = Math.max(maxId, cmd.getId());
            }
        }
        // Also consider form item IDs to avoid conflicts
        maxId = Math.max(maxId, nextFormItemId(formModel) - 1);
        return maxId + 1;
    }

    private ManagedFormButtonType resolveButtonType(Map<String, Object> operation) {
        String typeStr = asString(getMapValueIgnoreCase(operation, "button_type")); //$NON-NLS-1$
        if (typeStr == null) {
            typeStr = asString(getMapValueIgnoreCase(operation, "type")); //$NON-NLS-1$
        }
        if (typeStr != null) {
            String normalized = normalizeToken(typeStr);
            return switch (normalized) {
                case "usualbutton", "usual" -> ManagedFormButtonType.USUAL_BUTTON; //$NON-NLS-1$ //$NON-NLS-2$
                case "hyperlink" -> ManagedFormButtonType.HYPERLINK; //$NON-NLS-1$
                case "commandbarhyperlink" -> ManagedFormButtonType.COMMAND_BAR_HYPERLINK; //$NON-NLS-1$
                default -> ManagedFormButtonType.COMMAND_BAR_BUTTON;
            };
        }
        return ManagedFormButtonType.COMMAND_BAR_BUTTON;
    }

    private FormNewItemDescriptor buildFormNewItemDescriptor(Map<String, Object> operation, String name) {
        return new FormNewItemDescriptor(name, extractTitleMap(getMapValueIgnoreCase(operation, "title")), false); //$NON-NLS-1$
    }

    private Map<String, String> extractTitleMap(Object value) {
        if (value == null) {
            return Map.of();
        }
        Map<String, String> titles = new LinkedHashMap<>();
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) {
                    continue;
                }
                String language = String.valueOf(entry.getKey()).trim();
                String title = String.valueOf(entry.getValue()).trim();
                if (!language.isBlank() && !title.isBlank()) {
                    titles.put(language, title);
                }
            }
            return titles;
        }
        String title = asString(value);
        if (title != null && !title.isBlank()) {
            titles.put(RU_LANGUAGE, title);
        }
        return titles;
    }

    private ManagedFormGroupType resolveRequestedGroupType(Map<String, Object> operation, Map<String, Object> set) {
        // Look at all three commonly-used positions in priority order:
        // group_type (most specific), top-level type, set.type (legacy).
        Object rawType = hasMapKeyIgnoreCase(operation, "group_type") //$NON-NLS-1$
                ? getMapValueIgnoreCase(operation, "group_type") //$NON-NLS-1$
                : null;
        if (rawType == null) {
            rawType = getMapValueIgnoreCase(operation, "type"); //$NON-NLS-1$
        }
        if (rawType == null) {
            rawType = getMapValueIgnoreCase(set, "type"); //$NON-NLS-1$
        }
        if (rawType instanceof ManagedFormGroupType groupType) {
            return groupType;
        }
        if (rawType != null) {
            String normalized = String.valueOf(rawType).trim().toUpperCase(Locale.ROOT);
            try {
                return ManagedFormGroupType.valueOf(normalized);
            } catch (IllegalArgumentException e) {
                LOG.warn("Unknown managed form group type '%s', using USUAL_GROUP", rawType); //$NON-NLS-1$
            }
        }
        return ManagedFormGroupType.USUAL_GROUP;
    }

    /**
     * Pre-flight reject {@code add_group type:"TABLE"} (and aliases).  Table
     * is a distinct EMF model class, not a FormGroup variant, so the
     * historical fallback to USUAL_GROUP silently produced a UsualGroup
     * pretending to be a Table.  Until mutate_form_model grows a dedicated
     * {@code add_table} op, fail fast with an actionable hint pointing the
     * agent at direct .form XML editing.
     */
    private void rejectTableAsAddGroupType(
            Map<String, Object> operation,
            Map<String, Object> set,
            String groupName
    ) {
        String rawType = FormGroupTypeIntent.extractRawType(operation, set);
        if (rawType == null) {
            return;
        }
        FormGroupTypeIntent.Verdict verdict = FormGroupTypeIntent.classify(rawType);
        if (verdict == FormGroupTypeIntent.Verdict.TABLE_NOT_A_GROUP) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    FormGroupTypeIntent.tableNotAGroupMessage(rawType, groupName),
                    false);
        }
    }

    /**
     * Pre-flight reject {@code set_item} attempting to flip an existing
     * item's {@code type} field to {@code Table}.  The fallback path used
     * to bubble up as {@code "Unsupported value type for field type: TABLE"}
     * — technically correct but uninformative.  Mirror the wording used by
     * {@code add_group} so the agent learns the same constraint from both
     * entry points: Table is a different EMF class, you cannot flip
     * xsi:type via set_item.
     */
    private void rejectTableAsSetItemType(
            Map<String, Object> operation,
            Map<String, Object> set,
            FormItem item
    ) {
        String rawType = FormGroupTypeIntent.extractRawType(operation, set);
        if (rawType == null) {
            return;
        }
        FormGroupTypeIntent.Verdict verdict = FormGroupTypeIntent.classify(rawType);
        if (verdict == FormGroupTypeIntent.Verdict.TABLE_NOT_A_GROUP) {
            Object itemId = item == null ? null : Integer.valueOf(item.getId());
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    FormGroupTypeIntent.tableNotChangeableViaSetItemMessage(rawType, itemId),
                    false);
        }
    }

    private Map<String, Object> stripMapKeysIgnoreCase(Map<String, Object> source, String... keysToRemove) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        Set<String> normalizedKeys = new HashSet<>();
        for (String key : keysToRemove) {
            if (key != null && !key.isBlank()) {
                normalizedKeys.add(normalizeToken(key));
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            String key = entry.getKey();
            if (key == null || normalizedKeys.contains(normalizeToken(key))) {
                continue;
            }
            result.put(key, entry.getValue());
        }
        return result;
    }

    private int safeItemId(Object item) {
        Integer id = BmObjectHelper.safeId(item);
        return id != null ? id.intValue() : 0;
    }

    private void applyDefaultVisibility(EObject target, Map<String, Object> set) {
        if (!(target instanceof Visible visible)) {
            return;
        }
        boolean hasVisibleOverride = hasNormalizedKey(set, "visible"); //$NON-NLS-1$
        boolean hasEnabledOverride = hasNormalizedKey(set, "enabled"); //$NON-NLS-1$
        if (!hasVisibleOverride) {
            visible.setVisible(true);
        }
        if (!hasEnabledOverride) {
            visible.setEnabled(true);
        }
    }

    private boolean hasNormalizedKey(Map<String, Object> map, String expected) {
        if (map == null || map.isEmpty()) {
            return false;
        }
        for (String key : map.keySet()) {
            if (key == null || key.isBlank()) {
                continue;
            }
            if (expected.equals(normalizeToken(key))) {
                return true;
            }
        }
        return false;
    }

    private void ensureFormGroupExtInfo(FormGroup group) {
        if (group == null) {
            return;
        }
        ManagedFormGroupType type = group.getType();
        if (type == null) {
            type = ManagedFormGroupType.USUAL_GROUP;
            group.setType(type);
        }
        ManagedFormGroupType normalizedType = switch (type) {
            case USUAL_GROUP, BUTTON_GROUP, COLUMN_GROUP, POPUP, PAGE, PAGES, COMMAND_BAR, AUTO_COMMAND_BAR -> type;
            default -> ManagedFormGroupType.USUAL_GROUP;
        };
        if (normalizedType != type) {
            group.setType(normalizedType);
        }
        GroupExtInfo extInfo = group.getExtInfo();
        switch (normalizedType) {
            case USUAL_GROUP -> {
                UsualGroupExtInfo usual = extInfo instanceof UsualGroupExtInfo
                        ? (UsualGroupExtInfo) extInfo
                        : FormFactory.eINSTANCE.createUsualGroupExtInfo();
                if (extInfo == null || !(extInfo instanceof UsualGroupExtInfo)) {
                    group.setExtInfo(usual);
                }
                if (usual.getRepresentation() == null) {
                    usual.setRepresentation(UsualGroupRepresentation.AUTO);
                }
            }
            case BUTTON_GROUP -> {
                if (!(extInfo instanceof ButtonGroupExtInfo)) {
                    group.setExtInfo(FormFactory.eINSTANCE.createButtonGroupExtInfo());
                }
            }
            case COLUMN_GROUP -> {
                if (!(extInfo instanceof ColumnGroupExtInfo)) {
                    group.setExtInfo(FormFactory.eINSTANCE.createColumnGroupExtInfo());
                }
            }
            case POPUP -> {
                if (!(extInfo instanceof PopupGroupExtInfo)) {
                    group.setExtInfo(FormFactory.eINSTANCE.createPopupGroupExtInfo());
                }
            }
            case PAGE -> {
                if (!(extInfo instanceof PageGroupExtInfo)) {
                    group.setExtInfo(FormFactory.eINSTANCE.createPageGroupExtInfo());
                }
            }
            case PAGES -> {
                if (!(extInfo instanceof PagesGroupExtInfo)) {
                    group.setExtInfo(FormFactory.eINSTANCE.createPagesGroupExtInfo());
                }
            }
            case COMMAND_BAR, AUTO_COMMAND_BAR -> {
                if (!(extInfo instanceof CommandBarExtInfo)) {
                    group.setExtInfo(FormFactory.eINSTANCE.createCommandBarExtInfo());
                }
            }
            default -> {
                if (extInfo == null) {
                    UsualGroupExtInfo usual = FormFactory.eINSTANCE.createUsualGroupExtInfo();
                    usual.setRepresentation(UsualGroupRepresentation.AUTO);
                    group.setExtInfo(usual);
                }
            }
        }
    }

    /**
     * Ensures the field carries a {@link FieldExtInfo} so that ext-info properties
     * (multiLine, passwordMode, extendedEdit, wrap, …) can be resolved on it.
     * Mirrors {@link #ensureFormGroupExtInfo}. Keeps an existing ext-info only when it already
     * matches the field type; otherwise recreates it so field-type changes do not leave stale
     * type-specific data behind.
     */
    private FieldExtInfo ensureFormFieldExtInfo(FormField field) {
        if (field == null) {
            return null;
        }
        FieldExtInfo existing = field.getExtInfo();
        ManagedFormFieldType type = field.getType();
        FieldExtInfo created = switch (type == null ? ManagedFormFieldType.INPUT_FIELD : type) {
            case LABEL_FIELD -> FormFactory.eINSTANCE.createLabelFieldExtInfo();
            case CHECK_BOX_FIELD -> FormFactory.eINSTANCE.createCheckBoxFieldExtInfo();
            case RADIO_BUTTON_FIELD -> FormFactory.eINSTANCE.createRadioButtonsFieldExtInfo();
            case PICTURE_FIELD -> FormFactory.eINSTANCE.createImageFieldExtInfo();
            case HTML_DOCUMENT_FIELD -> FormFactory.eINSTANCE.createHtmlFieldExtInfo();
            case TEXT_DOCUMENT_FIELD -> FormFactory.eINSTANCE.createTextDocFieldExtInfo();
            case SPREADSHEET_DOCUMENT_FIELD -> FormFactory.eINSTANCE.createSpreadSheetDocFieldExtInfo();
            case CHART_FIELD -> FormFactory.eINSTANCE.createChartFieldExtInfo();
            case GANTT_CHART_FIELD -> FormFactory.eINSTANCE.createGanttChartFieldExtInfo();
            case PROGRESS_BAR_FIELD -> FormFactory.eINSTANCE.createProgressBarFieldExtInfo();
            case TRACK_BAR_FIELD -> FormFactory.eINSTANCE.createTrackBarFieldExtInfo();
            case CALENDAR_FIELD -> FormFactory.eINSTANCE.createCalendarFieldExtInfo();
            case PERIOD_FIELD -> FormFactory.eINSTANCE.createPeriodFieldExtInfo();
            case FORMATTED_DOCUMENT_FIELD -> FormFactory.eINSTANCE.createFormattedDocFieldExtInfo();
            case PDF_DOCUMENT_FIELD -> FormFactory.eINSTANCE.createPDFDocumentFieldExtInfo();
            case PLANNER_FIELD -> FormFactory.eINSTANCE.createPlannerFieldExtInfo();
            case DENDROGRAM_FIELD -> FormFactory.eINSTANCE.createDendrogramFieldExtInfo();
            case GEOGRAPHICAL_SCHEMA_FIELD -> FormFactory.eINSTANCE.createGeographicalMapFieldExtInfo();
            case GRAPHICAL_SCHEMA_FIELD -> FormFactory.eINSTANCE.createFlowchartFieldExtInfo();
            default -> FormFactory.eINSTANCE.createInputFieldExtInfo();
        };
        if (existing != null && existing.getClass() == created.getClass()) {
            return existing;
        }
        created = nativeCreation.createForm(created.eClass(),field);
        FormFieldGeometry.preserveExplicitSize(existing, created);
        field.setExtInfo(created);
        return created;
    }

    private FormItemContainer resolveTargetContainer(Form formModel, Map<String, Object> operation) {
        // Accept parent_item_id (canonical) or parent_id/parentId (common LLM hallucination aliases)
        Integer parentItemId = asOptionalInteger(getMapValueIgnoreCase(operation, "parent_item_id"), "parent_item_id"); //$NON-NLS-1$ //$NON-NLS-2$
        if (parentItemId == null) {
            parentItemId = asOptionalInteger(getMapValueIgnoreCase(operation, "parent_id"), "parent_id"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (parentItemId == null) {
            parentItemId = asOptionalInteger(getMapValueIgnoreCase(operation, "parentId"), "parentId"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        // Accept parent_item_name (canonical) or parent (common LLM hallucination alias)
        String parentItemName = asString(getMapValueIgnoreCase(operation, "parent_item_name")); //$NON-NLS-1$
        if (parentItemName == null) {
            parentItemName = asString(getMapValueIgnoreCase(operation, "parent")); //$NON-NLS-1$
        }
        if (parentItemId == null && parentItemName == null) {
            return formModel;
        }
        FormItem parentItem = findFormItem(formModel, parentItemId, parentItemName);
        if (!(parentItem instanceof FormItemContainer container)) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "Target parent item is not a container: id=" + parentItemId + ", name=" + parentItemName, false); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return container;
    }

    /**
     * Resolves the parent container for add_button. If no parent is specified,
     * automatically finds the top-level COMMAND_BAR group instead of defaulting
     * to the form root (which would create a standalone button outside any bar).
     */
    private FormItemContainer resolveButtonParentContainer(Form formModel, Map<String, Object> operation) {
        // Check if parent is explicitly specified
        Integer parentItemId = asOptionalInteger(getMapValueIgnoreCase(operation, "parent_item_id"), "parent_item_id"); //$NON-NLS-1$ //$NON-NLS-2$
        if (parentItemId == null) {
            parentItemId = asOptionalInteger(getMapValueIgnoreCase(operation, "parent_id"), "parent_id"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (parentItemId == null) {
            parentItemId = asOptionalInteger(getMapValueIgnoreCase(operation, "parentId"), "parentId"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        String parentItemName = asString(getMapValueIgnoreCase(operation, "parent_item_name")); //$NON-NLS-1$
        if (parentItemName == null) {
            parentItemName = asString(getMapValueIgnoreCase(operation, "parent")); //$NON-NLS-1$
        }
        if (parentItemId != null || parentItemName != null) {
            return resolveTargetContainer(formModel, operation);
        }
        // No parent specified — find the top-level COMMAND_BAR automatically
        FormGroup commandBar = findTopLevelCommandBar(formModel);
        if (commandBar != null) {
            return commandBar;
        }
        // Fallback to form root
        return formModel;
    }

    /**
     * Finds the first top-level COMMAND_BAR or AUTO_COMMAND_BAR group in the form.
     */
    private FormGroup findTopLevelCommandBar(FormItemContainer container) {
        if (container == null) {
            return null;
        }
        for (FormItem item : container.getItems()) {
            if (item instanceof FormGroup group
                    && (group.getType() == ManagedFormGroupType.COMMAND_BAR
                            || group.getType() == ManagedFormGroupType.AUTO_COMMAND_BAR)) {
                return group;
            }
        }
        return null;
    }

    private FormItem resolveRequiredItem(Form formModel, Map<String, Object> operation) {
        // Accept item_id (canonical) or id (common LLM hallucination alias)
        Integer itemId = asOptionalInteger(getMapValueIgnoreCase(operation, "item_id"), "item_id"); //$NON-NLS-1$ //$NON-NLS-2$
        if (itemId == null) {
            itemId = asOptionalInteger(getMapValueIgnoreCase(operation, "id"), "id"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        String itemName = asString(getMapValueIgnoreCase(operation, "item_name")); //$NON-NLS-1$
        if (itemName == null) {
            itemName = asString(getMapValueIgnoreCase(operation, "name")); //$NON-NLS-1$
        }
        if (itemId == null && itemName == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "Operation requires item_id or item_name", false); //$NON-NLS-1$
        }
        FormItem item = findFormItem(formModel, itemId, itemName);
        if (item == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.METADATA_NOT_FOUND,
                    "Form item not found: id=" + itemId + ", name=" + itemName, false); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return item;
    }

    private FormItem findFormItem(FormItemContainer container, Integer id, String name) {
        if (container == null) {
            return null;
        }
        for (FormItem item : formItems(container)) {
            if (item == null) {
                continue;
            }
            if (id != null && item.getId() == id.intValue()) {
                return item;
            }
            if (name != null && ((Object) item) instanceof NamedElement namedElement
                    && name.equalsIgnoreCase(namedElement.getName())) {
                return item;
            }
            if (item instanceof FormItemContainer nestedContainer) {
                FormItem nested = findFormItem(nestedContainer, id, name);
                if (nested != null) {
                    return nested;
                }
            }
        }
        return null;
    }

    private FormItemContainer findParentContainer(FormItemContainer container, FormItem target) {
        if (container == null || target == null) {
            return null;
        }
        for (FormItem item : container.getItems()) {
            if (item == target) {
                return container;
            }
            if (item instanceof FormItemContainer nestedContainer) {
                FormItemContainer nestedParent = findParentContainer(nestedContainer, target);
                if (nestedParent != null) {
                    return nestedParent;
                }
            }
        }
        AutoCommandBar bar = autoCommandBar(container);
        return bar == null ? null : findParentContainer(bar, target);
    }

    private static AutoCommandBar autoCommandBar(FormItemContainer container) {
        return container instanceof CommandBarHolder holder ? holder.getAutoCommandBar() : null;
    }

    private static List<FormItem> formItems(FormItemContainer container) {
        AutoCommandBar bar = autoCommandBar(container);
        if (bar == null || container.getItems().contains(bar)) {
            return container.getItems();
        }
        // EDT stores the automatic bar in a separate containment feature on the form or table.
        List<FormItem> items = new ArrayList<>(container.getItems());
        items.add(bar);
        return items;
    }

    private void insertItemIntoContainer(FormItemContainer container, FormItem item, Integer index) {
        if (container == null || item == null) {
            return;
        }
        if (index == null || index.intValue() < 0 || index.intValue() > container.getItems().size()) {
            container.getItems().add(item);
            return;
        }
        container.getItems().add(index.intValue(), item);
    }

    private int nextFormItemId(FormItemContainer container) {
        int maxId = 0;
        for (FormItem item : formItems(container)) {
            if (item == null) {
                continue;
            }
            maxId = Math.max(maxId, item.getId());
            if (item instanceof FormItemContainer nestedContainer) {
                maxId = Math.max(maxId, nextFormItemId(nestedContainer));
            }
        }
        return maxId + 1;
    }

    private void applyFormChoices(Form form, FormItem item, Map<String, Object> set,
            Configuration configuration) {
        boolean hasParameters = set.keySet().stream().anyMatch("choiceParameters"::equalsIgnoreCase); //$NON-NLS-1$
        boolean hasLinks = set.keySet().stream().anyMatch("choiceParameterLinks"::equalsIgnoreCase); //$NON-NLS-1$
        if (!hasParameters && !hasLinks) {
            return;
        }
        if (!(item instanceof FormField field)
                || !(field.getExtInfo() instanceof com._1c.g5.v8.dt.form.model.InputFieldExtInfo input)) {
            throw new MetadataOperationException(MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "Choice settings require a form input field", false); //$NON-NLS-1$
        }
        if (isAdoptedTarget(form)) {
            throw new MetadataOperationException(MetadataOperationCode.UNSUPPORTED_IN_EXTENSION,
                    "Choice settings require a form owned by the project", false); //$NON-NLS-1$
        }
        if (hasParameters) {
            var replacement = ChoiceParameters.parameters(getMapValueIgnoreCase(set, "choiceParameters"), //$NON-NLS-1$
                    address -> resolveFillValueReference(configuration, address), true);
            input.getChoiceParameters().clear();
            input.getChoiceParameters().addAll(replacement);
        }
        if (hasLinks) {
            Object patch = getMapValueIgnoreCase(set, "choiceParameterLinks"); //$NON-NLS-1$
            IDataSourceInfoAssociationService paths = patch instanceof List<?> list && !list.isEmpty()
                    ? formDataSourceService()
                    : null;
            var replacement = ChoiceParameters.formLinks(patch, path -> {
                var info = paths.findPropertyInfo(form, path);
                return info == null ? null
                        : info.getDataPath(com._1c.g5.v8.dt.metadata.mdclass.ScriptVariant.ENGLISH);
            });
            input.getChoiceParameterLinks().clear();
            input.getChoiceParameterLinks().addAll(replacement);
        }
    }

    private IDataSourceInfoAssociationService formDataSourceService() {
        try {
            Object injector = resolveFormInjector(requireBundle(FORM_BUNDLE_ID));
            return (IDataSourceInfoAssociationService) resolveInjectorService(injector,
                    IDataSourceInfoAssociationService.class);
        } catch (ReflectiveOperationException e) {
            throw new MetadataOperationException(MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                    "EDT form DataPath resolution is unavailable", false, e); //$NON-NLS-1$
        }
    }

    private void applyFormPropertySet(EObject target, Map<String, Object> set) {
        applyFormPropertySet(target, set, null, null);
    }

    private void applyFormPropertySet(EObject target, Map<String, Object> set, Form form,
            Configuration configuration) {
        boolean changeFieldType = target instanceof FormField && hasMapKeyIgnoreCase(set, "type"); //$NON-NLS-1$
        if (changeFieldType) {
            // The field type selects the ExtInfo class that owns properties such as width and stretch.
            applySimpleFeatureValue(target, "type", getMapValueIgnoreCase(set, "type")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        for (Map.Entry<String, Object> entry : set.entrySet()) {
            String key = entry.getKey();
            if (key == null || key.isBlank() || (changeFieldType && "type".equalsIgnoreCase(key))) { //$NON-NLS-1$
                continue;
            }
            Object value = entry.getValue();
            String normalized = normalizeToken(key);
            if (form != null && value instanceof Map<?, ?> descriptor && descriptor.containsKey("paletteColor")) { //$NON-NLS-1$
                applyFormPaletteColor(target, key, descriptor, form, configuration);
                continue;
            }
            if ("title".equals(normalized) && target instanceof Titled titled) { //$NON-NLS-1$
                Map<String, String> before = copyTitleMap(titled);
                applyTitleValue(titled, value);
                if (!before.equals(copyTitleMap(titled))) {
                    markAdoptedFormPropertyChanged(target, "title"); //$NON-NLS-1$
                }
                continue;
            }
            if ("action".equalsIgnoreCase(key) && target instanceof FormCommand command) { //$NON-NLS-1$
                assignFormCommandAction(command, FormCommandUpdate.handlerName(value));
                continue;
            }
            if ("name".equals(normalized) && target instanceof NamedElement namedElement) { //$NON-NLS-1$
                String name = asString(value);
                if (!MetadataNameValidator.isValidName(name)) {
                    throw new MetadataOperationException(
                            MetadataOperationCode.INVALID_METADATA_NAME,
                            "Invalid form item name: " + name, false); //$NON-NLS-1$
                }
                namedElement.setName(name);
                continue;
            }
            if ("attributes".equals(normalized) && target instanceof Form formModel) { //$NON-NLS-1$
                applyFormAttributesPatch(formModel, value);
                continue;
            }
            if ("reportresult".equals(normalized) && target instanceof Form reportForm) { //$NON-NLS-1$
                applyReportResult(reportForm, value);
                continue;
            }
            if ("uservisible".equals(normalized) && target instanceof Visible visible) { //$NON-NLS-1$
                applyUserVisibleValue(visible, value, key);
                continue;
            }
            if ("visible".equals(normalized) && target instanceof Visible visible) { //$NON-NLS-1$
                visible.setVisible(asBoolean(value));
                continue;
            }
            if ("enabled".equals(normalized) && target instanceof Visible visible) { //$NON-NLS-1$
                visible.setEnabled(asBoolean(value));
                continue;
            }
            if (("readonly".equals(normalized) || "readonlyfield".equals(normalized)) //$NON-NLS-1$ //$NON-NLS-2$
                    && target instanceof FormField field) {
                field.setReadOnly(asBoolean(value));
                continue;
            }
            if (("datapath".equals(normalized) || "fielddatapath".equals(normalized)) //$NON-NLS-1$ //$NON-NLS-2$
                    && target instanceof FormField field) {
                applyDataPath(field, value);
                continue;
            }
            if ("titledatapath".equals(normalized) && target instanceof FormGroup group) { //$NON-NLS-1$
                applyGroupTitleDataPath(form, group, value);
                continue;
            }
            if ("excludedcommands".equals(normalized) && (target instanceof Form || target instanceof Table)
                    && target instanceof FormStandardCommandSource source) { //$NON-NLS-1$
                replaceExcludedCommands(source, value);
                continue;
            }
            applySimpleFeatureValue(target, key, value);
        }
    }

    private void checkFormPaletteColorPlatform(IProject project, List<Map<String, Object>> operations) {
        if (operations == null) {
            return;
        }
        for (Map<String, Object> operation : operations) {
            for (Object value : extractOperationSet(operation).values()) {
                if (value instanceof Map<?, ?> descriptor && descriptor.get("paletteColor") != null) { //$NON-NLS-1$
                    requirePaletteColorPlatform(project);
                    return;
                }
            }
        }
    }

    private void requirePaletteColorPlatform(IProject project) {
        var edtProject = gateway.getV8ProjectManager().getProject(project);
        Version version = edtProject == null ? null : edtProject.getVersion();
        if (version == null) {
            throw new MetadataOperationException(MetadataOperationCode.PROJECT_NOT_READY,
                    "Cannot determine the EDT project platform version for palette colors", true); //$NON-NLS-1$
        }
        if (version.isLessThan(Version.V8_5_1)) {
            throw new MetadataOperationException(MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    "Palette colors require 1C:Enterprise 8.5.1 or later. EDT project platform: " + version, false); //$NON-NLS-1$
        }
    }

    private void applyFormPaletteColor(EObject target, String key, Map<?, ?> descriptor, Form form,
            Configuration configuration) {
        if (isAdoptedTarget(form)) {
            throw new MetadataOperationException(MetadataOperationCode.UNSUPPORTED_IN_EXTENSION,
                    "Palette color changes require a form owned by the project", false); //$NON-NLS-1$
        }

        EObject propertyOwner = target;
        EStructuralFeature feature = resolveStructuralFeatureIgnoreCase(target, key);
        if (feature == null && target instanceof FormField field) {
            propertyOwner = ensureFormFieldExtInfo(field);
            feature = resolveStructuralFeatureIgnoreCase(propertyOwner, key);
        } else if (feature == null && target instanceof FormGroup group && group.getExtInfo() != null) {
            propertyOwner = group.getExtInfo();
            feature = resolveStructuralFeatureIgnoreCase(propertyOwner, key);
        }
        if (!(feature instanceof EReference reference) || reference.isMany() || !reference.isChangeable()
                || !McorePackage.Literals.COLOR.isSuperTypeOf(reference.getEReferenceType())
                || !reference.getEReferenceType().isSuperTypeOf(McorePackage.Literals.COLOR_REF)) {
            throw new MetadataOperationException(MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "Palette reference requires a color property: " + key, false); //$NON-NLS-1$
        }

        Object address = descriptor.get("paletteColor"); //$NON-NLS-1$
        if (descriptor.size() != 1 || address != null && (!(address instanceof String fqn) || fqn.isBlank())) {
            throw new MetadataOperationException(MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    "Expected {paletteColor: \"PaletteColor.Name\"} or {paletteColor: null}", false); //$NON-NLS-1$
        }
        if (address == null) {
            propertyOwner.eUnset(reference);
            return;
        }
        MdObject object = resolveByFqn(configuration, ((String) address).trim());
        if (!(object instanceof com._1c.g5.v8.dt.metadata.mdclass.PaletteColor metadata)) {
            throw new MetadataOperationException(MetadataOperationCode.METADATA_NOT_FOUND,
                    "Palette color not found in the form project: " + address, false); //$NON-NLS-1$
        }
        if (!(metadata.getAppearanceItem() instanceof PaletteColor palette) || palette.eIsProxy()) {
            throw new MetadataOperationException(MetadataOperationCode.PROJECT_NOT_READY,
                    "EDT has not resolved the palette color appearance item: " + address, true); //$NON-NLS-1$
        }

        ColorRef value = McoreFactory.eINSTANCE.createColorRef();
        value.setColor(palette);
        propertyOwner.eSet(reference, value);
    }

    void collectFormAppearanceProperties(EObject target, Map<String, Object> properties) {
        if (target == null) {
            return;
        }
        for (EReference reference : target.eClass().getEAllReferences()) {
            if (reference.isMany() || reference.isDerived() || reference.isTransient() || reference.isVolatile()) {
                continue;
            }
            if (McorePackage.Literals.COLOR.isSuperTypeOf(reference.getEReferenceType())
                    && target.eGet(reference) instanceof ColorRef value
                    && value.getColor() instanceof PaletteColor palette && !palette.eIsProxy()
                    && palette.getName() != null && !palette.getName().isBlank()) {
                properties.put(reference.getName(), Map.of("paletteColor", "PaletteColor." + palette.getName())); //$NON-NLS-1$ //$NON-NLS-2$
            } else if (isFormFontReference(reference) && target.eGet(reference) instanceof FontDef font) {
                properties.put(reference.getName(), Map.of("faceName", Objects.toString(font.getFaceName(), ""),
                        "height", font.getHeight(), "bold", font.isBold(), "italic", font.isItalic(),
                        "underline", font.isUnderline(), "strikeout", font.isStrikeout(), "scale", font.getScale()));
            }
        }
    }

    private void applyTitleValue(Titled titled, Object value) {
        if (titled == null || value == null) {
            return;
        }
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) {
                    continue;
                }
                String language = String.valueOf(entry.getKey()).trim();
                String title = String.valueOf(entry.getValue());
                if (!language.isBlank() && !title.isBlank()) {
                    titled.getTitle().put(language, title);
                }
            }
            return;
        }
        String title = asString(value);
        if (title != null && !title.isBlank()) {
            titled.getTitle().put(RU_LANGUAGE, title);
        }
    }

    private void markAdoptedFormPropertyChanged(EObject target, String property) {
        FormVisualEntity entity = formVisualOwner(target);
        if (!(entity instanceof ExtensionAdoptedProperty adopted)) {
            return;
        }
        if (entity instanceof Form root ? !isAdoptedTarget(root) : !Boolean.TRUE.equals(adopted.getAdopted())) {
            return;
        }
        // The extension tracks overrides on the owning visual entity, including properties of its extInfo.
        entity.getUserChangedProperties().put(property, Boolean.TRUE);
        adopted.setUnchanged(Boolean.FALSE);
    }

    private static FormVisualEntity formVisualOwner(EObject target) {
        return target instanceof FormVisualEntity visual ? visual
                : target.eContainer() instanceof FormVisualEntity parent ? parent : null;
    }

    private void applyDataPath(FormField field, Object value) {
        if (field == null || value == null) {
            return;
        }
        field.setDataPath(toDataPath(value, "data_path")); //$NON-NLS-1$
    }

    static void applyReportResult(Form form, Object value) {
        EObject owner = form.getMdForm() == null ? null : form.getMdForm().eContainer();
        if (!(form.getExtInfo() instanceof ReportFormExtInfo) && !(owner instanceof Report)
                && !(owner instanceof ExternalReport)) {
            throw new MetadataOperationException(MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "reportResult requires a report form", false); //$NON-NLS-1$
        }
        if (!(value instanceof String name)) {
            throw new MetadataOperationException(MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    "reportResult expects a form attribute name, or an empty string to clear", false); //$NON-NLS-1$
        }
        FormAttribute attribute = null;
        if (!name.isBlank()) {
            attribute = form.getAttributes().stream().filter(item -> name.equalsIgnoreCase(item.getName()))
                    .findFirst().orElseThrow(() -> new MetadataOperationException(
                            MetadataOperationCode.INVALID_PROPERTY_VALUE,
                            "Report result attribute not found: " + name, false)); //$NON-NLS-1$
            if (attribute.getValueType() == null || attribute.getValueType().getTypes().stream()
                    .map(TypeItem::getName).noneMatch(type -> "SpreadsheetDocument".equalsIgnoreCase(type) //$NON-NLS-1$
                            || "ТабличныйДокумент".equalsIgnoreCase(type))) { //$NON-NLS-1$
                throw new MetadataOperationException(MetadataOperationCode.INVALID_PROPERTY_VALUE,
                        "Report result attribute requires type SpreadsheetDocument: " + name, false); //$NON-NLS-1$
            }
        }
        ReportFormExtInfo info = form.getExtInfo() instanceof ReportFormExtInfo existing
                ? existing : FormFactory.eINSTANCE.createReportFormExtInfo();
        info.setReportResult(attribute);
        if (info != form.getExtInfo()) {
            form.setExtInfo(info);
        }
    }

    private void applyGroupTitleDataPath(Form form, FormGroup group, Object value) {
        ensureFormGroupExtInfo(group);
        GroupExtInfo extInfo = group.getExtInfo();
        if (!(extInfo instanceof PageGroupExtInfo) && !(extInfo instanceof UsualGroupExtInfo)) {
            throw new MetadataOperationException(MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "titleDataPath requires a page or an ordinary group", false); //$NON-NLS-1$
        }
        boolean clear = value == null || value instanceof String text && text.isBlank()
                || value instanceof List<?> list && list.isEmpty();
        DataPath path = clear ? null : toDataPath(value, "titleDataPath"); //$NON-NLS-1$
        if (path != null && (form == null || formDataSourceService().findPropertyInfo(form, path) == null)) {
            throw new MetadataOperationException(MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    "Unknown form data path for titleDataPath: " + dataPathToString(path), false); //$NON-NLS-1$
        }
        AbstractDataPath previous = extInfo instanceof PageGroupExtInfo page
                ? page.getTitleDataPath() : ((UsualGroupExtInfo) extInfo).getTitleDataPath();
        if (Objects.equals(previous == null ? List.of() : previous.getSegments(),
                path == null ? List.of() : path.getSegments())) {
            return;
        }
        if (path != null && Boolean.TRUE.equals(group.getAdopted())) {
            String attributeName = path.getSegments().get(0);
            boolean inheritedAttribute = form.getAttributes().stream().anyMatch(attribute ->
                    attributeName.equalsIgnoreCase(attribute.getName()) && attribute.getAdopted() != null);
            if (inheritedAttribute) {
                throw new MetadataOperationException(MetadataOperationCode.UNSUPPORTED_IN_EXTENSION,
                        "EDT discards titleDataPath from an inherited group to an inherited attribute on reopen. " //$NON-NLS-1$
                                + "Bind to an attribute owned by the extension: " + attributeName, false); //$NON-NLS-1$
            }
        }
        if (extInfo instanceof PageGroupExtInfo page) {
            page.setTitleDataPath(path);
        } else {
            ((UsualGroupExtInfo) extInfo).setTitleDataPath(path);
        }
        markAdoptedFormPropertyChanged(group, "titleDataPath"); //$NON-NLS-1$
    }

    static void replaceExcludedCommands(FormStandardCommandSource source, Object value) {
        List<?> entries = value == null ? List.of() : value instanceof List<?> list ? list : List.of(value);
        List<FormStandardCommand> available = source.getCommands();
        Set<FormStandardCommand> selected = new HashSet<>();
        for (Object entry : entries) {
            if (!(entry instanceof String names)) {
                throw new MetadataOperationException(MetadataOperationCode.INVALID_PROPERTY_VALUE,
                        "excludedCommands expects standard command names", false); //$NON-NLS-1$
            }
            for (String token : names.split("[,;]")) { //$NON-NLS-1$
                String name = token.trim();
                if (!name.isEmpty()) {
                    FormStandardCommand command = available.stream()
                            .filter(item -> name.equalsIgnoreCase(item.getName()) || name.equalsIgnoreCase(item.getNameRu()))
                            .findFirst().orElseThrow(() -> new MetadataOperationException(
                                    MetadataOperationCode.INVALID_PROPERTY_VALUE,
                                    "Unknown standard command '" + name + "' for excludedCommands. Available: " //$NON-NLS-1$
                                            + available.stream().map(FormStandardCommand::getName).toList(), false));
                    selected.add(command);
                }
            }
        }
        List<FormStandardCommand> ordered = available.stream().filter(selected::contains).toList();
        source.getExcludedCommands().clear();
        source.getExcludedCommands().addAll(ordered);
    }

    private void applyUserVisibleValue(Visible visible, Object value, String fieldName) {
        if (visible == null) {
            return;
        }
        if (value == null) {
            visible.setUserVisible(null);
            return;
        }
        Boolean common = parseBoolean(value);
        if (common == null && value instanceof Map<?, ?> map) {
            common = firstParsedBoolean(
                    getMapValueIgnoreCase(map, "common"), //$NON-NLS-1$
                    getMapValueIgnoreCase(map, "value"), //$NON-NLS-1$
                    getMapValueIgnoreCase(map, "visible"), //$NON-NLS-1$
                    getMapValueIgnoreCase(map, "enabled")); //$NON-NLS-1$
        }
        if (common == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    "Expected boolean/common map for " + fieldName + ": " + value, false); //$NON-NLS-1$ //$NON-NLS-2$
        }
        AdjustableBoolean adjusted = MdClassFactory.eINSTANCE.createAdjustableBoolean();
        adjusted.setCommon(common.booleanValue());
        adjusted.getFor().clear();
        visible.setUserVisible(adjusted);
    }

    private void applyFormAttributesPatch(Form formModel, Object value) {
        List<Map<String, Object>> patches = normalizeAttributePatches(value);
        if (patches.isEmpty()) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "attributes patch must contain at least one attribute descriptor", false); //$NON-NLS-1$
        }
        for (Map<String, Object> patch : patches) {
            FormAttribute attribute = resolveRequiredFormAttribute(formModel, patch);
            applyFormAttributePatch(attribute, patch);
        }
    }

    private List<Map<String, Object>> normalizeAttributePatches(Object value) {
        if (value == null) {
            return List.of();
        }
        List<Map<String, Object>> patches = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object entry : list) {
                Map<String, Object> mapEntry = asMap(entry);
                if (!mapEntry.isEmpty()) {
                    patches.add(new LinkedHashMap<>(mapEntry));
                }
            }
            return patches;
        }
        Map<String, Object> asMapValue = asMap(value);
        if (asMapValue.isEmpty()) {
            return patches;
        }
        if (hasMapKeyIgnoreCase(asMapValue, "name") //$NON-NLS-1$
                || hasMapKeyIgnoreCase(asMapValue, "id") //$NON-NLS-1$
                || hasMapKeyIgnoreCase(asMapValue, "set") //$NON-NLS-1$
                || hasMapKeyIgnoreCase(asMapValue, "properties")) { //$NON-NLS-1$
            patches.add(new LinkedHashMap<>(asMapValue));
            return patches;
        }
        for (Map.Entry<String, Object> entry : asMapValue.entrySet()) {
            if (entry.getKey() == null || entry.getKey().isBlank()) {
                continue;
            }
            Map<String, Object> patch = new LinkedHashMap<>(asMap(entry.getValue()));
            patch.putIfAbsent("name", entry.getKey()); //$NON-NLS-1$
            patches.add(patch);
        }
        return patches;
    }

    private FormAttribute resolveRequiredFormAttribute(Form formModel, Map<String, Object> patch) {
        Object idValue = getMapValueIgnoreCase(patch, "id"); //$NON-NLS-1$
        if (idValue == null) {
            idValue = getMapValueIgnoreCase(patch, "attribute_id"); //$NON-NLS-1$
        }
        if (idValue == null) {
            idValue = getMapValueIgnoreCase(patch, "attributeId"); //$NON-NLS-1$
        }
        Integer id = asOptionalInteger(idValue, "attribute.id"); //$NON-NLS-1$
        String name = asString(getMapValueIgnoreCase(patch, "name")); //$NON-NLS-1$
        if (name == null) {
            name = asString(getMapValueIgnoreCase(patch, "attribute_name")); //$NON-NLS-1$
        }
        if (name == null) {
            name = asString(getMapValueIgnoreCase(patch, "attribute")); //$NON-NLS-1$
        }
        if (id == null && name == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "Attribute patch requires id or name", false); //$NON-NLS-1$
        }
        for (FormAttribute attribute : formModel.getAttributes()) {
            if (attribute == null) {
                continue;
            }
            if (id != null && attribute.getId() == id.intValue()) {
                return attribute;
            }
            if (name != null && attribute.getName() != null && name.equalsIgnoreCase(attribute.getName())) {
                return attribute;
            }
        }
        throw new MetadataOperationException(
                MetadataOperationCode.METADATA_NOT_FOUND,
                formAttributeNotFoundMessage(id, name, FORM_ATTRIBUTE_NOT_FOUND_RECOVERY), false);
    }

    private static String formAttributeNotFoundMessage(Integer id, String name, String recovery) {
        return "Form attribute not found: id=" + id + ", name=" + name + ". " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + recovery;
    }

    private void applyFormAttributePatch(FormAttribute attribute, Map<String, Object> patch) {
        Map<String, Object> set = extractOperationSet(patch);
        if (set.isEmpty()) {
            set = new LinkedHashMap<>(patch);
            set.remove("name"); //$NON-NLS-1$
            set.remove("id"); //$NON-NLS-1$
            removeMapValueIgnoreCase(set, "attribute", "attribute_name", "attribute_id", "attributeId"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        } else {
            set = new LinkedHashMap<>(set);
        }

        Object useAlways = removeMapValueIgnoreCase(
                set,
                "useAlways", //$NON-NLS-1$
                "use_always", //$NON-NLS-1$
                "notDefaultUseAlwaysAttributes"); //$NON-NLS-1$
        if (useAlways != null || hasMapKeyIgnoreCase(patch, "useAlways") || hasMapKeyIgnoreCase(patch, "use_always")) { //$NON-NLS-1$ //$NON-NLS-2$
            applyUseAlwaysAttributes(attribute, useAlways);
        }

        Object dynamicDataRead = removeMapValueIgnoreCase(set, "dynamicDataRead", "dynamic_data_read"); //$NON-NLS-1$ //$NON-NLS-2$
        if (dynamicDataRead != null || hasMapKeyIgnoreCase(patch, "dynamicDataRead") || hasMapKeyIgnoreCase(patch, "dynamic_data_read")) { //$NON-NLS-1$ //$NON-NLS-2$
            if (!(attribute.getExtInfo() instanceof DynamicListExtInfo extInfo)) {
                throw new MetadataOperationException(
                        MetadataOperationCode.INVALID_METADATA_CHANGE,
                        "dynamicDataRead is supported only for attributes with DynamicListExtInfo", false); //$NON-NLS-1$
            }
            Boolean parsed = parseBoolean(dynamicDataRead);
            if (parsed == null) {
                throw new MetadataOperationException(
                        MetadataOperationCode.INVALID_PROPERTY_VALUE,
                        "dynamicDataRead expects boolean value", false); //$NON-NLS-1$
            }
            extInfo.setDynamicDataRead(parsed.booleanValue());
        }

        Object extInfoPatch = removeMapValueIgnoreCase(set, "extInfo", "ext_info"); //$NON-NLS-1$ //$NON-NLS-2$
        Map<String, Object> extInfoSet = asMap(extInfoPatch);
        if (!extInfoSet.isEmpty()) {
            if (attribute.getExtInfo() == null) {
                throw new MetadataOperationException(
                        MetadataOperationCode.INVALID_METADATA_CHANGE,
                        "Attribute extInfo is not initialized for patch", false); //$NON-NLS-1$
            }
            applyFormPropertySet(attribute.getExtInfo(), extInfoSet);
        }

        if (!set.isEmpty()) {
            applyFormPropertySet(attribute, set);
        }
    }

    private void applyUseAlwaysAttributes(FormAttribute attribute, Object value) {
        if (attribute == null) {
            return;
        }
        List<Object> pathValues = new ArrayList<>();
        if (value instanceof List<?> list) {
            pathValues.addAll(list);
        } else if (value instanceof Map<?, ?> map) {
            Object paths = pickFirst(asMap(map), "paths", "attributes", "useAlways", "use_always"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            if (paths instanceof List<?> listPaths) {
                pathValues.addAll(listPaths);
            } else if (paths != null) {
                pathValues.add(paths);
            }
            Object columns = getMapValueIgnoreCase(map, "columns"); //$NON-NLS-1$
            if (columns instanceof List<?> columnList) {
                for (Object column : columnList) {
                    Map<String, Object> columnPatch = asMap(column);
                    if (columnPatch.isEmpty()) {
                        if (column != null) {
                            pathValues.add(column);
                        }
                        continue;
                    }
                    Boolean useAlways = firstParsedBoolean(
                            getMapValueIgnoreCase(columnPatch, "useAlways"), //$NON-NLS-1$
                            getMapValueIgnoreCase(columnPatch, "use_always"), //$NON-NLS-1$
                            getMapValueIgnoreCase(columnPatch, "value")); //$NON-NLS-1$
                    if (Boolean.FALSE.equals(useAlways)) {
                        continue;
                    }
                    Object pathCarrier = pickFirst(
                            columnPatch,
                            "path", "data_path", "name", "column", "attribute"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
                    if (pathCarrier != null) {
                        pathValues.add(pathCarrier);
                    }
                }
            }
        } else if (value != null) {
            pathValues.add(value);
        }

        attribute.getNotDefaultUseAlwaysAttributes().clear();
        for (Object pathValue : pathValues) {
            if (pathValue == null) {
                continue;
            }
            attribute.getNotDefaultUseAlwaysAttributes().add(toDataPath(pathValue, "useAlways")); //$NON-NLS-1$
        }
    }

    private FormAttributeRecipeStats applyFormAttributeRecipe(
            Form formModel,
            List<Map<String, Object>> attributes,
            FormRecipeMode mode,
            IBmPlatformTransaction transaction,
            Map<String, TypeItem> preResolvedTypes,
            Configuration txConfiguration
    ) {
        FormAttributeRecipeStats stats = new FormAttributeRecipeStats();
        if (formModel == null || attributes == null || attributes.isEmpty()) {
            return stats;
        }

        Map<Integer, FormAttribute> byId = new HashMap<>();
        Map<String, FormAttribute> byName = new HashMap<>();
        for (FormAttribute attribute : formModel.getAttributes()) {
            if (attribute == null) {
                continue;
            }
            byId.put(attribute.getId(), attribute);
            String name = attribute.getName();
            if (name != null && !name.isBlank()) {
                byName.put(normalizeToken(name), attribute);
            }
        }

        for (Map<String, Object> descriptor : attributes) {
            if (descriptor == null || descriptor.isEmpty()) {
                continue;
            }
            String action = resolveFormAttributeAction(descriptor);
            Integer id = asOptionalInteger(
                    getMapValueIgnoreCase(descriptor, "id"), "attribute.id"); //$NON-NLS-1$ //$NON-NLS-2$
            if (id == null) {
                id = asOptionalInteger(
                        getMapValueIgnoreCase(descriptor, "attribute_id"), "attribute.id"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            String name = asString(getMapValueIgnoreCase(descriptor, "name")); //$NON-NLS-1$
            if (name == null) {
                name = asString(getMapValueIgnoreCase(descriptor, "attribute_name")); //$NON-NLS-1$
            }
            if (name == null) {
                name = asString(getMapValueIgnoreCase(descriptor, "attribute")); //$NON-NLS-1$
            }

            FormAttribute existing = null;
            if (id != null) {
                existing = byId.get(id);
            }
            if (existing == null && name != null) {
                existing = byName.get(normalizeToken(name));
            }

            if ("remove".equals(action)) { //$NON-NLS-1$
                if (existing != null) {
                    formModel.getAttributes().remove(existing);
                    stats.removed++;
                    byId.remove(existing.getId());
                    if (existing.getName() != null) {
                        byName.remove(normalizeToken(existing.getName()));
                    }
                }
                continue;
            }

            boolean isCreate = "create".equals(action); //$NON-NLS-1$
            boolean isUpdate = "update".equals(action); //$NON-NLS-1$

            if (existing == null) {
                if (mode == FormRecipeMode.UPDATE || isUpdate) {
                    String recovery = mode == FormRecipeMode.UPDATE
                            ? "Recipe mode=update requires an existing attribute. Verify form_fqn and the attribute " //$NON-NLS-1$
                                    + "with inspect_form_layout. To add it, use mode=upsert with action=create or upsert." //$NON-NLS-1$
                            : FORM_ATTRIBUTE_NOT_FOUND_RECOVERY;
                    throw new MetadataOperationException(
                            MetadataOperationCode.METADATA_NOT_FOUND,
                            formAttributeNotFoundMessage(id, name, recovery), false);
                }
                if (!MetadataNameValidator.isValidName(name)) {
                    throw new MetadataOperationException(
                            MetadataOperationCode.INVALID_METADATA_NAME,
                            "Invalid form attribute name: " + name, false); //$NON-NLS-1$
                }
                FormAttribute created = nativeCreation.createForm(FormPackage.Literals.FORM_ATTRIBUTE,formModel);
                created.setId(nextFormAttributeId(formModel));
                created.setName(name);
                // Attach the attribute to the form (and thus the project resource) BEFORE resolving
                // its type: TypeProviderService requires the context object to be contained in the
                // project to compute the available types, otherwise it raises
                // "Object must be contained in project".
                formModel.getAttributes().add(created);
                FormAttributePatch patch = normalizeFormAttributePatch(descriptor);
                if (patch.typeValue != null) {
                    applyFormAttributeType(created, patch.typeValue, transaction, preResolvedTypes, txConfiguration);
                }
                applyFormAttributePatch(created, patch.patch);
                applyFormAttributeColumns(formModel, created, patch.columns, transaction, preResolvedTypes, txConfiguration);
                stats.created++;
                byId.put(created.getId(), created);
                if (created.getName() != null) {
                    byName.put(normalizeToken(created.getName()), created);
                }
                continue;
            }

            if (isCreate) {
                throw new MetadataOperationException(
                        MetadataOperationCode.METADATA_ALREADY_EXISTS,
                        "Form attribute already exists: " + existing.getName(), false); //$NON-NLS-1$
            }
            FormAttributePatch patch = normalizeFormAttributePatch(descriptor);
            if (patch.typeValue != null) {
                applyFormAttributeType(existing, patch.typeValue, transaction, preResolvedTypes, txConfiguration);
            }
            applyFormAttributePatch(existing, patch.patch);
            applyFormAttributeColumns(formModel, existing, patch.columns, transaction, preResolvedTypes, txConfiguration);
            stats.updated++;
        }

        return stats;
    }

    private String resolveFormAttributeAction(Map<String, Object> descriptor) {
        String action = asString(getMapValueIgnoreCase(descriptor, "action")); //$NON-NLS-1$
        if (action == null) {
            action = asString(getMapValueIgnoreCase(descriptor, "op")); //$NON-NLS-1$
        }
        if (action == null) {
            action = asString(getMapValueIgnoreCase(descriptor, "mode")); //$NON-NLS-1$
        }
        Boolean remove = parseBoolean(getMapValueIgnoreCase(descriptor, "remove")); //$NON-NLS-1$
        if (remove != null && remove.booleanValue()) {
            return "remove"; //$NON-NLS-1$
        }
        if (action == null) {
            return "upsert"; //$NON-NLS-1$
        }
        String normalized = normalizeToken(action);
        return switch (normalized) {
            case "add", "create", "new" -> "create"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "update", "set", "patch", "modify" -> "update"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            case "upsert", "ensure", "apply", "merge" -> "upsert"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            case "remove", "delete", "drop" -> "remove"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            default -> throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "Unsupported form attribute action: " + action, false); //$NON-NLS-1$
        };
    }

    private FormAttributePatch normalizeFormAttributePatch(Map<String, Object> descriptor) {
        Map<String, Object> patch = descriptor == null ? new LinkedHashMap<>() : new LinkedHashMap<>(descriptor);
        removeMapValueIgnoreCase(patch, "action", "op", "mode", "remove"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

        Map<String, Object> set = new LinkedHashMap<>(asMap(patch.get("set"))); //$NON-NLS-1$
        Map<String, Object> props = new LinkedHashMap<>(asMap(patch.get("properties"))); //$NON-NLS-1$

        Object typeValue = removeMapValueIgnoreCase(patch, "type", "field_type", "fieldType"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        Object setType = removeMapValueIgnoreCase(set, "type", "field_type", "fieldType"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        Object propsType = removeMapValueIgnoreCase(props, "type", "field_type", "fieldType"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        if (typeValue == null) {
            typeValue = setType != null ? setType : propsType;
        }

        Object columnsValue = removeMapValueIgnoreCase(
                patch, "columns", "column", "value_table_columns", "table_columns"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        Object setColumns = removeMapValueIgnoreCase(
                set, "columns", "column", "value_table_columns", "table_columns"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        Object propsColumns = removeMapValueIgnoreCase(
                props, "columns", "column", "value_table_columns", "table_columns"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        if (columnsValue == null) {
            columnsValue = setColumns != null ? setColumns : propsColumns;
        }

        if (!set.isEmpty()) {
            patch.put("set", set); //$NON-NLS-1$
        } else {
            patch.remove("set"); //$NON-NLS-1$
        }
        if (!props.isEmpty()) {
            patch.put("properties", props); //$NON-NLS-1$
        } else {
            patch.remove("properties"); //$NON-NLS-1$
        }
        return new FormAttributePatch(patch, typeValue, asListOfMaps(columnsValue));
    }

    /**
     * Applies the requested value type to a form attribute or form attribute column. The requested
     * type may be composite: 1C allows several types on one attribute, and rebuilding a composite
     * type from a single component silently narrows it (a data-losing update, not a missing
     * feature). Composite input accepts a list, a type description with a types list, or the
     * pipe separator used by the platform type chooser.
     */
    private void applyFormAttributeType(
            AbstractFormAttribute attribute,
            Object typeValue,
            IBmPlatformTransaction transaction,
            Map<String, TypeItem> preResolvedTypes,
            Configuration txConfiguration
    ) {
        if (attribute == null || typeValue == null) {
            return;
        }
        List<Object> requestedTypes = splitCompositeTypeValue(typeValue);
        if (requestedTypes.isEmpty()) {
            return;
        }
        TypeDescription typeDesc = McoreFactory.eINSTANCE.createTypeDescription();
        TypeDescription existingType = extractTypeDescriptionFromEObject(attribute);
        for (Object requestedType : requestedTypes) {
            appendFormAttributeType(attribute, requestedType, typeDesc, existingType,
                    transaction, preResolvedTypes, txConfiguration);
        }
        setTypeDescriptionOnEObject(attribute, typeDesc);
    }

    /**
     * Splits a requested type into its components. A scalar type yields exactly one element, so the
     * behaviour for non-composite input is unchanged.
     */
    private List<Object> splitCompositeTypeValue(Object typeValue) {
        if (typeValue == null) {
            return List.of();
        }
        List<Object> parts = new ArrayList<>();
        if (typeValue instanceof Map<?, ?> map && getMapValueIgnoreCase(map, "type") == null) { //$NON-NLS-1$
            Object types = getMapValueIgnoreCase(map, "types"); //$NON-NLS-1$
            if (types != null) {
                List<Object> components = splitCompositeTypeValue(types);
                if (map.size() == 1) {
                    return components;
                }
                for (Object component : components) {
                    Map<String, Object> description = new LinkedHashMap<>(asMap(typeValue));
                    removeMapValueIgnoreCase(description, "types"); //$NON-NLS-1$
                    description.put("type", component); //$NON-NLS-1$
                    parts.add(description);
                }
                return parts;
            }
        }
        if (typeValue instanceof List<?> list) {
            for (Object item : list) {
                parts.addAll(splitCompositeTypeValue(item));
            }
            return parts;
        }
        if (typeValue instanceof String text) {
            for (String piece : text.split("\\|")) { //$NON-NLS-1$
                String trimmed = piece.trim();
                if (!trimmed.isEmpty()) {
                    parts.add(trimmed);
                }
            }
            return parts;
        }
        parts.add(typeValue);
        return parts;
    }

    /** Resolves one component of a (possibly composite) type and appends it to {@code typeDesc}. */
    private void appendFormAttributeType(
            AbstractFormAttribute attribute,
            Object typeValue,
            TypeDescription typeDesc,
            TypeDescription existingType,
            IBmPlatformTransaction transaction,
            Map<String, TypeItem> preResolvedTypes,
            Configuration txConfiguration
    ) {
        validateFormAttributeType(typeValue);
        TypeSpec typeSpec = normalizeTypeSpec(typeValue);
        String typeQuery = typeSpec.typeQuery();
        TypeItem candidate = lookupPreResolvedTypeItem(preResolvedTypes, typeQuery);
        TypeItem txTypeItem = null;
        if (candidate != null) {
            try {
                txTypeItem = transaction.toTransactionObject(candidate);
            } catch (RuntimeException e) {
                LOG.debug("applyFormAttributeType: toTransactionObject failed for type=%s: %s", //$NON-NLS-1$
                        typeQuery,
                        e.getMessage());
            }
        }
        if (txTypeItem == null) {
            txTypeItem = resolveTypeItemInCurrentNamespace(transaction, attribute, typeSpec, candidate);
        }
        if (txTypeItem == null) {
            txTypeItem = resolveTypeItemInCandidateNamespace(transaction, candidate, typeSpec);
        }
        if (txTypeItem == null) {
            txTypeItem = resolveExternalTypeItemCandidate(transaction, candidate, typeSpec);
        }
        if (txTypeItem == null && txConfiguration != null && isSimpleTypeSpec(typeSpec, candidate)) {
            TypeItem simple = resolveSimpleTypeItemFromConfiguration(txConfiguration, typeSpec.typeQuery());
            if (simple != null) {
                try {
                    txTypeItem = transaction.toTransactionObject(simple);
                } catch (RuntimeException e) {
                    LOG.debug("applyFormAttributeType: simple toTransactionObject failed for type=%s: %s", //$NON-NLS-1$
                            typeQuery,
                            e.getMessage());
                }
                if (txTypeItem == null) {
                    txTypeItem = simple;
                }
            }
        }
        if (txTypeItem == null) {
            // Last resort: resolve from the set EDT reports as available for this form-attribute
            // context (TypeProviderService — the form Type Chooser engine). This is the authoritative
            // list of valid form-attribute types and covers form-valid platform value types
            // (ValueTable/ValueTree/Picture/Color/...) that the metadata lookups above cannot find.
            txTypeItem = resolveFormAttributeTypeViaProvider(attribute, typeSpec, transaction);
        }
        if (txTypeItem == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    "Type value cannot be resolved for form attribute: " + typeQuery //$NON-NLS-1$
                            + ". " + FORM_ATTRIBUTE_TYPE_RECOVERY, false); //$NON-NLS-1$
        }

        typeDesc.getTypes().add(txTypeItem);

        TypeItem resolvedForName = candidate != null ? candidate : txTypeItem;
        String typeName = resolveTypeNameForQualifiers(resolvedForName, typeSpec);
        if (isNumberType(typeName)) {
            NumberQualifiers nq = McoreFactory.eINSTANCE.createNumberQualifiers();
            Integer precision = typeSpec.numberPrecision();
            Integer scale = typeSpec.numberScale();
            Boolean nonNegative = typeSpec.numberNonNegative();
            NumberQualifiers existing = existingType == null ? null : existingType.getNumberQualifiers();
            nq.setPrecision(firstPositive(precision, existing == null ? null : existing.getPrecision(), 15));
            nq.setScale(firstNonNegative(scale, existing == null ? null : existing.getScale(), 2));
            nq.setNonNegative(nonNegative != null
                    ? nonNegative.booleanValue()
                    : (existing != null && existing.isNonNegative()));
            typeDesc.setNumberQualifiers(nq);
        } else if (isStringType(typeName)) {
            StringQualifiers sq = McoreFactory.eINSTANCE.createStringQualifiers();
            Integer length = typeSpec.stringLength();
            Boolean fixed = typeSpec.stringFixed();
            StringQualifiers existing = existingType == null ? null : existingType.getStringQualifiers();
            sq.setLength(resolveStringLength(length, existing, 150));
            sq.setFixed(fixed != null
                    ? fixed.booleanValue()
                    : (existing != null && existing.isFixed()));
            typeDesc.setStringQualifiers(sq);
        } else if (isDateType(typeName)) {
            DateQualifiers dq = McoreFactory.eINSTANCE.createDateQualifiers();
            DateFractions fractions = typeSpec.dateFractions();
            DateQualifiers existing = existingType == null ? null : existingType.getDateQualifiers();
            dq.setDateFractions(fractions != null
                    ? fractions
                    : (existing != null && existing.getDateFractions() != null
                            ? existing.getDateFractions()
                            : DateFractions.DATE_TIME));
            typeDesc.setDateQualifiers(dq);
        }
    }

    /**
     * Resolves a form-attribute value type from the set EDT reports as available for this exact
     * context, using {@code TypeProviderService} (the engine behind the form Type Chooser dialog).
     * This is the authoritative set of valid form-attribute types — primitives, references and
     * form-valid platform value types (ValueTable, ValueTree, Picture, Color, Font, ValueList, ...).
     * Returns {@code null} when the requested type is not an available form type, so the caller
     * fails with its standard message (which is correct: EDT itself does not offer that type for a
     * form attribute).
     */
    private TypeItem resolveFormAttributeTypeViaProvider(
            AbstractFormAttribute attribute,
            TypeSpec typeSpec,
            IBmPlatformTransaction transaction
    ) {
        if (attribute == null || typeSpec == null) {
            return null;
        }
        Set<String> queries = expandTypeQueries(typeSpec.typeQuery());
        if (queries.isEmpty()) {
            return null;
        }
        EStructuralFeature valueTypeFeature = resolveStructuralFeatureIgnoreCase(attribute, "valueType"); //$NON-NLS-1$
        if (!(valueTypeFeature instanceof EReference valueTypeReference)) {
            return null;
        }
        TypeDescriptionInfoWithTypeInfo info;
        try {
            info = TypeProviderService.INSTANCE.getTypeDescriptionInfoWithTypeInfo(attribute, valueTypeReference, null);
        } catch (RuntimeException e) {
            LOG.debug("resolveFormAttributeTypeViaProvider: provider failed for type=%s: %s", //$NON-NLS-1$
                    typeSpec.typeQuery(), e.getMessage());
            return null;
        }
        if (info == null || info.getTypeInfos() == null) {
            return null;
        }
        for (TypeInfo typeInfo : info.getTypeInfos()) {
            if (typeInfo == null || typeInfo.getType() == null || !matchesTypeInfo(typeInfo, queries)) {
                continue;
            }
            TypeItem type = typeInfo.getType();
            try {
                TypeItem txType = transaction.toTransactionObject(type);
                if (txType != null) {
                    return txType;
                }
            } catch (RuntimeException e) {
                LOG.debug("resolveFormAttributeTypeViaProvider: toTransactionObject failed for type=%s: %s", //$NON-NLS-1$
                        typeSpec.typeQuery(), e.getMessage());
            }
            return type;
        }
        LOG.debug("resolveFormAttributeTypeViaProvider: '%s' is not an available form-attribute type", //$NON-NLS-1$
                typeSpec.typeQuery());
        return null;
    }

    private void validateFormAttributeType(Object typeValue) {
        if (typeValue instanceof List<?> list) {
            for (Object item : list) {
                validateFormAttributeType(item);
            }
            return;
        }
        String typeQuery = normalizeTypeLookupQuery(typeValue);
        if (typeQuery == null || typeQuery.isBlank()) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    "Type query is empty or invalid: " + typeValue, false); //$NON-NLS-1$
        }
        String normalized = normalizeTypeRootToken(typeQuery);
        for (String forbidden : FORBIDDEN_FORM_ATTRIBUTE_TYPE_PREFIXES) {
            if (normalized.startsWith(forbidden)) {
                throw new MetadataOperationException(
                        MetadataOperationCode.INVALID_PROPERTY_VALUE,
                        "Form attribute type is not supported: " + typeQuery
                                + ". Use FixedArray/FixedMap or a supported scalar type. " //$NON-NLS-1$
                                + FORM_ATTRIBUTE_TYPE_RECOVERY, false);
            }
        }
    }

    private String normalizeTypeRootToken(String value) {
        if (value == null) {
            return ""; //$NON-NLS-1$
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        int cut = normalized.indexOf('(');
        if (cut > 0) {
            normalized = normalized.substring(0, cut);
        }
        cut = normalized.indexOf('.');
        if (cut > 0) {
            normalized = normalized.substring(0, cut);
        }
        return normalized;
    }

    private void setTypeDescriptionOnEObject(EObject target, TypeDescription typeDesc) {
        if (target == null || typeDesc == null) {
            return;
        }
        if (target instanceof AbstractFormAttribute formAttribute) {
            formAttribute.setValueType(typeDesc);
            return;
        }
        EStructuralFeature typeFeature = resolveStructuralFeatureIgnoreCase(target, "type"); //$NON-NLS-1$
        if (typeFeature == null) {
            typeFeature = resolveStructuralFeatureIgnoreCase(target, "typeDescription"); //$NON-NLS-1$
        }
        if (!(typeFeature instanceof EReference reference) || !reference.isContainment()) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "Form attribute does not support type updates: " + target.eClass().getName(), false); //$NON-NLS-1$
        }
        target.eSet(typeFeature, typeDesc);
    }

    private int nextFormAttributeId(Form formModel) {
        int maxId = 0;
        if (formModel != null) {
            for (FormAttribute attribute : formModel.getAttributes()) {
                if (attribute != null) {
                    maxId = Math.max(maxId, attribute.getId());
                }
            }
        }
        return maxId + 1;
    }

    /**
     * Creates, updates or removes columns of a composite form attribute (ValueTable/ValueTree). Each column
     * is a {@link FormAttributeColumn} with its own name and value type, resolved through the same
     * type pipeline as a scalar attribute. Columns are matched/upserted by name.
     */
    private void applyFormAttributeColumns(
            Form formModel,
            FormAttribute attribute,
            List<Map<String, Object>> columns,
            IBmPlatformTransaction transaction,
            Map<String, TypeItem> preResolvedTypes,
            Configuration txConfiguration
    ) {
        if (attribute == null || columns == null || columns.isEmpty()) {
            return;
        }
        Map<String, FormAttributeColumn> existingByName = new HashMap<>();
        for (FormAttributeColumn column : attribute.getColumns()) {
            if (column != null && column.getName() != null && !column.getName().isBlank()) {
                existingByName.put(normalizeToken(column.getName()), column);
            }
        }
        int nextId = nextFormElementId(formModel);
        for (Map<String, Object> descriptor : columns) {
            if (descriptor == null || descriptor.isEmpty()) {
                continue;
            }
            String columnName = asString(getMapValueIgnoreCase(descriptor, "name")); //$NON-NLS-1$
            if (columnName == null) {
                columnName = asString(getMapValueIgnoreCase(descriptor, "column")); //$NON-NLS-1$
            }
            String action = normalizeToken(asString(getMapValueIgnoreCase(descriptor, "action"))); //$NON-NLS-1$
            FormAttributeColumn column = existingByName.get(normalizeToken(columnName));
            if ("remove".equals(action) || "delete".equals(action) || "drop".equals(action)) { //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                if (column != null) {
                    attribute.getColumns().remove(column);
                    existingByName.remove(normalizeToken(column.getName()));
                }
                continue;
            }
            if (column == null) {
                if (!MetadataNameValidator.isValidName(columnName)) {
                    throw new MetadataOperationException(
                            MetadataOperationCode.INVALID_METADATA_NAME,
                            "Invalid form attribute column name: " + columnName, false); //$NON-NLS-1$
                }
                column = FormFactory.eINSTANCE.createFormAttributeColumn();
                column.setId(nextId++);
                column.setName(columnName);
                attribute.getColumns().add(column);
                existingByName.put(normalizeToken(columnName), column);
            }
            Object columnType = getFormAttributeColumnType(descriptor);
            if (columnType != null) {
                applyFormAttributeType(column, columnType, transaction, preResolvedTypes, txConfiguration);
            }
        }
    }

    private Object getFormAttributeColumnType(Map<String, Object> descriptor) {
        return firstNonNull(
                getMapValueIgnoreCase(descriptor, "type"), //$NON-NLS-1$
                getMapValueIgnoreCase(descriptor, "field_type"), //$NON-NLS-1$
                getMapValueIgnoreCase(descriptor, "fieldType")); //$NON-NLS-1$
    }

    /**
     * Next free numeric id across the form attribute tree (attributes and their columns), so newly
     * created columns do not collide with existing attribute/column ids.
     */
    private int nextFormElementId(Form formModel) {
        int maxId = 0;
        if (formModel != null) {
            for (FormAttribute attribute : formModel.getAttributes()) {
                if (attribute == null) {
                    continue;
                }
                maxId = Math.max(maxId, attribute.getId());
                for (FormAttributeColumn column : attribute.getColumns()) {
                    if (column != null) {
                        maxId = Math.max(maxId, column.getId());
                    }
                }
            }
        }
        return maxId + 1;
    }

    private Set<String> collectFormAttributeTypeStrings(List<Map<String, Object>> attributes) {
        if (attributes == null || attributes.isEmpty()) {
            return Set.of();
        }
        Set<String> typeStrings = new LinkedHashSet<>();
        for (Map<String, Object> descriptor : attributes) {
            if (descriptor == null || descriptor.isEmpty()) {
                continue;
            }
            FormAttributePatch patch = normalizeFormAttributePatch(descriptor);
            for (Object component : splitCompositeTypeValue(patch.typeValue)) {
                collectTypeLookupQueries(component, typeStrings);
            }
            for (Map<String, Object> column : patch.columns) {
                for (Object component : splitCompositeTypeValue(getFormAttributeColumnType(column))) {
                    collectTypeLookupQueries(component, typeStrings);
                }
            }
        }
        return typeStrings;
    }

    private DataPath toDataPath(Object value, String fieldName) {
        List<String> segments = toDataPathSegments(value, fieldName);
        if (segments.isEmpty()) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    fieldName + " must contain at least one segment", false); //$NON-NLS-1$
        }
        DataPath dataPath = FormFactory.eINSTANCE.createDataPath();
        dataPath.getSegments().addAll(segments);
        return dataPath;
    }

    private List<String> toDataPathSegments(Object value, String fieldName) {
        List<String> segments = new ArrayList<>();
        if (value instanceof AbstractDataPath dataPath) {
            segments.addAll(dataPath.getSegments());
            return segments;
        }
        if (value instanceof List<?> list) {
            for (Object entry : list) {
                if (entry == null) {
                    continue;
                }
                String segment = String.valueOf(entry).trim();
                if (!segment.isBlank()) {
                    segments.add(segment);
                }
            }
            return segments;
        }
        if (value instanceof Map<?, ?> map) {
            Object nestedSegments = pickFirst(asMap(map), "segments", "path", "data_path", "value"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            if (nestedSegments != null && nestedSegments != value) {
                return toDataPathSegments(nestedSegments, fieldName);
            }
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    "Unsupported map format for " + fieldName + ": " + value, false); //$NON-NLS-1$ //$NON-NLS-2$
        }
        String raw = String.valueOf(value).trim();
        if (!raw.isBlank()) {
            for (String token : raw.split("\\.")) { //$NON-NLS-1$
                String segment = token.trim();
                if (!segment.isBlank()) {
                    segments.add(segment);
                }
            }
        }
        return segments;
    }

    private Object removeMapValueIgnoreCase(Map<String, Object> map, String... keys) {
        if (map == null || map.isEmpty() || keys == null || keys.length == 0) {
            return null;
        }
        for (String key : keys) {
            if (key == null || key.isBlank()) {
                continue;
            }
            if (map.containsKey(key)) {
                return map.remove(key);
            }
            String matched = null;
            for (String existingKey : map.keySet()) {
                if (existingKey != null && existingKey.equalsIgnoreCase(key)) {
                    matched = existingKey;
                    break;
                }
            }
            if (matched != null) {
                return map.remove(matched);
            }
        }
        return null;
    }

    /**
     * Early validation of form operation parameters to detect common LLM hallucinations
     * and provide actionable error messages instead of cryptic BM errors.
     */
    private void validateFormOperationParams(Map<String, Object> operation, String rawOp) {
        if (rawOp == null || rawOp.isBlank()) {
            // Check if the model used "action" instead of "op"
            String action = asString(getMapValueIgnoreCase(operation, "action")); //$NON-NLS-1$
            if (action != null && !action.isBlank()) {
                throw new MetadataOperationException(
                        MetadataOperationCode.INVALID_METADATA_CHANGE,
                        "Use \"op\" field instead of \"action\". Example: {\"op\":\"add_field\",...}", false); //$NON-NLS-1$
            }
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "Operation requires \"op\" field. Valid values: add_field, add_table, add_group, add_command, set_command, " //$NON-NLS-1$
                            + "add_button, set_item, remove_item, move_item, set_form_props, " //$NON-NLS-1$
                            + "add_event_handler, set_event_handler, remove_event_handler", false); //$NON-NLS-1$
        }

        // Detect "type":"field" hallucination — model should use op:"add_field"
        String normalized = normalizeToken(rawOp);
        if ("add".equals(normalized)) { //$NON-NLS-1$
            String type = asString(getMapValueIgnoreCase(operation, "type")); //$NON-NLS-1$
            if ("field".equalsIgnoreCase(type)) { //$NON-NLS-1$
                throw new MetadataOperationException(
                        MetadataOperationCode.INVALID_METADATA_CHANGE,
                        "Use {\"op\":\"add_field\"} instead of {\"op\":\"add\",\"type\":\"field\"}. " //$NON-NLS-1$
                                + "Valid field_type values: INPUT_FIELD, LABEL_FIELD. For buttons use {\"op\":\"add_button\"}", false); //$NON-NLS-1$
            }
            if ("group".equalsIgnoreCase(type)) { //$NON-NLS-1$
                throw new MetadataOperationException(
                        MetadataOperationCode.INVALID_METADATA_CHANGE,
                        "Use {\"op\":\"add_group\"} instead of {\"op\":\"add\",\"type\":\"group\"}", false); //$NON-NLS-1$
            }
        }
    }

    /**
     * Checks the effective field type against the table column constraints.
     */
    private void rejectTableIncompatibleFieldType(
            FormItemContainer parentContainer,
            Map<String, Object> properties,
            String fieldName
    ) {
        if (parentContainer == null) {
            return;
        }
        String parentClassName = parentContainer.eClass() != null
                ? parentContainer.eClass().getName()
                : null;
        if (!"Table".equals(parentClassName)) { //$NON-NLS-1$
            return;
        }
        String rawFieldType = asString(getMapValueIgnoreCase(properties, "type")); //$NON-NLS-1$
        if (FormFieldTypeValidator.isIncompatibleWithTableParent(rawFieldType)) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    FormFieldTypeValidator.tableIncompatibleFieldTypeMessage(rawFieldType, fieldName),
                    false);
        }
    }

    /**
     * Builds a concise mutation hint string that is embedded in the inspect_form_layout
     * output. LLMs read this hint before calling mutate_form_model, which dramatically
     * reduces parameter name hallucinations (parent_id vs parent_item_id, etc.).
     */
    private String buildFormMutationHint(String formFqn) {
        return "To mutate this form with mutate_form_model, use: " //$NON-NLS-1$
                + "form_fqn=\"" + formFqn + "\", operations:[{op:\"add_field\", name:\"...\", " //$NON-NLS-1$ //$NON-NLS-2$
                + "parent_item_id:<id from items above>, data_path:\"...\", field_type:\"LABEL_FIELD\"}]. " //$NON-NLS-1$
                + "Parent may be parent_item_id:<id> OR parent_item_name:\"<name>\"; use parent_item_name to target an item " //$NON-NLS-1$
                + "created earlier in this SAME operations batch (e.g. a group from a prior add_group) whose id is not known yet. " //$NON-NLS-1$
                + "For a ValueTable/ValueTree attribute use {op:\"add_table\", name:\"...\", data_path:\"<attr>\"} to auto-generate its columns. " //$NON-NLS-1$
                + "For set_item use item_id:<id> (NOT id). " //$NON-NLS-1$
                + "For move_item use parent_item_id:<id> or parent_item_name:\"<name>\" (NOT parent_id or parent). " //$NON-NLS-1$
                + "For commands: {op:\"add_command\", name:\"CmdName\", action:\"HandlerProc\", title:\"Button Title\"}, " //$NON-NLS-1$
                + "then {op:\"add_button\", name:\"BtnName\", command_name:\"CmdName\"}. With no explicit parent, " //$NON-NLS-1$
                + "the button uses the first top-level command bar group, or the form root if none exists. " //$NON-NLS-1$
                + "To put it in a specific auto command bar, pass that bar's parent_item_name. " //$NON-NLS-1$
                + "For an existing command: {op:\"set_command\", name:\"CmdName\", set:{action:\"ExistingHandler\"}}. " //$NON-NLS-1$
                + "DO NOT create a new CommandBar group — the form already has one. DO NOT use add_group for command bars. " //$NON-NLS-1$
                + "Inside a Table parent, use field_type=\"CHECK_BOX_FIELD\" for an explicit Boolean checkbox column. " //$NON-NLS-1$
                + "RADIO_BUTTON_FIELD, PROGRESS_BAR_FIELD and TRACK_BAR_FIELD are rejected inside tables. " //$NON-NLS-1$
                + "For form-level events: {op:\"add_event_handler\", target:\"form\", event:\"<eventName>\", handler_name:\"...\"}. " //$NON-NLS-1$
                + "For a field/table event: {op:\"add_event_handler\", item_id:<id>, event:\"<eventName>\"} — omit handler_name for a deterministic default. " //$NON-NLS-1$
                + "set_event_handler upserts the same (target,event) pair; remove_event_handler removes it. " //$NON-NLS-1$
                + "Valid ops: add_field, add_table, add_group, add_command, set_command, add_button, set_item, remove_item, move_item, set_form_props, " //$NON-NLS-1$
                + "add_event_handler, set_event_handler, remove_event_handler."; //$NON-NLS-1$
    }

    private Map<String, Object> collectFormRootProperties(
            Form formModel,
            boolean includeProperties,
            boolean includeTitles) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("kind", formModel.eClass().getName()); //$NON-NLS-1$
        result.put("itemsCount", Integer.valueOf(formModel.getItems().size())); //$NON-NLS-1$
        if (includeTitles && ((Object) formModel) instanceof Titled titled) {
            Map<String, String> title = copyTitleMap(titled);
            if (!title.isEmpty()) {
                result.put("title", title); //$NON-NLS-1$
            }
        }
        if (includeProperties) {
            Map<String, Object> properties = collectScalarProperties(formModel, includeTitles);
            if (formModel.getExtInfo() instanceof ReportFormExtInfo report && report.getReportResult() != null) {
                properties.put("reportResult", report.getReportResult().getName()); //$NON-NLS-1$
            }
            result.put("properties", properties); //$NON-NLS-1$
        }
        List<InspectFormLayoutResult.EventHandlerInfo> eventHandlers = collectEventHandlerInfosForTarget(formModel);
        if (!eventHandlers.isEmpty()) {
            result.put("eventHandlers", eventHandlers); //$NON-NLS-1$
        }
        return result;
    }

    /**
     * Surfaces the {@code {event, handlerName, callType}} values already wired on an
     * {@link EventHandlerContainer} (form root or a form item). Read path only,
     * unconditional (not gated by include_properties/include_titles) — INSP-01.
     * Handlers whose {@link EventHandler#getEvent()} is {@code null} are skipped.
     */
    private List<InspectFormLayoutResult.EventHandlerInfo> collectEventHandlerInfos(EventHandlerContainer container) {
        if (container == null || container.getHandlers().isEmpty()) {
            return List.of();
        }
        return container.getHandlers().stream()
                .filter(handler -> handler != null && handler.getEvent() != null)
                .map(handler -> new InspectFormLayoutResult.EventHandlerInfo(
                        handler.getEvent().getName(),
                        handler.getName(),
                        handler instanceof EventHandlerExtension extensionHandler
                                ? extensionHandler.getCallType().getLiteral()
                                : null))
                .toList();
    }

    /** Aggregates handlers from the visual item and its concrete ExtInfo owner. */
    private List<InspectFormLayoutResult.EventHandlerInfo> collectEventHandlerInfosForTarget(
            FormVisualEntity target) {
        List<InspectFormLayoutResult.EventHandlerInfo> result = new ArrayList<>();
        for (EventHandlerContainer owner : eventHandlerTargetResolver.resolveHandlerOwners(target)) {
            result.addAll(collectEventHandlerInfos(owner));
        }
        return result;
    }

    private List<InspectFormLayoutResult.FormItemNode> collectFormItemNodes(
            FormItemContainer container,
            Integer parentId,
            String parentPath,
            int depth,
            InspectFormLayoutRequest request,
            FormInspectState state) {
        List<InspectFormLayoutResult.FormItemNode> result = new ArrayList<>();
        if (container == null) {
            return result;
        }

        int index = 0;
        for (FormItem item : formItems(container)) {
            if (item == null) {
                index++;
                continue;
            }
            if (state.limitReached()) {
                state.markTruncated();
                break;
            }
            state.incrementVisited();

            Boolean visible = asOptionalBoolean(readFeatureValue(item, "visible")); //$NON-NLS-1$
            if (!request.includeInvisible() && Boolean.FALSE.equals(visible)) {
                index++;
                continue;
            }

            String name = ((Object) item) instanceof NamedElement namedElement ? namedElement.getName() : null;
            String safeName = safeForPath(name != null && !name.isBlank() ? name : item.eClass().getName());
            String path = parentPath + "/" + item.getId() + ":" + safeName; //$NON-NLS-1$ //$NON-NLS-2$
            Map<String, String> title = request.includeTitles() && item instanceof Titled titled
                    ? copyTitleMap(titled)
                    : Map.of();
            Boolean enabled = asOptionalBoolean(readFeatureValue(item, "enabled")); //$NON-NLS-1$
            Boolean readOnly = item instanceof FormField
                    ? asOptionalBoolean(readFeatureValue(item, "readOnly")) //$NON-NLS-1$
                    : null;
            String dataPath = item instanceof FormField
                    ? dataPathToString(readFeatureValue(item, "dataPath")) //$NON-NLS-1$
                    : null;
            String fieldType = item instanceof FormField
                    ? stringifyFeatureValue(readFeatureValue(item, "type")) //$NON-NLS-1$
                    : null;
            Map<String, Object> properties = request.includeProperties()
                    ? collectScalarProperties(item, request.includeTitles())
                    : Map.of();
            if (request.includeProperties()) {
                collectFormAppearanceProperties(item, properties);
                if (item instanceof FormField field) {
                    collectFormAppearanceProperties(field.getExtInfo(), properties);
                } else if (item instanceof FormGroup group) {
                    collectFormAppearanceProperties(group.getExtInfo(), properties);
                    collectGroupTitleDataPath(group, properties);
                }
            }
            if (request.includeProperties() && item instanceof FormField field
                    && field.getExtInfo() instanceof com._1c.g5.v8.dt.form.model.InputFieldExtInfo input) {
                properties.put("choiceParameters", ChoiceParameters.describe(input.getChoiceParameters())); //$NON-NLS-1$
                properties.put("choiceParameterLinks", ChoiceParameters.describe(input.getChoiceParameterLinks())); //$NON-NLS-1$
            }

            List<InspectFormLayoutResult.FormItemNode> children = List.of();
            if (item instanceof FormItemContainer nestedContainer) {
                if (depth + 1 <= request.effectiveMaxDepth()) {
                    children = collectFormItemNodes(
                            nestedContainer,
                            Integer.valueOf(item.getId()),
                            path,
                            depth + 1,
                            request,
                            state);
                } else if (!formItems(nestedContainer).isEmpty()) {
                    state.markTruncated();
                }
            }

            // Enrich kind with group type (COMMAND_BAR, USUAL_GROUP, etc.) so LLMs
            // can distinguish the real command bar from regular groups.
            String kind = item.eClass().getName();
            if (item instanceof FormGroup formGroup && formGroup.getType() != null) {
                kind = kind + ":" + formGroup.getType().getName(); //$NON-NLS-1$
            }
            // For buttons, include the command reference in kind
            String commandRef = null;
            if (item instanceof Button buttonItem && buttonItem.getCommandName() != null) {
                Command cmd = buttonItem.getCommandName();
                if (cmd instanceof NamedElement namedCmd) {
                    commandRef = namedCmd.getName();
                }
            }
            List<InspectFormLayoutResult.EventHandlerInfo> eventHandlers =
                    collectEventHandlerInfosForTarget(item);

            result.add(new InspectFormLayoutResult.FormItemNode(
                    item.getId(),
                    parentId,
                    index,
                    path,
                    name,
                    kind,
                    title,
                    visible,
                    enabled,
                    readOnly,
                    dataPath,
                    fieldType,
                    commandRef,
                    eventHandlers,
                    properties,
                    children));
            index++;
        }
        return result;
    }

    private List<InspectFormLayoutResult.FormCommandNode> collectFormCommandNodes(Form formModel) {
        List<InspectFormLayoutResult.FormCommandNode> result = new ArrayList<>();
        if (formModel == null) {
            return result;
        }
        for (FormCommand cmd : formModel.getFormCommands()) {
            if (cmd == null) {
                continue;
            }
            String actionName = null;
            if (cmd.getAction() instanceof FormCommandHandlerContainer container
                    && container.getHandler() != null) {
                actionName = container.getHandler().getName();
            }
            result.add(new InspectFormLayoutResult.FormCommandNode(
                    cmd.getId(),
                    cmd.getName(),
                    copyTitleMap(cmd),
                    actionName));
        }
        return result;
    }

    private void collectGroupTitleDataPath(FormGroup group, Map<String, Object> properties) {
        GroupExtInfo extInfo = group.getExtInfo();
        AbstractDataPath path = extInfo instanceof PageGroupExtInfo page ? page.getTitleDataPath()
                : extInfo instanceof UsualGroupExtInfo usual ? usual.getTitleDataPath() : null;
        if (path != null && !path.getSegments().isEmpty()) {
            properties.put("titleDataPath", String.join(".", path.getSegments())); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    Map<String, Object> collectScalarProperties(EObject object, boolean includeTitles) {
        if (object == null || object.eClass() == null) {
            return Map.of();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        for (EStructuralFeature feature : object.eClass().getEAllStructuralFeatures()) {
            if (feature == null || feature.isDerived() || feature.isTransient() || feature.isVolatile()) {
                continue;
            }
            if (!includeTitles && "title".equalsIgnoreCase(feature.getName())) { //$NON-NLS-1$
                continue;
            }
            if (feature instanceof EReference reference && reference.isContainment()) {
                if (includeTitles && "toolTip".equals(feature.getName()) //$NON-NLS-1$
                        && object.eGet(feature) instanceof EMap<?, ?> translations && !translations.isEmpty()) {
                    result.put(feature.getName(), simplifyFeatureValue(translations));
                }
                continue;
            }
            Object value = object.eGet(feature);
            if (value == null) {
                continue;
            }
            Object simplified = simplifyFeatureValue(value);
            if (simplified != null) {
                result.put(feature.getName(), simplified);
            }
        }
        return result;
    }

    private Object simplifyFeatureValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Enum<?> enumValue) {
            return enumValue.name();
        }
        if (value instanceof DataPath dataPath) {
            return dataPathToString(dataPath);
        }
        if (value instanceof EMap<?, ?> eMap) {
            Map<String, String> mapped = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : eMap.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    mapped.put(String.valueOf(entry.getKey()), String.valueOf(entry.getValue()));
                }
            }
            return mapped;
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, String> mapped = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    mapped.put(String.valueOf(entry.getKey()), String.valueOf(entry.getValue()));
                }
            }
            return mapped;
        }
        if (value instanceof Collection<?> collection) {
            List<String> mapped = new ArrayList<>();
            for (Object item : collection) {
                if (item == null) {
                    continue;
                }
                mapped.add(stringifyFeatureValue(item));
            }
            return mapped;
        }
        if (value instanceof EObject eObject) {
            EStructuralFeature nameFeature = resolveStructuralFeatureIgnoreCase(eObject, "name"); //$NON-NLS-1$
            if (nameFeature != null) {
                Object name = eObject.eGet(nameFeature);
                if (name != null && !String.valueOf(name).isBlank()) {
                    return String.valueOf(name);
                }
            }
            return eObject.eClass().getName();
        }
        return value;
    }

    private String stringifyFeatureValue(Object value) {
        if (value == null) {
            return null;
        }
        Object simplified = simplifyFeatureValue(value);
        if (simplified == null) {
            return null;
        }
        if (simplified instanceof Collection<?> || simplified instanceof Map<?, ?>) {
            return String.valueOf(simplified);
        }
        return String.valueOf(simplified);
    }

    private Object readFeatureValue(EObject object, String featureName) {
        EStructuralFeature feature = resolveStructuralFeatureIgnoreCase(object, featureName);
        if (feature == null) {
            return null;
        }
        return object.eGet(feature);
    }

    private Map<String, String> copyTitleMap(Titled titled) {
        if (titled == null || titled.getTitle() == null || titled.getTitle().isEmpty()) {
            return Map.of();
        }
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : titled.getTitle().entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null && !entry.getValue().isBlank()) {
                result.put(entry.getKey(), entry.getValue());
            }
        }
        return result;
    }

    private String dataPathToString(Object dataPathValue) {
        if (dataPathValue == null) {
            return null;
        }
        if (dataPathValue instanceof DataPath dataPath) {
            if (dataPath.getSegments().isEmpty()) {
                return null;
            }
            return String.join(".", dataPath.getSegments()); //$NON-NLS-1$
        }
        if (dataPathValue instanceof EObject eObject) {
            Object segments = readFeatureValue(eObject, "segments"); //$NON-NLS-1$
            if (segments instanceof Collection<?> collection && !collection.isEmpty()) {
                List<String> values = new ArrayList<>();
                for (Object segment : collection) {
                    if (segment != null) {
                        values.add(String.valueOf(segment));
                    }
                }
                if (!values.isEmpty()) {
                    return String.join(".", values); //$NON-NLS-1$
                }
            }
        }
        return String.valueOf(dataPathValue);
    }

    private String safeForPath(String value) {
        if (value == null || value.isBlank()) {
            return "item"; //$NON-NLS-1$
        }
        return value.replace('/', '_').replace('\\', '_').replace(':', '_');
    }

    private Boolean asOptionalBoolean(Object value) {
        if (value instanceof Boolean bool) {
            return Boolean.valueOf(bool.booleanValue());
        }
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        if (text.isEmpty()) {
            return null;
        }
        if ("true".equalsIgnoreCase(text) || "false".equalsIgnoreCase(text)) { //$NON-NLS-1$ //$NON-NLS-2$
            return Boolean.valueOf(Boolean.parseBoolean(text));
        }
        return null;
    }

    private void applySimpleFeatureValue(EObject target, String fieldName, Object value) {
        EStructuralFeature feature = resolveStructuralFeatureIgnoreCase(target, fieldName);
        if (feature == null) {
            if (target instanceof FormField formField) {
                FieldExtInfo fieldExtInfo = ensureFormFieldExtInfo(formField);
                if (fieldExtInfo != null
                        && resolveStructuralFeatureIgnoreCase(fieldExtInfo, fieldName) != null) {
                    applySimpleFeatureValue(fieldExtInfo, fieldName, value);
                    return;
                }
            }
            if (target instanceof FormGroup group && group.getExtInfo() != null
                    && resolveStructuralFeatureIgnoreCase(group.getExtInfo(), fieldName) != null) {
                applySimpleFeatureValue(group.getExtInfo(), fieldName, value);
                return;
            }
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "Unknown form property: " + fieldName, false); //$NON-NLS-1$
        }
        if (feature instanceof EReference reference) {
            if (isFormFontReference(reference)) {
                if (value == null) {
                    restoreFormFont(target, reference);
                    return;
                }
                FontDef font = parseFormFont(value);
                if (!EcoreUtil.equals((EObject) target.eGet(reference), font)) {
                    target.eSet(reference, font);
                    markAdoptedFormPropertyChanged(target, reference.getName());
                }
                return;
            }
            boolean tooltip = reference == FormPackage.Literals.TOOLTIP_CONTAINER__TOOL_TIP;
            if (tooltip && value == null && target instanceof TooltipContainer container
                    && restoreAdoptedTooltip(container)) {
                return;
            }
            Object previousText = isStringMapReference(reference) ? simplifyFeatureValue(target.eGet(reference)) : null;
            if (applyStringMapReferenceValue(target, reference, value)) {
                if (tooltip || !Objects.equals(previousText, simplifyFeatureValue(target.eGet(reference)))) {
                    markAdoptedFormPropertyChanged(target, reference.getName());
                }
                return;
            }
            if ("uservisible".equals(normalizeToken(reference.getName())) && target instanceof Visible visible) { //$NON-NLS-1$
                applyUserVisibleValue(visible, value, fieldName);
                return;
            }
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "Reference property updates are not supported directly: " + reference.getName(), false); //$NON-NLS-1$
        }
        if (!(feature instanceof EAttribute attribute)) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "Unsupported form property: " + fieldName, false); //$NON-NLS-1$
        }
        Object converted = convertAttributeValue(attribute, value);
        if (attribute == FormPackage.Literals.FORM__GROUP && isAutomaticFormRootGrouping(converted)) {
            throw new MetadataOperationException(MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    "Automatic grouping is not supported at the root of a managed form. "
                            + "Use Vertical, Horizontal, HorizontalIfPossible, or AlwaysHorizontal.", false);
        }
        if (target instanceof FieldExtInfo detail && FormFieldGeometry.requiresPositiveSize(detail, attribute.getName())) {
            FormFieldGeometry.setSize(detail, attribute, converted, formItemPropertyAddress(detail, attribute.getName()));
            return;
        }
        target.eSet(attribute, converted);
    }

    private static String formItemPropertyAddress(FieldExtInfo detail, String property) {
        if (detail.eContainer() instanceof FormField field) {
            var path = new ArrayDeque<String>();
            for (EObject current = field; current instanceof FormItem item; current = current.eContainer()) {
                path.addFirst((Object) item instanceof NamedElement named ? named.getName() + "#" + item.getId()
                        : "#" + item.getId());
            }
            return String.join("/", path) + "." + property;
        }
        return detail.eClass().getName() + "." + property;
    }

    private static boolean isFormFontReference(EReference reference) {
        return !reference.isMany() && reference.isContainment() && reference.isChangeable()
                && McorePackage.Literals.FONT.isSuperTypeOf(reference.getEReferenceType())
                && reference.getEReferenceType().isSuperTypeOf(McorePackage.Literals.FONT_DEF);
    }

    private void restoreFormFont(EObject target, EReference reference) {
        FormVisualEntity entity = formVisualOwner(target);
        EObject inheritedValue = null;
        for (EObject container = entity; container != null; container = container.eContainer()) {
            if (container instanceof Form form) {
                if (isAdoptedTarget(form)) {
                    inheritedValue = inheritedFormFont(form, entity, target, reference);
                    entity.getUserChangedProperties().removeKey(reference.getName());
                }
                break;
            }
        }
        if (inheritedValue == null) {
            target.eUnset(reference);
        } else {
            target.eSet(reference, EcoreUtil.copy(inheritedValue));
        }
    }

    private boolean restoreAdoptedTooltip(TooltipContainer target) {
        FormVisualEntity entity = formVisualOwner(target);
        if (!(entity instanceof ExtensionAdoptedProperty adopted) || !Boolean.TRUE.equals(adopted.getAdopted())) {
            return false;
        }
        for (EObject container = entity; container != null; container = container.eContainer()) {
            if (container instanceof Form form && isAdoptedTarget(form)) {
                EObject counterpart = inheritedFormCounterpart(form, entity);
                target.getToolTip().clear();
                if (counterpart instanceof TooltipContainer base) {
                    target.getToolTip().putAll(base.getToolTip());
                }
                entity.getUserChangedProperties().removeKey("toolTip"); //$NON-NLS-1$
                return true;
            }
        }
        return false;
    }

    private EObject inheritedFormCounterpart(Form form, FormVisualEntity entity) {
        Form base = form.getBaseForm();
        if (base == null || base.eIsProxy()) {
            throw new MetadataOperationException(MetadataOperationCode.PROJECT_NOT_READY,
                    "Load the base project before restoring an inherited form property.", true);
        }
        if (entity == form) {
            return base;
        }
        return FormObjectCounterpartSearcherFactory.createFormVisualEntitySearcher(base)
                .withIndexSensitive(false).search(entity).orElse(null);
    }

    private EObject inheritedFormFont(Form form, FormVisualEntity entity, EObject target, EReference reference) {
        EObject counterpart = inheritedFormCounterpart(form, entity);
        if (counterpart == null) {
            return null;
        }
        EObject owner = counterpart;
        if (entity != target) {
            owner = objectFeature(counterpart, target.eContainingFeature().getName());
        }
        EStructuralFeature feature = owner == null ? null : owner.eClass().getEStructuralFeature(reference.getName());
        Object value = feature instanceof EReference baseReference && isFormFontReference(baseReference)
                ? owner.eGet(feature) : null;
        return value instanceof EObject font ? font : null;
    }

    private static FontDef parseFormFont(Object value) {
        if (!(value instanceof Map<?, ?> members)
                || !Set.of("faceName", "height", "bold", "italic", "underline", "strikeout", "scale")
                        .containsAll(members.keySet())
                || !(members.get("faceName") instanceof String faceName) || faceName.isBlank()
                || !(members.get("height") instanceof Number height)
                || !Float.isFinite(height.floatValue()) || height.floatValue() <= 0
                || List.of("bold", "italic", "underline", "strikeout").stream()
                        .anyMatch(key -> members.containsKey(key) && !(members.get(key) instanceof Boolean))) {
            throw new MetadataOperationException(MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    "Expected an absolute font object with faceName, positive height in points, and optional boolean styles.",
                    false);
        }
        int scaleValue = 100;
        if (members.containsKey("scale")) {
            if (!(members.get("scale") instanceof Number scale) || scale.intValue() <= 0
                    || scale.doubleValue() != scale.intValue()) {
                throw new MetadataOperationException(MetadataOperationCode.INVALID_PROPERTY_VALUE,
                        "Expected a positive integer font scale percentage.", false);
            }
            scaleValue = scale.intValue();
        }
        FontDef font = McoreFactory.eINSTANCE.createFontDef();
        font.setFaceName(faceName.strip());
        font.setHeight(height.floatValue());
        font.setBold(Boolean.TRUE.equals(members.get("bold")));
        font.setItalic(Boolean.TRUE.equals(members.get("italic")));
        font.setUnderline(Boolean.TRUE.equals(members.get("underline")));
        font.setStrikeout(Boolean.TRUE.equals(members.get("strikeout")));
        font.setScale(scaleValue);
        return font;
    }

    private Integer asOptionalInteger(Object value, String fieldName) {
        if (value == null) {
            return null;
        }
        Integer parsed = parseInteger(value);
        if (parsed != null) {
            return parsed;
        }
        throw new MetadataOperationException(
                MetadataOperationCode.INVALID_PROPERTY_VALUE,
                "Expected integer for " + fieldName + ": " + value, false); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static final class FormInspectState {
        private final int maxItems;
        private int visited;
        private boolean truncated;

        private FormInspectState(int maxItems) {
            this.maxItems = maxItems;
        }

        private boolean limitReached() {
            return visited >= maxItems;
        }

        private void incrementVisited() {
            visited++;
        }

        private void markTruncated() {
            truncated = true;
        }

        private int visited() {
            return visited;
        }

        private boolean truncated() {
            return truncated;
        }
    }

    public MetadataOperationResult updateMetadata(UpdateMetadataRequest request) {
        String opId = LogSanitizer.newId("edt-update"); //$NON-NLS-1$
        long startedAt = System.currentTimeMillis();
        LOG.info("[%s] updateMetadata START project=%s target=%s", // $NON-NLS-1$
                opId, request.projectName(), request.targetFqn());
        request.validate();
        gateway.ensureMutationRuntimeAvailable();
        IProject project = requireProject(request.projectName());
        readinessChecker.ensureReady(project);

        IConfigurationProvider configurationProvider = gateway.getConfigurationProvider();
        Configuration configuration = configurationProvider.getConfiguration(project);
        if (configuration == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                    "Cannot resolve project configuration", false); //$NON-NLS-1$
        }

        // Pre-resolve all TypeItems from changes (top-level set and children_ops)
        Set<String> typeStrings = collectTypeStrings(request.changes());
        Map<String, TypeItem> preResolvedTypes = preResolveTypeStrings(project, typeStrings);
        final Map<String, TypeItem> capturedTypes = preResolvedTypes;
        final String platformVersion = resolvePlatformVersionString(project);
        final IQualifiedNameFilePathConverter subsystemPaths = isNestedSubsystemPath(request.targetFqn())
                ? gateway.getQualifiedNameFilePathConverter() : null;
        final NestedSubsystemExport nestedExport = subsystemPaths != null
                ? executeRead(project, transaction -> {
                    Configuration mapped = transaction.toTransactionObject(configuration);
                    MdObject target = mapped == null ? null : resolvePropertyTarget(mapped, request.targetFqn());
                    return nestedSubsystemExport(project, target, request.targetFqn(), subsystemPaths);
                }) : null;
        if (nestedExport != null) {
            SupportLockGuard.checkWorkspaceFile(nestedExport.source(), false, "update_metadata"); //$NON-NLS-1$
        }

        // Standard attributes live outside the MdObject tree, so export/post-verify must run on
        // their owner: resolveByFqn cannot find <Owner>.StandardAttribute.<Name>.
        final String[] persistenceFqn = new String[1];

        String targetFqn = executeWrite(project, transaction -> {
            Configuration txConfiguration = transaction.toTransactionObject(configuration);
            if (txConfiguration == null) {
                throw new MetadataOperationException(
                        MetadataOperationCode.EDT_TRANSACTION_FAILED,
                        "Cannot access configuration in BM transaction", false); //$NON-NLS-1$
            }
            StandardAttributeTarget standardAttribute =
                    resolveStandardAttributeTarget(txConfiguration, request.targetFqn(), project,
                            !asMap(request.changes().get("set")).isEmpty()); //$NON-NLS-1$
            if (standardAttribute != null) {
                applyStandardAttributeChanges(standardAttribute, request.changes());
                persistenceFqn[0] = standardAttribute.parentFqn();
                return request.targetFqn();
            }
            MdObject target = resolvePropertyTarget(txConfiguration, request.targetFqn());
            if (target == null) {
                throw new MetadataOperationException(
                        MetadataOperationCode.METADATA_NOT_FOUND,
                        "Metadata object not found: " + request.targetFqn(), false); //$NON-NLS-1$
            }
            if (nestedExport != null && !nestedExport.equals(
                    nestedSubsystemExport(project, target, request.targetFqn(), subsystemPaths))) {
                throw new MetadataOperationException(MetadataOperationCode.EDT_TRANSACTION_FAILED,
                        "Nested subsystem destination changed before update: " + request.targetFqn(), true); //$NON-NLS-1$
            }
            applyObjectChanges(txConfiguration, target, request.changes(), request.targetFqn(),
                    transaction, capturedTypes, platformVersion);
            if (target instanceof Configuration) {
                // A root property patch must not repair unrelated objects in the configuration.
                assignUuidIfMissing(target, opId, request.targetFqn());
                persistenceFqn[0] = "Configuration"; //$NON-NLS-1$
            } else {
                ensureUuidsRecursively(target, opId, request.targetFqn());
                persistenceFqn[0] = request.targetFqn();
            }
            return request.targetFqn();
        });

        String fqnForPersistence = persistenceFqn[0] != null ? persistenceFqn[0] : targetFqn;
        String topLevelFqn = "Configuration".equals(fqnForPersistence) //$NON-NLS-1$
                ? fqnForPersistence : extractTopLevelFqn(fqnForPersistence);
        if (nestedExport == null) {
            forceExportTopLevelObject(project, topLevelFqn, opId);
        } else {
            forceExportTopLevelObject(project, nestedExport.fqn(), opId, false);
        }
        verifyObjectPersisted(project, fqnForPersistence, opId);
        refreshProjectSafely(project);
        LOG.info("[%s] updateMetadata SUCCESS in %s target=%s", opId, // $NON-NLS-1$
                LogSanitizer.formatDuration(System.currentTimeMillis() - startedAt),
                targetFqn);

        return new MetadataOperationResult(
                true,
                request.projectName(),
                "UPDATE", //$NON-NLS-1$
                extractNameFromFqn(targetFqn),
                targetFqn,
                "Metadata object updated successfully"); //$NON-NLS-1$
    }

    public FieldTypeCandidatesResult listFieldTypeCandidates(FieldTypeCandidatesRequest request) {
        request.validate();
        IProject project = requireProject(request.projectName());
        readinessChecker.ensureReady(project);

        var externalProject = tryResolveExternalProject(project);
        Configuration configuration = externalProject == null
                ? gateway.getConfigurationProvider().getConfiguration(project) : null;
        if (externalProject == null && configuration == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                    "Cannot resolve project configuration", false); //$NON-NLS-1$
        }

        String fieldName = request.effectiveFieldName();
        int limit = request.effectiveLimit();
        return executeRead(project, tx -> {
            Configuration txConfiguration = configuration == null ? null : tx.toTransactionObject(configuration);
            Configuration contextConfiguration = txConfiguration != null ? txConfiguration : configuration;
            MdObject target = externalProject == null
                    ? resolveByFqn(contextConfiguration, request.targetFqn())
                    : resolveObjectForTransaction(project, asPlatformTransaction(tx), null, request.targetFqn());
            if (target == null) {
                throw new MetadataOperationException(
                        MetadataOperationCode.METADATA_NOT_FOUND,
                        "Metadata object not found: " + request.targetFqn(), false); //$NON-NLS-1$
            }
            if ("group".equalsIgnoreCase(fieldName) && target.eClass() != null //$NON-NLS-1$
                    && "CommonCommand".equals(target.eClass().getName())) { //$NON-NLS-1$
                return standardCommandGroupCandidates(request.projectName(), request.targetFqn(), fieldName, limit);
            }
            EStructuralFeature feature = resolveFeatureIgnoreCase(target, fieldName);
            if (!(feature instanceof EReference typeReference)) {
                throw new MetadataOperationException(
                        MetadataOperationCode.INVALID_METADATA_CHANGE,
                        buildFieldNotTypedMessage(request.targetFqn(), target, fieldName, feature == null),
                        false);
            }

            LinkedHashMap<String, FieldTypeCandidate> unique = new LinkedHashMap<>();
            if (contextConfiguration != null) {
                collectTypeCandidates(unique, TypeProviderService.INSTANCE.getTypeDescriptionInfoWithTypeInfo(
                        target, contextConfiguration, typeReference, null));
            }
            if (unique.isEmpty()) {
                collectTypeCandidates(
                        unique,
                        TypeProviderService.INSTANCE.getTypeDescriptionInfoWithTypeInfo(
                                target,
                                typeReference,
                                null));
            }
            collectDependentParentTypeCandidates(unique, project);

            List<FieldTypeCandidate> allCandidates = new ArrayList<>(unique.values());
            int total = allCandidates.size();
            if (allCandidates.size() > limit) {
                allCandidates = new ArrayList<>(allCandidates.subList(0, limit));
            }
            return new FieldTypeCandidatesResult(
                    request.projectName(),
                    request.targetFqn(),
                    fieldName,
                    total,
                    allCandidates);
        });
    }

    private FieldTypeCandidatesResult standardCommandGroupCandidates(String projectName, String targetFqn,
            String fieldName, int limit) {
        List<FieldTypeCandidate> candidates = new ArrayList<>();
        for (String group : commandGroupResolver.availableStandardCommandGroups()) {
            candidates.add(new FieldTypeCandidate(group, null, "StandardCommandGroup." + group, //$NON-NLS-1$
                    null, "StandardCommandGroup", true)); //$NON-NLS-1$
        }
        int total = candidates.size();
        if (candidates.size() > limit) {
            candidates = new ArrayList<>(candidates.subList(0, limit));
        }
        return new FieldTypeCandidatesResult(projectName, targetFqn, fieldName, total, candidates);
    }

    /**
     * Builds an actionable error for {@code edt_field_type_candidates} when the requested field is
     * not a typed reference. Owner objects (Document, Catalog, ...) have no {@code type} field of
     * their own — types live on their child attributes/dimensions/resources — so the previous bare
     * "Field is not a reference" message was misleading. This points the caller to the correct
     * child FQN form instead.
     */
    private String buildFieldNotTypedMessage(String targetFqn, MdObject target, String fieldName, boolean missing) {
        String ownerClass = target != null ? target.eClass().getName() : "?"; //$NON-NLS-1$
        String sample = targetFqn + ".Attribute.<ИмяРеквизита>"; //$NON-NLS-1$
        if (missing) {
            return "Object '" + targetFqn + "' (" + ownerClass + ") has no field '" + fieldName //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + "'. edt_field_type_candidates expects the FQN of an existing typed field " //$NON-NLS-1$
                    + "(an Attribute, Dimension or Resource), for example '" + sample + "'. " //$NON-NLS-1$ //$NON-NLS-2$
                    + "To choose a type for a new attribute, create it first via add_metadata_child, " //$NON-NLS-1$
                    + "then request candidates on that child FQN."; //$NON-NLS-1$
        }
        return "Field '" + fieldName + "' of '" + targetFqn + "' (" + ownerClass //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + ") is not a typed reference. Request edt_field_type_candidates on an existing typed " //$NON-NLS-1$
                + "child FQN instead, for example '" + sample + "'."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    public Map<String,Object> predefinedContent(String projectName,String ownerFqn,String action,String itemName,Map<String,Object> properties,boolean apply,String expected,int offset,int limit) {
        if(!java.util.Set.of("read","create","update","delete").contains(action)){throw new IllegalArgumentException("Unknown predefined action");}
        if(offset<0 || limit<1 || limit>500){throw new IllegalArgumentException("offset>=0 and limit 1..500 required");}
        IProject project=requireProject(projectName);readinessChecker.ensureReady(project);
        Configuration configuration=gateway.getConfigurationProvider().getConfiguration(project);
        if(action.equals("read")){
            return executeRead(project,tx->{Configuration c=tx.toTransactionObject(configuration);MdObject owner=resolveByFqn(c==null?configuration:c,ownerFqn);if(owner==null){throw new IllegalArgumentException("Owner not found");}String unsupported=PredefinedWriter.unsupportedOwnerTypeError(owner.eClass().getName());if(unsupported!=null){throw new IllegalArgumentException(unsupported);}var items=NativeContentModels.predefined(owner);return Map.of("project",projectName,"owner_fqn",ownerFqn,"items",items.stream().skip(offset).limit(limit).toList(),"count",items.size(),"has_more",offset+limit<items.size(),"state_sha256",NativeContentModels.hash(new com.google.gson.Gson().toJson(items)));});
        }
        if(!MetadataNameValidator.isValidName(itemName)){throw new IllegalArgumentException("Invalid predefined name");}
        Map<String,Object> result=executeWrite(project,tx->{
            Configuration c=tx.toTransactionObject(configuration);MdObject owner=resolveByFqn(c==null?configuration:c,ownerFqn);if(owner==null){throw new IllegalArgumentException("Owner not found");}
            String unsupported=PredefinedWriter.unsupportedOwnerTypeError(owner.eClass().getName());if(unsupported!=null){throw new IllegalArgumentException(unsupported);}
            var gson=new com.google.gson.Gson();var before=NativeContentModels.predefined(owner);
            String hash=NativeContentModels.hash(gson.toJson(List.of(projectName,ownerFqn,action,itemName,new java.util.TreeMap<>(properties),before)));
            if(apply && !hash.equals(expected)){throw new IllegalArgumentException("Predefined preview changed or expected_preview_sha256 is missing; preview again");}
            EObject destination=apply?owner:org.eclipse.emf.ecore.util.EcoreUtil.copy(owner);
            var props=new PredefinedWriter.ItemProps();List<com.google.gson.JsonObject> entries=new ArrayList<>();for(var entry:properties.entrySet()){var property=new com.google.gson.JsonObject();property.addProperty("name",entry.getKey());property.add("value",gson.toJsonTree(entry.getValue()));entries.add(property);}
            String error=PredefinedWriter.parseProperties(entries,action.equals("update"),props);if(error!=null){throw new IllegalArgumentException(error);}
            props.config=c==null?configuration:c;props.version=gateway.getV8ProjectManager().getProject(project).getVersion();
            props.typeBuilder=value->createTypeDescription(props.config,owner,MdClassPackage.Literals.BASIC_FEATURE__TYPE,gson.fromJson(value,Object.class),tx,new java.util.HashMap<>());
            PredefinedWriter.WriteResult written=switch(action){case "create"->PredefinedWriter.create(destination,itemName,props,true);case "update"->PredefinedWriter.modify(destination,itemName,props);default->PredefinedWriter.delete(destination,itemName);};
            if(written.isError()){throw new IllegalArgumentException(written.error);}
            Map<String,Object> answer=new java.util.LinkedHashMap<>();answer.put("project",projectName);answer.put("owner_fqn",ownerFqn);answer.put("action",action);answer.put("name",itemName);answer.put("preview_sha256",hash);answer.put("applied",apply);answer.put("before_count",before.size());answer.put("after_count",PredefinedWriter.listAll(destination).size());answer.put("item_id",String.valueOf(written.item.getId()));answer.put("preview_ids_provisional",!apply && action.equals("create"));answer.put("database_data_updated",false);return answer;
        });
        if(apply){forceExportTopLevelObject(project,extractTopLevelFqn(ownerFqn),LogSanitizer.newId("edt-predefined"));refreshProjectSafely(project);}
        return result;
    }

    private BasicTemplate spreadsheetTemplateForTransaction(IExternalObjectProject externalProject,
            Configuration configuration, String templateFqn,
            java.util.function.Function<MdObject, MdObject> toTransaction) {
        MdObject object;
        if (externalProject == null) {
            Configuration current = configuration == null ? null : (Configuration) toTransaction.apply(configuration);
            object = resolveByFqn(current == null ? configuration : current, templateFqn);
        } else {
            object = resolveExternalByFqn(externalProject, templateFqn);
            if (object != null) {
                object = toTransaction.apply(object);
                if (object == null) {
                    throw new IllegalStateException("Cannot attach external spreadsheet template to its transaction: "
                            + templateFqn);
                }
            }
        }
        if (!(object instanceof BasicTemplate template)) {
            throw new IllegalArgumentException("Spreadsheet template not found: " + templateFqn);
        }
        return template;
    }

    private EObject spreadsheetContentObject(IProject project,java.util.function.Function<String,EObject> loader,BasicTemplate template,String templateFqn) {
        EObject content=template.getTemplate();
        if(content==null || content instanceof com._1c.g5.v8.dt.moxel.SpreadsheetDocument){return content;}
        if(!content.eIsProxy()){throw new IllegalArgumentException("Template content is not a spreadsheet: "+content.eClass().getName());}
        String fqn=gateway.getTopObjectFqnGenerator().generateExternalPropertyFqn(template,MdClassPackage.Literals.BASIC_TEMPLATE__TEMPLATE);
        if(fqn!=null){var loaded=loader.apply(fqn);if(loaded instanceof com._1c.g5.v8.dt.moxel.SpreadsheetDocument){return (EObject)loaded;}}
        String top=extractTopLevelFqn(templateFqn);String directory="src/"+tryMapTopFolder(topKindFromFqn(top))+"/"+topNameFromFqn(top)+(templateFqn.equals(top)?"":"/Templates/"+template.getName());
        var folder=project.getFolder(directory);
        try{if(folder.exists()){for(var member:folder.members()){if(member instanceof IFile && member.getName().startsWith("Template.")){throw new IllegalStateException("Template file exists but native model is unresolved; open/reload the template before editing: "+member.getFullPath());}}}}catch(org.eclipse.core.runtime.CoreException e){throw new IllegalStateException("Cannot inspect template content",e);}
        return null; // Native factories create an unresolved external-content proxy before the first document exists.
    }

    public Map<String,Object> spreadsheetContent(String projectName,String templateFqn,Map<String,Object> patch,boolean apply,String expected,int fromRow,int toRow,int fromCol,int toCol,int limit) {
        IProject project=requireProject(projectName);readinessChecker.ensureReady(project);
        IExternalObjectProject externalProject = tryResolveExternalProject(project);
        Configuration configuration = externalProject == null ? gateway.getConfigurationProvider().getConfiguration(project) : null;
        if (patch == null) {
            return executeRead(project, tx -> {
                BasicTemplate template = spreadsheetTemplateForTransaction(
                        externalProject, configuration, templateFqn, tx::toTransactionObject);
                EObject content = spreadsheetContentObject(project, tx::getTopObjectByFqn, template, templateFqn);
                return NativeContentModels.sheet((SpreadsheetDocument) content, fromRow, toRow, fromCol, toCol, limit);
            });
        }
        Map<String,Object> result=executeWrite(project,tx->{
            BasicTemplate template = spreadsheetTemplateForTransaction(externalProject, configuration, templateFqn,
                    object -> toTransactionMdObject(tx, object));
            if(template.getTemplateType()!=com._1c.g5.v8.dt.metadata.mdclass.TemplateType.SPREADSHEET_DOCUMENT){throw new IllegalArgumentException("Retyping a non-spreadsheet template is not supported");}
            EObject original=spreadsheetContentObject(project,f->(EObject)tx.getTopObjectByFqn(gateway.getBmModelManager().getBmNamespace(project),f),template,templateFqn);
            String hash=NativeContentModels.hash(projectName+"|"+templateFqn+"|"+NativeContentModels.fingerprint(original)+"|"+new com.google.gson.Gson().toJson(new java.util.TreeMap<>(patch)));
            if(apply && !hash.equals(expected)){throw new IllegalArgumentException("Spreadsheet preview changed or expected_preview_sha256 is missing; preview again");}
            com._1c.g5.v8.dt.moxel.SpreadsheetDocument document=original==null?NativeContentModels.createSheet(project):(com._1c.g5.v8.dt.moxel.SpreadsheetDocument)(apply?original:NativeContentModels.detachedCopy(original));
            if(original==null){document.setTemplateMode(true);}
            var spec=NativeContentModels.sheetPatch(patch);var written=SpreadsheetTemplateWriter.apply(document,spec,gateway.getV8ProjectManager().getProject(project).getVersion());if(written.hasError()){throw new IllegalArgumentException(written.error);}
            if(apply && original==null){String fqn=gateway.getTopObjectFqnGenerator().generateExternalPropertyFqn(template,MdClassPackage.Literals.BASIC_TEMPLATE__TEMPLATE);if(fqn==null || fqn.isBlank()){throw new IllegalStateException("Template content FQN was not generated");}IBmNamespace namespace=gateway.getBmModelManager().getBmNamespace(project);tx.attachTopObject(namespace,(IBmObject)document,fqn);document=(com._1c.g5.v8.dt.moxel.SpreadsheetDocument)tx.getTopObjectByFqn(namespace,fqn);template.setTemplate(document);}
            return Map.<String,Object>of("project",projectName,"template_fqn",templateFqn,"preview_sha256",hash,"applied",apply,"cells_written",written.cells,"merges_added",written.merges,"areas_added",written.areas,"column_widths",written.columnWidths,"row_heights",written.rowHeights,"strategy","edt-spreadsheet-model");
        });
        if (!apply) return result;
        var response = new LinkedHashMap<String, Object>(result);
        response.put("export", reportCommittedExport(() -> {
            boolean completed = forceExportTopLevelObject(project, extractTopLevelFqn(templateFqn),
                    LogSanitizer.newId("edt-sheet"), externalProject == null);
            if (completed) {
                refreshProjectSafely(project);
            }
            return completed;
        }));
        return response;
    }

    public Map<String,Object> renameMetadata(String projectName,String fqn,String newName,boolean apply,String expectedPreview) {
        if(!MetadataNameValidator.isValidName(newName)){throw new IllegalArgumentException("Invalid metadata name");}
        IProject project=requireProject(projectName);readinessChecker.ensureReady(project);
        Configuration configuration=gateway.getConfigurationProvider().getConfiguration(project);
        MdObject target=executeRead(project,tx->{Configuration c=tx.toTransactionObject(configuration);return resolveByFqn(c==null?configuration:c,fqn);});
        if(target==null){throw new IllegalArgumentException("Metadata not found: "+fqn);}
        if(target instanceof BasicForm){throw new IllegalArgumentException("Owned forms require form-aware refactoring; this tool handles metadata objects and their metadata children");}
        String renamed=fqn.substring(0,fqn.lastIndexOf('.')+1)+newName;
        return EdtNativeRefactoring.rename(target,newName,changes->{
            List<Map<String,Object>> previews=changes.stream().map(EdtNativeRefactoring::preview).toList();
            Map<String,Object> result=new java.util.LinkedHashMap<>();result.put("project",projectName);result.put("target_fqn",fqn);result.put("new_fqn",renamed);result.put("uuid",String.valueOf(target.getUuid()));result.put("refactorings",previews);
            String hash;
            try{hash=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(new com.google.gson.Gson().toJson(result).getBytes(java.nio.charset.StandardCharsets.UTF_8)));}catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
            result.put("preview_sha256",hash);result.put("applied",false);result.put("strategy","edt-md-rename-refactoring");
            if(!apply){return result;}
            if(!hash.equals(expectedPreview)){throw new IllegalArgumentException("Rename preview changed or expected_preview_sha256 is missing; preview again");}
            for(var preview:previews){if(Boolean.TRUE.equals(preview.get("blocked"))){throw new IllegalStateException("Native EDT rename is blocked: "+new com.google.gson.Gson().toJson(preview));}}
            for(var change:changes){EdtNativeRefactoring.perform(change,false);}
            forceExportTopLevelObject(project,extractTopLevelFqn(renamed),LogSanitizer.newId("edt-rename"));refreshProjectSafely(project);
            MdObject verified=executeRead(project,tx->{Configuration c=tx.toTransactionObject(configuration);return resolveByFqn(c==null?configuration:c,renamed);});
            if(verified==null || !String.valueOf(verified.getUuid()).equals(result.get("uuid"))){throw new IllegalStateException("Native rename returned but identity was not confirmed; inspect before retrying");}
            result.put("applied",true);return result;
        });
    }

    public Map<String,Object> previewDelete(String projectName,String targetFqn) {
        IProject project=requireProject(projectName);readinessChecker.ensureReady(project);
        Configuration configuration=gateway.getConfigurationProvider().getConfiguration(project);
        MdObject target=executeRead(project,tx->{Configuration c=tx.toTransactionObject(configuration);return resolveByFqn(c==null?configuration:c,targetFqn);});
        if(target==null){throw new MetadataOperationException(MetadataOperationCode.METADATA_NOT_FOUND,"Metadata not found: "+targetFqn,false);}
        if (target instanceof BasicForm) {
            IncomingReferences references = executeRead(project, tx ->
                    collectIncomingReferences(tx, tx.toTransactionObject(target), 20));
            return Map.of("strategy", "form-owner-cleanup", "target_fqn", targetFqn, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    "blocked", isTopLevelFqn(targetFqn) || references.total() > 0, //$NON-NLS-1$
                    "platform_blocked", false, "incoming_reference_count", references.total(), //$NON-NLS-1$ //$NON-NLS-2$
                    "referencing_objects", references.samples()); //$NON-NLS-1$
        }
        if (target instanceof com._1c.g5.v8.dt.metadata.mdclass.PaletteColor) {
            List<String> references = executeRead(project, tx -> {
                Configuration current = tx.toTransactionObject(configuration);
                MdObject palette = resolveByFqn(current, targetFqn);
                return palette instanceof com._1c.g5.v8.dt.metadata.mdclass.PaletteColor color
                        ? findPaletteReferences(tx, color) : List.of();
            });
            if (!references.isEmpty()) {
                return Map.of("strategy", "edt-palette-appearance-check", "target_fqn", targetFqn, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        "blocked", true, "platform_blocked", true, "referencing_objects", references); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            }
        }
        return EdtNativeRefactoring.delete(target,EdtNativeRefactoring::preview);
    }

    public MetadataOperationResult deleteMetadata(DeleteMetadataRequest request) {
        String opId = LogSanitizer.newId("edt-delete"); //$NON-NLS-1$
        long startedAt = System.currentTimeMillis();
        LOG.info("[%s] deleteMetadata START project=%s target=%s recursive=%s", // $NON-NLS-1$
                opId, request.projectName(), request.targetFqn(), request.recursive());
        request.validate();
        gateway.ensureMutationRuntimeAvailable();
        IProject project = requireProject(request.projectName());
        readinessChecker.ensureReady(project);

        IConfigurationProvider configurationProvider = gateway.getConfigurationProvider();
        Configuration configuration = configurationProvider.getConfiguration(project);
        if (configuration == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                    "Cannot resolve project configuration", false); //$NON-NLS-1$
        }

        String targetFqn = request.targetFqn();
        DeletionTarget prepared = executeRead(project, tx -> {
            Configuration txConfiguration = tx.toTransactionObject(configuration);
            if (txConfiguration == null) {
                throw new MetadataOperationException(MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                        "Cannot access the configuration for deletion", false); //$NON-NLS-1$
            }
            MdObject target = resolveByFqn(txConfiguration, targetFqn);
            if(target==null){throw new MetadataOperationException(MetadataOperationCode.METADATA_NOT_FOUND,"Metadata object not found: "+targetFqn,false);}
            if(!request.recursive() && hasNestedMetadataChildren(target)){throw new MetadataOperationException(MetadataOperationCode.METADATA_DELETE_CONFLICT,"Metadata has nested children; use recursive=true",false);}
            if (target instanceof com._1c.g5.v8.dt.metadata.mdclass.PaletteColor color) {
                List<String> references = findPaletteReferences(tx, color);
                if (!references.isEmpty()) {
                    throw new MetadataOperationException(MetadataOperationCode.METADATA_DELETE_CONFLICT,
                            "Remove references to " + targetFqn + " before deletion: " + String.join(", ", references), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                            false);
                }
            }
            return new DeletionTarget(target, roleReferencesForDeletion(txConfiguration, target));
        });
        MdObject deleteTarget = prepared.object();
        if (deleteTarget instanceof BasicForm) {
            // Form content is a separate top resource; retain the form-aware owner cleanup.
            executeWrite(project, tx -> {
                Configuration current = tx.toTransactionObject(configuration);
                MdObject form = resolveByFqn(current, targetFqn);
                if (!(form instanceof BasicForm) || !java.util.Objects.equals(form.getUuid(), deleteTarget.getUuid())) {
                    throw new MetadataOperationException(MetadataOperationCode.METADATA_DELETE_CONFLICT,
                            "Form identity changed before deletion; inspect it again: " + targetFqn, false); //$NON-NLS-1$
                }
                if (!request.force()) {
                    IBmNamespace namespace = gateway.getBmModelManager().getBmNamespace(project);
                    if (namespace == null) {
                        throw new MetadataOperationException(MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                                "Cannot resolve the form's BM namespace", false); //$NON-NLS-1$
                    }
                    ensureNoIncomingReferences(tx.getNamespaceBoundTransaction(namespace), form, targetFqn);
                }
                removeMetadataObject(current, targetFqn, form);
                return null;
            });
        } else {
            EdtNativeRefactoring.delete(deleteTarget,refactoring->{EdtNativeRefactoring.perform(refactoring,request.force());return null;});
        }

        String topLevelFqn = extractTopLevelFqn(targetFqn);
        forceExportTopLevelObject(project, topLevelFqn, opId);
        verifyObjectRemoved(project, targetFqn, opId);
        cleanDeletedObjectRights(project, configuration, targetFqn, prepared.roleReferences(), opId);
        cleanupRemovedFilesystemArtifacts(project, targetFqn, opId);
        refreshProjectSafely(project);
        LOG.info("[%s] deleteMetadata SUCCESS in %s target=%s", opId, // $NON-NLS-1$
                LogSanitizer.formatDuration(System.currentTimeMillis() - startedAt),
                targetFqn);

        return new MetadataOperationResult(
                true,
                request.projectName(),
                "DELETE", //$NON-NLS-1$
                extractNameFromFqn(targetFqn),
                targetFqn,
                "Metadata object deleted successfully"); //$NON-NLS-1$
    }

    private record DeletedObjectGrant(long blockId, UUID objectId) { }

    private record RoleDeletionReferences(UUID roleId, String name, List<DeletedObjectGrant> grants) { }

    private record DeletionTarget(MdObject object, List<RoleDeletionReferences> roleReferences) { }

    private List<RoleDeletionReferences> roleReferencesForDeletion(Configuration configuration, MdObject target) {
        List<RoleDeletionReferences> references = new ArrayList<>();
        for (Role role : configuration.getRoles()) {
            if (role == target || !(role.getRights() instanceof RoleDescription description)) {
                continue;
            }
            List<DeletedObjectGrant> grants = new ArrayList<>();
            for (var block : description.getRights()) {
                if (!(block.getObject() instanceof MdObject subject) || !isWithinMetadataObject(subject, target)) {
                    continue;
                }
                if (!(block instanceof IBmObject bm) || bm.bmGetId() <= 0 || subject.getUuid() == null) {
                    throw new MetadataOperationException(MetadataOperationCode.METADATA_DELETE_CONFLICT,
                            "Cannot identify the role entry referencing the deleted object: " + role.getName(), false); //$NON-NLS-1$
                }
                grants.add(new DeletedObjectGrant(bm.bmGetId(), subject.getUuid()));
            }
            if (!grants.isEmpty()) {
                references.add(new RoleDeletionReferences(role.getUuid(), role.getName(), grants));
            }
        }
        return references;
    }

    private static boolean isWithinMetadataObject(EObject subject, MdObject target) {
        for (EObject current = subject; current instanceof MdObject; current = current.eContainer()) {
            if (current == target) {
                return true;
            }
        }
        return false;
    }

    private void cleanDeletedObjectRights(IProject project, Configuration configuration, String targetFqn,
            List<RoleDeletionReferences> references, String opId) {
        if (references.isEmpty()) {
            return;
        }
        List<String> changedRoles = executeWrite(project, transaction -> {
            Configuration current = transaction.toTransactionObject(configuration);
            if (current == null || resolveByFqn(current, targetFqn) != null) {
                throw new MetadataOperationException(MetadataOperationCode.METADATA_DELETE_CONFLICT,
                        "Deletion completed but the target now resolves. Role cleanup was skipped: " + targetFqn, false); //$NON-NLS-1$
            }
            List<String> changed = new ArrayList<>();
            for (RoleDeletionReferences reference : references) {
                for (Role role : current.getRoles()) {
                    if (!reference.roleId().equals(role.getUuid())
                            || !(role.getRights() instanceof RoleDescription description)) {
                        continue;
                    }
                    boolean removed = description.getRights().removeIf(block -> {
                        if (!(block instanceof IBmObject bm)) {
                            return false;
                        }
                        for (DeletedObjectGrant grant : reference.grants()) {
                            if (grant.blockId() == bm.bmGetId()) {
                                EObject subject = block.getObject();
                                if (subject == null || subject.eIsProxy()
                                        || subject instanceof MdObject metadata && grant.objectId().equals(metadata.getUuid())) {
                                    return true;
                                }
                                throw new MetadataOperationException(MetadataOperationCode.METADATA_DELETE_CONFLICT,
                                        "Deletion completed but a role entry changed. Inspect role " + reference.name(), false); //$NON-NLS-1$
                            }
                        }
                        return false;
                    });
                    if (removed) {
                        changed.add("Role." + role.getName()); //$NON-NLS-1$
                    }
                    break;
                }
            }
            return changed;
        });
        for (String roleFqn : changedRoles) {
            if (!forceExportTopLevelObject(project, roleFqn, opId, false)) {
                throw new MetadataOperationException(MetadataOperationCode.EDT_TRANSACTION_FAILED,
                        "Deletion and role cleanup committed. Wait for EDT to export " + roleFqn, true); //$NON-NLS-1$
            }
        }
    }

    public ModuleArtifactResult ensureModuleArtifact(EnsureModuleArtifactRequest request) {
        String opId = LogSanitizer.newId("edt-module"); //$NON-NLS-1$
        long startedAt = System.currentTimeMillis();
        request.validate();
        LOG.info("[%s] ensureModuleArtifact START project=%s object=%s kind=%s create=%s", //$NON-NLS-1$
                opId, request.projectName(), request.objectFqn(), request.moduleKind(), request.createIfMissing());
        gateway.ensureMutationRuntimeAvailable();

        IProject project = requireProject(request.projectName());
        readinessChecker.ensureReady(project);

        IConfigurationProvider configurationProvider = gateway.getConfigurationProvider();
        Configuration configuration = configurationProvider.getConfiguration(project);
        if (configuration == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                    "Cannot resolve project configuration", false); //$NON-NLS-1$
        }

        ModuleTarget target = resolveModuleTarget(project, configuration, request.objectFqn());
        if (target == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.METADATA_NOT_FOUND,
                    "Metadata object not found: " + request.objectFqn(), false); //$NON-NLS-1$
        }

        List<String> candidates = buildModuleCandidates(target, request.moduleKind());
        if (candidates.isEmpty()) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_KIND,
                    "Cannot resolve module path for object: " + request.objectFqn(), false); //$NON-NLS-1$
        }

        for (String candidate : candidates) {
            IFile existing = project.getFile(candidate);
            if (existing != null && existing.exists()) {
                String workspacePath = existing.getFullPath().toString();
                if (workspacePath.startsWith("/")) { //$NON-NLS-1$
                    workspacePath = workspacePath.substring(1);
                }
                LOG.info("[%s] ensureModuleArtifact SUCCESS (exists) in %s path=%s", opId, //$NON-NLS-1$
                        LogSanitizer.formatDuration(System.currentTimeMillis() - startedAt), workspacePath);
                return new ModuleArtifactResult(
                        request.projectName(),
                        request.objectFqn(),
                        request.moduleKind(),
                        workspacePath,
                        false);
            }
        }

        if (!request.createIfMissing()) {
            throw new MetadataOperationException(
                    MetadataOperationCode.METADATA_NOT_FOUND,
                    "Module file not found for object: " + request.objectFqn(), true); //$NON-NLS-1$
        }

        IFile targetFile = project.getFile(candidates.get(0));
        try {
            createParentsIfMissing(targetFile);
        } catch (CoreException e) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Failed to create module folders: " + candidates.get(0), true, e); //$NON-NLS-1$
        }
        String content = request.initialContent() != null ? request.initialContent() : ""; //$NON-NLS-1$
        try (ByteArrayInputStream source = new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8))) {
            if (targetFile.exists()) {
                targetFile.setContents(source, IResource.FORCE, null);
            } else {
                targetFile.create(source, IResource.FORCE, null);
            }
            targetFile.refreshLocal(IResource.DEPTH_ZERO, null);
        } catch (IOException | CoreException e) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Failed to create module file: " + candidates.get(0), true, e); //$NON-NLS-1$
        }
        refreshProjectSafely(project);

        String workspacePath = targetFile.getFullPath().toString();
        if (workspacePath.startsWith("/")) { //$NON-NLS-1$
            workspacePath = workspacePath.substring(1);
        }
        LOG.info("[%s] ensureModuleArtifact SUCCESS (created) in %s path=%s", opId, //$NON-NLS-1$
                LogSanitizer.formatDuration(System.currentTimeMillis() - startedAt), workspacePath);
        return new ModuleArtifactResult(
                request.projectName(),
                request.objectFqn(),
                request.moduleKind(),
                workspacePath,
                true);
    }

    /**
     * Creates the native content file after EDT persists the template metadata in BM.
     */
    static boolean needsSpreadsheetArtifact(TemplateType type) {
        return type == TemplateType.SPREADSHEET_DOCUMENT;
    }

    private String ensureTemplateArtifact(IProject project, String parentFqn, String templateName, TemplateType templateType, String opId) {
        TemplateArtifact artifact;
        try {
            artifact = TemplateArtifact.forType(templateType);
        } catch (MetadataOperationException e) {
            // Request validation refuses such a type; a guessed file would be one EDT does not read.
            LOG.warn("[%s] ensureTemplateArtifact: no artifact for template %s: %s", opId, templateName, e.getMessage()); //$NON-NLS-1$
            return null;
        }
        // DCS templates are handled by EdtDcsService — no artifact here
        if (!artifact.hasFile()) {
            LOG.debug("[%s] ensureTemplateArtifact: skipping artifact for %s template %s", opId, templateType, templateName); //$NON-NLS-1$
            return null;
        }
        if (templateName == null || templateName.isBlank()) {
            LOG.warn("[%s] ensureTemplateArtifact: template name is empty, parentFqn=%s", opId, parentFqn); //$NON-NLS-1$
            return null;
        }
        try {
            String topKind = topKindFromFqn(parentFqn);
            String topName = topNameFromFqn(parentFqn);
            if (topKind == null || topName == null) {
                LOG.warn("[%s] ensureTemplateArtifact: cannot resolve top-level from parentFqn=%s", opId, parentFqn); //$NON-NLS-1$
                return null;
            }
            String topFolder = tryMapTopFolder(topKind);
            if (topFolder == null) {
                LOG.warn("[%s] ensureTemplateArtifact: cannot resolve topFolder for kind=%s", opId, topKind); //$NON-NLS-1$
                return null;
            }
            String templatePath = artifact == TemplateArtifact.SPREADSHEET
                    ? resolveSpreadsheetPath(project, parentFqn + ".Template." + templateName) //$NON-NLS-1$
                    : artifact.relativePath(topFolder, topName, templateName);
            IFile templateFile = project.getFile(templatePath);
            if (templateFile.exists()) {
                LOG.debug("[%s] ensureTemplateArtifact: file already exists at %s", opId, templatePath); //$NON-NLS-1$
                return templatePath;
            }

            byte[] content = artifact == TemplateArtifact.SPREADSHEET
                    ? serializeEmptySpreadsheet(project, templatePath)
                    : artifact.initialContent();
            createParentsIfMissing(templateFile);
            try (ByteArrayInputStream source = new ByteArrayInputStream(content)) {
                templateFile.create(source, IResource.FORCE, null);
                templateFile.refreshLocal(IResource.DEPTH_ZERO, null);
            }
            LOG.info("[%s] ensureTemplateArtifact SUCCESS (%s): created %s", opId, templateType, templatePath); //$NON-NLS-1$
            return templatePath;
        } catch (Exception e) {
            LOG.warn("[%s] ensureTemplateArtifact failed for %s.Template.%s: %s", //$NON-NLS-1$
                    opId, parentFqn, templateName, e.getMessage());
            return null;
        }
    }

    private byte[] serializeEmptySpreadsheet(IProject project, String templatePath) throws IOException {
        SpreadsheetDocument sheet = NativeContentModels.createSheet(project);
        sheet.setTemplateMode(true);
        Columns columns = MoxelFactory.eINSTANCE.createColumns();
        columns.setColumnsId(UUID.randomUUID());
        columns.setSize(100);
        sheet.setColumns(columns);
        return serializeSpreadsheet(project, templatePath, sheet);
    }

    private byte[] serializeSpreadsheet(IProject project, String templatePath, SpreadsheetDocument sheet)
            throws IOException {
        IDtProject dtProject = gateway.getDtProjectManager().getDtProject(project);
        if (dtProject == null) {
            throw new IOException("EDT project model is not ready for spreadsheet serialization"); //$NON-NLS-1$
        }
        URI fileUri = URI.createPlatformResourceURI(project.getName() + "/" + templatePath, true); //$NON-NLS-1$
        if (templatePath.endsWith(".mxlx")) { //$NON-NLS-1$
            String xml = SpreadsheetMergeCodec.saveDocument(sheet, dtProject);
            SpreadsheetMergeCodec.load(xml, dtProject, fileUri);
            return xml.getBytes(StandardCharsets.UTF_8);
        }
        MoxelResourceMxl resource = new MoxelResourceMxl(fileUri);
        resource.setDtProject(dtProject);
        resource.getContents().add(sheet);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        resource.save(output, Collections.emptyMap());
        byte[] bytes = output.toByteArray();
        MoxelResourceMxl check = new MoxelResourceMxl(fileUri);
        check.setDtProject(dtProject);
        check.load(new ByteArrayInputStream(bytes), Collections.emptyMap());
        if (check.getContents().size() != 1 || !(check.getContents().get(0) instanceof SpreadsheetDocument)
                || !check.getErrors().isEmpty()) {
            throw new IOException("Serialized MXL is not a readable spreadsheet document"); //$NON-NLS-1$
        }
        return bytes;
    }

    // ─── render_template: section-based layout generation ──────────────────

    /**
     * Render a print template from section-based JSON.
     * Full-layout replacement — generates SpreadsheetDocument from sections,
     * writes the native EDT spreadsheet resource.
     */
    public RenderTemplateResult renderTemplate(RenderTemplateRequest request) {
        String opId = LogSanitizer.newId("render-tpl"); //$NON-NLS-1$
        long startedAt = System.currentTimeMillis();
        request.validate();
        LOG.info("[%s] renderTemplate START project=%s template=%s sections=%d", //$NON-NLS-1$
                opId, request.projectName(), request.templateFqn(),
                Integer.valueOf(request.sections().size()));

        gateway.ensureMutationRuntimeAvailable();
        IProject project = requireProject(request.projectName());
        readinessChecker.ensureReady(project);

        // Validate template exists in BM and is SpreadsheetDocument type
        String templateFqn = request.templateFqn();
        try {
            MdObject templateMd = resolveTemplateMetadata(project, templateFqn);
            if (templateMd == null) {
                throw new MetadataOperationException(
                        MetadataOperationCode.METADATA_NOT_FOUND,
                        "Template metadata not found in BM: " + templateFqn
                                + ". Create it first via add_metadata_child with child_kind=Template", false); //$NON-NLS-1$ //$NON-NLS-2$
            }
            if (templateMd instanceof BasicTemplate bt) {
                TemplateType tt = bt.getTemplateType();
                if (tt != null && tt != TemplateType.SPREADSHEET_DOCUMENT) {
                    throw new MetadataOperationException(
                            MetadataOperationCode.INVALID_METADATA_CHANGE,
                            "render_template only supports SpreadsheetDocument templates, got: " + tt.getLiteral(), false); //$NON-NLS-1$
                }
            }
        } catch (MetadataOperationException e) {
            throw e; // re-throw our own exceptions
        } catch (Exception e) {
            LOG.debug("[%s] renderTemplate: could not validate template in BM: %s", opId, e.getMessage()); //$NON-NLS-1$
        }

        String mxlPath = resolveSpreadsheetPath(project, templateFqn);
        if (mxlPath == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_NAME,
                    "Cannot resolve spreadsheet path from FQN: " + templateFqn, false); //$NON-NLS-1$
        }
        IFile mxlFile = project.getFile(mxlPath);
        if (!mxlFile.exists()) {
            // The file is created only after successful serialization.
            try {
                createParentsIfMissing(mxlFile);
            } catch (CoreException e) {
                throw new MetadataOperationException(
                        MetadataOperationCode.EDT_TRANSACTION_FAILED,
                        "Failed to create parent directories for " + mxlPath + ": " + e.getMessage(), true); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }

        // Build SpreadsheetDocument from sections
        List<String> sectionSummaries = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        int maxColumns = 0;
        int totalRows = 0;

        // First pass: calculate max columns across all sections
        for (Map<String, Object> section : request.sections()) {
            List<List<String>> rows = extractRows(section);
            for (List<String> row : rows) {
                maxColumns = Math.max(maxColumns, row.size());
            }
        }
        if (maxColumns == 0) {
            maxColumns = 1;
        }

        // Build SpreadsheetDocument
        MoxelFactory f = MoxelFactory.eINSTANCE;
        SpreadsheetDocument sheet = NativeContentModels.createSheet(project);
        sheet.setTemplateMode(true);

        // Set up columns — size is total width in internal units
        Columns columns = f.createColumns();
        columns.setColumnsId(UUID.randomUUID());
        columns.setSize(maxColumns * 100); // total width = columns * 100 units each
        for (int c = 0; c < maxColumns; c++) {
            Column column = f.createColumn();
            // Column stores formatIndex only — width is derived from Columns.size / count
            columns.getColumns().put(Integer.valueOf(c), column);
        }
        sheet.setColumns(columns);

        List<Map<String, Object>> cellStyles = new ArrayList<>();

        // Determine if a section is a detail/repeating section
        java.util.Set<String> detailSections = Set.of(
                "СтрокаТаблицы", "строкатаблицы", "tablerow", "table-row"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

        int currentRow = 0;
        for (Map<String, Object> section : request.sections()) {
            String sectionName = String.valueOf(section.get("name")); //$NON-NLS-1$
            String sectionStyle = section.get("style") != null //$NON-NLS-1$
                    ? String.valueOf(section.get("style")).trim() //$NON-NLS-1$
                    : inferStyleFromSectionName(sectionName);
            List<List<String>> rows = extractRows(section);
            boolean isDetailSection = detailSections.contains(sectionName.toLowerCase(Locale.ROOT));
            boolean isBoldStyle = "table-header".equals(sectionStyle) //$NON-NLS-1$
                    || "total-row".equals(sectionStyle) //$NON-NLS-1$
                    || "title".equals(sectionStyle); //$NON-NLS-1$

            int sectionStartRow = currentRow;

            for (List<String> rowCells : rows) {
                Row row = f.createRow();
                row.setColumns(columns);
                for (int c = 0; c < rowCells.size(); c++) {
                    String cellValue = rowCells.get(c);
                    Cell cell = f.createCell();

                    if (cellValue != null && cellValue.startsWith("[") && cellValue.endsWith("]")) { //$NON-NLS-1$ //$NON-NLS-2$
                        // Data binding
                        String binding = cellValue.substring(1, cellValue.length() - 1).trim();
                        if (isDetailSection) {
                            cell.setDetailParameter(binding);
                        } else {
                            cell.setParameter(binding);
                        }
                    } else if (cellValue != null && !cellValue.isEmpty()) {
                        // Static text — use moxel content LocalString (EMap<String,String>)
                        com._1c.g5.v8.dt.moxel.content.LocalString ls =
                                com._1c.g5.v8.dt.moxel.content.ContentFactory.eINSTANCE.createLocalString();
                        ls.getContent().put(RU_LANGUAGE, cellValue);
                        cell.setText(ls);
                    }

                    if (isBoldStyle || cell.getParameter() != null) {
                        Map<String, Object> style = new LinkedHashMap<>();
                        style.put("row", Integer.valueOf(currentRow + 1)); //$NON-NLS-1$
                        style.put("col", Integer.valueOf(c + 1)); //$NON-NLS-1$
                        if (isBoldStyle) {
                            style.put("bold", Boolean.TRUE); //$NON-NLS-1$
                        }
                        if (cell.getParameter() != null) {
                            style.put("parameter", cell.getParameter()); //$NON-NLS-1$
                        }
                        cellStyles.add(style);
                    }

                    row.getCells().put(Integer.valueOf(c), cell);
                }

                // Handle colspan: if row has fewer cells than max, merge remaining
                if (rowCells.size() < maxColumns && rowCells.size() > 0) {
                    // Create merge for the last cell spanning remaining columns
                    int lastCellIdx = rowCells.size() - 1;
                    if (lastCellIdx < maxColumns - 1) {
                        Merge merge = f.createMerge();
                        Rect rect = f.createRect();
                        rect.setX(lastCellIdx);
                        rect.setY(currentRow);
                        rect.setWidth(maxColumns - lastCellIdx);
                        rect.setHeight(1);
                        merge.setPosition(rect);
                        sheet.getMerges().add(merge);
                    }
                }

                sheet.getRows().put(Integer.valueOf(currentRow), row);
                currentRow++;
            }

            int sectionEndRow = currentRow - 1;

            // Create named area for this section
            if (sectionStartRow <= sectionEndRow) {
                NamedItemCells namedItem = f.createNamedItemCells();
                RowsArea rowsArea = f.createRowsArea();
                rowsArea.setBegin(sectionStartRow);
                rowsArea.setEnd(sectionEndRow);
                namedItem.setArea(rowsArea);
                sheet.getNamedItems().put(sectionName, namedItem);
            }

            sectionSummaries.add(sectionName + " (" + rows.size() + " строк, стиль: " + sectionStyle + ")"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        totalRows = currentRow;

        try {
            if (!cellStyles.isEmpty()) {
                var written = SpreadsheetTemplateWriter.apply(sheet,
                        NativeContentModels.sheetPatch(Map.of("cells", cellStyles)), //$NON-NLS-1$
                        gateway.getV8ProjectManager().getProject(project).getVersion());
                if (written.hasError()) {
                    throw new IllegalArgumentException(written.error);
                }
            }
            byte[] content = serializeSpreadsheet(project, mxlPath, sheet);
            try (ByteArrayInputStream source = new ByteArrayInputStream(content)) {
                if (mxlFile.exists()) {
                    mxlFile.setContents(source, IResource.KEEP_HISTORY, null);
                } else {
                    mxlFile.create(source, false, null);
                }
            }
        } catch (Exception e) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Failed to save spreadsheet document: " + e.getMessage(), true, e); //$NON-NLS-1$
        }

        // Refresh and wait for importer sync
        refreshProjectSafely(project);
        try {
            IDtProjectManager projectManager = gateway.getDtProjectManager();
            IDtProject dtProject = projectManager.getDtProject(project);
            if (dtProject != null) {
                waitExportDerivedData(dtProject, opId, templateFqn);
            }
        } catch (Exception e) {
            LOG.debug("[%s] renderTemplate: derived data wait skipped: %s", opId, e.getMessage()); //$NON-NLS-1$
        }

        LOG.info("[%s] renderTemplate SUCCESS in %s template=%s rows=%d cols=%d", opId, //$NON-NLS-1$
                LogSanitizer.formatDuration(System.currentTimeMillis() - startedAt),
                templateFqn, Integer.valueOf(totalRows), Integer.valueOf(maxColumns));

        return new RenderTemplateResult(
                request.projectName(),
                templateFqn,
                mxlPath,
                totalRows,
                maxColumns,
                sectionSummaries,
                warnings);
    }

    /**
     * Inspect an existing spreadsheet template and return its cells and named areas.
     */
    public InspectTemplateResult inspectTemplate(InspectTemplateRequest request) {
        String opId = LogSanitizer.newId("inspect-tpl"); //$NON-NLS-1$
        request.validate();
        LOG.info("[%s] inspectTemplate START project=%s template=%s", //$NON-NLS-1$
                opId, request.projectName(), request.templateFqn());

        IProject project = requireProject(request.projectName());

        String templateFqn = request.templateFqn();
        String mxlPath = resolveSpreadsheetPath(project, templateFqn);

        // Determine template type from metadata
        String templateType = "SpreadsheetDocument"; //$NON-NLS-1$
        try {
            if (resolveTemplateMetadata(project, templateFqn) instanceof BasicTemplate bt
                    && bt.getTemplateType() != null) {
                templateType = bt.getTemplateType().getLiteral();
            }
        } catch (Exception e) {
            LOG.debug("[%s] inspectTemplate: could not resolve template type: %s", opId, e.getMessage()); //$NON-NLS-1$
        }

        // If DCS template, return minimal info
        if ("DataCompositionSchema".equals(templateType)) { //$NON-NLS-1$
            return new InspectTemplateResult(
                    request.projectName(), templateFqn, templateType,
                    mxlPath, 0, 0, List.of(), List.of());
        }

        if (mxlPath == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_NAME,
                    "Cannot resolve spreadsheet path from FQN: " + templateFqn, false); //$NON-NLS-1$
        }

        IFile mxlFile = project.getFile(mxlPath);
        if (!mxlFile.exists()) {
            return new InspectTemplateResult(
                    request.projectName(), templateFqn, templateType,
                    mxlPath, 0, 0, List.of(), List.of(List.of("(файл не найден)"))); //$NON-NLS-1$
        }

        SpreadsheetDocument sheet = null;
        try {
            URI fileUri = URI.createPlatformResourceURI(project.getName() + "/" + mxlPath, true); //$NON-NLS-1$
            IDtProject dtProject = gateway.getDtProjectManager().getDtProject(project);
            org.eclipse.emf.ecore.resource.Resource resource;
            if (mxlPath.endsWith(".mxlx")) { //$NON-NLS-1$
                try (InputStream input = mxlFile.getContents()) {
                    byte[] bytes = input.readNBytes(SpreadsheetMergeCodec.MAX_BYTES + 1);
                    if (bytes.length > SpreadsheetMergeCodec.MAX_BYTES) {
                        throw new IOException("Spreadsheet template exceeds 2 MiB"); //$NON-NLS-1$
                    }
                    resource = SpreadsheetMergeCodec.load(new String(bytes, StandardCharsets.UTF_8), dtProject, fileUri);
                }
            } else {
                MoxelResourceMxl legacyResource = new MoxelResourceMxl(fileUri);
                legacyResource.setDtProject(dtProject);
                legacyResource.load(Collections.emptyMap());
                resource = legacyResource;
            }
            if (resource.getContents().size() == 1 && resource.getContents().get(0) instanceof SpreadsheetDocument sd
                    && resource.getErrors().isEmpty()) {
                sheet = sd;
            }
        } catch (Exception e) {
            LOG.warn("[%s] inspectTemplate: failed to load spreadsheet: %s", opId, e.getMessage()); //$NON-NLS-1$
            return new InspectTemplateResult(
                    request.projectName(), templateFqn, templateType,
                    mxlPath, 0, 0, List.of(), List.of(List.of("(ошибка загрузки: " + e.getMessage() + ")"))); //$NON-NLS-1$ //$NON-NLS-2$
        }

        if (sheet == null) {
            return new InspectTemplateResult(
                    request.projectName(), templateFqn, templateType,
                    mxlPath, 0, 0, List.of(), List.of(List.of("(пустой документ)"))); //$NON-NLS-1$
        }

        // Extract grid
        int maxRow = 0;
        int maxCol = 0;
        for (Map.Entry<Integer, Row> entry : sheet.getRows()) {
            int rowIdx = entry.getKey().intValue();
            maxRow = Math.max(maxRow, rowIdx + 1);
            Row row = entry.getValue();
            for (Map.Entry<Integer, Cell> cellEntry : row.getCells()) {
                maxCol = Math.max(maxCol, cellEntry.getKey().intValue() + 1);
            }
        }

        List<List<String>> grid = new ArrayList<>();
        for (int r = 0; r < maxRow; r++) {
            Row row = sheet.getRows().get(Integer.valueOf(r));
            List<String> rowData = new ArrayList<>();
            for (int c = 0; c < maxCol; c++) {
                if (row == null) {
                    rowData.add(""); //$NON-NLS-1$
                    continue;
                }
                Cell cell = row.getCells().get(Integer.valueOf(c));
                if (cell == null) {
                    rowData.add(""); //$NON-NLS-1$
                    continue;
                }
                String cellStr = formatCellForInspection(cell);
                rowData.add(cellStr);
            }
            grid.add(rowData);
        }

        // Extract named areas
        List<Map<String, Object>> namedAreas = new ArrayList<>();
        for (Map.Entry<String, ?> entry : sheet.getNamedItems()) {
            String areaName = entry.getKey();
            Object namedItem = entry.getValue();
            Map<String, Object> areaInfo = new LinkedHashMap<>();
            areaInfo.put("name", areaName); //$NON-NLS-1$
            if (namedItem instanceof NamedItemCells nic && nic.getArea() instanceof RowsArea ra) {
                areaInfo.put("begin", Integer.valueOf(ra.getBegin())); //$NON-NLS-1$
                areaInfo.put("end", Integer.valueOf(ra.getEnd())); //$NON-NLS-1$
            }
            namedAreas.add(areaInfo);
        }

        LOG.info("[%s] inspectTemplate SUCCESS template=%s rows=%d cols=%d areas=%d", //$NON-NLS-1$
                opId, templateFqn, Integer.valueOf(maxRow), Integer.valueOf(maxCol),
                Integer.valueOf(namedAreas.size()));

        return new InspectTemplateResult(
                request.projectName(), templateFqn, templateType,
                mxlPath, maxRow, maxCol, namedAreas, grid);
    }

    private String formatCellForInspection(Cell cell) {
        if (cell.getParameter() != null && !cell.getParameter().isEmpty()) {
            return "[" + cell.getParameter() + "]"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (cell.getDetailParameter() != null && !cell.getDetailParameter().isEmpty()) {
            // Use same [Field] syntax as render_template expects — render auto-detects
            // detail vs document based on section name (СтрокаТаблицы)
            return "[" + cell.getDetailParameter() + "]"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (cell.getText() != null && cell.getText().getContent() != null
                && !cell.getText().getContent().isEmpty()) {
            // LocalString.getContent() is EMap<String, String> (language → text)
            // Try Russian first, then any available
            String ruText = cell.getText().getContent().get(RU_LANGUAGE);
            if (ruText != null && !ruText.isEmpty()) {
                return ruText;
            }
            for (Map.Entry<String, String> entry : cell.getText().getContent()) {
                if (entry.getValue() != null && !entry.getValue().isEmpty()) {
                    return entry.getValue();
                }
            }
        }
        return ""; //$NON-NLS-1$
    }

    /**
     * Resolve .mxl file path from template FQN.
     * FQN format: Document.ПеремещениеТоваров.Template.МакетПеремещения
     * Path: src/Documents/ПеремещениеТоваров/Templates/МакетПеремещения/Template.mxl
     */
    private String resolveSpreadsheetPath(IProject project, String templateFqn) {
        if (templateFqn == null || !templateFqn.contains(".Template.")) { //$NON-NLS-1$
            return null;
        }
        int templateIdx = templateFqn.indexOf(".Template."); //$NON-NLS-1$
        String parentFqn = templateFqn.substring(0, templateIdx);
        String templateName = templateFqn.substring(templateIdx + ".Template.".length()); //$NON-NLS-1$

        String topKind = topKindFromFqn(parentFqn);
        String topName = topNameFromFqn(parentFqn);
        if (topKind == null || topName == null) {
            return null;
        }
        String topFolder = tryMapTopFolder(topKind);
        if (topFolder == null) {
            return null;
        }
        String path = TemplateArtifact.SPREADSHEET.relativePath(topFolder, topName, templateName);
        String legacyPath = path.substring(0, path.lastIndexOf('/') + 1) + "Template.mxl"; //$NON-NLS-1$
        if (!project.getFile(path).exists() && project.getFile(legacyPath).exists()) {
            return legacyPath;
        }
        return path;
    }

    /** Canonical EDT source of a named spreadsheet, independent of the current export state. */
    public static String nativeSpreadsheetSourcePath(String templateFqn) {
        String[] parts = templateFqn.split("\\.", -1);
        if (parts.length == 2 && "CommonTemplate".equals(parts[0]) && MetadataNameValidator.isValidName(parts[1])) {
            return "src/CommonTemplates/" + parts[1] + "/" + TemplateArtifact.SPREADSHEET.fileName();
        }
        if (parts.length != 4 || !"Template".equals(parts[2])
                || !MetadataNameValidator.isValidName(parts[1]) || !MetadataNameValidator.isValidName(parts[3])) {
            return null;
        }
        String folder = tryMapTopFolder(parts[0]);
        return folder == null ? null : TemplateArtifact.SPREADSHEET.relativePath(folder, parts[1], parts[3]);
    }

    private MdObject resolveTemplateMetadata(IProject project, String templateFqn) {
        IExternalObjectProject externalProject = tryResolveExternalProject(project);
        if (externalProject != null) {
            return resolveExternalByFqn(externalProject, templateFqn);
        }
        Configuration configuration = gateway.getConfigurationProvider().getConfiguration(project);
        return configuration == null ? null : resolveByFqn(configuration, templateFqn);
    }

    @SuppressWarnings("unchecked")
    private List<List<String>> extractRows(Map<String, Object> section) {
        Object rowsObj = section.get("rows"); //$NON-NLS-1$
        if (!(rowsObj instanceof List<?> rowsList)) {
            return List.of();
        }
        List<List<String>> result = new ArrayList<>();
        for (Object rowObj : rowsList) {
            if (rowObj instanceof List<?> cellList) {
                List<String> cells = new ArrayList<>();
                for (Object cell : cellList) {
                    cells.add(cell == null ? "" : String.valueOf(cell)); //$NON-NLS-1$
                }
                result.add(cells);
            }
        }
        return result;
    }

    private String inferStyleFromSectionName(String name) {
        if (name == null) {
            return "default"; //$NON-NLS-1$
        }
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.contains("шапкатаблицы") || lower.contains("tableheader")) { //$NON-NLS-1$ //$NON-NLS-2$
            return "table-header"; //$NON-NLS-1$
        }
        if (lower.contains("строкатаблицы") || lower.contains("tablerow")) { //$NON-NLS-1$ //$NON-NLS-2$
            return "table-row"; //$NON-NLS-1$
        }
        if (lower.contains("подвал") || lower.contains("footer")) { //$NON-NLS-1$ //$NON-NLS-2$
            return "total-row"; //$NON-NLS-1$
        }
        if (lower.contains("заголовок") || lower.contains("title")) { //$NON-NLS-1$ //$NON-NLS-2$
            return "title"; //$NON-NLS-1$
        }
        return "default"; //$NON-NLS-1$
    }

    private List<String> buildModuleCandidates(ModuleTarget target, ModuleArtifactKind requestedKind) {
        if (isExternalMetadataOwnerClass(target.className())
                && requestedKind != ModuleArtifactKind.AUTO && requestedKind != ModuleArtifactKind.OBJECT) {
            throw new MetadataOperationException(MetadataOperationCode.INVALID_METADATA_KIND,
                    "An external report or processor root uses ObjectModule.bsl. Use module_kind=object or auto; "
                            + "for a form module, target the form FQN.", false); //$NON-NLS-1$
        }
        if (requestedKind == ModuleArtifactKind.RECORD_SET && !isRegisterModuleOwner(target.className())) {
            throw new MetadataOperationException(MetadataOperationCode.INVALID_METADATA_KIND,
                    "A record set module requires a register: " + target.className(), false); //$NON-NLS-1$
        }
        LinkedHashSet<String> candidates = new LinkedHashSet<>();
        String topFolder = tryMapTopFolder(target.topKind());
        if (isNestedCommandClass(target.className())) {
            if (target.nestedModuleName() == null || target.nestedModuleName().isBlank()
                    || topFolder == null || target.topName() == null
                    || (requestedKind != ModuleArtifactKind.AUTO && requestedKind != ModuleArtifactKind.COMMAND
                            && requestedKind != ModuleArtifactKind.MODULE)) {
                throw new MetadataOperationException(MetadataOperationCode.INVALID_METADATA_KIND,
                        "Cannot resolve command module path for object: " + target.className(), false); //$NON-NLS-1$
            }
            // A command shares its owner's .mdo resource, never its BSL module.
            return List.of("src/" + topFolder + "/" + target.topName() + "/Commands/" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + target.nestedModuleName() + "/CommandModule.bsl"); //$NON-NLS-1$
        }
        if (target.nestedModuleName() != null && topFolder != null && target.topName() != null) {
            String formsPath = "src/" + topFolder + "/" + target.topName() + "/Forms/" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + target.nestedModuleName() + "/Module.bsl"; //$NON-NLS-1$
            candidates.add(formsPath);
        }
        if (topFolder != null && target.topName() != null) {
            ModuleArtifactKind effectiveKind = target.nestedModuleName() != null ? ModuleArtifactKind.MODULE : requestedKind;
            String topPath = "src/" + topFolder + "/" + target.topName() + "/" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + moduleFileName(effectiveKind, target.className());
            if (target.nestedModuleName() == null) {
                candidates.add(topPath);
            }
        }

        String resourcePath = target.resourcePath();
        if (isUsableMetadataResourcePath(resourcePath)) {
            String normalized = resourcePath.replace('\\', '/');
            int slash = normalized.lastIndexOf('/');
            String dir = slash >= 0 ? normalized.substring(0, slash) : ""; //$NON-NLS-1$
            if (dir.isBlank()) {
                return List.copyOf(candidates);
            }
            String lower = normalized.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".form")) { //$NON-NLS-1$
                candidates.add(dir + "/Module.bsl"); //$NON-NLS-1$
            } else if (lower.endsWith(".mdo")) { //$NON-NLS-1$
                if (target.nestedModuleName() != null) {
                    candidates.add(dir + "/Forms/" + target.nestedModuleName() + "/Module.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
                } else {
                    candidates.add(dir + "/" + moduleFileName(requestedKind, target.className())); //$NON-NLS-1$
                }
            }
            if (target.nestedModuleName() == null) {
                candidates.add(dir + "/" + moduleFileName(requestedKind, target.className())); //$NON-NLS-1$
            }
        }
        return List.copyOf(candidates);
    }

    private boolean isNestedCommandClass(String className) {
        return className != null && className.endsWith("Command") && !"CommonCommand".equals(className); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private String nestedModuleName(MdObject object, String objectFqn) {
        return isNestedCommandClass(object.eClass().getName()) ? object.getName() : formNameFromFqn(objectFqn);
    }

    private boolean isUsableMetadataResourcePath(String resourcePath) {
        if (resourcePath == null || resourcePath.isBlank()) {
            return false;
        }
        String normalized = resourcePath.replace('\\', '/');
        if (normalized.startsWith("/")) { //$NON-NLS-1$
            normalized = normalized.substring(1);
        }
        if (!normalized.startsWith("src/")) { //$NON-NLS-1$
            return false;
        }
        String lower = normalized.toLowerCase(Locale.ROOT);
        return lower.endsWith(".mdo") || lower.endsWith(".form"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private String moduleFileName(ModuleArtifactKind kind, String className) {
        if (kind == ModuleArtifactKind.MODULE) {
            return "Module.bsl"; //$NON-NLS-1$
        }
        if (kind == ModuleArtifactKind.MANAGER) {
            return "ManagerModule.bsl"; //$NON-NLS-1$
        }
        if (kind == ModuleArtifactKind.OBJECT) {
            return "ObjectModule.bsl"; //$NON-NLS-1$
        }
        if (kind == ModuleArtifactKind.COMMAND) {
            return "CommandModule.bsl"; //$NON-NLS-1$
        }
        if ("CommonCommand".equals(className)) { //$NON-NLS-1$
            return "CommandModule.bsl"; //$NON-NLS-1$
        }
        if (kind == ModuleArtifactKind.RECORD_SET || isRegisterModuleOwner(className)) {
            return "RecordSetModule.bsl"; //$NON-NLS-1$
        }
        if ("CommonModule".equals(className) || "HTTPService".equals(className)
                || (className != null && className.contains("Form"))) { //$NON-NLS-1$
            return "Module.bsl"; //$NON-NLS-1$
        }
        return "ObjectModule.bsl"; //$NON-NLS-1$
    }

    private static boolean isRegisterModuleOwner(String className) {
        return "InformationRegister".equals(className) || "AccumulationRegister".equals(className)
                || "AccountingRegister".equals(className) || "CalculationRegister".equals(className);
    }

    private static String mapTopFolder(String topKind) {
        return switch (normalizeToken(topKind)) {
            case "catalog", "catalogs" -> "Catalogs"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "document", "documents" -> "Documents"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "informationregister", "informationregisters" -> "InformationRegisters"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "accumulationregister", "accumulationregisters" -> "AccumulationRegisters"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "accountingregister", "accountingregisters" -> "AccountingRegisters"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "calculationregister", "calculationregisters" -> "CalculationRegisters"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "commonmodule", "commonmodules" -> "CommonModules"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "commonattribute", "commonattributes" -> "CommonAttributes"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "enum", "enums" -> "Enums"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "report", "reports" -> "Reports"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "dataprocessor", "dataprocessors" -> "DataProcessors"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "externalreport", "externalreports" -> "ExternalReports"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "externaldataprocessor", "externaldataprocessors" -> "ExternalDataProcessors"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "constant", "constants" -> "Constants"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "commandgroup", "commandgroups" -> "CommandGroups"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "interface", "interfaces" -> "Interfaces"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "language", "languages" -> "Languages"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "style", "styles" -> "Styles"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "styleitem", "styleitems" -> "StyleItems"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "palettecolor", "palettecolors" -> "PaletteColors"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "sessionparameter", "sessionparameters" -> "SessionParameters"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "settingsstorage", "settingsstorages" -> "SettingsStorages"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "xdtopackage", "xdtopackages" -> "XDTOPackages"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "wsreference", "wsreferences" -> "WsReferences"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "role", "roles" -> "Roles"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "subsystem", "subsystems" -> "Subsystems"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "exchangeplan", "exchangeplans" -> "ExchangePlans"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "chartofaccounts", "chartsofaccounts" -> "ChartsOfAccounts"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "chartofcharacteristictypes", "chartsofcharacteristictypes" -> "ChartsOfCharacteristicTypes"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "chartofcalculationtypes", "chartsofcalculationtypes" -> "ChartsOfCalculationTypes"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "businessprocess", "businessprocesses" -> "BusinessProcesses"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "task", "tasks" -> "Tasks"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "commonform", "commonforms" -> "CommonForms"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "commoncommand", "commoncommands" -> "CommonCommands"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "commontemplate", "commontemplates" -> "CommonTemplates"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "commonpicture", "commonpictures" -> "CommonPictures"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "scheduledjob", "scheduledjobs" -> "ScheduledJobs"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "filtercriterion", "filtercriteria" -> "FilterCriteria"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "definedtype", "definedtypes" -> "DefinedTypes"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "sequence", "sequences" -> "Sequences"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "documentjournal", "documentjournals" -> "DocumentJournals"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "documentnumerator", "documentnumerators" -> "DocumentNumerators"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "eventsubscription", "eventsubscriptions" -> "EventSubscriptions"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "functionaloption", "functionaloptions" -> "FunctionalOptions"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "functionaloptionsparameter", "functionaloptionsparameters" -> "FunctionalOptionsParameters"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "webservice", "webservices" -> "WebServices"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "httpservice", "httpservices" -> "HTTPServices"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "externaldatasource", "externaldatasources" -> "ExternalDataSources"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "integrationservice", "integrationservices" -> "IntegrationServices"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "bot", "bots" -> "Bots"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "websocketclient", "websocketclients" -> "WebSocketClients"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            default -> throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_KIND,
                    "Unsupported top-level metadata kind: " + topKind, false); //$NON-NLS-1$
        };
    }

    private static String tryMapTopFolder(String topKind) {
        try {
            return mapTopFolder(topKind);
        } catch (MetadataOperationException e) {
            return null;
        }
    }

    private String topKindFromFqn(String fqn) {
        String[] parts = fqn != null ? fqn.split("\\.") : new String[0]; //$NON-NLS-1$
        return parts.length > 0 ? parts[0] : null;
    }

    private String topNameFromFqn(String fqn) {
        String[] parts = fqn != null ? fqn.split("\\.") : new String[0]; //$NON-NLS-1$
        return parts.length > 1 ? parts[1] : null;
    }

    private String formNameFromFqn(String fqn) {
        String[] parts = fqn != null ? fqn.split("\\.") : new String[0]; //$NON-NLS-1$
        for (int i = 2; i + 1 < parts.length; i += 2) {
            if ("form".equalsIgnoreCase(parts[i])) { //$NON-NLS-1$
                return parts[i + 1];
            }
        }
        return null;
    }

    private CreateFormRequest createFormRequestFromAddChild(AddMetadataChildRequest request) {
        if (!request.hasSingleName()) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_NAME,
                    "Form creation via add_metadata_child requires a single form name", false); //$NON-NLS-1$
        }
        Map<String, Object> properties = request.properties() == null ? Map.of() : request.properties();
        String usageValue = firstNonBlank(
                asString(pickFirst(properties, "form_usage", "formUsage")), //$NON-NLS-1$ //$NON-NLS-2$
                asString(pickFirst(properties, "usage"))); //$NON-NLS-1$
        Boolean managed = parseBooleanProperty(properties, "managed"); //$NON-NLS-1$
        Boolean setAsDefault = parseBooleanProperty(properties, "set_as_default", "setAsDefault", "default"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        Long waitMs = parseLongProperty(properties, "wait_ms", "waitMs"); //$NON-NLS-1$ //$NON-NLS-2$
        return new CreateFormRequest(
                request.projectName(),
                request.parentFqn(),
                request.name(),
                FormUsage.fromOptionalString(usageValue),
                managed,
                setAsDefault,
                request.synonym(),
                request.comment(),
                waitMs);
    }

    private FormUsage resolveEffectiveFormUsage(String ownerFqn, String requestedName, FormUsage requestedUsage) {
        String ownerType = topKindFromFqn(ownerFqn);
        if (requestedUsage != null) {
            return fitUsageToOwner(ownerType, requestedUsage, true);
        }
        FormUsage fromName = fitUsageToOwner(ownerType, detectUsageFromName(requestedName), false);
        if (fromName != null) {
            return fromName;
        }
        if (ownerType == null) {
            return FormUsage.AUXILIARY;
        }
        return switch (normalizeToken(ownerType)) {
            case "catalog", "document", "task", "businessprocess", "dataprocessor", "report", "externalreport", "externaldataprocessor" -> FormUsage.OBJECT; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
            case "enum", "informationregister", "accumulationregister", "accountingregister", "calculationregister" -> FormUsage.LIST; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            default -> FormUsage.AUXILIARY;
        };
    }

    /**
     * Fits a form role to the owner kind (the FQN head): OBJECT of an information register is its RECORD form;
     * RECORD elsewhere and OBJECT of an owner with list forms only are refused when {@code explicit}, dropped
     * (null, so the owner's usual role applies) when the role was only guessed from the form name.
     */
    private FormUsage fitUsageToOwner(String ownerType, FormUsage usage, boolean explicit) {
        if (usage == null || ownerType == null) {
            return usage;
        }
        String owner = normalizeToken(ownerType);
        boolean informationRegister = "informationregister".equals(owner); //$NON-NLS-1$
        if (usage == FormUsage.OBJECT && informationRegister) {
            return FormUsage.RECORD;
        }
        if (usage == FormUsage.RECORD && !informationRegister) {
            if (!explicit) {
                return null;
            }
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_FORM_USAGE,
                    "Form usage RECORD (форма записи, defaultRecordForm) есть только у регистра сведений; у " //$NON-NLS-1$
                            + ownerType + " основная форма объекта задаётся usage OBJECT", false); //$NON-NLS-1$
        }
        if (usage == FormUsage.OBJECT && ownerHasListFormsOnly(owner)) {
            if (!explicit) {
                return null;
            }
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_FORM_USAGE,
                    "Form usage OBJECT не поддерживается для " + ownerType //$NON-NLS-1$
                            + ": у него нет формы объекта или записи, только формы списка" //$NON-NLS-1$
                            + ("enum".equals(owner) ? " и выбора (usage LIST, CHOICE)" : " (usage LIST)") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                            + " и вспомогательные (AUXILIARY). Форма записи (RECORD) есть только у регистра сведений", //$NON-NLS-1$
                    false);
        }
        return usage;
    }

    /** Owners whose default form roles in the EDT model are list (and choice) forms only. */
    private static boolean ownerHasListFormsOnly(String normalizedOwnerType) {
        return switch (normalizedOwnerType) {
            case "enum", "accumulationregister", "accountingregister", "calculationregister" -> true; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            default -> false;
        };
    }

    private FormUsage detectUsageFromName(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        String normalized = normalizeToken(name);
        if (normalized.contains("выбора") || normalized.contains("choice")) { //$NON-NLS-1$ //$NON-NLS-2$
            return FormUsage.CHOICE;
        }
        if (normalized.contains("списка") || normalized.contains("list")) { //$NON-NLS-1$ //$NON-NLS-2$
            return FormUsage.LIST;
        }
        if (normalized.contains("записи") || normalized.contains("record")) {
            return FormUsage.RECORD;
        }
        if (normalized.contains("элемента") || normalized.contains("объекта") || normalized.contains("object")) { //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            return FormUsage.OBJECT;
        }
        return null;
    }

    private String resolveEffectiveFormName(String ownerFqn, String requestedName, FormUsage usage) {
        String trimmed = requestedName == null ? "" : requestedName.trim(); //$NON-NLS-1$
        String ownerType = topKindFromFqn(ownerFqn);
        if (trimmed.isBlank()) {
            return defaultFormName(ownerType, usage);
        }
        if (usage == FormUsage.OBJECT && isGenericObjectFormName(trimmed)) {
            if ("catalog".equals(normalizeToken(ownerType))) { //$NON-NLS-1$
                return "ФормаЭлемента"; //$NON-NLS-1$
            }
            if ("document".equals(normalizeToken(ownerType))) { //$NON-NLS-1$
                return "ФормаДокумента"; //$NON-NLS-1$
            }
        }
        return trimmed;
    }

    private String defaultFormName(String ownerType, FormUsage usage) {
        if (usage == FormUsage.RECORD) {
            return "ФормаЗаписи";
        }
        if (usage == FormUsage.LIST) {
            return "ФормаСписка"; //$NON-NLS-1$
        }
        if (usage == FormUsage.CHOICE) {
            return "ФормаВыбора"; //$NON-NLS-1$
        }
        if (usage == FormUsage.OBJECT) {
            if ("catalog".equals(normalizeToken(ownerType))) { //$NON-NLS-1$
                return "ФормаЭлемента"; //$NON-NLS-1$
            }
            if ("document".equals(normalizeToken(ownerType))) { //$NON-NLS-1$
                return "ФормаДокумента"; //$NON-NLS-1$
            }
            return "ФормаОбъекта"; //$NON-NLS-1$
        }
        return "Форма"; //$NON-NLS-1$
    }

    private boolean isGenericObjectFormName(String name) {
        String normalized = normalizeToken(name);
        return normalized.equals(normalizeToken("ФормаОбъекта")) //$NON-NLS-1$
                || normalized.equals(normalizeToken("ObjectForm")) //$NON-NLS-1$
                || normalized.equals(normalizeToken("Object")); //$NON-NLS-1$
    }

    private boolean resolveDefaultBinding(Boolean requestedSetAsDefault, FormUsage usage, String ownerFqn, boolean externalProject) {
        String ownerType = normalizeToken(topKindFromFqn(ownerFqn));
        if (externalProject || "externalreport".equals(ownerType) || "externaldataprocessor".equals(ownerType)) {
            return Boolean.TRUE.equals(requestedSetAsDefault) && usage == FormUsage.OBJECT;
        }
        if (usage == FormUsage.AUXILIARY) {
            return false;
        }
        return requestedSetAsDefault == null || requestedSetAsDefault.booleanValue();
    }

    private FormArtifactPaths waitForFormMaterialization(
            IProject project,
            String ownerFqn,
            String formName,
            long waitMs,
            String opId
    ) {
        String ownerMdoPath = resolveOwnerMdoWorkspacePath(project, ownerFqn);
        if (ownerMdoPath == null) {
            String topKind = topKindFromFqn(ownerFqn);
            String topName = topNameFromFqn(ownerFqn);
            if (topKind == null || topName == null) {
                throw new MetadataOperationException(
                        MetadataOperationCode.INVALID_FORM_USAGE,
                        "Invalid owner FQN for form materialization: " + ownerFqn, false); //$NON-NLS-1$
            }
            String topFolder = tryMapTopFolder(topKind);
            if (topFolder == null) {
                throw new MetadataOperationException(
                        MetadataOperationCode.INVALID_FORM_USAGE,
                        "Cannot resolve owner .mdo path for form materialization: " + ownerFqn, false); //$NON-NLS-1$
            }
            ownerMdoPath = "src/" + topFolder + "/" + topName + "/" + topName + ".mdo"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        IFile ownerMdoFile = project.getFile(ownerMdoPath);

        // EDT-EXPORT-307: trigger BM-to-disk export for the owner before polling,
        // otherwise the form entry may exist only in BM and never appear on disk.
        try {
            String topLevelFqn = extractTopLevelFqn(ownerFqn);
            forceExportTopLevelObject(project, topLevelFqn, opId);
        } catch (RuntimeException e) {
            LOG.warn("[%s] pre-poll forceExport failed for %s, will still poll: %s", //$NON-NLS-1$
                    opId, ownerFqn, e.getMessage());
        }

        long startedAt = System.currentTimeMillis();
        long deadline = startedAt + waitMs;

        while (System.currentTimeMillis() < deadline) {
            refreshFileSafely(ownerMdoFile);

            String ownerContent = readFileSafely(ownerMdoFile);
            if (ownerContent == null) {
                ownerContent = readFileFromDiskSafely(ownerMdoFile);
            }
            boolean formEntryInOwner = containsFormEntryInOwnerMdo(ownerContent, formName);
            if (formEntryInOwner) {
                String diagnostics = "materialized in " //$NON-NLS-1$
                        + LogSanitizer.formatDuration(System.currentTimeMillis() - startedAt)
                        + ", storage=embedded-in-owner-mdo" //$NON-NLS-1$
                        + ", ownerMdo=" + toAbsolutePath(ownerMdoFile); //$NON-NLS-1$
                return new FormArtifactPaths(
                        toAbsolutePath(ownerMdoFile),
                        null,
                        diagnostics);
            }
            try {
                Thread.sleep(FORM_MATERIALIZATION_POLL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new MetadataOperationException(
                        MetadataOperationCode.EDT_TRANSACTION_FAILED,
                        "Interrupted while waiting form materialization for " + ownerFqn + ".Form." + formName, true, e); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }

        String ownerContent = readFileSafely(ownerMdoFile);
        if (ownerContent == null) {
            ownerContent = readFileFromDiskSafely(ownerMdoFile);
        }
        boolean formEntryInOwner = containsFormEntryInOwnerMdo(ownerContent, formName);
        String diagnostics = "timeout=" + waitMs //$NON-NLS-1$
                + "ms, ownerMdo=" + toAbsolutePath(ownerMdoFile) //$NON-NLS-1$
                + ", ownerMdoExists=" + ownerMdoFile.exists() //$NON-NLS-1$
                + ", ownerHasFormEntry=" + formEntryInOwner; //$NON-NLS-1$
        throw new MetadataOperationException(
                MetadataOperationCode.FORM_MATERIALIZATION_TIMEOUT,
                "Form created in BM but artifacts are not materialized: " + diagnostics, true); //$NON-NLS-1$
    }

    private boolean containsFormEntryInOwnerMdo(String ownerContent, String formName) {
        if (ownerContent == null || ownerContent.isBlank() || formName == null || formName.isBlank()) {
            return false;
        }
        String lower = ownerContent.toLowerCase(Locale.ROOT);
        String expectedNameTag = "<name>" + formName.toLowerCase(Locale.ROOT) + "</name>"; //$NON-NLS-1$ //$NON-NLS-2$
        int fromIndex = 0;
        while (true) {
            int start = lower.indexOf("<forms", fromIndex); //$NON-NLS-1$
            if (start < 0) {
                return false;
            }
            int end = lower.indexOf("</forms>", start); //$NON-NLS-1$
            if (end < 0) {
                return false;
            }
            int endExclusive = end + "</forms>".length(); //$NON-NLS-1$
            String formsBlock = lower.substring(start, endExclusive);
            if (formsBlock.contains(expectedNameTag)) {
                return true;
            }
            fromIndex = endExclusive;
        }
    }

    private String toAbsolutePath(IFile file) {
        if (file == null) {
            return null;
        }
        if (file.getLocation() != null) {
            return file.getLocation().toOSString();
        }
        return file.getFullPath() != null ? file.getFullPath().toString() : null;
    }

    private String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private Object pickFirst(Map<String, Object> properties, String... keys) {
        if (properties == null || properties.isEmpty()) {
            return null;
        }
        for (String key : keys) {
            if (properties.containsKey(key)) {
                return properties.get(key);
            }
        }
        return null;
    }

    private Boolean parseBooleanProperty(Map<String, Object> properties, String... keys) {
        Object raw = pickFirst(properties, keys);
        if (raw == null) {
            return null;
        }
        if (raw instanceof Boolean bool) {
            return bool;
        }
        if (raw instanceof Number number) {
            return number.intValue() != 0;
        }
        String value = String.valueOf(raw).trim().toLowerCase(Locale.ROOT);
        if ("true".equals(value) || "1".equals(value)) { //$NON-NLS-1$ //$NON-NLS-2$
            return Boolean.TRUE;
        }
        if ("false".equals(value) || "0".equals(value)) { //$NON-NLS-1$ //$NON-NLS-2$
            return Boolean.FALSE;
        }
        throw new MetadataOperationException(
                MetadataOperationCode.INVALID_PROPERTY_VALUE,
                "Invalid boolean value for " + String.join("/", keys) + ": " + raw, false); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private Long parseLongProperty(Map<String, Object> properties, String... keys) {
        Object raw = pickFirst(properties, keys);
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.valueOf(String.valueOf(raw).trim());
        } catch (NumberFormatException e) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    "Invalid numeric value for " + String.join("/", keys) + ": " + raw, false); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    private String toProjectRelativePath(IProject project, URI uri) {
        if (project == null || uri == null) {
            return null;
        }
        String platformPath = uri.toPlatformString(true);
        if (platformPath != null && !platformPath.isBlank()) {
            String normalized = platformPath.replace('\\', '/');
            String prefix = "/" + project.getName() + "/"; //$NON-NLS-1$ //$NON-NLS-2$
            if (normalized.startsWith(prefix)) {
                return normalized.substring(prefix.length());
            }
            return normalized.startsWith("/") ? normalized.substring(1) : normalized; //$NON-NLS-1$
        }
        String uriPath = uri.path();
        if (uriPath == null || uriPath.isBlank()) {
            return null;
        }
        String normalized = uriPath.replace('\\', '/');
        String prefix = "/" + project.getName() + "/"; //$NON-NLS-1$ //$NON-NLS-2$
        if (normalized.startsWith(prefix)) {
            return normalized.substring(prefix.length());
        }
        return normalized.startsWith("/") ? normalized.substring(1) : normalized; //$NON-NLS-1$
    }

    private void createParentsIfMissing(IFile file) throws CoreException {
        if (file == null) {
            return;
        }
        IContainer parent = file.getParent();
        if (parent instanceof IFolder folder) {
            createFolderChain(folder);
        }
    }

    private void createFolderChain(IFolder folder) throws CoreException {
        IContainer parent = folder.getParent();
        if (parent instanceof IFolder parentFolder && !parentFolder.exists()) {
            createFolderChain(parentFolder);
        }
        if (!folder.exists()) {
            folder.create(true, true, null);
        }
    }

    private record ChildCreation(String firstFqn, List<MetadataOperationResult.ChildBatchItem> batchItems) {}

    private ChildCreation createGenericChild(
            Configuration configuration,
            AddMetadataChildRequest request,
            IBmPlatformTransaction transaction,
            Map<String, TypeItem> preResolvedTypes
    ) {
        LOG.debug("createGenericChild parent=%s childKind=%s name=%s", // $NON-NLS-1$
                request.parentFqn(), request.childKind(), request.name());
        MdObject parent = resolveByFqn(configuration, request.parentFqn());
        if (parent == null) {
            LOG.warn("createGenericChild parent not found: %s", request.parentFqn()); //$NON-NLS-1$
            throw new MetadataOperationException(
                    MetadataOperationCode.METADATA_PARENT_NOT_FOUND,
                    "Parent not found: " + request.parentFqn(), false); //$NON-NLS-1$
        }
        LOG.debug("createGenericChild resolved parent class=%s name=%s", // $NON-NLS-1$
                parent.eClass().getName(), parent.getName());

        MetadataChildKind effectiveKind = normalizeChildKind(parent, request.childKind());
        rejectUnsupportedChildKind(parent, effectiveKind);
        return createGenericChildForResolvedParent(
                configuration,
                parent,
                request,
                transaction,
                preResolvedTypes,
                effectiveKind);
    }

    /**
     * Fails fast with an actionable message for parent kinds whose children are not modelled as
     * plain containment children creatable via {@code add_metadata_child}. Without this guard a
     * request such as {@code HTTPService.X.Template.Y} resolves the parent (so it is no longer a
     * "parent not found"), then fails deep inside the EMF factory with a cryptic message. These
     * objects (HTTP service URL templates and their methods, web service operations) require a
     * dedicated child-kind that is not implemented yet.
     */
    private void rejectUnsupportedChildKind(MdObject parent, MetadataChildKind kind) {
        if (parent == null) {
            return;
        }
        String parentClass = normalizeToken(parent.eClass().getName());
        if ("httpservice".equals(parentClass) && kind != MetadataChildKind.HTTP_URL_TEMPLATE) { //$NON-NLS-1$
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "An HTTP service only contains URL templates, so child_kind=" + kind //$NON-NLS-1$
                            + " cannot be created on it. Use child_kind=URLTemplate here, then " //$NON-NLS-1$
                            + "child_kind=HTTPMethod with parent_fqn=<service>.URLTemplate.<name>.", false); //$NON-NLS-1$
        }
        if ("urltemplate".equals(parentClass) && kind != MetadataChildKind.HTTP_METHOD) { //$NON-NLS-1$
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "A URL template only contains HTTP methods, so child_kind=" + kind //$NON-NLS-1$
                            + " cannot be created on it. Use child_kind=HTTPMethod.", false); //$NON-NLS-1$
        }
        if (HttpServiceChildProperties.applies(kind)
                && !"httpservice".equals(parentClass) && !"urltemplate".equals(parentClass)) { //$NON-NLS-1$ //$NON-NLS-2$
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "child_kind=" + kind + " is only valid under an HTTPService or URLTemplate parent, not " //$NON-NLS-1$ //$NON-NLS-2$
                            + parent.eClass().getName() + ".", false); //$NON-NLS-1$
        }
        if ("webservice".equals(parentClass)) { //$NON-NLS-1$
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "WebService children (operations) are not supported via add_metadata_child yet, so child_kind=" //$NON-NLS-1$
                            + kind + " cannot be created on a web service.", false); //$NON-NLS-1$
        }
    }

    private static boolean supportsExternalChild(MetadataChildKind kind) {
        return kind == MetadataChildKind.ATTRIBUTE
                || kind == MetadataChildKind.TABULAR_SECTION
                || kind == MetadataChildKind.TEMPLATE;
    }

    private ChildCreation createGenericChildInExternalProject(
            IProject project,
            AddMetadataChildRequest request,
            IBmPlatformTransaction transaction,
            Map<String, TypeItem> preResolvedTypes
    ) {
        MetadataChildKind requestedKind = request.childKind();
        if (!supportsExternalChild(requestedKind)) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_KIND,
                    "External project add_metadata_child supports ATTRIBUTE, TABULAR_SECTION and TEMPLATE", //$NON-NLS-1$
                    false); //$NON-NLS-1$
        }
        IExternalObjectProject externalProject = resolveExternalProject(project);
        MdObject parent = resolveExternalByFqn(externalProject, request.parentFqn());
        if (parent == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.METADATA_PARENT_NOT_FOUND,
                    "Parent not found in external project: " + request.parentFqn(),
                    false); //$NON-NLS-1$
        }
        MdObject txParent = toTransactionMdObject(transaction, parent);
        if (txParent == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Cannot attach external parent into transaction: " + request.parentFqn(),
                    false); //$NON-NLS-1$
        }
        MetadataChildKind effectiveKind = normalizeChildKind(txParent, request.childKind());
        return createGenericChildForResolvedParent(
                null,
                txParent,
                request,
                transaction,
                preResolvedTypes,
                effectiveKind);
    }

    private ChildCreation createGenericChildForResolvedParent(
            Configuration configuration,
            MdObject parent,
            AddMetadataChildRequest request,
            IBmPlatformTransaction transaction,
            Map<String, TypeItem> preResolvedTypes,
            MetadataChildKind effectiveKind
    ) {
        List<MetadataOperationResult.ChildBatchItem> outcomes = new ArrayList<>();
        // Defence in depth: the validation service already refuses a batch for these kinds, but the
        // mutation must never fall through to addChildrenBatch and create fieldless HTTP children.
        HttpServiceChildProperties.rejectBatch(effectiveKind, request.properties());
        if (HttpServiceChildProperties.applies(effectiveKind) && !request.hasSingleName()) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_NAME,
                    "child_kind=" + effectiveKind.getDisplayName() + " requires an explicit name", false); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (request.hasSingleName()) {
            validateReservedChildName(parent, effectiveKind, request.name());
            MdObject child = effectiveKind == MetadataChildKind.FORM
                    ? createFormByParent(parent)
                    : createChildByFactory(parent, effectiveKind);
            LOG.debug("createGenericChild created child class=%s", child.eClass().getName()); //$NON-NLS-1$
            setCommonProperties(child, request.name(), request.synonym(), request.comment(), configuration);
            initializeFormIfNeeded(child);
            initializeTemplateIfNeeded(child, request.properties());
            initializeHttpServiceChildIfNeeded(child, effectiveKind, request.properties());
            ensureUuidsRecursively(child, "child", request.parentFqn()); //$NON-NLS-1$
            addChildToParent(parent, child, effectiveKind);
            nativeCreation.fillReferences(child);
            applyDefaultTypeIfNeeded(
                    configuration,
                    child,
                    effectiveKind,
                    request.properties(),
                    preResolvedTypes,
                    transaction,
                    request.parentFqn(),
                    request.name(),
                    Set.of("children", "attributes")); //$NON-NLS-1$ //$NON-NLS-2$
            outcomes.add(new MetadataOperationResult.ChildBatchItem(null,
                    buildChildFqn(request.parentFqn(), effectiveKind, request.name()), true, null));
        }
        Map<String, Object> properties = request.properties();
        Object rawChildren = properties == null ? null : properties.get("children"); //$NON-NLS-1$
        if (rawChildren == null && properties != null && effectiveKind == MetadataChildKind.ATTRIBUTE) {
            rawChildren = properties.get("attributes"); //$NON-NLS-1$
        }
        boolean batchRequested = rawChildren instanceof List<?> entries && !entries.isEmpty();
        if (batchRequested) {
            addChildrenBatch(configuration, parent, effectiveKind, (List<?>) rawChildren,
                    request.parentFqn(), preResolvedTypes, transaction, outcomes);
        }
        String firstFqn = outcomes.stream().filter(MetadataOperationResult.ChildBatchItem::created)
                .map(MetadataOperationResult.ChildBatchItem::fqn).findFirst().orElse(null);
        if (firstFqn == null) {
            List<String> existing = outcomes.stream().filter(item -> "already_exists".equals(item.reason()))
                    .map(MetadataOperationResult.ChildBatchItem::fqn).toList();
            if (!existing.isEmpty()) {
                throw new MetadataOperationException(MetadataOperationCode.METADATA_ALREADY_EXISTS,
                        "No child created. Existing children left unchanged: " + String.join(", ", existing), false);
            }
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_NAME,
                    "Invalid metadata child name: " + request.name(), false); //$NON-NLS-1$
        }
        return new ChildCreation(firstFqn, batchRequested ? List.copyOf(outcomes) : List.of());
    }

    private MetadataChildKind normalizeChildKind(MdObject parent, MetadataChildKind kind) {
        if (parent == null || kind == null) {
            return kind;
        }
        if ("Enum".equals(parent.eClass().getName()) && kind == MetadataChildKind.REQUISITE) { //$NON-NLS-1$
            LOG.info("normalizeChildKind: remap REQUISITE -> ENUM_VALUE for parent Enum"); //$NON-NLS-1$
            return MetadataChildKind.ENUM_VALUE;
        }
        return kind == MetadataChildKind.REQUISITE ? MetadataChildKind.ATTRIBUTE : kind;
    }

    private MdObject createFormByParent(MdObject parent) {
        String parentClass = parent.eClass().getName();
        String factoryMethod = switch (parentClass) {
            case "ExternalReport" -> "createReportForm"; //$NON-NLS-1$ //$NON-NLS-2$
            case "ExternalDataProcessor" -> "createDataProcessorForm"; //$NON-NLS-1$ //$NON-NLS-2$
            default -> formOwnerStrategy.resolveFactoryMethod(parentClass);
        };
        MdObject created = invokeFactory(factoryMethod);
        if (created == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_KIND,
                    "Cannot create form by factory method: " + factoryMethod, false); //$NON-NLS-1$
        }
        return nativeCreation.create(created.eClass(), parent);
    }

    private void initializeFormIfNeeded(MdObject child) {
        if (!(child instanceof BasicForm basicForm)) {
            return;
        }
        if (basicForm.getFormType() == null) {
            basicForm.setFormType(FormType.MANAGED);
        }
        // The platform treats an empty usePurposes list as "no purposes": the server
        // part of an extension form is silently not activated (OnCreateAtServer is
        // never called). EDT UI always creates forms with both purposes set.
        if (basicForm.getUsePurposes().isEmpty()) {
            basicForm.getUsePurposes().add(ApplicationUsePurpose.PERSONAL_COMPUTER);
            basicForm.getUsePurposes().add(ApplicationUsePurpose.MOBILE_DEVICE);
        }
    }

    /**
     * Applies the exact URL template path, or the HTTP verb and handler, onto a freshly created
     * child. The payload has already been canonicalized by {@link HttpServiceChildProperties} when
     * the validation token was minted, so this cannot silently accept a different shape.
     */
    private void initializeHttpServiceChildIfNeeded(
            MdObject child,
            MetadataChildKind kind,
            Map<String, Object> properties
    ) {
        if (!HttpServiceChildProperties.applies(kind)) {
            return;
        }
        if (child instanceof URLTemplate urlTemplate) {
            String template = HttpServiceChildProperties.resolveTemplate(properties);
            urlTemplate.setTemplate(template);
            LOG.debug("initializeHttpServiceChildIfNeeded: URLTemplate %s template=%s", //$NON-NLS-1$
                    child.getName(), template);
            return;
        }
        if (child instanceof com._1c.g5.v8.dt.metadata.mdclass.Method method) {
            HTTPMethod verb = HttpServiceChildProperties.resolveVerb(properties);
            String handler = HttpServiceChildProperties.resolveHandler(properties);
            method.setHttpMethod(verb);
            method.setHandler(handler);
            LOG.debug("initializeHttpServiceChildIfNeeded: Method %s verb=%s handler=%s", //$NON-NLS-1$
                    child.getName(), verb.getLiteral(), handler);
            return;
        }
        throw new MetadataOperationException(
                MetadataOperationCode.INVALID_METADATA_KIND,
                "Expected an EDT URLTemplate or Method for child_kind=" + kind + " but the factory produced " //$NON-NLS-1$ //$NON-NLS-2$
                        + child.eClass().getName(), false);
    }

    private void initializeTemplateIfNeeded(MdObject child, Map<String, Object> properties) {
        if (!(child instanceof BasicTemplate template)) {
            return;
        }
        TemplateType templateType = resolveTemplateType(properties);
        template.setTemplateType(templateType);
        LOG.debug("initializeTemplateIfNeeded: type=%s for template %s", templateType, child.getName()); //$NON-NLS-1$
    }

    private TemplateType resolveTemplateType(Map<String, Object> properties) {
        return TemplateArtifact.resolveType(properties);
    }

    private void initializeFormForRequest(MdObject child, CreateFormRequest request) {
        initializeFormIfNeeded(child);
        if (!(child instanceof BasicForm basicForm)) {
            return;
        }
        if (!request.managedEnabled()) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_FORM_USAGE,
                    "Only managed forms are supported in MVP", false); //$NON-NLS-1$
        }
        basicForm.setFormType(FormType.MANAGED);
    }

    private void bindDefaultForm(MdObject owner, MdObject form, FormUsage usage, String opId) {
        String setter = formOwnerStrategy.resolveDefaultSetter(owner.eClass().getName(), usage);
        if (setter == null) {
            return;
        }
        Method targetMethod = findCompatibleSetter(owner.getClass(), setter, form.getClass());
        if (targetMethod == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_FORM_USAGE,
                    "Form usage " + usage + " is not supported for owner " + owner.eClass().getName(), false); //$NON-NLS-1$ //$NON-NLS-2$
        }
        try {
            targetMethod.invoke(owner, form);
            LOG.debug("[%s] Bound default form via %s for owner=%s form=%s", opId, setter, //$NON-NLS-1$
                    owner.eClass().getName(), form.getName());
        } catch (ReflectiveOperationException e) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Failed to bind default form via " + setter + ": " + e.getMessage(), false, e); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    private void populateFormContent(
            IProject project,
            IBmPlatformTransaction transaction,
            MdObject owner,
            MdObject form,
            Configuration configuration,
            FormUsage usage,
            String opId
    ) {
        if (!(form instanceof BasicForm basicForm)) {
            return;
        }
        try {
            Bundle formBundle = requireBundle(FORM_BUNDLE_ID);
            Class<?> formTypeClass = loadBundleClass(formBundle, FORM_GENERATOR_TYPE_CLASS);
            Class<?> formGeneratorClass = loadBundleClass(formBundle, FORM_GENERATOR_CLASS);
            Class<?> formFieldGeneratorClass = loadBundleClass(formBundle, FORM_FIELD_GENERATOR_CLASS);
            Class<?> formFieldInfoClass = loadBundleClass(formBundle, FORM_FIELD_INFO_CLASS);

            Bundle platformBundle = requireBundle(PLATFORM_BUNDLE_ID);
            Class<?> versionClass = loadBundleClass(platformBundle, VERSION_CLASS);

            Object injector = resolveFormInjector(formBundle);
            Object formGenerator = resolveInjectorService(injector, formGeneratorClass);
            Object formFieldGenerator = resolveInjectorService(injector, formFieldGeneratorClass);

            Object generatorFormType = resolveFormGeneratorType(owner, usage, formTypeClass);
            ScriptVariant scriptVariant = resolveScriptVariant(configuration);
            String languageCode = resolveLanguageCode(scriptVariant);
            Object runtimeVersion = resolveRuntimeVersion(configuration, versionClass, opId);

            Method getFieldsMethod = formFieldGeneratorClass.getMethod(
                    "getFormGeneratorFields", //$NON-NLS-1$
                    MdObject.class,
                    formTypeClass,
                    ScriptVariant.class,
                    versionClass);
            Object formFieldInfo = getFieldsMethod.invoke(
                    formFieldGenerator,
                    owner,
                    generatorFormType,
                    scriptVariant,
                    runtimeVersion);
            if (formFieldInfo == null) {
                throw new MetadataOperationException(
                        MetadataOperationCode.EDT_TRANSACTION_FAILED,
                        "EDT form generator returned null FormFieldInfo for " + owner.eClass().getName(), false); //$NON-NLS-1$
            }

            Method generateFormMethod = formGeneratorClass.getMethod(
                    "generateForm", //$NON-NLS-1$
                    MdObject.class,
                    BasicForm.class,
                    formTypeClass,
                    ScriptVariant.class,
                    String.class,
                    versionClass,
                    formFieldInfoClass,
                    Integer.class,
                    com._1c.g5.v8.dt.metadata.mdclass.InterfaceCompatibilityMode.class);
            Object generatedForm = generateFormMethod.invoke(
                    formGenerator,
                    owner,
                    basicForm,
                    generatorFormType,
                    scriptVariant,
                    languageCode,
                    runtimeVersion,
                    formFieldInfo,
                    Integer.valueOf(1),
                    configuration != null ? configuration.getInterfaceCompatibilityMode() : null);
            if (generatedForm == null) {
                throw new MetadataOperationException(
                        MetadataOperationCode.EDT_TRANSACTION_FAILED,
                        "EDT form generator returned null form model for " + basicForm.getName(), false); //$NON-NLS-1$
            }

            Method setMdForm = generatedForm.getClass().getMethod("setMdForm", BasicForm.class); //$NON-NLS-1$
            setMdForm.invoke(generatedForm, basicForm);
            if (generatedForm instanceof Form generatedManagedForm) {
                normalizeGeneratedFormRootGrouping(generatedManagedForm);
            }
            linkGeneratedFormToTransaction(project, transaction, basicForm, generatedForm, opId);

            LOG.debug("[%s] Form content generated via EDT IFormGenerator: owner=%s form=%s usage=%s formType=%s", // $NON-NLS-1$
                    opId,
                    owner.eClass().getName(),
                    basicForm.getName(),
                    usage,
                    String.valueOf(generatorFormType));
        } catch (MetadataOperationException e) {
            throw e;
        } catch (ReflectiveOperationException e) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                    "EDT form generator is unavailable: " + e.getMessage(), false, e); //$NON-NLS-1$
        } catch (RuntimeException e) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Failed to generate form content: " + e.getMessage(), false, e); //$NON-NLS-1$
        }
    }

    static void normalizeGeneratedFormRootGrouping(Form form) {
        // The EDT generator can use automatic modes that 1C 8.3.27 rejects in the root XML Group.
        if (isAutomaticFormRootGrouping(form.getGroup())) {
            form.setGroup(FormChildrenGroup.VERTICAL);
        }
    }

    private static boolean isAutomaticFormRootGrouping(Object group) {
        return group == FormChildrenGroup.AUTO || group == FormChildrenGroup.AUTO_SCREEN_TYPE_SENSITIVE;
    }

    private void linkGeneratedFormToTransaction(
            IProject project,
            IBmPlatformTransaction transaction,
            BasicForm basicForm,
            Object generatedForm,
            String opId
    ) throws ReflectiveOperationException {
        if (!(generatedForm instanceof EObject generatedFormEObject) || !(generatedForm instanceof IBmObject generatedFormBm)) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Generated form is not BM EObject: " + generatedForm.getClass().getName(), false); //$NON-NLS-1$
        }
        String externalFqn = gateway.getTopObjectFqnGenerator()
                .generateExternalPropertyFqn(basicForm, MdClassPackage.Literals.BASIC_FORM__FORM);
        if (externalFqn == null || externalFqn.isBlank()) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Cannot generate external FQN for BasicForm.form", false); //$NON-NLS-1$
        }
        IBmNamespace namespace = gateway.getBmModelManager().getBmNamespace(project);
        if (namespace == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                    "Cannot resolve BM namespace for project: " + project.getName(), false); //$NON-NLS-1$
        }

        Object transactionForm = generatedForm;
        if (generatedFormBm.bmGetEngine() == null) {
            transaction.attachTopObject(namespace, generatedFormBm, externalFqn);
            transactionForm = transaction.getTopObjectByFqn(namespace, externalFqn);
        } else {
            Object txForm = transaction.toTransactionObject(generatedFormEObject);
            if (txForm != null) {
                transactionForm = txForm;
            }
        }
        bindBasicFormReference(basicForm, transactionForm, opId, externalFqn);
    }

    private void bindBasicFormReference(BasicForm basicForm, Object formObject, String opId, String externalFqn)
            throws ReflectiveOperationException {
        for (Method method : BasicForm.class.getMethods()) {
            if (!"setForm".equals(method.getName()) || method.getParameterCount() != 1) { //$NON-NLS-1$
                continue;
            }
            if (method.getParameterTypes()[0].isInstance(formObject)) {
                method.invoke(basicForm, formObject);
                LOG.debug("[%s] Attached generated form to transaction: basicForm=%s externalFqn=%s formClass=%s", //$NON-NLS-1$
                        opId,
                        basicForm.getName(),
                        externalFqn,
                        formObject.getClass().getName());
                return;
            }
        }
        throw new MetadataOperationException(
                MetadataOperationCode.EDT_TRANSACTION_FAILED,
                "BasicForm.setForm compatible setter not found for generated form class: "
                        + formObject.getClass().getName(),
                false); //$NON-NLS-1$
    }

    private Object resolveFormGeneratorType(MdObject owner, FormUsage usage, Class<?> formTypeClass) {
        String typeName = switch (usage) {
            case OBJECT -> "OBJECT"; //$NON-NLS-1$
            case RECORD -> "RECORD";
            case LIST -> "LIST"; //$NON-NLS-1$
            case CHOICE -> "CHOICE"; //$NON-NLS-1$
            case AUXILIARY -> inferAuxiliaryFormType(owner);
        };
        @SuppressWarnings({ "unchecked", "rawtypes" })
        Object enumValue = Enum.valueOf((Class<? extends Enum>) formTypeClass.asSubclass(Enum.class), typeName);
        return enumValue;
    }

    private String inferAuxiliaryFormType(MdObject owner) {
        if (owner == null || owner.eClass() == null) {
            return "GENERIC"; //$NON-NLS-1$
        }
        String ownerType = owner.eClass().getName();
        return switch (ownerType) {
            case "Configuration" -> "GENERIC";
            case "Report" -> "REPORT"; //$NON-NLS-1$ //$NON-NLS-2$
            case "ExternalReport" -> "REPORT"; //$NON-NLS-1$ //$NON-NLS-2$
            case "Enum", "InformationRegister", "AccumulationRegister", "AccountingRegister", "CalculationRegister" -> "LIST"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            default -> "OBJECT"; //$NON-NLS-1$
        };
    }

    private ScriptVariant resolveScriptVariant(Configuration configuration) {
        ScriptVariant variant = configuration != null ? configuration.getScriptVariant() : null;
        return variant == null ? ScriptVariant.RUSSIAN : variant;
    }

    private String resolveLanguageCode(ScriptVariant scriptVariant) {
        if (scriptVariant == ScriptVariant.ENGLISH) {
            return EN_LANGUAGE;
        }
        return RU_LANGUAGE;
    }

    private Object resolveRuntimeVersion(Configuration configuration, Class<?> versionClass, String opId)
            throws ReflectiveOperationException {
        if (configuration != null && configuration.getCompatibilityMode() != null) {
            try {
                Method parseCompatibilityMode = versionClass.getMethod(
                        "parseCompatibilityMode", configuration.getCompatibilityMode().getClass()); //$NON-NLS-1$
                Object parsed = parseCompatibilityMode.invoke(null, configuration.getCompatibilityMode());
                if (parsed != null) {
                    return parsed;
                }
            } catch (ReflectiveOperationException e) {
                LOG.debug("[%s] Failed to parse compatibility mode, fallback to LATEST: %s", opId, e.getMessage()); //$NON-NLS-1$
            }
        }
        return versionClass.getField("LATEST").get(null); //$NON-NLS-1$
    }

    private ModuleTarget resolveModuleTarget(IProject project, Configuration configuration, String objectFqn) {
        IExternalObjectProject externalProject = tryResolveExternalProject(project);
        if (externalProject != null) {
            MdObject object = resolveExternalByFqn(externalProject, objectFqn);
            if (object == null) {
                return null;
            }
            URI uri = BmObjectHelper.safeUri(object);
            return new ModuleTarget(
                    object.eClass().getName(),
                    toProjectRelativePath(project, uri),
                    topKindFromFqn(objectFqn),
                    topNameFromFqn(objectFqn),
                    nestedModuleName(object, objectFqn));
        }
        return executeRead(project, tx -> {
            Configuration txConfiguration = toTransactionConfigurationOrNull(tx, configuration);
            if (txConfiguration == null) {
                return null;
            }
            MdObject resolved = resolveByFqn(txConfiguration, objectFqn);
            if (resolved == null) {
                return null;
            }
            URI uri = BmObjectHelper.safeUri(resolved);
            return new ModuleTarget(
                    resolved.eClass().getName(),
                    toProjectRelativePath(project, uri),
                    topKindFromFqn(objectFqn),
                    topNameFromFqn(objectFqn),
                    nestedModuleName(resolved, objectFqn));
        });
    }

    private MdObject resolveOwnerForMutation(
            IProject project,
            IBmPlatformTransaction transaction,
            Configuration txConfiguration,
            String ownerFqn
    ) {
        if (txConfiguration != null) {
            MdObject owner = resolveByFqn(txConfiguration, ownerFqn);
            if (owner != null) {
                return owner;
            }
        }
        IExternalObjectProject externalProject = tryResolveExternalProject(project);
        if (externalProject == null) {
            return null;
        }
        MdObject owner = resolveExternalByFqn(externalProject, ownerFqn);
        return toTransactionMdObject(transaction, owner);
    }

    private MdObject resolveObjectForTransaction(
            IProject project,
            IBmPlatformTransaction transaction,
            Configuration txConfiguration,
            String fqn
    ) {
        if (txConfiguration != null) {
            MdObject resolved = resolveByFqn(txConfiguration, fqn);
            if (resolved != null) {
                return resolved;
            }
        }
        IExternalObjectProject externalProject = tryResolveExternalProject(project);
        if (externalProject == null) {
            return null;
        }
        MdObject resolvedExternal = resolveExternalByFqn(externalProject, fqn);
        MdObject txObject = toTransactionMdObject(transaction, resolvedExternal);
        return txObject != null ? txObject : resolvedExternal;
    }

    private Configuration toTransactionConfigurationOrNull(IBmPlatformTransaction transaction, Configuration configuration) {
        if (transaction == null || configuration == null) {
            return null;
        }
        try {
            return transaction.toTransactionObject(configuration);
        } catch (RuntimeException e) {
            LOG.debug("toTransactionConfigurationOrNull failed: %s", e.getMessage()); //$NON-NLS-1$
            return null;
        }
    }

    private Configuration toTransactionConfigurationOrNull(IBmTransaction transaction, Configuration configuration) {
        if (transaction == null || configuration == null) {
            return null;
        }
        try {
            return transaction.toTransactionObject(configuration);
        } catch (RuntimeException e) {
            LOG.debug("toTransactionConfigurationOrNull failed: %s", e.getMessage()); //$NON-NLS-1$
            return null;
        }
    }

    private IBmPlatformTransaction asPlatformTransaction(IBmTransaction transaction) {
        return transaction instanceof IBmPlatformTransaction platformTransaction ? platformTransaction : null;
    }

    private boolean isExternalMetadataOwner(MdObject owner) {
        return owner != null && owner.eClass() != null && isExternalMetadataOwnerClass(owner.eClass().getName());
    }

    private static boolean isExternalMetadataOwnerClass(String className) {
        return "ExternalReport".equals(className) || "ExternalDataProcessor".equals(className); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private Object resolveFormInjector(Bundle formBundle) throws ReflectiveOperationException {
        return EdtPluginInjectorLocator.formInjector();
    }

    private Object resolvePluginInjector(Bundle bundle, String pluginClassName) throws ReflectiveOperationException {
        return EdtPluginInjectorLocator.pluginInjector(bundle.getSymbolicName(), pluginClassName);
    }

    private Object resolveInjectorService(Object injector, Class<?> serviceClass) throws ReflectiveOperationException {
        return EdtPluginInjectorLocator.service(injector, serviceClass);
    }

    private Bundle requireBundle(String bundleId) {
        Bundle bundle = Platform.getBundle(bundleId);
        if (bundle == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                    "Required EDT bundle is unavailable: " + bundleId, false); //$NON-NLS-1$
        }
        return bundle;
    }

    private Class<?> loadBundleClass(Bundle bundle, String className) throws ClassNotFoundException {
        return bundle.loadClass(className);
    }

    private Method findCompatibleSetter(Class<?> ownerClass, String methodName, Class<?> argumentType) {
        for (Method method : ownerClass.getMethods()) {
            if (!methodName.equals(method.getName()) || method.getParameterCount() != 1) {
                continue;
            }
            Class<?> parameterType = method.getParameterTypes()[0];
            if (parameterType.isAssignableFrom(argumentType)) {
                return method;
            }
        }
        return null;
    }

    private IExternalObjectProject resolveExternalProject(IProject project) {
        if (project == null || !project.exists()) {
            throw new MetadataOperationException(
                    MetadataOperationCode.PROJECT_NOT_FOUND,
                    "Project not found: " + (project != null ? project.getName() : "null"), //$NON-NLS-1$ //$NON-NLS-2$
                    false);
        }
        try {
            if (gateway.getV8ProjectManager().getProject(project) instanceof IExternalObjectProject externalProject) {
                return externalProject;
            }
        } catch (RuntimeException e) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EXTERNAL_OBJECT_API_UNAVAILABLE,
                    "Cannot resolve external project handle: " + e.getMessage(),
                    false,
                    e); //$NON-NLS-1$
        }
        throw new MetadataOperationException(
                MetadataOperationCode.INVALID_METADATA_KIND,
                "Project is not an external-object project: " + project.getName(),
                false); //$NON-NLS-1$
    }

    private IExternalObjectProject tryResolveExternalProject(IProject project) {
        try {
            return resolveExternalProject(project);
        } catch (MetadataOperationException e) {
            return null;
        }
    }

    private MdObject resolveExternalByFqn(IExternalObjectProject externalProject, String fqn) {
        if (externalProject == null || fqn == null || fqn.isBlank()) {
            return null;
        }
        String[] parts = fqn.split("\\."); //$NON-NLS-1$
        if (parts.length < 2) {
            throw new MetadataOperationException(
                    MetadataOperationCode.METADATA_PARENT_NOT_FOUND,
                    "Parent FQN must be <Type>.<Name>[.<Marker>.<Name>...]",
                    false); //$NON-NLS-1$
        }

        MdObject current = null;
        String typeToken = normalizeToken(parts[0]);
        String nameToken = parts[1];
        for (MdObject candidate : externalProject.getExternalObjects(MdObject.class)) {
            if (candidate == null || candidate.getName() == null) {
                continue;
            }
            if (!candidate.getName().equalsIgnoreCase(nameToken)) {
                continue;
            }
            if (matchesExternalTopType(typeToken, candidate.eClass().getName())) {
                current = candidate;
                break;
            }
        }
        if (current == null) {
            return null;
        }
        for (int i = 2; i < parts.length; i += 2) {
            if (i + 1 >= parts.length) {
                throw new MetadataOperationException(
                        MetadataOperationCode.METADATA_PARENT_NOT_FOUND,
                        "Nested FQN segments must be marker/name pairs: " + fqn,
                        false); //$NON-NLS-1$
            }
            current = findNestedChild(current, parts[i], parts[i + 1]);
            if (current == null) {
                return null;
            }
        }
        return current;
    }

    private boolean matchesExternalTopType(String expectedTypeToken, String actualClassName) {
        if (expectedTypeToken == null || expectedTypeToken.isBlank()) {
            return true;
        }
        String actual = normalizeToken(actualClassName);
        if (expectedTypeToken.equals(actual)) {
            return true;
        }
        if ("externalreport".equals(expectedTypeToken)) { //$NON-NLS-1$
            return "externalreport".equals(actual); //$NON-NLS-1$
        }
        if ("externaldataprocessor".equals(expectedTypeToken)) { //$NON-NLS-1$
            return "externaldataprocessor".equals(actual); //$NON-NLS-1$
        }
        if ("report".equals(expectedTypeToken) || "отчет".equals(expectedTypeToken) || "отчёт".equals(expectedTypeToken)) { //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            return "externalreport".equals(actual); //$NON-NLS-1$
        }
        if ("dataprocessor".equals(expectedTypeToken) || "обработка".equals(expectedTypeToken)) { //$NON-NLS-1$ //$NON-NLS-2$
            return "externaldataprocessor".equals(actual); //$NON-NLS-1$
        }
        return false;
    }

    private MdObject toTransactionMdObject(IBmPlatformTransaction transaction, MdObject object) {
        if (transaction == null || object == null) {
            return null;
        }
        try {
            EObject mapped = transaction.toTransactionObject(object);
            if (mapped instanceof MdObject mdObject) {
                return mdObject;
            }
        } catch (RuntimeException e) {
            LOG.debug("toTransactionMdObject via toTransactionObject failed: %s", e.getMessage()); //$NON-NLS-1$
        }
        URI uri = EcoreUtil.getURI(object);
        if (uri == null) {
            return null;
        }
        try {
            EObject byUri = transaction.getObjectByUri(uri);
            if (byUri instanceof MdObject mdObject) {
                return mdObject;
            }
        } catch (RuntimeException e) {
            LOG.debug("toTransactionMdObject via getObjectByUri failed: %s", e.getMessage()); //$NON-NLS-1$
        }
        try {
            EObject external = transaction.getExternalObjectByUri(uri);
            if (external instanceof MdObject mdObject) {
                return mdObject;
            }
        } catch (RuntimeException e) {
            LOG.debug("toTransactionMdObject via getExternalObjectByUri failed: %s", e.getMessage()); //$NON-NLS-1$
        }
        return null;
    }

    private MdObject resolvePropertyTarget(Configuration configuration, String fqn) {
        Configuration root = ConfigurationRootResolver.resolve(configuration, fqn);
        return root != null ? root : resolveByFqn(configuration, fqn, isNestedSubsystemPath(fqn));
    }

    private boolean isNestedSubsystemPath(String fqn) {
        String[] parts = fqn == null ? new String[0] : fqn.split("\\.", 4); //$NON-NLS-1$
        if (parts.length < 3) {
            return false;
        }
        String marker = normalizeToken(parts[2]);
        if (!"subsystem".equals(marker) && !"subsystems".equals(marker)) { //$NON-NLS-1$ //$NON-NLS-2$
            return false;
        }
        return switch (normalizeToken(parts[0])) {
            case "subsystem", "subsystems", "подсистема", "подсистемы" -> true; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            default -> false;
        };
    }

    private record NestedSubsystemExport(String fqn, UUID uuid, IFile source) { }

    private NestedSubsystemExport nestedSubsystemExport(IProject project, MdObject target, String requestedFqn,
            IQualifiedNameFilePathConverter paths) {
        if (!(target instanceof Subsystem) || !(target instanceof IBmObject bmObject)) {
            throw new MetadataOperationException(MetadataOperationCode.METADATA_NOT_FOUND,
                    "Metadata object not found: " + requestedFqn, false); //$NON-NLS-1$
        }
        String nativeFqn = BmObjectHelper.safeTopFqn(bmObject);
        if (!bmObject.bmIsTop() || nativeFqn.isBlank() || target.getUuid() == null) {
            throw new MetadataOperationException(MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Cannot identify the nested subsystem export target: " + requestedFqn, false); //$NON-NLS-1$
        }
        // A BM object's EMF resource need not be its exported .mdo. Use the same mapping as EDT's exporter.
        IPath path = paths.getFilePath(nativeFqn, target.eClass());
        if (path == null || path.isAbsolute() || path.getDevice() != null || path.segmentCount() < 3
                || !"src".equals(path.segment(0)) || !"mdo".equals(path.getFileExtension())) { //$NON-NLS-1$ //$NON-NLS-2$
            throw new MetadataOperationException(MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "EDT did not map the nested subsystem to a project source file: " + requestedFqn, false); //$NON-NLS-1$
        }
        IFile file = project.getFile(path);
        if (!file.exists() || file.isLinked(IResource.CHECK_ANCESTORS)) {
            throw new MetadataOperationException(MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Cannot verify the nested subsystem source in this project: " + requestedFqn, false); //$NON-NLS-1$
        }
        return new NestedSubsystemExport(nativeFqn, target.getUuid(), file);
    }

    /** Resolve the complete path for semantic reference searches using the metadata editor's resolver. */
    public MdObject resolveReferenceTarget(Configuration configuration, String fqn) {
        return resolveByFqn(configuration, fqn, true);
    }

    private MdObject resolveByFqn(Configuration configuration, String fqn) {
        return resolveByFqn(configuration, fqn, false);
    }

    private MdObject resolveByFqn(Configuration configuration, String fqn, boolean followSubsystemReferences) {
        LOG.debug("resolveByFqn: %s", fqn); //$NON-NLS-1$
        String[] parts = fqn != null ? fqn.split("\\.", followSubsystemReferences ? -1 : 0) : new String[0]; //$NON-NLS-1$
        if (parts.length < 2) {
            throw new MetadataOperationException(
                    MetadataOperationCode.METADATA_PARENT_NOT_FOUND,
                    "Parent FQN must be <Type>.<Name>[.<Marker>.<Name>...]", false); //$NON-NLS-1$
        }

        MdObject current = findTopLevel(configuration, parts[0], parts[1]);
        LOG.debug("resolveByFqn top-level type=%s name=%s found=%s", // $NON-NLS-1$
                parts[0], parts[1], current != null);
        if (current == null) {
            return null;
        }
        for (int i = 2; i < parts.length; i += 2) {
            if (i + 1 >= parts.length) {
                throw new MetadataOperationException(
                        MetadataOperationCode.METADATA_PARENT_NOT_FOUND,
                        "Nested FQN segments must be marker/name pairs: " + fqn, false); //$NON-NLS-1$
            }
            String marker = parts[i];
            String name = parts[i + 1];
            MdObject child = followSubsystemReferences
                    ? MetadataConfigurationCollections.findNestedSubsystem(current, normalizeToken(marker), name) : null;
            current = child == null ? findNestedChild(current, marker, name) : child;
            LOG.debug("resolveByFqn nested marker=%s name=%s found=%s", marker, name, current != null); //$NON-NLS-1$
            if (current == null) {
                return null;
            }
        }
        return current;
    }

    private String resolveOwnerMdoWorkspacePath(IProject project, String ownerFqn) {
        if (project == null || ownerFqn == null || ownerFqn.isBlank()) {
            return null;
        }
        IExternalObjectProject externalProject = tryResolveExternalProject(project);
        if (externalProject != null) {
            MdObject owner = resolveExternalByFqn(externalProject, ownerFqn);
            URI ownerUri = BmObjectHelper.safeUri(owner);
            if (owner == null || ownerUri == null) {
                return null;
            }
            String resourcePath = toProjectRelativePath(project, ownerUri);
            if (isUsableMetadataResourcePath(resourcePath) && resourcePath.toLowerCase(Locale.ROOT).endsWith(".mdo")) { //$NON-NLS-1$
                return resourcePath;
            }
            return null;
        }
        IConfigurationProvider configurationProvider = gateway.getConfigurationProvider();
        Configuration configuration = configurationProvider.getConfiguration(project);
        if (configuration == null) {
            return null;
        }
        return executeRead(project, transaction -> {
            Configuration txConfiguration = toTransactionConfigurationOrNull(transaction, configuration);
            if (txConfiguration == null) {
                return null;
            }
            MdObject owner = resolveByFqn(txConfiguration, ownerFqn);
            URI ownerUri = BmObjectHelper.safeUri(owner);
            if (owner == null || ownerUri == null) {
                return null;
            }
            String candidate = toProjectRelativePath(project, ownerUri);
            return isUsableMetadataResourcePath(candidate)
                    && candidate.toLowerCase(Locale.ROOT).endsWith(".mdo") ? candidate : null;
        });
    }

    private MdObject findTopLevel(Configuration configuration, String type, String name) {
        MetadataKind kind;
        try {
            kind = MetadataKind.fromString(type);
        } catch (MetadataOperationException e) {
            LOG.debug("findTopLevel: unsupported top-level type token: %s", type); //$NON-NLS-1$
            return null;
        }
        for (MdObject object : topLevelCollectionForKind(configuration, kind)) {
            if (name.equalsIgnoreCase(object.getName())) {
                return object;
            }
        }
        return null;
    }

    /**
     * Standard attribute (Владелец, Родитель, Наименование, …) resolved together with its owner.
     */
    private record StandardAttributeTarget(MdObject parent, String parentFqn, EObject attribute, String name) {
    }

    /**
     * Resolves {@code <Owner>.StandardAttribute.<Name>}, e.g. {@code Catalog.Контрагенты.StandardAttribute.Владелец}.
     *
     * <p>Standard attributes are plain EObjects inside the {@code standardAttributes} feature, not
     * MdObjects, so the generic {@link #resolveByFqn} walker never reaches them and update_metadata
     * answered METADATA_NOT_FOUND. 1С:АПК rules 86 and 347 demand a synonym on exactly those
     * attributes, so they have to be addressable.</p>
     *
     * <p>Returns {@code null} when the FQN is not a standard-attribute one, so the caller falls back
     * to the regular metadata path.</p>
     */
    private StandardAttributeTarget resolveStandardAttributeTarget(Configuration configuration, String fqn,
            IProject project, boolean createOverride) {
        if (fqn == null || fqn.isBlank()) {
            return null;
        }
        String[] parts = fqn.split("\\."); //$NON-NLS-1$
        int markerIndex = -1;
        for (int i = 2; i < parts.length; i++) {
            String token = normalizeToken(parts[i]);
            if ("standardattribute".equals(token) //$NON-NLS-1$
                    || "standardattributes".equals(token) //$NON-NLS-1$
                    || "стандартныйреквизит".equals(token)) { //$NON-NLS-1$
                markerIndex = i;
                break;
            }
        }
        if (markerIndex < 0) {
            return null;
        }
        if (markerIndex != parts.length - 2) {
            throw new MetadataOperationException(
                    MetadataOperationCode.METADATA_PARENT_NOT_FOUND,
                    "StandardAttribute FQN must be <Owner>.StandardAttribute.<Name>: " + fqn, false); //$NON-NLS-1$
        }
        String parentFqn = String.join(".", List.of(parts).subList(0, markerIndex)); //$NON-NLS-1$
        String requestedName = parts[markerIndex + 1];
        MdObject parent = resolveByFqn(configuration, parentFqn);
        if (parent == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.METADATA_PARENT_NOT_FOUND,
                    "Owner object not found: " + parentFqn, false); //$NON-NLS-1$
        }
        EStructuralFeature feature = parent.eClass().getEStructuralFeature("standardAttributes"); //$NON-NLS-1$
        if (feature == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.METADATA_NOT_FOUND,
                    parent.eClass().getName() + " has no standard attributes: " + parentFqn, false); //$NON-NLS-1$
        }
        String canonicalRequested = canonicalAttributeToken(requestedName);
        List<String> available = new ArrayList<>();
        Object rawValues = parent.eGet(feature);
        if (rawValues instanceof Collection<?> values) {
            for (Object value : values) {
                if (!(value instanceof EObject attribute)) {
                    continue;
                }
                String name = readStandardAttributeName(attribute);
                if (name == null || name.isBlank()) {
                    continue;
                }
                available.add(name);
                if (canonicalAttributeToken(name).equals(canonicalRequested)) {
                    LOG.debug("resolveStandardAttributeTarget: %s -> %s", fqn, name); //$NON-NLS-1$
                    return new StandardAttributeTarget(parent, parentFqn, attribute, name);
                }
            }
        }
        if (createOverride && rawValues instanceof List<?> values && parent instanceof FieldSource fieldSource) {
            for (var field : fieldSource.getFields()) {
                if (field.getSourceTypes().contains(SourceType.STANDARD_FIELDS)) {
                    available.add(field.getName());
                    if (canonicalAttributeToken(field.getName()).equals(canonicalRequested)) {
                        var version = gateway.resolvePlatformVersion(project);
                        if (version == null) {
                            throw new MetadataOperationException(MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                                    "Cannot resolve platform version for standard attribute: " + fqn, false); //$NON-NLS-1$
                        }
                        StandardAttribute attribute = StandardAttributeUtil.getDefault(field, version);
                        @SuppressWarnings("unchecked")
                        List<StandardAttribute> attributes = (List<StandardAttribute>) values;
                        attributes.add(attribute);
                        return new StandardAttributeTarget(parent, parentFqn, attribute, attribute.getName());
                    }
                }
            }
        }
        // The list of what IS there beats a bare "not found": standard attributes only materialize
        // in .mdo once customized, and RU/EN spelling differs per object kind.
        throw new MetadataOperationException(
                MetadataOperationCode.METADATA_NOT_FOUND,
                "Standard attribute not found: " + requestedName + " in " + parentFqn //$NON-NLS-1$ //$NON-NLS-2$
                        + ". Available: " + String.join(", ", available), false); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private String readStandardAttributeName(EObject attribute) {
        EStructuralFeature nameFeature = attribute.eClass().getEStructuralFeature("name"); //$NON-NLS-1$
        if (nameFeature == null) {
            return null;
        }
        Object raw = attribute.eGet(nameFeature);
        return raw instanceof String name ? name : null;
    }

    private String canonicalAttributeToken(String name) {
        String normalized = normalizeToken(name);
        return ATTRIBUTE_NAME_ALIASES.getOrDefault(normalized, normalized);
    }

    /**
     * Applies {@code set}/{@code unset} to a standard attribute. Localized string maps (synonym,
     * toolTip) go through the same EMap patch as regular objects; everything else is a scalar
     * feature. Renaming is rejected: the name of a standard attribute belongs to the platform.
     */
    private void applyStandardAttributeChanges(StandardAttributeTarget target, Map<String, Object> changes) {
        Map<String, Object> setChanges = asMap(changes.get("set")); //$NON-NLS-1$
        List<?> unsetChanges = changes.get("unset") instanceof List<?> list ? list : List.of(); //$NON-NLS-1$
        if (changes.get("children_ops") != null) { //$NON-NLS-1$
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "Standard attributes have no children: children_ops is not supported", false); //$NON-NLS-1$
        }
        if (setChanges.isEmpty() && unsetChanges.isEmpty()) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "changes must include set and/or unset", false); //$NON-NLS-1$
        }

        for (Map.Entry<String, Object> entry : setChanges.entrySet()) {
            String key = entry.getKey();
            if (key == null || key.isBlank()) {
                continue;
            }
            if ("name".equalsIgnoreCase(key)) { //$NON-NLS-1$
                throw new MetadataOperationException(
                        MetadataOperationCode.INVALID_METADATA_CHANGE,
                        "Renaming a standard attribute is not supported", false); //$NON-NLS-1$
            }
            EMap<String, String> localized = localizedStringFeature(target.attribute(), key);
            if (localized != null) {
                applyEMapStringPatch(localized, entry.getValue(), key);
                continue;
            }
            applySimpleFeatureValue(target.attribute(), key, entry.getValue());
        }

        for (Object rawKey : unsetChanges) {
            String key = rawKey == null ? null : String.valueOf(rawKey);
            if (key == null || key.isBlank()) {
                continue;
            }
            EMap<String, String> localized = localizedStringFeature(target.attribute(), key);
            if (localized != null) {
                localized.removeKey(RU_LANGUAGE);
                continue;
            }
            applySimpleFeatureValue(target.attribute(), key, null);
        }
    }

    @SuppressWarnings("unchecked")
    private EMap<String, String> localizedStringFeature(EObject target, String key) {
        EStructuralFeature feature = resolveStructuralFeatureIgnoreCase(target, key);
        if (feature == null) {
            return null;
        }
        Object value = target.eGet(feature);
        return value instanceof EMap<?, ?> map ? (EMap<String, String>) map : null;
    }

    private MdObject findNestedChild(MdObject parent, String marker, String childName) {
        String normalizedMarker = normalizeToken(marker);
        for (EStructuralFeature feature : parent.eClass().getEAllStructuralFeatures()) {
            if (!(feature instanceof EReference reference) || !reference.isContainment() || !reference.isMany()) {
                continue;
            }
            @SuppressWarnings("unchecked")
            Collection<Object> values = (Collection<Object>) parent.eGet(feature);
            if (values == null) {
                continue;
            }
            for (Object value : values) {
                if (!(value instanceof MdObject child)) {
                    continue;
                }
                if (!childName.equalsIgnoreCase(child.getName())) {
                    continue;
                }
                if (matchesMarker(normalizedMarker, feature.getName(), child.eClass().getName())) {
                    return child;
                }
            }
        }
        return null;
    }

    private boolean matchesMarker(String marker, String featureName, String className) {
        if (marker == null || marker.isBlank()) {
            return true;
        }
        String normalizedFeature = normalizeToken(featureName);
        String singularFeature = singularize(normalizedFeature);
        String normalizedClass = normalizeToken(className);
        String shortClass = normalizeToken(extractShortClassMarker(className));
        return marker.equals(normalizedFeature)
                || marker.equals(singularFeature)
                || marker.equals(normalizedClass)
                || marker.equals(shortClass);
    }

    private String extractShortClassMarker(String className) {
        String normalized = className != null ? className : ""; //$NON-NLS-1$
        String[] tails = {
                "Attribute", "TabularSection", "Command", "Form", "Template", "Dimension", "Resource", "Requisite", "EnumValue" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$ //$NON-NLS-9$
        };
        for (String tail : tails) {
            if (normalized.endsWith(tail)) {
                return tail;
            }
        }
        return normalized;
    }

    private MdObject createChildByFactory(MdObject parent, MetadataChildKind kind) {
        String childSuffix = kind.getDisplayName();
        List<String> candidates = new ArrayList<>();
        candidates.add("create" + parent.eClass().getName() + childSuffix); //$NON-NLS-1$
        addExternalParentFactoryFallbacks(parent, childSuffix, candidates);

        String shortParent = parent.eClass().getName();
        int nestedPos = indexOfNestedSuffix(shortParent, kind);
        if (nestedPos > 0) {
            candidates.add("create" + shortParent.substring(nestedPos) + childSuffix); //$NON-NLS-1$
        }
        candidates.add("create" + childSuffix); //$NON-NLS-1$

        for (String methodName : candidates) {
            LOG.debug("Trying MdClassFactory method: %s", methodName); //$NON-NLS-1$
            MdObject created = invokeFactory(methodName);
            if (created != null) {
                LOG.debug("Factory method resolved: %s -> %s", methodName, created.eClass().getName()); //$NON-NLS-1$
                return nativeCreation.create(created.eClass(), parent);
            }
        }

        throw new MetadataOperationException(
                MetadataOperationCode.INVALID_METADATA_KIND,
                "Cannot create child kind " + kind + " for parent " + parent.eClass().getName(), false); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private void addExternalParentFactoryFallbacks(MdObject parent, String childSuffix, List<String> candidates) {
        if (parent == null || parent.eClass() == null || childSuffix == null || candidates == null) {
            return;
        }
        String parentClass = parent.eClass().getName();
        if ("ExternalReport".equals(parentClass)) { //$NON-NLS-1$
            candidates.add("createReport" + childSuffix); //$NON-NLS-1$
            return;
        }
        if ("ExternalDataProcessor".equals(parentClass)) { //$NON-NLS-1$
            candidates.add("createDataProcessor" + childSuffix); //$NON-NLS-1$
        }
    }

    private int indexOfNestedSuffix(String name, MetadataChildKind kind) {
        String[] suffixes = {"TabularSection", "Attribute", "Command", "Form", "Template", "Dimension", "Resource", "Requisite", "EnumValue"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$ //$NON-NLS-9$
        String own = kind.getDisplayName();
        for (String suffix : suffixes) {
            if (!suffix.equals(own)) {
                int idx = name.indexOf(suffix);
                if (idx > 0) {
                    return idx;
                }
            }
        }
        return -1;
    }

    private MdObject invokeFactory(String methodName) {
        try {
            Method method = MdClassFactory.class.getMethod(methodName);
            Object result = method.invoke(MdClassFactory.eINSTANCE);
            if (result instanceof MdObject object) {
                return object;
            }
            return null;
        } catch (NoSuchMethodException e) {
            return null;
        } catch (Exception e) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Failed to invoke factory method " + methodName + ": " + e.getMessage(), false, e); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    private void addChildToParent(MdObject parent, MdObject child, MetadataChildKind kind) {
        EReference reference = resolveTargetReference(parent, child, kind);
        if (reference == null) {
            LOG.error("No containment reference for parent=%s child=%s kind=%s", // $NON-NLS-1$
                    parent.eClass().getName(), child.eClass().getName(), kind);
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_KIND,
                    "Parent " + parent.eClass().getName() + " does not support child " + kind, false); //$NON-NLS-1$ //$NON-NLS-2$
        }
        @SuppressWarnings("unchecked")
        List<MdObject> container = (List<MdObject>) parent.eGet(reference);
        if (containsMdObjectName(container, child.getName())) {
            LOG.warn("Child already exists under reference=%s childName=%s", reference.getName(), child.getName()); //$NON-NLS-1$
            throw new MetadataOperationException(
                    MetadataOperationCode.METADATA_ALREADY_EXISTS,
                    "Child already exists: " + child.getName(), false); //$NON-NLS-1$
        }
        LOG.debug("Adding child to reference=%s parent=%s child=%s", // $NON-NLS-1$
                reference.getName(), parent.getName(), child.getName());
        container.add(child);
    }

    private EReference resolveTargetReference(MdObject parent, MdObject child, MetadataChildKind kind) {
        String normalizedKind = normalizeToken(kind.getDisplayName());
        for (EStructuralFeature feature : parent.eClass().getEAllStructuralFeatures()) {
            if (!(feature instanceof EReference reference) || !reference.isContainment() || !reference.isMany()) {
                continue;
            }
            String featureName = normalizeToken(reference.getName());
            String singular = singularize(featureName);
            if (!normalizedKind.equals(featureName) && !normalizedKind.equals(singular)) {
                continue;
            }
            if (reference.getEReferenceType().isSuperTypeOf(child.eClass())) {
                return reference;
            }
        }

        for (EStructuralFeature feature : parent.eClass().getEAllStructuralFeatures()) {
            if (!(feature instanceof EReference reference) || !reference.isContainment() || !reference.isMany()) {
                continue;
            }
            if (reference.getEReferenceType().isSuperTypeOf(child.eClass())) {
                return reference;
            }
        }
        return null;
    }

    private void addChildrenBatch(
            Configuration configuration,
            MdObject parent,
            MetadataChildKind kind,
            List<?> entries,
            String parentFqn,
            Map<String, TypeItem> preResolvedTypes,
            IBmPlatformTransaction transaction,
            List<MetadataOperationResult.ChildBatchItem> outcomes
    ) {
        for (int index = 0; index < entries.size(); index++) {
            if (!(entries.get(index) instanceof Map<?, ?> rawMap)) {
                outcomes.add(new MetadataOperationResult.ChildBatchItem(index, null, false, "invalid_entry"));
                continue;
            }
            String name = asString(rawMap.get("name")); //$NON-NLS-1$
            if (!MetadataNameValidator.isValidName(name)) {
                outcomes.add(new MetadataOperationResult.ChildBatchItem(index, null, false, "invalid_name"));
                continue;
            }
            validateReservedChildName(parent, kind, name);
            MdObject child = createChildByFactory(parent, kind);
            setCommonProperties(child, name, asString(rawMap.get("synonym")), asString(rawMap.get("comment")), configuration); //$NON-NLS-1$ //$NON-NLS-2$
            @SuppressWarnings("unchecked")
            Map<String, Object> childProperties = (Map<String, Object>) rawMap;
            initializeTemplateIfNeeded(child, childProperties);
            String fqn = buildChildFqn(parentFqn, kind, name);
            try {
                addChildToParent(parent, child, kind);
            } catch (MetadataOperationException e) {
                if (e.getCode() != MetadataOperationCode.METADATA_ALREADY_EXISTS) {
                    throw e;
                }
                outcomes.add(new MetadataOperationResult.ChildBatchItem(index, fqn, false, "already_exists"));
                continue;
            }
            nativeCreation.fillReferences(child);
            applyDefaultTypeIfNeeded(configuration, child, kind, childProperties, preResolvedTypes,
                    transaction, parentFqn, name, Set.of("name", "synonym", "comment")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            outcomes.add(new MetadataOperationResult.ChildBatchItem(index, fqn, true, null));
        }
    }

    private Map<String, TypeItem> preResolveChildTypes(
            IProject project,
            AddMetadataChildRequest request
    ) {
        Set<String> typeStrings = collectChildTypeStrings(request);
        if (typeStrings.isEmpty()) {
            return Map.of();
        }
        return preResolveTypeStrings(project, typeStrings);
    }

    private Map<String, TypeItem> preResolveTopLevelPropertyTypes(
            IProject project,
            Map<String, Object> properties
    ) {
        Set<String> typeStrings = collectTopLevelPropertyTypeStrings(properties);
        if (typeStrings.isEmpty()) {
            return Map.of();
        }
        return preResolveTypeStrings(project, typeStrings);
    }

    private Map<String, TypeItem> preResolveTypeStrings(IProject project, Set<String> typeStrings) {
        if (typeStrings == null || typeStrings.isEmpty()) {
            return Map.of();
        }
        Map<String, TypeItem> preResolvedTypes = new HashMap<>();
        Set<String> unresolved = new LinkedHashSet<>();
        executeRead(project, readTx -> {
            for (String typeString : typeStrings) {
                TypeItem item = resolveTypeItem(typeString, readTx);
                if (item != null) {
                    cacheResolvedTypeItem(preResolvedTypes, typeString, item);
                } else {
                    unresolved.add(typeString);
                }
            }
            return null;
        });

        IProject parentProject = resolveDependentParentProject(project);
        if (parentProject != null && !unresolved.isEmpty()) {
            Set<String> stillUnresolved = new LinkedHashSet<>();
            try {
                readinessChecker.ensureReady(parentProject);
                executeRead(parentProject, readTx -> {
                    for (String typeString : unresolved) {
                        TypeItem item = resolveTypeItem(typeString, readTx);
                        if (item != null) {
                            cacheResolvedTypeItem(preResolvedTypes, typeString, item);
                        } else {
                            stillUnresolved.add(typeString);
                        }
                    }
                    return null;
                });
                unresolved.clear();
                unresolved.addAll(stillUnresolved);
            } catch (RuntimeException e) {
                LOG.debug("preResolveTypeStrings: parent project type lookup failed for %s -> %s: %s", //$NON-NLS-1$
                        project == null ? null : project.getName(),
                        parentProject.getName(),
                        e.getMessage());
            }
        }

        for (String typeString : unresolved) {
            if (!isSimpleTypeQuery(typeString)) {
                LOG.debug("preResolveTypeStrings: deferring unresolved metadata type to contextual resolver: %s", //$NON-NLS-1$
                        typeString);
            }
        }
        return preResolvedTypes;
    }

    private IProject resolveDependentParentProject(IProject project) {
        if (project == null) {
            return null;
        }
        try {
            IV8Project v8Project = gateway.getV8ProjectManager().getProject(project);
            if (v8Project instanceof IDependentProject dependentProject) {
                IProject parentProject = dependentProject.getParentProject();
                if (parentProject != null && parentProject.exists()
                        && !parentProject.getName().equalsIgnoreCase(project.getName())) {
                    return parentProject;
                }
            }
        } catch (RuntimeException e) {
            LOG.debug("resolveDependentParentProject failed for project=%s: %s", //$NON-NLS-1$
                    project.getName(),
                    e.getMessage());
        }
        return null;
    }

    private Set<String> collectTopLevelPropertyTypeStrings(Map<String, Object> properties) {
        Set<String> typeStrings = new LinkedHashSet<>();
        if (properties == null || properties.isEmpty()) {
            return typeStrings;
        }
        addTypeStringIfPresent(typeStrings, properties, "type"); //$NON-NLS-1$
        addTypeStringIfPresent(typeStrings, properties, "commandParameterType"); //$NON-NLS-1$
        addTypeStringIfPresent(typeStrings, properties, "source"); //$NON-NLS-1$
        return typeStrings;
    }

    @SuppressWarnings("unchecked")
    private Set<String> collectChildTypeStrings(AddMetadataChildRequest request) {
        Set<String> typeStrings = new LinkedHashSet<>();
        Map<String, Object> properties = request.properties();
        if (properties != null && !properties.isEmpty()) {
            addTypeStringIfPresent(typeStrings, properties, "type"); //$NON-NLS-1$
            Object rawChildren = getMapValueIgnoreCase(properties, "children"); //$NON-NLS-1$
            if (rawChildren == null && request.childKind() == MetadataChildKind.ATTRIBUTE) {
                rawChildren = getMapValueIgnoreCase(properties, "attributes"); //$NON-NLS-1$
            }
            if (rawChildren instanceof List<?> entries) {
                for (Object entry : entries) {
                    if (entry instanceof Map<?, ?> entryMap) {
                        addTypeStringIfPresent(typeStrings, (Map<String, Object>) entryMap, "type"); //$NON-NLS-1$
                    }
                }
            }
        }
        if (isKindWithRequiredType(request.childKind())) {
            typeStrings.add(DEFAULT_BASIC_FEATURE_TYPE);
        }
        return typeStrings;
    }

    private void applyDefaultTypeIfNeeded(
            Configuration configuration,
            MdObject child,
            MetadataChildKind kind,
            Map<String, Object> properties,
            Map<String, TypeItem> preResolvedTypes,
            IBmPlatformTransaction transaction,
            String parentFqn,
            String childName,
            Set<String> envelopeKeys
    ) {
        if (!(child instanceof BasicFeature feature)) {
            return;
        }
        Object requestedTypeValue = basicFeatureCreateType(properties, kind, childName, envelopeKeys);
        if (isCompositeTypeValue(requestedTypeValue)) {
            feature.setType(createTypeDescription(configuration, feature, MdClassPackage.Literals.BASIC_FEATURE__TYPE,
                    requestedTypeValue, transaction, preResolvedTypes));
            applyBasicFeatureCreateProperties(feature, properties);
            return;
        }
        if (requestedTypeValue == null && feature.getType() != null && !feature.getType().getTypes().isEmpty()) {
            applyBasicFeatureCreateProperties(feature, properties);
            return;
        } //$NON-NLS-1$
        TypeSpec requestedSpec = requestedTypeValue == null ? null : normalizeTypeSpec(requestedTypeValue);
        String requestedType = requestedSpec == null ? null : requestedSpec.typeQuery();
        String typeToApply = requestedType != null ? requestedType
                : (isKindWithRequiredType(kind) ? DEFAULT_BASIC_FEATURE_TYPE : null);
        if (typeToApply == null || typeToApply.isBlank()) {
            return;
        }
        TypeItem typeItem = resolveTypeItemForFeature(
                feature,
                configuration,
                typeToApply,
                preResolvedTypes);
        if (typeItem == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    "Type not found in BM/type provider for add_metadata_child: " + typeToApply, false); //$NON-NLS-1$
        }
        if (requestedType == null) {
            LOG.info("Auto-assign default type=%s for child kind=%s parent=%s child=%s", //$NON-NLS-1$
                    typeToApply, kind, parentFqn, childName);
        }
        TypeSpec effectiveSpec = requestedSpec != null
                ? requestedSpec
                : TypeSpec.of(typeToApply);
        setAttributeType(feature, typeItem, effectiveSpec, transaction);
        applyBasicFeatureCreateProperties(feature, properties);
    }

    private static final Set<String> BASIC_FEATURE_FLAGS = Set.of(
            "multiline", "multi_line", "passwordmode", "password_mode", "marknegatives", "mark_negatives",
            "mask", "fillchecking", "fill_checking", "datahistory", "data_history",
            "fulltextsearch", "full_text_search", "indexing");

    private static final Set<String> BASIC_FEATURE_TYPE_QUALIFIERS = Set.of(
            "length", "stringlength", "fixed", "fixedlength", "stringfixed", "precision", "digits",
            "scale", "fractiondigits", "nonnegative", "datefractions", "fractions",
            "stringqualifiers", "numberqualifiers", "datequalifiers");

    private static final Set<String> BASIC_FEATURE_QUALIFIER_PATHS = Set.of(
            "stringqualifiers.length", "stringqualifiers.fixed", "stringqualifiers.fixedlength",
            "numberqualifiers.precision", "numberqualifiers.digits", "numberqualifiers.length",
            "numberqualifiers.scale", "numberqualifiers.fractiondigits", "numberqualifiers.nonnegative",
            "datequalifiers.datefractions", "datequalifiers.fractions");

    private Object basicFeatureCreateType(Map<String, Object> properties, MetadataChildKind kind, String childName,
            Set<String> envelopeKeys) {
        if (properties == null || properties.isEmpty()) {
            return null;
        }
        Object type = getMapValueIgnoreCase(properties, "type");
        Map<String, Object> qualifiers = new LinkedHashMap<>();
        Map<String, Object> paths = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : properties.entrySet()) {
            String key = entry.getKey() == null ? "" : entry.getKey().toLowerCase(Locale.ROOT);
            if ("type".equals(key) || BASIC_FEATURE_FLAGS.contains(key) || envelopeKeys.contains(key)) {
                continue;
            }
            if (BASIC_FEATURE_TYPE_QUALIFIERS.contains(key)) {
                qualifiers.put(key, entry.getValue());
                continue;
            }
            if (key.startsWith("type.")) {
                String path = key.substring("type.".length());
                if (BASIC_FEATURE_TYPE_QUALIFIERS.contains(path)) {
                    qualifiers.put(path, entry.getValue());
                    continue;
                }
                if (BASIC_FEATURE_QUALIFIER_PATHS.contains(path)) {
                    putNestedMapValue(paths, path, entry.getValue());
                    continue;
                }
            }
            throw new MetadataOperationException(MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    "Unknown add_metadata_child property '" + entry.getKey() + "' for " + kind + " " + childName,
                    false);
        }
        if (qualifiers.isEmpty() && paths.isEmpty()) {
            return type;
        }
        if (isCompositeTypeValue(type)) {
            throw new MetadataOperationException(MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    "Qualify each component of the composite type separately for " + childName, false);
        }
        mergeNestedMaps(qualifiers, paths);
        qualifiers.put("type", type == null && isKindWithRequiredType(kind) ? DEFAULT_BASIC_FEATURE_TYPE : type);
        return qualifiers;
    }

    private void applyBasicFeatureCreateProperties(BasicFeature feature, Map<String, Object> properties) {
        if (feature == null || properties == null || properties.isEmpty()) {
            return;
        }
        // Boolean flags on BasicFeature ---------------------------------------
        Boolean multiLine = firstParsedBoolean(
                getMapValueIgnoreCase(properties, "multiLine"), //$NON-NLS-1$
                getMapValueIgnoreCase(properties, "multiline"), //$NON-NLS-1$
                getMapValueIgnoreCase(properties, "multi_line")); //$NON-NLS-1$
        if (multiLine != null) {
            feature.setMultiLine(multiLine.booleanValue());
        }
        Boolean passwordMode = firstParsedBoolean(
                getMapValueIgnoreCase(properties, "passwordMode"), //$NON-NLS-1$
                getMapValueIgnoreCase(properties, "password_mode")); //$NON-NLS-1$
        if (passwordMode != null) {
            feature.setPasswordMode(passwordMode.booleanValue());
        }
        Boolean markNegatives = firstParsedBoolean(
                getMapValueIgnoreCase(properties, "markNegatives"), //$NON-NLS-1$
                getMapValueIgnoreCase(properties, "mark_negatives")); //$NON-NLS-1$
        if (markNegatives != null) {
            feature.setMarkNegatives(markNegatives.booleanValue());
        }
        Object maskValue = getMapValueIgnoreCase(properties, "mask"); //$NON-NLS-1$
        if (maskValue != null) {
            String maskString = String.valueOf(maskValue);
            if (!maskString.isBlank()) {
                feature.setMask(maskString);
            }
        }
        // Enum-typed: fillChecking on BasicFeature ----------------------------
        applyFillChecking(feature, properties);
        // Enum-typed: dataHistory on DataHistorySupport (Catalog/Document/...) -
        applyDataHistory(feature, properties);
        // Enum-typed: fullTextSearch / indexing on DbObjectAttribute ----------
        applyFullTextSearch(feature, properties);
        applyIndexing(feature, properties);
    }

    private void applyFillChecking(BasicFeature feature, Map<String, Object> properties) {
        Object raw = firstNonNull(
                getMapValueIgnoreCase(properties, "fillChecking"), //$NON-NLS-1$
                getMapValueIgnoreCase(properties, "fill_checking"), //$NON-NLS-1$
                getMapValueIgnoreCase(properties, "fillchecking")); //$NON-NLS-1$
        if (raw == null) {
            return;
        }
        String literal = BasicFeaturePropertyAliases.resolveFillChecking(String.valueOf(raw)).orElse(null);
        if (literal == null) {
            LOG.warn("applyBasicFeatureCreateProperties: unrecognized fillChecking value '%s'", raw); //$NON-NLS-1$
            return;
        }
        try {
            feature.setFillChecking(
                    com._1c.g5.v8.dt.metadata.common.FillChecking.valueOf(literal));
        } catch (Exception e) {
            LOG.warn("applyBasicFeatureCreateProperties: failed to apply fillChecking=%s: %s", literal, e.getMessage()); //$NON-NLS-1$
        }
    }

    private void applyDataHistory(BasicFeature feature, Map<String, Object> properties) {
        if (!(feature instanceof com._1c.g5.v8.dt.metadata.mdclass.DataHistorySupport dhs)) {
            // Not all attribute kinds support data history (e.g. tabular section attributes).
            // Surface a warning so the agent can spot a mismatched kind, but do not throw.
            if (firstNonNull(
                    getMapValueIgnoreCase(properties, "dataHistory"), //$NON-NLS-1$
                    getMapValueIgnoreCase(properties, "data_history")) != null) { //$NON-NLS-1$
                LOG.warn("applyBasicFeatureCreateProperties: dataHistory not applicable for %s", //$NON-NLS-1$
                        feature.eClass().getName());
            }
            return;
        }
        Object raw = firstNonNull(
                getMapValueIgnoreCase(properties, "dataHistory"), //$NON-NLS-1$
                getMapValueIgnoreCase(properties, "data_history")); //$NON-NLS-1$
        if (raw == null) {
            return;
        }
        String literal = BasicFeaturePropertyAliases.resolveDataHistory(String.valueOf(raw)).orElse(null);
        if (literal == null) {
            LOG.warn("applyBasicFeatureCreateProperties: unrecognized dataHistory value '%s'", raw); //$NON-NLS-1$
            return;
        }
        try {
            dhs.setDataHistory(
                    com._1c.g5.v8.dt.metadata.mdclass.DataHistoryUse.valueOf(literal));
        } catch (Exception e) {
            LOG.warn("applyBasicFeatureCreateProperties: failed to apply dataHistory=%s: %s", literal, e.getMessage()); //$NON-NLS-1$
        }
    }

    private void applyFullTextSearch(BasicFeature feature, Map<String, Object> properties) {
        Object raw = firstNonNull(
                getMapValueIgnoreCase(properties, "fullTextSearch"), //$NON-NLS-1$
                getMapValueIgnoreCase(properties, "full_text_search"), //$NON-NLS-1$
                getMapValueIgnoreCase(properties, "fulltextsearch")); //$NON-NLS-1$
        if (raw == null) {
            return;
        }
        // RegisterDimension exposes the same attribute outside the DbObjectAttribute hierarchy.
        if (!(feature.eClass().getEStructuralFeature("fullTextSearch") instanceof EAttribute attribute)) { //$NON-NLS-1$
            LOG.warn("applyBasicFeatureCreateProperties: fullTextSearch not applicable for %s", //$NON-NLS-1$
                    feature.eClass().getName());
            return;
        }
        String literal = BasicFeaturePropertyAliases.resolveFullTextSearch(String.valueOf(raw)).orElse(null);
        if (literal == null) {
            LOG.warn("applyBasicFeatureCreateProperties: unrecognized fullTextSearch value '%s'", raw); //$NON-NLS-1$
            return;
        }
        try {
            feature.eSet(attribute,
                    com._1c.g5.v8.dt.metadata.mdclass.FullTextSearchUsing.valueOf(literal));
        } catch (Exception e) {
            LOG.warn("applyBasicFeatureCreateProperties: failed to apply fullTextSearch=%s: %s", literal, e.getMessage()); //$NON-NLS-1$
        }
    }

    private void applyIndexing(BasicFeature feature, Map<String, Object> properties) {
        Object raw = getMapValueIgnoreCase(properties, "indexing"); //$NON-NLS-1$
        if (raw == null) {
            return;
        }
        if (!(feature.eClass().getEStructuralFeature("indexing") instanceof EAttribute attribute)) { //$NON-NLS-1$
            LOG.warn("applyBasicFeatureCreateProperties: indexing not applicable for %s", //$NON-NLS-1$
                    feature.eClass().getName());
            return;
        }
        String literal = BasicFeaturePropertyAliases.resolveIndexing(String.valueOf(raw)).orElse(null);
        if (literal == null) {
            LOG.warn("applyBasicFeatureCreateProperties: unrecognized indexing value '%s'", raw); //$NON-NLS-1$
            return;
        }
        try {
            feature.eSet(attribute,
                    com._1c.g5.v8.dt.metadata.mdclass.Indexing.valueOf(literal));
        } catch (Exception e) {
            LOG.warn("applyBasicFeatureCreateProperties: failed to apply indexing=%s: %s", literal, e.getMessage()); //$NON-NLS-1$
        }
    }

    private static Object firstNonNull(Object... values) {
        if (values == null) {
            return null;
        }
        for (Object value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private boolean isKindWithRequiredType(MetadataChildKind kind) {
        return kind == MetadataChildKind.ATTRIBUTE
                || kind == MetadataChildKind.REQUISITE
                || kind == MetadataChildKind.DIMENSION
                || kind == MetadataChildKind.RESOURCE;
    }

    private String buildChildFqn(String parentFqn, MetadataChildKind kind, String name) {
        return parentFqn + "." + kind.getDisplayName() + "." + name; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private String extractNameFromFqn(String fqn) {
        if (fqn == null || fqn.isBlank()) {
            return null;
        }
        int pos = fqn.lastIndexOf('.');
        return pos >= 0 && pos + 1 < fqn.length() ? fqn.substring(pos + 1) : fqn;
    }

    private String asString(Object value) {
        return value instanceof String str && !str.isBlank() ? str : null;
    }

    @SuppressWarnings("unchecked")
    private void applyObjectChanges(
            Configuration configuration,
            MdObject target,
            Map<String, Object> changes,
            String targetFqn,
            IBmPlatformTransaction transaction,
            Map<String, TypeItem> preResolvedTypes,
            String platformVersion
    ) {
        Map<String, Object> setChanges = normalizeSetChangesForTarget(target, asMap(changes.get("set"))); //$NON-NLS-1$
        List<?> unsetChanges = changes.get("unset") instanceof List<?> list ? list : List.of(); //$NON-NLS-1$
        List<Map<String, Object>> childOps = asListOfMaps(changes.get("children_ops")); //$NON-NLS-1$

        if (setChanges.isEmpty() && unsetChanges.isEmpty() && childOps.isEmpty()) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "changes must include set, unset and/or children_ops", false); //$NON-NLS-1$
        }

        // Collect synthetic child ops from set keys that look like child attribute names
        // (i.e. key is not an EMF feature AND value is a Map, e.g. {"type":"CatalogRef.Контрагенты"})
        List<Map<String, Object>> syntheticChildOps = new ArrayList<>();
        Set<String> consumedSetKeys = new HashSet<>();
        Map.Entry<String, Object> fillValue = null;

        for (Map.Entry<String, Object> entry : setChanges.entrySet()) {
            String key = entry.getKey();
            if (key == null || key.isBlank()) {
                continue;
            }
            if ("name".equalsIgnoreCase(key)) { //$NON-NLS-1$
                throw new MetadataOperationException(
                        MetadataOperationCode.INVALID_METADATA_CHANGE,
                        "Changing name is not supported in update_metadata", false); //$NON-NLS-1$
            }
            if ("synonym".equalsIgnoreCase(key)) { //$NON-NLS-1$
                EMap<String, String> synonymMap = target.getSynonym();
                if (synonymMap != null) {
                    applyEMapStringPatch(synonymMap, entry.getValue(), "synonym"); //$NON-NLS-1$
                }
                continue;
            }
            // Auto-redirect: if key is not an EMF feature but value is a Map,
            // treat it as a child attribute property update (e.g. set type on Attribute)
            EStructuralFeature probe = resolveFeatureIgnoreCase(target, normalizeMetadataFieldAlias(key));
            if (probe instanceof EReference reference && isChoiceReference(reference)) {
                setFeatureValue(configuration, target, key, entry.getValue(), transaction, preResolvedTypes, platformVersion);
                continue;
            }
            if (probe instanceof EReference reference && isFillValueReference(reference)) {
                if (fillValue != null) {
                    throw new MetadataOperationException(MetadataOperationCode.INVALID_METADATA_CHANGE,
                            "fillValue may only be set once", false); //$NON-NLS-1$
                }
                fillValue = entry;
                continue;
            }
            if (probe instanceof EReference ref && ref.isContainment() && entry.getValue() instanceof List<?> rawChildren) {
                List<Map<String, Object>> redirected = buildChildOpsFromContainmentSet(
                        configuration, targetFqn, key, rawChildren);
                if (!redirected.isEmpty()) {
                    syntheticChildOps.addAll(redirected);
                    consumedSetKeys.add(key);
                    continue;
                }
            }
            if (probe == null && entry.getValue() instanceof Map<?, ?> childProps) {
                // Try resolving as child: targetFqn.Attribute.key
                String candidateFqn = targetFqn + ".Attribute." + key; //$NON-NLS-1$
                MdObject childProbe = resolveByFqn(configuration, candidateFqn);
                if (childProbe != null) {
                    LOG.info("applyObjectChanges: auto-redirect set key '%s' to children_ops for %s", key, candidateFqn); //$NON-NLS-1$
                    Map<String, Object> syntheticOp = new HashMap<>();
                    syntheticOp.put("op", "set"); //$NON-NLS-1$ //$NON-NLS-2$
                    syntheticOp.put("child_fqn", candidateFqn); //$NON-NLS-1$
                    @SuppressWarnings("unchecked")
                    Map<String, Object> typedChildProps = (Map<String, Object>) childProps;
                    syntheticOp.put("set", typedChildProps); //$NON-NLS-1$
                    syntheticChildOps.add(syntheticOp);
                    continue;
                }
            }
            if (consumedSetKeys.contains(key)) {
                continue;
            }
            setFeatureValue(configuration, target, key, entry.getValue(), transaction, preResolvedTypes,
                    platformVersion);
        }

        // Check the value against the final type even when fillValue precedes type in the request.
        if (fillValue != null) {
            setFeatureValue(configuration, target, fillValue.getKey(), fillValue.getValue(), transaction,
                    preResolvedTypes, platformVersion);
        }

        for (Object rawKey : unsetChanges) {
            String key = rawKey == null ? null : String.valueOf(rawKey);
            if (key == null || key.isBlank()) {
                continue;
            }
            if ("name".equalsIgnoreCase(key)) { //$NON-NLS-1$
                throw new MetadataOperationException(
                        MetadataOperationCode.INVALID_METADATA_CHANGE,
                        "Cannot unset required field: name", false); //$NON-NLS-1$
            }
            if ("synonym".equalsIgnoreCase(key)) { //$NON-NLS-1$
                EMap<String, String> synonymMap = target.getSynonym();
                if (synonymMap != null) {
                    synonymMap.removeKey(RU_LANGUAGE);
                }
                continue;
            }
            unsetFeatureValue(target, key);
        }

        // Merge any synthetic child ops from auto-redirected set keys
        List<Map<String, Object>> allChildOps;
        if (syntheticChildOps.isEmpty()) {
            allChildOps = childOps;
        } else {
            allChildOps = new ArrayList<>(childOps);
            allChildOps.addAll(syntheticChildOps);
        }
        applyChildOperations(configuration, targetFqn, allChildOps, transaction, preResolvedTypes, platformVersion);
    }

    private Map<String, Object> normalizeSetChangesForTarget(MdObject target, Map<String, Object> rawSetChanges) {
        if (rawSetChanges == null || rawSetChanges.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> normalized = new LinkedHashMap<>(rawSetChanges);
        if (!(target instanceof BasicFeature)) {
            return normalized;
        }

        Map<String, Object> typePatch = new LinkedHashMap<>();
        List<String> consumedKeys = new ArrayList<>();
        for (Map.Entry<String, Object> entry : rawSetChanges.entrySet()) {
            String key = entry.getKey();
            if (key == null || key.isBlank()) {
                continue;
            }
            if (key.equalsIgnoreCase("length")) { //$NON-NLS-1$
                @SuppressWarnings("unchecked")
                Map<String, Object> sq = (Map<String, Object>) typePatch.computeIfAbsent(
                        "stringQualifiers", //$NON-NLS-1$
                        k -> new LinkedHashMap<String, Object>());
                sq.put("length", entry.getValue()); //$NON-NLS-1$
                consumedKeys.add(key);
                continue;
            }
            if (key.equalsIgnoreCase("fixed") || key.equalsIgnoreCase("fixedLength")) { //$NON-NLS-1$ //$NON-NLS-2$
                @SuppressWarnings("unchecked")
                Map<String, Object> sq = (Map<String, Object>) typePatch.computeIfAbsent(
                        "stringQualifiers", //$NON-NLS-1$
                        k -> new LinkedHashMap<String, Object>());
                sq.put("fixed", entry.getValue()); //$NON-NLS-1$
                consumedKeys.add(key);
                continue;
            }
            if (key.equalsIgnoreCase("precision") || key.equalsIgnoreCase("scale") || key.equalsIgnoreCase("nonNegative")) { //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                @SuppressWarnings("unchecked")
                Map<String, Object> nq = (Map<String, Object>) typePatch.computeIfAbsent(
                        "numberQualifiers", //$NON-NLS-1$
                        k -> new LinkedHashMap<String, Object>());
                nq.put(key, entry.getValue());
                consumedKeys.add(key);
                continue;
            }
            if (key.equalsIgnoreCase("dateFractions") || key.equalsIgnoreCase("fractions")) { //$NON-NLS-1$ //$NON-NLS-2$
                @SuppressWarnings("unchecked")
                Map<String, Object> dq = (Map<String, Object>) typePatch.computeIfAbsent(
                        "dateQualifiers", //$NON-NLS-1$
                        k -> new LinkedHashMap<String, Object>());
                dq.put("dateFractions", entry.getValue()); //$NON-NLS-1$
                consumedKeys.add(key);
                continue;
            }
            if (key.equalsIgnoreCase("type.stringQualifiers")) { //$NON-NLS-1$
                Map<String, Object> nested = asMap(entry.getValue());
                if (!nested.isEmpty()) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> sq = (Map<String, Object>) typePatch.computeIfAbsent(
                            "stringQualifiers", //$NON-NLS-1$
                            k -> new LinkedHashMap<String, Object>());
                    sq.putAll(nested);
                }
                consumedKeys.add(key);
                continue;
            }
            if (key.equalsIgnoreCase("type.numberQualifiers")) { //$NON-NLS-1$
                Map<String, Object> nested = asMap(entry.getValue());
                if (!nested.isEmpty()) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> nq = (Map<String, Object>) typePatch.computeIfAbsent(
                            "numberQualifiers", //$NON-NLS-1$
                            k -> new LinkedHashMap<String, Object>());
                    nq.putAll(nested);
                }
                consumedKeys.add(key);
                continue;
            }
            if (key.equalsIgnoreCase("type.dateQualifiers")) { //$NON-NLS-1$
                Map<String, Object> nested = asMap(entry.getValue());
                if (!nested.isEmpty()) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> dq = (Map<String, Object>) typePatch.computeIfAbsent(
                            "dateQualifiers", //$NON-NLS-1$
                            k -> new LinkedHashMap<String, Object>());
                    dq.putAll(nested);
                }
                consumedKeys.add(key);
                continue;
            }
            if (key.equalsIgnoreCase("type.types")) { //$NON-NLS-1$
                typePatch.put("types", entry.getValue()); //$NON-NLS-1$
                consumedKeys.add(key);
                continue;
            }
            if (key.regionMatches(true, 0, "type.types[", 0, "type.types[".length()) && key.endsWith("]")) { //$NON-NLS-1$ //$NON-NLS-2$
                int indexStart = "type.types[".length(); //$NON-NLS-1$
                int indexEnd = key.length() - 1;
                Integer index = parseInteger(key.substring(indexStart, indexEnd));
                if (index != null && index.intValue() >= 0) {
                    List<Object> values = toMutableList(typePatch.get("types")); //$NON-NLS-1$
                    ensureListSize(values, index.intValue() + 1);
                    values.set(index.intValue(), entry.getValue());
                    typePatch.put("types", values); //$NON-NLS-1$
                    consumedKeys.add(key);
                    continue;
                }
            }
            if (key.regionMatches(true, 0, "type.", 0, "type.".length()) && key.length() > "type.".length()) { //$NON-NLS-1$ //$NON-NLS-2$
                String nestedPath = key.substring("type.".length()); //$NON-NLS-1$
                putNestedMapValue(typePatch, nestedPath, entry.getValue());
                consumedKeys.add(key);
            }
        }

        for (String consumed : consumedKeys) {
            normalized.remove(consumed);
        }
        if (typePatch.isEmpty()) {
            return normalized;
        }
        Object existingType = normalized.get("type"); //$NON-NLS-1$
        normalized.put("type", mergeTypeSetPayload(existingType, typePatch)); //$NON-NLS-1$
        return normalized;
    }

    private Object mergeTypeSetPayload(Object existingType, Map<String, Object> typePatch) {
        if (typePatch == null || typePatch.isEmpty()) {
            return existingType;
        }
        Map<String, Object> merged = new LinkedHashMap<>();
        if (existingType instanceof Map<?, ?> existingMap) {
            @SuppressWarnings("unchecked")
            Map<String, Object> cast = (Map<String, Object>) existingMap;
            mergeNestedMaps(merged, cast);
            mergeNestedMaps(merged, typePatch);
            return merged;
        }
        mergeNestedMaps(merged, typePatch);
        if (existingType != null) {
            merged.putIfAbsent("type", existingType); //$NON-NLS-1$
        }
        return merged;
    }

    @SuppressWarnings("unchecked")
    private void mergeNestedMaps(Map<String, Object> target, Map<String, Object> patch) {
        if (target == null || patch == null || patch.isEmpty()) {
            return;
        }
        for (Map.Entry<String, Object> entry : patch.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            Object current = target.get(key);
            if (current instanceof Map<?, ?> currentMap && value instanceof Map<?, ?> valueMap) {
                Map<String, Object> currentMutable = new LinkedHashMap<>((Map<String, Object>) currentMap);
                mergeNestedMaps(currentMutable, (Map<String, Object>) valueMap);
                target.put(key, currentMutable);
            } else {
                target.put(key, value);
            }
        }
    }

    private void putNestedMapValue(Map<String, Object> root, String dottedPath, Object value) {
        if (root == null || dottedPath == null || dottedPath.isBlank()) {
            return;
        }
        String[] parts = dottedPath.split("\\."); //$NON-NLS-1$
        Map<String, Object> cursor = root;
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i] == null ? "" : parts[i].trim(); //$NON-NLS-1$
            if (part.isBlank()) {
                continue;
            }
            boolean last = i == parts.length - 1;
            if (last) {
                cursor.put(part, value);
                return;
            }
            Object next = cursor.get(part);
            Map<String, Object> nextMap;
            if (next instanceof Map<?, ?> existingMap) {
                @SuppressWarnings("unchecked")
                Map<String, Object> cast = (Map<String, Object>) existingMap;
                nextMap = cast;
            } else {
                nextMap = new LinkedHashMap<>();
                cursor.put(part, nextMap);
            }
            cursor = nextMap;
        }
    }

    private List<Object> toMutableList(Object value) {
        if (value instanceof List<?> list) {
            return new ArrayList<>(list);
        }
        return new ArrayList<>();
    }

    private void ensureListSize(List<Object> list, int size) {
        if (list == null || size <= 0) {
            return;
        }
        while (list.size() < size) {
            list.add(null);
        }
    }

    private void applyChildOperations(
            Configuration configuration,
            String parentTargetFqn,
            List<Map<String, Object>> childOps,
            IBmPlatformTransaction transaction,
            Map<String, TypeItem> preResolvedTypes,
            String platformVersion
    ) {
        for (Map<String, Object> op : childOps) {
            String opType = asString(op.get("op")); //$NON-NLS-1$
            if (opType == null || opType.isBlank()) {
                throw new MetadataOperationException(
                        MetadataOperationCode.INVALID_METADATA_CHANGE,
                        "children_ops item must contain op", false); //$NON-NLS-1$
            }
            String normalizedOp = normalizeToken(opType);
            // children_ops only operates on already-existing children. The agent must use
            // add_metadata_child for creation — surface that explicitly so the agent doesn't
            // hit the indirect "child_fqn is required" / "Metadata child object not found"
            // sequence and conclude the request is malformed.  Logic lives in a pure helper
            // so it can be unit-tested without an Eclipse OSGi runtime.
            if (ChildrenOpsValidator.isCreateChildIntent(normalizedOp)) {
                throw new MetadataOperationException(
                        MetadataOperationCode.INVALID_METADATA_CHANGE,
                        ChildrenOpsValidator.createChildIntentRejectionMessage(opType),
                        false);
            }
            String childFqn = asString(op.get("child_fqn")); //$NON-NLS-1$
            if (childFqn == null || childFqn.isBlank()) {
                throw new MetadataOperationException(
                        MetadataOperationCode.INVALID_METADATA_CHANGE,
                        "children_ops item must contain child_fqn", false); //$NON-NLS-1$
            }
            if (!isChildOfTarget(parentTargetFqn, childFqn)) {
                throw new MetadataOperationException(
                        MetadataOperationCode.INVALID_METADATA_CHANGE,
                        "child_fqn is outside target object scope: " + childFqn, false); //$NON-NLS-1$
            }

            MdObject child = resolveByFqn(configuration, childFqn);
            if (child == null) {
                throw new MetadataOperationException(
                        MetadataOperationCode.METADATA_NOT_FOUND,
                        "Metadata child object not found: " + childFqn, false); //$NON-NLS-1$
            }


            switch (normalizedOp) {
                case "renamechild", "rename" -> renameChildObject(child, childFqn, asString(op.get("new_name"))); //$NON-NLS-1$ //$NON-NLS-2$
                case "deletechild", "delete", "remove" -> { //$NON-NLS-1$ //$NON-NLS-2$
                    boolean recursive = asBoolean(op.get("recursive")); //$NON-NLS-1$
                    if (!recursive && hasNestedMetadataChildren(child)) {
                        throw new MetadataOperationException(
                                MetadataOperationCode.METADATA_DELETE_CONFLICT,
                                "Child has nested objects. Use recursive=true: " + childFqn, false); //$NON-NLS-1$
                    }
                    removeMetadataObject(configuration, childFqn, child);
                }
                case "setchildprops", "set", "update" -> { //$NON-NLS-1$ //$NON-NLS-2$
                    Map<String, Object> nestedChanges = asMap(op.get("changes")); //$NON-NLS-1$
                    if (nestedChanges.isEmpty()) {
                        nestedChanges = new HashMap<>();
                        Object set = op.get("set"); //$NON-NLS-1$
                        Object unset = op.get("unset"); //$NON-NLS-1$
                        Object nestedChildOps = op.get("children_ops"); //$NON-NLS-1$
                        Object shorthandType = op.get("type"); //$NON-NLS-1$
                        Map<String, Object> shorthandProperties = asMap(op.get("properties")); //$NON-NLS-1$
                        if (set != null) {
                            nestedChanges.put("set", set); //$NON-NLS-1$
                        }
                        if (unset != null) {
                            nestedChanges.put("unset", unset); //$NON-NLS-1$
                        }
                        if (nestedChildOps != null) {
                            nestedChanges.put("children_ops", nestedChildOps); //$NON-NLS-1$
                        }
                        if (shorthandType != null || !shorthandProperties.isEmpty()) {
                            Map<String, Object> synthesizedSet = new HashMap<>();
                            if (shorthandType != null) {
                                synthesizedSet.put("type", shorthandType); //$NON-NLS-1$
                            }
                            if (!shorthandProperties.isEmpty()) {
                                synthesizedSet.putAll(shorthandProperties);
                            }
                            Map<String, Object> existingSet = asMap(nestedChanges.get("set")); //$NON-NLS-1$
                            if (!existingSet.isEmpty()) {
                                synthesizedSet.putAll(existingSet);
                            }
                            nestedChanges.put("set", synthesizedSet); //$NON-NLS-1$
                        }
                    }
                    applyObjectChanges(configuration, child, nestedChanges, childFqn,
                            transaction, preResolvedTypes, platformVersion);
                }
                default -> throw new MetadataOperationException(
                        MetadataOperationCode.INVALID_METADATA_CHANGE,
                        "Unsupported children_ops op: " + opType, false); //$NON-NLS-1$
            }
        }
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> buildChildOpsFromContainmentSet(
            Configuration configuration,
            String parentTargetFqn,
            String featureKey,
            List<?> rawChildren
    ) {
        if (rawChildren == null || rawChildren.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> syntheticOps = new ArrayList<>();
        String marker = resolveChildMarkerByFeature(featureKey);
        for (Object raw : rawChildren) {
            if (!(raw instanceof Map<?, ?> childMapRaw)) {
                continue;
            }
            Map<String, Object> childMap = (Map<String, Object>) childMapRaw;
            String childName = asString(childMap.get("name")); //$NON-NLS-1$
            if (childName == null || childName.isBlank()) {
                continue;
            }
            String childFqn = parentTargetFqn + "." + marker + "." + childName; //$NON-NLS-1$ //$NON-NLS-2$
            MdObject child = resolveByFqn(configuration, childFqn);
            if (child == null) {
                continue;
            }
            Map<String, Object> childSet = new HashMap<>();
            for (Map.Entry<String, Object> entry : childMap.entrySet()) {
                String key = entry.getKey();
                if (key == null || key.isBlank() || "name".equalsIgnoreCase(key)) { //$NON-NLS-1$
                    continue;
                }
                childSet.put(key, entry.getValue());
            }
            if (childSet.isEmpty()) {
                continue;
            }
            Map<String, Object> op = new HashMap<>();
            op.put("op", "update"); //$NON-NLS-1$ //$NON-NLS-2$
            op.put("child_fqn", childFqn); //$NON-NLS-1$
            op.put("set", childSet); //$NON-NLS-1$
            syntheticOps.add(op);
        }
        return syntheticOps;
    }

    private String resolveChildMarkerByFeature(String featureKey) {
        String token = normalizeToken(featureKey);
        if ("attributes".equals(token) || "attribute".equals(token)) { //$NON-NLS-1$ //$NON-NLS-2$
            return "Attribute"; //$NON-NLS-1$
        }
        if ("tabularsections".equals(token) || "tabularsection".equals(token)) { //$NON-NLS-1$ //$NON-NLS-2$
            return "TabularSection"; //$NON-NLS-1$
        }
        if ("forms".equals(token) || "form".equals(token)) { //$NON-NLS-1$ //$NON-NLS-2$
            return "Form"; //$NON-NLS-1$
        }
        if ("commands".equals(token) || "command".equals(token)) { //$NON-NLS-1$ //$NON-NLS-2$
            return "Command"; //$NON-NLS-1$
        }
        if ("templates".equals(token) || "template".equals(token)) { //$NON-NLS-1$ //$NON-NLS-2$
            return "Template"; //$NON-NLS-1$
        }
        String singular = singularize(token);
        if (singular == null || singular.isBlank()) {
            return "Attribute"; //$NON-NLS-1$
        }
        return Character.toUpperCase(singular.charAt(0)) + singular.substring(1);
    }

    private void renameChildObject(MdObject child, String childFqn, String newName) {
        if (!MetadataNameValidator.isValidName(newName)) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_NAME,
                    "Invalid metadata child name: " + newName, false); //$NON-NLS-1$
        }

        EObject container = child.eContainer();
        EStructuralFeature containment = child.eContainmentFeature();
        if (container == null || containment == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Cannot rename child without container: " + childFqn, false); //$NON-NLS-1$
        }
        if (container instanceof MdObject parent && isAttributeClassName(child.eClass().getName())) {
            validateReservedChildName(parent, MetadataChildKind.ATTRIBUTE, newName);
        }
        if (containment.isMany()) {
            @SuppressWarnings("unchecked")
            Collection<EObject> siblings = (Collection<EObject>) container.eGet(containment);
            if (siblings != null) {
                for (EObject sibling : siblings) {
                    if (!(sibling instanceof MdObject siblingObject) || siblingObject == child) {
                        continue;
                    }
                    if (newName.equalsIgnoreCase(siblingObject.getName())) {
                        throw new MetadataOperationException(
                                MetadataOperationCode.METADATA_ALREADY_EXISTS,
                                "Child already exists: " + newName, false); //$NON-NLS-1$
                    }
                }
            }
        }
        child.setName(newName);
    }

    private boolean isAttributeClassName(String className) {
        return className != null && className.endsWith("Attribute"); //$NON-NLS-1$
    }

    private boolean isChildOfTarget(String targetFqn, String childFqn) {
        if (targetFqn == null || childFqn == null) {
            return false;
        }
        return childFqn.length() > targetFqn.length()
                && childFqn.startsWith(targetFqn)
                && childFqn.charAt(targetFqn.length()) == '.';
    }

    /**
     * Normalize {@code ScheduledJob.methodName} to the canonical kind-qualified form
     * {@code "CommonModule.<Module>.<Method>"}.
     *
     * <p>The 1C platform requires this format; without it, config load fails with
     * "Ссылка на неизвестный метод" during {@code update_infobase}. CommonModule is the only
     * valid kind for scheduled jobs.
     *
     * <p>Behavior:
     * <ul>
     *   <li>{@code "МойМодуль.МетодИмя"} → {@code "CommonModule.МойМодуль.МетодИмя"}</li>
     *   <li>{@code "CommonModule.МойМодуль.МетодИмя"} → unchanged</li>
     *   <li>{@code "commonmodule.МойМодуль.МетодИмя"} → {@code "CommonModule.МойМодуль.МетодИмя"}
     *       (case canonicalized; the platform may treat the prefix as case-sensitive)</li>
     * </ul>
     */
    private static String normalizeScheduledJobMethodName(String value) {
        if (value == null || value.isBlank()) {
            return value;
        }
        String trimmed = value.trim();
        if (trimmed.regionMatches(true, 0, COMMON_MODULE_PREFIX, 0, COMMON_MODULE_PREFIX.length())) {
            return COMMON_MODULE_PREFIX + trimmed.substring(COMMON_MODULE_PREFIX.length());
        }
        return COMMON_MODULE_PREFIX + trimmed;
    }

    private void setFeatureValue(Configuration configuration, MdObject target, String fieldName, Object value,
            IBmPlatformTransaction transaction, Map<String, TypeItem> preResolvedTypes, String platformVersion) {
        if ("uuid".equalsIgnoreCase(fieldName)) { //$NON-NLS-1$
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "Changing uuid is not supported", false); //$NON-NLS-1$
        }
        if ("methodName".equalsIgnoreCase(fieldName) //$NON-NLS-1$
                && target != null
                && "ScheduledJob".equals(target.eClass().getName()) //$NON-NLS-1$
                && value instanceof String stringValue
                && !stringValue.isBlank()) {
            value = normalizeScheduledJobMethodName(stringValue);
        }
        if (ScheduledJobScheduleApplier.isScheduleField(target, fieldName)) {
            applyScheduledJobSchedule((com._1c.g5.v8.dt.metadata.mdclass.ScheduledJob) target, value, transaction);
            return;
        }
        // Special case: "type" on BasicFeature is a containment reference (TypeDescription),
        // which cannot be set via the generic applyReferenceValue path.
        // Instead, use dedicated TypeItem resolution from BM.
        if ("type".equalsIgnoreCase(fieldName) && target instanceof BasicFeature feature) { //$NON-NLS-1$
            if (isCompositeTypeValue(value)) {
                feature.setType(createTypeDescription(configuration, feature, MdClassPackage.Literals.BASIC_FEATURE__TYPE,
                        value, transaction, preResolvedTypes));
                return;
            }
            TypeSpec typeSpec = normalizeTypeSpec(value);
            String typeString = typeSpec.typeQuery();
            TypeItem typeItem = resolveTypeItemForFeature(feature, configuration, typeString, preResolvedTypes);
            if (typeItem == null) {
                throw new MetadataOperationException(
                        MetadataOperationCode.INVALID_PROPERTY_VALUE,
                        "Type not found in BM/type provider for field 'type': " + typeString, false); //$NON-NLS-1$
            }
            setAttributeType(feature, typeItem, typeSpec, transaction);
            return;
        }
        // "type" on a Constant is also a containment TypeDescription, but Constant is not a
        // BasicFeature, so route it through the shared type-application path instead of the
        // generic containment-reference update below.
        if ("type".equalsIgnoreCase(fieldName) //$NON-NLS-1$
                && target instanceof com._1c.g5.v8.dt.metadata.mdclass.Constant constant) {
            TypeSpec typeSpec = normalizeTypeSpec(value);
            TypeItem preResolved = resolveTypeItemForConstant(
                    constant, configuration, typeSpec.typeQuery(), preResolvedTypes);
            applyResolvedTypeDescription(constant, constant.getType(), preResolved, typeSpec, transaction);
            return;
        }
        String resolvedFieldName = normalizeMetadataFieldAlias(fieldName);
        EStructuralFeature eFeature = resolveFeatureIgnoreCase(target, resolvedFieldName);
        if (eFeature == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "Unknown metadata field: " + fieldName, false); //$NON-NLS-1$
        }
        if (eFeature.isDerived() || eFeature.isTransient() || eFeature.isVolatile()) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "Field is read-only: " + fieldName, false); //$NON-NLS-1$
        }
        if (eFeature instanceof EReference reference) {
            if (target instanceof com._1c.g5.v8.dt.metadata.mdclass.PaletteColor paletteColor
                    && "color".equals(reference.getName())) { //$NON-NLS-1$
                paletteColor.setColor(paletteRgb(value));
                return;
            }
            if (isChoiceReference(reference)) {
                if (target.getObjectBelonging() == ObjectBelonging.ADOPTED) {
                    throw new MetadataOperationException(MetadataOperationCode.UNSUPPORTED_IN_EXTENSION,
                            "Choice settings require a member owned by the project", false); //$NON-NLS-1$
                }
                Object replacement = "choiceParameters".equals(reference.getName()) //$NON-NLS-1$
                        ? ChoiceParameters.parameters(value, address -> resolveFillValueReference(configuration, address), false)
                        : ChoiceParameters.metadataLinks(target, value);
                target.eSet(reference, replacement);
                return;
            }
            if (isFillValueReference(reference)
                    && target instanceof com._1c.g5.v8.dt.metadata.mdclass.TypeDescriptionProvider typed) {
                if (target.getObjectBelonging() == ObjectBelonging.ADOPTED) {
                    throw new MetadataOperationException(MetadataOperationCode.UNSUPPORTED_IN_EXTENSION,
                            "Set fillValue on the original attribute or on an attribute owned by the extension", false); //$NON-NLS-1$
                }
                target.eSet(reference, TypedMetadataValue.forFillValue(value, typed.getTypeDescription(),
                        address -> resolveFillValueReference(configuration, address)));
                return;
            }
            if (applyCommandGroupValue(target, reference, value, platformVersion)) {
                return;
            }
            if (applyTypeDescriptionProperty(configuration, target, reference, value, transaction, preResolvedTypes)) {
                return;
            }
            applyReferenceValue(configuration, target, reference, value, platformVersion);
            return;
        }
        if (eFeature.isMany()) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "Collection attribute updates are not supported: " + fieldName, false); //$NON-NLS-1$
        }
        if (!(eFeature instanceof EAttribute attribute)) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "Unsupported field type: " + fieldName, false); //$NON-NLS-1$
        }

        Object converted = convertAttributeValue(attribute, value);
        target.eSet(eFeature, converted);
    }

    /**
     * Sets {@code ScheduledJob.schedule} (the {@code Schedule.schedule} file) with "replace" semantics,
     * see {@link ScheduledJobScheduleApplier}. An existing schedule is rewritten in place; a missing one
     * is attached as a BM top object with a generated external-property FQN before the reference is
     * bound — the pattern of {@code Role.rights} and {@code BasicForm.form}. The value is parsed before
     * anything is attached, so a refused value leaves no orphan top object.
     */
    private void applyScheduledJobSchedule(com._1c.g5.v8.dt.metadata.mdclass.ScheduledJob job, Object value,
            IBmPlatformTransaction transaction) {
        com._1c.g5.v8.dt.schedule.model.Schedule existing = job.getSchedule();
        // A job without Schedule.schedule does not return null: EDT hands out an unresolved proxy to the
        // expected external object. Editing the proxy persists nothing (live probe: success reported,
        // no file on disk), so a proxy means "no schedule yet".
        if (existing != null && !existing.eIsProxy()) {
            ScheduledJobScheduleApplier.fill(existing, value);
            LOG.info("applyScheduledJobSchedule: rewrote existing schedule of %s", job.getName()); //$NON-NLS-1$
            return;
        }
        com._1c.g5.v8.dt.schedule.model.Schedule created = ScheduledJobScheduleApplier.newDefaultSchedule();
        ScheduledJobScheduleApplier.fill(created, value);
        if (!(created instanceof IBmObject createdBm)) {
            throw new MetadataOperationException(MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Created Schedule is not a BM object", false); //$NON-NLS-1$
        }
        IBmNamespace namespace = job instanceof IBmObject jobBm ? jobBm.bmGetNamespace() : null;
        if (namespace == null || transaction == null) {
            throw new MetadataOperationException(MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Scheduled job is not attached to a BM transaction: " + job.getName(), false); //$NON-NLS-1$
        }
        String externalFqn = gateway.getTopObjectFqnGenerator()
                .generateExternalPropertyFqn(job, MdClassPackage.Literals.SCHEDULED_JOB__SCHEDULE);
        if (externalFqn == null || externalFqn.isBlank()) {
            throw new MetadataOperationException(MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Cannot generate external FQN for ScheduledJob.schedule", false); //$NON-NLS-1$
        }
        transaction.attachTopObject(namespace, createdBm, externalFqn);
        Object attached = transaction.getTopObjectByFqn(namespace, externalFqn);
        if (!(attached instanceof com._1c.g5.v8.dt.schedule.model.Schedule schedule)) {
            throw new MetadataOperationException(MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Attached Schedule is not resolvable: " + externalFqn, false); //$NON-NLS-1$
        }
        job.setSchedule(schedule);
        LOG.info("applyScheduledJobSchedule: attached new schedule %s (previous: %s)", externalFqn, //$NON-NLS-1$
                existing == null ? "none" : "unresolved proxy"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private boolean isFillValueReference(EReference reference) {
        return "fillValue".equals(reference.getName()) && reference.isContainment() && !reference.isMany(); //$NON-NLS-1$
    }

    private com._1c.g5.v8.dt.mcore.ColorDef paletteRgb(Object value) {
        if (!(value instanceof Map<?, ?> rgb) || !rgb.keySet().equals(Set.of("red", "green", "blue"))) { //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            throw new MetadataOperationException(MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    "Palette color requires red, green and blue integer channels", false); //$NON-NLS-1$
        }
        var color = McoreFactory.eINSTANCE.createColorDef();
        color.setRed(rgbChannel(rgb, "red")); //$NON-NLS-1$
        color.setGreen(rgbChannel(rgb, "green")); //$NON-NLS-1$
        color.setBlue(rgbChannel(rgb, "blue")); //$NON-NLS-1$
        return color;
    }

    private int rgbChannel(Map<?, ?> rgb, String channel) {
        if (rgb.get(channel) instanceof Number number) {
            try {
                int value = new BigDecimal(number.toString()).intValueExact();
                if (value >= 0 && value <= 255) {
                    return value;
                }
            } catch (IllegalArgumentException | ArithmeticException invalid) {
                // The refusal below identifies the invalid channel.
            }
        }
        throw new MetadataOperationException(MetadataOperationCode.INVALID_PROPERTY_VALUE,
                "Palette " + channel + " must be an integer between 0 and 255", false); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private boolean isChoiceReference(EReference reference) {
        return reference.isContainment() && reference.isMany()
                && ("choiceParameters".equals(reference.getName()) //$NON-NLS-1$
                    || "choiceParameterLinks".equals(reference.getName())); //$NON-NLS-1$
    }

    private TypedMetadataValue.ResolvedReference resolveFillValueReference(Configuration configuration, String address) {
        if (configuration == null) {
            return null;
        }
        String[] parts = address.split("\\.", -1); //$NON-NLS-1$
        if (parts.length < 3 || parts.length > 4 || parts[parts.length - 1].isBlank()) {
            return null;
        }
        String ownerFqn = parts[0] + "." + parts[1]; //$NON-NLS-1$
        MdObject owner = resolveByFqn(configuration, ownerFqn);
        if (owner == null) {
            return null;
        }
        EObject referenceType = objectFeature(objectFeature(owner, "producedTypes"), "refType"); //$NON-NLS-1$ //$NON-NLS-2$
        if (!(objectFeature(referenceType, "type") instanceof TypeItem type)) { //$NON-NLS-1$
            return null;
        }
        EObject referenced;
        if (parts.length == 4) {
            referenced = resolveByFqn(configuration, address);
            if (!(referenced instanceof com._1c.g5.v8.dt.metadata.mdclass.EnumValue)) {
                return null;
            }
        } else if ("EmptyRef".equalsIgnoreCase(parts[2]) || "ПустаяСсылка".equalsIgnoreCase(parts[2])) { //$NON-NLS-1$ //$NON-NLS-2$
            referenced = objectFeature(referenceType, "emptyRef"); //$NON-NLS-1$
        } else if ("Enum".equals(owner.eClass().getName())) { //$NON-NLS-1$
            referenced = resolveByFqn(configuration, ownerFqn + ".EnumValue." + parts[2]); //$NON-NLS-1$
        } else {
            referenced = PredefinedWriter.findByNameExact(owner, parts[2]);
        }
        return referenced == null ? null : new TypedMetadataValue.ResolvedReference(
                referenced, com._1c.g5.v8.dt.mcore.util.McoreUtil.getTypeName(type));
    }

    private EObject objectFeature(EObject object, String name) {
        EStructuralFeature feature = object == null ? null : object.eClass().getEStructuralFeature(name);
        return feature != null && object.eGet(feature) instanceof EObject value ? value : null;
    }

    private boolean applyCommandGroupValue(MdObject target, EReference reference, Object value, String platformVersion) {
        if (!(target instanceof BasicCommand command) || reference == null
                || !"group".equalsIgnoreCase(reference.getName())) { //$NON-NLS-1$
            return false;
        }
        if (value == null || String.valueOf(value).trim().isBlank()) {
            command.setGroup(null);
            return true;
        }
        org.eclipse.emf.ecore.resource.ResourceSet resourceSet = target.eResource() == null
                ? null : target.eResource().getResourceSet();
        Optional<CommandGroup> group = commandGroupResolver.resolveStandardCommandGroup(
                resourceSet,
                value,
                platformVersion);
        if (group.isPresent()) {
            command.setGroup(group.get());
            return true;
        }
        if (commandGroupResolver.isStandardCommandGroup(value)) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    "Standard command group is not available in EDT platform resource: " + value //$NON-NLS-1$
                            + " (platformVersion=" + (platformVersion == null ? "" : platformVersion) + ")", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    false);
        }
        return false;
    }

    private boolean applyTypeDescriptionProperty(Configuration configuration, MdObject target, EReference reference,
            Object value, IBmPlatformTransaction transaction, Map<String, TypeItem> preResolvedTypes) {
        if (target == null || reference == null || !reference.isContainment()) {
            return false;
        }
        if (!isTypeDescriptionPropertyName(reference.getName())) {
            return false;
        }
        if (value instanceof TypeDescription typeDescription) {
            target.eSet(reference, typeDescription);
            return true;
        }
        TypeDescription typeDescription = createTypeDescription(configuration, target, reference, value,
                transaction, preResolvedTypes);
        target.eSet(reference, typeDescription);
        return true;
    }

    private boolean isTypeDescriptionPropertyName(String name) {
        if (name == null) {
            return false;
        }
        return switch (name) {
            case "type", "commandParameterType", "source" -> true; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            default -> false;
        };
    }

    private TypeDescription createTypeDescription(Configuration configuration, MdObject target, EReference reference,
            Object value, IBmPlatformTransaction transaction, Map<String, TypeItem> preResolvedTypes) {
        List<TypeSpec> specs = normalizeTypeSpecs(value);
        if (specs.isEmpty()) {
            throw new MetadataOperationException(MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    "TypeDescription field '" + reference.getName() + "' requires at least one type", false); //$NON-NLS-1$ //$NON-NLS-2$
        }
        TypeDescription description = McoreFactory.eINSTANCE.createTypeDescription();
        for (TypeSpec spec : specs) {
            TypeItem item = lookupPreResolvedTypeItem(preResolvedTypes, spec.typeQuery());
            if (item == null && target instanceof BasicFeature feature) {
                item = resolveTypeItemForFeature(feature, configuration, spec.typeQuery(), preResolvedTypes);
            }
            if (item == null) {
                item = resolveTypeItemFromTypeProvider(target, configuration, reference, spec.typeQuery());
                if (item != null) {
                    cacheResolvedTypeItem(preResolvedTypes, spec.typeQuery(), item);
                }
            }
            if (item == null) {
                item = resolveSimpleTypeItemFromConfiguration(configuration, spec.typeQuery());
            }
            TypeItem txItem = toTransactionTypeItem(transaction, item, spec);
            if (txItem == null) {
                throw new MetadataOperationException(MetadataOperationCode.INVALID_PROPERTY_VALUE,
                        "Type not found for field '" + reference.getName() + "': " + spec.typeQuery(), false); //$NON-NLS-1$ //$NON-NLS-2$
            }
            description.getTypes().add(txItem);
            applyCompositeQualifier(description, txItem, spec);
        }
        return description;
    }

    private void applyCompositeQualifier(TypeDescription description, TypeItem type, TypeSpec spec) {
        String typeName = resolveTypeNameForQualifiers(type, spec);
        if (isNumberType(typeName) && description.getNumberQualifiers() == null) {
            NumberQualifiers nq = McoreFactory.eINSTANCE.createNumberQualifiers();
            nq.setPrecision(firstPositive(spec.numberPrecision(), null, 15));
            nq.setScale(firstNonNegative(spec.numberScale(), null, 2));
            nq.setNonNegative(Boolean.TRUE.equals(spec.numberNonNegative()));
            description.setNumberQualifiers(nq);
        } else if (isStringType(typeName) && description.getStringQualifiers() == null) {
            StringQualifiers sq = McoreFactory.eINSTANCE.createStringQualifiers();
            sq.setLength(resolveStringLength(spec.stringLength(), null, 150));
            sq.setFixed(Boolean.TRUE.equals(spec.stringFixed()));
            description.setStringQualifiers(sq);
        } else if (isDateType(typeName) && description.getDateQualifiers() == null) {
            DateQualifiers dq = McoreFactory.eINSTANCE.createDateQualifiers();
            dq.setDateFractions(spec.dateFractions() != null ? spec.dateFractions() : DateFractions.DATE_TIME);
            description.setDateQualifiers(dq);
        }
    }

    private TypeItem toTransactionTypeItem(IBmPlatformTransaction transaction, TypeItem item, TypeSpec spec) {
        if (item == null) {
            return null;
        }
        try {
            TypeItem txItem = transaction.toTransactionObject(item);
            if (txItem != null) {
                return txItem;
            }
        } catch (RuntimeException e) {
            LOG.debug("toTransactionTypeItem failed for type=%s: %s", //$NON-NLS-1$
                    spec == null ? null : spec.typeQuery(), e.getMessage());
        }
        TypeItem namespaceItem = resolveTypeItemInCandidateNamespace(transaction, item, spec);
        if (namespaceItem != null) {
            return namespaceItem;
        }
        return resolveExternalTypeItemCandidate(transaction, item, spec);
    }

    private List<TypeSpec> normalizeTypeSpecs(Object value) {
        if (value instanceof List<?> list) {
            List<TypeSpec> specs = new ArrayList<>();
            for (Object item : list) {
                specs.addAll(normalizeTypeSpecs(item));
            }
            return specs;
        }
        if (value instanceof Map<?, ?> map) {
            Object types = getMapValueIgnoreCase(map, "types"); //$NON-NLS-1$
            if (types != null) {
                return normalizeTypeSpecs(types);
            }
        }
        return List.of(normalizeTypeSpec(value));
    }

    private boolean isCompositeTypeValue(Object value) {
        return value instanceof List<?> || value instanceof Map<?, ?> map
                && getMapValueIgnoreCase(map, "types") != null; //$NON-NLS-1$
    }

    /**
     * Sets the type (TypeDescription) on a BasicFeature using a pre-resolved TypeItem.
     * <p>The TypeItem must have been resolved in a read transaction before entering
     * the write transaction, then converted via {@code transaction.toTransactionObject()}.</p>
     */
    private void setAttributeType(
            BasicFeature feature,
            TypeItem preResolvedTypeItem,
            TypeSpec typeSpec,
            IBmPlatformTransaction transaction
    ) {
        applyResolvedTypeDescription(feature, feature.getType(), preResolvedTypeItem, typeSpec, transaction);
    }

    /**
     * Resolves a type query into a TypeDescription and assigns it to any model object that owns a
     * containment {@code type} reference. BasicFeature keeps its fill-value repair; Constant uses the
     * same TypeDescription construction without pretending to be a BasicFeature.
     */
    private void applyResolvedTypeDescription(
            EObject typeHolder,
            TypeDescription existingType,
            TypeItem preResolvedTypeItem,
            TypeSpec typeSpec,
            IBmPlatformTransaction transaction
    ) {
        TypeItem txTypeItem = null;
        if (preResolvedTypeItem != null) {
            try {
                txTypeItem = transaction.toTransactionObject(preResolvedTypeItem);
            } catch (RuntimeException e) {
                LOG.debug("applyResolvedTypeDescription: toTransactionObject failed for type=%s holder=%s: %s", //$NON-NLS-1$
                        typeSpec == null ? null : typeSpec.typeQuery(),
                        typeHolder == null ? null : typeHolder.eClass().getName(),
                        e.getMessage());
            }
        }
        if (txTypeItem == null) {
            txTypeItem = resolveTypeItemInCurrentNamespace(transaction, typeHolder, typeSpec, preResolvedTypeItem);
        }
        if (txTypeItem == null) {
            txTypeItem = resolveTypeItemInCandidateNamespace(transaction, preResolvedTypeItem, typeSpec);
        }
        if (txTypeItem == null) {
            txTypeItem = resolveExternalTypeItemCandidate(transaction, preResolvedTypeItem, typeSpec);
        }
        if (txTypeItem == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    "Type value cannot be resolved in transaction namespace: " //$NON-NLS-1$
                            + (typeSpec == null ? null : typeSpec.typeQuery()),
                    false);
        }
        TypeDescription typeDesc = McoreFactory.eINSTANCE.createTypeDescription();
        typeDesc.getTypes().add(txTypeItem);

        String typeName = resolveTypeNameForQualifiers(preResolvedTypeItem, typeSpec);
        if (isNumberType(typeName)) {
            NumberQualifiers nq = McoreFactory.eINSTANCE.createNumberQualifiers();
            Integer precision = typeSpec == null ? null : typeSpec.numberPrecision();
            Integer scale = typeSpec == null ? null : typeSpec.numberScale();
            Boolean nonNegative = typeSpec == null ? null : typeSpec.numberNonNegative();
            NumberQualifiers existing = existingType == null ? null : existingType.getNumberQualifiers();
            nq.setPrecision(firstPositive(precision, existing == null ? null : existing.getPrecision(), 15));
            nq.setScale(firstNonNegative(scale, existing == null ? null : existing.getScale(), 2));
            nq.setNonNegative(nonNegative != null
                    ? nonNegative.booleanValue()
                    : (existing != null && existing.isNonNegative()));
            typeDesc.setNumberQualifiers(nq);
        } else if (isStringType(typeName)) {
            StringQualifiers sq = McoreFactory.eINSTANCE.createStringQualifiers();
            Integer length = typeSpec == null ? null : typeSpec.stringLength();
            Boolean fixed = typeSpec == null ? null : typeSpec.stringFixed();
            StringQualifiers existing = existingType == null ? null : existingType.getStringQualifiers();
            sq.setLength(resolveStringLength(length, existing, 150));
            sq.setFixed(fixed != null
                    ? fixed.booleanValue()
                    : (existing != null && existing.isFixed()));
            typeDesc.setStringQualifiers(sq);
        } else if (isDateType(typeName)) {
            DateQualifiers dq = McoreFactory.eINSTANCE.createDateQualifiers();
            DateFractions fractions = typeSpec == null ? null : typeSpec.dateFractions();
            DateQualifiers existing = existingType == null ? null : existingType.getDateQualifiers();
            dq.setDateFractions(fractions != null
                    ? fractions
                    : (existing != null && existing.getDateFractions() != null
                            ? existing.getDateFractions()
                            : DateFractions.DATE_TIME));
            typeDesc.setDateQualifiers(dq);
        }

        setTypeDescriptionOnEObject(typeHolder, typeDesc);
        if (typeHolder instanceof BasicFeature feature) {
            fixNullNumberFillValue(feature, typeName);
        }
    }

    /**
     * Fix NPE in ValueWriter.writeValue(): some EDT EMF adapters react to setType()
     * by creating a NumberValue with null BigDecimal as FillValue.
     * If found, replace with BigDecimal.ZERO so XML serialization succeeds.
     */
    private void fixNullNumberFillValue(BasicFeature feature, String typeName) {
        if (!isNumberType(typeName)) {
            return;
        }
        EStructuralFeature fillValueFeature = feature.eClass().getEStructuralFeature("fillValue"); //$NON-NLS-1$
        if (fillValueFeature == null) {
            return;
        }
        Object current = feature.eGet(fillValueFeature);
        if (current instanceof NumberValue nv && nv.getValue() == null) {
            nv.setValue(BigDecimal.ZERO);
            LOG.debug("fixNullNumberFillValue: fixed null BigDecimal in FillValue for %s", //$NON-NLS-1$
                    feature.eClass().getName());
        }
    }

    /**
     * Resolves a type query for a Constant. Constants expose a containment {@code type} reference but
     * are not BasicFeature instances, so they need their own pre-resolution path.
     */
    private TypeItem resolveTypeItemForConstant(
            com._1c.g5.v8.dt.metadata.mdclass.Constant constant,
            Configuration configuration,
            String typeQuery,
            Map<String, TypeItem> preResolvedTypes
    ) {
        if (constant == null || typeQuery == null || typeQuery.isBlank()) {
            return null;
        }
        TypeItem fromProvider = resolveTypeItemFromTypeProviderForHolder(constant, configuration, typeQuery);
        if (fromProvider != null) {
            cacheResolvedTypeItem(preResolvedTypes, typeQuery, fromProvider);
            return fromProvider;
        }
        TypeItem fromConfiguration = resolveSimpleTypeItemFromConfiguration(configuration, typeQuery);
        if (fromConfiguration != null) {
            cacheResolvedTypeItem(preResolvedTypes, typeQuery, fromConfiguration);
            return fromConfiguration;
        }
        return lookupPreResolvedTypeItem(preResolvedTypes, typeQuery);
    }

    private TypeItem resolveExternalTypeItemCandidate(
            IBmPlatformTransaction transaction,
            TypeItem candidate,
            TypeSpec typeSpec
    ) {
        if (candidate == null) {
            return null;
        }
        if (!(candidate instanceof IBmObject bmObject)) {
            return candidate;
        }

        URI uri = null;
        try {
            uri = bmObject.bmGetUri();
        } catch (RuntimeException e) {
            LOG.debug("resolveExternalTypeItemCandidate: cannot read URI for type=%s: %s", //$NON-NLS-1$
                    typeSpec == null ? null : typeSpec.typeQuery(),
                    e.getMessage());
        }
        if (uri != null) {
            try {
                EObject external = transaction.getExternalObjectByUri(uri);
                if (external instanceof TypeItem externalType) {
                    LOG.debug("resolveExternalTypeItemCandidate: using external TypeItem by URI for type=%s", //$NON-NLS-1$
                            typeSpec == null ? null : typeSpec.typeQuery());
                    return externalType;
                }
            } catch (RuntimeException e) {
                LOG.debug("resolveExternalTypeItemCandidate: external lookup failed for type=%s uri=%s: %s", //$NON-NLS-1$
                        typeSpec == null ? null : typeSpec.typeQuery(),
                        uri,
                        e.getMessage());
            }
        }

        try {
            IBmNamespace namespace = bmObject.bmGetNamespace();
            if (namespace == null) {
                LOG.debug("resolveExternalTypeItemCandidate: fallback to detached TypeItem for type=%s", //$NON-NLS-1$
                        typeSpec == null ? null : typeSpec.typeQuery());
                return candidate;
            }
            if (isSimpleTypeSpec(typeSpec, candidate)) {
                LOG.debug("resolveExternalTypeItemCandidate: fallback to cross-namespace simple TypeItem for type=%s", //$NON-NLS-1$
                        typeSpec == null ? null : typeSpec.typeQuery());
                return candidate;
            }
        } catch (RuntimeException e) {
            LOG.debug("resolveExternalTypeItemCandidate: namespace probe failed for type=%s: %s", //$NON-NLS-1$
                    typeSpec == null ? null : typeSpec.typeQuery(),
                    e.getMessage());
        }
        return null;
    }

    private TypeItem resolveTypeItemInCandidateNamespace(
            IBmPlatformTransaction transaction,
            TypeItem candidate,
            TypeSpec typeSpec
    ) {
        if (!(candidate instanceof IBmObject bmObject)) {
            return null;
        }
        IBmNamespace candidateNamespace;
        try {
            candidateNamespace = bmObject.bmGetNamespace();
        } catch (RuntimeException e) {
            LOG.debug("resolveTypeItemInCandidateNamespace: failed to get namespace for type=%s: %s", //$NON-NLS-1$
                    typeSpec == null ? null : typeSpec.typeQuery(),
                    e.getMessage());
            return null;
        }
        if (candidateNamespace == null) {
            return null;
        }

        Set<String> queries = new LinkedHashSet<>();
        if (typeSpec != null && typeSpec.typeQuery() != null && !typeSpec.typeQuery().isBlank()) {
            queries.addAll(expandTypeQueries(typeSpec.typeQuery()));
        }
        String candidateName = firstNonBlank(
                candidate.getName(),
                candidate.getNameRu(),
                McoreUtil.getTypeName(candidate),
                McoreUtil.getTypeNameRu(candidate));
        if (candidateName != null) {
            queries.addAll(expandTypeQueries(candidateName));
        }
        if (queries.isEmpty()) {
            return null;
        }

        try {
            IBmTransaction namespaceTx = transaction.getNamespaceBoundTransaction(candidateNamespace);
            TypeItem mapped = namespaceTx.toTransactionObject(candidate);
            if (mapped != null && matchesTypeRef(mapped, queries)) {
                return mapped;
            }
            TypeItem fromNamespaceTx = findTypeItemInTransaction(namespaceTx, queries);
            if (fromNamespaceTx != null) {
                return fromNamespaceTx;
            }
            TypeItem top = findTypeItem(transaction.getTopObjectIterator(candidateNamespace, McorePackage.eINSTANCE.getType()),
                    queries);
            if (top != null) {
                return top;
            }
            return findTypeItem(
                    transaction.getContainedObjectIterator(candidateNamespace, McorePackage.eINSTANCE.getType()),
                    queries);
        } catch (RuntimeException e) {
            LOG.debug("resolveTypeItemInCandidateNamespace: failed for type=%s: %s", //$NON-NLS-1$
                    typeSpec == null ? null : typeSpec.typeQuery(),
                    e.getMessage());
            return null;
        }
    }

    private boolean isSimpleTypeSpec(TypeSpec typeSpec, TypeItem typeItem) {
        if (canonicalSimpleTypeName(typeSpec == null ? null : typeSpec.typeQuery()) != null) {
            return true;
        }
        String byTypeItem = firstNonBlank(
                typeItem == null ? null : typeItem.getName(),
                typeItem == null ? null : typeItem.getNameRu(),
                typeItem == null ? null : McoreUtil.getTypeName(typeItem),
                typeItem == null ? null : McoreUtil.getTypeNameRu(typeItem));
        return isSimpleTypeToken(byTypeItem);
    }

    private TypeItem resolveTypeItemInCurrentNamespace(
            IBmPlatformTransaction transaction,
            EObject contextObject,
            TypeSpec typeSpec,
            TypeItem fallbackTypeItem
    ) {
        Set<String> queries = new LinkedHashSet<>();
        if (typeSpec != null && typeSpec.typeQuery() != null && !typeSpec.typeQuery().isBlank()) {
            queries.addAll(expandTypeQueries(typeSpec.typeQuery()));
        }
        if (fallbackTypeItem != null) {
            String fallbackName = firstNonBlank(
                    fallbackTypeItem.getName(),
                    fallbackTypeItem.getNameRu(),
                    McoreUtil.getTypeName(fallbackTypeItem),
                    McoreUtil.getTypeNameRu(fallbackTypeItem));
            if (fallbackName != null) {
                queries.addAll(expandTypeQueries(fallbackName));
            }
        }
        if (queries.isEmpty()) {
            return null;
        }

        // First try namespace-bound transaction from the context BM object.
        TypeItem fromContext = findTypeItemInContextTransaction(contextObject, queries);
        if (fromContext != null) {
            return fromContext;
        }

        // Then resolve via platform namespace iterators.
        IBmNamespace namespace = resolveNamespace(contextObject);
        if (namespace != null) {
            IBmTransaction namespaceTx = transaction.getNamespaceBoundTransaction(namespace);
            TypeItem fromNamespaceTx = findTypeItemInTransaction(namespaceTx, queries);
            if (fromNamespaceTx != null) {
                return fromNamespaceTx;
            }
            TypeItem top = findTypeItem(transaction.getTopObjectIterator(namespace, McorePackage.eINSTANCE.getType()), queries);
            if (top != null) {
                return top;
            }
            TypeItem contained = findTypeItem(
                    transaction.getContainedObjectIterator(namespace, McorePackage.eINSTANCE.getType()),
                    queries);
            if (contained != null) {
                return contained;
            }
        }

        // Final fallback: if platform transaction is also namespace-bound transaction,
        // search all visible types from this transaction view.
        if (transaction instanceof IBmTransaction plainTx) {
            TypeItem fromPlainTx = findTypeItemInTransaction(plainTx, queries);
            if (fromPlainTx != null) {
                return fromPlainTx;
            }
        }
        return null;
    }

    private IBmNamespace resolveNamespace(EObject object) {
        if (object == null) {
            return null;
        }
        if (object instanceof IBmObject bmObject) {
            try {
                IBmNamespace namespace = bmObject.bmGetNamespace();
                if (namespace != null) {
                    return namespace;
                }
            } catch (RuntimeException e) {
                LOG.debug("Failed to read namespace from BM object=%s: %s", //$NON-NLS-1$
                        object.eClass().getName(),
                        e.getMessage());
            }
        }
        try {
            IBmModelManager modelManager = gateway.getBmModelManager();
            var model = modelManager.getModel(object);
            if (model == null) {
                return null;
            }
            IProject project = modelManager.getProject(model);
            if (project == null || !project.exists()) {
                return null;
            }
            return modelManager.getBmNamespace(project);
        } catch (RuntimeException e) {
            LOG.debug("Failed to resolve BM namespace for object=%s: %s", //$NON-NLS-1$
                    object.eClass().getName(),
                    e.getMessage());
            return null;
        }
    }

    private TypeItem findTypeItemInContextTransaction(EObject contextObject, Set<String> queries) {
        if (!(contextObject instanceof IBmObject bmObject)) {
            return null;
        }
        IBmTransaction tx;
        try {
            tx = bmObject.bmGetTransaction();
        } catch (RuntimeException e) {
            LOG.debug("Failed to read BM transaction from context=%s: %s", //$NON-NLS-1$
                    contextObject.eClass().getName(),
                    e.getMessage());
            return null;
        }
        return findTypeItemInTransaction(tx, queries);
    }

    private TypeItem findTypeItemInTransaction(IBmTransaction tx, Set<String> queries) {
        if (tx == null || queries == null || queries.isEmpty()) {
            return null;
        }
        TypeItem top = findTypeItem(tx.getTopObjectIterator(McorePackage.eINSTANCE.getType()), queries);
        if (top != null) {
            return top;
        }
        return findTypeItem(tx.getContainedObjectIterator(McorePackage.eINSTANCE.getType()), queries);
    }

    private String resolveTypeNameForQualifiers(TypeItem resolvedTypeItem, TypeSpec typeSpec) {
        String byTypeItem = firstNonBlank(
                resolvedTypeItem == null ? null : resolvedTypeItem.getName(),
                resolvedTypeItem == null ? null : resolvedTypeItem.getNameRu(),
                resolvedTypeItem == null ? null : McoreUtil.getTypeName(resolvedTypeItem),
                resolvedTypeItem == null ? null : McoreUtil.getTypeNameRu(resolvedTypeItem));
        if (byTypeItem != null) {
            return byTypeItem;
        }
        String byQuery = canonicalSimpleTypeName(typeSpec == null ? null : typeSpec.typeQuery());
        if (byQuery != null) {
            return byQuery;
        }
        return typeSpec == null ? null : typeSpec.typeQuery();
    }

    private void cacheResolvedTypeItem(Map<String, TypeItem> cache, String typeQuery, TypeItem item) {
        if (cache == null || item == null || typeQuery == null || typeQuery.isBlank()) {
            return;
        }
        cache.put(typeQuery, item);
        for (String alias : expandTypeQueries(typeQuery)) {
            cache.putIfAbsent(alias, item);
        }
    }

    private TypeItem lookupPreResolvedTypeItem(Map<String, TypeItem> cache, String typeQuery) {
        if (cache == null || typeQuery == null || typeQuery.isBlank()) {
            return null;
        }
        TypeItem direct = cache.get(typeQuery);
        if (direct != null) {
            return direct;
        }
        for (String alias : expandTypeQueries(typeQuery)) {
            TypeItem item = cache.get(alias);
            if (item != null) {
                return item;
            }
        }
        return null;
    }

    private TypeItem resolveTypeItemForFeature(
            BasicFeature feature,
            Configuration configuration,
            String typeQuery,
            Map<String, TypeItem> preResolvedTypes
    ) {
        if (typeQuery == null || typeQuery.isBlank()) {
            return null;
        }
        TypeItem fromFeature = resolveTypeItemFromFeature(feature, typeQuery);
        if (fromFeature != null) {
            cacheResolvedTypeItem(preResolvedTypes, typeQuery, fromFeature);
            return fromFeature;
        }
        TypeItem fromTypeProvider = resolveTypeItemFromTypeProvider(feature, configuration, typeQuery);
        if (fromTypeProvider != null) {
            cacheResolvedTypeItem(preResolvedTypes, typeQuery, fromTypeProvider);
            return fromTypeProvider;
        }
        TypeItem fromConfiguration = resolveSimpleTypeItemFromConfiguration(configuration, typeQuery);
        if (fromConfiguration != null) {
            cacheResolvedTypeItem(preResolvedTypes, typeQuery, fromConfiguration);
            return fromConfiguration;
        }
        return lookupPreResolvedTypeItem(preResolvedTypes, typeQuery);
    }

    private TypeItem resolveTypeItemFromFeature(BasicFeature feature, String typeQuery) {
        if (feature == null || typeQuery == null || typeQuery.isBlank()) {
            return null;
        }
        TypeDescription typeDescription = feature.getType();
        if (typeDescription == null || typeDescription.getTypes().isEmpty()) {
            return null;
        }
        Set<String> queries = expandTypeQueries(typeQuery);
        for (TypeItem item : typeDescription.getTypes()) {
            if (item != null && matchesTypeRef(item, queries)) {
                return item;
            }
        }
        return null;
    }

    private TypeItem resolveTypeItemFromTypeProvider(BasicFeature feature, EObject context, String typeQuery) {
        if (feature == null || typeQuery == null || typeQuery.isBlank()) {
            return null;
        }
        EReference typeReference = resolveTypeReference(feature);
        if (typeReference == null) {
            return null;
        }
        return resolveTypeItemFromTypeProvider(feature, context, typeReference, typeQuery);
    }

    private TypeItem resolveTypeItemFromTypeProviderForHolder(EObject typeHolder, EObject context, String typeQuery) {
        if (typeHolder == null || typeQuery == null || typeQuery.isBlank()) {
            return null;
        }
        EReference typeReference = resolveTypeReferenceForHolder(typeHolder);
        if (typeReference == null) {
            return null;
        }
        return resolveTypeItemFromTypeProvider(typeHolder, context, typeReference, typeQuery);
    }

    private TypeItem resolveTypeItemFromTypeProvider(EObject context, EObject parentContext,
            EReference typeReference, String typeQuery) {
        if (context == null || typeReference == null || typeQuery == null || typeQuery.isBlank()) {
            return null;
        }
        Set<String> queries = expandTypeQueries(typeQuery);
        try {
            TypeDescriptionInfoWithTypeInfo info = TypeProviderService.INSTANCE
                    .getTypeDescriptionInfoWithTypeInfo(context, typeReference, null);
            TypeItem direct = findTypeItemInTypeInfo(info, queries);
            if (direct != null) {
                return direct;
            }
        } catch (RuntimeException e) {
            LOG.debug("TypeProviderService resolve failed for type=%s context=%s reference=%s: %s", //$NON-NLS-1$
                    typeQuery,
                    context.eClass().getName(),
                    typeReference.getName(),
                    e.getMessage());
        }
        if (parentContext == null) {
            return null;
        }
        try {
            TypeDescriptionInfoWithTypeInfo contextualInfo = TypeProviderService.INSTANCE
                    .getTypeDescriptionInfoWithTypeInfo(context, parentContext, typeReference, null);
            TypeItem contextual = findTypeItemInTypeInfo(contextualInfo, queries);
            if (contextual != null) {
                return contextual;
            }
            LOG.debug("TypeProviderService returned no matching types for type=%s context=%s parentContext=%s", //$NON-NLS-1$
                    typeQuery,
                    context.eClass().getName(),
                    parentContext.eClass().getName());
            return null;
        } catch (RuntimeException e) {
            LOG.debug("TypeProviderService contextual resolve failed for type=%s context=%s parentContext=%s: %s", //$NON-NLS-1$
                    typeQuery,
                    context.eClass().getName(),
                    parentContext.eClass().getName(),
                    e.getMessage());
            return null;
        }
    }

    private TypeItem findTypeItemInTypeInfo(TypeDescriptionInfoWithTypeInfo info, Set<String> queries) {
        if (info == null || info.getTypeInfos() == null || info.getTypeInfos().isEmpty() || queries == null
                || queries.isEmpty()) {
            return null;
        }
        for (String query : queries) {
            TypeItem byCode = findTypeItemByCode(info, query);
            if (byCode != null) {
                return byCode;
            }
        }
        for (TypeInfo typeInfo : info.getTypeInfos()) {
            if (typeInfo == null || typeInfo.getType() == null) {
                continue;
            }
            if (matchesTypeInfo(typeInfo, queries)) {
                return typeInfo.getType();
            }
        }
        return null;
    }

    private TypeItem findTypeItemByCode(TypeDescriptionInfoWithTypeInfo info, String query) {
        if (info == null || query == null || query.isBlank()) {
            return null;
        }
        TypeInfo nonSetType = info.getTypeInfo(query, false);
        if (nonSetType != null && nonSetType.getType() != null) {
            return nonSetType.getType();
        }
        TypeInfo typeSet = info.getTypeInfo(query, true);
        if (typeSet != null && typeSet.getType() != null) {
            return typeSet.getType();
        }
        return null;
    }

    private boolean matchesTypeInfo(TypeInfo typeInfo, Set<String> queries) {
        if (typeInfo == null || queries == null || queries.isEmpty()) {
            return false;
        }
        TypeItem typeItem = typeInfo.getType();
        if (typeItem != null && matchesTypeRef(typeItem, queries)) {
            return true;
        }
        String code = typeInfo.getCode() != null ? String.valueOf(typeInfo.getCode()) : null;
        String codeRu = typeInfo.getCodeRu() != null ? String.valueOf(typeInfo.getCodeRu()) : null;
        for (String query : queries) {
            if (matchesTypeToken(code, query) || matchesTypeToken(codeRu, query)) {
                return true;
            }
        }
        return false;
    }

    private void collectTypeCandidates(
            Map<String, FieldTypeCandidate> sink,
            TypeDescriptionInfoWithTypeInfo info
    ) {
        if (sink == null || info == null || info.getTypeInfos() == null || info.getTypeInfos().isEmpty()) {
            return;
        }
        for (TypeInfo typeInfo : info.getTypeInfos()) {
            if (typeInfo == null || typeInfo.getType() == null) {
                continue;
            }
            TypeItem type = typeInfo.getType();
            String name = firstNonBlank(type.getName(), ""); //$NON-NLS-1$
            String nameRu = firstNonBlank(type.getNameRu(), ""); //$NON-NLS-1$
            String code = typeInfo.getCode() != null ? String.valueOf(typeInfo.getCode()) : ""; //$NON-NLS-1$
            String codeRu = typeInfo.getCodeRu() != null ? String.valueOf(typeInfo.getCodeRu()) : ""; //$NON-NLS-1$
            String typeClass = describeTypeClass(typeInfo.getTypeClass());
            boolean simpleType = isSimpleTypeCandidate(name, nameRu, code, codeRu);
            String key = (name + "|" + nameRu + "|" + code + "|" + codeRu).toLowerCase(Locale.ROOT); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            sink.putIfAbsent(key, new FieldTypeCandidate(name, nameRu, code, codeRu, typeClass, simpleType));
        }
    }

    private void collectDependentParentTypeCandidates(Map<String, FieldTypeCandidate> sink, IProject project) {
        if (sink == null || project == null) {
            return;
        }
        IProject parentProject = resolveDependentParentProject(project);
        if (parentProject == null) {
            return;
        }
        try {
            readinessChecker.ensureReady(parentProject);
            executeRead(parentProject, tx -> {
                collectTypeCandidatesFromIterator(
                        sink,
                        tx.getTopObjectIterator(McorePackage.eINSTANCE.getType()),
                        "ParentConfiguration"); //$NON-NLS-1$
                collectTypeCandidatesFromIterator(
                        sink,
                        tx.getContainedObjectIterator(McorePackage.eINSTANCE.getType()),
                        "ParentConfiguration"); //$NON-NLS-1$
                return null;
            });
        } catch (RuntimeException e) {
            LOG.debug("collectDependentParentTypeCandidates failed for project=%s parent=%s: %s", //$NON-NLS-1$
                    project.getName(),
                    parentProject.getName(),
                    e.getMessage());
        }
    }

    private void collectTypeCandidatesFromIterator(Map<String, FieldTypeCandidate> sink,
            java.util.Iterator<IBmObject> iterator, String typeClass) {
        if (sink == null || iterator == null) {
            return;
        }
        while (iterator.hasNext()) {
            IBmObject object = iterator.next();
            if (!(object instanceof TypeItem type)) {
                continue;
            }
            String name = firstNonBlank(type.getName(), McoreUtil.getTypeName(type), ""); //$NON-NLS-1$
            String nameRu = firstNonBlank(type.getNameRu(), McoreUtil.getTypeNameRu(type), ""); //$NON-NLS-1$
            String code = firstNonBlank(McoreUtil.getTypeName(type), type.getName(), ""); //$NON-NLS-1$
            String codeRu = firstNonBlank(McoreUtil.getTypeNameRu(type), type.getNameRu(), ""); //$NON-NLS-1$
            boolean simpleType = isSimpleTypeCandidate(name, nameRu, code, codeRu);
            String key = (name + "|" + nameRu + "|" + code + "|" + codeRu).toLowerCase(Locale.ROOT); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            sink.putIfAbsent(key, new FieldTypeCandidate(name, nameRu, code, codeRu, typeClass, simpleType));
        }
    }

    private String describeTypeClass(Object typeClass) {
        if (typeClass == null) {
            return ""; //$NON-NLS-1$
        }
        if (typeClass instanceof Enum<?> enumValue) {
            return enumValue.name();
        }
        String reflected = firstNonBlank(
                invokeStringNoArgs(typeClass, "getName"), //$NON-NLS-1$
                invokeStringNoArgs(typeClass, "name"), //$NON-NLS-1$
                invokeStringNoArgs(typeClass, "getLiteral"), //$NON-NLS-1$
                invokeStringNoArgs(typeClass, "getCode")); //$NON-NLS-1$
        if (reflected != null && !reflected.isBlank() && !reflected.contains("@")) { //$NON-NLS-1$
            return reflected;
        }
        String text = String.valueOf(typeClass);
        if (text.contains("@")) { //$NON-NLS-1$
            return typeClass.getClass().getSimpleName();
        }
        return text;
    }

    private String invokeStringNoArgs(Object target, String methodName) {
        if (target == null || methodName == null || methodName.isBlank()) {
            return null;
        }
        try {
            Method method = target.getClass().getMethod(methodName);
            method.setAccessible(true);
            Object value = method.invoke(target);
            if (value == null) {
                return null;
            }
            String text = String.valueOf(value).trim();
            return text.isBlank() ? null : text;
        } catch (ReflectiveOperationException | SecurityException e) {
            return null;
        }
    }

    private EReference resolveTypeReference(BasicFeature feature) {
        if (feature == null) {
            return null;
        }
        EStructuralFeature resolved = resolveFeatureIgnoreCase(feature, "type"); //$NON-NLS-1$
        if (resolved instanceof EReference reference) {
            return reference;
        }
        return MdClassPackage.eINSTANCE.getBasicFeature_Type();
    }

    private EReference resolveTypeReferenceForHolder(EObject typeHolder) {
        if (typeHolder == null) {
            return null;
        }
        EStructuralFeature resolved = resolveStructuralFeatureIgnoreCase(typeHolder, "type"); //$NON-NLS-1$
        return resolved instanceof EReference reference ? reference : null;
    }

    /**
     * Resolves a TypeItem from BM by name match.
     * <p>Must be called within a read transaction ({@link IBmTransaction}).</p>
     */
    private TypeItem resolveTypeItem(String typeString, IBmTransaction tx) {
        Set<String> queries = expandTypeQueries(typeString);
        if (queries.isEmpty()) {
            return null;
        }

        TypeItem found = findTypeItem(tx.getTopObjectIterator(McorePackage.eINSTANCE.getType()), queries);
        if (found != null) {
            return found;
        }
        return findTypeItem(tx.getContainedObjectIterator(McorePackage.eINSTANCE.getType()), queries);
    }

    private TypeItem resolveSimpleTypeItemFromConfiguration(Configuration configuration, String typeString) {
        if (configuration == null || !isSimpleTypeQuery(typeString)) {
            return null;
        }
        Set<String> queries = expandTypeQueries(typeString);
        if (queries.isEmpty()) {
            return null;
        }
        TypeDescription rootType = extractTypeDescriptionFromEObject(configuration);
        if (rootType != null) {
            TypeItem item = findMatchingTypeItem(rootType, queries);
            if (item != null) {
                return item;
            }
        }
        TreeIterator<EObject> iterator = configuration.eAllContents();
        while (iterator.hasNext()) {
            EObject node = iterator.next();
            TypeDescription existingType = extractTypeDescriptionFromEObject(node);
            if (existingType == null) {
                continue;
            }
            TypeItem item = findMatchingTypeItem(existingType, queries);
            if (item != null) {
                return item;
            }
        }
        return null;
    }

    private TypeItem findMatchingTypeItem(TypeDescription typeDescription, Set<String> queries) {
        if (typeDescription == null || typeDescription.getTypes() == null || typeDescription.getTypes().isEmpty()) {
            return null;
        }
        for (TypeItem item : typeDescription.getTypes()) {
            if (item != null && matchesTypeRef(item, queries)) {
                return item;
            }
        }
        return null;
    }

    private TypeDescription extractTypeDescriptionFromEObject(EObject node) {
        if (node == null) {
            return null;
        }
        if (node instanceof BasicFeature feature) {
            return feature.getType();
        }
        EStructuralFeature typeFeature = resolveStructuralFeatureIgnoreCase(node, "type"); //$NON-NLS-1$
        if (typeFeature != null) {
            Object typeValue = node.eGet(typeFeature);
            if (typeValue instanceof TypeDescription typeDescription) {
                return typeDescription;
            }
        }
        EStructuralFeature typeDescriptionFeature = resolveStructuralFeatureIgnoreCase(node, "typeDescription"); //$NON-NLS-1$
        if (typeDescriptionFeature != null) {
            Object typeDescriptionValue = node.eGet(typeDescriptionFeature);
            if (typeDescriptionValue instanceof TypeDescription typeDescription) {
                return typeDescription;
            }
        }
        return null;
    }

    private TypeItem findTypeItem(java.util.Iterator<IBmObject> iterator, Set<String> queries) {
        while (iterator.hasNext()) {
            IBmObject obj = iterator.next();
            if (obj instanceof TypeItem item && matchesTypeRef(item, queries)) {
                return item;
            }
        }
        return null;
    }

    private Set<String> expandTypeQueries(String rawType) {
        String normalized = rawType == null ? null : rawType.trim();
        if (normalized == null || normalized.isBlank()) {
            return Set.of();
        }

        LinkedHashSet<String> queries = new LinkedHashSet<>();
        queries.add(normalized);

        int dot = normalized.indexOf('.');
        if (dot > 0 && dot + 1 < normalized.length()) {
            String prefix = normalized.substring(0, dot);
            String suffix = normalized.substring(dot + 1);
            String refPrefix = toRefPrefix(prefix);
            if (refPrefix != null) {
                queries.add(refPrefix + "." + suffix); //$NON-NLS-1$
            }
        }
        addSimpleTypeAliases(queries, normalized);
        return queries;
    }

    private void addSimpleTypeAliases(Set<String> queries, String normalized) {
        String base = normalized;
        int dot = normalized.indexOf('.');
        if (dot > 0) {
            base = normalized.substring(0, dot);
        }
        String token = normalizeToken(base);
        if (token == null || token.isBlank()) {
            return;
        }
        switch (token) {
            case "string", "строка" -> {
                queries.add("String"); //$NON-NLS-1$
                queries.add("Строка"); //$NON-NLS-1$
            }
            case "number", "число" -> {
                queries.add("Number"); //$NON-NLS-1$
                queries.add("Число"); //$NON-NLS-1$
            }
            case "date", "дата" -> {
                queries.add("Date"); //$NON-NLS-1$
                queries.add("Дата"); //$NON-NLS-1$
            }
            case "boolean", "булево", "bool" -> {
                queries.add("Boolean"); //$NON-NLS-1$
                queries.add("Булево"); //$NON-NLS-1$
            }
            case "valuestorage", "хранилищезначения" -> {
                queries.add("ValueStorage"); //$NON-NLS-1$
                queries.add("ХранилищеЗначения"); //$NON-NLS-1$
            }
            default -> {
                // no-op
            }
        }
    }

    private String toRefPrefix(String prefix) {
        String token = normalizeToken(prefix);
        return switch (token) {
            case "catalog", "справочник", "catalogref", "справочникссылка" -> "CatalogRef"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            case "document", "документ", "documentref", "документссылка" -> "DocumentRef"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            case "enum", "перечисление", "enumref", "перечислениессылка" -> "EnumRef"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            case "chartofaccounts", "плансчетов", "chartofaccountsref", "плансчетовссылка" -> "ChartOfAccountsRef"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            case "chartofcharacteristictypes", "планвидовхарактеристик", "chartofcharacteristictypesref", "планвидовхарактеристикссылка" -> "ChartOfCharacteristicTypesRef"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            case "chartofcalculationtypes", "планвидоврасчета", "chartofcalculationtypesref", "планвидоврасчетассылка" -> "ChartOfCalculationTypesRef"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            case "task", "задача", "taskref", "задачассылка" -> "TaskRef"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            case "businessprocess", "бизнеспроцесс", "businessprocessref", "бизнеспроцессссылка" -> "BusinessProcessRef"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            default -> null;
        };
    }

    private boolean matchesTypeRef(TypeItem item, Set<String> queries) {
        for (String query : queries) {
            if (matchesTypeRef(item, query)) {
                return true;
            }
        }
        return false;
    }

    private boolean matchesTypeRef(TypeItem item, String query) {
        if (query == null || query.isBlank()) {
            return false;
        }
        String normalizedQuery = query.trim();
        String name = item.getName();
        String nameRu = item.getNameRu();
        String typeName = McoreUtil.getTypeName(item);
        String typeNameRu = McoreUtil.getTypeNameRu(item);
        return matchesTypeToken(name, normalizedQuery)
                || matchesTypeToken(nameRu, normalizedQuery)
                || matchesTypeToken(typeName, normalizedQuery)
                || matchesTypeToken(typeNameRu, normalizedQuery);
    }

    private boolean matchesTypeToken(String candidate, String query) {
        if (query == null || query.isBlank()) {
            return false;
        }
        return equalsIgnoreCaseSafe(query, candidate) || endsWithTypeSegment(candidate, query);
    }

    private boolean equalsIgnoreCaseSafe(String left, String right) {
        return left != null && right != null && left.equalsIgnoreCase(right);
    }

    private boolean endsWithTypeSegment(String candidate, String query) {
        if (candidate == null || query == null || query.isBlank()) {
            return false;
        }
        if (candidate.equalsIgnoreCase(query)) {
            return true;
        }
        String suffix = "." + query; //$NON-NLS-1$
        if (candidate.length() <= suffix.length()) {
            return false;
        }
        return candidate.regionMatches(true, candidate.length() - suffix.length(), suffix, 0, suffix.length());
    }

    private boolean isNumberType(String name) {
        return name != null
                && (name.equalsIgnoreCase("Number") || name.equalsIgnoreCase("Число")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private boolean isStringType(String name) {
        return name != null
                && (name.equalsIgnoreCase("String") || name.equalsIgnoreCase("Строка")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private boolean isDateType(String name) {
        return name != null
                && (name.equalsIgnoreCase("Date") || name.equalsIgnoreCase("Дата")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private boolean isBooleanType(String name) {
        return name != null
                && (name.equalsIgnoreCase("Boolean")
                        || name.equalsIgnoreCase("Булево")
                        || name.equalsIgnoreCase("Bool")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    private boolean isSimpleTypeCandidate(String name, String nameRu, String code, String codeRu) {
        return isSimpleTypeToken(name)
                || isSimpleTypeToken(nameRu)
                || isSimpleTypeToken(code)
                || isSimpleTypeToken(codeRu);
    }

    private boolean isSimpleTypeToken(String token) {
        return isStringType(token)
                || isNumberType(token)
                || isDateType(token)
                || isBooleanType(token);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> extractSetMap(Map<String, Object> changes) {
        Object setObj = changes.get("set"); //$NON-NLS-1$
        if (setObj instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        return null;
    }

    /**
     * Collects all TypeDescription string values from changes (top-level set and children_ops).
     */
    @SuppressWarnings("unchecked")
    private Set<String> collectTypeStrings(Map<String, Object> changes) {
        Set<String> typeStrings = new LinkedHashSet<>();
        // Top-level set.type / set.commandParameterType / set.source
        Map<String, Object> setMap = extractSetMap(changes);
        if (setMap != null) {
            addTypeStringIfPresent(typeStrings, setMap, "type"); //$NON-NLS-1$
            addTypeStringIfPresent(typeStrings, setMap, "commandParameterType"); //$NON-NLS-1$
            addTypeStringIfPresent(typeStrings, setMap, "source"); //$NON-NLS-1$
            // Also scan set values that are Maps containing "type"
            // (auto-redirect case: {"set":{"AttrName":{"type":"CatalogRef.Foo"}}})
            for (Object val : setMap.values()) {
                if (val instanceof Map<?, ?> nestedMap) {
                    collectTypeLookupQueries(getMapValueIgnoreCase(nestedMap, "type"), typeStrings); //$NON-NLS-1$
                } else if (val instanceof List<?> list) {
                    for (Object item : list) {
                        if (item instanceof Map<?, ?> nestedItemMap) {
                            collectTypeLookupQueries(getMapValueIgnoreCase(nestedItemMap, "type"), typeStrings); //$NON-NLS-1$
                        }
                    }
                }
            }
        }
        // children_ops[].set.type and children_ops[].changes.set.type
        List<Map<String, Object>> childOps = asListOfMaps(changes.get("children_ops")); //$NON-NLS-1$
        for (Map<String, Object> op : childOps) {
            Object setObj = getMapValueIgnoreCase(op, "set"); //$NON-NLS-1$
            if (setObj instanceof Map<?, ?> childSet) {
                collectTypeLookupQueries(getMapValueIgnoreCase(childSet, "type"), typeStrings); //$NON-NLS-1$
            }
            // shorthand support in children_ops:
            // 1) {op:"update", child_fqn:"...", type:"String.50"}
            // 2) {op:"update", child_fqn:"...", properties:{type:{...}}}
            collectTypeLookupQueries(getMapValueIgnoreCase(op, "type"), typeStrings); //$NON-NLS-1$
            Object propertiesObj = getMapValueIgnoreCase(op, "properties"); //$NON-NLS-1$
            if (propertiesObj instanceof Map<?, ?> propertiesMap) {
                collectTypeLookupQueries(getMapValueIgnoreCase(propertiesMap, "type"), typeStrings); //$NON-NLS-1$
            }
            Object changesObj = op.get("changes"); //$NON-NLS-1$
            if (changesObj instanceof Map<?, ?> nestedChanges) {
                typeStrings.addAll(collectTypeStrings((Map<String, Object>) nestedChanges));
            }
        }
        return typeStrings;
    }

    private void addTypeStringIfPresent(Set<String> typeStrings, Map<String, Object> map, String key) {
        if (typeStrings == null || map == null || key == null || !hasMapKeyIgnoreCase(map, key)) {
            return;
        }
        collectTypeLookupQueries(getMapValueIgnoreCase(map, key), typeStrings);
    }

    /**
     * Collects the base lookup queries for composite descriptions and multi-valued references.
     * Inline qualifiers stay in the original input for the write transaction to apply.
     */
    private void collectTypeLookupQueries(Object value, Set<String> out) {
        if (value == null || out == null) {
            return;
        }
        if (value instanceof List<?> list) {
            for (Object item : list) {
                collectTypeLookupQueries(item, out);
            }
            return;
        }
        if (value instanceof Map<?, ?> map) {
            Object types = getMapValueIgnoreCase(map, "types"); //$NON-NLS-1$
            if (types != null && types != value) {
                collectTypeLookupQueries(types, out);
                return;
            }
        }
        String single = normalizeTypeLookupQuery(value);
        if (single != null && !single.isBlank()) {
            InlineTypeSpec inline = parseInlineTypeSpec(single);
            out.add(inline == null ? single : inline.typeQuery());
        }
    }

    @SuppressWarnings("unchecked")
    private String normalizeTypeLookupQuery(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof List<?> list) {
            for (Object item : list) {
                String normalized = normalizeTypeLookupQuery(item);
                if (normalized != null) {
                    return normalized;
                }
            }
            return null;
        }
        if (value instanceof String str) {
            String trimmed = str.trim();
            return trimmed.isBlank() ? null : trimmed;
        }
        if (value instanceof Map<?, ?> map) {
            Object nestedType = getMapValueIgnoreCase(map, "type"); //$NON-NLS-1$
            if (nestedType != null && nestedType != value) {
                return normalizeTypeLookupQuery(nestedType);
            }
            Object types = getMapValueIgnoreCase(map, "types"); //$NON-NLS-1$
            if (types != null && types != value) {
                String normalizedTypes = normalizeTypeLookupQuery(types);
                if (normalizedTypes != null) {
                    return normalizedTypes;
                }
            }
            Object directValue = getMapValueIgnoreCase(map, "value"); //$NON-NLS-1$
            if (directValue != null && directValue != value) {
                String normalizedValue = normalizeTypeLookupQuery(directValue);
                if (normalizedValue != null) {
                    return normalizedValue;
                }
            }
            Object name = getMapValueIgnoreCase(map, "name"); //$NON-NLS-1$
            if (name != null) {
                String normalizedName = normalizeTypeLookupQuery(name);
                if (normalizedName != null) {
                    return normalizedName;
                }
            }
            Object nameRu = getMapValueIgnoreCase(map, "nameRu"); //$NON-NLS-1$
            if (nameRu != null) {
                String normalizedNameRu = normalizeTypeLookupQuery(nameRu);
                if (normalizedNameRu != null) {
                    return normalizedNameRu;
                }
            }
            Object code = getMapValueIgnoreCase(map, "code"); //$NON-NLS-1$
            if (code != null) {
                String normalizedCode = normalizeTypeLookupQuery(code);
                if (normalizedCode != null) {
                    return normalizedCode;
                }
            }
            Object codeRu = getMapValueIgnoreCase(map, "codeRu"); //$NON-NLS-1$
            if (codeRu != null) {
                String normalizedCodeRu = normalizeTypeLookupQuery(codeRu);
                if (normalizedCodeRu != null) {
                    return normalizedCodeRu;
                }
            }
            Object catalog = getMapValueIgnoreCase(map, "catalog"); //$NON-NLS-1$
            if (catalog != null) {
                String catalogName = String.valueOf(catalog).trim();
                if (!catalogName.isBlank()) {
                    return "CatalogRef." + catalogName; //$NON-NLS-1$
                }
            }
            Object document = getMapValueIgnoreCase(map, "document"); //$NON-NLS-1$
            if (document != null) {
                String documentName = String.valueOf(document).trim();
                if (!documentName.isBlank()) {
                    return "DocumentRef." + documentName; //$NON-NLS-1$
                }
            }
            Object enumeration = getMapValueIgnoreCase(map, "enum"); //$NON-NLS-1$
            if (enumeration != null) {
                String enumName = String.valueOf(enumeration).trim();
                if (!enumName.isBlank()) {
                    return "EnumRef." + enumName; //$NON-NLS-1$
                }
            }
            Object fqn = getMapValueIgnoreCase(map, "fqn"); //$NON-NLS-1$
            if (fqn != null) {
                return normalizeTypeLookupQuery(fqn);
            }
            return null;
        }
        String fallback = String.valueOf(value).trim();
        return fallback.isBlank() ? null : fallback;
    }

    private TypeSpec normalizeTypeSpec(Object value) {
        if (value == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    "Type value cannot be null", false); //$NON-NLS-1$
        }
        Map<String, Object> root = asMap(value);
        Object rootType = getMapValueIgnoreCase(root, "type"); //$NON-NLS-1$
        Object typeCarrier = rootType != null ? rootType : value;
        String typeQuery = normalizeTypeLookupQuery(typeCarrier);
        InlineTypeSpec inline = parseInlineTypeSpec(typeQuery);
        if ((typeQuery == null || typeQuery.isBlank()) && inline != null) {
            typeQuery = inline.typeQuery();
        }
        if (inline != null && typeQuery != null && typeQuery.equalsIgnoreCase(inline.rawLiteral())) {
            typeQuery = inline.typeQuery();
        }
        if (typeQuery == null || typeQuery.isBlank()) {
            typeQuery = normalizeTypeLookupQuery(value);
        }
        if ((typeQuery == null || typeQuery.isBlank()) && inline != null) {
            typeQuery = inline.typeQuery();
        }
        if (typeQuery == null || typeQuery.isBlank()) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    "Type query is empty or invalid: " + value, false); //$NON-NLS-1$
        }

        Map<String, Object> nestedTypeMap = !root.isEmpty() ? asMap(getMapValueIgnoreCase(root, "type")) : Map.of(); //$NON-NLS-1$
        Map<String, Object> stringQualifiers = mergeMaps(
                asMap(getMapValueIgnoreCase(root, "stringQualifiers")), //$NON-NLS-1$
                asMap(getMapValueIgnoreCase(nestedTypeMap, "stringQualifiers"))); //$NON-NLS-1$
        Map<String, Object> numberQualifiers = mergeMaps(
                asMap(getMapValueIgnoreCase(root, "numberQualifiers")), //$NON-NLS-1$
                asMap(getMapValueIgnoreCase(nestedTypeMap, "numberQualifiers"))); //$NON-NLS-1$
        Map<String, Object> dateQualifiers = mergeMaps(
                asMap(getMapValueIgnoreCase(root, "dateQualifiers")), //$NON-NLS-1$
                asMap(getMapValueIgnoreCase(nestedTypeMap, "dateQualifiers"))); //$NON-NLS-1$

        Integer stringLength = firstTypeQualifierInteger("length",
                getMapValueIgnoreCase(stringQualifiers, "length"), //$NON-NLS-1$
                getMapValueIgnoreCase(root, "stringLength"),
                getMapValueIgnoreCase(root, "length"), //$NON-NLS-1$
                getMapValueIgnoreCase(nestedTypeMap, "stringLength"), //$NON-NLS-1$
                getMapValueIgnoreCase(nestedTypeMap, "length"), //$NON-NLS-1$
                inline == null ? null : inline.stringLength());
        Boolean stringFixed = firstParsedBoolean(
                getMapValueIgnoreCase(stringQualifiers, "fixed"), //$NON-NLS-1$
                getMapValueIgnoreCase(stringQualifiers, "fixedLength"), //$NON-NLS-1$
                getMapValueIgnoreCase(root, "stringFixed"), //$NON-NLS-1$
                getMapValueIgnoreCase(root, "fixed"), //$NON-NLS-1$
                getMapValueIgnoreCase(root, "fixedLength"), //$NON-NLS-1$
                getMapValueIgnoreCase(nestedTypeMap, "stringFixed"), //$NON-NLS-1$
                getMapValueIgnoreCase(nestedTypeMap, "fixed"), //$NON-NLS-1$
                getMapValueIgnoreCase(nestedTypeMap, "fixedLength")); //$NON-NLS-1$

        Integer numberPrecision = firstTypeQualifierInteger("precision",
                getMapValueIgnoreCase(numberQualifiers, "precision"), //$NON-NLS-1$
                getMapValueIgnoreCase(numberQualifiers, "digits"), //$NON-NLS-1$
                getMapValueIgnoreCase(numberQualifiers, "length"), //$NON-NLS-1$
                getMapValueIgnoreCase(root, "precision"), //$NON-NLS-1$
                getMapValueIgnoreCase(root, "digits"), //$NON-NLS-1$
                getMapValueIgnoreCase(nestedTypeMap, "precision"), //$NON-NLS-1$
                getMapValueIgnoreCase(nestedTypeMap, "digits"), //$NON-NLS-1$
                inline == null ? null : inline.numberPrecision());
        Integer numberScale = firstTypeQualifierInteger("scale",
                getMapValueIgnoreCase(numberQualifiers, "scale"), //$NON-NLS-1$
                getMapValueIgnoreCase(numberQualifiers, "fractionDigits"), //$NON-NLS-1$
                getMapValueIgnoreCase(root, "scale"), //$NON-NLS-1$
                getMapValueIgnoreCase(root, "fractionDigits"), //$NON-NLS-1$
                getMapValueIgnoreCase(nestedTypeMap, "scale"), //$NON-NLS-1$
                getMapValueIgnoreCase(nestedTypeMap, "fractionDigits"), //$NON-NLS-1$
                inline == null ? null : inline.numberScale());
        Boolean numberNonNegative = firstParsedBoolean(
                getMapValueIgnoreCase(numberQualifiers, "nonNegative"), //$NON-NLS-1$
                getMapValueIgnoreCase(root, "nonNegative"), //$NON-NLS-1$
                getMapValueIgnoreCase(nestedTypeMap, "nonNegative")); //$NON-NLS-1$

        DateFractions dateFractions = firstParsedDateFractions(
                getMapValueIgnoreCase(dateQualifiers, "dateFractions"), //$NON-NLS-1$
                getMapValueIgnoreCase(dateQualifiers, "fractions"), //$NON-NLS-1$
                getMapValueIgnoreCase(root, "dateFractions"), //$NON-NLS-1$
                getMapValueIgnoreCase(root, "fractions"), //$NON-NLS-1$
                getMapValueIgnoreCase(nestedTypeMap, "dateFractions"), //$NON-NLS-1$
                getMapValueIgnoreCase(nestedTypeMap, "fractions"), //$NON-NLS-1$
                inline == null ? null : inline.dateFractions());

        return new TypeSpec(
                typeQuery,
                stringLength,
                stringFixed,
                numberPrecision,
                numberScale,
                numberNonNegative,
                dateFractions);
    }

    private record InlineTypeSpec(
            String rawLiteral,
            String typeQuery,
            Integer stringLength,
            Integer numberPrecision,
            Integer numberScale,
            DateFractions dateFractions
    ) {
    }

    private InlineTypeSpec parseInlineTypeSpec(Object value) {
        if (!(value instanceof String literal)) {
            return null;
        }
        String raw = literal.trim();
        if (raw.isBlank()) {
            return null;
        }
        int open = raw.indexOf('(');
        int close = raw.lastIndexOf(')');
        if (open <= 0 || close <= open) {
            return null;
        }

        String baseRaw = raw.substring(0, open).trim();
        String argsRaw = raw.substring(open + 1, close).trim();
        if (baseRaw.isBlank()) {
            return null;
        }
        String baseType = canonicalSimpleTypeName(baseRaw);
        if (baseType == null) {
            return null;
        }

        List<String> parts = new ArrayList<>();
        if (!argsRaw.isBlank()) {
            for (String piece : argsRaw.split(",")) { //$NON-NLS-1$
                String token = piece.trim();
                if (!token.isBlank()) {
                    parts.add(token);
                }
            }
        }

        if (isStringType(baseType)) {
            Integer length = parts.isEmpty() ? null : parseInteger(parts.get(0));
            return new InlineTypeSpec(raw, baseType, length, null, null, null);
        }
        if (isNumberType(baseType)) {
            Integer precision = parts.isEmpty() ? null : parseInteger(parts.get(0));
            Integer scale = parts.size() > 1 ? parseInteger(parts.get(1)) : null;
            return new InlineTypeSpec(raw, baseType, null, precision, scale, null);
        }
        if (isDateType(baseType)) {
            DateFractions fractions = parts.isEmpty() ? null : parseDateFractions(parts.get(0));
            return new InlineTypeSpec(raw, baseType, null, null, null, fractions);
        }
        return new InlineTypeSpec(raw, baseType, null, null, null, null);
    }

    private Map<String, Object> mergeMaps(Map<String, Object> primary, Map<String, Object> secondary) {
        if ((primary == null || primary.isEmpty()) && (secondary == null || secondary.isEmpty())) {
            return Map.of();
        }
        Map<String, Object> merged = new HashMap<>();
        if (secondary != null && !secondary.isEmpty()) {
            merged.putAll(secondary);
        }
        if (primary != null && !primary.isEmpty()) {
            merged.putAll(primary);
        }
        return merged;
    }

    private Integer firstTypeQualifierInteger(String qualifier, Object... values) {
        for (Object value : values) {
            if (value == null) {
                continue;
            }
            Object raw = value instanceof Map<?, ?> map ? getMapValueIgnoreCase(map, "value") : value;
            if (raw instanceof Number || raw instanceof CharSequence) {
                try {
                    int parsed = new BigDecimal(raw.toString().trim()).intValueExact();
                    if (parsed >= 0) {
                        return Integer.valueOf(parsed);
                    }
                } catch (NumberFormatException | ArithmeticException invalid) {
                    // Report the qualifier below.
                }
            }
            throw new MetadataOperationException(MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    "Type qualifier '" + qualifier + "' must be a non-negative integer", false);
        }
        return null;
    }

    private Boolean firstParsedBoolean(Object... values) {
        if (values == null) {
            return null;
        }
        for (Object value : values) {
            Boolean parsed = parseBoolean(value);
            if (parsed != null) {
                return parsed;
            }
        }
        return null;
    }

    private DateFractions firstParsedDateFractions(Object... values) {
        if (values == null) {
            return null;
        }
        for (Object value : values) {
            DateFractions parsed = parseDateFractions(value);
            if (parsed != null) {
                return parsed;
            }
        }
        return null;
    }

    private Integer parseInteger(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Map<?, ?> map) {
            Object nested = map.get("value"); //$NON-NLS-1$
            if (nested != null && nested != value) {
                return parseInteger(nested);
            }
            return null;
        }
        if (value instanceof Number number) {
            return Integer.valueOf(number.intValue());
        }
        String raw = String.valueOf(value).trim();
        if (raw.isBlank()) {
            return null;
        }
        try {
            return Integer.valueOf(raw);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Boolean parseBoolean(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Map<?, ?> map) {
            Object nested = map.get("value"); //$NON-NLS-1$
            if (nested != null && nested != value) {
                return parseBoolean(nested);
            }
            return null;
        }
        if (value instanceof Boolean bool) {
            return bool;
        }
        String raw = String.valueOf(value).trim();
        if (raw.isBlank()) {
            return null;
        }
        if ("1".equals(raw)) { //$NON-NLS-1$
            return Boolean.TRUE;
        }
        if ("0".equals(raw)) { //$NON-NLS-1$
            return Boolean.FALSE;
        }
        if ("yes".equalsIgnoreCase(raw) || "true".equalsIgnoreCase(raw)) { //$NON-NLS-1$ //$NON-NLS-2$
            return Boolean.TRUE;
        }
        if ("no".equalsIgnoreCase(raw) || "false".equalsIgnoreCase(raw)) { //$NON-NLS-1$ //$NON-NLS-2$
            return Boolean.FALSE;
        }
        return null;
    }

    private DateFractions parseDateFractions(Object value) {
        if (value == null) {
            return null;
        }
        String raw = normalizeTypeLookupQuery(value);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String token = normalizeToken(raw);
        return switch (token) {
            case "date", "дата" -> DateFractions.DATE; //$NON-NLS-1$ //$NON-NLS-2$
            case "time", "время" -> DateFractions.TIME; //$NON-NLS-1$ //$NON-NLS-2$
            case "datetime", "date_time", "dateandtime", "датавремя", "датиивремя" -> DateFractions.DATE_TIME; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            default -> DateFractions.getByName(raw);
        };
    }

    private Integer firstPositive(Integer first, Integer second, int fallback) {
        if (first != null && first.intValue() > 0) {
            return first;
        }
        if (second != null && second.intValue() > 0) {
            return second;
        }
        return Integer.valueOf(fallback);
    }

    private int resolveStringLength(Integer requested, StringQualifiers existing, int fallback) {
        if (requested != null && requested.intValue() >= 0) {
            return requested.intValue();
        }
        if (existing != null && existing.getLength() >= 0) {
            return existing.getLength();
        }
        return fallback;
    }

    private Integer firstNonNegative(Integer first, Integer second, int fallback) {
        if (first != null && first.intValue() >= 0) {
            return first;
        }
        if (second != null && second.intValue() >= 0) {
            return second;
        }
        return Integer.valueOf(fallback);
    }

    private boolean isSimpleTypeQuery(String typeString) {
        return canonicalSimpleTypeName(typeString) != null;
    }

    private String canonicalSimpleTypeName(String typeString) {
        if (typeString == null || typeString.isBlank()) {
            return null;
        }
        String base = typeString.trim();
        int openParen = base.indexOf('(');
        if (openParen > 0) {
            base = base.substring(0, openParen).trim();
        }
        int dot = base.indexOf('.');
        if (dot > 0) {
            base = base.substring(0, dot);
        }
        String token = normalizeToken(base);
        return switch (token) {
            case "string", "строка" -> "String"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "number", "число" -> "Number"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "date", "дата" -> "Date"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "boolean", "bool", "булево" -> "Boolean"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            case "valuestorage", "хранилищезначения" -> "ValueStorage"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            default -> null;
        };
    }

    private void applyTopLevelProperties(
            Configuration configuration,
            MdObject target,
            MetadataKind kind,
            Map<String, Object> properties,
            IBmPlatformTransaction transaction,
            Map<String, TypeItem> preResolvedTypes,
            String platformVersion,
            String opId,
            String targetFqn
    ) {
        if (target == null || properties == null || properties.isEmpty()) {
            return;
        }
        List<String> applied = new ArrayList<>();
        for (Map.Entry<String, Object> entry : properties.entrySet()) {
            String rawKey = entry.getKey();
            if (rawKey == null || rawKey.isBlank()) {
                continue;
            }
            if (isReservedCreateProperty(rawKey)) {
                throw new MetadataOperationException(
                        MetadataOperationCode.INVALID_METADATA_CHANGE,
                        "Property '" + rawKey + "' is managed by dedicated create_metadata arguments", false); //$NON-NLS-1$ //$NON-NLS-2$
            }
            if (isChildCollectionProperty(rawKey)) {
                throw new MetadataOperationException(
                        MetadataOperationCode.INVALID_METADATA_CHANGE,
                        "create_metadata creates only the top-level object; child collections such as '" //$NON-NLS-1$
                                + rawKey + "' are not supported here. Create the object first, then add each " //$NON-NLS-1$
                                + "child with add_metadata_child (e.g. child_kind=EnumValue to add enum values).", //$NON-NLS-1$
                        false);
            }
            String resolvedField = resolveTopLevelPropertyField(target, kind, rawKey);
            setFeatureValue(configuration, target, resolvedField, entry.getValue(), transaction, preResolvedTypes,
                    platformVersion);
            applied.add(rawKey + "->" + resolvedField); //$NON-NLS-1$
        }
        if (!applied.isEmpty()) {
            LOG.info("[%s] Applied %d top-level properties for %s (%s)", //$NON-NLS-1$
                    opId,
                    Integer.valueOf(applied.size()),
                    targetFqn,
                    String.join(", ", applied)); //$NON-NLS-1$
        }
    }

    private boolean isReservedCreateProperty(String key) {
        String token = normalizeToken(key);
        return "name".equals(token) //$NON-NLS-1$
                || "synonym".equals(token) //$NON-NLS-1$
                || "comment".equals(token) //$NON-NLS-1$
                || "uuid".equals(token); //$NON-NLS-1$
    }

    private boolean isChildCollectionProperty(String key) {
        String token = normalizeToken(key);
        return "children".equals(token) //$NON-NLS-1$
                || "enumvalues".equals(token) //$NON-NLS-1$
                || "attributes".equals(token) //$NON-NLS-1$
                || "tabularsections".equals(token); //$NON-NLS-1$
    }

    /**
     * Resolves the effective top-level object name for a configuration extension that declares a
     * "Name Prefix" (the 1C SU189 policy, e.g. "ар_"): prepends the prefix when {@code name} does
     * not already start with it. Returns {@code name} unchanged for base configurations (blank
     * prefix), projects without a resolvable {@link Configuration}, or when the prefix is already
     * present.
     *
     * <p>Applied by the agent-facing create tool so agent-created top-level objects comply with
     * SU189. Programmatic callers that need exact names call {@link #createMetadata} directly and
     * are intentionally not rewritten — the service stays a faithful executor. Scope is limited to
     * independent top-level objects; SU189 does not apply to subordinate children (attributes, enum
     * values, forms, …), so child creation never routes through here.
     */
    public String applyExtensionNamePrefix(String projectName, String name) {
        if (name == null || name.isBlank()) {
            return name;
        }
        IProject project = gateway.resolveProject(projectName);
        if (project == null || !project.exists()) {
            return name;
        }
        Configuration configuration = gateway.getConfigurationProvider().getConfiguration(project);
        if (configuration == null) {
            return name;
        }
        String prefix = configuration.getNamePrefix();
        if (prefix == null || prefix.isBlank() || name.startsWith(prefix)) {
            return name;
        }
        String prefixedName = prefix + name;
        LOG.info("Extension name prefix '%s' applied (SU189): %s -> %s", prefix, name, prefixedName); //$NON-NLS-1$
        return prefixedName;
    }

    private String resolveTopLevelPropertyField(MdObject target, MetadataKind kind, String requestedKey) {
        String normalizedRequested = normalizeToken(requestedKey);
        String alias = TOP_LEVEL_PROPERTY_ALIASES.get(normalizedRequested);
        String candidate = alias != null ? alias : requestedKey;

        EStructuralFeature direct = resolveFeatureIgnoreCase(target, candidate);
        if (direct != null) {
            return direct.getName();
        }

        String normalizedCandidate = normalizeToken(candidate);
        for (EStructuralFeature feature : target.eClass().getEAllStructuralFeatures()) {
            if (feature == null || feature.getName() == null) {
                continue;
            }
            if (normalizedCandidate.equals(normalizeToken(feature.getName()))) {
                return feature.getName();
            }
        }

        List<String> supported = collectSupportedTopLevelProperties(target);
        throw new MetadataOperationException(
                MetadataOperationCode.INVALID_METADATA_CHANGE,
                "Unknown metadata property for " + kind.name() + ": " + requestedKey //$NON-NLS-1$ //$NON-NLS-2$
                        + ". Supported fields: " + String.join(", ", supported), //$NON-NLS-1$ //$NON-NLS-2$
                false);
    }

    private List<String> collectSupportedTopLevelProperties(MdObject target) {
        if (target == null || target.eClass() == null) {
            return List.of();
        }
        List<String> names = new ArrayList<>();
        for (EStructuralFeature feature : target.eClass().getEAllStructuralFeatures()) {
            if (feature == null || feature.getName() == null || feature.getName().isBlank()) {
                continue;
            }
            if ("uuid".equalsIgnoreCase(feature.getName())) { //$NON-NLS-1$
                continue;
            }
            if (feature.isDerived() || feature.isTransient() || feature.isVolatile()) {
                continue;
            }
            if (feature instanceof EReference reference && reference.isContainment()) {
                continue;
            }
            if (feature.isMany() && !(feature instanceof EReference)) {
                continue;
            }
            names.add(feature.getName());
        }
        if (target instanceof com._1c.g5.v8.dt.metadata.mdclass.ScheduledJob) {
            names.add(ScheduledJobScheduleApplier.FIELD_NAME);
        }
        Collections.sort(names, String.CASE_INSENSITIVE_ORDER);
        return names;
    }

    private void unsetFeatureValue(MdObject target, String fieldName) {
        if (ScheduledJobScheduleApplier.isScheduleField(target, fieldName)) {
            throw new MetadataOperationException(MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "Replace the schedule with set.schedule or disable the job with set.use=false", false);
        }
        if ("uuid".equalsIgnoreCase(fieldName)) { //$NON-NLS-1$
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "Cannot unset required field: uuid", false); //$NON-NLS-1$
        }
        String resolvedFieldName = normalizeMetadataFieldAlias(fieldName);
        EStructuralFeature feature = resolveFeatureIgnoreCase(target, resolvedFieldName);
        if (feature == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "Unknown metadata field: " + fieldName, false); //$NON-NLS-1$
        }
        if (feature.isDerived() || feature.isTransient() || feature.isVolatile()) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "Field cannot be unset: " + fieldName, false); //$NON-NLS-1$
        }
        if (feature instanceof EReference && feature.isMany()) {
            Object raw = target.eGet(feature);
            if (raw instanceof Collection<?> collection) {
                collection.clear();
                return;
            }
        }
        target.eUnset(feature);
    }

    @SuppressWarnings("unchecked")
    private void applyReferenceValue(
            Configuration configuration,
            MdObject target,
            EReference reference,
            Object value,
            String platformVersion
    ) {
        if (reference.isContainment()) {
            if (target instanceof Subsystem subsystem && reference == MdClassPackage.Literals.SUBSYSTEM__PICTURE) {
                setSubsystemPicture(configuration, subsystem, value, platformVersion);
                return;
            }
            if (applyStringMapReferenceValue(target, reference, value)) {
                return;
            }
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "Containment reference updates are not supported in set. Use children_ops/add_metadata_child: "
                            + reference.getName(),
                    false); //$NON-NLS-1$
        }

        if (reference.isMany()) {
            Collection<Object> resolved = resolveReferenceValues(configuration, reference, value);
            Object raw = target.eGet(reference);
            if (raw instanceof Collection<?> current) {
                Collection<Object> typed = (Collection<Object>) current;
                typed.clear();
                typed.addAll(resolved);
                return;
            }
            target.eSet(reference, resolved);
            return;
        }

        Object resolved = resolveSingleReferenceValue(configuration, reference, value);
        target.eSet(reference, resolved);
    }

    @SuppressWarnings("unchecked")
    private void setSubsystemPicture(Configuration configuration, Subsystem subsystem, Object value,
            String platformVersion) {
        String address = value instanceof String text ? text.trim() : "";
        Picture picture;
        if (StandardPictures.isAddress(address)) {
            picture = StandardPictures.resolve(address, platformVersion);
        } else if (!address.isEmpty() && resolveByFqn(configuration, address) instanceof CommonPicture common) {
            picture = common;
        } else {
            throw new MetadataOperationException(MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    "Subsystem.picture requires an existing CommonPicture, StdPicture, or StdExtPicture address; use unset to clear",
                    false);
        }
        PictureRef wrapper = McoreFactory.eINSTANCE.createPictureRef();
        wrapper.setPicture(picture);
        subsystem.setPicture(wrapper);
    }

    private boolean applyStringMapReferenceValue(EObject target, EReference reference, Object value) {
        if (target == null || reference == null || !isStringMapReference(reference)) {
            return false;
        }
        Object raw = target.eGet(reference);
        if (raw instanceof EMap<?, ?> eMap) {
            applyEMapStringPatch((EMap<String, String>) eMap, value, reference.getName());
            return true;
        }
        if (raw instanceof Map<?, ?> map) {
            applyStringMapPatch((Map<Object, Object>) map, value, reference.getName());
            return true;
        }
        if (raw == null) {
            // EMF map references are initialized lazily in generated models.
            Object refreshed = target.eGet(reference);
            if (refreshed instanceof EMap<?, ?> refreshedMap) {
                applyEMapStringPatch((EMap<String, String>) refreshedMap, value, reference.getName());
                return true;
            }
        }
        return false;
    }

    private boolean isStringMapReference(EReference reference) {
        if (reference == null || !reference.isMany()) {
            return false;
        }
        EClass entryType = reference.getEReferenceType();
        if (entryType == null) {
            return false;
        }
        EStructuralFeature keyFeature = entryType.getEStructuralFeature("key"); //$NON-NLS-1$
        EStructuralFeature valueFeature = entryType.getEStructuralFeature("value"); //$NON-NLS-1$
        if (!(keyFeature instanceof EAttribute keyAttr) || !(valueFeature instanceof EAttribute valueAttr)) {
            return false;
        }
        return isStringDataType(keyAttr.getEAttributeType()) && isStringDataType(valueAttr.getEAttributeType());
    }

    private boolean isStringDataType(EDataType dataType) {
        if (dataType == null) {
            return false;
        }
        Class<?> instanceClass = dataType.getInstanceClass();
        if (instanceClass == String.class) {
            return true;
        }
        String instanceClassName = dataType.getInstanceClassName();
        return "java.lang.String".equals(instanceClassName); //$NON-NLS-1$
    }

    private void applyStringMapPatch(Map<Object, Object> targetMap, Object value, String fieldName) {
        if (targetMap == null) {
            return;
        }
        if (value == null) {
            targetMap.remove(RU_LANGUAGE);
            return;
        }
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() == null) {
                    continue;
                }
                String language = String.valueOf(entry.getKey()).trim();
                if (language.isBlank()) {
                    continue;
                }
                Object rawText = entry.getValue();
                if (rawText == null) {
                    targetMap.remove(language);
                    continue;
                }
                String text = String.valueOf(rawText);
                if (text.isBlank()) {
                    targetMap.remove(language);
                } else {
                    targetMap.put(language, text);
                }
            }
            return;
        }
        String text = asString(value);
        if (text == null || text.isBlank()) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    "Expected string or {lang:text} map for " + fieldName + ": " + value, false); //$NON-NLS-1$ //$NON-NLS-2$
        }
        targetMap.put(RU_LANGUAGE, text);
    }

    /**
     * EMap-safe variant of {@link #applyStringMapPatch} that avoids casting
     * {@code EBmStoreEcoreEMap} to {@code java.util.Map} (EDT-EMAP-305).
     * The EMap interface provides its own {@code put}/{@code removeKey} methods
     * that work across OSGi classloader boundaries.
     */
    private void applyEMapStringPatch(EMap<String, String> targetMap, Object value, String fieldName) {
        if (targetMap == null) {
            return;
        }
        if (value == null) {
            targetMap.removeKey(RU_LANGUAGE);
            return;
        }
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() == null) {
                    continue;
                }
                String language = String.valueOf(entry.getKey()).trim();
                if (language.isBlank()) {
                    continue;
                }
                Object rawText = entry.getValue();
                if (rawText == null) {
                    targetMap.removeKey(language);
                    continue;
                }
                String text = String.valueOf(rawText);
                if (text.isBlank()) {
                    targetMap.removeKey(language);
                } else {
                    targetMap.put(language, text);
                }
            }
            return;
        }
        String text = asString(value);
        if (text == null || text.isBlank()) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    "Expected string or {lang:text} map for " + fieldName + ": " + value, false); //$NON-NLS-1$ //$NON-NLS-2$
        }
        targetMap.put(RU_LANGUAGE, text);
    }

    private Collection<Object> resolveReferenceValues(
            Configuration configuration,
            EReference reference,
            Object rawValue
    ) {
        List<?> source;
        if (rawValue == null) {
            source = List.of();
        } else if (rawValue instanceof List<?> list) {
            source = list;
        } else {
            source = List.of(rawValue);
        }

        List<Object> resolved = new ArrayList<>(source.size());
        for (Object item : source) {
            Object value = resolveSingleReferenceValue(configuration, reference, item);
            if (value != null) {
                resolved.add(value);
            }
        }
        return resolved;
    }

    private Object resolveSingleReferenceValue(
            Configuration configuration,
            EReference reference,
            Object rawValue
    ) {
        if (rawValue == null) {
            return null;
        }
        if (rawValue instanceof EObject eObject) {
            ensureReferenceTypeCompatible(reference, eObject, rawValue);
            return eObject;
        }

        String fqn = extractReferenceFqn(rawValue);
        if (fqn == null || fqn.isBlank()) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "Reference value must be metadata FQN or object with fqn/target_fqn for field: "
                            + reference.getName(),
                    false); //$NON-NLS-1$
        }
        MdObject resolved = resolveByFqn(configuration, fqn);
        if (resolved == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.METADATA_NOT_FOUND,
                    "Referenced metadata object not found: " + fqn,
                    false); //$NON-NLS-1$
        }
        ensureReferenceTypeCompatible(reference, resolved, fqn);
        return resolved;
    }

    private void ensureReferenceTypeCompatible(EReference reference, EObject resolved, Object sourceValue) {
        if (!reference.getEReferenceType().isSuperTypeOf(resolved.eClass())) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "Referenced object has incompatible type for field " + reference.getName() + ": " + sourceValue,
                    false); //$NON-NLS-1$
        }
    }

    @SuppressWarnings("unchecked")
    private String extractReferenceFqn(Object rawValue) {
        if (rawValue instanceof String str) {
            return str;
        }
        if (rawValue instanceof Map<?, ?> map) {
            Object fqn = map.get("fqn"); //$NON-NLS-1$
            if (fqn == null) {
                fqn = map.get("target_fqn"); //$NON-NLS-1$
            }
            return fqn == null ? null : String.valueOf(fqn);
        }
        return null;
    }

    private Object convertAttributeValue(EAttribute attribute, Object value) {
        if (value == null) {
            return null;
        }

        EDataType dataType = attribute.getEAttributeType();
        Class<?> instanceClass = dataType != null ? dataType.getInstanceClass() : null;
        if (instanceClass == null) {
            return value;
        }
        if (instanceClass.isInstance(value)) {
            return value;
        }

        String raw = String.valueOf(value);
        try {
            if (instanceClass == String.class) {
                return raw;
            }
            if (instanceClass == Integer.class || instanceClass == int.class) {
                return convertToInteger(value, attribute.getName());
            }
            if (instanceClass == Long.class || instanceClass == long.class) {
                return convertToLong(value, attribute.getName());
            }
            if (instanceClass == Double.class || instanceClass == double.class) {
                if (value instanceof Number number) {
                    return Double.valueOf(number.doubleValue());
                }
                return Double.valueOf(raw);
            }
            if (instanceClass == Float.class || instanceClass == float.class) {
                if (value instanceof Number number) {
                    return Float.valueOf(number.floatValue());
                }
                return Float.valueOf(raw);
            }
            if (instanceClass == Boolean.class || instanceClass == boolean.class) {
                if (value instanceof Number number) {
                    return Boolean.valueOf(number.intValue() != 0);
                }
                return Boolean.valueOf(raw);
            }
            if (instanceClass.isEnum()) {
                Object[] constants = instanceClass.getEnumConstants();
                if (constants != null) {
                    for (Object constant : constants) {
                        if (constant == null) {
                            continue;
                        }
                        if (raw.equalsIgnoreCase(String.valueOf(constant))) {
                            return constant;
                        }
                        if (constant instanceof Enum<?> enumConstant
                                && raw.equalsIgnoreCase(enumConstant.name())) {
                            return constant;
                        }
                    }
                }
            }
            if (dataType instanceof EEnum eEnum) {
                EEnumLiteral literal = eEnum.getEEnumLiteralByLiteral(raw);
                if (literal == null) {
                    literal = eEnum.getEEnumLiteral(raw);
                }
                if (literal == null) {
                    for (EEnumLiteral candidate : eEnum.getELiterals()) {
                        if (candidate != null && raw.equalsIgnoreCase(candidate.getName())) {
                            literal = candidate;
                            break;
                        }
                    }
                }
                if (literal != null) {
                    return literal.getInstance();
                }
            }
        } catch (RuntimeException e) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "Invalid value for field " + attribute.getName() + ": " + raw, false, e); //$NON-NLS-1$ //$NON-NLS-2$
        }

        if (dataType instanceof EEnum eEnum) {
            String values = String.join(", ", eEnum.getELiterals().stream().map(EEnumLiteral::getLiteral).toList()); //$NON-NLS-1$
            throw new MetadataOperationException(MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "Unsupported value for enum field " + attribute.getName() + ": " + raw //$NON-NLS-1$ //$NON-NLS-2$
                            + ". Supported values: " + values, false); //$NON-NLS-1$
        }
        throw new MetadataOperationException(
                MetadataOperationCode.INVALID_METADATA_CHANGE,
                "Unsupported value type for field " + attribute.getName() + ": " + value, false); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private Integer convertToInteger(Object value, String fieldName) {
        if (value instanceof Number number) {
            if (!isWholeNumber(number)) {
                throw new MetadataOperationException(
                        MetadataOperationCode.INVALID_METADATA_CHANGE,
                        "Invalid value for field " + fieldName + ": " + value, false); //$NON-NLS-1$ //$NON-NLS-2$
            }
            long longValue = number.longValue();
            if (longValue < Integer.MIN_VALUE || longValue > Integer.MAX_VALUE) {
                throw new MetadataOperationException(
                        MetadataOperationCode.INVALID_METADATA_CHANGE,
                        "Invalid value for field " + fieldName + ": " + value, false); //$NON-NLS-1$ //$NON-NLS-2$
            }
            return Integer.valueOf((int) longValue);
        }
        String raw = String.valueOf(value).trim();
        try {
            return Integer.valueOf(raw);
        } catch (NumberFormatException e) {
            try {
                double parsed = Double.parseDouble(raw);
                if (Double.isFinite(parsed) && Math.rint(parsed) == parsed
                        && parsed >= Integer.MIN_VALUE && parsed <= Integer.MAX_VALUE) {
                    return Integer.valueOf((int) parsed);
                }
            } catch (NumberFormatException ignored) {
                // Fall through to metadata error below.
            }
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "Invalid value for field " + fieldName + ": " + value, false, e); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    private Long convertToLong(Object value, String fieldName) {
        if (value instanceof Number number) {
            if (!isWholeNumber(number)) {
                throw new MetadataOperationException(
                        MetadataOperationCode.INVALID_METADATA_CHANGE,
                        "Invalid value for field " + fieldName + ": " + value, false); //$NON-NLS-1$ //$NON-NLS-2$
            }
            return Long.valueOf(number.longValue());
        }
        String raw = String.valueOf(value).trim();
        try {
            return Long.valueOf(raw);
        } catch (NumberFormatException e) {
            try {
                double parsed = Double.parseDouble(raw);
                if (Double.isFinite(parsed) && Math.rint(parsed) == parsed
                        && parsed >= Long.MIN_VALUE && parsed <= Long.MAX_VALUE) {
                    return Long.valueOf((long) parsed);
                }
            } catch (NumberFormatException ignored) {
                // Fall through to metadata error below.
            }
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_CHANGE,
                    "Invalid value for field " + fieldName + ": " + value, false, e); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    private boolean isWholeNumber(Number number) {
        if (number == null) {
            return false;
        }
        double doubleValue = number.doubleValue();
        return Double.isFinite(doubleValue) && Math.rint(doubleValue) == doubleValue;
    }

    static boolean hasNestedMetadataChildren(MdObject target) {
        for (EStructuralFeature feature : target.eClass().getEAllStructuralFeatures()) {
            if (!(feature instanceof EReference reference) || !reference.isContainment()
                    || feature.isDerived() || feature.isTransient() || feature.isVolatile()
                    || !target.eIsSet(feature)) {
                continue;
            }
            Object raw = target.eGet(feature);
            if (raw instanceof MdObject
                    || raw instanceof Collection<?> children && children.stream().anyMatch(MdObject.class::isInstance)) {
                return true;
            }
        }
        return false;
    }

    private List<String> findPaletteReferences(IBmTransaction transaction,
            com._1c.g5.v8.dt.metadata.mdclass.PaletteColor metadata) {
        if (!(metadata.getAppearanceItem() instanceof PaletteColor palette) || palette.eIsProxy()
                || palette.getCompositeId() == null) {
            throw new MetadataOperationException(MetadataOperationCode.PROJECT_NOT_READY,
                    "EDT palette appearance index is not ready for " + metadata.getName(), true); //$NON-NLS-1$
        }
        // EDT indexes color use on the derived appearance item rather than the metadata object.
        Collection<IBmCrossReference> references = transaction.getReferences(EcoreUtil.getURI(palette));
        var usages = new LinkedHashSet<String>();
        if (references != null) {
            for (IBmCrossReference reference : references) {
                if (reference.getObject() instanceof ColorRef value && value.getColor() instanceof PaletteColor used
                        && palette.getCompositeId().equals(used.getCompositeId())) {
                    usages.add(resolveTopObjectFqn(reference.getObject()));
                    if (usages.size() == 20) {
                        break;
                    }
                }
            }
        }
        return List.copyOf(usages);
    }

    private void ensureNoIncomingReferences(IBmTransaction transaction, MdObject target, String targetFqn) {
        IncomingReferences references = collectIncomingReferences(transaction, target, 20);
        boolean topLevelDelete = isTopLevelFqn(targetFqn);
        if (!topLevelDelete && references.total() == 0) {
            return;
        }

        StringBuilder message = new StringBuilder();
        if (topLevelDelete) {
            message.append("Удаление top-level объекта без рефакторинга отключено: ") //$NON-NLS-1$
                    .append(targetFqn).append(". "); //$NON-NLS-1$
        } else {
            message.append("Обнаружены ссылки на удаляемый объект ").append(targetFqn) //$NON-NLS-1$
                    .append(" (").append(references.total()).append("). "); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!references.samples().isEmpty()) {
            message.append("Найдены ссылки. Примеры: ") //$NON-NLS-1$
                    .append(String.join(", ", references.samples())).append(". "); //$NON-NLS-1$ //$NON-NLS-2$
            if (references.total() > references.samples().size()) {
                message.append("Показаны первые ").append(references.samples().size()).append(". "); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        message.append("Сначала очистите ссылки/выполните рефакторинг, затем повторите удаление. ") //$NON-NLS-1$
                .append("Для принудительного технического удаления используйте force=true."); //$NON-NLS-1$
        throw new MetadataOperationException(
                MetadataOperationCode.METADATA_DELETE_CONFLICT,
                message.toString(),
                false);
    }

    private IncomingReferences collectIncomingReferences(IBmTransaction transaction, MdObject target,
            int sampleLimit) {
        if (transaction == null || !(target instanceof IBmObject targetObject)) {
            throw new MetadataOperationException(MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                    "Cannot resolve the form's BM references", false); //$NON-NLS-1$
        }
        Collection<IBmCrossReference> references = resolveIncomingReferences(transaction, targetObject);
        // The BM back-reference index can omit references within the same top object.
        EObject owner = target.eContainer();
        List<EReference> ownerReferences = directFormOwnerReferences(target);
        int total = ownerReferences.size();
        LinkedHashSet<String> samples = new LinkedHashSet<>();
        if (!ownerReferences.isEmpty()) {
            String ownerName = owner instanceof IBmObject bmOwner ? referenceSourceName(bmOwner) : owner.eClass().getName();
            ownerReferences.stream().limit(sampleLimit)
                    .forEach(feature -> samples.add(ownerName + "#" + feature.getName())); //$NON-NLS-1$
        }
        for (IBmCrossReference reference : references) {
            if (reference == null) {
                continue;
            }
            EStructuralFeature feature = reference.getFeature();
            if (feature instanceof EReference eReference && eReference.isContainment()) {
                continue;
            }
            IBmObject source = reference.getObject();
            if (source == null || isOwnedFormContent(source, target)
                    || source == owner && ownerReferences.contains(feature)) {
                continue;
            }
            total++;
            if (samples.size() < sampleLimit) {
                String featureName = feature != null ? feature.getName() : "reference"; //$NON-NLS-1$
                samples.add(referenceSourceName(source) + "#" + featureName); //$NON-NLS-1$
            }
        }
        return new IncomingReferences(total, List.copyOf(samples));
    }

    private String referenceSourceName(IBmObject source) {
        String fqn = resolveTopObjectFqn(source);
        return fqn.isBlank() ? source.eClass().getName() : fqn;
    }

    static List<EReference> directFormOwnerReferences(EObject target) {
        EObject owner = target.eContainer();
        if (owner == null) {
            return List.of();
        }
        List<EReference> references = new ArrayList<>();
        for (EReference feature : owner.eClass().getEAllReferences()) {
            if (feature.isContainment() || feature.isContainer() || feature.isDerived() || !owner.eIsSet(feature)
                    || !feature.getEReferenceType().isSuperTypeOf(target.eClass())) {
                continue;
            }
            Object value = owner.eGet(feature);
            if (value == target || value instanceof Collection<?> values && values.contains(target)) {
                references.add(feature);
            }
        }
        return references;
    }

    static boolean isOwnedFormContent(EObject source, EObject target) {
        EObject current = source;
        while (current != null) {
            if (current == target) {
                return true;
            }
            EObject container = current.eContainer();
            // The form content is stored as a separate BM object with a backlink to its metadata.
            current = container == null && current instanceof AbstractForm form ? form.getMdForm() : container;
        }
        return false;
    }

    private Collection<IBmCrossReference> resolveIncomingReferences(IBmTransaction transaction, IBmObject target) {
        try {
            Collection<IBmCrossReference> references = transaction.getReferences(EcoreUtil.getURI(target));
            if (references != null) {
                return references;
            }
        } catch (RuntimeException error) {
            LOG.debug("BM transaction reference lookup failed: %s", error.getMessage()); //$NON-NLS-1$
        }
        IBmEngine engine = target.bmGetEngine();
        Collection<IBmCrossReference> references = engine == null ? null : engine.getBackReferences(target);
        if (references == null) {
            throw new MetadataOperationException(MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                    "Cannot verify incoming form references", false); //$NON-NLS-1$
        }
        return references;
    }

    private String resolveTopObjectFqn(IBmObject object) {
        return BmObjectHelper.safeTopFqn(object);
    }

    private record IncomingReferences(int total, List<String> samples) { }

    private void removeMetadataObject(Configuration configuration, String fqn, MdObject target) {
        if (isTopLevelFqn(fqn)) {
            MetadataKind kind = metadataKindByFqn(fqn);
            removeTopLevelObjectLinks(configuration, kind, target.getName());
            return;
        }
        EObject container = target.eContainer();
        EStructuralFeature containment = target.eContainmentFeature();
        if (container == null || containment == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Cannot resolve container for metadata object: " + fqn, false); //$NON-NLS-1$
        }
        if (containment.isMany()) {
            @SuppressWarnings("unchecked")
            Collection<EObject> children = (Collection<EObject>) container.eGet(containment);
            if (children != null) {
                children.remove(target);
            }
        } else {
            container.eSet(containment, null);
        }
    }

    private MetadataKind metadataKindByFqn(String fqn) {
        String[] parts = fqn != null ? fqn.split("\\.") : new String[0]; //$NON-NLS-1$
        if (parts.length < 2) {
            throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_KIND,
                    "Invalid metadata FQN: " + fqn, false); //$NON-NLS-1$
        }
        return MetadataKind.fromString(parts[0]);
    }

    private boolean isTopLevelFqn(String fqn) {
        String[] parts = fqn != null ? fqn.split("\\.") : new String[0]; //$NON-NLS-1$
        return parts.length == 2;
    }

    private String extractTopLevelFqn(String fqn) {
        String[] parts = fqn != null ? fqn.split("\\.") : new String[0]; //$NON-NLS-1$
        if (parts.length < 2) {
            throw new MetadataOperationException(
                    MetadataOperationCode.METADATA_NOT_FOUND,
                    "Invalid metadata FQN: " + fqn, false); //$NON-NLS-1$
        }
        return parts[0] + "." + parts[1]; //$NON-NLS-1$
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> asMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        return Collections.emptyMap();
    }

    private Object getMapValueIgnoreCase(Map<?, ?> map, String key) {
        if (map == null || map.isEmpty() || key == null || key.isBlank()) {
            return null;
        }
        if (map.containsKey(key)) {
            return map.get(key);
        }
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            Object rawKey = entry.getKey();
            if (rawKey instanceof String str && str.equalsIgnoreCase(key)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private boolean hasMapKeyIgnoreCase(Map<?, ?> map, String key) {
        if (map == null || map.isEmpty() || key == null || key.isBlank()) {
            return false;
        }
        if (map.containsKey(key)) {
            return true;
        }
        for (Object rawKey : map.keySet()) {
            if (rawKey instanceof String str && str.equalsIgnoreCase(key)) {
                return true;
            }
        }
        return false;
    }

    private EStructuralFeature resolveFeatureIgnoreCase(MdObject target, String fieldName) {
        if (target == null || fieldName == null || fieldName.isBlank()) {
            return null;
        }
        return resolveStructuralFeatureIgnoreCase(target, fieldName);
    }

    private EStructuralFeature resolveStructuralFeatureIgnoreCase(EObject object, String fieldName) {
        if (object == null || object.eClass() == null || fieldName == null || fieldName.isBlank()) {
            return null;
        }
        EStructuralFeature direct = object.eClass().getEStructuralFeature(fieldName);
        if (direct != null) {
            return direct;
        }
        for (EStructuralFeature candidate : object.eClass().getEAllStructuralFeatures()) {
            if (candidate != null && candidate.getName().equalsIgnoreCase(fieldName)) {
                return candidate;
            }
        }
        return null;
    }

    private boolean asBoolean(Object value) {
        if (value instanceof Boolean bool) {
            return bool.booleanValue();
        }
        if (value == null) {
            return false;
        }
        return Boolean.parseBoolean(String.valueOf(value));
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> asListOfMaps(Object value) {
        if (!(value instanceof List<?> list)) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object entry : list) {
            if (entry instanceof Map<?, ?> map) {
                result.add((Map<String, Object>) map);
            }
        }
        return result;
    }

    private static String normalizeToken(String value) {
        if (value == null) {
            return ""; //$NON-NLS-1$
        }
        return value
                .replace("_", "") //$NON-NLS-1$ //$NON-NLS-2$
                .replace("-", "") //$NON-NLS-1$ //$NON-NLS-2$
                .replace(" ", "") //$NON-NLS-1$ //$NON-NLS-2$
                .toLowerCase(Locale.ROOT);
    }

    private String normalizeMetadataFieldAlias(String fieldName) {
        String token = normalizeToken(fieldName);
        return switch (token) {
            case "objectpresentation", "presentationobject", "objectview", "представлениеобъекта" -> "objectPresentation"; //$NON-NLS-1$ //$NON-NLS-2$
            case "extendedobjectpresentation", "fullobjectpresentation", "расширенноепредставлениеобъекта" -> "extendedObjectPresentation"; //$NON-NLS-1$ //$NON-NLS-2$
            case "listpresentation", "presentationlist", "listview", "представлениесписка" -> "listPresentation"; //$NON-NLS-1$ //$NON-NLS-2$
            case "extendedlistpresentation", "fulllistpresentation", "расширенноепредставлениесписка" -> "extendedListPresentation"; //$NON-NLS-1$ //$NON-NLS-2$
            default -> fieldName;
        };
    }

    private String singularize(String value) {
        if (value.endsWith("ies")) { //$NON-NLS-1$
            return value.substring(0, value.length() - 3) + "y"; //$NON-NLS-1$
        }
        if (value.endsWith("es")) { //$NON-NLS-1$
            return value.substring(0, value.length() - 2);
        }
        if (value.endsWith("s")) { //$NON-NLS-1$
            return value.substring(0, value.length() - 1);
        }
        return value;
    }

    private void validateReservedChildName(MdObject parent, MetadataChildKind kind, String childName) {
        if (kind != MetadataChildKind.ATTRIBUTE || childName == null || childName.isBlank() || parent == null) {
            return;
        }

        Set<String> reserved = collectReservedAttributeNames(parent);
        if (reserved.isEmpty()) {
            return;
        }

        String normalizedInput = normalizeToken(childName);
        String canonicalInput = ATTRIBUTE_NAME_ALIASES.getOrDefault(normalizedInput, normalizedInput);
        if (!reserved.contains(canonicalInput)) {
            return;
        }

        LOG.warn("Reserved attribute name blocked: parentClass=%s parentName=%s name=%s canonical=%s", // $NON-NLS-1$
                parent.eClass().getName(), parent.getName(), childName, canonicalInput);
        String suggested = buildSafeAttributeName(childName);
        throw new MetadataOperationException(
                MetadataOperationCode.INVALID_METADATA_NAME,
                "Attribute name is reserved for " + parent.eClass().getName() + ": " + childName //$NON-NLS-1$ //$NON-NLS-2$
                        + ". Use a different name, for example: " + suggested, //$NON-NLS-1$
                false);
    }

    private String buildSafeAttributeName(String sourceName) {
        String base = sourceName != null ? sourceName.trim() : ""; //$NON-NLS-1$
        if (base.isEmpty()) {
            return "РеквизитПользовательский"; //$NON-NLS-1$
        }
        if (base.matches("^[A-Za-z0-9_]+$")) { //$NON-NLS-1$
            return base + "Custom"; //$NON-NLS-1$
        }
        return base + "Пользовательский"; //$NON-NLS-1$
    }

    private Set<String> collectReservedAttributeNames(MdObject parent) {
        Set<String> reserved = new HashSet<>();
        EStructuralFeature stdFeature = parent.eClass().getEStructuralFeature("standardAttributes"); //$NON-NLS-1$
        if (stdFeature != null) {
            Object stdValue = parent.eGet(stdFeature);
            if (stdValue instanceof Collection<?> stdCollection) {
                for (Object item : stdCollection) {
                    if (!(item instanceof EObject stdAttr)) {
                        continue;
                    }
                    EStructuralFeature nameFeature = stdAttr.eClass().getEStructuralFeature("name"); //$NON-NLS-1$
                    if (nameFeature == null) {
                        continue;
                    }
                    Object rawName = stdAttr.eGet(nameFeature);
                    if (rawName instanceof String name && !name.isBlank()) {
                        reserved.add(normalizeToken(name));
                    }
                }
            }
        }

        if (!reserved.isEmpty()) {
            return reserved;
        }

        String parentClass = parent.eClass().getName();
        Set<String> fallback = RESERVED_ATTRIBUTE_FALLBACK.get(parentClass);
        if (fallback != null) {
            reserved.addAll(fallback);
        }
        if (parentClass.endsWith("TabularSection")) { //$NON-NLS-1$
            reserved.add(normalizeToken("LineNumber")); //$NON-NLS-1$
        }
        return reserved;
    }

    private static Map<String, String> createAttributeNameAliases() {
        Map<String, String> aliases = new HashMap<>();
        aliases.put("наименование", "description"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("код", "code"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("родитель", "parent"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("владелец", "owner"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("этогруппа", "isfolder"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("пометкаудаления", "deletionmark"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("ссылка", "ref"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("предопределенный", "predefined"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("имяпредопределенныхданных", "predefineddataname"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("номер", "number"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("дата", "date"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("проведен", "posted"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("проведён", "posted"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("период", "period"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("регистратор", "recorder"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("активность", "active"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("виддвижения", "recordtype"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("номерстроки", "linenumber"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("видрасчета", "calculationtype"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("периоддействия", "actionperiod"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("началопериодадействия", "begofactionperiod"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("конецпериодадействия", "endofactionperiod"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("началобазовогопериода", "begofbaseperiod"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("конецбазовогопериода", "endofbaseperiod"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("периодрегистрации", "registrationperiod"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("сторнирующаязапись", "reversingentry"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("завершен", "completed"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("завершён", "completed"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("головнаязадача", "headtask"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("стартована", "started"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("выполнена", "executed"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("бизнеспроцесс", "businessprocess"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("точкамаршрута", "routepoint"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("тип", "type"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("типзначения", "valuetype"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("базовыйпериоддействия", "actionperiodisbasic"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("датаобмена", "exchangedate"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("полученныйномер", "receivedno"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("отправленныйномер", "sentno"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("этотузел", "thisnode"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("порядок", "order"); //$NON-NLS-1$ //$NON-NLS-2$
        return Collections.unmodifiableMap(aliases);
    }

    private static Map<String, String> createTopLevelPropertyAliases() {
        Map<String, String> aliases = new HashMap<>();
        aliases.put("привилегированныйрежимприпроведении", "postInPrivilegedMode"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("привилегированныйрежимприотменепроведения", "unpostInPrivilegedMode"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("привилегированныйрежимприотменепроведении", "unpostInPrivilegedMode"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("режимпроведенияпривилегированный", "postInPrivilegedMode"); //$NON-NLS-1$ //$NON-NLS-2$
        aliases.put("режимотменыпроведенияпривилегированный", "unpostInPrivilegedMode"); //$NON-NLS-1$ //$NON-NLS-2$
        return Collections.unmodifiableMap(aliases);
    }

    private static Map<String, Set<String>> createReservedAttributeFallback() {
        Map<String, Set<String>> reserved = new HashMap<>();
        reserved.put("Catalog", setOfNormalized( //$NON-NLS-1$
                "Code", "Description", "Parent", "Owner", "IsFolder", "DeletionMark", "Ref", "Predefined", "PredefinedDataName", "LineNumber")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$ //$NON-NLS-9$ //$NON-NLS-10$
        reserved.put("Document", setOfNormalized( //$NON-NLS-1$
                "Number", "Date", "Posted", "DeletionMark", "Ref", "LineNumber")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        reserved.put("InformationRegister", setOfNormalized( //$NON-NLS-1$
                "Period", "Recorder", "Active", "LineNumber")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        reserved.put("AccumulationRegister", setOfNormalized( //$NON-NLS-1$
                "Period", "Recorder", "RecordType", "Active", "LineNumber")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        reserved.put("CalculationRegister", setOfNormalized( //$NON-NLS-1$
                "ActionPeriod", "Active", "BegOfActionPeriod", "BegOfBasePeriod", "CalculationType",
                "EndOfActionPeriod", "EndOfBasePeriod", "LineNumber", "Recorder", "RegistrationPeriod",
                "ReversingEntry")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$ //$NON-NLS-9$ //$NON-NLS-10$ //$NON-NLS-11$
        reserved.put("BusinessProcess", setOfNormalized( //$NON-NLS-1$
                "Completed", "Date", "DeletionMark", "HeadTask", "LineNumber", "Number", "Ref", "Started")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
        reserved.put("Task", setOfNormalized( //$NON-NLS-1$
                "BusinessProcess", "Date", "DeletionMark", "Description", "Executed", "Number", "Ref", "RoutePoint")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
        reserved.put("ChartOfCharacteristicTypes", setOfNormalized( //$NON-NLS-1$
                "Code", "DeletionMark", "Description", "IsFolder", "LineNumber", "Parent", "Predefined",
                "PredefinedDataName", "Ref", "ValueType")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$ //$NON-NLS-9$ //$NON-NLS-10$
        reserved.put("ChartOfCalculationTypes", setOfNormalized( //$NON-NLS-1$
                "ActionPeriodIsBasic", "CalculationType", "Code", "DeletionMark", "Description", "LineNumber",
                "Predefined", "PredefinedDataName", "Ref")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$ //$NON-NLS-9$
        reserved.put("ExchangePlan", setOfNormalized( //$NON-NLS-1$
                "Code", "DeletionMark", "Description", "ExchangeDate", "LineNumber", "ReceivedNo", "Ref",
                "SentNo", "ThisNode")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$ //$NON-NLS-9$
        reserved.put("Enum", setOfNormalized("Order", "Ref")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        reserved.put("DataProcessor", setOfNormalized("LineNumber")); //$NON-NLS-1$ //$NON-NLS-2$
        reserved.put("DocumentJournal", setOfNormalized( //$NON-NLS-1$
                "Date", "DeletionMark", "Number", "Posted", "Ref", "Type")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        return Collections.unmodifiableMap(reserved);
    }

    private static Set<String> setOfNormalized(String... values) {
        Set<String> result = new HashSet<>();
        if (values != null) {
            for (String value : values) {
                if (value == null || value.isBlank()) {
                    continue;
                }
                result.add(value
                        .replace("_", "") //$NON-NLS-1$ //$NON-NLS-2$
                        .replace("-", "") //$NON-NLS-1$ //$NON-NLS-2$
                        .replace(" ", "") //$NON-NLS-1$ //$NON-NLS-2$
                        .toLowerCase(Locale.ROOT));
            }
        }
        return Collections.unmodifiableSet(result);
    }

    private MdObject createTopLevelObject(MetadataKind kind) {
        MdObject prototype = switch (kind) {
            case CATALOG -> MdClassFactory.eINSTANCE.createCatalog();
            case DOCUMENT -> MdClassFactory.eINSTANCE.createDocument();
            case INFORMATION_REGISTER -> MdClassFactory.eINSTANCE.createInformationRegister();
            case ACCUMULATION_REGISTER -> MdClassFactory.eINSTANCE.createAccumulationRegister();
            case ACCOUNTING_REGISTER -> MdClassFactory.eINSTANCE.createAccountingRegister();
            case CALCULATION_REGISTER -> MdClassFactory.eINSTANCE.createCalculationRegister();
            case COMMON_MODULE -> MdClassFactory.eINSTANCE.createCommonModule();
            case COMMON_ATTRIBUTE -> MdClassFactory.eINSTANCE.createCommonAttribute();
            case ENUM -> MdClassFactory.eINSTANCE.createEnum();
            case REPORT -> MdClassFactory.eINSTANCE.createReport();
            case DATA_PROCESSOR -> MdClassFactory.eINSTANCE.createDataProcessor();
            case CONSTANT -> MdClassFactory.eINSTANCE.createConstant();
            case COMMAND_GROUP -> MdClassFactory.eINSTANCE.createCommandGroup();
            case INTERFACE -> MdClassFactory.eINSTANCE.createInterface();
            case LANGUAGE -> MdClassFactory.eINSTANCE.createLanguage();
            case STYLE -> MdClassFactory.eINSTANCE.createStyle();
            case STYLE_ITEM -> MdClassFactory.eINSTANCE.createStyleItem();
            case PALETTE_COLOR -> MdClassFactory.eINSTANCE.createPaletteColor();
            case SESSION_PARAMETER -> MdClassFactory.eINSTANCE.createSessionParameter();
            case SETTINGS_STORAGE -> MdClassFactory.eINSTANCE.createSettingsStorage();
            case XDTO_PACKAGE -> MdClassFactory.eINSTANCE.createXDTOPackage();
            case WS_REFERENCE -> MdClassFactory.eINSTANCE.createWSReference();
            case ROLE -> MdClassFactory.eINSTANCE.createRole();
            case SUBSYSTEM -> MdClassFactory.eINSTANCE.createSubsystem();
            case EXCHANGE_PLAN -> MdClassFactory.eINSTANCE.createExchangePlan();
            case CHART_OF_ACCOUNTS -> MdClassFactory.eINSTANCE.createChartOfAccounts();
            case CHART_OF_CHARACTERISTIC_TYPES -> MdClassFactory.eINSTANCE.createChartOfCharacteristicTypes();
            case CHART_OF_CALCULATION_TYPES -> MdClassFactory.eINSTANCE.createChartOfCalculationTypes();
            case BUSINESS_PROCESS -> MdClassFactory.eINSTANCE.createBusinessProcess();
            case TASK -> MdClassFactory.eINSTANCE.createTask();
            case COMMON_FORM -> MdClassFactory.eINSTANCE.createCommonForm();
            case COMMON_COMMAND -> MdClassFactory.eINSTANCE.createCommonCommand();
            case COMMON_TEMPLATE -> MdClassFactory.eINSTANCE.createCommonTemplate();
            case COMMON_PICTURE -> MdClassFactory.eINSTANCE.createCommonPicture();
            case SCHEDULED_JOB -> MdClassFactory.eINSTANCE.createScheduledJob();
            case FILTER_CRITERION -> MdClassFactory.eINSTANCE.createFilterCriterion();
            case DEFINED_TYPE -> MdClassFactory.eINSTANCE.createDefinedType();
            case SEQUENCE -> MdClassFactory.eINSTANCE.createSequence();
            case DOCUMENT_JOURNAL -> MdClassFactory.eINSTANCE.createDocumentJournal();
            case DOCUMENT_NUMERATOR -> MdClassFactory.eINSTANCE.createDocumentNumerator();
            case EVENT_SUBSCRIPTION -> MdClassFactory.eINSTANCE.createEventSubscription();
            case FUNCTIONAL_OPTION -> MdClassFactory.eINSTANCE.createFunctionalOption();
            case FUNCTIONAL_OPTIONS_PARAMETER -> MdClassFactory.eINSTANCE.createFunctionalOptionsParameter();
            case WEB_SERVICE -> MdClassFactory.eINSTANCE.createWebService();
            case HTTP_SERVICE -> MdClassFactory.eINSTANCE.createHTTPService();
            case EXTERNAL_DATA_SOURCE -> MdClassFactory.eINSTANCE.createExternalDataSource();
            case INTEGRATION_SERVICE -> MdClassFactory.eINSTANCE.createIntegrationService();
            case BOT -> MdClassFactory.eINSTANCE.createBot();
            case WEB_SOCKET_CLIENT -> MdClassFactory.eINSTANCE.createWebSocketClient();
        };
        return nativeCreation.create(prototype.eClass(), null);
    }

    private void addTopLevelObject(Configuration configuration, MetadataKind kind, MdObject object) {
        // Modern main configurations keep object membership in typed collections. The separate
        // content list is still used by extension models and the 8.1 compatibility mode.
        if (kind != MetadataKind.LANGUAGE
                && (configuration.getObjectBelonging() != ObjectBelonging.NATIVE
                    || configuration.getCompatibilityMode() == CompatibilityMode.VERSION8_1)) {
            addMdObjectIfMissing(configuration.getContent(), object);
        }

        switch (kind) {
            case CATALOG -> configuration.getCatalogs().add((com._1c.g5.v8.dt.metadata.mdclass.Catalog) object);
            case DOCUMENT -> configuration.getDocuments().add((Document) object);
            case INFORMATION_REGISTER ->
                    configuration.getInformationRegisters().add(
                            (com._1c.g5.v8.dt.metadata.mdclass.InformationRegister) object);
            case ACCUMULATION_REGISTER ->
                    configuration.getAccumulationRegisters().add(
                            (com._1c.g5.v8.dt.metadata.mdclass.AccumulationRegister) object);
            case ACCOUNTING_REGISTER ->
                    configuration.getAccountingRegisters().add(
                            (com._1c.g5.v8.dt.metadata.mdclass.AccountingRegister) object);
            case CALCULATION_REGISTER ->
                    configuration.getCalculationRegisters().add(
                            (com._1c.g5.v8.dt.metadata.mdclass.CalculationRegister) object);
            case COMMON_MODULE ->
                    configuration.getCommonModules().add((com._1c.g5.v8.dt.metadata.mdclass.CommonModule) object);
            case COMMON_ATTRIBUTE ->
                    configuration.getCommonAttributes().add((com._1c.g5.v8.dt.metadata.mdclass.CommonAttribute) object);
            case ENUM -> configuration.getEnums().add((com._1c.g5.v8.dt.metadata.mdclass.Enum) object);
            case REPORT -> configuration.getReports().add((com._1c.g5.v8.dt.metadata.mdclass.Report) object);
            case DATA_PROCESSOR -> configuration.getDataProcessors().add((DataProcessor) object);
            case CONSTANT -> configuration.getConstants().add((com._1c.g5.v8.dt.metadata.mdclass.Constant) object);
            case COMMAND_GROUP -> configuration.getCommandGroups().add((com._1c.g5.v8.dt.metadata.mdclass.CommandGroup) object);
            case INTERFACE -> configuration.getInterfaces().add((com._1c.g5.v8.dt.metadata.mdclass.Interface) object);
            case LANGUAGE -> configuration.getLanguages().add((com._1c.g5.v8.dt.metadata.mdclass.Language) object);
            case STYLE -> configuration.getStyles().add((com._1c.g5.v8.dt.metadata.mdclass.Style) object);
            case STYLE_ITEM -> configuration.getStyleItems().add((com._1c.g5.v8.dt.metadata.mdclass.StyleItem) object);
            case PALETTE_COLOR -> configuration.getPaletteColors().add((com._1c.g5.v8.dt.metadata.mdclass.PaletteColor) object);
            case SESSION_PARAMETER -> configuration.getSessionParameters().add((com._1c.g5.v8.dt.metadata.mdclass.SessionParameter) object);
            case SETTINGS_STORAGE -> configuration.getSettingsStorages().add((com._1c.g5.v8.dt.metadata.mdclass.SettingsStorage) object);
            case XDTO_PACKAGE -> configuration.getXDTOPackages().add((com._1c.g5.v8.dt.metadata.mdclass.XDTOPackage) object);
            case WS_REFERENCE -> configuration.getWsReferences().add((com._1c.g5.v8.dt.metadata.mdclass.WSReference) object);
            case ROLE -> configuration.getRoles().add((com._1c.g5.v8.dt.metadata.mdclass.Role) object);
            case SUBSYSTEM -> configuration.getSubsystems().add((com._1c.g5.v8.dt.metadata.mdclass.Subsystem) object);
            case EXCHANGE_PLAN -> configuration.getExchangePlans().add((com._1c.g5.v8.dt.metadata.mdclass.ExchangePlan) object);
            case CHART_OF_ACCOUNTS -> configuration.getChartsOfAccounts().add((com._1c.g5.v8.dt.metadata.mdclass.ChartOfAccounts) object);
            case CHART_OF_CHARACTERISTIC_TYPES ->
                    configuration.getChartsOfCharacteristicTypes().add((com._1c.g5.v8.dt.metadata.mdclass.ChartOfCharacteristicTypes) object);
            case CHART_OF_CALCULATION_TYPES ->
                    configuration.getChartsOfCalculationTypes().add((com._1c.g5.v8.dt.metadata.mdclass.ChartOfCalculationTypes) object);
            case BUSINESS_PROCESS -> configuration.getBusinessProcesses().add((com._1c.g5.v8.dt.metadata.mdclass.BusinessProcess) object);
            case TASK -> configuration.getTasks().add((com._1c.g5.v8.dt.metadata.mdclass.Task) object);
            case COMMON_FORM -> configuration.getCommonForms().add((com._1c.g5.v8.dt.metadata.mdclass.CommonForm) object);
            case COMMON_COMMAND -> configuration.getCommonCommands().add((com._1c.g5.v8.dt.metadata.mdclass.CommonCommand) object);
            case COMMON_TEMPLATE -> configuration.getCommonTemplates().add((com._1c.g5.v8.dt.metadata.mdclass.CommonTemplate) object);
            case COMMON_PICTURE -> configuration.getCommonPictures().add((com._1c.g5.v8.dt.metadata.mdclass.CommonPicture) object);
            case SCHEDULED_JOB -> configuration.getScheduledJobs().add((com._1c.g5.v8.dt.metadata.mdclass.ScheduledJob) object);
            case FILTER_CRITERION -> configuration.getFilterCriteria().add((com._1c.g5.v8.dt.metadata.mdclass.FilterCriterion) object);
            case DEFINED_TYPE -> configuration.getDefinedTypes().add((com._1c.g5.v8.dt.metadata.mdclass.DefinedType) object);
            case SEQUENCE -> configuration.getSequences().add((com._1c.g5.v8.dt.metadata.mdclass.Sequence) object);
            case DOCUMENT_JOURNAL -> configuration.getDocumentJournals().add((com._1c.g5.v8.dt.metadata.mdclass.DocumentJournal) object);
            case DOCUMENT_NUMERATOR -> configuration.getDocumentNumerators().add((com._1c.g5.v8.dt.metadata.mdclass.DocumentNumerator) object);
            case EVENT_SUBSCRIPTION -> configuration.getEventSubscriptions().add((com._1c.g5.v8.dt.metadata.mdclass.EventSubscription) object);
            case FUNCTIONAL_OPTION -> configuration.getFunctionalOptions().add((com._1c.g5.v8.dt.metadata.mdclass.FunctionalOption) object);
            case FUNCTIONAL_OPTIONS_PARAMETER ->
                    configuration.getFunctionalOptionsParameters().add((com._1c.g5.v8.dt.metadata.mdclass.FunctionalOptionsParameter) object);
            case WEB_SERVICE -> configuration.getWebServices().add((com._1c.g5.v8.dt.metadata.mdclass.WebService) object);
            case HTTP_SERVICE -> configuration.getHttpServices().add((com._1c.g5.v8.dt.metadata.mdclass.HTTPService) object);
            case EXTERNAL_DATA_SOURCE -> configuration.getExternalDataSources().add((com._1c.g5.v8.dt.metadata.mdclass.ExternalDataSource) object);
            case INTEGRATION_SERVICE -> configuration.getIntegrationServices().add((com._1c.g5.v8.dt.metadata.mdclass.IntegrationService) object);
            case BOT -> configuration.getBots().add((com._1c.g5.v8.dt.metadata.mdclass.Bot) object);
            case WEB_SOCKET_CLIENT -> configuration.getWebSocketClients().add((com._1c.g5.v8.dt.metadata.mdclass.WebSocketClient) object);
            default -> throw new MetadataOperationException(
                    MetadataOperationCode.INVALID_METADATA_KIND,
                    "Unsupported metadata kind: " + kind, false); //$NON-NLS-1$
        }
    }

    private void addMdObjectIfMissing(List<? extends MdObject> container, MdObject object) {
        if (container == null || object == null) {
            return;
        }
        if (!containsMdObjectName(container, object.getName())) {
            @SuppressWarnings("unchecked")
            List<MdObject> mutable = (List<MdObject>) container;
            mutable.add(object);
        }
    }

    private MdObject attachTopLevelObject(
            IBmPlatformTransaction transaction,
            IProject project,
            MdObject object,
            String fqn
    ) {
        if (!(object instanceof IBmObject bmObject)) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Created object is not BM object in transaction: " + object.eClass().getName(), false); //$NON-NLS-1$
        }
        IBmNamespace namespace = gateway.getBmModelManager().getBmNamespace(project);
        if (namespace == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                    "Cannot resolve BM namespace for project: " + project.getName(), false); //$NON-NLS-1$
        }
        transaction.attachTopObject(namespace, bmObject, fqn);
        Object attached = transaction.getTopObjectByFqn(namespace, fqn);
        if (!(attached instanceof MdObject txObject)) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Cannot resolve attached object in transaction by FQN: " + fqn, false); //$NON-NLS-1$
        }
        return txObject;
    }

    private boolean existsTopLevel(Configuration configuration, MetadataKind kind, String name) {
        return containsMdObjectName(topLevelCollectionForKind(configuration, kind), name);
    }

    /**
     * Canonical mapping from {@link MetadataKind} to its backing top-level configuration collection.
     *
     * <p>This is the single source of truth for resolving and enumerating top-level metadata
     * objects by kind. It is intentionally exhaustive over {@link MetadataKind} so the compiler
     * rejects any future kind that forgets to register its collection here, preventing the class of
     * "type silently unsupported" bugs (e.g. Task/HTTPService) caused by partial switch lists.</p>
     */
    private List<? extends MdObject> topLevelCollectionForKind(Configuration configuration, MetadataKind kind) {
        return MetadataConfigurationCollections.topLevelForKind(configuration, kind);
    }

    private boolean containsMdObjectName(List<? extends MdObject> objects, String name) {
        for (MdObject object : objects) {
            if (name.equalsIgnoreCase(object.getName())) {
                return true;
            }
        }
        return false;
    }

    private void setCommonProperties(MdObject object, String name, String synonym, String comment) {
        // Backwards-compatible entry point: callers that do not have a
        // Configuration in scope (e.g. external-project flows or recursive
        // form initialization) keep landing on the historical "ru" key.
        setCommonProperties(object, name, synonym, comment, (Configuration) null);
    }

    private void setCommonProperties(
            MdObject object,
            String name,
            String synonym,
            String comment,
            Configuration configuration
    ) {
        setCommonProperties(object, name, synonym, comment, resolveSynonymLocaleKey(configuration));
    }

    private void setCommonProperties(
            MdObject object,
            String name,
            String synonym,
            String comment,
            String synonymLocaleKey
    ) {
        if (object.getUuid() == null) {
            object.setUuid(UUID.randomUUID());
        }
        String effectiveKey = synonymLocaleKey == null || synonymLocaleKey.isBlank()
                ? BmSynonymLocaleResolver.FALLBACK_LANGUAGE_CODE
                : synonymLocaleKey;
        LOG.debug("setCommonProperties class=%s name=%s synonym=%s commentLength=%s synonymKey=%s", // $NON-NLS-1$
                object.eClass().getName(),
                name,
                synonym != null ? LogSanitizer.truncate(synonym, 80) : "null", //$NON-NLS-1$
                comment != null ? comment.length() : 0,
                effectiveKey);
        object.setName(name);
        if (comment != null && !comment.isBlank()) {
            object.setComment(comment);
        }
        if (synonym != null && !synonym.isBlank()) {
            EMap<String, String> synonymMap = object.getSynonym();
            if (synonymMap != null) {
                synonymMap.put(effectiveKey, synonym);
            }
        }
    }

    /**
     * Resolves the synonym-map key for a Configuration: prefers
     * {@code defaultLanguage.languageCode}, falls back to the first
     * configured language, and finally to {@code "ru"} for parity with
     * the historical hard-coded behaviour.
     */
    private String resolveSynonymLocaleKey(Configuration configuration) {
        if (configuration == null) {
            return BmSynonymLocaleResolver.FALLBACK_LANGUAGE_CODE;
        }
        String defaultCode = null;
        try {
            com._1c.g5.v8.dt.metadata.mdclass.Language defaultLanguage = configuration.getDefaultLanguage();
            if (defaultLanguage != null) {
                defaultCode = defaultLanguage.getLanguageCode();
            }
        } catch (Exception e) {
            LOG.debug("resolveSynonymLocaleKey: defaultLanguage unavailable: %s", e.getMessage()); //$NON-NLS-1$
        }
        List<String> codes = new ArrayList<>();
        try {
            for (com._1c.g5.v8.dt.metadata.mdclass.Language language : configuration.getLanguages()) {
                if (language != null) {
                    codes.add(language.getLanguageCode());
                }
            }
        } catch (Exception e) {
            LOG.debug("resolveSynonymLocaleKey: languages list unavailable: %s", e.getMessage()); //$NON-NLS-1$
        }
        return BmSynonymLocaleResolver.resolve(defaultCode, codes);
    }

    private void repairConfigurationMissingUuids(IProject project, String opId) {
        if (isExternalProject(project)) {
            LOG.debug("[%s] Skip configuration UUID repair for external project=%s", opId, project.getName()); //$NON-NLS-1$
            return;
        }
        IConfigurationProvider configurationProvider = gateway.getConfigurationProvider();
        Configuration configuration = configurationProvider.getConfiguration(project);
        if (configuration == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                    "Cannot resolve project configuration for uuid repair: " + project.getName(), false); //$NON-NLS-1$
        }

        Integer repaired = executeWrite(project, transaction -> {
            Configuration txConfiguration = transaction.toTransactionObject(configuration);
            if (txConfiguration == null) {
                throw new MetadataOperationException(
                        MetadataOperationCode.EDT_TRANSACTION_FAILED,
                        "Cannot access configuration in BM transaction during uuid repair", false); //$NON-NLS-1$
            }

            int fixed = 0;
            fixed += ensureUuidsForCollection(txConfiguration.getCatalogs(), opId, "repair.catalogs"); //$NON-NLS-1$
            fixed += ensureUuidsForCollection(txConfiguration.getDocuments(), opId, "repair.documents"); //$NON-NLS-1$
            fixed += ensureUuidsForCollection(txConfiguration.getInformationRegisters(), opId, "repair.infoRegisters"); //$NON-NLS-1$
            fixed += ensureUuidsForCollection(txConfiguration.getAccumulationRegisters(), opId, "repair.accRegisters"); //$NON-NLS-1$
            fixed += ensureUuidsForCollection(txConfiguration.getCommonModules(), opId, "repair.commonModules"); //$NON-NLS-1$
            fixed += ensureUuidsForCollection(txConfiguration.getEnums(), opId, "repair.enums"); //$NON-NLS-1$
            fixed += ensureUuidsForCollection(txConfiguration.getReports(), opId, "repair.reports"); //$NON-NLS-1$
            fixed += ensureUuidsForCollection(txConfiguration.getDataProcessors(), opId, "repair.dataProcessors"); //$NON-NLS-1$
            fixed += ensureUuidsForCollection(txConfiguration.getConstants(), opId, "repair.constants"); //$NON-NLS-1$
            return Integer.valueOf(fixed);
        });

        if (repaired != null && repaired.intValue() > 0) {
            LOG.warn("[%s] UUID repair fixed %d metadata objects with missing uuid", opId, repaired.intValue()); //$NON-NLS-1$
            forceExportTopLevelObject(project, "Configuration", opId); //$NON-NLS-1$
            refreshProjectSafely(project);
        }
    }

    private int ensureUuidsForCollection(List<? extends MdObject> objects, String opId, String context) {
        if (objects == null || objects.isEmpty()) {
            return 0;
        }
        int fixed = 0;
        for (MdObject object : objects) {
            fixed += ensureUuidsRecursively(object, opId, context);
        }
        return fixed;
    }

    private int ensureUuidsRecursively(MdObject root, String opId, String context) {
        if (root == null) {
            return 0;
        }
        int fixed = 0;
        Set<EObject> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        if (visited.add(root)) {
            fixed += assignUuidIfMissing(root, opId, context);
        }
        TreeIterator<EObject> iterator = root.eAllContents();
        while (iterator.hasNext()) {
            EObject current = iterator.next();
            if (!(current instanceof MdObject mdObject)) {
                continue;
            }
            if (!visited.add(mdObject)) {
                continue;
            }
            fixed += assignUuidIfMissing(mdObject, opId, context);
        }
        return fixed;
    }

    private int assignUuidIfMissing(MdObject object, String opId, String context) {
        if (object == null || object.getUuid() != null) {
            return 0;
        }
        object.setUuid(UUID.randomUUID());
        LOG.warn("[%s] Fixed missing uuid for class=%s name=%s context=%s", opId, //$NON-NLS-1$
                object.eClass().getName(), object.getName(), context);
        return 1;
    }

    private void verifyTopLevelPersisted(IProject project, String fqn, String opId) {
        boolean exists = executeRead(project, tx -> tx.getTopObjectByFqn(fqn) != null);
        if (!exists) {
            LOG.error("[%s] Post-verify failed: top-level object not found by FQN=%s", opId, fqn); //$NON-NLS-1$
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Metadata created in transaction but not found after commit: " + fqn, true); //$NON-NLS-1$
        }
        LOG.debug("[%s] Post-verify passed for top-level FQN=%s", opId, fqn); //$NON-NLS-1$
    }

    private void rebindTopLevelIntoConfiguration(
            IProject project,
            MetadataKind kind,
            String objectName,
            String fqn,
            String opId
    ) {
        IConfigurationProvider configurationProvider = gateway.getConfigurationProvider();
        Configuration configuration = configurationProvider.getConfiguration(project);
        if (configuration == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                    "Cannot resolve project configuration for relink: " + project.getName(), false); //$NON-NLS-1$
        }

        executeWrite(project, transaction -> {
            Configuration txConfiguration = transaction.toTransactionObject(configuration);
            if (txConfiguration == null) {
                throw new MetadataOperationException(
                    MetadataOperationCode.EDT_TRANSACTION_FAILED,
                        "Cannot access configuration in BM transaction during relink", false); //$NON-NLS-1$
            }

            IBmNamespace namespace = gateway.getBmModelManager().getBmNamespace(project);
            Object top = transaction.getTopObjectByFqn(namespace, fqn);
            if (!(top instanceof MdObject txObject)) {
                throw new MetadataOperationException(
                    MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Cannot resolve top object by FQN during relink: " + fqn, true); //$NON-NLS-1$
            }
            removeTopLevelObjectLinks(txConfiguration, kind, objectName);
            addTopLevelObject(txConfiguration, kind, txObject);
            return null;
        });

        boolean linkedAfterRelink = executeRead(project, tx -> {
            Configuration txConfiguration = tx.toTransactionObject(configuration);
            return txConfiguration != null && existsTopLevel(txConfiguration, kind, objectName);
        });
        if (!linkedAfterRelink) {
            throw new MetadataOperationException(
                MetadataOperationCode.EDT_TRANSACTION_FAILED,
                "Top-level object exists in BM but cannot be linked into Configuration: " + fqn, true); //$NON-NLS-1$
        }
        LOG.info("[%s] Top-level object (re)linked into Configuration: %s", opId, fqn); //$NON-NLS-1$
    }

    private void verifyConfigurationEntryPersisted(IProject project, MetadataKind kind, String fqn, String opId) {
        IFile configFile = project.getFile("src/Configuration/Configuration.mdo"); //$NON-NLS-1$
        long startedAt = System.currentTimeMillis();
        long deadline = startedAt + CONFIG_SERIALIZATION_WAIT_MS;
        while (System.currentTimeMillis() < deadline) {
            refreshFileSafely(configFile);
            if (hasConfigurationEntry(configFile, kind, fqn)) {
                LOG.debug("[%s] Configuration serialization verified in %s for %s", opId, // $NON-NLS-1$
                        LogSanitizer.formatDuration(System.currentTimeMillis() - startedAt), fqn);
                return;
            }
            try {
                Thread.sleep(CONFIG_SERIALIZATION_POLL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new MetadataOperationException(
                        MetadataOperationCode.EDT_TRANSACTION_FAILED,
                        "Interrupted while waiting configuration serialization for " + fqn, true, e); //$NON-NLS-1$
            }
        }

        // Last attempt with explicit full refresh and direct disk read.
        refreshProjectSafely(project);
        if (hasConfigurationEntry(configFile, kind, fqn)) {
            LOG.debug("[%s] Configuration serialization verified after full refresh for %s", opId, fqn); //$NON-NLS-1$
            return;
        }

        // BM commit is authoritative for the operation result; XML serialization may lag behind.
        LOG.warn("[%s] Configuration serialization is delayed for FQN=%s in file=%s. " // $NON-NLS-1$
                + "BM object exists, operation treated as successful.", //$NON-NLS-1$
                opId, fqn, configFile.getFullPath());
    }

    /**
     * Schedules the export/derived-data recompute for a just-committed top-level object and waits
     * for it to settle. The BM commit is authoritative, so this method never fails the operation on
     * a derived-data timeout; it returns {@code false} to signal that the recompute is still running
     * in the background (project may briefly report {@code PROJECT_NOT_READY}), and {@code true} when
     * derived data settled within the timeout.
     */
    private boolean forceExportTopLevelObject(IProject project, String fqn, String opId) {
        return forceExportTopLevelObject(project, fqn, opId, true);
    }

    private FormPersistence formPersistence(Form form, Set<String> appearanceTargets) {
        Long adoptedFormId = isAdoptedTarget(form) ? Long.valueOf(form.bmGetId()) : null;
        if (adoptedFormId != null) {
            appearanceTargets.add(form.bmGetFqn());
        }
        return new FormPersistence(adoptedFormId, List.copyOf(appearanceTargets));
    }

    private boolean persistFormChanges(IProject project, String ownerFqn, FormPersistence plan, String opId) {
        if (plan.contentTargets().isEmpty()) {
            return forceExportTopLevelObject(project, ownerFqn, opId);
        }

        try {
            IBmModelManager modelManager = gateway.getBmModelManager();
            IDtProject dtProject = gateway.getDtProjectManager().getDtProject(project);
            boolean extensionReady = true;
            if (plan.adoptedFormId() != null) {
                // FORM_EXT is derived from the managed form content, not its BasicForm metadata.
                modelManager.waitModelSynchronization(project);
                IDerivedDataManager derived = gateway.getDerivedDataManagerProvider().get(dtProject);
                extensionReady = derived.waitComputation(
                        Map.of(plan.adoptedFormId(), List.of(FORM_EXTENSION_SEGMENT)), EXPORT_DERIVED_WAIT_MS);
                LOG.debug("[%s] waitComputation(FORM_EXT) for form id %d: %s", //$NON-NLS-1$
                        opId, plan.adoptedFormId(), extensionReady);
            }

            Set<String> targets = new LinkedHashSet<>(buildExportTargets(ownerFqn));
            targets.addAll(plan.contentTargets());
            boolean scheduled = modelManager.forceExport(dtProject, List.copyOf(targets));
            boolean ready = scheduled && awaitScheduledExport(project, dtProject, ownerFqn, opId);
            if (!extensionReady || !ready) {
                LOG.warn("[%s] Form committed with persistence unconfirmed: %s", opId, targets); //$NON-NLS-1$
            }
            return extensionReady && ready;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOG.warn("[%s] Interrupted after form commit while waiting for %s", opId, ownerFqn); //$NON-NLS-1$
        } catch (RuntimeException e) {
            LOG.warn("[%s] Form committed but persistence could not be confirmed for %s: %s", //$NON-NLS-1$
                    opId, ownerFqn, e.getMessage());
        }
        return false;
    }

    private boolean forceExportTopLevelObject(IProject project, String fqn, String opId, boolean exportConfiguration) {
        IBmModelManager modelManager = gateway.getBmModelManager();
        IDtProjectManager projectManager = gateway.getDtProjectManager();
        IDtProject dtProject = projectManager.getDtProject(project);
        if (dtProject == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                    "Cannot resolve DT project for force export: " + project.getName(), false); //$NON-NLS-1$
        }

        List<String> targets = exportConfiguration ? buildExportTargets(fqn) : List.of(fqn);
        boolean exported = false;
        try {
            exported = modelManager.forceExport(dtProject, targets);
        } catch (RuntimeException e) {
            LOG.warn("[%s] forceExport(List) failed for %s: %s", opId, targets, e.getMessage()); //$NON-NLS-1$
        }
        if (!exported) {
            try {
                exported = modelManager.forceExport(dtProject, fqn);
            } catch (RuntimeException e) {
                LOG.warn("[%s] forceExport(String) failed for %s: %s", opId, fqn, e.getMessage()); //$NON-NLS-1$
            }
        }
        if (!exported && exportConfiguration) {
            try {
                exported = modelManager.forceExport(dtProject, "Configuration"); //$NON-NLS-1$
            } catch (RuntimeException e) {
                LOG.warn("[%s] forceExport(String) failed for Configuration: %s", opId, e.getMessage()); //$NON-NLS-1$
            }
        }
        if (!exported) {
            throw new MetadataOperationException(
                MetadataOperationCode.EDT_TRANSACTION_FAILED,
                "forceExport did not schedule export tasks for " + fqn, true); //$NON-NLS-1$
        }

        LOG.debug("[%s] forceExport targets=%s result=%s", opId, targets, exported); //$NON-NLS-1$
        return awaitScheduledExport(project, dtProject, fqn, opId);
    }

    private boolean awaitScheduledExport(IProject project, IDtProject dtProject, String fqn, String opId) {
        // Non-short-circuiting so the flush step always runs even if the first wait timed out.
        boolean derivedDataReady = waitExportDerivedData(dtProject, opId, fqn);
        derivedDataReady &= flushDerivedDataPipeline(dtProject, opId, fqn);
        gateway.getBmModelManager().waitModelSynchronization(project);
        LOG.debug("[%s] waitModelSynchronization completed for project=%s", opId, project.getName()); //$NON-NLS-1$
        return derivedDataReady;
    }

    private List<String> buildExportTargets(String fqn) {
        LinkedHashSet<String> targets = new LinkedHashSet<>();
        if (fqn != null && !fqn.isBlank()) {
            targets.add(fqn);
        }
        targets.add("Configuration"); //$NON-NLS-1$
        return List.copyOf(targets);
    }

    private boolean waitExportDerivedData(IDtProject dtProject, String opId, String fqn) {
        IDerivedDataManager ddManager = gateway.getDerivedDataManagerProvider().get(dtProject);
        if (ddManager == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                    "Cannot resolve derived-data manager for project: " + dtProject.getName(), false); //$NON-NLS-1$
        }
        try {
            boolean done = ddManager.waitComputation(
                    EXPORT_DERIVED_WAIT_MS,
                    true,
                    EXPORT_SEGMENT_OBJECTS,
                    EXPORT_SEGMENT_BLOBS);
            LOG.debug("[%s] waitComputation(EXP_O,EXP_B) for %s: %s", opId, fqn, done); //$NON-NLS-1$
            if (!done) {
                // The BM commit is authoritative for the operation result. A derived-data export that
                // does not settle in time (e.g. because the EDT scheduler is blocked on another
                // operation such as 'Sort-MD-objects') must NOT fail the already-committed mutation:
                // the object exists and the export finishes in the background. Report a soft lag
                // instead of throwing, so callers can surface a "pending" status rather than a
                // misleading hard failure that tempts the agent to recreate the object.
                LOG.warn("[%s] Export derived-data still pending for %s after %dms; " //$NON-NLS-1$
                        + "BM object is committed, operation treated as successful " //$NON-NLS-1$
                        + "(derived-data recompute continues in background).", //$NON-NLS-1$
                        opId, fqn, EXPORT_DERIVED_WAIT_MS);
            }
            return done;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Interrupted while waiting export derived-data for " + fqn, true, e); //$NON-NLS-1$
        }
    }

    private boolean flushDerivedDataPipeline(IDtProject dtProject, String opId, String fqn) {
        IDerivedDataManager ddManager = gateway.getDerivedDataManagerProvider().get(dtProject);
        if (ddManager == null) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                    "Cannot resolve derived-data manager for project: " + dtProject.getName(), false); //$NON-NLS-1$
        }

        try {
            boolean importantDone = ddManager.waitImportantDataComputations(EXPORT_DERIVED_WAIT_MS);
            LOG.debug("[%s] waitImportantDataComputations for %s: %s", opId, fqn, importantDone); //$NON-NLS-1$
            if (!importantDone) {
                LOG.warn("[%s] waitImportantDataComputations timed out for %s in %dms", opId, fqn, EXPORT_DERIVED_WAIT_MS); //$NON-NLS-1$
            }
            return importantDone;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Interrupted while flushing derived-data pipeline for " + fqn, true, e); //$NON-NLS-1$
        }
    }

    private void refreshFileSafely(IFile file) {
        if (file == null || !file.exists()) {
            return;
        }
        try {
            file.refreshLocal(IResource.DEPTH_ZERO, null);
        } catch (CoreException e) {
            LOG.warn("refreshFileSafely failed for %s: %s", file.getFullPath(), e.getMessage()); //$NON-NLS-1$
        }
    }

    private void refreshProjectSafely(IProject project) {
        if (project == null || !project.exists()) {
            return;
        }
        try {
            project.refreshLocal(IResource.DEPTH_INFINITE, null);
        } catch (CoreException e) {
            LOG.warn("refreshProjectSafely failed for %s: %s", project.getName(), e.getMessage()); //$NON-NLS-1$
        }
    }

    private String configurationTag(MetadataKind kind) {
        return switch (kind) {
            case CATALOG -> "catalogs"; //$NON-NLS-1$
            case DOCUMENT -> "documents"; //$NON-NLS-1$
            case INFORMATION_REGISTER -> "informationRegisters"; //$NON-NLS-1$
            case ACCUMULATION_REGISTER -> "accumulationRegisters"; //$NON-NLS-1$
            case ACCOUNTING_REGISTER -> "accountingRegisters"; //$NON-NLS-1$
            case CALCULATION_REGISTER -> "calculationRegisters"; //$NON-NLS-1$
            case COMMON_MODULE -> "commonModules"; //$NON-NLS-1$
            case COMMON_ATTRIBUTE -> "commonAttributes"; //$NON-NLS-1$
            case ENUM -> "enums"; //$NON-NLS-1$
            case REPORT -> "reports"; //$NON-NLS-1$
            case DATA_PROCESSOR -> "dataProcessors"; //$NON-NLS-1$
            case CONSTANT -> "constants"; //$NON-NLS-1$
            case COMMAND_GROUP -> "commandGroups"; //$NON-NLS-1$
            case INTERFACE -> "interfaces"; //$NON-NLS-1$
            case LANGUAGE -> "languages"; //$NON-NLS-1$
            case STYLE -> "styles"; //$NON-NLS-1$
            case STYLE_ITEM -> "styleItems"; //$NON-NLS-1$
            case PALETTE_COLOR -> "paletteColors"; //$NON-NLS-1$
            case SESSION_PARAMETER -> "sessionParameters"; //$NON-NLS-1$
            case SETTINGS_STORAGE -> "settingsStorages"; //$NON-NLS-1$
            case XDTO_PACKAGE -> "xdtoPackages"; //$NON-NLS-1$
            case WS_REFERENCE -> "wsReferences"; //$NON-NLS-1$
            case ROLE -> "roles"; //$NON-NLS-1$
            case SUBSYSTEM -> "subsystems"; //$NON-NLS-1$
            case EXCHANGE_PLAN -> "exchangePlans"; //$NON-NLS-1$
            case CHART_OF_ACCOUNTS -> "chartsOfAccounts"; //$NON-NLS-1$
            case CHART_OF_CHARACTERISTIC_TYPES -> "chartsOfCharacteristicTypes"; //$NON-NLS-1$
            case CHART_OF_CALCULATION_TYPES -> "chartsOfCalculationTypes"; //$NON-NLS-1$
            case BUSINESS_PROCESS -> "businessProcesses"; //$NON-NLS-1$
            case TASK -> "tasks"; //$NON-NLS-1$
            case COMMON_FORM -> "commonForms"; //$NON-NLS-1$
            case COMMON_COMMAND -> "commonCommands"; //$NON-NLS-1$
            case COMMON_TEMPLATE -> "commonTemplates"; //$NON-NLS-1$
            case COMMON_PICTURE -> "commonPictures"; //$NON-NLS-1$
            case SCHEDULED_JOB -> "scheduledJobs"; //$NON-NLS-1$
            case FILTER_CRITERION -> "filterCriteria"; //$NON-NLS-1$
            case DEFINED_TYPE -> "definedTypes"; //$NON-NLS-1$
            case SEQUENCE -> "sequences"; //$NON-NLS-1$
            case DOCUMENT_JOURNAL -> "documentJournals"; //$NON-NLS-1$
            case DOCUMENT_NUMERATOR -> "documentNumerators"; //$NON-NLS-1$
            case EVENT_SUBSCRIPTION -> "eventSubscriptions"; //$NON-NLS-1$
            case FUNCTIONAL_OPTION -> "functionalOptions"; //$NON-NLS-1$
            case FUNCTIONAL_OPTIONS_PARAMETER -> "functionalOptionsParameters"; //$NON-NLS-1$
            case WEB_SERVICE -> "webServices"; //$NON-NLS-1$
            case HTTP_SERVICE -> "httpServices"; //$NON-NLS-1$
            case EXTERNAL_DATA_SOURCE -> "externalDataSources"; //$NON-NLS-1$
            case INTEGRATION_SERVICE -> "integrationServices"; //$NON-NLS-1$
            case BOT -> "bots"; //$NON-NLS-1$
            case WEB_SOCKET_CLIENT -> "webSocketClients"; //$NON-NLS-1$
        };
    }

    private String readFileSafely(IFile file) {
        if (file == null || !file.exists()) {
            return null;
        }
        try (InputStream in = file.getContents()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (CoreException | IOException e) {
            LOG.warn("readFileSafely failed for %s: %s", file.getFullPath(), e.getMessage()); //$NON-NLS-1$
            return null;
        }
    }

    private boolean hasConfigurationEntry(IFile configFile, MetadataKind kind, String fqn) {
        String content = readFileSafely(configFile);
        if (containsConfigurationEntry(content, kind, fqn)) {
            return true;
        }
        String diskContent = readFileFromDiskSafely(configFile);
        return containsConfigurationEntry(diskContent, kind, fqn);
    }

    private boolean containsConfigurationEntry(String content, MetadataKind kind, String fqn) {
        if (kind == MetadataKind.LANGUAGE) {
            return containsInlineLanguage(content, fqn);
        }
        if (content == null || content.isBlank()) {
            return false;
        }
        String tagName = configurationTag(kind);
        String expectedEntry = "<" + tagName + ">" + fqn + "</" + tagName + ">"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        if (content.contains(expectedEntry)) {
            return true;
        }
        return content.toLowerCase(Locale.ROOT).contains(expectedEntry.toLowerCase(Locale.ROOT));
    }

    static boolean containsInlineLanguage(String content, String fqn) {
        if (content == null || fqn == null || !fqn.startsWith("Language.")) {
            return false;
        }
        try {
            javax.xml.parsers.DocumentBuilderFactory factory = javax.xml.parsers.DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            var document = factory.newDocumentBuilder().parse(
                    new java.io.ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)));
            var children = document.getDocumentElement().getChildNodes();
            for (int i = 0; i < children.getLength(); i++) {
                if (!(children.item(i) instanceof org.w3c.dom.Element language)
                        || !"languages".equals(language.getTagName())) {
                    continue;
                }
                var names = language.getElementsByTagName("name");
                if (names.getLength() == 1 && fqn.substring("Language.".length()).equals(
                        names.item(0).getTextContent())) {
                    return language.hasAttribute("uuid");
                }
            }
            return false;
        } catch (Exception error) {
            return false;
        }
    }

    private String readFileFromDiskSafely(IFile file) {
        if (file == null) {
            return null;
        }
        try {
            if (file.getLocation() == null) {
                return null;
            }
            Path path = file.getLocation().toFile().toPath();
            if (!Files.exists(path)) {
                return null;
            }
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOG.warn("readFileFromDiskSafely failed for %s: %s", file.getFullPath(), e.getMessage()); //$NON-NLS-1$
            return null;
        }
    }

    private void verifyObjectPersisted(IProject project, String fqn, String opId) {
        verifyObjectsPersisted(project, List.of(fqn), opId);
    }

    private void verifyObjectsPersisted(IProject project, List<String> fqns, String opId) {
        if (isExternalProject(project)) {
            LOG.debug("[%s] Skip BM configuration post-verify for external project=%s targets=%s", //$NON-NLS-1$
                    opId, project.getName(), fqns);
            return;
        }
        IConfigurationProvider configurationProvider = gateway.getConfigurationProvider();
        Configuration configuration = configurationProvider.getConfiguration(project);
        List<String> missing = executeRead(project, tx -> {
            Configuration txConfiguration = tx.toTransactionObject(configuration);
            return fqns.stream().filter(fqn -> txConfiguration == null
                    || resolvePropertyTarget(txConfiguration, fqn) == null).toList();
        });
        if (!missing.isEmpty()) {
            LOG.error("[%s] Post-verify failed: objects not found by FQN=%s", opId, missing); //$NON-NLS-1$
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Metadata object not found after commit: " + String.join(", ", missing), true); //$NON-NLS-1$
        }
        LOG.debug("[%s] Post-verify passed for FQN=%s", opId, fqns); //$NON-NLS-1$
    }

    private boolean isExternalProject(IProject project) {
        if (project == null || !project.exists()) {
            return false;
        }
        try {
            return gateway.getV8ProjectManager().getProject(project) instanceof IExternalObjectProject;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private void verifyObjectRemoved(IProject project, String fqn, String opId) {
        IConfigurationProvider configurationProvider = gateway.getConfigurationProvider();
        Configuration configuration = configurationProvider.getConfiguration(project);
        boolean exists = executeRead(project, tx -> {
            Configuration txConfiguration = configuration == null ? null : tx.toTransactionObject(configuration);
            if (txConfiguration == null) {
                throw new MetadataOperationException(MetadataOperationCode.EDT_TRANSACTION_FAILED,
                        "Cannot verify metadata removal; the EDT configuration is unavailable: " + fqn, false); //$NON-NLS-1$
            }
            return resolveByFqn(txConfiguration, fqn) != null;
        });
        if (exists) {
            LOG.error("[%s] Post-verify failed: object still exists by FQN=%s", opId, fqn); //$NON-NLS-1$
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Metadata object still exists after delete: " + fqn, true); //$NON-NLS-1$
        }
        LOG.debug("[%s] Post-verify remove passed for FQN=%s", opId, fqn); //$NON-NLS-1$
    }

    private void cleanupRemovedFilesystemArtifacts(IProject project, String fqn, String opId) {
        if (project == null || !project.exists()) {
            return;
        }
        if (!isTopLevelFqn(fqn)) {
            cleanupRemovedFormFilesystemArtifacts(project, fqn, opId);
            return;
        }
        String topKind = topKindFromFqn(fqn);
        String topName = topNameFromFqn(fqn);
        if (topKind == null || topName == null || topName.isBlank()) {
            return;
        }

        String folderPath;
        try {
            folderPath = "src/" + mapTopFolder(topKind) + "/" + topName; //$NON-NLS-1$ //$NON-NLS-2$
        } catch (MetadataOperationException e) {
            LOG.warn("[%s] Skip filesystem cleanup for unsupported top kind=%s fqn=%s", opId, topKind, fqn); //$NON-NLS-1$
            return;
        }

        IFolder folder = project.getFolder(folderPath);
        IFile mdoFile = project.getFile(folderPath + "/" + topName + ".mdo"); //$NON-NLS-1$ //$NON-NLS-2$
        try {
            if (folder.exists()) {
                folder.delete(true, null);
                LOG.info("[%s] Removed stale metadata folder: %s", opId, folder.getFullPath()); //$NON-NLS-1$
            } else if (mdoFile.exists()) {
                mdoFile.delete(true, null);
                LOG.info("[%s] Removed stale metadata descriptor: %s", opId, mdoFile.getFullPath()); //$NON-NLS-1$
            }
        } catch (CoreException e) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Failed to cleanup metadata artifacts after delete: " + folderPath, true, e); //$NON-NLS-1$
        }

        refreshProjectSafely(project);
        if (folder.exists() || mdoFile.exists()) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Metadata descriptor artifacts still exist after delete: " + folderPath, true); //$NON-NLS-1$
        }
    }

    private void cleanupRemovedFormFilesystemArtifacts(IProject project, String fqn, String opId) {
        String formName = formNameFromFqn(fqn);
        if (formName == null || formName.isBlank()) {
            return;
        }
        String topKind = topKindFromFqn(fqn);
        String topName = topNameFromFqn(fqn);
        if (topKind == null || topName == null || topName.isBlank()) {
            return;
        }
        String topFolder;
        try {
            topFolder = mapTopFolder(topKind);
        } catch (MetadataOperationException e) {
            LOG.warn("[%s] Skip form filesystem cleanup for unsupported top kind=%s fqn=%s", opId, topKind, fqn); //$NON-NLS-1$
            return;
        }
        String formFolderPath = "src/" + topFolder + "/" + topName + "/Forms/" + formName; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        IFolder formFolder = project.getFolder(formFolderPath);
        IFile formFile = project.getFile(formFolderPath + "/" + formName + ".form"); //$NON-NLS-1$ //$NON-NLS-2$
        IFile moduleFile = project.getFile(formFolderPath + "/Module.bsl"); //$NON-NLS-1$
        try {
            if (formFolder.exists()) {
                formFolder.delete(true, null);
                LOG.info("[%s] Removed stale form folder: %s", opId, formFolder.getFullPath()); //$NON-NLS-1$
            } else {
                if (moduleFile.exists()) {
                    moduleFile.delete(true, null);
                    LOG.info("[%s] Removed stale form module: %s", opId, moduleFile.getFullPath()); //$NON-NLS-1$
                }
                if (formFile.exists()) {
                    formFile.delete(true, null);
                    LOG.info("[%s] Removed stale form descriptor: %s", opId, formFile.getFullPath()); //$NON-NLS-1$
                }
            }
        } catch (CoreException e) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Failed to cleanup form artifacts after delete: " + formFolderPath, true, e); //$NON-NLS-1$
        }
        refreshProjectSafely(project);
        if (formFolder.exists() || formFile.exists() || moduleFile.exists()) {
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Form artifacts still exist after delete: " + formFolderPath, true); //$NON-NLS-1$
        }
    }

    private IProject requireProject(String projectName) {
        IProject project = gateway.resolveProject(projectName);
        if (project == null || !project.exists()) {
            throw new MetadataOperationException(
                    MetadataOperationCode.PROJECT_NOT_FOUND,
                    "Project not found: " + projectName, false); //$NON-NLS-1$
        }
        return project;
    }

    private <T> T executeWrite(IProject project, PlatformTransactionTask<T> task) {
        IBmPlatformGlobalEditingContext editingContext = gateway.getGlobalEditingContext();
        long startedAt = System.currentTimeMillis();
        LOG.debug("executeWrite(project=%s) START", project.getName()); //$NON-NLS-1$
        try {
            T result = editingContext.execute(
                    "CodePilot1C.MetadataWrite", //$NON-NLS-1$
                    project,
                    this,
                    transaction -> nativeCreation.inProject(project, () -> task.execute(transaction)));
            LOG.debug("executeWrite(project=%s) SUCCESS in %s", // $NON-NLS-1$
                    project.getName(), LogSanitizer.formatDuration(System.currentTimeMillis() - startedAt));
            return result;
        } catch (BmNameAlreadyInUseException e) {
            LOG.warn("executeWrite(project=%s) name already in use: %s", project.getName(), e.getMessage()); //$NON-NLS-1$
            throw new MetadataOperationException(
                    MetadataOperationCode.METADATA_ALREADY_EXISTS,
                    e.getMessage(), false, e);
        } catch (MetadataOperationException e) {
            LOG.warn("executeWrite(project=%s) business error: %s (%s)", // $NON-NLS-1$
                    project.getName(), e.getMessage(), e.getCode());
            throw e;
        } catch (RuntimeException e) {
            LOG.error(String.format("executeWrite(project=%s) runtime failure: %s", //$NON-NLS-1$
                    project.getName(), e.getMessage()), e);
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Metadata transaction failed: " + e.getMessage(), false, e); //$NON-NLS-1$
        }
    }

    /**
     * Resolves the EDT {@link IRightInfosService} (configuration rights catalog) via the rights
     * plugin Guice injector — the same reflective pattern used for form services.
     */
    public IRightInfosService resolveRightInfosService() {
        try {
            Bundle rightsBundle = requireBundle(RIGHTS_BUNDLE_ID);
            Object injector = resolvePluginInjector(rightsBundle, RIGHTS_PLUGIN_CLASS);
            return (IRightInfosService) resolveInjectorService(injector, IRightInfosService.class);
        } catch (MetadataOperationException e) {
            throw e;
        } catch (ReflectiveOperationException e) {
            throw new MetadataOperationException(MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                    "Cannot resolve IRightInfosService: " + e.getMessage(), false, e); //$NON-NLS-1$
        }
    }

    /**
     * Runs {@code mutation} inside a BM write transaction on the project, then force-exports the given
     * top object (FQN) to the filesystem and refreshes the project. Shared write+export plumbing for
     * callers (e.g. role rights) that mutate a single top object's contained model.
     */
    public void mutateTopObjectAndExport(String projectName, String topObjectFqn,
            Consumer<IBmPlatformTransaction> mutation) {
        IProject project = commitTopObjectMutation(projectName, mutation);
        forceExportTopLevelObject(project, topObjectFqn, LogSanitizer.newId("mutate-top"));
        refreshProjectSafely(project);
    }

    /** Reports export separately after a successful BM commit. An export failure never replays the mutation. */
    public CommittedExport mutateTopObjectAndReportExport(String projectName, String topObjectFqn,
            Consumer<IBmPlatformTransaction> mutation) {
        IProject project = commitTopObjectMutation(projectName, mutation);
        String opId = LogSanitizer.newId("mutate-top");
        return reportCommittedExport(() -> {
            boolean settled = forceExportTopLevelObject(project, topObjectFqn, opId, false);
            refreshProjectSafely(project);
            return settled;
        });
    }

    private IProject commitTopObjectMutation(String projectName, Consumer<IBmPlatformTransaction> mutation) {
        IProject project = requireProject(projectName);
        executeWrite(project, transaction -> {
            mutation.accept(transaction);
            return null;
        });
        return project;
    }

    static CommittedExport reportCommittedExport(java.util.function.BooleanSupplier export) {
        try {
            if (export.getAsBoolean()) {
                return new CommittedExport(true, "completed", null, null);
            }
            return new CommittedExport(true, "pending", null,
                    "Wait for EDT export and re-read the saved source. The model change is already committed.");
        } catch (RuntimeException error) {
            return new CommittedExport(true, "failed", error.getMessage(),
                    "Re-read the committed model and retry only the source export in EDT.");
        }
    }

    public record CommittedExport(boolean modelCommitted, String state, String error, String nextAction) { }

    private <T> T executeRead(IProject project, ReadTransactionTask<T> task) {
        IBmModelManager modelManager = gateway.getBmModelManager();
        try {
            return modelManager.executeReadOnlyTask(project, task::execute);
        } catch (MetadataOperationException e) {
            throw e;
        } catch (RuntimeException e) {
            LOG.error(String.format("executeRead(project=%s) runtime failure: %s", //$NON-NLS-1$
                    project.getName(), e.getMessage()), e);
            throw new MetadataOperationException(
                    MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Metadata read transaction failed: " + e.getMessage(), true, e); //$NON-NLS-1$
        }
    }

    @FunctionalInterface
    private interface PlatformTransactionTask<T> {
        T execute(IBmPlatformTransaction transaction);
    }

    @FunctionalInterface
    private interface ReadTransactionTask<T> {
        T execute(IBmTransaction transaction);
    }

    private void removeTopLevelObjectLinks(Configuration configuration, MetadataKind kind, String name) {
        removeByName(configuration.getContent(), name);
        switch (kind) {
            case CATALOG -> removeByName(configuration.getCatalogs(), name);
            case DOCUMENT -> removeByName(configuration.getDocuments(), name);
            case INFORMATION_REGISTER -> removeByName(configuration.getInformationRegisters(), name);
            case ACCUMULATION_REGISTER -> removeByName(configuration.getAccumulationRegisters(), name);
            case ACCOUNTING_REGISTER -> removeByName(configuration.getAccountingRegisters(), name);
            case CALCULATION_REGISTER -> removeByName(configuration.getCalculationRegisters(), name);
            case COMMON_MODULE -> removeByName(configuration.getCommonModules(), name);
            case COMMON_ATTRIBUTE -> removeByName(configuration.getCommonAttributes(), name);
            case ENUM -> removeByName(configuration.getEnums(), name);
            case REPORT -> removeByName(configuration.getReports(), name);
            case DATA_PROCESSOR -> removeByName(configuration.getDataProcessors(), name);
            case CONSTANT -> removeByName(configuration.getConstants(), name);
            case COMMAND_GROUP -> removeByName(configuration.getCommandGroups(), name);
            case INTERFACE -> removeByName(configuration.getInterfaces(), name);
            case LANGUAGE -> removeByName(configuration.getLanguages(), name);
            case STYLE -> removeByName(configuration.getStyles(), name);
            case STYLE_ITEM -> removeByName(configuration.getStyleItems(), name);
            case PALETTE_COLOR -> removeByName(configuration.getPaletteColors(), name);
            case SESSION_PARAMETER -> removeByName(configuration.getSessionParameters(), name);
            case SETTINGS_STORAGE -> removeByName(configuration.getSettingsStorages(), name);
            case XDTO_PACKAGE -> removeByName(configuration.getXDTOPackages(), name);
            case WS_REFERENCE -> removeByName(configuration.getWsReferences(), name);
            case ROLE -> removeByName(configuration.getRoles(), name);
            case SUBSYSTEM -> removeByName(configuration.getSubsystems(), name);
            case EXCHANGE_PLAN -> removeByName(configuration.getExchangePlans(), name);
            case CHART_OF_ACCOUNTS -> removeByName(configuration.getChartsOfAccounts(), name);
            case CHART_OF_CHARACTERISTIC_TYPES -> removeByName(configuration.getChartsOfCharacteristicTypes(), name);
            case CHART_OF_CALCULATION_TYPES -> removeByName(configuration.getChartsOfCalculationTypes(), name);
            case BUSINESS_PROCESS -> removeByName(configuration.getBusinessProcesses(), name);
            case TASK -> removeByName(configuration.getTasks(), name);
            case COMMON_FORM -> removeByName(configuration.getCommonForms(), name);
            case COMMON_COMMAND -> removeByName(configuration.getCommonCommands(), name);
            case COMMON_TEMPLATE -> removeByName(configuration.getCommonTemplates(), name);
            case COMMON_PICTURE -> removeByName(configuration.getCommonPictures(), name);
            case SCHEDULED_JOB -> removeByName(configuration.getScheduledJobs(), name);
            case FILTER_CRITERION -> removeByName(configuration.getFilterCriteria(), name);
            case DEFINED_TYPE -> removeByName(configuration.getDefinedTypes(), name);
            case SEQUENCE -> removeByName(configuration.getSequences(), name);
            case DOCUMENT_JOURNAL -> removeByName(configuration.getDocumentJournals(), name);
            case DOCUMENT_NUMERATOR -> removeByName(configuration.getDocumentNumerators(), name);
            case EVENT_SUBSCRIPTION -> removeByName(configuration.getEventSubscriptions(), name);
            case FUNCTIONAL_OPTION -> removeByName(configuration.getFunctionalOptions(), name);
            case FUNCTIONAL_OPTIONS_PARAMETER -> removeByName(configuration.getFunctionalOptionsParameters(), name);
            case WEB_SERVICE -> removeByName(configuration.getWebServices(), name);
            case HTTP_SERVICE -> removeByName(configuration.getHttpServices(), name);
            case EXTERNAL_DATA_SOURCE -> removeByName(configuration.getExternalDataSources(), name);
            case INTEGRATION_SERVICE -> removeByName(configuration.getIntegrationServices(), name);
            case BOT -> removeByName(configuration.getBots(), name);
            case WEB_SOCKET_CLIENT -> removeByName(configuration.getWebSocketClients(), name);
        }
    }

    private void removeByName(List<? extends MdObject> objects, String name) {
        if (objects == null || name == null || name.isBlank()) {
            return;
        }
        @SuppressWarnings("unchecked")
        List<MdObject> mutable = (List<MdObject>) objects;
        mutable.removeIf(existing -> existing != null && name.equalsIgnoreCase(existing.getName()));
    }

    private static final class FormAttributeRecipeStats {
        private int created;
        private int updated;
        private int removed;

        int created() {
            return created;
        }

        int updated() {
            return updated;
        }

        int removed() {
            return removed;
        }
    }

    private record FormAttributePatch(Map<String, Object> patch, Object typeValue, List<Map<String, Object>> columns) {
    }

    private record FormPersistence(Long adoptedFormId, List<String> contentTargets) {
    }

    private record FormLayoutChanges(List<String> summaries, FormPersistence persistence) {
    }

    private record FormRecipeApplyResult(
            FormAttributeRecipeStats stats, List<String> layoutSummaries, FormPersistence persistence) {
    }

    private record ModuleTarget(
            String className,
            String resourcePath,
            String topKind,
            String topName,
            String nestedModuleName
    ) {
    }

    private record FormArtifactPaths(
            String formAbsolutePath,
            String moduleAbsolutePath,
            String diagnostics
    ) {
    }
}
