package xyz.wewin.autumn.data.using.demo.controller;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import xyz.wewin.autumn.data.common.meta.MetaClass;
import xyz.wewin.autumn.data.common.meta.MetaProperty;
import xyz.wewin.autumn.data.meta.jdbc.MetaMapper;
import xyz.wewin.autumn.data.meta.jdbc.engine.MetaMapperClient;


/**
 * 动态表元数据的 HTTP 验证入口：表结构一律运行期从 {@code DatabaseMetaData} 读出来，
 * 不写死列、不生成实体类，改表之后端点跟着变。
 *
 * <p>推荐调用顺序同 README：{@code GET /metadata/schema} 看表结构，
 * {@code GET /metadata/rows/1} 看一行数据与类型化 getter。</p>
 *
 * <p>路径同时挂 {@code /metadata} 与 {@code /meta-data}：README 里的 {@code curl} 可以原样敲，
 * 老调用方已用的 {@code /meta-data} 也不会 404。</p>
 */
@RestController
@RequestMapping({ "/metadata", "/meta-data" })
public class MetaDataController {

	/** 演示表：学生主表，选课示例里的其它五张表都以它为中心。 */
	static final String TABLE = "meta_student";

	/**
	 * 表结构快照：列名、Java 类型、JDBC 类型、主键 / 自增 / 可空、默认值全部来自数据库元数据；
	 * {@code entityClass} 恒为通用 {@link MetaClass}，每列的类型描述挂在 {@link MetaProperty} 上。
	 *
	 * <p>不传 {@code table} 看演示表 {@value #TABLE}；传了就按表名现读一张（大小写不敏感），
	 * 例如 {@code /metadata/schema?table=meta_course}。表名、列名统一小写输出，
	 * 这样 H2 的 {@code META_STUDENT} 与 MySQL 的 {@code meta_student} 在 JSON 里是同一种形状。</p>
	 *
	 * @param table 要看的表名，为空时取演示表
	 * @return 表名、schema、列清单、主键列、实体类型
	 */
	@GetMapping("/schema")
	public Map<String, Object> schema(@RequestParam(required = false) String table) {
		String tableName = table == null || table.isBlank() ? TABLE : table.trim();
		// 空实体走绑定客户端：静态门面只留读写的常用路径，造实体是 defaultClient() 的职责。
		MetaMapperClient client = MetaMapper.defaultClient();
		MetaClass entity = client.newEntity(tableName);
		List<Map<String, Object>> columns = new ArrayList<>();
		List<String> primaryKeys = new ArrayList<>();
		for (MetaProperty column : entity.getProperties()) {
			String name = column.getName().toLowerCase(Locale.ROOT);
			if (column.isPrimaryKey()) {
				primaryKeys.add(name);
			}
			columns.add(linked("name", name, "javaType", column.getType(),
					"jdbcType", column.getJdbcType(), "sqlType", column.getSqlTypeName(),
					"primaryKey", column.isPrimaryKey(), "autoIncrement", column.isAutoIncrement(),
					"nullable", column.isNullable(), "defaultValue", column.getDefaultValue()));
		}
		Class<? extends MetaClass> entityClass = client.entityType(tableName);
		return linked("table", entity.getName().toLowerCase(Locale.ROOT), "schema", entity.getNamespace(),
				"columnCount", columns.size(), "primaryKeys", primaryKeys, "columns", columns,
				"entityClass", entityClass.getName(), "unifiedMetaClass", entityClass == MetaClass.class,
				"tip", "列类型跟着表结构走，加列或改列后这里同步变化；每行仍然是 MetaClass");
	}

	/** 按主键取一行，并展示类型化 getter（getString/getBigDecimal/getInt/getLong/getLocalDateTime）。 */
	@GetMapping("/rows/{id}")
	public MetaClass findById(@PathVariable long id) {
		MetaClass row = MetaMapper.findById(TABLE, id)
				.orElseThrow(() -> new IllegalArgumentException("no row with id " + id));
		return row;
	}

	/** 有序、允许 null 值的返回容器（JSON 字段顺序与代码里的书写顺序一致）。 */
	private static Map<String, Object> linked(Object... nameValues) {
		Map<String, Object> out = new LinkedHashMap<>();
		for (int i = 0; i < nameValues.length; i += 2) {
			out.put((String) nameValues[i], nameValues[i + 1]);
		}
		return out;
	}

}
