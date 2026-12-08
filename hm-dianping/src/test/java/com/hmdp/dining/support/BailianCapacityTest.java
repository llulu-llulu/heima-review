package com.hmdp.dining.support;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.web.client.ResourceAccessException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class BailianCapacityTest {
    @Test public void excessWorkIsRejectedAndCapacityReturnsAfterTheProviderRecovers() throws Exception {
        int capacity = 16;
        CountDownLatch admitted = new CountDownLatch(capacity);
        CountDownLatch recovered = new CountDownLatch(1);
        AtomicInteger providerCalls = new AtomicInteger();
        RestTemplateBuilder builder = new RestTemplateBuilder().additionalInterceptors((request, body, execution) -> {
            providerCalls.incrementAndGet();
            admitted.countDown();
            try {
                if (!recovered.await(6, TimeUnit.SECONDS)) throw new IOException("fixture did not recover");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("fixture interrupted", e);
            }
            MockClientHttpResponse response = new MockClientHttpResponse(
                    "{\"results\":[{\"index\":0}]}".getBytes(StandardCharsets.UTF_8), HttpStatus.OK);
            response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
            return response;
        });
        ExecutorService callers = Executors.newFixedThreadPool(capacity);
        BailianGateway gateway = new BailianGateway(builder, "http://unused", "fixture", "unused");
        try {
            List<Future<JsonNode>> inFlight = new ArrayList<>();
            for (int i = 0; i < capacity; i++) {
                inFlight.add(callers.submit(() -> gateway.rerankBounded("held", List.of("policy"), 1, 5000)));
            }
            assertTrue(admitted.await(3, TimeUnit.SECONDS));
            ResourceAccessException rejection = assertThrows(ResourceAccessException.class,
                    () -> gateway.rerankBounded("overflow", List.of("policy"), 1, 5000));
            assertTrue(NestedExceptionUtils.getMostSpecificCause(rejection) instanceof RejectedExecutionException);
            assertEquals(capacity, providerCalls.get());

            recovered.countDown();
            for (Future<JsonNode> request : inFlight) assertEquals(1, request.get(3, TimeUnit.SECONDS).size());
            assertEquals(1, afterHandoff(gateway).size());
            assertEquals(capacity + 1, providerCalls.get());
        } finally {
            recovered.countDown();
            callers.shutdownNow();
            gateway.closeBoundedRequests();
        }
    }

    private JsonNode afterHandoff(BailianGateway gateway) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        while (true) {
            try {
                return gateway.rerankBounded("after recovery", List.of("policy"), 1, 5000);
            } catch (ResourceAccessException e) {
                if (!(NestedExceptionUtils.getMostSpecificCause(e) instanceof RejectedExecutionException)
                        || System.nanoTime() >= until) throw e;
                // Completion is visible to the caller before the worker re-enters the handoff queue.
                Thread.sleep(5);
            }
        }
    }
}
