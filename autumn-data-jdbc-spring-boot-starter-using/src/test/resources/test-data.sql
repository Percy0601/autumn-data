-- 使用方示例测试数据（H2）：demo_order 三条种子（SO-1001~1003）
-- 先删后插：H2 内存库在同一次 mvn 构建里可能被多个上下文重复初始化，脚本需可重复执行
DELETE FROM demo_order;

INSERT INTO demo_order (id, user_id, order_no, amount) VALUES (1, 1, 'SO-1001', 199.00);
INSERT INTO demo_order (id, user_id, order_no, amount) VALUES (2, 1, 'SO-1002', 58.50);
INSERT INTO demo_order (id, user_id, order_no, amount) VALUES (3, 2, 'SO-1003', 1200.00);

-- 固定主键已占用 1~3，自增序列从 100 起，避免生成键与种子数据冲突
ALTER TABLE demo_order ALTER COLUMN id RESTART WITH 100;

-- meta_student 种子：MetaDataController.findById 直接读
DELETE FROM meta_student;
INSERT INTO meta_student (id, name, amount, qty, created_at) VALUES
    (1, '张三', 88.50, 3, CURRENT_TIMESTAMP),
    (2, '李四', 92.00, 4, CURRENT_TIMESTAMP);
ALTER TABLE meta_student ALTER COLUMN id RESTART WITH 100;

-- demo_product 种子：静态仓储线（AutumnDataControllerTest）按价格降序 / 状态过滤断言
DELETE FROM demo_product;
INSERT INTO demo_product (id, sku, name, price, stock, status, created_at) VALUES
    (1, 'SKU-1001', '机械键盘', 399.00, 20, 1, CURRENT_TIMESTAMP),
    (2, 'SKU-1002', '人体工学鼠标', 199.00, 50, 1, CURRENT_TIMESTAMP),
    (3, 'SKU-1003', '显示器支架', 129.00, 0, 0, CURRENT_TIMESTAMP);
ALTER TABLE demo_product ALTER COLUMN id RESTART WITH 100;
