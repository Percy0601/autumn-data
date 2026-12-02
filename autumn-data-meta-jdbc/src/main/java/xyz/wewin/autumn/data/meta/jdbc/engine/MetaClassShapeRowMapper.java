package xyz.wewin.autumn.data.meta.jdbc.engine;

import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import xyz.wewin.autumn.data.common.mapper.MapperDefinition.ResultMapping;
import xyz.wewin.autumn.data.common.meta.MetaClass;
import xyz.wewin.autumn.data.common.meta.MetaProperty;
import xyz.wewin.autumn.data.common.meta.MetaValueReader;
import xyz.wewin.autumn.data.jdbc.runtime.RowMapper;
import xyz.wewin.autumn.data.meta.jdbc.MetaSqlException;
import xyz.wewin.autumn.data.meta.jdbc.entity.MetaEntityColumns;
import xyz.wewin.autumn.data.meta.jdbc.metadata.MetaJdbcTypes;

/**
 * 按 {@code resultType} 指向的 MetaClass 定义读行。
 *
 * <pre>
 * &lt;select id="viewOrder" resultType="PUBLIC.DEMO_ORDER"&gt; ... &lt;/select&gt;
 * </pre>
 *
 * <p>行形状不再由“语句挂在哪张表”决定，而是由定义文件决定：定义里声明的属性按声明类型收口，
 * 结果集多出来的列不静默丢掉，作为动态属性补进来（类型取 JDBC 元数据）。这样 JOIN / 投影 /
 * 跨表查询也能返回一个完整、自描述的对象。</p>
 *
 * <p>有 {@code <resultMap>} 时只认映射表里点名的列（与 MyBatis 的 resultMap 语义一致），
 * 不再额外收集未映射列。</p>
 */
final class MetaClassShapeRowMapper implements RowMapper<MetaClass> {

	private final MetaClass shape;

	private final Map<String, MetaProperty> properties;

	private final List<ColumnMapping> mappings;

	MetaClassShapeRowMapper(MetaClass shape, List<ResultMapping> mappings) {
		this.shape = shape;
		this.properties = new LinkedHashMap<>();
		List<MetaProperty> declared = shape.getProperties() == null ? List.of() : shape.getProperties();
		for (MetaProperty property : declared) {
			if (property != null && property.getName() != null) {
				this.properties.putIfAbsent(identifier(property.getName()), copy(property));
			}
		}
		List<ColumnMapping> columns = new ArrayList<>();
		for (ResultMapping mapping : mappings) {
			columns.add(new ColumnMapping(mapping.column(), mapping.property()));
		}
		this.mappings = List.copyOf(columns);
	}

	@Override
	public MetaClass mapRow(ResultSet rs, int rowNum) throws SQLException {
		MetaClass row = newRow();
		Map<String, Integer> labels = MetaEntityColumns.index(rs);
		Set<String> consumed = new LinkedHashSet<>();
		if (this.mappings.isEmpty()) {
			for (Map.Entry<String, Integer> label : labels.entrySet()) {
				MetaProperty property = this.properties.get(identifier(label.getKey()));
				if (property != null) {
					readInto(row, property, rs, label.getValue());
					consumed.add(identifier(property.getName()));
				}
				else {
					addExtra(row, rs, label.getKey(), label.getValue());
				}
			}
		}
		else {
			for (ColumnMapping mapping : this.mappings) {
				Integer index = labels.get(mapping.column().toLowerCase(Locale.ROOT));
				if (index == null) {
					continue;
				}
				MetaProperty property = this.properties.get(identifier(mapping.property()));
				if (property == null) {
					property = addExtra(row, rs, mapping.property(), index);
				}
				else if (consumed.add(identifier(property.getName()))) {
					readInto(row, property, rs, index);
				}
			}
		}
		// 读出来的行应当是干净的：值来自结果集，不是“用户改过”
		row.clearChanged();
		return row;
	}

	/** 复制一份定义，行与行之间不共享属性对象（属性上的值是可变的）。 */
	private MetaClass newRow() {
		MetaClass row = new MetaClass();
		row.setName(this.shape.getName());
		row.setNamespace(this.shape.getNamespace());
		row.setMetaType(this.shape.getMetaType());
		List<MetaProperty> properties = new ArrayList<>(this.properties.size());
		for (MetaProperty property : this.properties.values()) {
			properties.add(copy(property));
		}
		row.setProperties(properties);
		return row;
	}

	private void readInto(MetaClass row, MetaProperty property, ResultSet rs, int index) throws SQLException {
		Object raw = MetaJdbcTypes.value(rs.getObject(index));
		String type = property.getType();
		Object value = raw == null || type == null || type.isBlank() ? raw : MetaValueReader.asType(raw, type);
		row.set(property.getName(), value);
	}

	/** 定义里没声明的结果列：按 JDBC 元数据补成动态属性，值保留。 */
	private MetaProperty addExtra(MetaClass row, ResultSet rs, String name, int index) throws SQLException {
		ResultSetMetaData metaData = rs.getMetaData();
		MetaProperty extra = new MetaProperty();
		extra.setName(name);
		extra.setJdbcType(metaData.getColumnType(index));
		extra.setSqlTypeName(metaData.getColumnTypeName(index));
		extra.setType(MetaJdbcTypes.javaTypeName(metaData.getColumnType(index)));
		extra.setNullable(true);
		List<MetaProperty> properties = new ArrayList<>(row.getProperties());
		properties.add(extra);
		row.setProperties(properties);
		row.set(name, MetaJdbcTypes.value(rs.getObject(index)));
		return extra;
	}

	private record ColumnMapping(String column, String property) {
	}

	private static MetaProperty copy(MetaProperty source) {
		MetaProperty copy = new MetaProperty();
		copy.setName(source.getName());
		copy.setType(source.getType());
		copy.setTypeName(source.getTypeName());
		copy.setJdbcType(source.getJdbcType());
		copy.setSqlTypeName(source.getSqlTypeName());
		copy.setNullable(source.isNullable());
		copy.setPrimaryKey(source.isPrimaryKey());
		copy.setAutoIncrement(source.isAutoIncrement());
		copy.setDefaultValue(source.getDefaultValue());
		return copy;
	}

	/** 属性 / 列名归一：大小写 + 下划线 / 驼峰都不敏感（{@code order_no} 与 {@code orderNo} 同一个）。 */
	static String identifier(String name) {
		if (name == null) {
			return "";
		}
		StringBuilder normalized = new StringBuilder(name.length());
		for (int i = 0; i < name.length(); i++) {
			char c = name.charAt(i);
			if (c != '_' && c != '-' && c != ' ') {
				normalized.append(Character.toLowerCase(c));
			}
		}
		return normalized.toString();
	}

	static MetaSqlException unmappable(String name, Class<?> type) {
		return new MetaSqlException("result column '" + name + "' cannot be mapped to Java class " + type.getName());
	}
}
