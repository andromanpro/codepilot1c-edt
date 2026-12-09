package com.codepilot1c.core.edt.metadata;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;

public class ConfigurationRootResolverTest {

    private final Configuration configuration = configuration("ActualName"); //$NON-NLS-1$

    @Test
    public void bareEnglishAndRussianRootsResolveCaseInsensitively() {
        assertSame(configuration, ConfigurationRootResolver.resolve(configuration, " Configuration ")); //$NON-NLS-1$
        assertSame(configuration, ConfigurationRootResolver.resolve(configuration, "кОнФиГуРаЦиЯ")); //$NON-NLS-1$
        assertNull(ConfigurationRootResolver.resolve(configuration, "ActualName")); //$NON-NLS-1$
    }

    @Test
    public void namedAliasRequiresTheActualConfigurationName() {
        assertSame(configuration,
                ConfigurationRootResolver.resolve(configuration, "configuration. actualname ")); //$NON-NLS-1$
        assertNull(ConfigurationRootResolver.resolve(configuration, "Configuration.ProjectName")); //$NON-NLS-1$
        assertNull(ConfigurationRootResolver.resolve(configuration, "Catalog.ActualName")); //$NON-NLS-1$
    }

    @Test
    public void emptyOrNestedRootSuffixIsRejected() {
        assertNull(ConfigurationRootResolver.resolve(configuration, "Configuration.")); //$NON-NLS-1$
        assertNull(ConfigurationRootResolver.resolve(configuration, "Configuration. ")); //$NON-NLS-1$
        assertNull(ConfigurationRootResolver.resolve(configuration, "Configuration.ActualName.Attribute.X")); //$NON-NLS-1$
    }

    @Test
    public void absentConfigurationOrFqnIsRejected() {
        assertNull(ConfigurationRootResolver.resolve(null, "Configuration")); //$NON-NLS-1$
        assertNull(ConfigurationRootResolver.resolve(configuration, null));
        assertNull(ConfigurationRootResolver.resolve(configuration, "   ")); //$NON-NLS-1$
    }

    @Test
    public void unnamedConfigurationAcceptsOnlyBareRoot() {
        Configuration unnamed = configuration(null);
        assertSame(unnamed, ConfigurationRootResolver.resolve(unnamed, "Configuration")); //$NON-NLS-1$
        assertNull(ConfigurationRootResolver.resolve(unnamed, "Configuration.ActualName")); //$NON-NLS-1$
    }

    private static Configuration configuration(String name) {
        Configuration value = MdClassFactory.eINSTANCE.createConfiguration();
        value.setName(name);
        return value;
    }
}
