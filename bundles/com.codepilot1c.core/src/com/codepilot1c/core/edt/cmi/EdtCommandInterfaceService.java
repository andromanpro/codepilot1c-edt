package com.codepilot1c.core.edt.cmi;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashSet;
import java.util.function.Function;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.cmi.model.CommandInterface;
import com._1c.g5.v8.dt.cmi.model.CmiFactory;
import com._1c.g5.v8.dt.cmi.model.util.CmiModelUtil;
import com._1c.g5.v8.dt.metadata.mdclass.AbstractCommandInterface;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.Role;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import com._1c.g5.v8.dt.metadata.mdclass.StandardCommandSource;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.mcore.Command;
import com._1c.g5.v8.dt.mcore.CommandGroup;
import com.codepilot1c.core.edt.BmObjectHelper;
import com.codepilot1c.core.edt.cmi.CommandInterfaceFragments.GroupEntry;
import com.codepilot1c.core.edt.cmi.CommandInterfaceFragments.VisibilityEntry;
import com.codepilot1c.core.edt.metadata.EdtMetadataGateway;
import com.codepilot1c.core.edt.metadata.EdtMetadataService;
import com.codepilot1c.core.edt.infobase.InfobasePaths;
import com.google.gson.Gson;
import com.codepilot1c.core.edt.metadata.MetadataConfigurationCollections;
import com.codepilot1c.core.edt.metadata.MetadataKind;
import com.codepilot1c.core.edt.metadata.MetadataOperationCode;
import com.codepilot1c.core.edt.metadata.MetadataOperationException;
import com.codepilot1c.core.edt.metadata.SupportLockGuard;
import com.codepilot1c.core.logging.VibeLogger;

/**
 * Reads and changes the command interface of a subsystem or of the configuration root
 * ({@code CommandInterface.cmi}) through the EDT model instead of the text file.
 *
 * <p>The command interface is a separate BM top object referenced by
 * {@link Subsystem#getCommandInterface()} / {@link Configuration#getCommandInterface()}, the same way
 * role rights hang off a role; a mutation therefore runs through
 * {@link EdtMetadataService#mutateTopObjectAndExport} (BM write transaction + export of that object)
 * and is re-read afterwards: the tool reports what the model holds after the commit, not what it
 * meant to do.</p>
 */
public class EdtCommandInterfaceService {

    public static final String TOOL_MUTATE = "mutate_command_interface"; //$NON-NLS-1$

    private static final VibeLogger.CategoryLogger LOG = VibeLogger.forClass(EdtCommandInterfaceService.class);

    private final EdtMetadataGateway gateway;
    private final EdtMetadataService metadataService;

    public EdtCommandInterfaceService() {
        this(new EdtMetadataGateway());
    }

    public EdtCommandInterfaceService(EdtMetadataGateway gateway) {
        this.gateway = gateway == null ? new EdtMetadataGateway() : gateway;
        this.metadataService = new EdtMetadataService(this.gateway);
    }

    // ---------------------------------------------------------------------------------------------
    // Read
    // ---------------------------------------------------------------------------------------------

    public Snapshot inspect(String projectName, String ownerFqn) {
        IProject project = requireProject(projectName);
        Owner owner = resolveOwner(project, ownerFqn);
        LOG.debug("inspect command interface project=%s owner=%s", projectName, owner.fqn()); //$NON-NLS-1$
        Boolean ownerShown = ownerInCommandInterface(owner);
        return executeRead(project, transaction -> {
            CommandInterface commandInterface = commandInterfaceOf(owner, transaction.toTransactionObject(owner.object()));
            if (commandInterface == null) {
                return new Snapshot(projectName, owner.fqn(), null, owner.cmiPath(), false, ownerShown, 0, 0, 0,
                        List.of(), List.of(), List.of(), null, availableCommands(transaction.toTransactionObject(owner.object())));
            }
            Function<EObject, String> ownerOf = EdtCommandInterfaceService::topFqnOf;
            List<VisibilityEntry> visibility = CommandInterfaceFragments.visibility(commandInterface, ownerOf);
            int missing = CommandInterfaceFragments.countMissingCommand(commandInterface);
            int platform = countState(visibility, CommandInterfaceFragments.STATE_PLATFORM_COMMAND);
            int unresolved = countState(visibility, CommandInterfaceFragments.STATE_UNRESOLVED_COMMAND);
            List<String> hints = new ArrayList<>();
            if (missing > 0) {
                hints.add("Записей видимости без команды: " + missing //$NON-NLS-1$
                        + ". Передайте operations=[{op: prune_orphans}] в inspect_command_interface для предпросмотра.");
            }
            if (Boolean.FALSE.equals(ownerShown)) {
                hints.add("Подсистема не выводится в командный интерфейс: этот интерфейс на экран не попадает." //$NON-NLS-1$
                        + " Удалить целиком: operations=[{op: delete}]."); //$NON-NLS-1$
            }
            if (platform > 0) {
                hints.add("Платформенных команд: " + platform //$NON-NLS-1$
                        + " (0:<uuid>, 100:<uuid>) - это не битые ссылки, их не удалять: запись скрывает команду платформы."); //$NON-NLS-1$
            }
            return new Snapshot(projectName, owner.fqn(), fqnOf(commandInterface), owner.cmiPath(), true, ownerShown,
                    missing, platform, unresolved, visibility,
                    CommandInterfaceFragments.placement(commandInterface, ownerOf),
                    CommandInterfaceFragments.order(commandInterface, ownerOf),
                    hints.isEmpty() ? null : String.join(" ", hints), //$NON-NLS-1$
                    availableCommands(transaction.toTransactionObject(owner.object())));
        });
    }

    // ---------------------------------------------------------------------------------------------
    // Mutate
    // ---------------------------------------------------------------------------------------------

    public Preview preview(String projectName, String ownerFqn, List<Map<String, Object>> operations) {
        IProject project = requireProject(projectName);
        Owner owner = resolveOwner(project, ownerFqn);
        List<Map<String, Object>> normalized = normalizeBatch(operations);
        return executeRead(project, tx -> {
            EObject txOwner = tx.toTransactionObject(owner.object());
            CommandInterface original = commandInterfaceOf(owner, txOwner);
            CommandInterface draft = original == null ? CmiFactory.eINSTANCE.createCommandInterface()
                    : EcoreUtil.copy(original);
            if (CommandInterfaceLayout.isLayout(normalized.get(0).get("op").toString())) {
                applyLayout(draft, resolveLayout(tx::getTopObjectByFqn, normalized));
            } else if (CommandInterfaceFragments.OP_DELETE.equals(normalized.get(0).get("op"))) {
                ensureDeletionAllowed(txOwner);
                draft = null;
            } else if (original != null) {
                CommandInterfaceFragments.pruneMissingCommand(draft);
            }
            var visibility = CommandInterfaceFragments.visibility(draft, EdtCommandInterfaceService::topFqnOf);
            var placement = CommandInterfaceFragments.placement(draft, EdtCommandInterfaceService::topFqnOf);
            var order = CommandInterfaceFragments.order(draft, EdtCommandInterfaceService::topFqnOf);
            if (CommandInterfaceLayout.isLayout(normalized.get(0).get("op").toString())) {
                verifyLayout(normalized, visibility, placement, order);
            }
            return new Preview(projectName, owner.fqn(), normalized,
                    revision(project, owner, txOwner, original, normalized), visibility, placement, order);
        });
    }

    private static List<Map<String, Object>> normalizeBatch(List<Map<String, Object>> operations) {
        if (operations == null || operations.isEmpty() || operations.size() > 100) {
            throw CommandInterfaceLayout.invalid("operations must contain from 1 to 100 entries");
        }
        List<Map<String, Object>> normalized = operations.stream().map(CommandInterfaceLayout::normalize).toList();
        if (normalized.size() > 1 && normalized.stream().anyMatch(op ->
                !CommandInterfaceLayout.isLayout(op.get("op").toString()))) {
            throw CommandInterfaceLayout.invalid("Use one separate operation for cleanup");
        }
        return normalized;
    }

    private static String revision(IProject project, Owner owner, EObject txOwner, CommandInterface cmi,
            List<Map<String, Object>> operations) {
        var describe = (Function<EObject, String>) EdtCommandInterfaceService::topFqnOf;
        return InfobasePaths.hash(new Gson().toJson(List.of(project.getFullPath().toString(),
                String.valueOf(project.getLocationURI()), owner.fqn(), fqnOf(txOwner) == null ? "" : fqnOf(txOwner),
                txOwner instanceof Subsystem subsystem && subsystem.isIncludeInCommandInterface(),
                cmi != null, CommandInterfaceFragments.visibility(cmi, describe),
                CommandInterfaceFragments.roleVisibility(cmi),
                CommandInterfaceFragments.placement(cmi, describe), CommandInterfaceFragments.order(cmi, describe),
                operations)));
    }

    private static void requireRevision(String expected, IProject project, Owner owner, EObject txOwner,
            List<Map<String, Object>> operations) {
        if (!revision(project, owner, txOwner, commandInterfaceOf(owner, txOwner), operations).equals(expected)) {
            throw CommandInterfaceLayout.invalid("STALE_COMMAND_INTERFACE_PREVIEW: inspect and preview again");
        }
    }

    public record Preview(String project, String ownerFqn, List<Map<String, Object>> operations,
            String previewSha256, List<VisibilityEntry> visibility, List<GroupEntry> placement,
            List<GroupEntry> order) {
    }

    public MutateResult mutate(String projectName, String ownerFqn, List<Map<String, Object>> operations,
            String expectedRevision, boolean allowSupportedObjectEdit) {
        List<Map<String, Object>> normalized = normalizeBatch(operations);
        List<String> names = normalized.stream().map(op -> op.get("op").toString()).toList();
        IProject project = requireProject(projectName);
        Owner owner = resolveOwner(project, ownerFqn);
        if (project.getLocation() != null) {
            // Antipattern #70 gate: the command interface of a vendor subsystem on support with the
            // lock must not be changed without explicit consent.
            SupportLockGuard.checkProjectPath(project,
                    project.getLocation().toFile().toPath().resolve(owner.mdoPath()),
                    allowSupportedObjectEdit, TOOL_MUTATE, owner.fqn());
        }

        executeRead(project, tx -> {
            requireRevision(expectedRevision, project, owner, tx.toTransactionObject(owner.object()), normalized);
            return null;
        });
        State before = readState(project, owner);
        boolean layout = names.stream().anyMatch(CommandInterfaceLayout::isLayout);
        if (layout) {
            if (!names.stream().allMatch(CommandInterfaceLayout::isLayout)) {
                throw CommandInterfaceLayout.invalid("Layout and destructive cleanup operations must use separate batches");
            }
            return mutateLayout(projectName, owner, before, normalized, expectedRevision);
        }
        boolean onlyDelete = names.stream().allMatch(CommandInterfaceFragments.OP_DELETE::equals);
        if (!before.exists() && !onlyDelete) {
            throw new MetadataOperationException(MetadataOperationCode.METADATA_NOT_FOUND,
                    "Command interface not found for " + owner.fqn(), false); //$NON-NLS-1$
        }
        List<String> details = new ArrayList<>();
        int removed = 0;
        boolean deleted = false;
        for (String name : names) {
            State current = readState(project, owner);
            if (CommandInterfaceFragments.OP_DELETE.equals(name)) {
                deleted |= deleteInterface(project, projectName, owner, current, details, normalized, expectedRevision);
                continue;
            }
            if (!current.exists()) {
                details.add("prune_orphans: командного интерфейса уже нет, чистить нечего"); //$NON-NLS-1$
                continue;
            }
            if (current.missingCommand() == 0) {
                details.add("prune_orphans: записей видимости без команды нет, модель не менялась"); //$NON-NLS-1$
                continue;
            }
            int[] counter = new int[1];
            String exportFqn = current.commandInterfaceFqn() == null || current.commandInterfaceFqn().isBlank()
                    ? owner.fqn() : current.commandInterfaceFqn();
            metadataService.mutateTopObjectAndExport(projectName, exportFqn, transaction -> {
                EObject txOwner = transaction.toTransactionObject(owner.object());
                requireRevision(expectedRevision, project, owner, txOwner, normalized);
                CommandInterface commandInterface = commandInterfaceOf(owner, txOwner);
                if (commandInterface == null) {
                    throw new MetadataOperationException(MetadataOperationCode.METADATA_NOT_FOUND,
                            "Command interface disappeared during the transaction: " + owner.fqn(), false); //$NON-NLS-1$
                }
                counter[0] = CommandInterfaceFragments.pruneMissingCommand(commandInterface);
            });
            removed += counter[0];
            details.add("prune_orphans: удалено записей видимости без команды: " + counter[0]); //$NON-NLS-1$
        }

        State after = readState(project, owner);
        if (after.missingCommand() != 0) {
            throw new MetadataOperationException(MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Post-verify failed for " + owner.fqn() + ": entries without command still in the model: " //$NON-NLS-1$ //$NON-NLS-2$
                            + after.missingCommand(), true);
        }
        LOG.info("mutate command interface owner=%s removed=%d before=%d after=%d deleted=%s", owner.fqn(), //$NON-NLS-1$
                Integer.valueOf(removed), Integer.valueOf(before.missingCommand()),
                Integer.valueOf(after.missingCommand()), Boolean.valueOf(deleted));
        return new MutateResult(projectName, owner.fqn(), before.commandInterfaceFqn(), owner.cmiPath(),
                before.missingCommand(), removed, after.missingCommand(), deleted, after.exists(), details);
    }

    private MutateResult mutateLayout(String projectName, Owner owner, State before,
            List<Map<String, Object>> normalized, String expectedRevision) {
        String exportFqn = before.commandInterfaceFqn() == null || before.commandInterfaceFqn().isBlank()
                ? gateway.getTopObjectFqnGenerator().generateExternalPropertyFqn(owner.object(),
                        owner.feature())
                : before.commandInterfaceFqn();
        if (exportFqn == null || exportFqn.isBlank()) {
            throw CommandInterfaceLayout.invalid("Cannot generate the native command interface external FQN");
        }
        IProject project = requireProject(projectName);
        var namespace = gateway.getBmModelManager().getBmNamespace(project);
        metadataService.mutateTopObjectAndExport(projectName, exportFqn, transaction -> {
            Function<String, Object> lookup = fqn -> transaction.getTopObjectByFqn(namespace, fqn);
            List<ResolvedLayout> resolved = resolveLayout(lookup, normalized);
            EObject txOwner = transaction.toTransactionObject(owner.object());
            requireRevision(expectedRevision, project, owner, txOwner, normalized);
            CommandInterface cmi = commandInterfaceOf(owner, txOwner);
            // EDT returns a typed proxy even when no CommandInterface.cmi exists yet. The native
            // BasicCICustomizationTask/CmiModelUtil path attaches a real external top object first.
            if (cmi == null || cmi.eIsProxy()) {
                Object existing = lookup.apply(exportFqn);
                if (existing instanceof CommandInterface attached && !attached.eIsProxy()
                        && attached instanceof IBmObject bm && !bm.bmIsTransient() && bm.bmGetEngine() != null) {
                    cmi = attached;
                } else {
                    cmi = CmiModelUtil.createCommandInterface(transaction.getNamespaceBoundTransaction(namespace), exportFqn);
                    if (cmi == null || cmi.eIsProxy()) {
                        throw CommandInterfaceLayout.invalid("EDT failed to attach the command interface");
                    }
                }
                txOwner.eSet(owner.feature(), cmi);
            } else {
                cmi = transaction.toTransactionObject(cmi);
            }
            applyLayout(cmi, resolved);
            verifyLayout(normalized,
                    CommandInterfaceFragments.visibility(cmi, EdtCommandInterfaceService::topFqnOf),
                    CommandInterfaceFragments.placement(cmi, EdtCommandInterfaceService::topFqnOf),
                    CommandInterfaceFragments.order(cmi, EdtCommandInterfaceService::topFqnOf));
        });
        State after = readState(requireProject(projectName), owner);
        if (!after.exists() || before.missingCommand() != after.missingCommand()
                || !project.getFile(owner.cmiPath()).exists()) {
            throw new MetadataOperationException(MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Layout post-verification failed", true);
        }
        Snapshot saved = inspect(projectName, owner.fqn());
        verifyLayout(normalized, saved.visibility(), saved.placement(), saved.order());
        return new MutateResult(projectName, owner.fqn(), after.commandInterfaceFqn(), owner.cmiPath(),
                before.missingCommand(), 0, after.missingCommand(), false, after.exists(),
                normalized.stream().map(operation -> operation.get("op").toString()).toList());
    }

    private List<ResolvedLayout> resolveLayout(Function<String, Object> lookup,
            List<Map<String, Object>> normalized) {
        List<ResolvedLayout> resolved = new ArrayList<>();
        for (Map<String, Object> operation : normalized) {
            String op = (String) operation.get("op");
            if ("set_visibility".equals(op) || "set_role_visibility".equals(op)) {
                Role role = null;
                if ("set_role_visibility".equals(op)) {
                    String address = (String) operation.get("role");
                    if (!(lookup.apply(address) instanceof Role found) || found.eIsProxy()
                            || !address.equals(CommandInterfaceFragments.roleAddress(found))) {
                        throw CommandInterfaceLayout.invalid("Role not found: " + address);
                    }
                    role = found;
                }
                resolved.add(new ResolvedLayout(op, null,
                        List.of(resolveCommand(lookup, (String) operation.get("command"))),
                        (Boolean) operation.get("visible"), role));
            } else {
                Object object = lookup.apply((String) operation.get("group"));
                if (!(object instanceof com._1c.g5.v8.dt.metadata.mdclass.CommandGroup group) || group.eIsProxy()) {
                    throw CommandInterfaceLayout.invalid("Command group not found: " + operation.get("group"));
                }
                List<Command> commands = new ArrayList<>();
                for (Object fqn : (List<?>) operation.get("commands")) {
                    commands.add(resolveCommand(lookup, (String) fqn));
                }
                resolved.add(new ResolvedLayout(op, group, commands, null, null));
            }
        }
        return resolved;
    }

    private static void applyLayout(CommandInterface cmi, List<ResolvedLayout> resolved) {
        for (ResolvedLayout patch : resolved) {
            switch (patch.op()) {
                case "set_visibility" -> CommandInterfaceLayout.setVisibility(cmi, patch.commands().get(0), patch.visible());
                case "set_role_visibility" -> CommandInterfaceLayout.setRoleVisibility(
                        cmi, patch.commands().get(0), patch.role(), patch.visible());
                case "place_commands" -> CommandInterfaceLayout.place(cmi, patch.group(), patch.commands());
                case "order_commands" -> CommandInterfaceLayout.order(cmi, patch.group(), patch.commands());
                default -> throw CommandInterfaceLayout.invalid("Unsupported layout operation: " + patch.op());
            }
        }
    }

    private static void verifyLayout(List<Map<String, Object>> operations, List<VisibilityEntry> visibility,
            List<GroupEntry> placement, List<GroupEntry> order) {
        for (Map<String, Object> operation : operations) {
            String op = (String) operation.get("op");
            boolean verified;
            if ("set_visibility".equals(op)) {
                verified = visibility.stream().anyMatch(entry -> operation.get("command").equals(entry.command())
                        && operation.get("visible").equals(entry.visible()));
            } else if ("set_role_visibility".equals(op)) {
                var entries = visibility.stream().filter(entry -> operation.get("command").equals(entry.command()))
                        .toList();
                verified = !entries.isEmpty() && entries.stream().allMatch(entry -> {
                    var overrides = entry.roleVisibility().stream()
                            .filter(override -> operation.get("role").equals(override.role())).toList();
                    return !overrides.isEmpty() && overrides.stream()
                            .allMatch(override -> operation.get("visible").equals(override.visible()));
                });
            } else {
                List<?> commands = (List<?>) operation.get("commands");
                List<GroupEntry> entries = "place_commands".equals(op) ? placement : order;
                verified = entries.stream().anyMatch(entry -> operation.get("group").equals(entry.group())
                        && ("place_commands".equals(op) ? entry.commands().containsAll(commands)
                                : entry.commands().size() >= commands.size()
                                        && entry.commands().subList(0, commands.size()).equals(commands)));
            }
            if (!verified) {
                throw new MetadataOperationException(MetadataOperationCode.EDT_TRANSACTION_FAILED,
                        "Command interface layout was not persisted: " + operation, true);
            }
        }
    }

    private Command resolveCommand(Function<String, Object> lookup, String fqn) {
        String marker = ".StandardCommand.";
        int position = fqn.indexOf(marker);
        if (position > 0) {
            Object object = lookup.apply(fqn.substring(0, position));
            if (object instanceof StandardCommandSource source) {
                String name = fqn.substring(position + marker.length());
                for (var command : source.getStandardCommands()) {
                    if (name.equals(command.getName()) && !command.eIsProxy()) {
                        return command;
                    }
                }
            }
        } else {
            Object direct = lookup.apply(fqn);
            if (direct instanceof Command command && !command.eIsProxy()) {
                return command;
            }
            position = fqn.indexOf(".Command.");
            if (position > 0) {
                Object parent = lookup.apply(fqn.substring(0, position));
                if (parent instanceof MdObject md) {
                    MdObject child = findChildCommand(md, fqn.substring(position + 9));
                    if (child instanceof Command command && !command.eIsProxy()) {
                        return command;
                    }
                }
            }
        }
        throw CommandInterfaceLayout.invalid("Command not found in EDT model: " + fqn);
    }

    private static MdObject findChildCommand(MdObject owner, String name) {
        for (var child = owner.eContents().iterator(); child.hasNext();) {
            if (child.next() instanceof MdObject md && name.equals(md.getName()) && md instanceof Command) {
                return md;
            }
        }
        return null;
    }

    private List<String> availableCommands(EObject owner) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        if (owner instanceof Subsystem subsystem) {
            for (MdObject md : subsystem.getContent()) {
                if (md instanceof StandardCommandSource source) {
                    for (var command : source.getStandardCommands()) {
                        result.add(CommandInterfaceFragments.describeCommand(command, EdtCommandInterfaceService::topFqnOf));
                    }
                } else if (md instanceof Command command) {
                    result.add(CommandInterfaceFragments.describeCommand(command, EdtCommandInterfaceService::topFqnOf));
                }
            }
        }
        return List.copyOf(result);
    }

    private record ResolvedLayout(String op, CommandGroup group, List<Command> commands, Boolean visible,
            Role role) { }

    /**
     * Deletes the whole command interface object of a subsystem that is not shown in the command
     * interface ({@code includeInCommandInterface=false}): such an interface never reaches the screen, so
     * removing it cannot change navigation. A shown subsystem and the configuration root are refused -
     * there the deletion would reset the section navigation. Idempotent: no object - nothing to do.
     */
    private static void ensureDeletionAllowed(EObject owner) {
        if (!(owner instanceof Subsystem subsystem) || subsystem.isIncludeInCommandInterface()) {
            throw CommandInterfaceLayout.invalid("delete only supports a subsystem excluded from the command interface");
        }
    }

    private boolean deleteInterface(IProject project, String projectName, Owner owner, State current,
            List<String> details, List<Map<String, Object>> operations, String expectedRevision) {
        ensureDeletionAllowed(owner.object());
        IFile file = project.getFile(owner.cmiPath());
        if (!current.exists()) {
            if (file.exists()) {
                throw CommandInterfaceLayout.invalid("Command interface file exists without its model object");
            }
            details.add("Command interface is already absent");
            return false;
        }
        metadataService.mutateTopObjectAndExport(projectName, owner.fqn(), transaction -> {
            EObject txOwner = transaction.toTransactionObject(owner.object());
            requireRevision(expectedRevision, project, owner, txOwner, operations);
            ensureDeletionAllowed(txOwner);
            CommandInterface commandInterface = commandInterfaceOf(owner, txOwner);
            if (commandInterface == null) {
                return;
            }
            // reference first, then the top object: a detached object must not stay referenced
            ((Subsystem) txOwner).setCommandInterface(null);
            if (commandInterface instanceof IBmObject bmObject) {
                transaction.detachTopObject(bmObject);
            }
        });
        if (readState(project, owner).exists()) {
            throw new MetadataOperationException(MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Post-verify failed for " + owner.fqn() + ": command interface still in the model after delete", true); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (file.exists()) {
            throw new MetadataOperationException(MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Post-verify failed: file still on disk after delete: " + owner.cmiPath(), true); //$NON-NLS-1$
        }
        details.add("delete: командный интерфейс удален из модели, файл " + owner.cmiPath() + " удален"); //$NON-NLS-1$ //$NON-NLS-2$
        return true;
    }

    private static Boolean ownerInCommandInterface(Owner owner) {
        if (owner.object() instanceof Subsystem subsystem) {
            try {
                return Boolean.valueOf(subsystem.isIncludeInCommandInterface());
            } catch (RuntimeException e) {
                return null;
            }
        }
        return owner.object() instanceof Configuration ? Boolean.TRUE : null;
    }

    private static int countState(List<VisibilityEntry> entries, String state) {
        int count = 0;
        for (VisibilityEntry entry : entries) {
            if (state.equals(entry.state())) {
                count++;
            }
        }
        return count;
    }

    // ---------------------------------------------------------------------------------------------
    // Resolution
    // ---------------------------------------------------------------------------------------------

    private Owner resolveOwner(IProject project, String ownerFqn) {
        String normalized = CommandInterfaceFragments.normalizeOwnerFqn(ownerFqn);
        Configuration configuration = gateway.getConfigurationProvider().getConfiguration(project);
        if (configuration == null) {
            throw new MetadataOperationException(MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                    "Configuration unavailable for project: " + project.getName(), false); //$NON-NLS-1$
        }
        if (CommandInterfaceFragments.MAIN_SECTION.equals(normalized)) {
            return new Owner(configuration, normalized, "src/Configuration/Configuration.mdo",
                    "src/Configuration/MainSectionCommandInterface.cmi");
        }
        if (CommandInterfaceFragments.CONFIGURATION.equals(normalized)) {
            return new Owner(configuration, CommandInterfaceFragments.CONFIGURATION,
                    "src/Configuration/Configuration.mdo", "src/Configuration/CommandInterface.cmi"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        String[] parts = normalized.split("\\."); //$NON-NLS-1$
        MdObject current = null;
        for (MdObject candidate : MetadataConfigurationCollections.topLevelForKind(configuration, MetadataKind.SUBSYSTEM)) {
            if (candidate != null && parts[1].equalsIgnoreCase(candidate.getName())) {
                current = candidate;
                break;
            }
        }
        if (current == null) {
            // An adopted top-level subsystem can be listed only in the extension configuration's content.
            current = configuration.getContent().stream()
                    .filter(candidate -> candidate instanceof Subsystem && !candidate.eIsProxy())
                    .filter(candidate -> parts[1].equalsIgnoreCase(candidate.getName()))
                    .findFirst().orElse(null);
        }
        StringBuilder fqn = new StringBuilder();
        StringBuilder folder = new StringBuilder("src/Subsystems/"); //$NON-NLS-1$
        if (current != null) {
            fqn.append(CommandInterfaceFragments.SUBSYSTEM).append('.').append(current.getName());
            folder.append(current.getName());
        }
        for (int i = 2; current != null && i + 1 < parts.length; i += 2) {
            // Subsystem.subsystems is a non-containment reference in the EDT model; the shared
            // resolver of the write path knows that (a containment-only walk would miss the child).
            String name = parts[i + 1];
            current = MetadataConfigurationCollections.findNestedSubsystem(current, "subsystem", name);
            if (current != null) {
                fqn.append('.').append(CommandInterfaceFragments.SUBSYSTEM).append('.').append(current.getName());
                folder.append("/Subsystems/").append(current.getName()); //$NON-NLS-1$
            }
        }
        if (!(current instanceof Subsystem subsystem)) {
            throw new MetadataOperationException(MetadataOperationCode.METADATA_NOT_FOUND,
                    "Subsystem not found: " + normalized, false); //$NON-NLS-1$
        }
        return new Owner(subsystem, fqn.toString(),
                folder + "/" + subsystem.getName() + ".mdo", //$NON-NLS-1$ //$NON-NLS-2$
                folder + "/CommandInterface.cmi"); //$NON-NLS-1$
    }

    private static CommandInterface commandInterfaceOf(Owner target, EObject owner) {
        AbstractCommandInterface commandInterface = null;
        if (owner instanceof Subsystem subsystem) {
            commandInterface = subsystem.getCommandInterface();
        } else if (owner instanceof Configuration configuration) {
            commandInterface = CommandInterfaceFragments.MAIN_SECTION.equals(target.fqn())
                    ? configuration.getMainSectionCommandInterface() : configuration.getCommandInterface();
        }
        return commandInterface instanceof CommandInterface result && !result.eIsProxy()
                && result instanceof IBmObject bm && !bm.bmIsTransient() && bm.bmGetEngine() != null
                ? result : null;
    }

    private State readState(IProject project, Owner owner) {
        return executeRead(project, transaction -> {
            CommandInterface commandInterface = commandInterfaceOf(owner, transaction.toTransactionObject(owner.object()));
            if (commandInterface == null) {
                return new State(false, null, 0);
            }
            return new State(true, fqnOf(commandInterface),
                    CommandInterfaceFragments.countMissingCommand(commandInterface));
        });
    }

    private <T> T executeRead(IProject project, ReadTransactionTask<T> task) {
        try {
            return gateway.getBmModelManager().executeReadOnlyTask(project, task::execute);
        } catch (MetadataOperationException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new MetadataOperationException(MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Command interface read failed: " + e.getMessage(), true, e); //$NON-NLS-1$
        }
    }

    private static String fqnOf(EObject object) {
        if (object instanceof IBmObject bmObject) {
            try {
                return bmObject.bmGetFqn();
            } catch (RuntimeException e) {
                return null;
            }
        }
        return null;
    }

    private static String topFqnOf(EObject object) {
        return object instanceof IBmObject bmObject ? BmObjectHelper.safeTopFqn(bmObject) : null;
    }

    private IProject requireProject(String projectName) {
        if (projectName == null || projectName.isBlank()) {
            throw new MetadataOperationException(MetadataOperationCode.PROJECT_NOT_FOUND,
                    "project is required", false); //$NON-NLS-1$
        }
        IProject project = gateway.resolveProject(projectName);
        if (project == null || !project.isAccessible()) {
            throw new MetadataOperationException(MetadataOperationCode.PROJECT_NOT_FOUND,
                    "Project not found: " + projectName, false); //$NON-NLS-1$
        }
        return project;
    }

    @FunctionalInterface
    private interface ReadTransactionTask<T> {
        T execute(IBmTransaction transaction);
    }

    private record Owner(EObject object, String fqn, String mdoPath, String cmiPath) {
        EReference feature() {
            if (object instanceof Subsystem) {
                return MdClassPackage.Literals.SUBSYSTEM__COMMAND_INTERFACE;
            }
            return CommandInterfaceFragments.MAIN_SECTION.equals(fqn)
                    ? MdClassPackage.Literals.CONFIGURATION__MAIN_SECTION_COMMAND_INTERFACE
                    : MdClassPackage.Literals.CONFIGURATION__COMMAND_INTERFACE;
        }
    }

    private record State(boolean exists, String commandInterfaceFqn, int missingCommand) {
    }

    /** What {@code inspect_command_interface} returns; {@code file} is the expected workspace location. */
    public record Snapshot(String project, String ownerFqn, String commandInterfaceFqn, String file, boolean exists,
            Boolean ownerInCommandInterface, int entriesWithoutCommand, int platformCommands, int unresolvedCommands,
            List<VisibilityEntry> visibility, List<GroupEntry> placement, List<GroupEntry> order, String hint,
            List<String> availableCommands) {
    }

    public record MutateResult(String project, String ownerFqn, String commandInterfaceFqn, String file,
            int entriesWithoutCommandBefore, int removed, int entriesWithoutCommandAfter, boolean deleted,
            boolean existsAfter, List<String> details) {
    }
}
