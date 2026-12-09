// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.editor;

import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;

import org.eclipse.core.runtime.Platform;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.ScrolledComposite;
import org.eclipse.swt.events.MouseAdapter;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.ImageLoader;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

import com._1c.g5.v8.dt.form.layout.model.calculation.context.LFTargetPlatform;
import com._1c.g5.v8.dt.form.layout.model.description.ClientInterfaceScale;
import com._1c.g5.v8.dt.form.layout.model.description.ClientInterfaceTheme;
import com._1c.g5.v8.dt.form.layout.model.description.ClientInterfaceVariant;
import com._1c.g5.v8.dt.form.layout.service.HippoLayoutService;
import com._1c.g5.v8.dt.form.layout.service.ILayoutRenderService;
import com._1c.g5.v8.dt.form.layout.service.LayoutTransformationService;
import com._1c.g5.v8.dt.form.layout.service.NativeRenderService;
import com._1c.g5.v8.dt.form.layout.service.RenderServiceProvider;
import com._1c.g5.v8.dt.form.layout.service.TransformatorServiceProvider;
import com._1c.g5.v8.dt.form.mapping.cmi.FormCommandInterfaceMapping;
import com._1c.g5.v8.dt.form.mapping.core.MappingController;
import com._1c.g5.v8.dt.form.mapping.model.CommandInterfaceMapping;
import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.form.model.FormField;
import com._1c.g5.v8.dt.form.model.FormGroup;
import com._1c.g5.v8.dt.form.model.FormItem;
import com._1c.g5.v8.dt.form.model.FormItemContainer;
import com._1c.g5.v8.dt.form.model.InputFieldExtInfo;
import com._1c.g5.v8.dt.form.model.NativeRenderEvent;
import com._1c.g5.v8.dt.form.model.PageGroupExtInfo;
import com._1c.g5.v8.dt.form.model.PagesGroupExtInfo;
import com._1c.g5.v8.dt.form.presentation.theme.IThemeProjection;
import com._1c.g5.v8.dt.mcore.NamedElement;
import com._1c.g5.v8.dt.metadata.mdclass.CompatibilityMode;
import com.codepilot1c.core.edt.metadata.EdtMetadataService;
import com.codepilot1c.core.edt.metadata.EdtMetadataService.FormPreviewContext;
import com.codepilot1c.core.edt.metadata.EdtPluginInjectorLocator;
import com.codepilot1c.core.internal.VibeCorePlugin;

/** EDT's native WYSIWYG renderer on an offscreen surface and a rolled-back model. */
final class NativeFormPreview {
    private static final LFTargetPlatform PLATFORM = LFTargetPlatform.ELFT_THIN_THICK_CLIENT;
    private static final String THEME_BUNDLE = "com._1c.g5.v8.dt.form.presentation";
    private static final String THEME_PACKAGE = "com._1c.g5.v8.dt.form.presentation.theme.hippo.";

    private static final java.util.Set<String> OFFSCREEN_OPTIONS = java.util.Set.of(
            "project", "form_fqn", "page", "variant", "theme", "width", "height", "sample_values");

    static boolean isOffscreenRequest(Map<String, Object> args) {
        return args.keySet().stream().anyMatch(OFFSCREEN_OPTIONS::contains);
    }

    record Request(String project, String fqn, String page, ClientInterfaceVariant variant,
            ClientInterfaceTheme theme, int width, int height, Map<String, String> sampleValues) {
        static Request parse(Map<String, Object> args) {
            if (!OFFSCREEN_OPTIONS.containsAll(args.keySet())) {
                throw new IllegalArgumentException("Use either project/form_fqn or an existing editor_id");
            }
            String variant = optional(args, "variant", "TAXI");
            String theme = optional(args, "theme", "LIGHT");
            if ("TAXI".equals(variant) && "DARK".equals(theme)) {
                throw new IllegalArgumentException("Dark form previews require variant=VERSION8_5");
            }
            return new Request(required(args, "project"), required(args, "form_fqn"), optional(args, "page", null),
                    switch (variant) {
                        case "TAXI" -> ClientInterfaceVariant.TAXI;
                        case "VERSION8_5" -> ClientInterfaceVariant.VERSION8_5;
                        default -> throw new IllegalArgumentException("variant must be TAXI or VERSION8_5");
                    }, switch (theme) {
                        case "LIGHT" -> ClientInterfaceTheme.ECIT_LIGHT;
                        case "DARK" -> ClientInterfaceTheme.ECIT_DARK;
                        default -> throw new IllegalArgumentException("theme must be LIGHT or DARK");
                    }, size(args, "width", 1200), size(args, "height", 720), parseSamples(args.get("sample_values")));
        }

        private static Map<String, String> parseSamples(Object value) {
            if (value == null) {
                return Map.of();
            }
            if (!(value instanceof Map<?, ?> values) || values.size() > 40) {
                throw new IllegalArgumentException("sample_values must contain at most 40 named input fields");
            }
            var samples = new LinkedHashMap<String, String>();
            for (var entry : values.entrySet()) {
                if (!(entry.getKey() instanceof String name) || name.isBlank() || name.length() > 180
                        || !(entry.getValue() instanceof String text) || text.length() > 200
                        || text.chars().anyMatch(Character::isISOControl)) {
                    throw new IllegalArgumentException("Samples require exact field names and single-line text up to 200 characters");
                }
                samples.put(name, text);
            }
            return Map.copyOf(samples);
        }

        private static String required(Map<String, Object> args, String key) {
            String value = optional(args, key, null);
            if (value == null) {
                throw new IllegalArgumentException(key + " is required for offscreen form preview");
            }
            return value;
        }

        private static String optional(Map<String, Object> args, String key, String fallback) {
            if (!args.containsKey(key)) {
                return fallback;
            }
            if (args.get(key) instanceof String value && !value.isBlank() && value.length() <= 512) {
                return value;
            }
            throw new IllegalArgumentException(key + " must be nonblank text of at most 512 characters");
        }

        private static int size(Map<String, Object> args, String key, int fallback) {
            Object raw = args.getOrDefault(key, fallback);
            if (raw instanceof Number number) {
                double value = number.doubleValue();
                if (value >= 320 && value <= 2048 && value == Math.rint(value)) {
                    return (int) value;
                }
            }
            throw new IllegalArgumentException(key + " must be a whole number between 320 and 2048");
        }
    }

    private NativeFormPreview() { }

    static Map<String, Object> render(Display display, Request request) throws Exception {
        if (!NativeRenderService.isNativeRender() || !NativeRenderService.isBufferedRender()) {
            throw new IllegalStateException("Native buffered form rendering is disabled. "
                    + "Start EDT with -DnativeFormLayoutRender=true and -DnativeFormBufferedLayoutRender=true.");
        }
        ImageData result = new EdtMetadataService().withFormPreview(request.project(), request.fqn(),
                context -> renderModel(display, request, context));
        if (result == null) {
            throw new IllegalStateException("EDT's native renderer returned no form image");
        }

        var plugin = VibeCorePlugin.getDefault();
        if (plugin == null) {
            throw new IllegalStateException("EDT preview storage is unavailable");
        }
        var folder = plugin.getStateLocation().toFile().toPath().resolve("form-previews");
        Files.createDirectories(folder);
        var output = Files.createTempFile(folder, "preview-", ".png");
        var image = new ImageLoader();
        image.data = new ImageData[] {result};
        try (var stream = Files.newOutputStream(output)) {
            image.save(stream, SWT.IMAGE_PNG);
        } catch (Exception failure) {
            Files.deleteIfExists(output);
            throw failure;
        }
        var view = new LinkedHashMap<String, Object>();
        view.put("project", request.project());
        view.put("form_fqn", request.fqn());
        view.put("image_path", output.toAbsolutePath().toString());
        view.put("mime_type", "image/png");
        view.put("width", result.width);
        view.put("height", result.height);
        view.put("capture_method", "edt_native_offscreen");
        view.put("variant", request.variant().name());
        view.put("theme", request.theme() == ClientInterfaceTheme.ECIT_DARK ? "DARK" : "LIGHT");
        if (request.page() != null) {
            view.put("page", request.page());
        }
        view.put("sampled_fields", request.sampleValues().keySet());
        view.put("sample_presentation", "input_placeholder");
        return view;
    }

    private static ImageData renderModel(Display display, Request request, FormPreviewContext nativeModel) {
        Form form = nativeModel.form();
        stagePreview(form, request.page(), request.sampleValues());
        Shell surface = new Shell(display, SWT.NO_TRIM | SWT.NO_FOCUS | SWT.TOOL);
        Image scratch = null;
        Image drawing = null;
        GC graphics = null;
        IThemeProjection theme = null;
        ILayoutRenderService renderer = null;
        LayoutTransformationService transform = null;
        try {
            surface.setBounds(-32000, -32000, request.width(), request.height());
            var viewport = new ScrolledComposite(surface, SWT.H_SCROLL | SWT.V_SCROLL);
            viewport.setBounds(0, 0, request.width(), request.height());
            var canvas = new Composite(viewport, SWT.NO_FOCUS);
            canvas.setSize(request.width(), request.height());
            viewport.setContent(canvas);
            surface.setVisible(true);
            surface.setVisible(false);
            canvas.layout();

            scratch = new Image(display, 1, 1);
            graphics = new GC(scratch);
            theme = IThemeProjection.createDesktopProjection(graphics);
            applyTheme(theme, request, nativeModel.compatibility());
            theme.getPlatformVisualComputer().setCommonRatio(100);

            renderer = new RenderServiceProvider().get(nativeModel.version());
            transform = new TransformatorServiceProvider().get();
            drawing = new Image(display, request.width(), request.height());
            Image backing = drawing;
            renderer.setWindows(canvas, display.getSystemColor(SWT.COLOR_WHITE), () -> backing,
                    viewport, new MouseAdapter() { });

            var session = HippoLayoutService.INSTANCE.createHippoSession(nativeModel.transaction(), form,
                    transform, renderer, theme.getPlatformVisualComputer(), commandMapping(nativeModel),
                    request.variant(), request.theme(), PLATFORM, ClientInterfaceScale.ECIS_NORMAL,
                    request.width(), request.height(), false, 0, 0, 0, 0, false, nativeModel.version(),
                    NativeRenderEvent.buildUpdateEvent(), false);
            try {
                return session.getFormImageData();
            } finally {
                session.dispose();
            }
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("EDT offscreen rendering services are unavailable", error);
        } finally {
            if (renderer != null) renderer.dispose();
            if (transform != null) transform.dispose();
            if (theme != null) theme.dispose();
            if (graphics != null) graphics.dispose();
            if (scratch != null) scratch.dispose();
            if (drawing != null) drawing.dispose();
            if (!surface.isDisposed()) surface.dispose();
        }
    }

    static void stagePreview(Form form, String page, Map<String, String> samples) {
        FormGroup selected = null;
        Map<String, FormField> fields = new LinkedHashMap<>();
        var items = form.eAllContents();
        while (items.hasNext()) {
            var item = items.next();
            if (!(item instanceof FormItem) || !(item instanceof NamedElement named)) {
                continue;
            }
            String name = named.getName();
            if (item instanceof FormGroup group && group.getExtInfo() instanceof PageGroupExtInfo && page != null
                    && page.equals(name)) {
                if (selected != null) {
                    throw new IllegalArgumentException("Ambiguous form page: " + page);
                }
                selected = group;
            }
            if (item instanceof FormField field && name != null && samples.containsKey(name)
                    && fields.putIfAbsent(name, field) != null) {
                throw new IllegalArgumentException("Ambiguous sample field: " + name);
            }
        }
        if (page != null) {
            if (selected == null || !(selected.eContainer() instanceof FormGroup parent)
                    || !(parent.getExtInfo() instanceof PagesGroupExtInfo)) {
                throw new IllegalArgumentException("Page not found in a pages group: " + page);
            }
            stagePage(selected);
        }
        samples.forEach((name, text) -> {
            FormField field = fields.get(name);
            if (field == null || !(field.getExtInfo() instanceof InputFieldExtInfo input)) {
                throw new IllegalArgumentException("Sample requires an input field: " + name);
            }
            for (String language : java.util.List.of("ru", "en")) {
                input.getInputHint().put(language, text);
            }
        });
    }

    private static void stagePage(FormGroup selected) {
        FormGroup cursor = selected;
        while (cursor != null) {
            if (cursor.getExtInfo() instanceof PageGroupExtInfo
                    && cursor.eContainer() instanceof FormItemContainer pages) {
                // The renderer uses the first page for the initial frame. This transient
                // ordering is local to the rollback transaction, including ancestor pages.
                int index = pages.getItems().indexOf(cursor);
                if (index > 0) {
                    pages.getItems().move(0, index);
                }
            }
            cursor = cursor.eContainer() instanceof FormGroup parent ? parent : null;
        }
    }

    private static void applyTheme(IThemeProjection projection, Request request, CompatibilityMode compatibility)
            throws ReflectiveOperationException {
        var bundle = Platform.getBundle(THEME_BUNDLE);
        if (bundle == null) {
            throw new IllegalStateException("EDT form presentation bundle is unavailable");
        }
        var concrete = bundle.loadClass(THEME_PACKAGE + "HippoThemeTaxi");
        var base = bundle.loadClass(THEME_PACKAGE + "AbstractHippoTheme");
        var theme = concrete.getConstructor(boolean.class, LFTargetPlatform.class, ClientInterfaceVariant.class,
                CompatibilityMode.class).newInstance(request.theme() == ClientInterfaceTheme.ECIT_DARK,
                        PLATFORM, request.variant(), compatibility);
        IThemeProjection.class.getMethod("setHippoTheme", base).invoke(projection, theme);
    }

    private static CommandInterfaceMapping commandMapping(FormPreviewContext nativeModel)
            throws ReflectiveOperationException {
        var mapping = new FormCommandInterfaceMapping(nativeModel.form(), nativeModel.model(), nativeModel.manager());
        Object injector = EdtPluginInjectorLocator.formInjector();
        var injectorType = injector.getClass().getClassLoader().loadClass("com.google.inject.Injector");
        injectorType.getMethod("injectMembers", Object.class).invoke(injector, mapping);
        var controller = new MappingController();
        controller.register(mapping);
        return controller.getMappingRoot(CommandInterfaceMapping.class);
    }
}
