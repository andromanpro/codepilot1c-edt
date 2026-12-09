// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.infobase;
import java.io.IOException;
import java.util.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import com.google.gson.*;

/** Durable association-only claims. An interrupted SDK change is never automatically repeated. */
public final class InfobaseBindingService {
    public interface Gateway {
        Map<String,Object> describe(String project,String uuid)throws Exception;
        List<Map<String,Object>> list(String filter,int offset,int limit)throws Exception;
        Map<String,Object> bind(String project,String uuid,Map<String,Object> expected,boolean primary)throws Exception;
    }
    private static final Gson JSON=new GsonBuilder().serializeNulls().setObjectToNumberStrategy(ToNumberPolicy.BIG_DECIMAL).create();
    private static final Object CLAIM_LOCK=new Object();
    private static final String PRIMARY_UUID = "primary_uuid";
    private static final String REQUEST = "request";
    private static final String BEFORE = "before";
    private static final String CONFIGURATION_UPDATED = "configuration_updated";
    private static final String DATABASE_STARTED = "database_started";
    private static final String RESULT = "result";
    private static final String STATE = "state";
    private static final String BINDING_VERIFIED = "binding_verified";
    private static final String OUTCOME_UNKNOWN = "outcome_unknown";
    private static final String PROJECT = "project";
    private static final String BASE_UUID = "base_uuid";
    private static final String SET_PRIMARY = "set_primary";
    private static final String REPLACE_PRIMARY = "replace_primary";
    private static final String TERMINAL = "terminal";
    private static final String TARGET_IDENTITY_SHA256 = "target_identity_sha256";
    private final Gateway gateway;private final Path root;
    public InfobaseBindingService() {this(new RegisteredInfobaseGateway());}
    private InfobaseBindingService(RegisteredInfobaseGateway g){this(g,g.bindingRoot());}
    public InfobaseBindingService(Gateway gateway,Path root){this.gateway=gateway;this.root=root;}
    private static String required(Map<String,Object>a,String k){Object v=a.get(k);if(!(v instanceof String s)||s.isBlank()||s.length()>256)throw new IllegalArgumentException(k+" required");return s;}
    private static boolean flag(Map<String,Object>a,String k,boolean fallback){if(!a.containsKey(k))return fallback;if(!(a.get(k) instanceof Boolean b))throw new IllegalArgumentException(k+" must be boolean");return b;}
    private static Map<String,Object> request(Map<String,Object>a){
        String project = required(a, PROJECT);
        String uuid = required(a, BASE_UUID);
        UUID parsedUuid;
        try {
            parsedUuid = UUID.fromString(uuid);
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException("Canonical base_uuid required", error);
        }
        if (!parsedUuid.toString().equals(uuid)) {
            throw new IllegalArgumentException("Canonical base_uuid required");
        }
        return Map.of(PROJECT,project,BASE_UUID,uuid,SET_PRIMARY,flag(a,SET_PRIMARY,true),REPLACE_PRIMARY,flag(a,REPLACE_PRIMARY,false));
    }
    static void validateTarget(Map<String,Object> state,Map<String,Object> a){
        String project = (String) a.get(PROJECT);
        String uuid = (String) a.get(BASE_UUID);
        if(!(state.get("owners") instanceof List<?> owners)||owners.stream().anyMatch(x->!project.equals(x)))throw new IllegalStateException("BASE_OWNED_BY_ANOTHER_PROJECT: explicit reassignment is a separate operation");
        if (Boolean.TRUE.equals(a.get(SET_PRIMARY)) && !Boolean.TRUE.equals(a.get(REPLACE_PRIMARY))
                && state.get(PRIMARY_UUID) instanceof String current && !current.isBlank() && !uuid.equals(current)) {
            throw new IllegalStateException("PRIMARY_EXISTS: replace_primary=true required");
        }
    }
    private static Object canonical(Object v){if(v instanceof Map<?,?> m){var sorted=new TreeMap<String,Object>();m.forEach((k,x)->sorted.put(String.valueOf(k),canonical(x)));return sorted;}if(v instanceof List<?> l)return l.stream().map(InfobaseBindingService::canonical).toList();return v;}
    public Map<String,Object> preview(Map<String,Object>a)throws Exception{
        var args = request(a);
        synchronized (CLAIM_LOCK) {
            var state = gateway.describe((String) args.get(PROJECT), (String) args.get(BASE_UUID));
            validateTarget(state, args);
            var plan = new LinkedHashMap<String, Object>();
            plan.put(REQUEST, args);
            plan.put(BEFORE, state);
            plan.put(CONFIGURATION_UPDATED, false);
            plan.put("credentials_preserved", true);
            plan.put(DATABASE_STARTED, false);
            plan.put("registered_base_only", true);

            String hash = planHash(plan);
            boolean bindingPresent = Boolean.TRUE.equals(state.get("associated"))
                    && (!Boolean.TRUE.equals(args.get(SET_PRIMARY))
                            || args.get(BASE_UUID).equals(state.get(PRIMARY_UUID)));
            if (!bindingPresent && Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
                // Reopening a project can return it to the same unbound state.
                // Keep old receipts retrievable and require confirmation of a fresh preview.
                while (readReceipt(receipt(hash)).filter(saved -> verifiedCompletion(saved, args)).isPresent()) {
                    plan.put("previous_operation_id", hash);
                    hash = planHash(plan);
                }
            }
            plan.put("preview_sha256", hash);
            plan.put("dry_run", true);
            return plan;
        }
    }

    private static String planHash(Map<String, Object> plan) {
        return InfobasePaths.hash(JSON.toJson(canonical(plan)));
    }

    private static boolean verifiedCompletion(Map<?, ?> saved, Map<String, Object> request) {
        return request.equals(saved.get(REQUEST))
                && saved.get(RESULT) instanceof Map<?, ?> result
                && "completed".equals(result.get(STATE))
                && Boolean.TRUE.equals(result.get(BINDING_VERIFIED))
                && Boolean.FALSE.equals(result.get(OUTCOME_UNKNOWN));
    }
    public Map<String,Object> list(String filter,int offset,int limit)throws Exception{
        if (filter == null || filter.length() > 128 || offset < 0 || limit < 1 || limit > 50) {
            throw new IllegalArgumentException("Invalid inventory pagination");
        }
        var all = gateway.list(filter, offset, limit);
        var page = all.stream().skip(offset).limit(limit).toList();
        return Map.of("bases", page, "total", all.size(), "has_more", (long) offset + page.size() < all.size(),
                CONFIGURATION_UPDATED, false, DATABASE_STARTED, false);
    }
    private Path receipt(String hash)throws Exception{if(!hash.matches("[a-f0-9]{64}"))throw new IllegalArgumentException("Invalid preview hash");Files.createDirectories(root);if(Files.isSymbolicLink(root)||!root.toRealPath().equals(root.toAbsolutePath().normalize()))throw new IllegalStateException("Binding storage changed");return root.resolve(hash+".json");}
    private static Optional<Map<?, ?>> readReceipt(Path file) throws IOException {
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            return Optional.empty();
        }
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 65536) {
            throw new IllegalStateException("Binding receipt changed");
        }
        var saved = JSON.fromJson(Files.readString(file), LinkedHashMap.class);
        if (saved == null) {
            throw new IllegalStateException("Binding receipt is empty");
        }
        return Optional.of(saved);
    }
    private static void write(Path file, Map<String, Object> contents) throws IOException {
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        if (Files.isSymbolicLink(file) || Files.isSymbolicLink(temporary)) {
            throw new IllegalStateException("Binding storage changed");
        }
        Files.writeString(temporary, JSON.toJson(contents), StandardCharsets.UTF_8);
        Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
    @SuppressWarnings("unchecked") public Map<String,Object> apply(Map<String,Object>a)throws Exception{
        var args=request(a);String hash=required(a,"expected_preview_sha256");Path file=receipt(hash);
        synchronized(CLAIM_LOCK){
            var old = readReceipt(file);
            if (old.isPresent()) {
                var saved = old.get();
                if (!Objects.equals(saved.get(REQUEST), args)) {
                    throw new IllegalStateException("Preview hash belongs to another request");
                }
                if (saved.get(RESULT) instanceof Map<?, ?> priorResult) {
                    return new LinkedHashMap<>((Map<String, Object>) priorResult);
                }
                return Map.of(STATE, OUTCOME_UNKNOWN, OUTCOME_UNKNOWN, true, TERMINAL, true,
                        CONFIGURATION_UPDATED, false, "reason", "inspect_original_binding_operation");
            }
            var initial=gateway.describe((String)args.get(PROJECT),(String)args.get(BASE_UUID));
            var keys=List.of("project:"+args.get(PROJECT),"infobase:"+initial.get(TARGET_IDENTITY_SHA256));
            try(var lock=new InfobaseWorkflow(keys,p->{})){
                var plan=preview(args);if(!hash.equals(plan.get("preview_sha256")))throw new IllegalStateException("STALE_PREVIEW: binding context, primary or target changed");
                var operation = new LinkedHashMap<String, Object>();
                operation.put(REQUEST, args);
                operation.put(BEFORE, plan.get(BEFORE));
                operation.put(STATE, "claimed");
                write(file, operation);
                Map<String,Object> result;
                try{
                    var before = (Map<String, Object>) plan.get(BEFORE);
                    var actual = gateway.bind((String) args.get(PROJECT), (String) args.get(BASE_UUID), before,
                            Boolean.TRUE.equals(args.get(SET_PRIMARY)));
                    validateTarget(actual,args);
                    if (!Objects.equals(actual.get(PROJECT), args.get(PROJECT))
                            || !Objects.equals(actual.get(BASE_UUID), args.get(BASE_UUID))
                            || !Boolean.TRUE.equals(actual.get("associated"))
                            || !Objects.equals(actual.get("context"), before.get("context"))
                            || !Objects.equals(actual.get(TARGET_IDENTITY_SHA256), before.get(TARGET_IDENTITY_SHA256))
                            || (Boolean.TRUE.equals(args.get(SET_PRIMARY)) && !args.get(BASE_UUID).equals(actual.get(PRIMARY_UUID)))) {
                        throw new IllegalStateException("Binding result not verified");
                    }
                    result = new LinkedHashMap<>(Map.of(STATE, "completed", TERMINAL, true, OUTCOME_UNKNOWN, false,
                            BINDING_VERIFIED, true, CONFIGURATION_UPDATED, false, DATABASE_STARTED, false,
                            "credentials_preserved", true, "live_state", false));
                    result.put("binding", actual);
                } catch (Exception failure) {
                    result = Map.of(STATE, OUTCOME_UNKNOWN, TERMINAL, true, OUTCOME_UNKNOWN, true, BINDING_VERIFIED, false,
                            CONFIGURATION_UPDATED, false, "reason", "binding_may_be_partial_inspect_original_operation");
                }
                result=new LinkedHashMap<>(result);result.put("operation_id",hash);result.put(PROJECT,args.get(PROJECT));result.put(BASE_UUID,args.get(BASE_UUID));
                operation.put(RESULT, result);
                operation.put(STATE, result.get(STATE));
                write(file, operation);
                return result;
            }
        }
    }
}
