// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.development;

import java.util.Map;
import java.util.Objects;

import com.codepilot1c.core.edt.runtime.EdtRuntimeService.AccessSettings;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** An operator-configured Enterprise login for one assigned test application. */
public final class TestClientAccess {
    private TestClientAccess() {}

    public static JsonObject addUserSchema(JsonObject schema) {
        schema.getAsJsonObject("properties").add("test_user", JsonParser.parseString("""
                {"type":"string","minLength":1,"maxLength":128,
                 "description":"Exact operator-configured Enterprise test user for this base UUID. Omit to use the application's saved access settings. Never pass a password."}
                """));
        return schema;
    }

    public static String requestedUser(Map<String, Object> request) {
        if (!request.containsKey("test_user")) return null;
        if (!(request.get("test_user") instanceof String user) || user.isBlank() || user.length() > 128
                || user.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("test_user must be an exact nonempty account name");
        }
        return user;
    }

    static AccessSettings configured(String requested, String baseUuid, Map<String, String> environment) {
        if (requested == null) return null;
        String password = environment.get("CODEPILOT_TESTCLIENT_PASSWORD");
        if (!requested.equals(environment.get("CODEPILOT_TESTCLIENT_USER"))
                || !Objects.equals(baseUuid, environment.get("CODEPILOT_TESTCLIENT_BASE_UUID"))
                || password == null) {
            throw new IllegalArgumentException("The requested test_user is not configured for this application UUID");
        }
        return AccessSettings.infobaseAuthentication(requested, password, null);
    }
}
