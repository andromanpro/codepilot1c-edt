package com.codepilot1c.ui.preferences;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.jface.dialogs.TitleAreaDialog;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.*;
import org.eclipse.ui.dialogs.PreferencesUtil;

import com.codepilot1c.core.provider.LlmProviderRegistry;
import com.codepilot1c.core.provider.config.LlmProviderConfig;
import com.codepilot1c.core.provider.config.LlmProviderConfigStore;
import com.codepilot1c.core.provider.config.ModelFetchService;
import com.codepilot1c.core.provider.config.ProviderType;

public final class ConnectionSetupDialog extends TitleAreaDialog {
    private enum Route {
        OLLAMA("Ollama", ProviderType.OLLAMA, "http://127.0.0.1:11434"),
        STUDIO("LM Studio", ProviderType.LOCAL_OPENAI, "http://127.0.0.1:1234/v1"),
        ROUTER("OpenRouter", ProviderType.OPENAI_COMPATIBLE, "https://openrouter.ai/api/v1"),
        KIMI("Kimi Code · подписка", ProviderType.OPENAI_COMPATIBLE, "https://api.kimi.ai/coding/v1"),
        CODEX("ChatGPT / Codex", ProviderType.OPENAI_CODEX, ""),
        GLM("GLM Coding Plan · OpenCode", null, ""),
        DSH("Профиль DSH", null, ""),
        CUSTOM("Другой провайдер", null, "");
        final String label;
        final ProviderType type;
        final String base;
        Route(String label, ProviderType type, String base) { this.label = label; this.type = type; this.base = base; }
    }

    private Combo routes, model, profiles;
    private Composite fields;
    private Text address, key;
    private Button fetch;
    private Route route;
    private int revision;
    private String result;
    public ConnectionSetupDialog(Shell shell) { super(shell); setShellStyle(getShellStyle() | SWT.RESIZE); }
    public String selected() { return result; }

    @Override protected Control createDialogArea(Composite parent) {
        Composite area = (Composite) super.createDialogArea(parent);
        setTitle("Подключить модель");
        Composite form = new Composite(area, SWT.NONE);
        form.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        form.setLayout(new GridLayout(2, false));
        label(form, "Чем работаем");
        routes = new Combo(form, SWT.DROP_DOWN | SWT.READ_ONLY);
        routes.setLayoutData(fill());
        for (Route item : Route.values()) routes.add(item.label);
        fields = new Composite(form, SWT.NONE);
        fields.setLayoutData(new GridData(SWT.FILL,SWT.TOP,true,false,2,1));
        fields.setLayout(new GridLayout(2,false));
        routes.select(0);
        routes.addListener(SWT.Selection,e -> showRoute());
        showRoute();
        return area;
    }

    private static GridData fill() { return new GridData(SWT.FILL, SWT.CENTER, true, false); }
    private static void label(Composite parent, String text) { new Label(parent,SWT.NONE).setText(text); }
    private void showRoute() {
        revision++;
        for (Control c : fields.getChildren()) c.dispose();
        address = null; key = null; model = null; profiles = null;
        route = Route.values()[routes.getSelectionIndex()];
        setErrorMessage(null);
        switch (route) {
            case CODEX -> setMessage("Войдите в ChatGPT через браузер. Плагин сохранит подключение в EDT.");
            case GLM -> {
                setMessage("Открывает OpenCode в каталоге выбранного проекта. Для первого входа выберите Z.AI Coding Plan в OpenCode.");
                label(fields, "Модель подписки"); model = new Combo(fields,SWT.DROP_DOWN);
                model.setLayoutData(fill()); model.setText("glm-5.3");
            }
            case DSH -> {
                setMessage("Установленный профиль headless запускается отдельно от чата EDT и использует своё подключение.");
                label(fields,"Профиль DSH"); profiles = new Combo(fields,SWT.DROP_DOWN | SWT.READ_ONLY);
                profiles.setLayoutData(fill());
                for (String id : ExternalChatLauncher.profiles()) profiles.add(id);
                if (profiles.getItemCount() > 0) profiles.select(0);
                else setErrorMessage("Готовых headless-профилей DSH на этом компьютере не найдено");
            }
            case CUSTOM -> setMessage("Открыть полные настройки провайдеров EDT.");
            default -> nativeFields();
        }
        fields.layout(true,true); fields.getParent().layout(true,true);
        if (getShell().isVisible()) getShell().layout(true,true);
    }

    private void nativeFields() {
        boolean local = route == Route.OLLAMA || route == Route.STUDIO;
        setMessage(local ? "Выберите модель, уже загруженную на вашем сервере."
                : route == Route.KIMI ? "Введите ключ Kimi Code из консоли подписки." : "Запросы оплачиваются с баланса OpenRouter.");
        if (local) {
            label(fields,"Адрес"); address = new Text(fields,SWT.BORDER); address.setLayoutData(fill());
            address.setText(route.base); address.addModifyListener(e -> {revision++; if (fetch != null && !fetch.isDisposed()) fetch.setEnabled(true);});
        } else {
            label(fields,"Ключ"); key = new Text(fields,SWT.BORDER | SWT.PASSWORD); key.setLayoutData(fill());
            key.addModifyListener(e -> { revision++; if (fetch != null && !fetch.isDisposed()) fetch.setEnabled(true); });
        }
        label(fields,"Модель"); model = new Combo(fields,SWT.DROP_DOWN); model.setLayoutData(fill());
        if (route == Route.KIMI) model.setText("kimi-for-coding");
        label(fields,""); fetch = new Button(fields,SWT.PUSH); fetch.setText("Получить список");
        fetch.addListener(SWT.Selection,e -> loadModels());
        if (local) loadModels();
    }

    private String baseUrl() {
        String base = address == null ? route.base : address.getText().strip();
        URI uri = URI.create(base);
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                || !("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())))
            throw new IllegalArgumentException("Проверьте адрес сервера");
        return base;
    }

    private void loadModels() {
        int generation = ++revision;
        Display display = fields.getDisplay();
        try {
            if (key != null && key.getText().isBlank()) {setErrorMessage("Введите ключ подключения"); return;}
            fetch.setEnabled(false); setErrorMessage(null);
            ModelFetchService.getInstance().fetchModels(baseUrl(),key == null ? "" : key.getText().strip(),route.type)
              .whenComplete((list,error) -> { if (!display.isDisposed()) display.asyncExec(() -> {
                if (fields.isDisposed() || generation != revision) return;
                fetch.setEnabled(true);
                if (error != null || !list.isSuccess()) {setErrorMessage("Список недоступен. Проверьте подключение или введите имя модели."); return;}
                String previous = model.getText();
                String[] ids = list.getModels().stream().map(ModelFetchService.ModelInfo::getId).toArray(String[]::new);
                model.setItems(ids);
                if (!previous.isBlank()) model.setText(previous);
                else if (ids.length == 1) model.select(0);
                if (ids.length == 0) setErrorMessage("Сервер вернул пустой список моделей");
              });});
        } catch (RuntimeException e) {fetch.setEnabled(true); setErrorMessage("Проверьте адрес сервера");}
    }

    @Override protected void okPressed() {
        try {
            if (route == Route.CODEX || route == Route.CUSTOM) {
                String id = "com.codepilot1c.ui.preferences." + (route == Route.CODEX ? "CodexAccountPreferencePage" : "ProvidersPreferencePage");
                var dialog = PreferencesUtil.createPreferenceDialogOn(getShell(),id,new String[]{id},null);
                if (dialog == null || dialog.open() != OK) return;
                var registry = LlmProviderRegistry.getInstance(); registry.refreshDynamicProviders();
                var provider = registry.getActiveProvider();
                if (provider == null || !provider.isConfigured()) {setErrorMessage("Подключение ещё не настроено");return;}
                if (route == Route.CODEX && !(provider instanceof com.codepilot1c.core.provider.config.DynamicLlmProvider dynamic
                        && dynamic.getConfig().getType() == ProviderType.OPENAI_CODEX)) {setErrorMessage("Войдите в аккаунт ChatGPT");return;}
                result = provider.getId();
            } else if (route == Route.GLM || route == Route.DSH) {
                String id = route == Route.DSH ? profiles.getText() : model.getText().strip();
                if (!id.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,95}")) {setErrorMessage("Укажите профиль или модель");return;}
                result = (route == Route.DSH ? "external:dsh:" : "external:glm:") + id;
            } else {
                String id = model.getText().strip();
                String secret = key == null ? "" : key.getText().strip();
                if (id.isEmpty() || (key != null && secret.isEmpty())) {setErrorMessage("Заполните модель и ключ подключения, если он требуется");return;}
                var store = LlmProviderConfigStore.getInstance();
                List<LlmProviderConfig> configs = new ArrayList<>(store.getProviders());
                String endpoint = baseUrl();
                String name = route.label + " · " + id;
                LlmProviderConfig config = configs.stream().filter(c -> name.equals(c.getName())
                        && c.getType() == route.type && endpoint.equals(c.getBaseUrl()) && id.equals(c.getModel()))
                        .findFirst().map(LlmProviderConfig::copy).orElseGet(LlmProviderConfig::new);
                config.setName(name); config.setType(route.type); config.setModel(id); config.setBaseUrl(endpoint); config.setApiKey(secret);
                configs.removeIf(c -> c.getId().equals(config.getId())); configs.add(config);
                if (!store.saveProviders(configs,config.getId())) {setErrorMessage("EDT не смогла сохранить подключение"); return;}
                LlmProviderRegistry.getInstance().refreshDynamicProviders();
                result = config.getId();
            }
            super.okPressed();
        } catch (RuntimeException e) {setErrorMessage("Не удалось сохранить подключение. Проверьте адрес и поля.");}
    }
}
