package com.codepilot1c.core.edt.forms;

import java.util.Map;

import com.codepilot1c.core.edt.metadata.EdtMetadataService;

/**
 * Dedicated service layer for EDT managed form operations.
 */
public class EdtFormService {

    private final EdtMetadataService metadataService;

    public EdtFormService() {
        this(new EdtMetadataService());
    }

    EdtFormService(EdtMetadataService metadataService) {
        this.metadataService = metadataService;
    }

    public CreateFormResult createForm(CreateFormRequest request) {
        return metadataService.createForm(request);
    }

    public Map<String, Object> copyManagedForm(String project, String source, String targetOwner,
            String name, String plan, boolean allowSupportedObjectEdit) {
        return metadataService.copyManagedForm(project, source, targetOwner, name, plan, allowSupportedObjectEdit);
    }

    public UpdateFormModelResult updateFormModel(UpdateFormModelRequest request) {
        return metadataService.updateFormModel(request);
    }

    public FormRecipeResult applyFormRecipe(FormRecipeRequest request) {
        return metadataService.applyFormRecipe(request);
    }

    public InspectFormLayoutResult inspectFormLayout(InspectFormLayoutRequest request) {
        return metadataService.inspectFormLayout(request);
    }
}
