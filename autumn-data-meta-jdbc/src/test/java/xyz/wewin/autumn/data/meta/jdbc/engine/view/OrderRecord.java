package xyz.wewin.autumn.data.meta.jdbc.engine.view;

import java.math.BigDecimal;

/** record resultType 的测试载体：按规范构造器组件顺序填值。 */
public record OrderRecord(String orderNo, BigDecimal amount) {
}
