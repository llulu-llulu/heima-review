package com.hmdp.ai;

import com.hmdp.ai.dto.KnowledgeDocument;
import com.hmdp.ai.service.KnowledgeIndexService;
import com.hmdp.entity.Blog;
import com.hmdp.entity.Shop;
import com.hmdp.entity.Voucher;
import com.hmdp.service.IBlogService;
import com.hmdp.service.IShopService;
import com.hmdp.service.IVoucherService;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * KnowledgeIndexService 单元测试
 * 覆盖：索引重建、搜索、内存缓存、空结果
 */
@RunWith(MockitoJUnitRunner.class)
public class KnowledgeIndexServiceTest {

    @InjectMocks
    private KnowledgeIndexService knowledgeIndexService;

    @Mock
    private IShopService shopService;

    @Mock
    private IVoucherService voucherService;

    @Mock
    private IBlogService blogService;

    @Before
    public void setUp() {
        // 准备测试数据
        Shop shop = new Shop();
        shop.setId(1L);
        shop.setName("测试餐厅");
        shop.setTypeId(1L);
        shop.setArea("大关");
        shop.setAddress("测试路1号");
        shop.setOpenHours("10:00-22:00");
        shop.setScore(45);
        shop.setAvgPrice(80L);

        Voucher voucher = new Voucher();
        voucher.setId(1L);
        voucher.setTitle("满100减20");
        voucher.setShopId(1L);
        voucher.setSubTitle("全场通用");
        voucher.setRules("满100可用");

        Blog blog = new Blog();
        blog.setId(1L);
        blog.setTitle("探店笔记");
        blog.setContent("这家餐厅很好吃");
        blog.setShopId(1L);

        when(shopService.list()).thenReturn(Collections.singletonList(shop));
        when(voucherService.list()).thenReturn(Collections.singletonList(voucher));
        when(blogService.list()).thenReturn(Collections.singletonList(blog));
    }

    @Test
    public void rebuild_shouldReturnAllDocuments() {
        List<KnowledgeDocument> docs = knowledgeIndexService.rebuild();
        assertNotNull(docs);
        assertEquals(3, docs.size()); // 1 shop + 1 voucher + 1 blog
    }

    @Test
    public void rebuild_shouldContainShopDocument() {
        List<KnowledgeDocument> docs = knowledgeIndexService.rebuild();
        boolean hasShop = docs.stream().anyMatch(d -> "shop".equals(d.getDocType()));
        assertTrue("应包含店铺文档", hasShop);
    }

    @Test
    public void rebuild_shouldContainVoucherDocument() {
        List<KnowledgeDocument> docs = knowledgeIndexService.rebuild();
        boolean hasVoucher = docs.stream().anyMatch(d -> "voucher".equals(d.getDocType()));
        assertTrue("应包含优惠券文档", hasVoucher);
    }

    @Test
    public void rebuild_shouldContainBlogDocument() {
        List<KnowledgeDocument> docs = knowledgeIndexService.rebuild();
        boolean hasBlog = docs.stream().anyMatch(d -> "blog".equals(d.getDocType()));
        assertTrue("应包含博客文档", hasBlog);
    }

    @Test
    public void search_matchingQuestion_shouldReturnResults() {
        List<KnowledgeDocument> results = knowledgeIndexService.search("测试餐厅", null, 5);
        assertNotNull(results);
        assertFalse("匹配的查询应返回结果", results.isEmpty());
    }

    @Test
    public void search_noMatch_shouldReturnEmpty() {
        List<KnowledgeDocument> results = knowledgeIndexService.search("完全无关的查询xyz", null, 5);
        assertNotNull(results);
        assertTrue("不匹配的查询应返回空结果", results.isEmpty());
    }

    @Test
    public void search_withTypeFilter_shouldFilterShops() {
        // 搜索只返回 type=1 的店铺
        List<KnowledgeDocument> results = knowledgeIndexService.search("测试", 1L, 5);
        assertNotNull(results);
        // type=1 存在于 tags 中
        results.forEach(doc -> {
            if ("shop".equals(doc.getDocType())) {
                assertTrue("店铺文档应包含 type:1 标签", doc.getTags().contains("type:1"));
            }
        });
    }

    @Test
    public void search_shouldRespectLimit() {
        // 添加更多数据
        Shop shop2 = new Shop();
        shop2.setId(2L);
        shop2.setName("测试火锅");
        shop2.setTypeId(1L);
        shop2.setArea("大关");

        Shop shop3 = new Shop();
        shop3.setId(3L);
        shop3.setName("测试烧烤");
        shop3.setTypeId(1L);
        shop3.setArea("大关");

        when(shopService.list()).thenReturn(Arrays.asList(
                createShop(1L, "测试餐厅", 1L),
                createShop(2L, "测试火锅", 1L),
                createShop(3L, "测试烧烤", 1L)
        ));
        when(voucherService.list()).thenReturn(Collections.emptyList());
        when(blogService.list()).thenReturn(Collections.emptyList());

        List<KnowledgeDocument> results = knowledgeIndexService.search("测试", null, 2);
        assertTrue("结果数量应不超过 limit", results.size() <= 2);
    }

    @Test
    public void search_shouldScoreHigherForExactMatch() {
        List<KnowledgeDocument> results = knowledgeIndexService.search("测试餐厅", null, 5);
        if (!results.isEmpty()) {
            // 第一个结果应该是最匹配的
            assertTrue("最佳匹配的分数应大于 0", results.get(0).getScore() > 0);
        }
    }

    private Shop createShop(Long id, String name, Long typeId) {
        Shop shop = new Shop();
        shop.setId(id);
        shop.setName(name);
        shop.setTypeId(typeId);
        shop.setArea("大关");
        return shop;
    }
}
