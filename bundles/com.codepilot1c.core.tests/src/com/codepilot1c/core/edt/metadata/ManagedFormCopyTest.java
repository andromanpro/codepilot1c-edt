// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.metadata;

import static org.junit.Assert.*;

import java.util.List;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.junit.Test;

public class ManagedFormCopyTest {
    @Test
    public void remapsAnOwnerMemberAndPreservesAnInternalReference() {
        var fixture = new Fixture();
        var sourceMember = fixture.member(fixture.source, "Запрошено");
        var targetMember = fixture.member(fixture.target, "Запрошено");
        var local = fixture.member(fixture.form, "Итог");
        fixture.form.eSet(fixture.binding, sourceMember);
        fixture.form.eSet(fixture.localBinding, local);
        fixture.form.eSet(fixture.module, sourceMember);

        var plan = ManagedFormCopy.plan(fixture.form, fixture.source, fixture.target);
        assertEquals(1, plan.remappedReferences());
        assertTrue(plan.unresolved().isEmpty());
        var copy = ManagedFormCopy.copy(fixture.form, plan);

        assertSame(targetMember, copy.eGet(fixture.binding));
        var copiedLocal = ((List<?>) copy.eGet(fixture.formMembers)).get(0);
        assertNotSame(local, copiedLocal);
        assertSame(copiedLocal, copy.eGet(fixture.localBinding));
        assertNull(copy.eGet(fixture.module));
        assertSame(sourceMember, fixture.form.eGet(fixture.binding));
    }

    @Test
    public void missingCounterpartIsReportedWithoutChangingEitherOwner() {
        var fixture = new Fixture();
        var sourceMember = fixture.member(fixture.source, "ТолькоУИсточника");
        fixture.form.eSet(fixture.binding, sourceMember);
        var plan = ManagedFormCopy.plan(fixture.form, fixture.source, fixture.target);

        assertEquals(List.of(new ManagedFormCopy.Finding("Form.binding", "Member ТолькоУИсточника")), plan.unresolved());
        assertThrows(IllegalArgumentException.class, () -> ManagedFormCopy.copy(fixture.form, plan));
        assertSame(sourceMember, fixture.form.eGet(fixture.binding));
        assertTrue(((List<?>) fixture.target.eGet(fixture.ownerMembers)).isEmpty());
    }

    private static final class Fixture {
        private final EcoreFactory factory = EcoreFactory.eINSTANCE;
        private final EClass owner = type("Owner");
        private final EClass child = type("Member");
        private final EClass content = type("Form");
        private final EReference ownerMembers = reference(owner, "members", true);
        private final EReference formMembers = reference(content, "members", true);
        private final EReference binding = reference(content, "binding", false);
        private final EReference localBinding = reference(content, "localBinding", false);
        private final EReference module = reference(content, "module", false);
        private final EObject source;
        private final EObject target;
        private final EObject form;

        Fixture() {
            var container = factory.createEPackage();
            container.setName("fixture");
            container.setNsURI("urn:fixture:copy-managed-form");
            container.setNsPrefix("fixture");
            container.getEClassifiers().addAll(List.of(owner, child, content));
            var name = factory.createEAttribute();
            name.setName("name");
            name.setEType(EcorePackage.Literals.ESTRING);
            child.getEStructuralFeatures().add(name);
            source = container.getEFactoryInstance().create(owner);
            target = container.getEFactoryInstance().create(owner);
            form = container.getEFactoryInstance().create(content);
        }

        @SuppressWarnings("unchecked")
        EObject member(EObject parent, String name) {
            var result = child.getEPackage().getEFactoryInstance().create(child);
            result.eSet(child.getEStructuralFeature("name"), name);
            ((List<EObject>) parent.eGet(parent == form ? formMembers : ownerMembers)).add(result);
            return result;
        }

        private EClass type(String name) {
            var result = factory.createEClass();
            result.setName(name);
            return result;
        }

        private EReference reference(EClass holder, String name, boolean containment) {
            var result = factory.createEReference();
            result.setName(name);
            result.setEType(child);
            result.setContainment(containment);
            if (containment) result.setUpperBound(-1);
            holder.getEStructuralFeatures().add(result);
            return result;
        }
    }
}
