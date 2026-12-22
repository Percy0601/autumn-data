package xyz.wewin.autumn.data.using.demo.dto;

import java.math.BigDecimal;

/**
 * 自定义 XML 查询的 VO 示例：课程选课统计（group by 结果）。
 *
 * <p>对应 {@code meta-data-custom/xml/report/student_report.xml} 中
 * {@code courseStatsVo} 语句的 {@code resultType}：全称写在这里，按列标签 → 属性名
 * （下划线 / 驼峰不敏感）直接映射，不需要 resultMap。</p>
 */
public record CourseStat(String courseNo, String courseName, Long enrolled, BigDecimal avgScore) {
}