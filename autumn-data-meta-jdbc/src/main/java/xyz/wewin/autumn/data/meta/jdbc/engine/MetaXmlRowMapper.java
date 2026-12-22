package xyz.wewin.autumn.data.meta.jdbc.engine;

import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import xyz.wewin.autumn.data.common.mapper.MapperDefinition.ResultMapping;
import xyz.wewin.autumn.data.common.meta.MetaClass;
import xyz.wewin.autumn.data.common.meta.MetaProperty;
import xyz.wewin.autumn.data.common.meta.MetaType;
import xyz.wewin.autumn.data.jdbc.runtime.RowMapper;
import xyz.wewin.autumn.data.meta.jdbc.entity.MetaEntityColumns;
import xyz.wewin.autumn.data.meta.jdbc.metadata.MetaJdbcTypes;

/**
 * XML 驱动的独立语句默认行映射：语句没有 {@code resultType} 时，不依赖任何表结构，
 * 结果集每一列按 JDBC 元数据变成一个动态属性（列标签 → 属性名，JDBC 值 → {@link MetaJdbcTypes#value}）。
 *
 * <p>声明了 {@code <resultMap>} 时只映射点名的列：{@code column} 取结果集列标签，
 * {@code property} 作为返回行里的属性名（支持join 查询把 {@code student_name} 改成 {@code studentName}）。</p>
 *
 * <p>返回行的 {@code name} 是语句 id，{@code metaType} 标成 DTO，
 * 一眼能和表实体行区分开。</p>
 */
final class MetaXmlRowMapper implements RowMapper<MetaClass> {

	private final String statementId;

	private final List<ResultMapping> mappings;

	MetaXmlRowMapper(String statementId, List<ResultMapping> mappings) {
		this.statementId = statementId;
		this.mappings = mappings == null ? List.of() : List.copyOf(mappings);
	}

	@Override
	public MetaClass mapRow(ResultSet rs, int rowNum) throws SQLException {
		MetaClass row = new MetaClass();
		row.setName(this.statementId);
		row.setMetaType(MetaType.META_TYPE_DTO);
		ResultSetMetaData metaData = rs.getMetaData();
		List<MetaProperty> properties = new ArrayList<>();
		if (this.mappings.isEmpty()) {
			for (int i = 1; i <= metaData.getColumnCount(); i++) {
				properties.add(property(metaData.getColumnLabel(i), metaData, i, rs));
			}
		}
		else {
			Map<String, Integer> labels = MetaEntityColumns.index(rs);
			for (ResultMapping mapping : this.mappings) {
				Integer index = labels.get(mapping.column().toLowerCase(Locale.ROOT));
				if (index != null) {
					properties.add(property(mapping.property(), metaData, index, rs));
				}
			}
		}
		row.setProperties(properties);
		for (MetaProperty property : properties) {
			row.set(property.getName(), property.getValue());
		}
		row.clearChanged();
		return row;
	}

	private static MetaProperty property(String name, ResultSetMetaData metaData, int index, ResultSet rs)
			throws SQLException {
		MetaProperty property = new MetaProperty();
		property.setName(name);
		int jdbcType = metaData.getColumnType(index);
		property.setJdbcType(jdbcType);
		property.setSqlTypeName(metaData.getColumnTypeName(index));
		property.setType(MetaJdbcTypes.javaTypeName(jdbcType));
		property.setValue(MetaJdbcTypes.value(rs.getObject(index)));
		return property;
	}
}