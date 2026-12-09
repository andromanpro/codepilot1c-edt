// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.forms;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.emf.ecore.EObject;
import org.w3c.dom.Element;
import org.xml.sax.SAXException;

import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupportProvider;
import com._1c.g5.v8.dt.form.model.AbstractDataPath;
import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.form.model.FormItem;
import com._1c.g5.v8.dt.mcore.NamedElement;
import com._1c.g5.wiring.ServiceAccess;
import com.codepilot1c.core.edt.metadata.MetadataOperationCode;
import com.codepilot1c.core.edt.metadata.MetadataOperationException;

/** Compares the actual saved bindings with the loaded managed form in the project's read transaction. */
public final class FormBindingDiagnostics {
    private static final String FORM_XML_NAMESPACE = "http://g5.1c.ru/v8/dt/form";
    private static final int MAX_SOURCE_BYTES = 8 * 1024 * 1024;
    private static final int MAX_NODES = 100_000;
    private static final int MAX_FINDINGS = 250;

    public record BindingKey(String itemId, String item, String property) { }
    public record Finding(BindingKey binding, String code, String sourcePath, String modelPath) { }
    public record Report(String file, int savedBindings, int modelBindings, int totalFindings,
            boolean truncated, List<Finding> findings) { }

    private FormBindingDiagnostics() { }

    public static Report inspect(IProject project, Form form, Function<String, String> resolvePath) {
        IFile file = savedForm(project, form);
        if (file == null) {
            throw unreadable("EDT did not resolve a saved Form.form in the target project", null);
        }
        return compare(file.getProjectRelativePath().toPortableString(), readSaved(readContents(file)),
                readModel(form), resolvePath);
    }

    static IFile savedForm(IProject project, Form form) {
        var provider = ServiceAccess.get(IProjectFileSystemSupportProvider.class);
        var support = provider == null ? null : provider.getProjectFileSystemSupport(project);
        IFile file = support == null ? null : support.getFile(form);
        if (file == null || !project.equals(file.getProject()) || !file.exists()
                || file.isLinked(IResource.CHECK_ANCESTORS) || !"form".equals(file.getFileExtension())) {
            return null;
        }
        return file;
    }

    static byte[] readContents(IFile file) {
        try (var in = file.getContents(true)) {
            return in.readNBytes(MAX_SOURCE_BYTES + 1);
        } catch (IOException | CoreException e) {
            throw unreadable("Cannot read the saved Form.form", e);
        }
    }

    static Element parseSavedForm(byte[] bytes) {
        if (bytes.length > MAX_SOURCE_BYTES) {
            throw unreadable("Saved form exceeds the inspection limit of 8 MiB", null);
        }
        Element root;
        try {
            var factory = DocumentBuilderFactory.newDefaultInstance();
            factory.setNamespaceAware(true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            var builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new org.xml.sax.helpers.DefaultHandler() {
                @Override public void fatalError(org.xml.sax.SAXParseException failure) throws SAXException {
                    throw failure;
                }
            });
            root = builder.parse(new ByteArrayInputStream(bytes)).getDocumentElement();
        } catch (IOException | SAXException | ParserConfigurationException e) {
            throw unreadable("Cannot parse the saved Form.form", e);
        }
        if (!"Form".equals(root.getLocalName()) || !FORM_XML_NAMESPACE.equals(root.getNamespaceURI())) {
            throw unreadable("Expected a managed EDT Form.form", null);
        }
        return root;
    }

    static Map<BindingKey, String> readSaved(byte[] bytes) {
        Element root = parseSavedForm(bytes);
        Map<BindingKey, String> result = new LinkedHashMap<>();
        var pending = new ArrayDeque<Element>();
        pending.add(root);
        int visited = 0;
        while (!pending.isEmpty()) {
            Element element = pending.removeFirst();
            requireBounded(++visited);
            String id = childText(element, "id");
            if (!id.isBlank()) {
                String name = childText(element, "name");
                addSaved(result, new BindingKey(id, name, "dataPath"), child(element, "dataPath"));
                Element extension = child(element, "extInfo");
                if (extension != null) {
                    addSaved(result, new BindingKey(id, name, "titleDataPath"), child(extension, "titleDataPath"));
                }
            }
            for (var child = element.getFirstChild(); child != null; child = child.getNextSibling()) {
                if (child instanceof Element nested && ("items".equals(nested.getLocalName())
                        || "autoCommandBar".equals(nested.getLocalName()) || "contextMenu".equals(nested.getLocalName()))) {
                    pending.add(nested);
                }
            }
        }
        return result;
    }

    private static Map<BindingKey, String> readModel(Form form) {
        Map<BindingKey, String> result = new LinkedHashMap<>();
        var nodes = form.eAllContents();
        int visited = 0;
        while (nodes.hasNext()) {
            EObject node = nodes.next();
            requireBounded(++visited);
            if (node instanceof FormItem item && node instanceof NamedElement named) {
                String id = Integer.toString(item.getId());
                String name = named.getName() == null ? "" : named.getName();
                addModel(result, new BindingKey(id, name, "dataPath"), item);
                if (feature(item, "extInfo") instanceof EObject extension) {
                    addModel(result, new BindingKey(id, name, "titleDataPath"), extension);
                }
            }
        }
        return result;
    }

    static Report compare(String file, Map<BindingKey, String> saved, Map<BindingKey, String> model,
            Function<String, String> resolvePath) {
        List<Finding> findings = new ArrayList<>();
        Map<String, String> resolved = new LinkedHashMap<>();
        saved.forEach((key, sourcePath) -> {
            String modelPath = model.get(key);
            String canonicalSource = resolveOnce(resolved, sourcePath, resolvePath);
            String canonicalModel = modelPath == null ? null : resolveOnce(resolved, modelPath, resolvePath);
            if (modelPath == null) {
                findings.add(new Finding(key, "missing_from_model", sourcePath, null));
            } else if (!sourcePath.equals(modelPath)
                    && (canonicalSource == null || !canonicalSource.equals(canonicalModel))) {
                findings.add(new Finding(key, "source_model_mismatch", sourcePath, modelPath));
            }
            if (canonicalSource == null) {
                findings.add(new Finding(key, "unresolved_source_path", sourcePath, modelPath));
            }
        });
        model.forEach((key, path) -> {
            if (!path.equals(saved.get(key)) && resolveOnce(resolved, path, resolvePath) == null) {
                findings.add(new Finding(key, "unresolved_model_path", saved.get(key), path));
            }
        });
        return new Report(file, saved.size(), model.size(), findings.size(), findings.size() > MAX_FINDINGS,
                List.copyOf(findings.subList(0, Math.min(MAX_FINDINGS, findings.size()))));
    }

    private static String resolveOnce(Map<String, String> cache, String path, Function<String, String> resolvePath) {
        if (!cache.containsKey(path)) {
            cache.put(path, resolvePath.apply(path));
        }
        return cache.get(path);
    }

    private static void addSaved(Map<BindingKey, String> result, BindingKey key, Element value) {
        if (value == null) {
            return;
        }
        List<String> segments = new ArrayList<>();
        for (var node = value.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && "segments".equals(element.getLocalName())) {
                String text = element.getTextContent().trim();
                if (!text.isEmpty()) {
                    segments.add(text);
                }
            }
        }
        if (segments.isEmpty()) {
            if (value.hasChildNodes() && !value.getTextContent().isBlank()) {
                throw unreadable("Unsupported saved " + key.property() + " at item " + key.item(), null);
            }
            return;
        }
        store(result, key, String.join(".", segments));
    }

    private static void addModel(Map<BindingKey, String> result, BindingKey key, EObject object) {
        if (feature(object, key.property()) instanceof AbstractDataPath path && !path.getSegments().isEmpty()) {
            store(result, key, String.join(".", path.getSegments()));
        }
    }

    private static void store(Map<BindingKey, String> result, BindingKey key, String path) {
        if (result.putIfAbsent(key, path) != null) {
            throw unreadable("Ambiguous " + key.property() + " at item " + key.item() + " (" + key.itemId() + ")", null);
        }
    }

    static Object feature(EObject object, String name) {
        var feature = object.eClass().getEStructuralFeature(name);
        return feature == null ? null : object.eGet(feature);
    }

    static Element child(Element element, String name) {
        for (var child = element.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element nested && name.equals(nested.getLocalName())) {
                return nested;
            }
        }
        return null;
    }

    static String childText(Element parent, String name) {
        Element child = child(parent, name);
        return child == null ? "" : child.getTextContent().trim();
    }

    static void requireBounded(int visited) {
        if (visited > MAX_NODES) {
            throw unreadable("Form exceeded the binding inspection traversal limit", null);
        }
    }

    private static MetadataOperationException unreadable(String text, Throwable cause) {
        return new MetadataOperationException(MetadataOperationCode.INVALID_METADATA_CHANGE, text, false, cause);
    }
}
