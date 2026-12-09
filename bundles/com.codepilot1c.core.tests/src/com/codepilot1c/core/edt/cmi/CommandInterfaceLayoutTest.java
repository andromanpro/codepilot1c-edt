package com.codepilot1c.core.edt.cmi;

import static org.junit.Assert.*;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.common.util.URI;
import com._1c.g5.v8.dt.cmi.model.CmiFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com.codepilot1c.core.edt.metadata.MetadataOperationException;
import com.codepilot1c.core.edt.validation.MetadataRequestValidationService;

public class CommandInterfaceLayoutTest {

    @Test
    public void supportOverrideRequiresItsOwnExactValidationToken() {
        var validation = new MetadataRequestValidationService();
        var operation = Map.<String, Object>of("op", "delete");
        var approved = validation.normalizeMutateCommandInterfacePayload(
                "Example", "Subsystem.Probe", List.of(operation), "0".repeat(64), false);
        var changed = validation.normalizeMutateCommandInterfacePayload(
                "Example", "Subsystem.Probe", List.of(operation), "0".repeat(64), true);
        var tokens = new com.codepilot1c.core.edt.validation.ValidationTokenStore();
        var type = com.codepilot1c.core.edt.validation.ValidationOperation.MUTATE_COMMAND_INTERFACE;
        String token = tokens.issueToken(type, "Example", approved).token();
        assertThrows(com.codepilot1c.core.edt.metadata.MetadataOperationException.class,
                () -> tokens.consumeToken(token, type, "Example", changed));
        assertEquals(approved, tokens.consumeToken(token, type, "Example", approved));
    }

    @Test public void commonCommandUsesItsOwnAddressInReadbackAndPatch() {
        var common = MdClassFactory.eINSTANCE.createCommonCommand();
        common.setName("Print");
        assertEquals("CommonCommand.Print",
                CommandInterfaceFragments.describeCommand(common, item -> "CommonCommand.Print"));
        assertEquals(Map.of("op", "set_visibility", "command", "CommonCommand.Print", "visible", true),
                CommandInterfaceLayout.normalize(Map.of("op", "set_visibility",
                        "command", "CommonCommand.Print.Command.Print", "visible", true)));
        assertThrows(MetadataOperationException.class, () -> CommandInterfaceLayout.normalize(Map.of(
                "op", "place_commands", "group", "CommandGroup.Print", "commands",
                List.of("CommonCommand.Print", "CommonCommand.Print.Command.Print"))));
    }

    @Test public void malformedBatchIsNotSilentlyShortened() {
        var valid = Map.<String,Object>of("op", "prune_orphans");
        assertThrows(MetadataOperationException.class,
                () -> CommandInterfaceLayout.parseOperations(List.of(valid, "invalid")));
        assertEquals(List.of(valid), CommandInterfaceLayout.parseOperations(List.of(valid)));
    }

    @Test public void normalizationRetainsTheExactVisibilityPayload() {
        var input = Map.<String,Object>of("op", "set_visibility", "command", "Catalog.Example.StandardCommand.List", "visible", false);
        assertEquals(input, CommandInterfaceLayout.normalize(input));
        var payload = new MetadataRequestValidationService().normalizeMutateCommandInterfacePayload("Example", "Subsystem.Example", List.of(input), "0".repeat(64));
        assertEquals(List.of(input), payload.get("operations"));
        assertNotEquals(payload, new MetadataRequestValidationService().normalizeMutateCommandInterfacePayload("Example", "Subsystem.Example",
                List.of(Map.of("op", "set_visibility", "command", "Catalog.Other.StandardCommand.List", "visible", false)), "0".repeat(64)));
    }
    @Test public void normalizationPreservesCommandOrderAndDistinguishesGroups() {
        var patch = Map.<String,Object>of("op", "place_commands", "group", "CommandGroup.Knowledge", "commands", List.of("Catalog.Book.StandardCommand.List", "Catalog.Chunk.StandardCommand.List"));
        assertEquals(patch, CommandInterfaceLayout.normalize(patch));
        assertNotEquals(patch, CommandInterfaceLayout.normalize(Map.of("op", "place_commands", "group", "CommandGroup.Other", "commands", patch.get("commands"))));
    }
    @Test public void malformedAndDuplicateArgumentsAreRefused() {
        for (var patch : List.of(
                Map.<String,Object>of("op", "set_visibility", "command", "X", "visible", "false"),
                Map.<String,Object>of("op", "set_visibility", "command", "X", "visible", true, "role", "Admin"),
                Map.<String,Object>of("op", "place_commands", "group", "CommandGroup.G", "commands", List.of("X", "X")),
                Map.<String,Object>of("op", "order_commands", "group", "CommandGroup.G", "commands", List.of()),
                Map.<String,Object>of("op", "place_commands", "group", "StandardCommandGroup.NavigationPanelOrdinary", "commands", List.of("X")))) {
            assertThrows(MetadataOperationException.class, () -> CommandInterfaceLayout.normalize(patch));
        }
    }
    @Test public void visibilityUpdatesInPlaceAndPreservesUnrelatedPlatformEntry() {
        var cmi = CmiFactory.eINSTANCE.createCommandInterface();
        var command = MdClassFactory.eINSTANCE.createStandardCommand(); command.setName("List");
        var platform = MdClassFactory.eINSTANCE.createStandardCommand();
        ((InternalEObject) platform).eSetProxyURI(URI.createURI("0:11111111-1111-1111-1111-111111111111"));
        CommandInterfaceLayout.setVisibility(cmi, platform, false);
        var untouched = cmi.getCommandsVisibility().getVisibilityFragments().get(0);
        CommandInterfaceLayout.setVisibility(cmi, command, true);
        var existing = cmi.getCommandsVisibility().getVisibilityFragments().get(1);
        var existingFlag = existing.getVisible();
        var roleOverride = MdClassFactory.eINSTANCE.createForRoleType();
        existingFlag.getFor().add(roleOverride);
        CommandInterfaceLayout.setVisibility(cmi, command, false);
        assertEquals(2, cmi.getCommandsVisibility().getVisibilityFragments().size());
        assertSame(untouched, cmi.getCommandsVisibility().getVisibilityFragments().get(0));
        assertSame(existingFlag, existing.getVisible());
        assertEquals(List.of(roleOverride), existing.getVisible().getFor());
        assertFalse(existing.getVisible().isCommon());
        assertFalse(untouched.getVisible().isCommon());
    }
    @Test public void rolePatchPreservesTheCommonFlagAndAnotherRole() {
        var cmi = CmiFactory.eINSTANCE.createCommandInterface();
        var command = MdClassFactory.eINSTANCE.createCommonCommand();
        command.setName("Print");
        var reader = MdClassFactory.eINSTANCE.createRole();
        reader.setName("Reader");
        var supervisor = MdClassFactory.eINSTANCE.createRole();
        supervisor.setName("Supervisor");

        CommandInterfaceLayout.setRoleVisibility(cmi, command, reader, false);
        var initial = CommandInterfaceFragments.visibility(cmi, item -> "CommonCommand.Print").get(0);
        assertTrue(initial.visible());
        assertEquals(List.of(new CommandInterfaceFragments.RoleOverride("Role.Reader", false)), initial.roleVisibility());

        CommandInterfaceLayout.setVisibility(cmi, command, false);
        CommandInterfaceLayout.setRoleVisibility(cmi, command, supervisor, true);
        CommandInterfaceLayout.setRoleVisibility(cmi, command, reader, true);
        var result = CommandInterfaceFragments.visibility(cmi, item -> "CommonCommand.Print").get(0);
        assertFalse(result.visible());
        assertEquals(List.of(new CommandInterfaceFragments.RoleOverride("Role.Reader", true),
                new CommandInterfaceFragments.RoleOverride("Role.Supervisor", true)), result.roleVisibility());
    }

    @Test public void schemaBindsTheExactRoleToThePreviewPayload() {
        var operation = Map.<String, Object>of("op", "set_role_visibility", "role", "Role.Reader",
                "command", "CommonCommand.Print", "visible", false);
        assertEquals(operation, CommandInterfaceLayout.normalize(operation));
        assertThrows(MetadataOperationException.class, () -> CommandInterfaceLayout.normalize(Map.of(
                "op", "set_role_visibility", "role", "Reader", "command", "CommonCommand.Print", "visible", false)));
        var validator = new MetadataRequestValidationService();
        var reader = validator.normalizeMutateCommandInterfacePayload("Fixture", "Configuration",
                List.of(operation), "0".repeat(64));
        var other = new java.util.LinkedHashMap<>(operation);
        other.put("role", "Role.Supervisor");
        assertNotEquals(reader, validator.normalizeMutateCommandInterfacePayload("Fixture", "Configuration",
                List.of(other), "0".repeat(64)));
    }

    @Test public void placementMovesOnlyRequestedCommandsAndRemovesTheirOldOrder() {
        var cmi = CmiFactory.eINSTANCE.createCommandInterface();
        var old = MdClassFactory.eINSTANCE.createCommandGroup();
        var destination = MdClassFactory.eINSTANCE.createCommandGroup();
        var first = MdClassFactory.eINSTANCE.createStandardCommand();
        var keep = MdClassFactory.eINSTANCE.createStandardCommand();
        CommandInterfaceLayout.place(cmi, old, List.of(first, keep));
        CommandInterfaceLayout.order(cmi, old, List.of(keep, first));
        CommandInterfaceLayout.place(cmi, destination, List.of(first));
        assertEquals(List.of(keep), cmi.getCommandsPlacement().getPlacementFragments().get(0).getCommands());
        assertEquals(List.of(first), cmi.getCommandsPlacement().getPlacementFragments().get(1).getCommands());
        assertEquals(List.of(keep), cmi.getCommandsOrder().getOrderFragments().get(0).getCommands());
        CommandInterfaceLayout.place(cmi, destination, List.of(first));
        assertEquals(2, cmi.getCommandsPlacement().getPlacementFragments().size());
        assertEquals(1, cmi.getCommandsPlacement().getPlacementFragments().get(1).getCommands().size());
    }
    @Test public void orderingPreservesUnspecifiedTailAndOtherGroups() {
        var cmi = CmiFactory.eINSTANCE.createCommandInterface();
        var group = MdClassFactory.eINSTANCE.createCommandGroup();
        var other = MdClassFactory.eINSTANCE.createCommandGroup();
        var a = MdClassFactory.eINSTANCE.createStandardCommand();
        var b = MdClassFactory.eINSTANCE.createStandardCommand();
        var c = MdClassFactory.eINSTANCE.createStandardCommand();
        CommandInterfaceLayout.order(cmi, group, List.of(a,b,c));
        CommandInterfaceLayout.order(cmi, other, List.of(c));
        CommandInterfaceLayout.order(cmi, group, List.of(b));
        assertEquals(List.of(b,a,c), cmi.getCommandsOrder().getOrderFragments().get(0).getCommands());
        assertEquals(List.of(c), cmi.getCommandsOrder().getOrderFragments().get(1).getCommands());
    }
}
