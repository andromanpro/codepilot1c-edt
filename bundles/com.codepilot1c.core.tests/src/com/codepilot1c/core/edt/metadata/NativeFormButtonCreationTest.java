package com.codepilot1c.core.edt.metadata;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.Test;

import com._1c.g5.v8.dt.form.model.AutoCommandBar;
import com._1c.g5.v8.dt.form.model.Button;
import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.form.model.FormCommand;
import com._1c.g5.v8.dt.form.model.FormCommandHandlerContainer;
import com._1c.g5.v8.dt.form.model.FormFactory;
import com._1c.g5.v8.dt.form.model.FormItem;
import com._1c.g5.v8.dt.form.model.FormItemContainer;
import com._1c.g5.v8.dt.form.model.Table;
import com._1c.g5.v8.dt.form.service.item.IFormItemManagementService;
import com._1c.g5.v8.dt.mcore.Command;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com.codepilot1c.core.edt.forms.EventHandlerTargetResolver;

public class NativeFormButtonCreationTest {

    @Test
    public void nativeButtonPreservesExplicitNameAfterNativeCommandDefaults() throws Exception {
        Button button = createNativeButton(null);
        assertEquals("AcknowledgementButton", button.getName());
    }

    @Test
    public void indexedNativeButtonPreservesExplicitLocalizedTitle() throws Exception {
        Button button = createNativeButton(Integer.valueOf(0));
        assertEquals("Requested title", button.getTitle().get("ru"));
        assertEquals("Native English title", button.getTitle().get("en"));
        assertEquals(77, button.getId());
        assertEquals("AcknowledgementButton", button.getName());
    }

    @Test
    public void resolvesTheExistingTableAutoCommandBarAndItsButton() throws Exception {
        FormFactory factory = FormFactory.eINSTANCE;
        Form form = factory.createForm();
        Table table = factory.createTable();
        table.setName("Goods");
        table.setId(3);
        AutoCommandBar bar = factory.createAutoCommandBar();
        bar.setName("GoodsCommandBar");
        bar.setId(7);
        table.setAutoCommandBar(bar);
        FormCommand calculate = factory.createFormCommand();
        calculate.setName("Calculate");
        form.getFormCommands().add(calculate);
        Button button = factory.createButton();
        button.setName("CalculateButton");
        button.setId(12);
        button.setCommandName(calculate);
        form.getItems().add(table);
        bar.getItems().add(button);
        EdtMetadataService service = new EdtMetadataService(new EdtMetadataGateway(),
                new EventHandlerTargetResolver(target -> List.of()));
        Method destination = EdtMetadataService.class.getDeclaredMethod("resolveTargetContainer", Form.class, Map.class);
        destination.setAccessible(true);
        Method find = EdtMetadataService.class.getDeclaredMethod("findFormItem",
                FormItemContainer.class, Integer.class, String.class);
        find.setAccessible(true);
        Method parent = EdtMetadataService.class.getDeclaredMethod("findParentContainer",
                FormItemContainer.class, FormItem.class);
        parent.setAccessible(true);

        assertEquals(bar, destination.invoke(service, form, Map.of("parent_item_name", "GoodsCommandBar")));
        assertEquals(button, find.invoke(service, form, 12, null));
        assertEquals(bar, parent.invoke(service, form, button));
        assertEquals(calculate, button.getCommandName());
    }

    @Test
    public void setCommandRebindsExistingButtonWithoutWritingAStub() throws Exception {
        FormFactory factory = FormFactory.eINSTANCE;
        Form form = factory.createForm();
        FormCommand command = factory.createFormCommand();
        command.setId(8);
        command.setName("Run");
        FormCommandHandlerContainer binding = factory.createFormCommandHandlerContainer();
        binding.setHandler(factory.createCommandHandler());
        binding.getHandler().setName("OldAction");
        command.setAction(binding);
        form.getFormCommands().add(command);
        Button button = factory.createButton();
        button.setCommandName(command);
        form.getItems().add(button);
        List<Object> pendingStubs = new ArrayList<>();
        EdtMetadataService service = new EdtMetadataService(new EdtMetadataGateway(),
                new EventHandlerTargetResolver(target -> List.of()));
        Method apply = EdtMetadataService.class.getDeclaredMethod(
                "applyFormModelOperations", Form.class, List.class, List.class, Configuration.class);
        apply.setAccessible(true);

        apply.invoke(service, form, List.of(Map.of("op", "set_command", "name", "run",
                "command_id", 8, "set", Map.of("action", "NewAction", "title", Map.of("en", "Run task")))),
                pendingStubs, null);

        assertEquals(1, form.getFormCommands().size());
        assertSame(command, button.getCommandName());
        assertSame(binding, command.getAction());
        assertEquals("Run", command.getName());
        assertEquals("NewAction", binding.getHandler().getName());
        assertEquals("Run task", command.getTitle().get("en"));
        assertTrue(pendingStubs.isEmpty());
    }

    private Button createNativeButton(Integer index) throws Exception {
        Form form = FormFactory.eINSTANCE.createForm();
        FormCommand command = FormFactory.eINSTANCE.createFormCommand();
        command.setName("Acknowledge");
        form.getFormCommands().add(command);
        Button nativeButton = FormFactory.eINSTANCE.createButton();
        nativeButton.setName(command.getName());
        nativeButton.setId(77);
        nativeButton.getTitle().put("ru", "Native command title");
        nativeButton.getTitle().put("en", "Native English title");
        nativeButton.setCommandName(command);
        AtomicBoolean called = new AtomicBoolean();
        IFormItemManagementService nativeService = (IFormItemManagementService)Proxy.newProxyInstance(
                IFormItemManagementService.class.getClassLoader(), new Class<?>[] {IFormItemManagementService.class},
                (proxy, method, arguments) -> {
                    assertEquals("addButton", method.getName());
                    called.set(true);
                    form.getItems().add(nativeButton);
                    return nativeButton;
                });
        Map<String, Object> operation = Map.of("name", "AcknowledgementButton", "title", Map.of("ru", "Requested title"));
        Method method = EdtMetadataService.class.getDeclaredMethod("addButtonItem", Form.class,
                FormItemContainer.class, Map.class, String.class, Command.class, Integer.class,
                IFormItemManagementService.class);
        method.setAccessible(true);
        EdtMetadataService service = new EdtMetadataService(new EdtMetadataGateway(),
                new EventHandlerTargetResolver(target -> List.of()));
        Button created = (Button)method.invoke(service, form, form, operation, "AcknowledgementButton", command, index,
                nativeService);
        assertTrue(called.get());
        assertTrue(form.getItems().contains(created));
        assertTrue(created.getCommandName() == command);
        return created;
    }
}
