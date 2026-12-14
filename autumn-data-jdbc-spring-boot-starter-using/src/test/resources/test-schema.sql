-- 使用方示例测试脚本（H2）：MetaMapperXmlUsingTest 用的 demo_order 表
CREATE TABLE IF NOT EXISTS demo_order (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id   BIGINT,
    order_no  VARCHAR(64) NOT NULL,
    amount    DECIMAL(12, 2)
);

-- MetaDataController.findById 演示用的表：覆盖各类型化 getter
CREATE TABLE IF NOT EXISTS meta_student (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    name       VARCHAR(64) NOT NULL,
    amount     DECIMAL(12, 2),
    qty        INT,
    created_at TIMESTAMP
);
