package com.codepilot1c.core.edt.metadata;

import java.io.ByteArrayOutputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import javax.xml.XMLConstants;
import javax.xml.namespace.QName;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmPlatformTransaction;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionConditionalAppearance;
import com._1c.g5.v8.dt.dcs.util.DcsV8Serializer;
import com._1c.g5.v8.dt.dcs.util.DcsXmlStreamWriter;
import com._1c.g5.v8.dt.export.ExportException;
import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.form.model.FormPackage;

/** Reads and replaces the model-backed ConditionalAppearance.dcssca resource of a form. */
final class FormConditionalAppearanceSupport {
    private static final QName ROOT =
            new QName(DcsV8Serializer.DCS_SETTINGS_XML_NAMESPACE, "ConditionalAppearance"); //$NON-NLS-1$

    private final EdtMetadataGateway gateway;

    FormConditionalAppearanceSupport(EdtMetadataGateway gateway) {
        this.gateway = gateway;
    }

    Map<String, Object> inspect(Form form, IProject project) {
        var appearance = form.getConditionalAppearance();
        if (appearance == null || appearance.eIsProxy()) {
            return Map.of("rule_count", 0); //$NON-NLS-1$
        }
        var projectModel = gateway.getDtProjectManager().getDtProject(project);
        var serializer = serializer(project);
        var bytes = new ByteArrayOutputStream();
        try {
            var writer = DcsXmlStreamWriter.createInstance("\n", bytes, serializer.createExportContext(projectModel));
            try {
                writer.writeStartDocument(StandardCharsets.UTF_8.name(), null);
                serializer.writeDcsscaResource(writer, appearance);
                writer.writeEndDocument();
            } finally {
                writer.close();
            }
        } catch (XMLStreamException | ExportException error) {
            throw new MetadataOperationException(MetadataOperationCode.EDT_TRANSACTION_FAILED,
                    "Cannot serialize form conditional appearance: " + error.getMessage(), false, error); //$NON-NLS-1$
        }
        return Map.of("rule_count", appearance.getItems().size(), "xml", bytes.toString(StandardCharsets.UTF_8));
    }

    String replace(Form form, Object value, IProject project, IBmPlatformTransaction transaction, boolean adoptedForm) {
        if (project == null || transaction == null) {
            throw failure("Form conditional appearance requires a project write transaction");
        }
        var incoming = value == null ? null : parse(value, project);
        var namespace = gateway.getBmModelManager().getBmNamespace(project);
        if (namespace == null || !Objects.equals(form.bmGetNamespace(), namespace)) {
            throw failure("Form conditional appearance has no writable project namespace");
        }
        String fqn = gateway.getTopObjectFqnGenerator().generateExternalPropertyFqn(
                form, FormPackage.Literals.FORM__CONDITIONAL_APPEARANCE);
        if (fqn == null || fqn.isBlank()) {
            throw failure("Cannot resolve the external model object for Form.conditionalAppearance");
        }
        IBmObject local = transaction.getTopObjectByFqn(namespace, fqn);
        if (local != null && !Objects.equals(local.bmGetNamespace(), namespace)) {
            local = null;
        }
        if (local != null && !(local instanceof DataCompositionConditionalAppearance)) {
            throw failure("Unexpected model object for Form.conditionalAppearance: " + fqn);
        }
        // The visible form in an extension may refer to a setting from its base. Only this
        // project's top object may be updated or detached.
        if (incoming == null) {
            if (adoptedForm && local instanceof DataCompositionConditionalAppearance existing) {
                // Reattaching this resource during a later edit can reset unrelated local appearance overrides.
                existing.getItems().clear();
                return fqn;
            } else if (local != null) {
                form.setConditionalAppearance(null);
                transaction.detachTopObject(local);
            }
            return null;
        }
        if (local instanceof DataCompositionConditionalAppearance existing) {
            existing.getItems().clear();
            existing.getItems().addAll(List.copyOf(incoming.getItems()));
            existing.setViewMode(incoming.getViewMode());
            existing.setUserSettingID(incoming.getUserSettingID());
            existing.setUserSettingPresentation(incoming.getUserSettingPresentation());
            form.setConditionalAppearance(existing);
            return fqn;
        }
        if (!(incoming instanceof IBmObject created)) {
            throw failure("Parsed conditional appearance is not a BM object");
        }
        transaction.attachTopObject(namespace, created, fqn);
        if (!(transaction.getTopObjectByFqn(namespace, fqn) instanceof DataCompositionConditionalAppearance attached)) {
            throw failure("Attached form conditional appearance is not resolvable: " + fqn);
        }
        form.setConditionalAppearance(attached);
        return fqn;
    }

    private DataCompositionConditionalAppearance parse(Object value, IProject project) {
        if (!(value instanceof String xml) || xml.isBlank()) {
            throw new MetadataOperationException(MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    "Expected ConditionalAppearance.dcssca XML as a string, or null to clear the local rules", false);
        }
        try {
            XMLInputFactory factory = XMLInputFactory.newDefaultFactory();
            factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
            factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
            factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            XMLStreamReader reader = factory.createXMLStreamReader(new StringReader(xml));
            try {
                reader.nextTag();
                if (!ROOT.equals(reader.getName())) {
                    throw new XMLStreamException("Expected ConditionalAppearance in the DCS settings namespace");
                }
                var model = serializer(project).readConditionalAppearance(reader);
                while (reader.hasNext()) {
                    reader.next();
                }
                return model;
            } finally {
                reader.close();
            }
        } catch (XMLStreamException | ExportException error) {
            throw new MetadataOperationException(MetadataOperationCode.INVALID_PROPERTY_VALUE,
                    "Cannot parse form conditional appearance: " + error.getMessage(), false, error); //$NON-NLS-1$
        }
    }

    private DcsV8Serializer serializer(IProject project) {
        var dtProject = gateway.getDtProjectManager().getDtProject(project);
        var v8Project = gateway.getV8ProjectManager().getProject(project);
        if (dtProject == null || v8Project == null || v8Project.getVersion() == null) {
            throw failure("EDT project model and platform version are required for form conditional appearance");
        }
        return new DcsV8Serializer(dtProject, v8Project.getVersion(), gateway.getResourceLookup());
    }

    private static MetadataOperationException failure(String message) {
        return new MetadataOperationException(MetadataOperationCode.EDT_TRANSACTION_FAILED, message, false);
    }
}
