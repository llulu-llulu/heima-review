package com.hmdp.dining.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.web.client.ResourceAccessException;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class BailianDeadlineTest {
    @Test public void deadlineIncludesASlowResponseBody() throws IOException {
        HttpServer provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        CountDownLatch bodyStarted = new CountDownLatch(1);
        provider.createContext("/compatible-mode/v1/embeddings", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream body = exchange.getResponseBody()) {
                for (int i = 0; i < 16; i++) {
                    body.write(' ');
                    body.flush();
                    bodyStarted.countDown();
                    Thread.sleep(150);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        provider.start();
        try {
            BailianGateway gateway = new BailianGateway(new RestTemplateBuilder(), new ObjectMapper(),
                    "http://127.0.0.1:" + provider.getAddress().getPort(), "fixture", "unused");
            long start = System.nanoTime();
            assertThrows(ResourceAccessException.class, () -> gateway.embedBounded("test"));
            assertEquals(0, bodyStarted.getCount());
            assertTrue("client should leave before the complete response body",
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 1800);
        } finally {
            provider.stop(0);
        }
    }
}
