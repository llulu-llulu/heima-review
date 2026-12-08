package com.hmdp.dining;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
@Slf4j
public class DiningJobs {
    private final JdbcTemplate db;
    private final DiningOrderService orders;
    private final ObjectProvider<DiningTransport> transport;

    public DiningJobs(JdbcTemplate db,DiningOrderService orders,ObjectProvider<DiningTransport> transport) {
        this.db=db;
        this.orders=orders;
        this.transport=transport;
    }

    // Each effect is idempotent. A crash between delivery and deletion replays the event.
    @Scheduled(fixedDelayString="${dining.dispatch-ms:500}")
    public void dispatch() {
        List<Map<String,Object>> events=db.queryForList("SELECT id,order_id,kind FROM dining_event WHERE next_try<=NOW() ORDER BY id LIMIT 100");
        for (Map<String,Object> event:events) {
            String id=(String)event.get("order_id");
            String kind=(String)event.get("kind");
            try {
                switch(kind) {
                    case "RESERVE": orders.reserve(id); break;
                    case "RELEASE": orders.release(id); break;
                    default:
                        DiningTransport broker=transport.getIfAvailable();
                        if (broker!=null) broker.publish(id,kind);
                        else if ("CREATE".equals(kind)) orders.create(id);
                        // Local mode expires orders with the same deadline sweep below.
                }
                db.update("DELETE FROM dining_event WHERE id=?",event.get("id"));
            } catch (Exception e) {
                db.update("UPDATE dining_event SET next_try=TIMESTAMPADD(SECOND,LEAST(300,POW(2,LEAST(attempts,8))),NOW()),attempts=attempts+1 WHERE id=?",event.get("id"));
                log.warn("Dining event {} for {} will retry",kind,id,e);
            }
        }
    }

    @Scheduled(fixedDelay=15000)
    public void recoverExpired() {
        List<String> ids=db.queryForList("SELECT id FROM dining_order WHERE status IN ('ACCEPTED','RESERVED','PENDING_PAYMENT') AND expires_at<=NOW() ORDER BY expires_at LIMIT 200",String.class);
        for (String id:ids) orders.expire(id);
    }
}
