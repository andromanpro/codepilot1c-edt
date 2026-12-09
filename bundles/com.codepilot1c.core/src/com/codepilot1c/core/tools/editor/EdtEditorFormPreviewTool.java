// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.tools.editor;

import com.codepilot1c.core.tools.ToolMeta;

@ToolMeta(name = "edt_editor_form_preview", category = "workspace", tags = {"workspace", "edt"})
public final class EdtEditorFormPreviewTool extends AbstractEdtEditorTool {
    public EdtEditorFormPreviewTool() {
        super("form_preview",
                "With project and form_fqn, render a PNG using EDT's native offscreen form renderer without opening "
                + "an editor. Optional page is its exact element name. Set theme and sample_values for preview input "
                + "placeholders. With editor_id, list or reveal native elements in an already opened Form tab. "
                + "For editor_id mode capture=true adds a delayed screenshot. Runtime behavior requires a 1C test.",
                """
                {"type":"object","additionalProperties":false,"properties":{
                  "editor_id":{"type":"string"},"mode":{"type":"string","enum":["list","select"]},
                  "element_name":{"type":"string"},"element_id":{"type":"integer"},
                  "offset":{"type":"integer","minimum":0},"limit":{"type":"integer","minimum":1,"maximum":500},
                  "capture":{"type":"boolean"},"auto_restore":{"type":"boolean","default":true},
                  "project":{"type":"string","description":"Exact EDT project. Pair with form_fqn for offscreen PNG."},
                  "form_fqn":{"type":"string"},
                  "page":{"type":"string","description":"Exact internal name of the page to preview."},
                  "variant":{"type":"string","enum":["TAXI","VERSION8_5"],"default":"TAXI"},
                  "theme":{"type":"string","enum":["LIGHT","DARK"],"description":"DARK requires variant=VERSION8_5."},
                  "width":{"type":"integer","minimum":320,"maximum":2048},
                  "height":{"type":"integer","minimum":320,"maximum":2048},
                  "sample_values":{"type":"object","maxProperties":40,"additionalProperties":{"type":"string","maxLength":200},
                    "description":"Single-line test text by exact form input field name. Shown as placeholders in the preview."}
                },"required":[]}
                """);
    }
}
