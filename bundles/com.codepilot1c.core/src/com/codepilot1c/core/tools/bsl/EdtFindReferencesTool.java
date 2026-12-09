package com.codepilot1c.core.tools.bsl;
import com.codepilot1c.core.tools.ToolResult;
import com.codepilot1c.core.tools.ToolParameters;
import com.codepilot1c.core.tools.ToolMeta;
import com.codepilot1c.core.tools.AbstractTool;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

import com.google.gson.Gson;

import com.codepilot1c.core.edt.ast.EdtAstException;
import com.codepilot1c.core.edt.ast.EdtAstServices;
import com.codepilot1c.core.edt.ast.FindReferencesRequest;
import com.codepilot1c.core.edt.ast.MarkdownRenderer;
import com.codepilot1c.core.edt.ast.MetadataDependencyGraph;
import com.codepilot1c.core.edt.ast.ReferenceSearchResult;
import com.codepilot1c.core.edt.runtime.EdtToolException;
import com.codepilot1c.core.tools.metadata.EdtRegisterMovementMap;

/**
 * Internal EDT AST reference-search tool.
 */
@ToolMeta(name = "edt_find_references", category = "bsl", tags = {"read-only", "workspace", "edt"})
public class EdtFindReferencesTool extends AbstractTool {

    private static final Gson GSON = new Gson();

    private static final String SCHEMA = """
            {
              "type": "object",
              "properties": {
                "projectName": {"type": "string", "description": "EDT project name"},
                "objectFqn": {"type": "string", "description": "Metadata object FQN to resolve semantically, for example Catalog.Products."},
                "limit": {"type": "integer", "description": "Maximum number of semantic references to return (default 100, max 1000). The result reports whether additional distinct references exist."},
                "mode": {"type": "string", "enum": ["references", "dependencies", "register_map"], "description": "references finds indexed usages. dependencies returns project-local metadata links, cycles and partial reasons. register_map returns recorder membership, BSL evidence, source locations and Mermaid for one accumulation register without opening or querying a database."},
                "direction": {"type": "string", "enum": ["in", "out", "both"], "default": "both"},
                "depth": {"type": "integer", "minimum": 1, "maximum": 5, "default": 2},
                "maxNodes": {"type": "integer", "minimum": 1, "maximum": 1000, "default": 100},
                "maxEdges": {"type": "integer", "minimum": 1, "maximum": 2000, "default": 300}
              },
              "required": ["projectName", "objectFqn"]
            }
            """; //$NON-NLS-1$

    private final MarkdownRenderer markdownRenderer = new MarkdownRenderer();

    @Override
    public String getDescription() {
        return "Находит семантические ссылки на объект EDT и строит карту регистра накопления."; //$NON-NLS-1$
    }

    @Override
    public String getParameterSchema() {
        return SCHEMA;
    }

    @Override
    protected CompletableFuture<ToolResult> doExecute(ToolParameters params) {
        return CompletableFuture.supplyAsync(() -> {
            Map<String, Object> parameters = params.getRaw();
            try {
                FindReferencesRequest request = FindReferencesRequest.fromParameters(parameters);
                if ("register_map".equals(parameters.get("mode"))) {
                    return new EdtRegisterMovementMap().collect(request);
                }
                if ("dependencies".equals(parameters.get("mode"))) {
                    var direction = MetadataDependencyGraph.Direction.valueOf(parameters.getOrDefault("direction", "both")
                            .toString().toUpperCase(java.util.Locale.ROOT));
                    var options = new MetadataDependencyGraph.Options(direction, integer(parameters, "depth", 2),
                            integer(parameters, "maxNodes", 100), integer(parameters, "maxEdges", 300));
                    var graph = GSON.toJsonTree(EdtAstServices.getInstance().dependencyGraph(request, options)).getAsJsonObject();
                    return ToolResult.success(graph.toString(), ToolResult.ToolResultType.SEARCH_RESULTS, graph);
                }
                ReferenceSearchResult result = EdtAstServices.getInstance().findReferences(request);
                return ToolResult.success(markdownRenderer.renderReferences(result), ToolResult.ToolResultType.SEARCH_RESULTS,
                        GSON.toJsonTree(result).getAsJsonObject());
            } catch (EdtAstException e) {
                return ToolResult.failure(e.getCode().name() + ": " + e.getMessage()); //$NON-NLS-1$
            } catch (EdtToolException e) {
                return ToolResult.failure(e.getCode().name() + ": " + e.getMessage()); //$NON-NLS-1$
            } catch (IllegalArgumentException e) {
                return ToolResult.failure("INVALID_ARGUMENT: " + e.getMessage());
            } catch (Exception e) {
                return ToolResult.failure("INTERNAL_ERROR: " + e.getMessage()); //$NON-NLS-1$
            }
        });
    }

    private static int integer(Map<String, Object> arguments, String name, int fallback) {
        if (!arguments.containsKey(name)) return fallback;
        Object value = arguments.get(name);
        if (!(value instanceof Number number)) throw new IllegalArgumentException(name + " must be an integer");
        try {
            return new java.math.BigDecimal(number.toString()).intValueExact();
        } catch (ArithmeticException | NumberFormatException invalid) {
            throw new IllegalArgumentException(name + " must be an integer");
        }
    }
}
