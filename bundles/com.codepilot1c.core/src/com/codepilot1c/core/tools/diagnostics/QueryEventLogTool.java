package com.codepilot1c.core.tools.diagnostics;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;


import com._1c.g5.v8.dt.platform.services.model.FileConnectionString;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.codepilot1c.core.edt.infobase.InfobasePaths;
import com.codepilot1c.core.edt.infobase.RegisteredInfobaseGateway;
import com.codepilot1c.core.edt.observability.StandaloneServerTarget;
import com.codepilot1c.core.edt.observability.eventlog.EventLogRecord;
import com.codepilot1c.core.edt.observability.eventlog.EventLogService;
import com.codepilot1c.core.edt.runtime.EdtRuntimeGateway;
import com.codepilot1c.core.logging.LogSanitizer;
import com.codepilot1c.core.tools.AbstractTool;
import com.codepilot1c.core.tools.ToolMeta;
import com.codepilot1c.core.tools.ToolParameters;
import com.codepilot1c.core.tools.ToolResult;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * Queries the 1C event log ({@code 1Cv8Log}) of a file infobase associated with
 * an EDT project — newest first, with severity/event/user/metadata/text filters.
 * Closes the "read the registration journal from the agent loop" gap: BSP-level
 * errors surface here when EDT diagnostics and test runs stay silent.
 */
@ToolMeta(name = "query_event_log", category = "diagnostics", tags = {"read-only", "infobase", "diagnostics"})
public class QueryEventLogTool extends AbstractTool {

    private static final String TOOL_NAME = "query_event_log"; //$NON-NLS-1$
    private static final int MAX_LIMIT = 500;
    private static final int RESPONSE_CHARACTERS = 40_000;

    private static final String SCHEMA = """
            {
              "type": "object",
              "properties": {
                "project": {"type": "string", "description": "EDT project with an associated file base or standalone server application"},
                "base_uuid": {"type": "string", "description": "Optional UUID that must match the selected base"},
                "application_id": {"type": "string", "minLength": 1, "description": "Exact standalone application ID from get_standalone_server_status. Omit for a directly associated file base."},
                "log_dir": {"type": "string", "description": "Optional path assertion. Use the base root or 1Cv8Log, or the exact standalone server data root or its log-data child."},
                "since": {"type": "string", "description": "Lower bound, ISO 2026-08-14T20:00:00 or literal 20260814200000"},
                "until": {"type": "string", "description": "Upper bound, same formats"},
                "last_minutes": {"type": "integer", "description": "Shortcut: since = now - last_minutes (ignored when since is set)"},
                "severity": {"type": "array", "items": {"type": "string"}, "description": "Any of Error, Warning, Information, Note (or codes E/W/I/N)"},
                "event_contains": {"type": "string"},
                "user_contains": {"type": "string"},
                "metadata_contains": {"type": "string"},
                "text_contains": {"type": "string", "description": "Substring over comment, data value and data presentation"},
                "limit": {"type": "integer", "description": "Max records to return, default 50, cap 500"},
                "offset": {"type": "integer", "minimum": 0, "maximum": 10000}
              },
              "required": ["project"],
              "additionalProperties": false
            }
            """; //$NON-NLS-1$

    private final EventLogService service;
    private final BaseLookup baseLookup;
    private final StandaloneLookup standaloneLookup;

    public QueryEventLogTool() {
        this(new EventLogService(), new RegisteredInfobaseGateway()::resolveAssociatedBase);
    }

    QueryEventLogTool(EventLogService service, BaseLookup baseLookup) {
        this(service, baseLookup, (project, application) -> {
            var target = StandaloneServerTarget.resolve(new EdtRuntimeGateway(), project, application);
            return new StandaloneJournal(target.base().getUuid(), target.serverDataPath(), target.binding());
        });
    }

    QueryEventLogTool(EventLogService service, BaseLookup baseLookup, StandaloneLookup standaloneLookup) {
        this.service = service;
        this.baseLookup = baseLookup;
        this.standaloneLookup = standaloneLookup;
    }

    @FunctionalInterface
    interface BaseLookup {
        InfobaseReference resolve(String project, String uuid);
    }

    @FunctionalInterface
    interface StandaloneLookup {
        StandaloneJournal resolve(String project, String application) throws Exception;
    }

    record StandaloneJournal(UUID base, Path data, String binding) { }

    @Override
    public String getDescription() {
        return "Read the 1C registration journal of an associated file infobase or an exact EDT standalone application. "
                + "Classic .lgf/.lgp format, newest-first filtering and pagination. Check scan_partial "
                + "before treating an empty page as evidence that no matching event occurred.";
    }

    @Override
    public String getParameterSchema() {
        return SCHEMA;
    }

    @Override
    protected CompletableFuture<ToolResult> doExecute(ToolParameters params) {
        return CompletableFuture.supplyAsync(() -> {
            String opId = LogSanitizer.newId("evlog");
            try {
                String project = params.requireString("project");
                String uuid = asString(params.getRaw().get("base_uuid"));
                String application = asString(params.getRaw().get("application_id"));
                if (params.getRaw().containsKey("application_id")) {
                    if (application.isEmpty()) throw new IllegalArgumentException("application_id must be nonempty");
                    return standaloneJournal(opId, project, application, uuid, params);
                }
                InfobaseReference base = baseLookup.resolve(project, uuid);
                if (!(base.getConnectionString() instanceof FileConnectionString fileConnection)) {
                    return failure(opId, "SERVER_LOG_UNSUPPORTED", "Select an associated file infobase");
                }
                UUID baseUuid = base.getUuid();
                String connection = fileConnection.asConnectionString();
                Path database = InfobasePaths.absolute(fileConnection.getFile());
                Path logDir = database.resolve("1Cv8Log");
                if (!matchesAssertedDirectory(params, database, logDir)) {
                    return failure(opId, "LOG_DIR_MISMATCH", "log_dir must identify the associated file infobase");
                }
                EventLogService.Query query = buildQuery(params.getRaw(), params);
                EventLogService.Result result = service.query(database, query);
                InfobaseReference current = baseLookup.resolve(project, uuid);
                if (!(current.getConnectionString() instanceof FileConnectionString)
                        || !baseUuid.equals(current.getUuid())
                        || !InfobasePaths.connectionIdentity(connection).equals(
                                InfobasePaths.connectionIdentity(current.getConnectionString().asConnectionString()))) {
                    return failure(opId, "EVENT_LOG_TARGET_CHANGED", "The EDT project application changed during the query");
                }
                JsonObject payload = response(query, result);
                payload.addProperty("base_uuid", baseUuid.toString());
                payload.addProperty("log_dir", logDir.toString());
                return ToolResult.success(payload.toString(), ToolResult.ToolResultType.CODE, payload);
            } catch (UnsupportedOperationException e) {
                return failure(opId, "SQLITE_LOG_FORMAT", "SQLite event logs are outside the classic reader");
            } catch (IllegalArgumentException e) {
                return failure(opId, "INVALID_ARGUMENT", e.getMessage());
            } catch (Exception e) {
                return failure(opId, "EVENT_LOG_READ_FAILED", "Cannot read the associated journal: " + e.getMessage());
            }
        });
    }

    private ToolResult standaloneJournal(String opId, String project, String application, String uuid,
            ToolParameters params) throws Exception {
        StandaloneJournal target = standaloneLookup.resolve(project, application);
        if (!uuid.isEmpty() && !target.base().equals(UUID.fromString(uuid))) {
            return failure(opId, "EVENT_LOG_BASE_MISMATCH", "base_uuid differs from the selected standalone application");
        }
        Path logDir = target.data().resolve("log-data");
        if (!matchesAssertedDirectory(params, target.data(), logDir)) {
            return failure(opId, "LOG_DIR_MISMATCH", "log_dir must identify the selected standalone application");
        }
        EventLogService.Query query = buildQuery(params.getRaw(), params);
        EventLogService.Result result = service.queryDirectory(target.data(), logDir, query);
        if (!target.equals(standaloneLookup.resolve(project, application))) {
            return failure(opId, "EVENT_LOG_TARGET_CHANGED", "The standalone application changed during the query");
        }
        JsonObject payload = response(query, result);
        payload.addProperty("base_uuid", target.base().toString());
        payload.addProperty("log_dir", logDir.toString());
        payload.addProperty("application_id", application);
        payload.addProperty("target_binding_sha256", target.binding());
        return ToolResult.success(payload.toString(), ToolResult.ToolResultType.CODE, payload);
    }

    private static boolean matchesAssertedDirectory(ToolParameters params, Path root, Path directory) {
        String explicit = asString(params.getRaw().get("log_dir"));
        if (explicit.isEmpty()) return true;
        Path asserted = Path.of(explicit);
        return asserted.isAbsolute() && Set.of(root, directory).contains(asserted.normalize());
    }

    static JsonObject response(EventLogService.Query query, EventLogService.Result result) {
        JsonObject payload = new JsonObject();
        JsonArray records = new JsonArray();
        int remaining = RESPONSE_CHARACTERS;
        boolean clipped = false;
        for (EventLogRecord event : result.records) {
            JsonObject row = event.toJson();
            int size = row.toString().length() + 1;
            if (size > remaining && !records.isEmpty()) {
                clipped = true;
                break;
            }
            if (size > remaining) {
                row = new JsonObject();
                row.addProperty("ts", event.dateIso);
                row.addProperty("severity", event.severity);
                row.addProperty("truncated", true);
                size = row.toString().length() + 1;
            }
            records.add(row);
            remaining -= size;
        }
        payload.add("records", records);
        payload.addProperty("returned", records.size());
        payload.addProperty("matched", result.matched);
        payload.addProperty("scanned", result.scanned);
        payload.addProperty("partitions_scanned", result.partitionsScanned);
        boolean moreRecords = clipped || result.hasMore;
        int nextOffset = query.offset + records.size();
        boolean limitReached = moreRecords && nextOffset > EventLogService.MAX_OFFSET;
        payload.addProperty("has_more", moreRecords && !limitReached);
        payload.addProperty("pagination_limit_hit", limitReached);
        if (limitReached) {
            payload.addProperty("pagination_hint", "Narrow the time range or filters to continue within the offset limit.");
        } else if (moreRecords) {
            payload.addProperty("next_offset", nextOffset);
        }
        payload.addProperty("scan_cap_hit", result.scanCapHit);
        payload.addProperty("partial_tail", result.partialTail);
        payload.addProperty("skipped_undecodable", result.skippedUndecodable);
        payload.addProperty("latest_decoded_timestamp", result.latestDecodedTimestamp);
        payload.addProperty("scan_partial", result.scanCapHit || result.partialTail || result.skippedUndecodable > 0);
        return payload;
    }

    private static EventLogService.Query buildQuery(Map<String, Object> raw, ToolParameters params) {
        EventLogService.Query q = new EventLogService.Query();
        q.sinceRaw = parseMoment(asString(raw.get("since"))); //$NON-NLS-1$
        q.untilRaw = parseMoment(asString(raw.get("until"))); //$NON-NLS-1$
        int lastMinutes = params.optInt("last_minutes", 0); //$NON-NLS-1$
        if (q.sinceRaw == 0 && lastMinutes > 0) {
            q.sinceRaw = literalMinutesAgo(lastMinutes);
        }
        q.severities = parseSeverities(raw.get("severity")); //$NON-NLS-1$
        q.eventContains = asString(raw.get("event_contains")); //$NON-NLS-1$
        q.userContains = asString(raw.get("user_contains")); //$NON-NLS-1$
        q.metadataContains = asString(raw.get("metadata_contains")); //$NON-NLS-1$
        q.textContains = asString(raw.get("text_contains")); //$NON-NLS-1$
        q.limit = Math.min(Math.max(params.optInt("limit", 50), 1), MAX_LIMIT); //$NON-NLS-1$
        q.offset = Math.max(params.optInt("offset", 0), 0);
        if (q.sinceRaw > 0 && q.untilRaw > 0 && q.sinceRaw > q.untilRaw) {
            throw new IllegalArgumentException("since must not be later than until");
        } //$NON-NLS-1$
        return q;
    }

    /** Journal timestamps use the platform's local wall-clock time. */
    static long parseMoment(String value) {
        if (value == null || value.isBlank()) {
            return 0;
        }
        if (!value.matches("\\d{8}|\\d{14}|\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2}")) {
            throw new IllegalArgumentException("Specify an 8/14-digit journal timestamp or ISO local date and time");
        }
        String digits = value.replaceAll("\\D", "");
        if (digits.length() == 8) {
            digits += "000000";
        }
        try {
            java.time.LocalDateTime.parse(digits, java.time.format.DateTimeFormatter
                    .ofPattern("uuuuMMddHHmmss").withResolverStyle(java.time.format.ResolverStyle.STRICT));
        } catch (java.time.DateTimeException e) {
            throw new IllegalArgumentException("Invalid journal timestamp: " + value, e);
        }
        return Long.parseLong(digits);
    }

    private static long literalMinutesAgo(int minutes) {
        java.time.LocalDateTime t = java.time.LocalDateTime.now().minusMinutes(minutes);
        return t.getYear() * 10_000_000_000L + t.getMonthValue() * 100_000_000L
                + t.getDayOfMonth() * 1_000_000L + t.getHour() * 10_000L
                + t.getMinute() * 100L + t.getSecond();
    }

    private static Set<String> parseSeverities(Object value) {
        if (!(value instanceof List<?> list) || list.isEmpty()) {
            return null;
        }
        Set<String> out = new HashSet<>();
        for (Object item : list) {
            String s = String.valueOf(item).strip();
            if (s.length() == 1) {
                s = EventLogRecord.decodeSeverity(s.toUpperCase(Locale.ROOT));
            } else {
                s = normalizeSeverityName(s);
            }
            if (s != null && !s.isEmpty()) {
                out.add(s);
            }
        }
        return out.isEmpty() ? null : out;
    }

    private static String normalizeSeverityName(String s) {
        switch (s.toLowerCase(Locale.ROOT)) {
        case "error": case "ошибка": return "Error"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        case "warning": case "предупреждение": return "Warning"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        case "information": case "информация": return "Information"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        case "note": case "примечание": return "Note"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        default: return s;
        }
    }

    private ToolResult failure(String opId, String code, String message) {
        JsonObject error = new JsonObject();
        error.addProperty("op_id", opId); //$NON-NLS-1$
        error.addProperty("tool", TOOL_NAME); //$NON-NLS-1$
        error.addProperty("code", code); //$NON-NLS-1$
        error.addProperty("message", message); //$NON-NLS-1$
        return ToolResult.failure("[" + code + "] " + message + "\n" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + error.toString());
    }

    private static String asString(Object value) {
        return value == null ? "" : String.valueOf(value).strip(); //$NON-NLS-1$
    }
}
