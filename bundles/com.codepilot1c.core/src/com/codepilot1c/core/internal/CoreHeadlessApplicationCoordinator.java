/*
 * Copyright (c) 2024 Example
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, version 3.
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package com.codepilot1c.core.internal;

import java.util.concurrent.CountDownLatch;
import java.util.function.Supplier;

import com.codepilot1c.core.mcp.host.McpHostManager;

/**
 * Core lifecycle adapter used by {@link HeadlessApplication} in a real Eclipse runtime.
 */
public final class CoreHeadlessApplicationCoordinator implements HeadlessApplicationCoordinator {

    private final CountDownLatch stopLatch;
    private final Runnable edtBootstrap;
    private final Runnable edtShutdown;
    private final Supplier<McpHostManager.ApplicationHostLease> hostStarter;
    private McpHostManager.ApplicationHostLease applicationHost;
    private boolean runtimeStarted;
    private boolean stopRequested;
    private RuntimeException stopFailure;

    /** Creates the production coordinator backed by the core plug-in lifecycle. */
    public CoreHeadlessApplicationCoordinator() {
        this(new CountDownLatch(1), new EdtRuntimeBootstrap()::activate,
                VibeCorePlugin::startHeadlessMcpHost, new HeadlessWorkspaceShutdown());
    }

    CoreHeadlessApplicationCoordinator(
            CountDownLatch stopLatch,
            Runnable edtBootstrap,
            Supplier<McpHostManager.ApplicationHostLease> hostStarter) {
        this(stopLatch, edtBootstrap, hostStarter, () -> { });
    }

    CoreHeadlessApplicationCoordinator(
            CountDownLatch stopLatch,
            Runnable edtBootstrap,
            Supplier<McpHostManager.ApplicationHostLease> hostStarter,
            Runnable edtShutdown) {
        this.stopLatch = stopLatch;
        this.edtBootstrap = edtBootstrap;
        this.hostStarter = hostStarter;
        this.edtShutdown = edtShutdown;
    }

    @Override
    public synchronized void start() {
        if (stopRequested) {
            throw new IllegalStateException("Headless application has already been stopped"); //$NON-NLS-1$
        }
        if (applicationHost == null) {
            try {
                edtBootstrap.run();
                runtimeStarted = true;
            } catch (RuntimeException e) {
                throw new IllegalStateException("Failed to bootstrap EDT runtime services", e); //$NON-NLS-1$
            }
            try {
                applicationHost = hostStarter.get();
            } catch (RuntimeException e) {
                throw new IllegalStateException("Failed to start headless MCP host", e); //$NON-NLS-1$
            }
            if (applicationHost == null) {
                throw new IllegalStateException("Headless MCP host did not return an application lease"); //$NON-NLS-1$
            }
        }
    }

    @Override
    public void awaitStop() throws InterruptedException {
        stopLatch.await();
        synchronized (this) {
            if (stopFailure != null) {
                throw stopFailure;
            }
        }
    }

    @Override
    public synchronized void stop() {
        stopRequested = true;
        try {
            if (applicationHost != null) {
                applicationHost.close();
                applicationHost = null;
            }
            if (runtimeStarted) {
                edtShutdown.run();
                runtimeStarted = false;
            }
        } catch (RuntimeException | Error e) {
            if (stopFailure == null) {
                stopFailure = new IllegalStateException("Failed to stop headless MCP host", e); //$NON-NLS-1$
            }
        } finally {
            stopLatch.countDown();
        }
        if (stopFailure != null) {
            throw stopFailure;
        }
    }
}
