package com.codepilot1c.core.edt.runtime;
import org.junit.Test;
import static org.junit.Assert.*;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociation;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationContext;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseReferences;
import com.codepilot1c.core.edt.runtime.EdtInfobaseConnectService.ConnectRequest;
import com.codepilot1c.core.edt.runtime.EdtInfobaseConnectService.ConnectionKind;
public class EdtInfobaseConnectionIdentityTest {

    @Test
    public void unavailableServiceBlocksPrimarySelectionEvenWithForce() {
        var gateway = new EdtRuntimeGateway() {
            @Override
            public IInfobaseAssociationManager getInfobaseAssociationManager() {
                throw new IllegalStateException("Fixture service unavailable");
            }
        };
        var service = service(gateway);
        var error = assertThrows(EdtToolException.class, () ->
                service.checkExistingPrimary(null, request("fixture", true, true)));
        assertEquals(EdtToolErrorCode.EDT_SERVICE_UNAVAILABLE, error.getCode());
        assertNull(service.checkExistingPrimary(null, request("fixture", false, false)));
    }

    @Test
    public void failedReadIsDistinctFromAnEmptyAssociation() {
        var reads = new AtomicInteger();
        var service = service(associationGateway(() -> {
            if (reads.getAndIncrement() == 0) {
                throw new IllegalStateException("Fixture first read failed");
            }
            return Optional.empty();
        }));
        var error = assertThrows(EdtToolException.class, () ->
                service.checkExistingPrimary(null, request("fixture", true, false)));
        assertEquals(EdtToolErrorCode.EDT_SERVICE_UNAVAILABLE, error.getCode());
        assertEquals(1, reads.get());
        assertNull(service.checkExistingPrimary(null, request("fixture", true, false)));
    }

    @Test
    public void keepsSameBaseRetryAndExplicitReplacementSemantics() {
        String currentPath = Path.of("fixture-current").toAbsolutePath().toString();
        var primary = InfobaseReferences.newFileInfobaseReference(currentPath);
        primary.setName("Current fixture");
        var association = (IInfobaseAssociation) Proxy.newProxyInstance(
                IInfobaseAssociation.class.getClassLoader(), new Class<?>[]{IInfobaseAssociation.class},
                (proxy, method, args) -> {
                    assertEquals("getDefaultInfobase", method.getName());
                    return primary;
                });
        var service = service(associationGateway(() -> Optional.of(association)));
        assertNull(service.checkExistingPrimary(null, request(currentPath, true, false)));
        var conflict = assertThrows(EdtToolException.class, () ->
                service.checkExistingPrimary(null, request("fixture-other", true, false)));
        assertEquals(EdtToolErrorCode.PRIMARY_EXISTS, conflict.getCode());
        assertEquals("Current fixture", service.checkExistingPrimary(null, request("fixture-other", true, true)));
    }

    private static EdtInfobaseConnectService service(EdtRuntimeGateway gateway) {
        return new EdtInfobaseConnectService(gateway) {
            @Override
            protected InfobaseAssociationContext currentContext(IProject project) {
                return InfobaseAssociationContext.of("refs/heads/fixture");
            }
        };
    }

    private static EdtRuntimeGateway associationGateway(java.util.function.Supplier<Optional<IInfobaseAssociation>> read) {
        return new EdtRuntimeGateway() {
            @Override
            public IInfobaseAssociationManager getInfobaseAssociationManager() {
                return (IInfobaseAssociationManager) Proxy.newProxyInstance(
                        IInfobaseAssociationManager.class.getClassLoader(),
                        new Class<?>[]{IInfobaseAssociationManager.class}, (proxy, method, args) -> {
                            assertEquals("getAssociation", method.getName());
                            return read.get();
                        });
            }
        };
    }

    private static ConnectRequest request(String path, boolean setPrimary, boolean force) {
        return new ConnectRequest("fixture", path, ConnectionKind.FILE, null, null, setPrimary, null, null, force);
    }

    @Test public void equivalentFileConnectionsIgnoreTrailingSeparatorsAndCredentials() {
        String path=Path.of(System.getProperty("user.home"),"fixture-base").toString();
        assertTrue(EdtInfobaseConnectService.sameConnection("File=\""+path+"\";Usr=\"first\";", "File=\""+path+java.io.File.separator+"\";Usr=\"second\";"));
    }
    @Test public void distinctDatabasesAreNotEquivalent(){assertFalse(EdtInfobaseConnectService.sameConnection("File=\"C:/fixture/a\";","File=\"C:/fixture/b\";"));}
    @Test public void missingConnectionsAreNotEquivalent(){assertFalse(EdtInfobaseConnectService.sameConnection(null,"File=\"C:/fixture/a\";"));}
    @Test public void differentServerDatabasesStayDistinct(){assertFalse(EdtInfobaseConnectService.sameConnection("Srvr=host;Ref=first;","Srvr=host;Ref=second;"));}
}
