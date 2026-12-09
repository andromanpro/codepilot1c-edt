// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.tools.gsd;

import static org.junit.Assert.*;
import java.nio.file.Path;
import java.util.List;
import org.junit.Test;

public class GsdMcpIdentityTest {
    private static final Path PROJECT=Path.of("fixture-open-project").toAbsolutePath().normalize();
    private static final List<GsdProjectIdentityResolver.ProjectIdentity> OPEN=List.of(
            new GsdProjectIdentityResolver.ProjectIdentity("LogicalProject",PROJECT));

    @Test public void capturesTheRegisteredPhysicalProject() {
        assertEquals(PROJECT.toString(),GsdProjectIdentityResolver.captureMcpProject(PROJECT.toString(),OPEN));
    }

    @Test
    public void capturesTheWorkspaceAliasForTheRegisteredProject() {
        assertEquals(PROJECT.toString(),
                GsdProjectIdentityResolver.captureMcpProject("/workspace/LogicalProject", OPEN));
    }

    @Test public void unregisteredWorkspaceAliasesCannotAuthorizeAProject() {
        assertThrows(IllegalArgumentException.class,()->GsdProjectIdentityResolver.captureMcpProject("/workspace/Other",OPEN));
    }

    @Test public void rejectsOutsideClosedAndAmbiguousProjects() {
        assertThrows(IllegalArgumentException.class,()->GsdProjectIdentityResolver.captureMcpProject(PROJECT.getParent().toString(),OPEN));
        assertThrows(IllegalArgumentException.class,()->GsdProjectIdentityResolver.captureMcpProject(PROJECT.toString(),List.of()));
        var ambiguous=List.of(OPEN.get(0),new GsdProjectIdentityResolver.ProjectIdentity("AnotherAlias",PROJECT));
        assertThrows(IllegalArgumentException.class,()->GsdProjectIdentityResolver.captureMcpProject(PROJECT.toString(),ambiguous));
    }

    @Test public void rejectsTraversalAndUnregisteredNaturalHints() {
        for(String requested:List.of("LogicalProject",PROJECT+"/.",PROJECT+"/child/..",PROJECT+"\\child\\..")) {
            assertThrows(requested,IllegalArgumentException.class,()->GsdProjectIdentityResolver.captureMcpProject(requested,OPEN));
        }
    }
}
