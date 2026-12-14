package com.example.testing;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Tracks test subprocesses and runs cleanup on close or JVM shutdown, including optional Compose teardown. */
final class TestProcesses implements AutoCloseable {
    private final List<Process> children = new ArrayList<>();
    private final ProcessBuilder teardown;
    private final Thread shutdownHook;
    private boolean closed;

    TestProcesses(ProcessBuilder teardown) {
        this.teardown = teardown;
        shutdownHook = new Thread(() -> {
            try {
                close();
            } catch (Exception ex) {
                ex.printStackTrace(System.err);
            }
        }, "kafka-test-cleanup");
        Runtime.getRuntime().addShutdownHook(shutdownHook);
    }

    synchronized Process start(ProcessBuilder builder) throws IOException {
        if (closed) {
            throw new IllegalStateException("Kafka test is shutting down");
        }
        var child = builder.start();
        children.add(child);
        return child;
    }

    @Override
    public synchronized void close() throws Exception {
        if (closed) {
            return;
        }
        for (var child : children) {
            if (child.isAlive()) {
                // A provisioning script can still be running docker compose up. Stop it before down.
                var descendants = child.descendants().toList();
                child.destroyForcibly();
                descendants.forEach(ProcessHandle::destroyForcibly);
                child.waitFor();
            }
        }
        if (teardown != null) {
            var down = teardown.start();
            if (!down.waitFor(90, TimeUnit.SECONDS)) {
                down.descendants().forEach(ProcessHandle::destroyForcibly);
                down.destroyForcibly().waitFor();
                throw new IOException("Timed out removing the Kafka test project");
            }
            if (down.exitValue() != 0) {
                throw new IOException("Docker Compose teardown exited with " + down.exitValue());
            }
        }
        closed = true;
        try {
            Runtime.getRuntime().removeShutdownHook(shutdownHook);
        } catch (IllegalStateException shuttingDown) {
            // The JVM has already started its hooks.
        }
    }
}
