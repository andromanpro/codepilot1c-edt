/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.internal;

import static org.junit.Assert.*;

import java.util.zip.ZipFile;
import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.Test;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/** Checks the Eclipse application descriptor in the actual shipped core JAR. */
public class HeadlessApplicationExtensionTest {
    @Test public void packagedCoreDeclaresTheCanonicalLoadableHeadlessApplication() throws Exception {
        String artifact = System.getProperty("core.bundle.path");
        assertNotNull("Exact core artifact path is required", artifact);
        try (ZipFile bundle = new ZipFile(artifact);
                var input = bundle.getInputStream(bundle.getEntry("plugin.xml"))) {
            var document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(input);
            NodeList extensions = document.getElementsByTagName("extension");
            Element descriptor = null;
            for (int index = 0; index < extensions.getLength(); index++) {
                Element candidate = (Element) extensions.item(index);
                if ("headless".equals(candidate.getAttribute("id"))
                        && "org.eclipse.core.runtime.applications".equals(candidate.getAttribute("point"))) {
                    descriptor = candidate;
                }
            }
            assertNotNull("The packaged headless application registration is missing", descriptor);
            Element application = (Element) descriptor.getElementsByTagName("application").item(0);
            assertEquals("singleton-global", application.getAttribute("cardinality"));
            assertEquals("main", application.getAttribute("thread"));
            Element run = (Element) application.getElementsByTagName("run").item(0);
            assertEquals("com.codepilot1c.core.internal.HeadlessApplication", run.getAttribute("class"));
            assertNotNull(Class.forName(run.getAttribute("class")).getConstructor());
        }
    }
}
