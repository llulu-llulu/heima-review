package com.hmdp.dining;

import org.junit.Before;
import org.junit.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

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
