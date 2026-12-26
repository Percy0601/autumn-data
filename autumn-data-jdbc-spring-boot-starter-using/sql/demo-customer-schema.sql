-- ============================================================
-- 聚合保存 / 级联删除示例表：demo_customer（客户，聚合根）+ demo_customer_order（订单，子实体）
--
-- 谁在用：DemoCustomer / DemoCustomerOrder / DemoCustomerRepository
--          （@OneToMany 聚合线：save 级联写、delete 级联删，语义对齐 Spring Data JDBC）
-- 目标库：H2（MODE=MySQL）。语句对 MySQL 8 同样可执行。
--
-- 外键这里故意不加 ON DELETE CASCADE：级联删子行由框架按聚合语义发 DELETE，
-- 换库行为一致；外键只用来防脏数据。
-- ============================================================

CREATE TABLE IF NOT EXISTS demo_customer (
    id   BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    name VARCHAR(128) NOT NULL COMMENT '客户名称',
    PRIMARY KEY (id)
);

CREATE TABLE IF NOT EXISTS demo_customer_order (
    id          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    customer_id BIGINT       NULL COMMENT '指回 demo_customer.id（聚合内子行）',
    item_name   VARCHAR(128) NOT NULL COMMENT '商品名',
    quantity    INT          NOT NULL DEFAULT 0 COMMENT '数量',
    PRIMARY KEY (id)
);

CREATE INDEX IF NOT EXISTS idx_demo_customer_order_customer_id ON demo_customer_order (customer_id);
