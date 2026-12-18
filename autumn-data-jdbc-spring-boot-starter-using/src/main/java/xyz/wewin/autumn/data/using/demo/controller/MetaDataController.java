package xyz.wewin.autumn.data.using.demo.controller;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import xyz.wewin.autumn.data.common.meta.MetaClass;
import xyz.wewin.autumn.data.common.meta.MetaProperty;
import xyz.wewin.autumn.data.common.meta.MetaUtil;
import xyz.wewin.autumn.data.jdbc.page.Page;
import xyz.wewin.autumn.data.jdbc.page.Pageable;
import xyz.wewin.autumn.data.meta.jdbc.MetaMapper;
import xyz.wewin.autumn.data.meta.jdbc.engine.MetaMapperClient;


/**
 * 动态表元数据的 HTTP 验证入口：表结构一律运行期从 {@code DatabaseMetaData} 读出来，
 * 不写死列、不生成实体类，改表之后端点跟着变。
 *
 * <p>推荐调用顺序同 README：{@code GET /metadata/schema} 看表结构，
 * {@code GET /metadata/rows?列=值} 按条件翻页查，{@code POST /metadata/rows} 新增，
 * {@code PUT /metadata/rows/{id}} 部分更新，{@code GET /metadata/rows/1} 看一行数据与类型化 getter。</p>
 *
 * <p>路径同时挂 {@code /metadata} 与 {@code /meta-data}：README 里的 {@code curl} 可以原样敲，
 * 老调用方已用的 {@code /meta-data} 也不会 404。</p>
 */
@RestController
@RequestMapping({ "/metadata", "/meta-data" })
public class MetaDataController {

	/** 演示表：学生主表，选课示例里的其它五张表都以它为中心。 */
	static final String TABLE = "meta_student";

	/** 查询参数里不当作列名的控制键：{@code table} 选表，{@code page}/{@code size} 翻页。 */
	private static final Set<String> CONTROL_PARAMS = Set.of("table", "page", "size");

	/** 不带 {@code size} 时的一页行数。 */
	private static final int DEFAULT_PAGE_SIZE = 20;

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
		String tableName = tableName(table);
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
		return linked("table", shownName(entity), "schema", entity.getNamespace(),
				"columnCount", columns.size(), "primaryKeys", primaryKeys, "columns", columns,
				"entityClass", entityClass.getName(), "unifiedMetaClass", entityClass == MetaClass.class,
				"tip", "列类型跟着表结构走，加列或改列后这里同步变化；每行仍然是 MetaClass");
	}

	/**
	 * 条件查询：URL 上的每个查询参数就是一条等值条件，赋了值的列才进 WHERE，与 XML 里的
	 * {@code <if test="列 != null">} 一一对应。
	 *
	 * <p>{@code table} / {@code page} / {@code size} 是控制键，其余键按列名处理（大小写不敏感）。
	 * 值一律按列的真实 JDBC 类型转换，所以 {@code qty=3}、{@code amount=88.50} 这类字符串可以直传；
	 * 空的参数值等于不约束该列。写错列名直接报错，不会静默返回全表——查询条件被悄悄丢掉比少查更危险。</p>
	 *
	 * <p>示例：{@code GET /metadata/rows?qty=3}、{@code GET /metadata/rows?table=meta_course&page=1&size=5}，
	 * 不带任何条件即按主键顺序翻页。范围、模糊、排序、IN 这类条件属于语句资产，
	 * 写在 spec XML 的自定义语句里用 {@code selectPage/selectList} 调用。</p>
	 *
	 * @param params 全部查询参数，含控制键与列条件
	 * @return 命中的条件、分页信息与本页行
	 */
	@GetMapping("/rows")
	public Map<String, Object> findRows(@RequestParam Map<String, String> params) {
		String tableName = tableName(params.get("table"));
		MetaClass condition = MetaMapper.defaultClient().newEntity(tableName);
		Map<String, Object> applied = new LinkedHashMap<>();
		for (Map.Entry<String, String> entry : params.entrySet()) {
			String column = entry.getKey();
			if (CONTROL_PARAMS.contains(column.toLowerCase(Locale.ROOT))) {
				continue;
			}
			String value = entry.getValue();
			if (value == null || value.isBlank()) {
				continue;
			}
			if (!condition.has(column)) {
				throw new IllegalArgumentException("unknown column '" + column + "' for table '" + tableName
						+ "'; queryable columns: " + columnNames(condition));
			}
			condition.set(column, value);
			applied.put(column.toLowerCase(Locale.ROOT), value);
		}
		Pageable pageable = Pageable.of(intParam(params, "page", 0), intParam(params, "size", DEFAULT_PAGE_SIZE));
		Page<MetaClass> page = MetaMapper.findPage(tableName, condition, pageable);
		return linked("table", shownName(condition), "conditions", applied,
				"page", page.page(), "size", page.size(), "total", page.total(),
				"totalPages", page.totalPages(), "rows", page.content(),
				"tip", "等值条件；范围/模糊/排序写 spec XML 的自定义语句");
	}

	/** 按主键取一行，并展示类型化 getter（getString/getBigDecimal/getInt/getLong/getLocalDateTime）。 */
	@GetMapping("/rows/{id}")
	public MetaClass findById(@PathVariable long id) {
		MetaClass row = MetaMapper.findById(TABLE, id)
				.orElseThrow(() -> new IllegalArgumentException("no row with id " + id));
		return row;
	}

	/**
	 * 新增：请求体是一段 JSON 对象（列名 → 值），写哪些列由 JSON 里出现的键决定，自增主键回填到返回值上。
	 *
	 * <p>按字符串收体，再交给 {@link MetaUtil#metaClass(MetaClass, String, String...)} 填实体：
	 * 字段清单来自 {@code newEntity(表名)} 读出的表结构，不查 {@code meta-model.json}。
	 * 因此 {@code MetaUtil.metaClass("meta_student", json)} 那个重载会报「未定义的元类」——
	 * 它按 JSON 元模型里的类定义解析，动态表并不在模型里注册。</p>
	 *
	 * <p>走框架的 {@code changed('列')} 谓词：值为 {@code null} 的键等同没写，交给库的默认值；
	 * 实体上没有的键直接报错并列出可用字段，不静默丢弃。</p>
	 *
	 * <p>示例：{@code POST /metadata/rows?table=meta_student}
	 * 体 {@code {"name":"王五","amount":12.30,"qty":1}}，返回带生成 id 的整行。</p>
	 *
	 * @param table 目标表名，为空时取演示表
	 * @param json 列名到值的 JSON 对象文本；值按列类型转换
	 * @return 落库后的行（自增主键已回填）
	 */
	@PostMapping("/rows")
	public MetaClass save(@RequestParam(required = false) String table, @RequestBody String json) {
		MetaClass entity = MetaMapper.defaultClient().newEntity(tableName(table));
        entity = MetaUtil.metaClass(entity, json);
		return MetaMapper.save(entity);
	}

	/**
	 * 部分更新：主键走路径，请求体只放「要改的列」的 JSON，因此没提的列保持库里原值。
	 *
	 * <p>{@code PUT} 与 {@code PATCH} 各挂一个入口，落到同一段逻辑：语义上这是 patch，
	 * 但调用方习惯用 PUT 表达「更新一行」。
	 * 主键列以路径为准，体里出现的同名键直接忽略（{@code MetaUtil.metaClass} 的跳过名单）——
	 * 框架本身也拒绝更新主键。影响行数为 0 时不报错：行不存在与「值本来就一样」在有些库上都返回 0，
	 * 返回体里 {@code row} 为 null 即行不存在。</p>
	 *
	 * @param id 主键值，按主键列类型转换
	 * @param table 目标表名，为空时取演示表
	 * @param json 要改的列（JSON 对象文本），不能只有主键列、也不能全是 {@code null}
	 * @return 表名、主键、影响行数与更新后回读的行
	 */
	@PutMapping("/rows/{id}")
	public Map<String, Object> update(@PathVariable String id, @RequestParam(required = false) String table,
			@RequestBody String json) {
		return updateRow(id, table, json);
	}

	/** 与 {@link #update(String, String, String)} 同义，PATCH 版本。 */
	@PatchMapping("/rows/{id}")
	public Map<String, Object> patch(@PathVariable String id, @RequestParam(required = false) String table,
			@RequestBody String json) {
		return updateRow(id, table, json);
	}

	private static Map<String, Object> updateRow(String id, String table, String json) {
		String tableName = tableName(table);
		MetaClass entity = MetaMapper.defaultClient().newEntity(tableName);
		MetaProperty key = singlePrimaryKey(entity, tableName);
		// 主键只做定位：写值但不算脏列，否则「主键不能更新」的校验会先把它拦下。
		key.setValue(id);
		MetaUtil.metaClass(entity, json, key.getName());
		if (!entity.hasChanges()) {
			throw new IllegalArgumentException("nothing to update for table '" + tableName
					+ "'; send at least one non-null column other than primary key '" + key.getName() + "'");
		}
		int updated = MetaMapper.update(entity);
		MetaClass row = MetaMapper.findById(tableName, id).orElse(null);
		return linked("table", shownName(entity), "id", id, "updated", updated, "row", row);
	}

	/** 更新/回读要按一列定位：复合主键走 {@code findOne(params)}，这里直接拒绝。 */
	private static MetaProperty singlePrimaryKey(MetaClass entity, String tableName) {
		List<MetaProperty> keys = new ArrayList<>();
		for (MetaProperty column : entity.getProperties()) {
			if (column.isPrimaryKey()) {
				keys.add(column);
			}
		}
		if (keys.size() != 1) {
			throw new IllegalArgumentException("table '" + tableName + "' has " + keys.size()
					+ " primary key columns; this endpoint locates the row by one id");
		}
		return keys.get(0);
	}

	private static String columnNames(MetaClass entity) {
		List<String> names = new ArrayList<>();
		for (MetaProperty column : entity.getProperties()) {
			names.add(column.getName().toLowerCase(Locale.ROOT));
		}
		return names.toString();
	}

	private static int intParam(Map<String, String> params, String name, int defaultValue) {
		String text = params.get(name);
		if (text == null || text.isBlank()) {
			return defaultValue;
		}
		try {
			return Integer.parseInt(text.trim());
		}
		catch (NumberFormatException ex) {
			throw new IllegalArgumentException("query parameter '" + name + "' must be a number, got '" + text + "'");
		}
	}

	private static String tableName(String table) {
		return table == null || table.isBlank() ? TABLE : table.trim();
	}

	/** 统一小写输出：H2 的 {@code META_STUDENT} 与 MySQL 的 {@code meta_student} 在 JSON 里同形。 */
	private static String shownName(MetaClass entity) {
		return entity.getName() == null ? null : entity.getName().toLowerCase(Locale.ROOT);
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
