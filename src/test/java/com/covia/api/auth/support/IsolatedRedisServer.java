package com.covia.api.auth.support;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

public final class IsolatedRedisServer implements AutoCloseable {

    private final Process process;
    private final int port;

    private IsolatedRedisServer(Process process, int port) {
        this.process = process;
        this.port = port;
    }

    public static IsolatedRedisServer start(Path directory) throws Exception {
        int port;
        try (var socket = new ServerSocket(0, 0, InetAddress.getByName("127.0.0.1"))) {
            port = socket.getLocalPort();
        }
        String executable = System.getenv().getOrDefault("REDIS_SERVER", "redis-server");
        Path log = directory.resolve("redis.log");
        Process process;
        try {
            process = new ProcessBuilder(executable,
                    "--bind", "127.0.0.1", "--port", String.valueOf(port),
                    "--save", "", "--appendonly", "no", "--daemonize", "no",
                    "--dir", directory.toString())
                    .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        } catch (IOException ex) {
            throw new IllegalStateException(
                    "Redis integration tests require redis-server on PATH or the REDIS_SERVER executable path.", ex);
        }
        var server = new IsolatedRedisServer(process, port);
        try {
            await().atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(25)).until(() -> {
                assertThat(process.isAlive()).as("redis-server log: %s", Files.readString(log)).isTrue();
                return Files.readString(log).contains("Ready to accept connections");
            });
            return server;
        } catch (Exception | AssertionError ex) {
            server.close();
            throw ex;
        }
    }

    public int port() {
        return port;
    }

    @Override
    public void close() throws InterruptedException {
        process.destroy();
        if (!process.waitFor(5, TimeUnit.SECONDS)) {
            process.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
        }
    }
}
