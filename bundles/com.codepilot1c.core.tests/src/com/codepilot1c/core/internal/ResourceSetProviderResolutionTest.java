package com.codepilot1c.core.internal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.Map;

import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.osgi.framework.BundleContext;
import org.osgi.framework.FrameworkUtil;
import org.osgi.util.tracker.ServiceTracker;

import com._1c.g5.v8.dt.bm.xtext.BmAwareResourceSetProvider;

/** Calls the actual plug-in accessor; a wait is an immediate test failure. */
public class ResourceSetProviderResolutionTest {
    private Map<String, Object> extensions;
    private Object previous;
    private boolean previouslyPresent;

    @Before
    public void saveRegistry() {
        extensions = IResourceServiceProvider.Registry.INSTANCE.getExtensionToFactoryMap();
        previouslyPresent = extensions.containsKey("bsl");
        previous = extensions.remove("bsl");
    }

    @After
    public void restoreRegistry() {
        if (previouslyPresent) {
            extensions.put("bsl", previous);
        } else {
            extensions.remove("bsl");
        }
    }

    @Test
    public void existingOsgiServiceTakesPrecedence() throws Exception {
        BmAwareResourceSetProvider tracked = new BmAwareResourceSetProvider();
        CountingTracker tracker = new CountingTracker(tracked);
        registerLanguage(new IllegalStateException("must not use injector"));
        assertSame(tracked, plugin(tracker).getResourceSetProvider());
        assertEquals(1, tracker.reads);
    }

    @Test
    public void absentOsgiServiceUsesXtextWithoutWaiting() throws Exception {
        BmAwareResourceSetProvider injected = new BmAwareResourceSetProvider();
        CountingTracker tracker = new CountingTracker(null);
        registerLanguage(injected);
        assertSame(injected, plugin(tracker).getResourceSetProvider());
        assertEquals(1, tracker.reads);
    }

    @Test
    public void unopenedTrackerStillUsesXtext() throws Exception {
        BmAwareResourceSetProvider injected = new BmAwareResourceSetProvider();
        registerLanguage(injected);
        assertSame(injected, plugin(null).getResourceSetProvider());
    }

    @Test
    public void unavailableLanguageReturnsNullWithoutWaiting() throws Exception {
        assertNull(plugin(new CountingTracker(null)).getResourceSetProvider());
    }

    @Test
    public void failingInjectorReturnsNullWithoutWaiting() throws Exception {
        registerLanguage(new IllegalStateException("injection unavailable"));
        assertNull(plugin(new CountingTracker(null)).getResourceSetProvider());
    }

    @Test
    public void incompatibleLanguageReturnsNullWithoutWaiting() throws Exception {
        registerLanguage(new NoClassDefFoundError("optional language dependency"));
        assertNull(plugin(new CountingTracker(null)).getResourceSetProvider());
    }

    private void registerLanguage(Object value) {
        IResourceServiceProvider provider = (IResourceServiceProvider) Proxy.newProxyInstance(
                IResourceServiceProvider.class.getClassLoader(),
                new Class<?>[] { IResourceServiceProvider.class }, (proxy, method, args) -> {
                    if (method.getName().equals("get")) {
                        if (value instanceof Throwable failure) {
                            throw failure;
                        }
                        return args[0] == BmAwareResourceSetProvider.class ? value : null;
                    }
                    if (method.getReturnType() == boolean.class) {
                        return true;
                    }
                    return null;
                });
        extensions.put("bsl", provider);
    }

    private VibeCorePlugin plugin(CountingTracker tracker) throws Exception {
        VibeCorePlugin plugin = new VibeCorePlugin();
        Field field = VibeCorePlugin.class.getDeclaredField("resourceSetProviderTracker");
        field.setAccessible(true);
        field.set(plugin, tracker);
        return plugin;
    }

    private static final class CountingTracker
            extends ServiceTracker<BmAwareResourceSetProvider, BmAwareResourceSetProvider> {
        private final BmAwareResourceSetProvider service;
        private int reads;

        CountingTracker(BmAwareResourceSetProvider service) {
            super(context(), BmAwareResourceSetProvider.class, null);
            this.service = service;
        }

        @Override
        public BmAwareResourceSetProvider getService() {
            reads++;
            return service;
        }

        @Override
        public BmAwareResourceSetProvider waitForService(long timeout) {
            throw new AssertionError("Must not wait for a Guice-managed provider in OSGi");
        }

        private static BundleContext context() {
            return (BundleContext) Proxy.newProxyInstance(BundleContext.class.getClassLoader(),
                    new Class<?>[] { BundleContext.class }, (proxy, method, args) -> {
                        if (method.getName().equals("createFilter")) {
                            return FrameworkUtil.createFilter((String) args[0]);
                        }
                        return null;
                    });
        }
    }
}
