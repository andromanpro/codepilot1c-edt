// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.mcp.host;

import java.util.*;

/** Small discovery surface; canonical calls still pass through the original MCP dispatcher. */
public final class McpCompactSurface {
    private McpCompactSurface() {}
    public static final List<String> GROUPS=List.of("status","search","inspect","edit","diff","check","run","debug","task","help");
    private static final Map<String,String> DESCRIPTIONS=Map.of(
        "status","Read readiness and status. Empty call reads edt_bridge_status. Use help for one operation contract.",
        "search","Search code, symbols and metadata. Request operations/contracts from edt.help; pass canonical op and its args.",
        "inspect","Read EDT models, forms and source structure; schemas are loaded through edt.help only when needed.",
        "edit","Change sources/metadata through existing EDT operations. Original validation tokens, previews and authorization still apply.",
        "diff","Compare and merge using existing native plans. Applying a merge still requires its exact saved plan/hash.",
        "check","Run existing checks and diagnostics. Read the chosen operation contract before starting checks that update/run a database.",
        "run","One direct UI attempt with op=ui (prepare, verified batch, report, owned cleanup); details by ui_run_id. Prepare once with op=prepare (durable idempotency_key, explicit project/base_uuid); then status by preparation_id and cleanup preview/hash. Execute existing runtime operations. op=route returns a read-only native/TestClient/Vanessa plan; it never launches/updates a base or retries a mutation. For code/query/data prefer Native; UI prefers direct TestClient with managed Python; Vanessa covers unsupported UI or explicit scenarios. Unknown outcomes block switching.",
        "debug","Inspect and control the EDT debugger with the original commands and target identity checks.",
        "task","Wait for jobs, read durable results, manage task sessions and cleanup only their owned resources. DONE alone is not business success.",
        "help","Discover compact groups, list operations or read exact contracts. Start with {\"args\":{\"action\":\"catalog\"}}. For a single contract use args.op, and for up to eight contracts use args.ops.");
    private static final int MAX_HELP_PAGE_SIZE = 50;
    private static final Map<String,Object> HELP_PROPERTIES = Map.of("args", Map.of(
            "type", "object", "additionalProperties", false,
            "not", Map.of("required", List.of("op", "ops")),
            "allOf", List.of(
                    helpActionFields("contract", Map.of("oneOf",
                            List.of(Map.of("required", List.of("op")), Map.of("required", List.of("ops"))))),
                    helpActionFields("contracts", Map.of("required", List.of("ops")))),
            "properties", Map.of(
                    "action", Map.of("type", "string", "enum",
                            List.of("catalog", "operations", "contract", "contracts", "list"),
                            "description", "Optional: inferred from op or ops; list is an alias for operations"),
                    "group", Map.of("type", "string", "description", "Optional group from the catalog, such as edt.inspect",
                            "maxLength", 256),
                    "op", Map.of("type", "string", "description", "Exact operation name for action=contract",
                            "maxLength", 256),
                    "ops", Map.of("type", "array", "description", "Exact operation names for a batch of contracts",
                            "items", Map.of("type", "string", "minLength", 1, "maxLength", 256),
                            "minItems", 1, "maxItems", 8, "uniqueItems", true),
                    "filter", Map.of("type", "string", "description", "Substring of the operation name for action=operations",
                            "maxLength", 256),
                    "offset", Map.of("type", "integer", "minimum", 0, "maximum", Integer.MAX_VALUE, "default", 0),
                    "limit", Map.of("type", "integer", "minimum", 1, "maximum", Integer.MAX_VALUE, "default", 20,
                            "description", "Requested page size; returns at most 50 operations"))));

    private static Map<String, Object> helpActionFields(String action, Map<String, Object> fields) {
        return Map.of("if", Map.of("required", List.of("action"),
                        "properties", Map.of("action", Map.of("const", action))),
                "then", fields);
    }
    public static String group(Map<String,Object> definition){
        String n=(String)definition.get("name");if(n.equals("route"))return "run";
        boolean readOnly=Boolean.TRUE.equals(definition.get("_compact_read_only"))||definition.get("annotations") instanceof Map<?,?> a && Boolean.TRUE.equals(a.get("readOnlyHint"));
        if(n.startsWith("edt_task_")||Set.of("edt_operation_status","edt_result").contains(n))return "task";
        if(n.contains("breakpoint")||n.contains("debug")||n.contains("variables")||n.contains("stack_trace")||n.contains("step_into")||n.contains("step_over")||n.contains("step_out")||n.contains("resume")||n.contains("run_to_line"))return "debug";
        if(n.startsWith("edt_runtime_")||n.startsWith("edt_runner_")||n.startsWith("edt_development_run_")||Set.of("edt_update_control","edt_ui_run","edt_test_client","edt_data_assert","edt_test_data","qa_run","edt_launch_app").contains(n))return "run";
        if(n.contains("compare")||n.startsWith("edt_merge_"))return "diff";
        if(n.contains("check")||n.contains("diagnostic")||n.contains("validate")||n.equals("get_problem_summary"))return "check";
        if(readOnly&&(n.contains("status")||n.endsWith("_state")||n.equals("edt_ready")||n.equals("edt_session_summary")||n.equals("edt_agent_metrics")))return "status";
        if(readOnly&&(n.contains("search")||n.contains("find")||n.equals("grep")||n.equals("glob")||n.contains("references")))return "search";
        return readOnly?"inspect":"edit";
    }
    public static boolean isFacade(String name){return name!=null&&name.startsWith("edt.")&&GROUPS.contains(name.substring(4));}
    public static List<Map<String,Object>> definitions(List<Map<String,Object>> legacy){
        var result=new ArrayList<Map<String,Object>>();
        for(String g:GROUPS){
            var members=legacy.stream().filter(d->group(d).equals(g)).toList();
            if(!g.equals("help")&&members.isEmpty())continue;
            if(g.equals("help")&&legacy.isEmpty())continue;
            boolean readOnly=g.equals("help")||members.stream().allMatch(d->Boolean.TRUE.equals(d.get("_compact_read_only"))||d.get("annotations") instanceof Map<?,?> a&&Boolean.TRUE.equals(a.get("readOnlyHint")));
            var properties = g.equals("help") ? HELP_PROPERTIES : Map.of(
                    "op", Map.of("type", "string", "description",
                            "Canonical operation name from edt.help; route is a special read-only run plan"),
                    "args", Map.of("type", "object", "description", "Exact arguments from that operation contract"));
            result.add(Map.of("name","edt."+g,"description",DESCRIPTIONS.get(g),"inputSchema",Map.of("type","object","additionalProperties",false,"properties",properties),"annotations",Map.of("readOnlyHint",readOnly,"destructiveHint",!readOnly,"openWorldHint",true)));
        }
        return result;
    }
    public record Invocation(String operation,Map<String,Object> arguments){}
    @SuppressWarnings("unchecked") public static Invocation decode(String facade,Map<String,Object> request,List<Map<String,Object>> legacy){
        if(!isFacade(facade))throw new IllegalArgumentException("Unknown compact entry");
        rejectUnknown(request, Set.of("op", "args"), "");
        String g=facade.substring(4);Object raw=request.get("args");if(raw!=null&&!(raw instanceof Map<?,?>))throw new IllegalArgumentException("args must be an object");
        Map<String,Object> args=raw==null?Map.of():new LinkedHashMap<>((Map<String,Object>)raw);
        Object value=request.get("op");if(value!=null&&!(value instanceof String))throw new IllegalArgumentException("op must be text");
        String op=(String)value;
        if(g.equals("help")){
            if(op!=null)throw new IllegalArgumentException(
                    "Pass only args to edt.help, for example {\"args\":{\"action\":\"catalog\"}}. For one contract, put its operation name in args.op.");
            return new Invocation("@help",args);
        }
        if(op==null&&g.equals("status"))op="edt_bridge_status";
        if(op==null){if(!args.isEmpty())throw new IllegalArgumentException("Select op before passing args");return new Invocation("@help",Map.of("action","operations","group",g));}
        if(g.equals("run")&&op.equals("route"))return new Invocation("@route",args);
        if(g.equals("run")&&op.equals("ui"))op="edt_ui_run";
        if(g.equals("run")&&op.equals("prepare"))op="edt_runtime_prepare";
        String operation=op;var target=legacy.stream().filter(d->operation.equals(d.get("name"))).findFirst().orElseThrow(()->new IllegalArgumentException("Operation is unavailable or not exposed: "+operation));
        if(!group(target).equals(g))throw new IllegalArgumentException("Use edt."+group(target)+" for "+operation);
        if (target.get("inputSchema") instanceof Map<?, ?> schema
                && Boolean.FALSE.equals(schema.get("additionalProperties"))
                && !schema.containsKey("patternProperties")
                && schema.get("properties") instanceof Map<?, ?> properties) {
            rejectUnknown(args, properties.keySet().stream().map(String.class::cast).toList(), "args.");
        }
        return new Invocation(op,args);
    }
    public static Map<String,Object> help(Map<String,Object> args,List<Map<String,Object>> legacy){
        rejectUnknown(args, Set.of("action", "group", "op", "ops", "filter", "offset", "limit"), "args.");
        String defaultAction = args.containsKey("ops") ? "contracts" : args.containsKey("op") ? "contract" : "catalog";
        String action=text(args,"action",defaultAction),filter=text(args,"filter","");
        String groupArgument = text(args, "group", null);
        String g = isFacade(groupArgument) ? groupArgument.substring(4) : groupArgument;
        if(g!=null&&(!GROUPS.contains(g)||g.equals("help")))throw new IllegalArgumentException("Unknown operation group");
        if (action.equals("list")) action = "operations";
        if (args.containsKey("op") && args.containsKey("ops")) {
            throw new IllegalArgumentException("Use args.op for a single contract or args.ops for a batch");
        }
        if (action.equals("contract") && args.containsKey("ops")) action = "contracts";
        var discoverable=new ArrayList<>(legacy);if(legacy.stream().anyMatch(d->group(d).equals("run")))discoverable.add(McpRuntimeRouting.definition());
        if (args.containsKey("ops") && !action.equals("contracts")) {
            throw new IllegalArgumentException("args.ops requires args.action=contracts; use args.op for a single contract");
        }
        if(action.equals("catalog"))return Map.of("groups",definitions(legacy).stream().map(d->Map.of("name",d.get("name"),"description",d.get("description"))).toList(),"legacy_operation_count",legacy.size(),"routing",McpRuntimeRouting.policy());
        if (action.equals("contract")) {
            return contract(text(args, "op", null), g, discoverable);
        }
        if (action.equals("contracts")) {
            return contracts(args, g, discoverable);
        }
        if(!action.equals("operations"))throw new IllegalArgumentException("Unknown help action");
        int offset = integer(args, "offset", 0, 0, Integer.MAX_VALUE);
        int limit = Math.min(integer(args, "limit", 20, 1, Integer.MAX_VALUE), MAX_HELP_PAGE_SIZE);
        var matches=discoverable.stream().filter(d->(g==null||g.equals(group(d)))&&((String)d.get("name")).contains(filter)).sorted(Comparator.comparing(d->(String)d.get("name"))).toList();
        var rows=matches.stream().skip(offset).limit(limit).map(d->{String description=String.valueOf(d.get("description"));return Map.of("entry","edt."+group(d),"op",d.get("name"),"summary",description.substring(0,Math.min(160,description.length())));}).toList();
        return Map.of("operations",rows,"total",matches.size(),"offset",offset,"limit",limit,
                "has_more",(long)offset+rows.size()<matches.size());
    }
    private static Map<String,Object> contracts(Map<String,Object> args, String group,
                                                List<Map<String,Object>> discoverable) {
        if (args.containsKey("op") || !(args.get("ops") instanceof List<?> operations)
                || operations.isEmpty() || operations.size() > 8) {
            throw new IllegalArgumentException("Pass 1 to 8 exact operation names in ops");
        }
        var results = new ArrayList<Map<String,Object>>();
        var selected = new HashSet<>();
        for (Object value : operations) {
            if (!(value instanceof String operation) || operation.isBlank() || operation.length() > 256) {
                throw new IllegalArgumentException("Each operation name must be bounded text");
            }
            var result = contract(operation, group, discoverable);
            if (!selected.add(result.get("op"))) {
                throw new IllegalArgumentException("Duplicate operation: " + operation);
            }
            results.add(result);
        }
        return Map.of("contracts", List.copyOf(results));
    }

    private static Map<String,Object> contract(String operation, String group,
                                               List<Map<String,Object>> discoverable) {
        if (operation == null) {
            throw new IllegalArgumentException("op required for a contract");
        }
        String selected = switch (operation) {
            case "prepare" -> "edt_runtime_prepare";
            case "ui" -> "edt_ui_run";
            default -> operation;
        };
        var definition = discoverable.stream().filter(tool -> selected.equals(tool.get("name"))).findFirst()
                .orElseThrow(() -> {
                    var visibleNames = discoverable.stream().filter(tool -> group == null || group.equals(group(tool)))
                            .map(tool -> (String) tool.get("name")).toList();
                    String close = closestArgument(selected, visibleNames);
                    Map<String,Object> next = close == null ? operationsPage(group, "", 0, MAX_HELP_PAGE_SIZE)
                            : Map.of("action", "contract", "op", close);
                    return new HelpCorrection("Operation unavailable or not exposed: " + selected, next);
                });
        String actualGroup = group(definition);
        if (group != null && !actualGroup.equals(group)) {
            throw new IllegalArgumentException("Operation " + selected + " is in edt." + actualGroup);
        }
        var contract = new LinkedHashMap<>(definition);
        contract.remove("_compact_read_only");
        return Map.of("entry", "edt." + actualGroup, "op", selected, "contract", contract);
    }

    private static Map<String,Object> operationsPage(String group, String filter, int offset, int limit) {
        var next = new LinkedHashMap<String,Object>();
        next.put("action", "operations");
        if (group != null) next.put("group", group);
        if (!filter.isEmpty()) next.put("filter", filter);
        next.put("offset", offset);
        next.put("limit", limit);
        return next;
    }

    static final class HelpCorrection extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
        private final Map<String,Object> nextCall;

        HelpCorrection(String message, Map<String,Object> nextArgs) {
            super(message);
            nextCall = Map.of("tool", "edt.help", "arguments", Map.of("args", Map.copyOf(nextArgs)));
        }

        Map<String,Object> nextCall() { return nextCall; }
    }

    private static void rejectUnknown(Map<String, Object> arguments, Collection<String> allowed, String prefix) {
        Optional<String> unknown = arguments.keySet().stream().filter(key -> !allowed.contains(key)).sorted().findFirst();
        if (unknown.isEmpty()) return;
        String key = unknown.get();
        String names = allowed.stream().sorted().limit(16).collect(java.util.stream.Collectors.joining(", "));
        String closest = closestArgument(key, allowed);
        throw new IllegalArgumentException("Unknown parameter " + prefix + key.substring(0, Math.min(80, key.length()))
                + (closest == null ? "" : "; use " + prefix + closest)
                + ". Allowed parameters: " + names + (allowed.size() > 16 ? ", …" : ""));
    }

    private static String closestArgument(String key, Collection<String> allowed) {
        if (key.length() < 3 || key.length() > 80) return null;
        String best = null;
        int bestDistance = 3;
        String normalized = key.toLowerCase(Locale.ROOT).replace("_", "");
        for (String candidate : allowed.stream().sorted().toList()) {
            int distance = argumentDistance(normalized, candidate.toLowerCase(Locale.ROOT).replace("_", ""));
            if (distance < bestDistance) {
                best = candidate;
                bestDistance = distance;
            } else if (distance == bestDistance) {
                best = null;
            }
        }
        return best;
    }

    private static int argumentDistance(String left, String right) {
        int[] row = new int[right.length() + 1];
        for (int j = 0; j < row.length; j++) row[j] = j;
        for (int i = 1; i <= left.length(); i++) {
            int diagonal = row[0];
            row[0] = i;
            for (int j = 1; j < row.length; j++) {
                int previous = row[j];
                row[j] = Math.min(Math.min(row[j - 1], previous) + 1,
                        diagonal + (left.charAt(i - 1) == right.charAt(j - 1) ? 0 : 1));
                diagonal = previous;
            }
        }
        return row[right.length()];
    }

    static String text(Map<String,Object>a,String k,String fallback){Object v=a.get(k);if(v==null)return fallback;if(!(v instanceof String s)||s.length()>256)throw new IllegalArgumentException(k+" must be bounded text");return s;}
    static int integer(Map<String,Object> args, String key, int fallback, int min, int max) {
        if (!args.containsKey(key)) return fallback;
        Object value = args.get(key);
        if (!(value instanceof Number number)) throw new IllegalArgumentException(key + " must be an integer");
        try {
            int result = new java.math.BigDecimal(number.toString()).intValueExact();
            if (result >= min && result <= max) return result;
        } catch (ArithmeticException notAnInteger) {
            throw new IllegalArgumentException(key + " must be an integer in " + min + ".." + max, notAnInteger);
        }
        throw new IllegalArgumentException(key + " outside bounds " + min + ".." + max);
    }
}
