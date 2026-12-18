package com.example.demo;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.*;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.List;

public class EndpointHealthChecker {
    public static void checkAll(List<String> urls, Path logFile) throws IOException, InterruptedException {
        StringBuilder report = new StringBuilder();

        try (HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .build()) {
            for (String url : urls) {
                String status;
                try {
                    HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                            .timeout(Duration.ofSeconds(3))
                            .GET()
                            .build();
                    HttpResponse<Void> response =
                            client.send(request, HttpResponse.BodyHandlers.discarding());

                    int code = response.statusCode();
                    if (code >= 200 && code <= 299) {
                        status = "UP (" + code + ")";
                    } else {
                        status = "DOWN (" + code + ")";
                    }
                } catch (HttpTimeoutException e) {
                    status = "TIMEOUT";
                } catch (IOException e) {
                    status = "ERROR";
                }
                report.append(url).append(" -> ").append(status).append(System.lineSeparator());
            }
        }

        Path parent = logFile.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(logFile, report.toString(), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new
                InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/ok", ex -> { ex.sendResponseHeaders(200, -1);
            ex.close(); });
        server.createContext("/fail", ex -> { ex.sendResponseHeaders(503,
                -1); ex.close(); });
        server.createContext("/slow", ex -> {
            try { Thread.sleep(4000); } catch (InterruptedException ignored)
            {}
            ex.close();
        });
        server.start();
        int closedPort;
        try (ServerSocket tmp = new ServerSocket(0)) { closedPort =
                tmp.getLocalPort(); }

        Path log = Path.of("logs", "health.log");
        try {
            int port = server.getAddress().getPort();
            List<String> urls = List.of(
                    "http://127.0.0.1:" + port + "/ok",
                    "http://127.0.0.1:" + port + "/fail",
                    "http://127.0.0.1:" + port + "/slow",
                    "http://127.0.0.1:" + closedPort + "/down"
            );
            checkAll(urls, log);
            if (Files.exists(log)) {
                System.out.println(Files.readString(log,
                        StandardCharsets.UTF_8));
            }
        } finally {
            Files.deleteIfExists(log);
            server.stop(0);
        }
    }
}