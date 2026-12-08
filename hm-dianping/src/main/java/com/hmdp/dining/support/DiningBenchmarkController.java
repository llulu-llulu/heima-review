package com.hmdp.dining.support;

import com.hmdp.dining.ShopCacheLayers;
import com.hmdp.dto.Result;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/dining/benchmark")
@ConditionalOnProperty(name="dining.benchmark.enabled",havingValue="true")
public class DiningBenchmarkController {
    private final DiningKnowledge knowledge;
    private final ShopCacheLayers cache;

    public DiningBenchmarkController(DiningKnowledge knowledge,ShopCacheLayers cache) {
        this.knowledge=knowledge;
        this.cache=cache;
    }

    @GetMapping("/search")
    public Result search(@RequestParam long shopId,@RequestParam String query,@RequestParam String mode) {
        return Result.ok(knowledge.search(shopId,query,mode,10));
    }

    @GetMapping("/cache")
    public Result cache() { return Result.ok(cache.menuCounts()); }
}
