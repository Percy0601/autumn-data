package xyz.wewin.autumn.data.meta.jdbc.engine.view;

import java.math.BigDecimal;

/**
 * 自定义 XML 查询的 VO 示例（测试用）：group by 统计结果按列标签 → 属性名映射。
 */
public record CourseStat(String courseNo, String courseName, Long enrolled, BigDecimal avgScore) {
}