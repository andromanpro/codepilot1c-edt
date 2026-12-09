package com.codepilot1c.core.edt.extension;

import static org.junit.Assert.*;
import java.util.List;
import org.junit.Test;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.codepilot1c.core.edt.metadata.MetadataOperationException;

public class AdoptionLinkAuditTest {
    @Test
    public void retryFillsOnlyTheMissingTypedReferenceAndCanBeRepeated() {
        var factory = MdClassFactory.eINSTANCE;
        var root = factory.createConfiguration();
        var command = factory.createCommonCommand();
        var group = factory.createCommandGroup();
        var subsystem = factory.createSubsystem();
        for (MdObject object : List.of(command, group, subsystem)) {
            assertThrows(MetadataOperationException.class,
                    () -> EdtExtensionService.completeCommandInterfaceLink(root, object));
            root.getContent().add(object);
            assertTrue(EdtExtensionService.needsCommandInterfaceLink(root, object));
            EdtExtensionService.completeCommandInterfaceLink(root, object);
            assertFalse(EdtExtensionService.needsCommandInterfaceLink(root, object));
            EdtExtensionService.completeCommandInterfaceLink(root, object);
        }
        assertEquals(List.of(command), root.getCommonCommands());
        assertEquals(List.of(group), root.getCommandGroups());
        assertEquals(List.of(subsystem), root.getSubsystems());
        assertEquals(3, root.getContent().size());
    }
}
