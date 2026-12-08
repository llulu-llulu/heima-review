package com.hmdp.dining;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.*;

@Service
public class DiningCatalog {
    private final JdbcTemplate db;
    private final ShopCacheLayers cache;

    public DiningCatalog(JdbcTemplate db,ShopCacheLayers cache) { this.db=db; this.cache=cache; }

    public List<Map<String,Object>> menu(long shop) {
        return cache.menu(shop,id->db.queryForList("SELECT id,name,description,price_cents FROM dining_sku WHERE shop_id=? AND active=1 ORDER BY id",id));
    }

    public static class MenuEdit {
        public String name,description;
        public Integer priceCents;
        public Boolean active;
    }

    @Transactional
    public void edit(long user,long shop,long sku,MenuEdit form) {
        if(db.queryForObject("SELECT COUNT(*) FROM dining_manager WHERE user_id=? AND shop_id=?",Integer.class,user,shop)==0)
            throw new IllegalArgumentException("没有该门店的菜单维护权限");
        if(form.name==null || form.name.isBlank() || form.name.length()>100 || form.description==null || form.description.length()>500
                || form.priceCents==null || form.priceCents<=0 || form.active==null)
            throw new IllegalArgumentException("菜品资料无效");
        if(db.update("UPDATE dining_sku SET name=?,description=?,price_cents=?,active=? WHERE id=? AND shop_id=?",
                form.name,form.description,form.priceCents,form.active,sku,shop)==0)
            throw new IllegalArgumentException("门店菜品不存在");
        cache.changed(shop);
    }

    public Map<String,Object> shop(long id) {
        List<Map<String,Object>> rows=db.queryForList("SELECT id,name,address,open_hours FROM tb_shop WHERE id=?",id);
        if (rows.isEmpty()) throw new IllegalArgumentException("门店不存在");
        return rows.get(0);
    }

    @Transactional
    public Map<String,Object> book(long user,long shop,String time,int guests) {
        LocalDateTime slot;
        try { slot=LocalDateTime.parse(time); }
        catch (DateTimeParseException e) { throw new IllegalArgumentException("预约时间格式无效"); }
        if (guests<1 || guests>12 || slot.getSecond()!=0 || slot.getNano()!=0)
            throw new IllegalArgumentException("预约人数或时段无效");
        List<Integer> capacity=db.queryForList("SELECT seats FROM dining_slot WHERE shop_id=? AND slot=? AND slot>NOW() FOR UPDATE",Integer.class,shop,slot);
        if (capacity.isEmpty()) throw new IllegalArgumentException("该时段未开放预约");
        List<Map<String,Object>> existing=db.queryForList("SELECT id,guests FROM dining_booking WHERE user_id=? AND shop_id=? AND slot=? FOR UPDATE",user,shop,slot);
        if (!existing.isEmpty()) {
            if (DiningOrderService.number(existing.get(0),"guests")!=guests) throw new IllegalArgumentException("该时段已有其他人数的预约");
            return existing.get(0);
        }
        if (capacity.get(0)<guests) throw new IllegalArgumentException("该时段余位不足");
        String id=UUID.randomUUID().toString();
        db.update("INSERT INTO dining_booking VALUES(?,?,?,?,?)",id,user,shop,slot,guests);
        db.update("UPDATE dining_slot SET seats=seats-? WHERE shop_id=? AND slot=?",guests,shop,slot);
        return Map.of("id",id,"guests",guests);
    }

    public List<Map<String,Object>> slots(long shop) {
        return db.queryForList("SELECT DATE_FORMAT(slot,'%Y-%m-%dT%H:%i') AS slot,seats FROM dining_slot WHERE shop_id=? AND slot>NOW() AND seats>0 ORDER BY slot LIMIT 30",shop);
    }

    public void validateSlot(long shop,String time,int guests) {
        if (guests<1 || guests>12 || slots(shop).stream().noneMatch(s->time.equals(s.get("slot")) && DiningOrderService.number(s,"seats")>=guests))
            throw new IllegalArgumentException("请选择门店已开放且余位充足的时段");
    }
}
