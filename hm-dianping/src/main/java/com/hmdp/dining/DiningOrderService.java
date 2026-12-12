package com.hmdp.dining;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

@Service
public class DiningOrderService {
    private static final Set<String> HISTORY_STATUSES = Set.of(
            "ACCEPTED", "RESERVED", "PENDING_PAYMENT", "PAID", "CANCELLED", "REJECTED");
    private final JdbcTemplate db;
    private final StringRedisTemplate redis;
    private final DefaultRedisScript<Long> reserve = script("reserve");
    private final DefaultRedisScript<Long> release = script("release");

    public DiningOrderService(JdbcTemplate db, StringRedisTemplate redis) {
        this.db = db;
        this.redis = redis;
    }

    private static DefaultRedisScript<Long> script(String name) {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("dining/" + name + ".lua"));
        script.setResultType(Long.class);
        return script;
    }

    private static String digest(String value) {
        try {
            return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Transactional
    public String submit(long user, DiningRequest form) {
        Map<Long,Integer> quantities = form.quantities();
        String id = UUID.nameUUIDFromBytes((user + "/" + form.requestId).getBytes(StandardCharsets.UTF_8)).toString();
        String hash = digest(form.shopId + "|" + form.mode + "|" + quantities + "|" + form.destination.trim());
        db.update("INSERT INTO dining_order(id,user_id,shop_id,request_hash,mode,destination,status,expires_at) " +
                "VALUES(?,?,?,?,?,?,'NEW',TIMESTAMPADD(MINUTE,30,NOW())) ON DUPLICATE KEY UPDATE id=id",
                id,user,form.shopId,hash,form.mode,form.destination.trim());
        Map<String,Object> header = lock(id);
        if (!hash.equals(header.get("request_hash")))
            throw new IllegalArgumentException("请求编号已用于其他订单内容");
        if (!"NEW".equals(header.get("status"))) return id;
        long total = 0;
        for (Map.Entry<Long,Integer> item : quantities.entrySet()) {
            List<Map<String,Object>> sku = db.queryForList("SELECT name,price_cents FROM dining_sku WHERE id=? AND shop_id=? AND active=1",
                    item.getKey(),form.shopId);
            if (sku.isEmpty()) throw new IllegalArgumentException("菜品已下架或不属于该门店");
            long price = number(sku.get(0),"price_cents");
            db.update("INSERT INTO dining_line VALUES(?,?,?,?,?)",id,item.getKey(),sku.get(0).get("name"),price,item.getValue());
            total += price * item.getValue();
        }
        db.update("UPDATE dining_order SET status='ACCEPTED',total_cents=? WHERE id=?",total,id);
        event(id,"RESERVE");
        return id;
    }

    Map<String,Object> lock(String id) {
        return db.queryForMap("SELECT * FROM dining_order WHERE id=? FOR UPDATE",id);
    }

    static long number(Map<String,Object> row, String field) {
        return ((Number) row.get(field)).longValue();
    }

    private List<Map<String,Object>> lines(String id) {
        return db.queryForList("SELECT sku_id,name,unit_cents,quantity FROM dining_line WHERE order_id=? ORDER BY sku_id",id);
    }

    private void event(String id, String kind) {
        db.update("INSERT INTO dining_event(order_id,kind) VALUES(?,?) ON DUPLICATE KEY UPDATE id=id",id,kind);
    }

    private List<String> keys(String id) {
        return List.of("dining:{inventory}:order:" + id,"dining:{inventory}:held");
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void reserve(String id) {
        if (!"ACCEPTED".equals(lock(id).get("status"))) return;
        List<String> args = new ArrayList<>();
        List<Long> skus = new ArrayList<>();
        boolean stockCanFill = true;
        for (Map<String,Object> line : lines(id)) {
            long sku = number(line,"sku_id");
            Long available = db.queryForObject("SELECT stock FROM dining_sku WHERE id=? FOR UPDATE",Long.class,sku);
            skus.add(sku);
            stockCanFill &= available >= number(line,"quantity");
            Collections.addAll(args,Long.toString(sku),line.get("quantity").toString(),String.valueOf(available));
        }
        Long ok = redis.execute(reserve,keys(id),args.toArray());
        if (Long.valueOf(0).equals(ok) && stockCanFill) {
            // A committed SQL debit may still be counted in Redis until its RELEASE event is processed.
            releaseSettledHolds(skus);
            ok = redis.execute(reserve,keys(id),args.toArray());
        }
        if (ok == null) throw new IllegalStateException("库存预留结果未知");
        if (ok == 0) {
            db.update("UPDATE dining_order SET status='REJECTED' WHERE id=?",id);
            return;
        }
        db.update("UPDATE dining_order SET status='RESERVED' WHERE id=?",id);
        event(id,"CREATE");
    }

    @Transactional
    public void create(String id) {
        if (!"RESERVED".equals(lock(id).get("status"))) return;
        List<Map<String,Object>> lines = lines(id);
        // Lock in SKU order. Redis recovery or an external stock adjustment may invalidate a reservation.
        boolean sufficient = true;
        for (Map<String,Object> line : lines) {
            long available = db.queryForObject("SELECT stock FROM dining_sku WHERE id=? FOR UPDATE",Long.class,line.get("sku_id"));
            sufficient &= available >= number(line,"quantity");
        }
        if (sufficient) {
            for (Map<String,Object> line : lines) {
                Object qty = line.get("quantity");
                if (db.update("UPDATE dining_sku SET stock=stock-? WHERE id=? AND stock>=?",qty,line.get("sku_id"),qty) != 1)
                    throw new IllegalStateException("库存发生变化");
            }
            db.update("UPDATE dining_order SET status='PENDING_PAYMENT' WHERE id=?",id);
            event(id,"EXPIRE");
        } else {
            db.update("UPDATE dining_order SET status='REJECTED' WHERE id=?",id);
        }
        event(id,"RELEASE");
    }

    public void release(String id) {
        redis.execute(release,keys(id));
    }

    private void releaseSettledHolds(List<Long> skus) {
        String placeholders = String.join(",", Collections.nCopies(skus.size(), "?"));
        List<String> orders = db.queryForList(
                "SELECT DISTINCT e.order_id FROM dining_event e JOIN dining_order o ON o.id=e.order_id " +
                "JOIN dining_line l ON l.order_id=e.order_id WHERE e.kind='RELEASE' " +
                "AND o.status IN ('PENDING_PAYMENT','PAID','CANCELLED','REJECTED') " +
                "AND l.sku_id IN (" + placeholders + ")", String.class, skus.toArray());
        for (int start = 0; start < orders.size(); start += 100) {
            List<String> batch = new ArrayList<>();
            for (String order : orders.subList(start, Math.min(start + 100, orders.size()))) {
                batch.add("dining:{inventory}:order:" + order);
            }
            batch.add("dining:{inventory}:held");
            redis.execute(release, batch);
        }
    }

    @Transactional(readOnly=true)
    public Map<String,Object> get(long user, String id) {
        List<Map<String,Object>> rows = db.queryForList("SELECT id,shop_id,mode,destination,status,total_cents,expires_at " +
                "FROM dining_order WHERE id=? AND user_id=?",id,user);
        if (rows.isEmpty()) throw new IllegalArgumentException("订单不存在");
        Map<String,Object> order = rows.get(0);
        order.put("items",lines(id));
        return order;
    }

    @Transactional(readOnly=true)
    public Map<String,Object> history(long user, String status, String cursor, int limit) {
        if (limit < 1 || limit > 50) throw new IllegalArgumentException("每页订单数应在 1 至 50 之间");
        if (status != null && !HISTORY_STATUSES.contains(status)) throw new IllegalArgumentException("无效的订单状态");

        // DATETIME is a database-local wall time. Avoid JDBC/JVM timezone conversion for both display and paging.
        String sql = "SELECT id,shop_id,mode,status,total_cents," +
                "REPLACE(CAST(created_at AS CHAR(19)),' ','T') AS created_at FROM dining_order WHERE user_id=?";
        List<Object> args = new ArrayList<>();
        args.add(user);
        if (status != null) {
            sql += " AND status=?";
            args.add(status);
        }
        if (cursor != null) {
            // The anchor still works if the order was paid or cancelled between pages.
            if (!cursor.matches("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}"))
                throw new IllegalArgumentException("无效的订单游标");
            List<String> anchors = db.queryForList(
                    "SELECT CAST(created_at AS CHAR(19)) FROM dining_order WHERE user_id=? AND id=?", String.class, user, cursor);
            if (anchors.isEmpty()) throw new IllegalArgumentException("无效的订单游标");
            sql += " AND (created_at < ? OR (created_at = ? AND id < ?))";
            Collections.addAll(args, anchors.get(0), anchors.get(0), cursor);
        }
        args.add(limit + 1);
        List<Map<String,Object>> rows = db.queryForList(
                sql + " ORDER BY dining_order.created_at DESC,id DESC LIMIT ?", args.toArray());
        boolean hasMore = rows.size() > limit;
        if (hasMore) rows.remove(limit);
        if (!rows.isEmpty()) attachItems(rows);
        return hasMore ? Map.of("orders", rows, "nextCursor", rows.get(limit - 1).get("id")) : Map.of("orders", rows);
    }

    private void attachItems(List<Map<String,Object>> rows) {
        Map<String,List<Map<String,Object>>> byOrder = new HashMap<>();
        for (Map<String,Object> row : rows) {
            List<Map<String,Object>> items = new ArrayList<>();
            byOrder.put((String) row.get("id"), items);
            row.put("items", items);
        }
        String placeholders = String.join(",", Collections.nCopies(rows.size(), "?"));
        List<Map<String,Object>> items = db.queryForList(
                "SELECT order_id,sku_id,name,unit_cents,quantity FROM dining_line " +
                "WHERE order_id IN (" + placeholders + ") ORDER BY order_id,sku_id", byOrder.keySet().toArray());
        for (Map<String,Object> item : items) {
            byOrder.get(item.remove("order_id")).add(item);
        }
    }

    @Transactional
    public void change(long user,String id,boolean pay) {
        get(user,id);
        Map<String,Object> order = lock(id);
        String status = (String)order.get("status");
        if (pay) {
            if ("PAID".equals(status)) return;
            if (db.update("UPDATE dining_order SET status='PAID' WHERE id=? AND status='PENDING_PAYMENT' AND expires_at>NOW()",id) != 1)
                throw new IllegalArgumentException("当前订单不可支付");
        } else {
            if ("CANCELLED".equals(status)) return;
            if ("PAID".equals(status) || "REJECTED".equals(status)) throw new IllegalArgumentException("当前订单不可取消");
            cancelLocked(id,status);
        }
    }

    @Transactional
    public void expire(String id) {
        Map<String,Object> order = lock(id);
        String status = (String)order.get("status");
        if (List.of("ACCEPTED","RESERVED","PENDING_PAYMENT").contains(status)
                && db.queryForObject("SELECT COUNT(*) FROM dining_order WHERE id=? AND expires_at<=NOW()",Integer.class,id)>0)
            cancelLocked(id,status);
    }

    private void cancelLocked(String id,String status) {
        if ("PENDING_PAYMENT".equals(status)) {
            for (Map<String,Object> line : lines(id))
                db.update("UPDATE dining_sku SET stock=stock+? WHERE id=?",line.get("quantity"),line.get("sku_id"));
        }
        db.update("UPDATE dining_order SET status='CANCELLED' WHERE id=? AND status=?",id,status);
        event(id,"RELEASE");
    }
}
