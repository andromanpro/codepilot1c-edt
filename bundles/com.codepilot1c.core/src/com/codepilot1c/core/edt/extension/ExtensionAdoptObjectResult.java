package com.codepilot1c.core.edt.extension;

import com.codepilot1c.core.edt.metadata.EdtMetadataService.CommittedExport;

/**
 * Result of adopting metadata object into extension project.
 */
public record ExtensionAdoptObjectResult(
        String extensionProject,
        String baseProject,
        String sourceObjectFqn,
        String adoptedObjectFqn,
        String kind,
        String name,
        boolean alreadyAdopted,
        boolean updated,
        boolean repairedTypedLink,
        CommittedExport export
) {
}
