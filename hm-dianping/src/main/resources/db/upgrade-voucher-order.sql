-- Run once on the application database after hmdp.sql.
-- Resolve duplicate pairs manually before proceeding. This migration never deletes orders.
SELECT user_id, voucher_id, COUNT(*) AS order_count
FROM tb_voucher_order
GROUP BY user_id, voucher_id
HAVING COUNT(*) > 1;

ALTER TABLE tb_voucher_order
    ADD UNIQUE INDEX uk_user_voucher (user_id, voucher_id);
