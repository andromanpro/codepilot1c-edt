package com.codepilot1c.core.edt.metadata;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.eclipse.emf.ecore.EStructuralFeature;
import org.junit.Test;

import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.form.model.FormFactory;
import com._1c.g5.v8.dt.metadata.mdclass.BasicForm;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;

public class FormDeletionOwnershipTest {

    @Test
    public void ownTypeDescriptionsDoNotCountAsDeletableChildren() {
        var factory = MdClassFactory.eINSTANCE;
        var catalog = factory.createCatalog();
        catalog.setProducedTypes(com._1c.g5.v8.dt.metadata.mdtype.MdTypeFactory.eINSTANCE.createCatalogTypes());
        assertFalse(EdtMetadataService.hasNestedMetadataChildren(catalog));
        catalog.getAttributes().add(factory.createCatalogAttribute());
        assertTrue(EdtMetadataService.hasNestedMetadataChildren(catalog));
    }

    @Test
    public void recognizesTheFormModelAndItsChildrenAsOwned() {
        BasicForm target = MdClassFactory.eINSTANCE.createDocumentForm();
        Form form = FormFactory.eINSTANCE.createForm();
        form.setMdForm(target);
        var attribute = FormFactory.eINSTANCE.createFormAttribute();
        form.getAttributes().add(attribute);

        assertTrue(EdtMetadataService.isOwnedFormContent(form, target));
        assertTrue(EdtMetadataService.isOwnedFormContent(attribute, target));
    }

    @Test
    public void otherFormsAndTheMetadataOwnerRemainExternal() {
        var owner = MdClassFactory.eINSTANCE.createDocument();
        var target = MdClassFactory.eINSTANCE.createDocumentForm();
        var other = MdClassFactory.eINSTANCE.createDocumentForm();
        owner.getForms().add(target);
        owner.getForms().add(other);
        owner.setDefaultObjectForm(target);
        Form otherForm = FormFactory.eINSTANCE.createForm();
        otherForm.setMdForm(other);

        assertFalse(EdtMetadataService.isOwnedFormContent(otherForm, target));
        assertFalse(EdtMetadataService.isOwnedFormContent(owner, target));
        assertEquals(List.of("defaultObjectForm"), EdtMetadataService.directFormOwnerReferences(target)
                .stream().map(EStructuralFeature::getName).toList());
        assertTrue(EdtMetadataService.directFormOwnerReferences(other).isEmpty());
    }
}
