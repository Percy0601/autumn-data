-- ============================================================
-- 静态仓储线示例表：demo_product（商品）
--
-- 谁在用：AutumnDataController + ProductRepository + Product 实体
--          （有实体类、列在编译期定死的那条线；动态表那条线见 MetaDataController）
-- 目标库：H2（MODE=MySQL）。语句对 MySQL 8 同样可执行（DUAL + WHERE NOT EXISTS 两库都认）。
--
-- 幂等：建表 IF NOT EXISTS；种子按主键 NOT EXISTS 判重，重复启动不会主键冲突、不会覆盖手改的数据。
-- 主应用启动时由 spring.sql.init 自动执行（application.properties 里的 schema-locations）；
-- 构建会把本目录复制到 target/sql，脚本缺失时 SchemaScriptProvisioner 也会从模块目录补一份。
-- 想手动跑：java -cp "D:\opt\h2\bin\h2-2.5.252.jar" org.h2.tools.RunScript ^
--             -url "jdbc:h2:tcp://localhost:9092/autumn_data;MODE=MySQL;DATABASE_TO_LOWER=TRUE" ^
--             -user sa -password "" -script "autumn-data-jdbc-spring-boot-starter-using\sql\demo-product-schema.sql"
-- ============================================================

CREATE TABLE IF NOT EXISTS demo_product (
    id         BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    sku        VARCHAR(32)   NOT NULL COMMENT '商品编号（业务唯一键）',
    name       VARCHAR(128)  NOT NULL COMMENT '商品名称',
    price      DECIMAL(12, 2) NOT NULL DEFAULT 0 COMMENT '单价',
    stock      INT           NOT NULL DEFAULT 0 COMMENT '库存',
    status     INT           NOT NULL DEFAULT 1 COMMENT '状态：1 上架 / 0 下架',
    created_at TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    CONSTRAINT uk_demo_product_sku UNIQUE (sku)
) COMMENT '商品（静态仓储线示例表）';

-- 三条种子：够演示列表 / 排序 / 分页 / VO 投影，重复执行不变
INSERT INTO demo_product (id, sku, name, price, stock, status)
SELECT 1, 'SKU-1001', '机械键盘', 399.00, 20, 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM demo_product WHERE id = 1);

INSERT INTO demo_product (id, sku, name, price, stock, status)
SELECT 2, 'SKU-1002', '人体工学鼠标', 199.00, 50, 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM demo_product WHERE id = 2);

INSERT INTO demo_product (id, sku, name, price, stock, status)
SELECT 3, 'SKU-1003', '显示器支架', 129.00, 0, 0 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM demo_product WHERE id = 3);
