CREATE TABLE IF NOT EXISTS dining_sku (
  id BIGINT PRIMARY KEY, shop_id BIGINT NOT NULL, name VARCHAR(100) NOT NULL,
  description VARCHAR(500) NOT NULL, price_cents INT UNSIGNED NOT NULL,
  stock INT UNSIGNED NOT NULL, active BOOLEAN NOT NULL DEFAULT TRUE, INDEX(shop_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS dining_order (
  id CHAR(36) PRIMARY KEY, user_id BIGINT NOT NULL, shop_id BIGINT NOT NULL,
  request_hash CHAR(64) NOT NULL, mode VARCHAR(12) NOT NULL, destination VARCHAR(250) NOT NULL,
  status VARCHAR(20) NOT NULL, total_cents BIGINT NOT NULL DEFAULT 0,
  expires_at DATETIME NOT NULL, created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  INDEX(status,expires_at), INDEX(user_id,created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS dining_line (
  order_id CHAR(36) NOT NULL, sku_id BIGINT NOT NULL, name VARCHAR(100) NOT NULL,
  unit_cents INT UNSIGNED NOT NULL, quantity INT UNSIGNED NOT NULL,
  PRIMARY KEY(order_id,sku_id), FOREIGN KEY (order_id) REFERENCES dining_order(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS dining_event (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, order_id CHAR(36) NOT NULL,
  kind VARCHAR(16) NOT NULL, attempts INT NOT NULL DEFAULT 0,
  next_try DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE(order_id,kind), INDEX(next_try)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS dining_cache_event (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, shop_id BIGINT NOT NULL
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS dining_manager (
  user_id BIGINT NOT NULL, shop_id BIGINT NOT NULL, PRIMARY KEY(user_id,shop_id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS dining_booking (
  id CHAR(36) PRIMARY KEY, user_id BIGINT NOT NULL, shop_id BIGINT NOT NULL,
  slot DATETIME NOT NULL, guests INT NOT NULL, UNIQUE(user_id,shop_id,slot)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS dining_slot (
  shop_id BIGINT NOT NULL, slot DATETIME NOT NULL, seats INT UNSIGNED NOT NULL,
  PRIMARY KEY(shop_id,slot)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS dining_knowledge (
  id BIGINT PRIMARY KEY, shop_id BIGINT NOT NULL, kind VARCHAR(16) NOT NULL,
  body TEXT NOT NULL, INDEX(shop_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Example menu and policy for shop 1. Reapplying this migration preserves live stock.
INSERT IGNORE INTO dining_slot VALUES(1,TIMESTAMP(CURRENT_DATE + INTERVAL 1 DAY,'18:00:00'),12);
INSERT IGNORE INTO dining_sku (id,shop_id,name,description,price_cents,stock) VALUES
 (101,1,'番茄鸡蛋饭','番茄、鸡蛋与米饭，含蛋类。',1800,100),
 (102,1,'香菇鸡肉饭','香菇、鸡肉与米饭。',2200,80);
INSERT IGNORE INTO dining_knowledge VALUES
 (1,1,'delivery','示例门店仅向门店三公里范围内配送，营业时段内接单。'),
 (2,1,'refund','未支付的订单可以取消。已支付订单如需退款，请联系门店核实。'),
 (3,1,'faq','示例问答：堂食如何点餐？选好菜品，提交堂食订单时填写桌号。');
