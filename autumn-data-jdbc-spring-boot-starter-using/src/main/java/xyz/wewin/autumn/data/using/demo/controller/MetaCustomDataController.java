package xyz.wewin.autumn.data.using.demo.controller;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.jayway.jsonpath.Configuration;

import xyz.wewin.autumn.data.common.meta.MetaClass;
import xyz.wewin.autumn.data.jdbc.page.Page;
import xyz.wewin.autumn.data.jdbc.page.Pageable;
import xyz.wewin.autumn.data.meta.jdbc.MetaCustomMapper;
import xyz.wewin.autumn.data.meta.jdbc.sql.MarkedSql;
import xyz.wewin.autumn.data.meta.jdbc.sql.MetaCriteria;

/**
 * XML 文件驱动自定义查询（{@link MetaCustomMapper}）的 HTTP 验证入口：不挂表，按
 * 「XML 文件路径 + 语句 id + MetaCriteria 条件树」调用 {@code meta-data-custom/xml/} 下的自定义查询。
 *
 * <p>与 {@link MetaDataController} 完全分开：表驱动 / 默认语句的验证仍走原控制器（原有 API 未改），
 * 这个控制器只验证新的 XML 自定义查询模式，路径同时挂 {@code /metadata/custom} 与 {@code /meta-data/custom}。</p>
 *
 * <p>推荐调用顺序：{@code GET /metadata/custom/statements?file=report/student_report.xml} 看文件里可调用的
 * 查询语句 id，{@code POST /metadata/custom/query} 用条件树查询：</p>
 *
 * <p>请求体字段（{@code file}/{@code id} 必填，其余可省略）：</p>
 * <ul>
 *   <li>{@code file}：XML 文件路径，相对自定义根 {@code meta-data-custom/xml/}（如
 *       {@code report/student_report.xml}）、绝对路径或 {@code classpath:} 前缀；</li>
 *   <li>{@code id}：语句 id；</li>
 *   <li>{@code mode}：{@code list}（默认）/ {@code one} / {@code count} / {@code page}；只给 {@code page}/{@code size}
 *       不给 {@code mode} 时自动按 {@code page} 走；</li>
 *   <li>{@code where}：条件树。叶子是 {@code {"field":"c.course_name","op":"like","value":"数据"}}，{@code field}
 *       写自定义 SQL 里的列或别名限定列（{@code column} / {@code alias.column}），{@code op} 缺省为 {@code eq}，
 *       支持 {@code eq/ne/gt/ge/lt/le/like/likeLeft/likeRight/notLike/in/notIn/between/notBetween/isNull/isNotNull}；
 *       分组是 {@code {"and":[节点,...]}}、{@code {"or":[节点,...]}}、{@code {"not":节点或节点数组}}，可任意嵌套；
 *       省略、{@code null}、{@code {}}、{@code []} 都等价于「不带条件」，不会报错；</li>
 *   <li>{@code orderBy}：{@code [{"field":"e.score","desc":true}]}，只在 XML 语句写了
 *       {@code ${criteria.orderBy}} 时生效；</li>
 *   <li>{@code type}：可选，VO 类全称（如 {@code xyz...CourseStat}）；带它时走类型化重载返回 VO，
 *       不传时返回动态 {@link MetaClass}（语句 resultType 是 Java VO 时必须传）；</li>
 *   <li>{@code page}/{@code size}：页码（从 0 起）与每页行数，默认 0 / 20。</li>
 * </ul>
 *
 * <p>示例：{@code POST /metadata/custom/query}
 * <pre>{@code
 * {
 *   "file": "report/student_report.xml",
 *   "id": "studentCourses",
 *   "where": {"and": [
 *     {"field": "c.course_name", "op": "like", "value": "数据"},
 *     {"or": [
 *       {"field": "s.id", "op": "eq", "value": 1},
 *       {"field": "c.course_no", "op": "in", "value": ["CS101", "MA201"]}
 *     ]},
 *     {"not": {"field": "c.course_no", "op": "in", "value": ["CS102"]}}
 *   ]},
 *   "orderBy": [{"field": "e.score", "desc": true}],
 *   "page": 0, "size": 10
 * }
 * }</pre>
 * 返回体带文件、语句 id、可用查询语句、条件回显、编译后的 {@code sql} 与绑定实参 {@code args}
 * （只含标识符与 {@code ?}），以及按 mode 对应的 {@code rows}/{@code row}/{@code count} 或分页字段。</p>
 */
@RestController
@RequestMapping({ "/metadata/custom", "/meta-data/custom" })
public class MetaCustomDataController {

	/** 不带 {@code size} 时的一页行数。 */
	private static final int DEFAULT_PAGE_SIZE = 20;

	/** 条件树里表示分组的键：一个节点要么是叶子（{@code field}），要么是其中一种分组。 */
	private static final List<String> GROUP_KEYS = List.of("and", "or", "not");

	/**
	 * 列出某个自定义 XML 文件里可调用的查询语句 id（只列 {@code <select>}）。
	 *
	 * @param file XML 文件路径
	 * @return 文件与语句 id 列表
	 */
	@GetMapping("/statements")
	public Map<String, Object> statements(@RequestParam String file) {
		return linked("file", file, "available", MetaCustomMapper.statementIds(file));
	}

	/**
	 * 按「XML 文件路径 + 语句 id + MetaCriteria 条件树」执行自定义查询。
	 *
     *
     * <pre>
     *     curl \
     *   -X POST \
     *   'http://localhost:8080/metadata/custom/query' \
     *   -H 'Content-Type: application/json' \
     *   --data-raw '{
     *     "file": "report/student_report.xml",
     *     "id": "studentsByIds",
     *     "mode": "page",
     *     "where": {"field": "id", "op": "in", "value": [1, 2]},
     *     "orderBy": [{"field": "amount", "desc": true}],
     *     "page": 0,
     *     "size": 10
     * }'
     * </pre>
	 * @param json 请求体（JSON 对象文本），空体缺 {@code file}/{@code id} 会报错
	 * @return 文件、语句 id、模式、可用语句、条件回显、SQL、绑定实参与查询结果
	 */
	@PostMapping("/query")
	public Map<String, Object> query(@RequestBody(required = false) String json) {
		Object document = Configuration.defaultConfiguration().jsonProvider()
				.parse(json == null || json.isBlank() ? "{}" : json);
		if (!(document instanceof Map<?, ?> request)) {
			throw new IllegalArgumentException("request body must be a JSON object with file/id and optional where/orderBy/mode/page/size");
		}
		String file = requiredText(request.get("file"), "file");
		String id = requiredText(request.get("id"), "id");
		MetaCriteria criteria = criteriaOf(request.get("where"));
		applyOrderBy(criteria, request.get("orderBy"));
		boolean hasPage = request.containsKey("page") || request.containsKey("size");
		String mode = text(request.get("mode"));
		String selected = mode == null || mode.isBlank()
				? (hasPage ? "page" : "list")
				: mode.trim().toLowerCase(Locale.ROOT);
		Pageable pageable = Pageable.of(intValue(request.get("page"), 0, "page"),
				intValue(request.get("size"), DEFAULT_PAGE_SIZE, "size"));
		Class<?> type = resultTypeOf(request.get("type"));

		List<String> available = MetaCustomMapper.statementIds(file);
		MarkedSql sql = MetaCustomMapper.sqlFor(file, id, criteria);
		Map<String, Object> out = linked("file", file, "id", id, "mode", selected, "type",
				type == null ? null : type.getName(), "available", available,
				"where", request.get("where"), "orderBy", request.get("orderBy"),
				"sql", sql.sql(), "args", sql.values());
		switch (selected) {
			case "one" -> out.put("row", type == null
					? MetaCustomMapper.selectOne(file, id, criteria).orElse(null)
					: MetaCustomMapper.selectOne(file, id, criteria, type).orElse(null));
			case "count" -> out.put("count", MetaCustomMapper.selectCount(file, id, criteria));
			case "page" -> {
				Page<?> page = type == null
						? MetaCustomMapper.selectPage(file, id, criteria, pageable)
						: MetaCustomMapper.selectPage(file, id, criteria, pageable, type);
				out.put("page", page.page());
				out.put("size", page.size());
				out.put("total", page.total());
				out.put("totalPages", page.totalPages());
				out.put("rows", page.content());
			}
			default -> out.put("rows", type == null
					? MetaCustomMapper.selectList(file, id, criteria)
					: MetaCustomMapper.selectList(file, id, criteria, type));
		}
		return out;
	}

	/** 可选 {@code type}：VO 类全称；不传表示返回动态 MetaClass（或按语句 resultType 为 MetaClass 定义）。 */
	private static Class<?> resultTypeOf(Object value) {
		String name = text(value);
		if (name == null || name.isBlank()) {
			return null;
		}
		try {
			return Class.forName(name.trim());
		}
		catch (ClassNotFoundException ex) {
			throw new IllegalArgumentException("unknown 'type' class: '" + name.trim() + "'", ex);
		}
	}

	// ------------------------------------------------------------------
	// 条件树（JSON）→ MetaCriteria（字段是自定义 SQL 的列 / 别名限定列）
	// ------------------------------------------------------------------

	/** {@code where} 节点 → 条件构造器：顶层没有节点就是空条件（{@code null} / {@code {}} / {@code []} 都算）。 */
	private static MetaCriteria criteriaOf(Object where) {
		MetaCriteria criteria = new MetaCriteria();
		if (isEmptyNode(where)) {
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

	/** 空条件节点：省略、{@code null}、{@code {}}、{@code []} 都等价于「不带条件」，不报错。 */
	private static boolean isEmptyNode(Object node) {
		if (node == null) {
			return true;
		}
		if (node instanceof Map<?, ?> map) {
			return map.isEmpty();
		}
		if (node instanceof List<?> list) {
			return list.isEmpty();
		}
		return false;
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
			throw new IllegalArgumentException("'field' must be a non-empty column or alias.column expression at " + path);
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
				throw new IllegalArgumentException("'field' must be a non-empty column or alias.column expression at " + path);
			}
			Object desc = item.get("desc");
			boolean descending = Boolean.TRUE.equals(desc) || "true".equalsIgnoreCase(String.valueOf(desc));
			criteria.orderBy(column, !descending);
		}
	}

	private static String text(Object value) {
		return value == null ? null : String.valueOf(value);
	}

	private static String requiredText(Object value, String field) {
		String text = text(value);
		if (text == null || text.isBlank()) {
			throw new IllegalArgumentException("'" + field + "' is required");
		}
		return text.trim();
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

	/** 有序、允许 null 值的返回容器（JSON 字段顺序与代码里的书写顺序一致）。 */
	private static Map<String, Object> linked(Object... nameValues) {
		Map<String, Object> out = new LinkedHashMap<>();
		for (int i = 0; i < nameValues.length; i += 2) {
			out.put((String) nameValues[i], nameValues[i + 1]);
		}
		return out;
	}

}