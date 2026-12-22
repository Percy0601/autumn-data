package xyz.wewin.autumn.data.meta.jdbc.sql;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

import xyz.wewin.autumn.data.common.dialect.Dialect;
import xyz.wewin.autumn.data.common.meta.MetaProperty;
import xyz.wewin.autumn.data.meta.jdbc.metadata.MetaTable;

/**
 * 动态表的条件构造器：MyBatis-Plus {@code Wrapper} 风格的链式查询条件。
 *
 * <p>和「参数实体 + XML {@code <if>}」的等值查询相比，这里把比较、模糊、IN、区间、判空、
 * and/or/not 分组与排序都做成 Java 侧能直接表达的结构，再编译成带 {@code ?} 槽位的
 * {@link MarkedSql}，交给与 XML 语句同一套执行计划（列类型收口、预编译缓存、分页计数）。</p>
 *
 * <p>用法与 MyBatis-Plus 一致：默认 {@code AND} 连接，{@link #or()} 改紧随其后的一个条件的连接符，
 * {@link #and(Consumer)} / {@link #or(Consumer)} 连一个括号分组，{@link #not(Consumer)} 连一个
 * {@code NOT (...)} 分组：</p>
 *
 * <pre>{@code
 * MetaCriteria criteria = new MetaCriteria()
 *         .ge("qty", 2)
 *         .and(w -> w.like("name", "张").or().gt("amount", 10))
 *         .not(w -> w.isNull("created_at"))
 *         .orderByDesc("qty");
 * Page<MetaClass> page = MetaMapper.findPage("meta_student", criteria, Pageable.of(0, 20));
 * }</pre>
 *
 * <p>生成的 SQL <b>只有标识符与 {@code ?}</b>，值全进绑定槽：列名先按 {@link MetaTable} 校验
 * （大小写不敏感，取表里的规范列名）再按方言加引号，写错列名直接报错；表有逻辑删除列时自动追加
 * {@code AND 逻辑列 = 未删除字面量}，并把用户条件整体括起来，避免 {@code OR} 把过滤条件放出去。</p>
 *
 * <p>在同一个分组里混用 {@code AND}/{@code OR} 时优先级交给数据库（{@code AND} 高于 {@code OR}），
 * 与 MyBatis-Plus 展开后的 SQL 一致；想要其它结合方式就用分组显式套括号。</p>
 */
public final class MetaCriteria {

	/** 模糊条件的绑定槽前缀：拼好的模式串不是列值，用非列名 ref 让编译器按普通值槽绑定。 */
	private static final String PATTERN_REF_PREFIX = "pattern:";

	private enum Connector {
		AND, OR
	}

	private enum Op {
		EQ, NE, GT, GE, LT, LE, LIKE, LIKE_LEFT, LIKE_RIGHT, NOT_LIKE, IN, NOT_IN, BETWEEN, NOT_BETWEEN,
		IS_NULL, IS_NOT_NULL
	}

	private record Leaf(String column, Op op, Object value) {
	}

	private record Item(Connector connector, boolean negate, Object condition) {
	}

	private record Order(String column, boolean ascending) {
	}

	private final List<Item> items = new ArrayList<>();

	private final List<Order> orders = new ArrayList<>();

	private Connector pending = Connector.AND;

	// ------------------------------------------------------------------
	// 连接符与分组
	// ------------------------------------------------------------------

	/** 下一个条件用 {@code AND} 连接（默认）。 */
	public MetaCriteria and() {
		this.pending = Connector.AND;
		return this;
	}

	/** 下一个条件用 {@code OR} 连接；只作用于紧随其后的一个条件，之后回到 {@code AND}。 */
	public MetaCriteria or() {
		this.pending = Connector.OR;
		return this;
	}

	/** 用 {@code AND} 连接一个括号分组；分组内部从默认 {@code AND} 重新开始。 */
	public MetaCriteria and(Consumer<MetaCriteria> nested) {
		return group(Connector.AND, false, nested);
	}

	/** 用 {@code OR} 连接一个括号分组。 */
	public MetaCriteria or(Consumer<MetaCriteria> nested) {
		return group(Connector.OR, false, nested);
	}

	/** 用当前连接符（默认 {@code AND}）连接一个 {@code NOT (...)} 分组。 */
	public MetaCriteria not(Consumer<MetaCriteria> nested) {
		return group(consumeConnector(), true, nested);
	}

	// ------------------------------------------------------------------
	// 叶子条件
	// ------------------------------------------------------------------

	public MetaCriteria eq(String column, Object value) {
		return leaf(column, Op.EQ, value);
	}

	public MetaCriteria ne(String column, Object value) {
		return leaf(column, Op.NE, value);
	}

	public MetaCriteria gt(String column, Object value) {
		return leaf(column, Op.GT, value);
	}

	public MetaCriteria ge(String column, Object value) {
		return leaf(column, Op.GE, value);
	}

	public MetaCriteria lt(String column, Object value) {
		return leaf(column, Op.LT, value);
	}

	public MetaCriteria le(String column, Object value) {
		return leaf(column, Op.LE, value);
	}

	/** {@code LIKE '%值%'}；通配符不转义，与 MyBatis-Plus 的 {@code like} 一致。 */
	public MetaCriteria like(String column, Object value) {
		return leaf(column, Op.LIKE, value);
	}

	/** {@code LIKE '%值'}。 */
	public MetaCriteria likeLeft(String column, Object value) {
		return leaf(column, Op.LIKE_LEFT, value);
	}

	/** {@code LIKE '值%'}。 */
	public MetaCriteria likeRight(String column, Object value) {
		return leaf(column, Op.LIKE_RIGHT, value);
	}

	public MetaCriteria notLike(String column, Object value) {
		return leaf(column, Op.NOT_LIKE, value);
	}

	public MetaCriteria in(String column, Collection<?> values) {
		Object copy = values == null ? null : new ArrayList<>(values);
		return leaf(column, Op.IN, copy);
	}

	public MetaCriteria in(String column, Object... values) {
		return in(column, values == null ? List.of() : new ArrayList<>(Arrays.asList(values)));
	}

	public MetaCriteria notIn(String column, Collection<?> values) {
		Object copy = values == null ? null : new ArrayList<>(values);
		return leaf(column, Op.NOT_IN, copy);
	}

	public MetaCriteria notIn(String column, Object... values) {
		return notIn(column, values == null ? List.of() : new ArrayList<>(Arrays.asList(values)));
	}

	/** {@code BETWEEN from AND to}，两端包含。 */
	public MetaCriteria between(String column, Object from, Object to) {
		return leaf(column, Op.BETWEEN, Arrays.asList(from, to));
	}

	public MetaCriteria notBetween(String column, Object from, Object to) {
		return leaf(column, Op.NOT_BETWEEN, Arrays.asList(from, to));
	}

	public MetaCriteria isNull(String column) {
		return leaf(column, Op.IS_NULL, null);
	}

	public MetaCriteria isNotNull(String column) {
		return leaf(column, Op.IS_NOT_NULL, null);
	}

	// ------------------------------------------------------------------
	// 排序
	// ------------------------------------------------------------------

	/** 追加升序排序列；不调用任何排序方法时默认按主键升序。 */
	public MetaCriteria orderByAsc(String... columns) {
		return order(true, columns);
	}

	/** 追加降序排序列。 */
	public MetaCriteria orderByDesc(String... columns) {
		return order(false, columns);
	}

	/** 追加一个排序列；{@code ascending=true} 升序。 */
	public MetaCriteria orderBy(String column, boolean ascending) {
		if (column == null || column.isBlank()) {
			throw new IllegalArgumentException("order by column must not be blank");
		}
		this.orders.add(new Order(column.trim(), ascending));
		return this;
	}

	/** 没有任何查询条件（只有排序也算空条件：查询退化为按主键 / 指定列排序的全表分页）。 */
	public boolean isEmpty() {
		return this.items.isEmpty();
	}

	/** 是否带了显式排序（{@link #orderByAsc}/{@link #orderByDesc}/{@link #orderBy}）。 */
	public boolean hasOrder() {
		return !this.orders.isEmpty();
	}

	// ------------------------------------------------------------------
	// 编译成 SQL + 绑定槽
	// ------------------------------------------------------------------

	/**
	 * 编译成完整的 SELECT 语句（列清单、逻辑删除过滤、ORDER BY 都在内，不含分页片段）+ 绑定槽；
	 * 列名一律对照 {@code table} 校验并按 {@code dialect} 加引号，值全部进 {@code ?} 槽位。
	 */
	public MarkedSql selectSql(MetaTable table, Dialect dialect) {
		Objects.requireNonNull(table, "table");
		Objects.requireNonNull(dialect, "dialect");
		StringBuilder sql = new StringBuilder("SELECT ");
		List<MetaProperty> columns = table.columns();
		for (int i = 0; i < columns.size(); i++) {
			if (i > 0) {
				sql.append(", ");
			}
			sql.append(dialect.quoteIdentifier(columns.get(i).getName()));
		}
		sql.append(" FROM ").append(dialect.quoteIdentifier(table.name()));
		List<String> refs = new ArrayList<>();
		List<Object> values = new ArrayList<>();
		StringBuilder where = new StringBuilder();
		renderItems(this, tableResolver(table, dialect), where, refs, values);
		String logic = logicPredicate(table, dialect);
		if (!where.isEmpty() || logic != null) {
			sql.append(" WHERE ");
			if (!where.isEmpty()) {
				// 有逻辑删除过滤时给用户条件整体套括号，避免 OR 把过滤条件放出去；没有时保持原样更好读
				if (logic != null) {
					sql.append('(').append(where).append(')');
				}
				else {
					sql.append(where);
				}
				if (logic != null) {
					sql.append(" AND ");
				}
			}
			if (logic != null) {
				sql.append(logic);
			}
		}
		String orderBy = orderBy(table, dialect);
		if (!orderBy.isEmpty()) {
			sql.append(" ORDER BY ").append(orderBy);
		}
		return new MarkedSql(sql.toString(), refs, values);
	}

	/** 只编译 WHERE 表达式（不含 {@code WHERE} 关键字与逻辑删除过滤），便于诊断条件展开成什么。 */
	public MarkedSql whereSql(MetaTable table, Dialect dialect) {
		Objects.requireNonNull(table, "table");
		Objects.requireNonNull(dialect, "dialect");
		StringBuilder sql = new StringBuilder();
		List<String> refs = new ArrayList<>();
		List<Object> values = new ArrayList<>();
		renderItems(this, tableResolver(table, dialect), sql, refs, values);
		return new MarkedSql(sql.toString(), refs, values);
	}

	/**
	 * 不挂表（自定义 XML 查询）的 WHERE 片段：列按自由 SQL 列引用（{@code column} 或
	 * {@code alias.column}）原样拼入，不查表元数据、不加引号、不追加逻辑删除过滤；
	 * 值仍全部进 {@code ?} 槽位，与表驱动的条件构造器共用同一套运算符与分组语义。
	 */
	public MarkedSql freeWhereSql() {
		StringBuilder sql = new StringBuilder();
		List<String> refs = new ArrayList<>();
		List<Object> values = new ArrayList<>();
		renderItems(this, MetaCriteria::freeColumn, sql, refs, values);
		return new MarkedSql(sql.toString(), refs, values);
	}

	/**
	 * 不挂表的 ORDER BY 片段（不含 {@code ORDER BY} 关键字，只输出显式排序；没有显式排序时为空串）。
	 * 列同样按自由 SQL 列引用校验，与 {@link #freeWhereSql()} 使用同一套标识符白名单。
	 */
	public String freeOrderBy() {
		StringBuilder out = new StringBuilder();
		for (Order order : this.orders) {
			ColumnRef column = freeColumn(order.column());
			appendOrder(out, column.sql(), order.ascending());
		}
		return out.toString();
	}

	/**
	 * 编译 ORDER BY 子句（不含 {@code ORDER BY} 关键字）：显式排序优先，没有时按主键升序，主键也没有则空串。
	 */
	public String orderBy(MetaTable table, Dialect dialect) {
		Objects.requireNonNull(table, "table");
		Objects.requireNonNull(dialect, "dialect");
		StringBuilder out = new StringBuilder();
		if (this.orders.isEmpty()) {
			for (MetaProperty key : table.primaryKeys()) {
				appendOrder(out, dialect.quoteIdentifier(key.getName()), true);
			}
			return out.toString();
		}
		ColumnResolver resolver = tableResolver(table, dialect);
		for (Order order : this.orders) {
			ColumnRef column = resolver.resolve(order.column());
			appendOrder(out, column.sql(), order.ascending());
		}
		return out.toString();
	}

	/** 表驱动：列必须能在 {@link MetaTable} 找到，SQL 里拼按方言加引号的规范列名。 */
	private static ColumnResolver tableResolver(MetaTable table, Dialect dialect) {
		return column -> {
			MetaProperty property = table.findColumn(column);
			if (property == null) {
				throw unknownColumn(table, column);
			}
			return new ColumnRef(dialect.quoteIdentifier(property.getName()), property.getName());
		};
	}

	/** 不挂表：列按自由 SQL 列引用校验后原样拼入（{@code column} 或 {@code alias.column}，可多级限定）。 */
	private static ColumnRef freeColumn(String column) {
		String name = column == null ? "" : column.trim();
		if (!isColumnReference(name)) {
			throw new IllegalArgumentException("invalid SQL column reference '" + column
					+ "' for custom XML query; expected 'column' or 'alias.column'");
		}
		return new ColumnRef(name, name);
	}

	private static boolean isColumnReference(String name) {
		if (name.isEmpty()) {
			return false;
		}
		int partStart = 0;
		for (int i = 0; i < name.length(); i++) {
			char c = name.charAt(i);
			if (c == '.') {
				if (i == partStart) {
					return false;
				}
				partStart = i + 1;
				continue;
			}
			boolean letter = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
			boolean digit = c >= '0' && c <= '9';
			if (letter || c == '_' || (c == '$' && i > partStart)) {
				continue;
			}
			if (digit && i > partStart) {
				continue;
			}
			return false;
		}
		return partStart < name.length();
	}

	// ------------------------------------------------------------------
	// 内部：构建 / 渲染
	// ------------------------------------------------------------------

	private MetaCriteria group(Connector connector, boolean negate, Consumer<MetaCriteria> nested) {
		Objects.requireNonNull(nested, "nested criteria builder must not be null");
		MetaCriteria child = new MetaCriteria();
		nested.accept(child);
		if (child.items.isEmpty()) {
			throw new IllegalArgumentException("nested criteria group must contain at least one condition");
		}
		this.items.add(new Item(connector, negate, child));
		this.pending = Connector.AND;
		return this;
	}

	private MetaCriteria leaf(String column, Op op, Object value) {
		if (column == null || column.isBlank()) {
			throw new IllegalArgumentException("column must not be blank");
		}
		String name = column.trim();
		Object normalized = op == Op.IS_NULL || op == Op.IS_NOT_NULL ? null : normalizeValue(name, op, value);
		this.items.add(new Item(consumeConnector(), false, new Leaf(name, op, normalized)));
		return this;
	}

	private Connector consumeConnector() {
		Connector connector = this.pending;
		this.pending = Connector.AND;
		return connector;
	}

	private MetaCriteria order(boolean ascending, String... columns) {
		if (columns != null) {
			for (String column : columns) {
				orderBy(column, ascending);
			}
		}
		return this;
	}

	private static Object normalizeValue(String column, Op op, Object value) {
		switch (op) {
			case IN, NOT_IN -> {
				if (!(value instanceof Collection<?> collection)) {
					throw new IllegalArgumentException("operator " + op + " on column '" + column
							+ "' requires a collection of values");
				}
				if (collection.isEmpty()) {
					throw new IllegalArgumentException("operator " + op + " on column '" + column
							+ "' requires at least one value");
				}
				List<Object> items = new ArrayList<>(collection.size());
				for (Object item : collection) {
					if (item == null) {
						throw new IllegalArgumentException("operator " + op + " on column '" + column
								+ "' must not contain null values; use isNull/isNotNull for null checks");
					}
					items.add(item);
				}
				return items;
			}
			case BETWEEN, NOT_BETWEEN -> {
				if (!(value instanceof List<?> bounds) || bounds.size() != 2) {
					throw new IllegalArgumentException("operator " + op + " on column '" + column
							+ "' requires exactly two values (from, to)");
				}
				if (bounds.get(0) == null || bounds.get(1) == null) {
					throw new IllegalArgumentException("operator " + op + " on column '" + column
							+ "' requires two non-null values");
				}
				return List.copyOf(bounds);
			}
			default -> {
				if (value == null) {
					throw new IllegalArgumentException("operator " + op + " on column '" + column
							+ "' requires a non-null value; use isNull/isNotNull for null checks");
				}
				return value;
			}
		}
	}

	private static void renderItems(MetaCriteria group, ColumnResolver resolver, StringBuilder sql,
			List<String> refs, List<Object> values) {
		boolean first = true;
		for (Item item : group.items) {
			if (!first) {
				sql.append(item.connector() == Connector.OR ? " OR " : " AND ");
			}
			first = false;
			if (item.negate()) {
				sql.append("NOT ");
			}
			if (item.condition() instanceof MetaCriteria nested) {
				sql.append('(');
				renderItems(nested, resolver, sql, refs, values);
				sql.append(')');
			}
			else {
				renderLeaf((Leaf) item.condition(), resolver, sql, refs, values);
			}
		}
	}

	private static void renderLeaf(Leaf leaf, ColumnResolver resolver, StringBuilder sql, List<String> refs,
			List<Object> values) {
		ColumnRef column = resolver.resolve(leaf.column());
		String name = column.refName();
		String quoted = column.sql();
		switch (leaf.op()) {
			case EQ, NE, GT, GE, LT, LE -> {
				String operator = switch (leaf.op()) {
					case EQ -> "=";
					case NE -> "<>";
					case GT -> ">";
					case GE -> ">=";
					case LT -> "<";
					default -> "<=";
				};
				sql.append(quoted).append(' ').append(operator).append(" ?");
				refs.add(name);
				values.add(leaf.value());
			}
			case LIKE, LIKE_LEFT, LIKE_RIGHT, NOT_LIKE -> {
				String text = String.valueOf(leaf.value());
				String pattern = switch (leaf.op()) {
					case LIKE -> "%" + text + "%";
					case LIKE_LEFT -> "%" + text;
					case LIKE_RIGHT -> text + "%";
					default -> "%" + text + "%";
				};
				sql.append(quoted).append(leaf.op() == Op.NOT_LIKE ? " NOT LIKE ?" : " LIKE ?");
				refs.add(PATTERN_REF_PREFIX + name);
				values.add(pattern);
			}
			case IN, NOT_IN -> {
				List<?> items = (List<?>) leaf.value();
				sql.append(quoted).append(leaf.op() == Op.IN ? " IN (" : " NOT IN (");
				for (int i = 0; i < items.size(); i++) {
					if (i > 0) {
						sql.append(", ");
					}
					sql.append('?');
					refs.add(name);
					values.add(items.get(i));
				}
				sql.append(')');
			}
			case BETWEEN, NOT_BETWEEN -> {
				List<?> bounds = (List<?>) leaf.value();
				sql.append(quoted).append(leaf.op() == Op.BETWEEN ? " BETWEEN ? AND ?" : " NOT BETWEEN ? AND ?");
				refs.add(name);
				values.add(bounds.get(0));
				refs.add(name);
				values.add(bounds.get(1));
			}
			case IS_NULL -> sql.append(quoted).append(" IS NULL");
			case IS_NOT_NULL -> sql.append(quoted).append(" IS NOT NULL");
		}
	}

	/** 一列的拼装结果：{@code sql} 是拼进 SQL 的标识符文本，{@code refName} 是该列绑定槽的引用名。 */
	private record ColumnRef(String sql, String refName) {
	}

	@FunctionalInterface
	private interface ColumnResolver {
		ColumnRef resolve(String column);
	}

	private static void appendOrder(StringBuilder out, String quotedColumn, boolean ascending) {
		if (!out.isEmpty()) {
			out.append(", ");
		}
		out.append(quotedColumn).append(ascending ? " ASC" : " DESC");
	}

	private static String logicPredicate(MetaTable table, Dialect dialect) {
		String logicColumn = table.logicDeleteColumn();
		if (logicColumn == null) {
			return null;
		}
		MetaProperty column = table.findColumn(logicColumn);
		if (column == null) {
			return null;
		}
		return dialect.quoteIdentifier(column.getName()) + " = " + dialect.logicNotDeletedLiteral(column);
	}

	private static IllegalArgumentException unknownColumn(MetaTable table, String column) {
		List<String> names = new ArrayList<>(table.columns().size());
		for (MetaProperty property : table.columns()) {
			names.add(property.getName());
		}
		return new IllegalArgumentException("unknown column '" + column + "' for table '" + table.name()
				+ "'; queryable columns: " + names);
	}
}