package com.example.testing;

import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.example.testing.ServiceJvms.ROOT;
import static org.assertj.core.api.Assertions.assertThat;

/** Manages an isolated Compose project, temporary credentials, SQL access and container/volume cleanup. */
class ComposeProject implements AutoCloseable {
    private final Map<String, String> env = new HashMap<>();
    private final Path temp;
    private final TestProcesses processes;

    ComposeProject(Path temp) throws Exception {
        this.temp = temp;
        for (int port : List.of(5432, 9092, 8081, 8082, 8083)) {
            try (var socket = new ServerSocket()) {
                socket.bind(new InetSocketAddress("127.0.0.1", port));
            }
        }
        env.put("COMPOSE_PROJECT_NAME", "kafka-it-" + UUID.randomUUID());
        for (String line : Files.readAllLines(ROOT.resolve(".env.example"))) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String[] entry = line.split("=", 2);
            env.put(entry[0], entry[0].endsWith("PASSWORD") ? UUID.randomUUID().toString() : entry[1]);
        }
        var down = command(composeArgs("down", "--volumes", "--remove-orphans")).inheritIO();
        processes = new TestProcesses(down);
    }

    private ProcessBuilder command(String... args) {
        var builder = new ProcessBuilder(args).directory(ROOT.toFile());
        builder.environment().putAll(env);
        return builder;
    }

    String run(String... args) throws Exception {
        var builder = command(args);
        Path output = Files.createTempFile(temp, "command-", ".log");
        // Keep stderr visible without mixing progress messages into JSON and SQL results.
        builder.redirectOutput(output.toFile()).redirectError(ProcessBuilder.Redirect.INHERIT);
        var process = processes.start(builder);
        assertThat(process.waitFor(10, TimeUnit.MINUTES)).as("timeout: %s", List.of(args)).isTrue();
        String result = Files.readString(output);
        assertThat(process.exitValue()).as("%s: %s", List.of(args), result).isZero();
        return result.strip();
    }

    private static String[] composeArgs(String... args) {
        var command = new ArrayList<>(List.of("docker", "compose", "-f", "compose.yml", "-f", "compose.kafka.yml"));
        command.addAll(List.of(args));
        return command.toArray(String[]::new);
    }

    String compose(String... args) throws Exception {
        return run(composeArgs(args));
    }

    void sql(String db, String statement) throws Exception {
        compose("exec", "-T", "postgres", "psql", "-U", "postgres", "-d", db,
                "-v", "ON_ERROR_STOP=1", "-Atc", statement);
    }

    Map<String, String> hostDatabase(String service) {
        String prefix = service.toUpperCase(java.util.Locale.ROOT) + "_DB_";
        return Map.of("DB_URL", "jdbc:postgresql://localhost:5432/" + service + "_db",
                "DB_USERNAME", env.get(prefix + "USERNAME"), "DB_PASSWORD", env.get(prefix + "PASSWORD"));
    }

    @Override
    public void close() throws Exception {
        processes.close();
    }
}
