package com.hmdp.dining.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Before;
import org.junit.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.ResourceAccessException;

import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

public class AdaptiveRetrievalTest {
    private final BailianGateway model = mock(BailianGateway.class);
    private final ObjectMapper json = new ObjectMapper();
    private MockRestServiceServer qdrant;
    private DiningKnowledge knowledge;

    @Before public void setup() {
        RestTemplateBuilder builder = new RestTemplateBuilder().additionalCustomizers(template ->
                qdrant = MockRestServiceServer.bindTo(template).build());
        knowledge = spy(new DiningKnowledge(null, null, model, builder, "http://test", false));
        ReflectionTestUtils.setField(knowledge, "retrievalMode", "adaptive");
        doReturn(Map.of("a", "refund policy", "b", "delivery fee")).when(knowledge).corpus(7L);
        when(model.enabled()).thenReturn(true);
        when(model.embed("refund")).thenReturn(json.createArrayNode().add(1.0));
    }

    private void denseRanks(String first, String second) {
        String response = "{\"result\":[{\"id\":\"" + first + "\"},{\"id\":\"" + second + "\"}]}";
        qdrant.expect(requestTo("http://test/collections/dining_knowledge_v1/points/search"))
                .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
    }

    @Test public void agreeingTopDocumentsSkipRerankThroughDefaultSearchEntry() {
        denseRanks("a", "b");
        Map<String,Object> result = knowledge.search(7, "refund");
        assertEquals("bm25+dense+rrf+agreement", result.get("strategy"));
        assertEquals(false, result.get("rerankAttempted"));
        verify(model, never()).rerank(anyString(), anyList(), anyInt());
        qdrant.verify();
    }

    @Test public void disagreementAndUnavailableProviderRemainVisibleInResult() {
        denseRanks("b", "a");
        when(model.rerank(eq("refund"), anyList(), eq(5))).thenThrow(new ResourceAccessException("offline"));
        Map<String,Object> result = knowledge.search(7, "refund");
        assertEquals("bm25+dense+rrf", result.get("strategy"));
        assertEquals(true, result.get("rerankAttempted"));
        verify(model).rerank(eq("refund"), anyList(), eq(5));
        qdrant.verify();
    }
}
