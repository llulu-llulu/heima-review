package com.hmdp.dining.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Before;
import org.junit.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;

import java.util.Map;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.ArrayList;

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
        when(model.embedBounded("refund")).thenReturn(json.createArrayNode().add(1.0));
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

    @Test public void budgetedRerankCapsCandidatesAndKeepsRrfWhenProviderTimesOut() {
        Map<String,String> docs = new LinkedHashMap<>();
        docs.put("a", "refund policy");
        var points = json.createArrayNode();
        List<String> denseIds = new ArrayList<>();
        for (int i = 0; i < 19; i++) {
            String id = "d" + i;
            docs.put(id, "delivery fee " + i);
            denseIds.add(id);
        }
        denseIds.add("a");
        denseIds.forEach(id -> points.addObject().put("id", id));
        doReturn(docs).when(knowledge).corpus(7L);
        qdrant.expect(requestTo("http://test/collections/dining_knowledge_v1/points/search"))
                .andRespond(withSuccess(json.createObjectNode().set("result", points).toString(), MediaType.APPLICATION_JSON));
        when(model.rerankBounded(eq("refund"), anyList(), eq(5), anyLong()))
                .thenThrow(new ResourceAccessException("timeout"));

        Map<String,Object> result = knowledge.search(7, "refund", "budgeted", 5);

        verify(model).rerankBounded(eq("refund"), argThat(candidates -> candidates.size() == 10), eq(5),
                longThat(ms -> ms >= 50 && ms <= 700));
        assertEquals("bm25+dense+rrf", result.get("strategy"));
        assertEquals(true, result.get("rerankAttempted"));
        assertEquals(5, ((List<?>)result.get("references")).size());
        qdrant.verify();
    }

    @Test public void budgetedEmbeddingFailureReturnsLexicalEvidenceWithoutReranking() {
        when(model.embedBounded("refund")).thenThrow(new ResourceAccessException("timeout"));
        Map<String,Object> result = knowledge.search(7, "refund", "budgeted", 5);
        assertEquals("bm25+budget", result.get("strategy"));
        assertEquals(false, result.get("rerankAttempted"));
        assertEquals(1, ((List<?>)result.get("references")).size());
        verify(model, never()).rerankBounded(anyString(), anyList(), anyInt(), anyLong());
        qdrant.verify();
    }

    @Test public void budgetedHybridUsesBoundedEmbeddingAndNeverReranksDisagreement() {
        denseRanks("b", "a");
        ReflectionTestUtils.setField(knowledge, "retrievalMode", "hybrid-budgeted");
        Map<String,Object> result = knowledge.search(7, "refund");
        assertEquals("bm25+dense+rrf", result.get("strategy"));
        assertEquals(false, result.get("rerankAttempted"));
        verify(model).embedBounded("refund");
        verify(model, never()).rerank(anyString(), anyList(), anyInt());
        verify(model, never()).rerankBounded(anyString(), anyList(), anyInt(), anyLong());
        qdrant.verify();
    }

    @Test public void boundedHybridReportsFallbackWhenProviderRejectsTrafficOrIsUnavailable() {
        when(model.embedBounded("refund")).thenThrow(
                new HttpClientErrorException(HttpStatus.TOO_MANY_REQUESTS),
                new HttpServerErrorException(HttpStatus.SERVICE_UNAVAILABLE));
        for (int i = 0; i < 2; i++) {
            Map<String,Object> result = knowledge.search(7, "refund", "hybrid-budgeted", 5);
            assertEquals("bm25+budget", result.get("strategy"));
            assertEquals(false, result.get("rerankAttempted"));
            assertEquals(1, ((List<?>)result.get("references")).size());
        }
        qdrant.verify();
    }

    @Test public void cachedHybridReusesAValidatedEmbeddingOnlyForTheSameShopAndQuery() {
        doReturn(Map.of("a", "refund policy", "b", "delivery fee")).when(knowledge).corpus(8L);
        qdrant.expect(org.springframework.test.web.client.ExpectedCount.times(3),
                        requestTo("http://test/collections/dining_knowledge_v1/points/search"))
                .andRespond(withSuccess("{\"result\":[{\"id\":\"a\"}]}", MediaType.APPLICATION_JSON));
        assertEquals(false, knowledge.search(7, "refund", "hybrid-budgeted-cached", 5).get("embeddingCacheHit"));
        assertEquals(true, knowledge.search(7, "refund", "hybrid-budgeted-cached", 5).get("embeddingCacheHit"));
        assertEquals(false, knowledge.search(8, "refund", "hybrid-budgeted-cached", 5).get("embeddingCacheHit"));
        verify(model, times(2)).embedBounded("refund");
        qdrant.verify();
    }
}
