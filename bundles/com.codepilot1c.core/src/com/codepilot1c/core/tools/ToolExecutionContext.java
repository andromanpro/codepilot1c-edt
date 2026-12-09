/*
 * Copyright (c) 2024 Example
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, version 3.
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package com.codepilot1c.core.tools;

import java.util.Objects;

import com.codepilot1c.core.tools.file.InitialFileCreationTracker;

import com.codepilot1c.core.agent.profiles.AgentCapability;
import com.codepilot1c.core.agent.profiles.AgentProfile;
import com.codepilot1c.core.agent.profiles.ProfileCapabilities;

/**
 * Immutable caller context carried explicitly across asynchronous tool calls.
 *
 * @param parentProfileId profile of the agent invoking the tool
 * @param delegationCeiling strongest child capability the parent may create
 * @param delegationDepth current delegation depth
 * @param projectPath project captured by the owning view for this turn
 * @param sessionId session captured by the owning view for this turn
 * @param initialFileCreation optional host-owned first-creation scope for one worker attempt
 */
public record ToolExecutionContext(
        String parentProfileId,
        AgentCapability delegationCeiling,
        int delegationDepth,
        String projectPath,
        String sessionId,
        InitialFileCreationTracker initialFileCreation) {

    private static final String UNSCOPED_PROFILE = ""; //$NON-NLS-1$
    private static final ToolExecutionContext UNSCOPED =
            new ToolExecutionContext(UNSCOPED_PROFILE, AgentCapability.MUTATING, 0, "", ""); //$NON-NLS-1$ //$NON-NLS-2$
    private static final ToolExecutionContext DIRECT_MCP_HOST =
            new ToolExecutionContext("mcp-host", AgentCapability.MUTATING, 0); //$NON-NLS-1$

    /** Compatibility constructor for callers without an assigned first-creation scope. */
    public ToolExecutionContext(String parentProfileId, AgentCapability delegationCeiling, int delegationDepth,
            String projectPath, String sessionId) {
        this(parentProfileId, delegationCeiling, delegationDepth, projectPath, sessionId, null);
    }

    /** Compatibility constructor for callers that do not own a view/session identity. */
    public ToolExecutionContext(
            String parentProfileId, AgentCapability delegationCeiling, int delegationDepth) {
        this(parentProfileId, delegationCeiling, delegationDepth, "", ""); //$NON-NLS-1$ //$NON-NLS-2$
    }

    public ToolExecutionContext {
        Objects.requireNonNull(parentProfileId, "parentProfileId"); //$NON-NLS-1$
        Objects.requireNonNull(delegationCeiling, "delegationCeiling"); //$NON-NLS-1$
        projectPath = projectPath == null ? "" : projectPath; //$NON-NLS-1$
        sessionId = sessionId == null ? "" : sessionId; //$NON-NLS-1$
        if (delegationDepth < 0) {
            throw new IllegalArgumentException("delegationDepth must not be negative"); //$NON-NLS-1$
        }
    }

    /**
     * Compatibility context for legacy callers without a profile scope.
     *
     * @return fail-open unscoped context
     */
    public static ToolExecutionContext unscoped() {
        return UNSCOPED;
    }

    /** Context assigned by the MCP router after its exposure and permission checks. */
    public static ToolExecutionContext directMcpHost() {
        return DIRECT_MCP_HOST;
    }

    /** Identifies host routing independently of any user-configurable profile ID. */
    public boolean isDirectMcpHost() {
        return this == DIRECT_MCP_HOST;
    }

    /**
     * Creates a context from the trusted parent profile.
     *
     * @param parentProfile parent agent profile
     * @param delegationDepth current delegation depth
     * @return scoped context
     */
    public static ToolExecutionContext of(AgentProfile parentProfile, int delegationDepth) {
        Objects.requireNonNull(parentProfile, "parentProfile"); //$NON-NLS-1$
        String parentProfileId = parentProfile.getId();
        if (parentProfileId == null || parentProfileId.isBlank()) {
            throw new IllegalArgumentException("parent profile id must not be blank"); //$NON-NLS-1$
        }
        return new ToolExecutionContext(
                parentProfileId,
                ProfileCapabilities.delegationCeiling(parentProfile),
                delegationDepth,
                "", //$NON-NLS-1$
                ""); //$NON-NLS-1$
    }

    /** Creates a scoped context with the per-view identity captured for one turn. */
    public static ToolExecutionContext of(
            AgentProfile parentProfile, int delegationDepth,
            String projectPath, String sessionId) {
        ToolExecutionContext profileContext = of(parentProfile, delegationDepth);
        return new ToolExecutionContext(
                profileContext.parentProfileId,
                profileContext.delegationCeiling,
                profileContext.delegationDepth,
                projectPath,
                sessionId);
    }

    /**
     * Returns whether this context carries a caller profile.
     *
     * @return {@code true} for scoped calls, including MCP host calls
     */
    public boolean isScoped() {
        return !UNSCOPED_PROFILE.equals(parentProfileId);
    }

    /** Returns whether a view explicitly bound this execution to a project or session. */
    public boolean hasProjectIdentity() {
        return !projectPath.isBlank() || !sessionId.isBlank();
    }
}
