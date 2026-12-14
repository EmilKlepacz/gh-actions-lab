package com.example.testing;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.awaitility.Awaitility.await;

/** Launches packaged services in separate JVMs, captures logs and waits for HTTP readiness before returning. */
class ServiceJvms implements AutoCloseable {
    static final Path ROOT = Path.of(System.getProperty("basedir", "."), "../..").toAbsolutePath().normalize();
    static final List<String> SERVICES = List.of("expense", "budget", "notification");
    private static final Pattern STARTED = Pattern.compile("Tomcat started on port (\\d+)");
    private final Path directory;
    private final TestProcesses processes = new TestProcesses(null);

    ServiceJvms(Path directory) {
        this.directory = directory;
    }

    String start(String service, Path jar, String broker, String profile, int port, Map<String, String> database)
            throws Exception {
        Path log = directory.resolve(service + ".log");
        var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx256m", "-jar", jar.toAbsolutePath().toString(), "--server.address=127.0.0.1",
                "--server.port=" + port, "--spring.profiles.active=" + profile,
                "--spring.kafka.bootstrap-servers=" + broker, "--spring.output.ansi.enabled=never")
                .directory(directory.toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
        // An IntelliJ/shell datasource override must never direct test writes to a developer database.
        builder.environment().clear();
        builder.environment().putAll(database);
        var child = processes.start(builder);
        int boundPort = await().alias(service + " startup, see " + log).atMost(Duration.ofSeconds(120)).until(() -> {
            String output = Files.readString(log);
            if (!child.isAlive()) {
                throw new IllegalStateException(service + " exited: " + output);
            }
            var match = STARTED.matcher(output);
            return match.find() ? Integer.valueOf(match.group(1)) : null;
        }, value -> value != null);
        String url = "http://127.0.0.1:" + boundPort;
        Spending.ready(url);
        return url;
    }

    @Override
    public void close() throws Exception {
        processes.close();
    }
}
