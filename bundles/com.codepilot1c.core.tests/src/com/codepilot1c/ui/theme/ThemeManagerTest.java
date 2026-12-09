/*
 * Copyright (c) 2024 Example
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package com.codepilot1c.ui.theme;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;

import org.eclipse.e4.ui.css.swt.theme.ITheme;
import org.eclipse.e4.ui.css.swt.theme.IThemeEngine;
import org.eclipse.e4.ui.css.swt.theme.IThemeManager;
import org.junit.Test;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;

/** Tests CSS-service lookup without creating an SWT Display or starting a workbench. */
public class ThemeManagerTest {

    @Test
    public void activeDarkCssThemeIsReadFromTheCssService() {
        CssService service = new CssService();

        assertEquals("org.eclipse.e4.ui.css.theme.e4_dark", ThemeManager.activeCssThemeId(service.context, null));
        assertSame(IThemeManager.class, service.requestedType);
        assertEquals(1, service.released);
    }

    @Test
    public void activeLightCssThemeIsReadAfterAThemeChange() {
        CssService service = new CssService();
        assertEquals("org.eclipse.e4.ui.css.theme.e4_dark", ThemeManager.activeCssThemeId(service.context, null));
        service.themeId = "org.eclipse.e4.ui.css.theme.e4_default";

        assertEquals("org.eclipse.e4.ui.css.theme.e4_default", ThemeManager.activeCssThemeId(service.context, null));
        assertEquals(2, service.released);
    }

    @Test
    public void standaloneContextProvidesNoCssOverride() {
        assertNull(ThemeManager.activeCssThemeId(null, null));
    }

    @Test
    public void missingServiceProvidesNoCssOverride() {
        CssService service = new CssService();
        service.referenceAvailable = false;

        assertNull(ThemeManager.activeCssThemeId(service.context, null));
        assertEquals(0, service.released);
    }

    @Test
    public void missingManagerReleasesItsServiceReference() {
        CssService service = new CssService();
        service.managerAvailable = false;

        assertNull(ThemeManager.activeCssThemeId(service.context, null));
        assertEquals(1, service.released);
    }

    @Test
    public void missingEngineProvidesNoCssOverride() {
        CssService service = new CssService();
        service.engineAvailable = false;

        assertNull(ThemeManager.activeCssThemeId(service.context, null));
        assertEquals(1, service.released);
    }

    @Test
    public void missingActiveThemeProvidesNoCssOverride() {
        CssService service = new CssService();
        service.themeAvailable = false;

        assertNull(ThemeManager.activeCssThemeId(service.context, null));
        assertEquals(1, service.released);
    }

    @Test
    public void failedEngineLookupReleasesTheReferenceAndProvidesNoOverride() {
        CssService service = new CssService();
        service.readFailure = new IllegalStateException("CSS engine stopped");

        assertNull(ThemeManager.activeCssThemeId(service.context, null));
        assertEquals(1, service.released);
    }

    @Test
    public void stoppedBundleContextProvidesNoCssOverride() {
        CssService service = new CssService();
        service.contextStopped = true;

        assertNull(ThemeManager.activeCssThemeId(service.context, null));
        assertEquals(0, service.released);
    }

    @Test
    public void contextStoppingDuringReleasePreservesTheReadThemeId() {
        CssService service = new CssService();
        service.releaseFailure = new IllegalStateException("Context stopped while releasing");

        assertEquals("org.eclipse.e4.ui.css.theme.e4_dark", ThemeManager.activeCssThemeId(service.context, null));
        assertEquals(1, service.released);
    }

    private static final class CssService {
        private String themeId = "org.eclipse.e4.ui.css.theme.e4_dark";
        private boolean referenceAvailable = true;
        private boolean managerAvailable = true;
        private boolean engineAvailable = true;
        private boolean themeAvailable = true;
        private boolean contextStopped;
        private RuntimeException readFailure;
        private RuntimeException releaseFailure;
        private Class<?> requestedType;
        private int released;

        private final ITheme theme = proxy(ITheme.class, (instance, method, arguments) ->
                "getId".equals(method.getName()) ? themeId : null);
        private final IThemeEngine engine = proxy(IThemeEngine.class, (instance, method, arguments) ->
                "getActiveTheme".equals(method.getName()) && themeAvailable ? theme : null);
        private final IThemeManager manager = proxy(IThemeManager.class, (instance, method, arguments) -> {
            if (readFailure != null) {
                throw readFailure;
            }
            return "getEngineForDisplay".equals(method.getName()) && engineAvailable ? engine : null;
        });
        private final ServiceReference<?> reference = proxy(ServiceReference.class, (instance, method, arguments) -> null);
        private final BundleContext context = proxy(BundleContext.class, (instance, method, arguments) -> {
            switch (method.getName()) {
                case "getServiceReference":
                    if (contextStopped) {
                        throw new IllegalStateException("Context stopped");
                    }
                    requestedType = (Class<?>) arguments[0];
                    return referenceAvailable ? reference : null;
                case "getService":
                    assertSame(reference, arguments[0]);
                    return managerAvailable ? manager : null;
                case "ungetService":
                    assertSame(reference, arguments[0]);
                    released++;
                    if (releaseFailure != null) {
                        throw releaseFailure;
                    }
                    return true;
                default:
                    return null;
            }
        });
    }

    private static <T> T proxy(Class<T> contract, InvocationHandler handler) {
        return contract.cast(Proxy.newProxyInstance(contract.getClassLoader(), new Class<?>[] {contract}, handler));
    }
}
