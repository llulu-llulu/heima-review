package com.hmdp.ai.service;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** A deliberately separate entry point. The application server, jobs and DB clients are not packaged. */
public final class GuideServer {
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(6)
                    .maxNumberLength(30).maxStringLength(4096).build()).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    private static final int MAX_BODY = 4096;
    private final PublicCatalog catalog;

    private GuideServer(Path data) throws IOException {
        catalog = new PublicCatalog(JSON.readTree(data.toFile()));
    }

    public static void main(String[] args) throws IOException {
        GuideServer guide = new GuideServer(Path.of(args[0]));
        String bind = args.length == 2 && "--container".equals(args[1]) ? "0.0.0.0" : "127.0.0.1";
        HttpServer http = HttpServer.create(new InetSocketAddress(bind, 8088), 32);
        ThreadPoolExecutor threads = new ThreadPoolExecutor(4, 4, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(32), new ThreadPoolExecutor.CallerRunsPolicy());
        http.setExecutor(threads);
        http.createContext("/", guide::handle);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            http.stop(1);
            threads.shutdown();
        }));
        http.start();
        System.out.println("Sample catalog ready on port 8088.");
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> result = new HashMap<>();
        if (raw == null || raw.isEmpty()) return result;
        if (raw.length() > 2048) throw new IllegalArgumentException();
        for (String part : raw.split("&")) {
            String[] item = part.split("=", 2);
            if (item.length != 2 || result.size() >= 6) throw new IllegalArgumentException();
            String value = URLDecoder.decode(item[1], StandardCharsets.UTF_8);
            if (result.putIfAbsent(item[0], value) != null) throw new IllegalArgumentException();
        }
        return result;
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            String path = exchange.getRequestURI().getRawPath();
            String method = exchange.getRequestMethod();
            boolean recommend = "/api/ai/agent/recommend-shop".equals(path);
            boolean ask = "/api/ai/shop/ask".equals(path);
            if (!(ask || recommend ? "POST" : "GET").equals(method)) {
                error(exchange, 405, "演示环境不支持此操作");
                return;
            }
            Object data;
            if (ask || recommend) {
                String type = exchange.getRequestHeaders().getFirst("Content-Type");
                if (type == null || !"application/json".equalsIgnoreCase(type.split(";", 2)[0].trim())) {
                    error(exchange, 415, "请使用 JSON");
                    return;
                }
                byte[] input = exchange.getRequestBody().readNBytes(MAX_BODY + 1);
                if (input.length > MAX_BODY) {
                    error(exchange, 413, "内容过长");
                    return;
                }
                data = catalog.answer(recommend, JSON.readTree(input));
            } else if ("/healthz".equals(path)) {
                data = "ready";
            } else {
                data = catalog.read(path, query(exchange.getRequestURI().getRawQuery()));
            }
            send(exchange, 200, Map.of("success", true, "data", data));
        } catch (IllegalArgumentException | JsonProcessingException e) {
            error(exchange, 400, "请检查输入参数");
        } catch (NoSuchElementException e) {
            error(exchange, 404, "未找到该演示内容");
        } catch (RuntimeException e) {
            // Do not log the request, visitor input, cookies or response bodies.
            System.err.println("Catalog request failed: " + e.getClass().getSimpleName());
            error(exchange, 500, "服务暂时不可用");
        } finally {
            exchange.close();
        }
    }

    private static void error(HttpExchange exchange, int status, String message) throws IOException {
        send(exchange, status, Map.of("success", false, "errorMsg", message));
    }

    private static void send(HttpExchange exchange, int status, Object result) throws IOException {
        byte[] data = JSON.writeValueAsBytes(result);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, data.length);
        exchange.getResponseBody().write(data);
    }
}
