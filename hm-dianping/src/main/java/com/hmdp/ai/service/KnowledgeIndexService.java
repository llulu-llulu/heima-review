package com.hmdp.ai.service;

import com.hmdp.ai.dto.KnowledgeDocument;
import com.hmdp.service.IBlogService;
import com.hmdp.service.IShopService;
import com.hmdp.service.IVoucherService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

@Slf4j
@Service
public class KnowledgeIndexService {

    private static final Duration REFRESH_INTERVAL = Duration.ofMinutes(5);
    private static final Duration RETRY_DELAY = Duration.ofSeconds(30);
    private static final Duration MAX_AGE = Duration.ofMinutes(15);

    private final IShopService shopService;
    private final IVoucherService voucherService;
    private final IBlogService blogService;
    private final Clock clock;

    private ShopSearchIndex snapshot;
    private Instant refreshAt = Instant.MIN;
    private Instant discardAt = Instant.MIN;

    @Autowired
    public KnowledgeIndexService(IShopService shopService, IVoucherService voucherService, IBlogService blogService) {
        this(shopService, voucherService, blogService, Clock.systemUTC());
    }

    KnowledgeIndexService(IShopService shopService, IVoucherService voucherService, IBlogService blogService, Clock clock) {
        this.shopService = shopService;
        this.voucherService = voucherService;
        this.blogService = blogService;
        this.clock = clock;
    }

    public List<KnowledgeDocument> rebuild() {
        return index(true).documents();
    }

    public List<KnowledgeDocument> search(String question, Long typeId, int limit) {
        return index(false).search(question, typeId, limit);
    }

    // Only snapshot selection and rebuild are serialized. Queries score their own results outside the lock.
    private synchronized ShopSearchIndex index(boolean force) {
        Instant now = clock.instant();
        if (!force && now.isBefore(refreshAt) && now.isBefore(discardAt)) {
            return snapshot;
        }
        try {
            ShopSearchIndex next = new ShopSearchIndex(shopService.list(), voucherService.list(), blogService.list());
            Instant builtAt = clock.instant();
            snapshot = next;
            refreshAt = builtAt.plus(REFRESH_INTERVAL);
            discardAt = builtAt.plus(MAX_AGE);
        } catch (RuntimeException failure) {
            Instant failedAt = clock.instant();
            if (force || snapshot == null || !failedAt.isBefore(discardAt)) {
                throw failure;
            }
            refreshAt = failedAt.plus(RETRY_DELAY);
            log.warn("Knowledge index refresh failed, using previous snapshot until {}", discardAt, failure);
        }
        return snapshot;
    }
}
