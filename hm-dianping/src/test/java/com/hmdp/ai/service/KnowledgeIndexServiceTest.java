package com.hmdp.ai.service;

import com.hmdp.ai.dto.KnowledgeDocument;
import com.hmdp.entity.Blog;
import com.hmdp.entity.Shop;
import com.hmdp.entity.Voucher;
import com.hmdp.service.IBlogService;
import com.hmdp.service.IShopService;
import com.hmdp.service.IVoucherService;
import org.junit.Before;
import org.junit.Test;

import java.time.Clock;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class KnowledgeIndexServiceTest {
    private final IShopService shops = mock(IShopService.class);
    private final IVoucherService vouchers = mock(IVoucherService.class);
    private final IBlogService blogs = mock(IBlogService.class);
    private final Clock clock = mock(Clock.class);
    private final KnowledgeIndexService index = new KnowledgeIndexService(shops, vouchers, blogs, clock);

    @Before
    public void prepare() {
        when(clock.instant()).thenReturn(Instant.EPOCH);
        when(shops.list()).thenReturn(List.of(
                new Shop().setId(1L).setTypeId(1L).setName("103茶餐厅").setScore(37).setOpenHours("10:00-22:00"),
                new Shop().setId(2L).setTypeId(2L).setName("运河上街 KTV"),
                new Shop().setId(3L).setTypeId(1L).setName("羊蝎子火锅（运河上街店）"),
                new Shop().setId(4L).setTypeId(1L).setName("海底捞火锅（水晶城店）")));
        when(vouchers.list()).thenReturn(List.of(
                new Voucher().setId(8L).setShopId(1L).setTitle("50元代金券").setRules("仅限堂食"),
                new Voucher().setId(9L).setShopId(2L).setTitle("50元代金券")));
        when(blogs.list()).thenReturn(List.of(
                new Blog().setId(11L).setShopId(1L).setTitle("港式茶点"),
                new Blog().setId(12L).setShopId(2L).setTitle("周末欢唱")));
    }

    @Test
    public void ranksBySubjectThenRequestedField() {
        assertEquals(List.of("shop:3"), ids("运河上街有哪些火锅店？", null));
        assertEquals(List.of("shop:3", "shop:4"), ids("推荐一家适合晚上吃饭的火锅店", null));
        assertEquals(List.of("shop:2", "blog:12", "voucher:9"), ids("ＫＴＶ", null));
        KnowledgeDocument coupon = index.search("103茶餐厅的代金券怎么用？", null, 1).get(0);
        assertEquals("voucher:8", coupon.getDocId());
        assertTrue(coupon.getContent().contains("仅限堂食"));
        KnowledgeDocument shop = index.search("103茶餐厅几点营业？", null, 1).get(0);
        assertEquals("shop:1", shop.getDocId());
        assertTrue(shop.getContent().contains("评分3.7"));
    }

    @Test
    public void filtersEverySourceByShopTypeAndRejectsUnrelatedFields() {
        assertEquals(List.of("voucher:8"), ids("代金券", 1L));
        assertEquals(List.of("blog:12"), ids("探店笔记", 2L));
        assertTrue(ids("ＫＴＶ", 1L).isEmpty());
        assertTrue(ids("火星基地的优惠券", null).isEmpty());
        assertTrue(ids("？？？", null).isEmpty());
    }

    @Test
    public void resultsAreIsolatedFromBothSearchAndManualRebuild() {
        KnowledgeDocument leaked = index.rebuild().get(0);
        leaked.setTitle("已篡改");
        leaked.getTags().clear();
        KnowledgeDocument first = index.search("103茶餐厅", null, 1).get(0);
        assertEquals("103茶餐厅", first.getTitle());
        assertTrue(first.getTags().contains("type:1"));
        Double score = first.getScore();
        first.setScore(-1.0);
        first.getTags().clear();
        KnowledgeDocument second = index.search("103茶餐厅", null, 1).get(0);
        assertEquals(score, second.getScore());
        assertTrue(second.getTags().contains("type:1"));
        verify(shops).list();
    }

    @Test
    public void concurrentColdSearchesShareOneRebuild() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            Callable<List<String>> query = () -> ids("火锅", null);
            for (Future<List<String>> future : pool.invokeAll(Collections.nCopies(12, query))) {
                assertEquals(List.of("shop:3", "shop:4"), future.get());
            }
            verify(shops).list();
            verify(vouchers).list();
            verify(blogs).list();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void failedRefreshKeepsCompleteSnapshotThenRetriesWithNewData() {
        assertEquals(2, ids("火锅", null).size());
        when(shops.list()).thenReturn(List.of(new Shop().setId(5L).setName("西湖面馆")));
        when(blogs.list()).thenThrow(new IllegalStateException("offline"));
        when(clock.instant()).thenReturn(Instant.ofEpochSecond(300));
        assertEquals(2, ids("火锅", null).size());
        when(clock.instant()).thenReturn(Instant.ofEpochSecond(329));
        assertTrue(ids("西湖面馆", null).isEmpty());
        verify(shops, times(2)).list();
        doReturn(Collections.emptyList()).when(blogs).list();
        when(clock.instant()).thenReturn(Instant.ofEpochSecond(330));
        assertEquals(List.of("shop:5"), ids("西湖面馆", null));
        assertTrue(ids("火锅", null).isEmpty());
    }

    @Test
    public void manualRefreshIsImmediateAndNeverReportsFailuresAsSuccess() {
        index.rebuild();
        when(shops.list()).thenReturn(List.of(new Shop().setId(5L).setName("西湖面馆")));
        assertTrue(ids("西湖面馆", null).isEmpty());
        index.rebuild();
        assertEquals(List.of("shop:5"), ids("西湖面馆", null));
        when(shops.list()).thenThrow(new IllegalStateException("offline"));
        try {
            index.rebuild();
            fail("refresh failure must propagate");
        } catch (IllegalStateException expected) {
            assertEquals("offline", expected.getMessage());
        }
        assertEquals(List.of("shop:5"), ids("西湖面馆", null));
    }

    @Test(expected = IllegalStateException.class)
    public void oldEvidenceIsNotServedIndefinitely() {
        index.rebuild();
        when(blogs.list()).thenThrow(new IllegalStateException("offline"));
        when(clock.instant()).thenReturn(Instant.ofEpochSecond(900));
        ids("火锅", null);
    }

    private List<String> ids(String question, Long typeId) {
        return index.search(question, typeId, 20).stream().map(KnowledgeDocument::getDocId).collect(Collectors.toList());
    }
}
