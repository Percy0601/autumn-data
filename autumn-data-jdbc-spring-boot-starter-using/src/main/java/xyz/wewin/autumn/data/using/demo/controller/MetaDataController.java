package xyz.wewin.autumn.data.using.demo.controller;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.jayway.jsonpath.Configuration;

import xyz.wewin.autumn.data.common.meta.MetaClass;
import xyz.wewin.autumn.data.common.meta.MetaProperty;
import xyz.wewin.autumn.data.common.meta.MetaUtil;
import xyz.wewin.autumn.data.jdbc.page.Page;
import xyz.wewin.autumn.data.jdbc.page.Pageable;
import xyz.wewin.autumn.data.meta.jdbc.MetaMapper;
import xyz.wewin.autumn.data.meta.jdbc.engine.MetaMapperClient;
import xyz.wewin.autumn.data.meta.jdbc.sql.MarkedSql;
import xyz.wewin.autumn.data.meta.jdbc.sql.MetaCriteria;


/**
 * 动态表元数据的 HTTP 验证入口：表结构一律运行期从 {@code DatabaseMetaData} 读出来，
 * 不写死列、不生成实体类，改表之后端点跟着变。
 *
 * <p>推荐调用顺序同 README：{@code GET /metadata/schema} 看表结构，
 * {@code GET /metadata/rows?列=值} 按等值条件翻页查，{@code POST /metadata/rows/search} 用
 * MyBatis-Plus 风格条件树（and/or/not/like/in/between…）查，{@code POST /metadata/rows} 新增，
 * {@code POST /metadata/rows/batch} 批量新增（一个事务，失败整批回滚），{@code PUT /metadata/rows/{id}} 部分更新，{@code GET /metadata/rows/1} 看一行数据与类型化 getter。</p>
 *
 * <p>路径同时挂 {@code /metadata} 与 {@code /meta-data}：README 里的 {@code curl} 可以原样敲，
 * 老调用方已用的 {@code /meta-data} 也不会 404。</p>
 */
@RestController
@RequestMapping({ "/metadata", "/meta-data" })
public class MetaDataController {

	private final MetaTransactionService transactions;

	public MetaDataController(MetaTransactionService transactions) {
		this.transactions = transactions;
	}

	/** 演示表：学生主表，选课示例里的其它五张表都以它为中心。 */
	static final String TABLE = "meta_student";

	/** 查询参数里不当作列名的控制键：{@code table} 选表，{@code page}/{@code size} 翻页。 */
	private static final Set<String> CONTROL_PARAMS = Set.of("table", "page", "size");

	/** 不带 {@code size} 时的一页行数。 */
	private static final int DEFAULT_PAGE_SIZE = 20;

	/** 条件树里表示分组的键：一个节点要么是叶子（{@code field}），要么是其中一种分组。 */
	private static final List<String> GROUP_KEYS = List.of("and", "or", "not");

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
	 * 写在 {@code meta-data-custom/xml} 的自定义语句里用 {@code selectPage/selectList} 调用。</p>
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
				"tip", "等值条件；and/or/not/like 等组合条件用 POST /metadata/rows/search");
	}

	/**
	 * 条件查询（条件构造器版）：请求体是一棵 JSON 条件树，对照 MyBatis-Plus 的 {@code Wrapper}：
	 * 分组 {@code and}/{@code or}/{@code not} + 叶子 {@code {"field","op","value"}}，
	 * 由 {@link MetaCriteria} 编译成参数化 SQL 执行，值全部走绑定槽。
	 *
	 * <p>请求体字段（都可省略）：</p>
	 * <ul>
	 *   <li>{@code table}：表名，默认 {@value #TABLE}；</li>
	 *   <li>{@code where}：条件节点。叶子是 {@code {"field":"qty","op":"ge","value":2}}，
	 *       {@code op} 缺省为 {@code eq}，支持 {@code eq/ne/gt/ge/lt/le/like/likeLeft/likeRight/notLike/
	 *       in/notIn/between/notBetween/isNull/isNotNull}；分组是 {@code {"and":[节点,...]}}、
	 *       {@code {"or":[节点,...]}}、{@code {"not":节点或节点数组}}，可任意嵌套；</li>
	 *   <li>{@code orderBy}：{@code [{"field":"qty","desc":true}]}，不传时按主键升序；</li>
	 *   <li>{@code page}/{@code size}：页码（从 0 起）与每页行数，默认 0 / 20。</li>
	 * </ul>
	 *
	 * <p>示例：{@code POST /metadata/rows/search}
	 * <pre>{@code
	 * {
	 *   "where": {"and": [
	 *     {"field": "qty", "op": "ge", "value": 2},
	 *     {"or": [
	 *       {"field": "name", "op": "like", "value": "张"},
	 *       {"field": "amount", "op": "gt", "value": 91}
	 *     ]},
	 *     {"not": {"field": "id", "op": "in", "value": [1, 2, 3]}}
	 *   ]},
	 *   "orderBy": [{"field": "qty", "desc": true}],
	 *   "page": 0, "size": 10
	 * }
	 * }</pre>
	 *
	 * <p>返回同 {@link #findRows(Map)} 的分页字段，另带回显的 {@code where}/{@code orderBy}、编译后的
	 * {@code sql} 与绑定实参 {@code args}（只含标识符与 {@code ?}，方便核对生成结果）。</p>
	 *
	 * @param json 条件查询请求体（JSON 对象文本），空体等价于无条件分页
	 * @return 表名、条件回显、生成的 SQL、分页信息与本页行
	 */
	@PostMapping("/rows/search")
	public Map<String, Object> search(@RequestBody(required = false) String json) {
		Object document = Configuration.defaultConfiguration().jsonProvider()
				.parse(json == null || json.isBlank() ? "{}" : json);
		if (!(document instanceof Map<?, ?> request)) {
			throw new IllegalArgumentException("request body must be a JSON object with optional where/orderBy/page/size");
		}
		String tableName = tableName(text(request.get("table")));
		MetaCriteria criteria = criteriaOf(request.get("where"));
		applyOrderBy(criteria, request.get("orderBy"));
		Pageable pageable = Pageable.of(intValue(request.get("page"), 0, "page"),
				intValue(request.get("size"), DEFAULT_PAGE_SIZE, "size"));
		MetaClass condition = MetaMapper.defaultClient().newEntity(tableName);
		MarkedSql sql = MetaMapper.sqlFor(tableName, criteria);
		Page<MetaClass> page = MetaMapper.findPage(tableName, criteria, pageable);
		return linked("table", shownName(condition), "where", request.get("where"),
				"orderBy", request.get("orderBy"), "sql", sql.sql(), "args", sql.values(),
				"page", page.page(), "size", page.size(), "total", page.total(),
				"totalPages", page.totalPages(), "rows", page.content(),
				"tip", "where 为条件树：and/or/not 分组 + field/op/value 叶子；sql 只含标识符与 ?，值在 args 里");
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
	 * <p>保存动作委托给 {@link MetaTransactionService#save(String, String)}（独立 Bean 上的
	 * {@code @Transactional}，靠代理生效），因此这个端点本身就跑在一个 Spring 事务里；
	 * 需要多行原子写用 {@link #saveAll(String, String)}。</p>
	 *
	 * @param table 目标表名，为空时取演示表
	 * @param json 列名到值的 JSON 对象文本；值按列类型转换
	 * @return 落库后的行（自增主键已回填）
	 */
	@PostMapping("/rows")
	public MetaClass save(@RequestParam(required = false) String table, @RequestBody String json) {
		return this.transactions.save(tableName(table), json);
	}

	/**
	 * 批量新增（事务）：请求体是 JSON 数组，每项一行对象，语义同 {@link #save(String, String)}。
	 * 整批写在一个 {@code @Transactional} 方法里（{@link MetaTransactionService#saveAll}），
	 * 任意一行失败整批回滚。
	 *
	 * <p>示例：{@code POST /metadata/rows/batch}
	 * 体 {@code [{"name":"甲","amount":1.00,"qty":1},{"name":"乙","amount":2.00,"qty":2}]}，
	 * 返回 {@code {"table":"meta_student","saved":2,"rows":[...]}}，自增主键已回填。</p>
	 *
	 * @param table 目标表名，为空时取演示表
	 * @param json  非空 JSON 数组文本，每项是「列名 → 值」的对象
	 * @return 表名、保存行数与落库后的行
	 */
	@PostMapping("/rows/batch")
	public Map<String, Object> saveAll(@RequestParam(required = false) String table, @RequestBody String json) {
		String tableName = tableName(table);
		List<MetaClass> saved = this.transactions.saveAll(tableName, json);
		return linked("table", tableName.toLowerCase(Locale.ROOT), "saved", saved.size(), "rows", saved);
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

	// ------------------------------------------------------------------
	// 条件树（JSON）→ MetaCriteria
	// ------------------------------------------------------------------

	/** {@code where} 节点 → 条件构造器：顶层没有节点就是空条件（全表分页）。 */
	private static MetaCriteria criteriaOf(Object where) {
		MetaCriteria criteria = new MetaCriteria();
		if (where == null) {
			return criteria;
		}
		Map<?, ?> map = jsonObject(where, "where");
		// 顶层就是 and/or 分组时直接铺到根上，省掉一层多余的括号
		if (!map.containsKey("field") && map.containsKey("and")) {
			addChildren(criteria, jsonArray(map.get("and"), "where.and"), false, "where.and");
		}
		else if (!map.containsKey("field") && map.containsKey("or")) {
			addChildren(criteria, jsonArray(map.get("or"), "where.or"), true, "where.or");
		}
		else {
			addNode(criteria, false, where, "where");
		}
		return criteria;
	}

	/**
	 * 把一个节点挂到 {@code target} 上：{@code or} 表示该节点与兄弟节点用 OR 连接（由父分组决定），
	 * 否则用 AND；分组节点本身始终带括号。
	 */
	private static void addNode(MetaCriteria target, boolean or, Object node, String path) {
		Map<?, ?> map = jsonObject(node, path);
		boolean hasField = map.containsKey("field");
		List<String> groups = new ArrayList<>();
		for (String key : GROUP_KEYS) {
			if (map.containsKey(key)) {
				groups.add(key);
			}
		}
		if (hasField == !groups.isEmpty()) {
			throw new IllegalArgumentException("condition node at " + path
					+ " must be either a leaf {\"field\",\"op\",\"value\"} or one group {\"and\"/\"or\"/\"not\"}");
		}
		if (hasField) {
			if (or) {
				target.or();
			}
			else {
				target.and();
			}
			addLeaf(target, map, path);
			return;
		}
		String key = groups.get(0);
		if (key.equals("not")) {
			if (or) {
				target.or();
			}
			else {
				target.and();
			}
			Object body = map.get("not");
			target.not(inner -> addNotBody(inner, body, path + ".not"));
			return;
		}
		boolean groupOr = key.equals("or");
		List<?> children = jsonArray(map.get(key), path + "." + key);
		Consumer<MetaCriteria> body = inner -> addChildren(inner, children, groupOr, path + "." + key);
		if (or) {
			target.or(body);
		}
		else {
			target.and(body);
		}
	}

	/** {@code not} 的分组体：单个节点直接放，数组按 AND 连接后整体取反。 */
	private static void addNotBody(MetaCriteria inner, Object body, String path) {
		if (body instanceof List<?> children) {
			addChildren(inner, children, false, path);
			return;
		}
		addNode(inner, false, body, path);
	}

	private static void addChildren(MetaCriteria group, List<?> children, boolean or, String path) {
		if (children.isEmpty()) {
			throw new IllegalArgumentException("condition group at " + path + " must not be empty");
		}
		for (int i = 0; i < children.size(); i++) {
			addNode(group, or && i > 0, children.get(i), path + "[" + i + "]");
		}
	}

	private static void addLeaf(MetaCriteria target, Map<?, ?> map, String path) {
		Object field = map.get("field");
		if (!(field instanceof String column) || column.isBlank()) {
			throw new IllegalArgumentException("'field' must be a non-empty column name at " + path);
		}
		String op = map.get("op") == null ? "eq" : String.valueOf(map.get("op")).trim();
		Object value = map.get("value");
		switch (op.toLowerCase(Locale.ROOT)) {
			case "eq" -> target.eq(column, value);
			case "ne" -> target.ne(column, value);
			case "gt" -> target.gt(column, value);
			case "ge" -> target.ge(column, value);
			case "lt" -> target.lt(column, value);
			case "le" -> target.le(column, value);
			case "like" -> target.like(column, value);
			case "likeleft" -> target.likeLeft(column, value);
			case "likeright" -> target.likeRight(column, value);
			case "notlike" -> target.notLike(column, value);
			case "in" -> target.in(column, jsonArray(value, path + ".value"));
			case "notin" -> target.notIn(column, jsonArray(value, path + ".value"));
			case "between" -> target.between(column, bound(value, 0, path), bound(value, 1, path));
			case "notbetween" -> target.notBetween(column, bound(value, 0, path), bound(value, 1, path));
			case "isnull" -> target.isNull(column);
			case "isnotnull" -> target.isNotNull(column);
			default -> throw new IllegalArgumentException("unknown op '" + op + "' at " + path
					+ "; supported: eq, ne, gt, ge, lt, le, like, likeLeft, likeRight, notLike, in, notIn, "
					+ "between, notBetween, isNull, isNotNull");
		}
	}

	private static Map<?, ?> jsonObject(Object node, String path) {
		if (node instanceof Map<?, ?> map && !map.isEmpty()) {
			return map;
		}
		throw new IllegalArgumentException("condition node at " + path + " must be a non-empty JSON object");
	}

	private static List<?> jsonArray(Object value, String path) {
		if (value instanceof List<?> list) {
			return list;
		}
		throw new IllegalArgumentException("'" + path + "' must be a JSON array, got "
				+ (value == null ? "null" : value.getClass().getSimpleName()));
	}

	private static Object bound(Object value, int index, String path) {
		List<?> bounds = jsonArray(value, path + ".value");
		if (bounds.size() != 2) {
			throw new IllegalArgumentException("'" + path + ".value' must be a JSON array of exactly two values "
					+ "[from, to], got " + bounds.size());
		}
		return bounds.get(index);
	}

	private static void applyOrderBy(MetaCriteria criteria, Object orderBy) {
		if (orderBy == null) {
			return;
		}
		if (!(orderBy instanceof List<?> items)) {
			throw new IllegalArgumentException("'orderBy' must be a JSON array of {\"field\":\"column\",\"desc\":true}");
		}
		for (int i = 0; i < items.size(); i++) {
			String path = "orderBy[" + i + "]";
			Map<?, ?> item = jsonObject(items.get(i), path);
			Object field = item.get("field");
			if (!(field instanceof String column) || column.isBlank()) {
				throw new IllegalArgumentException("'field' must be a non-empty column name at " + path);
			}
			Object desc = item.get("desc");
			boolean descending = Boolean.TRUE.equals(desc) || "true".equalsIgnoreCase(String.valueOf(desc));
			criteria.orderBy(column, !descending);
		}
	}

	private static String text(Object value) {
		return value == null ? null : String.valueOf(value);
	}

	private static int intValue(Object value, int defaultValue, String field) {
		if (value == null) {
			return defaultValue;
		}
		if (value instanceof Number number) {
			return number.intValue();
		}
		if (value instanceof String text) {
			if (text.isBlank()) {
				return defaultValue;
			}
			try {
				return Integer.parseInt(text.trim());
			}
			catch (NumberFormatException ex) {
				throw new IllegalArgumentException("'" + field + "' must be a number, got '" + text + "'");
			}
		}
		throw new IllegalArgumentException("'" + field + "' must be a number, got '" + value + "'");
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
