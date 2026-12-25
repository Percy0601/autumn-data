package xyz.wewin.autumn.data.using.demo.dto;

import java.math.BigDecimal;

/**
 * 静态仓储线的 VO（只读投影）示例：只要三列，不查整行。
 *
 * <p>两种写法都靠它演示：</p>
 * <ul>
 *   <li>派生查询 {@code findByStatusOrderByPriceDesc} 返回 {@code List<Product>}；</li>
 *   <li>{@code @Query} 返回 {@code List<ProductSummary>}：SQL 里选哪几列由人写，
 *       行映射按结果集列标签 → 组件名（下划线 / 驼峰不敏感）在编译期生成构造调用，零反射。</li>
 * </ul>
 */
public record ProductSummary(String sku, String name, BigDecimal price) {
}
