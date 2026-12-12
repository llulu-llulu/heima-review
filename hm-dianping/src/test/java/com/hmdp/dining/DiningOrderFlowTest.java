package com.hmdp.dining;

import com.hmdp.config.WebExceptionAdvice;
import com.hmdp.dto.UserDTO;
import com.hmdp.utils.UserHolder;
import com.hmdp.utils.loginIntercepter;
import org.junit.Before;
import org.junit.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

public class DiningOrderFlowTest {
    private JdbcTemplate db;
    private DiningOrderService orders;
    private TransactionTemplate tx;
    private StringRedisTemplate redis;

    @Before public void setup() throws Exception {
        DriverManagerDataSource ds=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        db=new JdbcTemplate(ds);
        tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
        redis=mock(StringRedisTemplate.class);
        orders=new DiningOrderService(db,redis);
        String sql=new String(new ClassPathResource("db/dining.sql").getInputStream().readAllBytes(),StandardCharsets.UTF_8);
        for(String table:sql.split("-- Example menu")[0].split(";")) if(!table.isBlank()) db.execute(table);
        db.update("INSERT INTO dining_sku VALUES(101,1,'rice','',1800,5,1),(102,1,'soup','',1200,2,1)");
        when(redis.execute(any(RedisScript.class),anyList(),any())).thenReturn(1L);
    }

    private DiningRequest request() {
        DiningRequest form=new DiningRequest();
        form.shopId=1L; form.mode="DINE_IN"; form.destination="A1"; form.requestId="checkout-1";
        DiningRequest.Line a=new DiningRequest.Line(); a.skuId=101; a.quantity=2;
        DiningRequest.Line b=new DiningRequest.Line(); b.skuId=102; b.quantity=1;
        form.items=List.of(a,b);
        return form;
    }

    private String submit(DiningRequest form) { return tx.execute(s->orders.submit(7,form)); }
    private void run(Runnable call) { tx.executeWithoutResult(s->call.run()); }
    private int stock() { return db.queryForObject("SELECT stock FROM dining_sku WHERE id=101",Integer.class); }
    private String status(String id) { return orders.get(7,id).get("status").toString(); }

    private MockMvc orderApi() {
        return MockMvcBuilders.standaloneSetup(new DiningController(orders, mock(DiningCatalog.class)))
                .setControllerAdvice(new WebExceptionAdvice())
                .addInterceptors(new loginIntercepter()).build();
    }

    private ResultActions history(MockMvc api, long user, String query) throws Exception {
        UserHolder.saveUser(new UserDTO(user, null, null));
        try {
            return api.perform(get("/dining/orders" + query));
        } finally {
            UserHolder.removeUser();
        }
    }

    @Test public void historyReturnsOnlyMySummariesAndUsesOriginalMenuSnapshots() throws Exception {
        String first = submit(request());
        tx.execute(s -> orders.submit(8, request()));
        db.update("UPDATE dining_sku SET name='revised',price_cents=9000 WHERE id=101");
        db.update("INSERT INTO dining_sku VALUES(201,2,'tea','',600,8,1)");
        DiningRequest delivery = request();
        delivery.requestId = "delivery";
        delivery.shopId = 2L;
        delivery.mode = "DELIVERY";
        delivery.destination = "private address";
        delivery.items = List.of(delivery.items.get(0));
        delivery.items.get(0).skuId = 201;
        String second = submit(delivery);
        db.update("UPDATE dining_order SET created_at='2025-01-01 12:00:00' WHERE id=?", first);
        db.update("UPDATE dining_order SET created_at='2025-01-01 12:01:00' WHERE id=?", second);

        history(orderApi(), 7, "?userId=8")
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.orders.length()").value(2))
                .andExpect(jsonPath("$.data.orders[0].id").value(second))
                .andExpect(jsonPath("$.data.orders[0].created_at").value("2025-01-01T12:01:00"))
                .andExpect(jsonPath("$.data.orders[0].shop_id").value(2))
                .andExpect(jsonPath("$.data.orders[0].mode").value("DELIVERY"))
                .andExpect(jsonPath("$.data.orders[0].destination").doesNotExist())
                .andExpect(jsonPath("$.data.orders[0].request_hash").doesNotExist())
                .andExpect(jsonPath("$.data.orders[0].items.length()").value(1))
                .andExpect(jsonPath("$.data.orders[0].items[0].name").value("tea"))
                .andExpect(jsonPath("$.data.orders[1].id").value(first))
                .andExpect(jsonPath("$.data.orders[1].total_cents").value(4800))
                .andExpect(jsonPath("$.data.orders[1].items[0].name").value("rice"))
                .andExpect(jsonPath("$.data.orders[1].items[0].unit_cents").value(1800))
                .andExpect(jsonPath("$.data.orders[1].items[1].sku_id").value(102))
                .andExpect(jsonPath("$.data.nextCursor").doesNotExist());
    }

    @Test public void historyContinuesPastTiesEvenIfTheAnchorChangesStatus() throws Exception {
        MockMvc api = orderApi();
        DiningRequest form = request();
        String older = submit(form);
        db.update("UPDATE dining_order SET created_at='2025-01-01 11:00:00' WHERE id=?", older);
        form.requestId = "second";
        String a = submit(form);
        form.requestId = "third";
        String b = submit(form);
        db.update("UPDATE dining_order SET created_at='2025-01-01 12:00:00' WHERE id IN (?,?)", a, b);
        String anchor = Collections.max(List.of(a, b));
        String remaining = Collections.min(List.of(a, b));
        history(api, 7, "?status=ACCEPTED&limit=1")
                .andExpect(jsonPath("$.data.orders.length()").value(1))
                .andExpect(jsonPath("$.data.orders[0].id").value(anchor))
                .andExpect(jsonPath("$.data.nextCursor").value(anchor));
        run(() -> orders.change(7, anchor, false));
        form.requestId = "newer";
        db.update("UPDATE dining_order SET created_at='2025-01-01 12:01:00' WHERE id=?", submit(form));
        history(api, 7, "?status=ACCEPTED&limit=2&cursor=" + anchor)
                .andExpect(jsonPath("$.data.orders[0].id").value(remaining))
                .andExpect(jsonPath("$.data.orders[1].id").value(older))
                .andExpect(jsonPath("$.data.nextCursor").doesNotExist());
        history(api, 7, "?status=CANCELLED")
                .andExpect(jsonPath("$.data.orders.length()").value(1))
                .andExpect(jsonPath("$.data.orders[0].id").value(anchor));
    }

    @Test public void historyRequiresLoginAndRejectsInvalidFiltersAndForeignCursors() throws Exception {
        MockMvc api = orderApi();
        assertEquals(401, api.perform(get("/dining/orders")).andReturn().getResponse().getStatus());
        String id = submit(request());
        history(api, 8, "").andExpect(jsonPath("$.data.orders").isEmpty())
                .andExpect(jsonPath("$.data.nextCursor").doesNotExist());
        for (String cursor : List.of(id, UUID.randomUUID().toString(), "invalid")) {
            history(api, 8, "?cursor=" + cursor).andExpect(jsonPath("$.success").value(false))
                    .andExpect(jsonPath("$.errorMsg").value("无效的订单游标"))
                    .andExpect(jsonPath("$.data").doesNotExist());
        }
        for (String filter : List.of("limit=0", "limit=51", "limit=-1", "limit=invalid", "status=UNKNOWN")) {
            history(api, 7, "?" + filter).andExpect(jsonPath("$.success").value(false))
                    .andExpect(jsonPath("$.data").doesNotExist());
        }
    }

    @Test public void historyUsesTenAsDefaultAndAcceptsTheMaximumLimit() throws Exception {
        MockMvc api = orderApi();
        DiningRequest form = request();
        for (int i = 0; i < 11; i++) {
            form.requestId = "checkout-" + i;
            submit(form);
        }
        history(api, 7, "").andExpect(jsonPath("$.data.orders.length()").value(10))
                .andExpect(jsonPath("$.data.nextCursor").isString());
        history(api, 7, "?limit=50").andExpect(jsonPath("$.data.orders.length()").value(11))
                .andExpect(jsonPath("$.data.nextCursor").doesNotExist());
    }

    @Test public void replayAndCancellationRestoreStockExactlyOnce() {
        DiningRequest form=request();
        String id=submit(form);
        assertEquals(id,submit(form));
        run(()->orders.reserve(id));
        run(()->orders.create(id));
        run(()->orders.create(id));
        assertEquals("PENDING_PAYMENT",status(id));
        assertEquals(4800L,((Number)orders.get(7,id).get("total_cents")).longValue());
        assertEquals(3,stock());
        assertThrows(IllegalArgumentException.class,()->orders.get(8,id));
        assertThrows(IllegalArgumentException.class,()->run(()->orders.change(8,id,false)));
        run(()->orders.change(7,id,false)); run(()->orders.change(7,id,false));
        run(()->orders.create(id));
        assertEquals("CANCELLED",status(id));
        assertEquals(5,stock());
    }

    @Test public void committedDebitWithPendingReleaseDoesNotRejectAvailableStock() {
        DiningRequest form = request();
        String settled = submit(form);
        run(() -> orders.reserve(settled));
        run(() -> orders.create(settled));
        form.requestId = "next-checkout";
        String next = submit(form);
        List<String> nextKeys = List.of("dining:{inventory}:order:" + next, "dining:{inventory}:held");
        when(redis.execute(any(RedisScript.class), eq(nextKeys), any())).thenReturn(0L, 1L);
        run(() -> orders.reserve(next));
        verify(redis).execute(any(RedisScript.class), eq(List.of("dining:{inventory}:order:" + settled, "dining:{inventory}:held")));
        assertEquals("RESERVED", status(next));
        run(() -> orders.create(next));
        assertEquals("PENDING_PAYMENT", status(next));
        assertEquals(1, stock());
    }

    @Test public void stockShortageAndRequestConflictsDoNotPartiallyDeduct() {
        DiningRequest form=request(); String id=submit(form);
        form.destination="B2";
        assertThrows(IllegalArgumentException.class,()->submit(form));
        run(()->orders.reserve(id));
        db.update("UPDATE dining_sku SET stock=0 WHERE id=102");
        run(()->orders.create(id));
        assertEquals("REJECTED",status(id)); assertEquals(5,stock());
        form.requestId="checkout-2"; form.items.get(1).skuId=999;
        assertThrows(IllegalArgumentException.class,()->submit(form));
        assertEquals(Integer.valueOf(1),db.queryForObject("SELECT COUNT(*) FROM dining_order",Integer.class));
    }

    @Test public void paidOrderSurvivesLateTimeoutAndUnpaidOrderExpires() {
        DiningRequest form=request(); String paid=submit(form);
        run(()->orders.reserve(paid)); run(()->orders.create(paid));
        run(()->orders.change(7,paid,true));
        db.update("UPDATE dining_order SET expires_at=TIMESTAMPADD(MINUTE,-1,NOW()) WHERE id=?",paid);
        run(()->orders.expire(paid)); assertEquals("PAID",status(paid));
        form.requestId="another"; String unpaid=submit(form);
        run(()->orders.reserve(unpaid)); run(()->orders.create(unpaid));
        db.update("UPDATE dining_order SET expires_at=TIMESTAMPADD(MINUTE,-1,NOW()) WHERE id=?",unpaid);
        assertThrows(IllegalArgumentException.class,()->run(()->orders.change(7,unpaid,true)));
        run(()->orders.expire(unpaid)); run(()->orders.expire(unpaid));
        assertEquals("CANCELLED",status(unpaid)); assertEquals(3,stock());
    }
}
