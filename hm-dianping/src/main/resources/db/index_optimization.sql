-- ============================================================
-- 索引优化建议 DDL
-- 审计日期: 2026-07-14
-- ============================================================

-- 1. 优惠券表：按店铺查询时需要 (shop_id, status) 联合索引
ALTER TABLE tb_voucher ADD INDEX idx_shop_status(shop_id, status);

-- 2. 秒杀订单表：一人一单校验需要 (user_id, voucher_id) 联合索引
ALTER TABLE tb_voucher_order ADD UNIQUE INDEX idx_user_voucher(user_id, voucher_id);

-- 3. 博客表：按店铺/用户查询
ALTER TABLE tb_blog ADD INDEX idx_shop_id(shop_id);
ALTER TABLE tb_blog ADD INDEX idx_user_id(user_id);

-- 4. 关注表：防止重复关注 + 查询优化
ALTER TABLE tb_follow ADD UNIQUE INDEX uk_user_follow(user_id, follow_user_id);
