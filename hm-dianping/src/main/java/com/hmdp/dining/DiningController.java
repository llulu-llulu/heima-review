package com.hmdp.dining;

import com.hmdp.dto.Result;
import com.hmdp.utils.UserHolder;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/dining")
public class DiningController {
    private final DiningOrderService orders;
    private final DiningCatalog catalog;
    @org.springframework.beans.factory.annotation.Value("${dining.demo-payment:false}")
    private boolean demoPayment;
    @org.springframework.beans.factory.annotation.Value("${dining.transport:local}")
    private String transport;

    public DiningController(DiningOrderService orders,DiningCatalog catalog) {
        this.orders=orders;
        this.catalog=catalog;
    }

    @GetMapping("/shops/{shopId}/menu")
    public Result menu(@PathVariable long shopId) { return Result.ok(catalog.menu(shopId)); }

    @PostMapping("/orders")
    public Result submit(@RequestBody DiningRequest form) {
        long user=UserHolder.getUser().getId();
        String id=orders.submit(user,form);
        // Intent is already durable. The relay retries if the process stops during admission.
        orders.reserve(id);
        if ("sync".equals(transport)) orders.create(id);
        return Result.ok(orders.get(user,id));
    }

    @PutMapping("/shops/{shopId}/menu/{skuId}")
    public Result edit(@PathVariable long shopId,@PathVariable long skuId,@RequestBody DiningCatalog.MenuEdit form) {
        catalog.edit(UserHolder.getUser().getId(),shopId,skuId,form);
        return Result.ok();
    }

    @GetMapping("/orders/{id}")
    public Result get(@PathVariable String id) { return Result.ok(orders.get(UserHolder.getUser().getId(),id)); }

    @GetMapping("/orders")
    public Result history(@RequestParam(required=false) String status,
                          @RequestParam(required=false) String cursor,
                          @RequestParam(defaultValue="10") String limit) {
        int size;
        try {
            size = Integer.parseInt(limit);
        } catch (NumberFormatException e) {
            return Result.fail("每页订单数必须是整数");
        }
        return Result.ok(orders.history(UserHolder.getUser().getId(), status, cursor, size));
    }

    @PostMapping("/orders/{id}/pay")
    public Result pay(@PathVariable String id) {
        if (!demoPayment) return Result.fail("模拟支付未启用");
        orders.change(UserHolder.getUser().getId(),id,true);
        return Result.ok();
    }

    @PostMapping("/orders/{id}/cancel")
    public Result cancel(@PathVariable String id) {
        orders.change(UserHolder.getUser().getId(),id,false);
        return Result.ok();
    }
}
