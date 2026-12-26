package xyz.wewin.autumn.data.jdbc.compiler;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import xyz.wewin.autumn.data.common.dialect.Dialect;

/**
 * 编译期从实体类提取的元数据快照（表名 / 主键 / 列清单 / 一对多关联），供 SQL 生成与实现类生成共用。
 *
 * <p>字段类型以源码可书写的名字记录：基本类型保留 {@code int} 这类字面名，
 * 引用类型用全限定名，因此生成的代码不需要 import 推断。</p>
 *
 * @param qualifiedName 实体全限定名
 * @param table 表名
 * @param id 主键列
 * @param columns 全部列（含主键，按声明顺序，父类字段在前）
 * @param associations 一对多关联（仅根实体有；关联实体的快照只用到表名与列清单）
 */
record EntityMetadata(String qualifiedName, String table, EntityMetadata.Column id, List<Column> columns,
		List<Association> associations) {

	EntityMetadata(String qualifiedName, String table, Column id, List<Column> columns) {
		this(qualifiedName, table, id, columns, List.of());
	}

	/** INSERT 的列：自增主键交由数据库生成，不写进列清单。 */
	List<Column> insertColumns() {
		return this.id.generated() ? updateColumns() : this.columns;
	}

	/**
	 * 按方言给标识符加引号后的元数据<em>视图</em>：表名与列名已引用，字段名 / 类型 / getter 原样保留。
	 *
	 * <p>生成 SQL 的代码（{@code CrudSqlGenerator} 与 {@code DerivedQueryParser}）直接吃这份视图即可输出
	 * 带引号的标识符，无需改造；生成实现类的代码（{@code ImplementationSource}）仍吃原元数据 ——
	 * 结果集标签不受引号影响（{@code SELECT "name"} 的标签仍是 {@code name}），所以行映射用未引号列名。</p>
	 *
	 * @param dialect 编译期选定的方言；{@code null} 表示不加引号（默认，保持裸标识符）
	 */
	static EntityMetadata quoted(EntityMetadata meta, Dialect dialect) {
		if (dialect == null) {
			return meta;
		}
		return new EntityMetadata(meta.qualifiedName(), dialect.quoteIdentifier(meta.table()),
				quotedColumn(meta.id(), dialect),
				meta.columns().stream().map(column -> quotedColumn(column, dialect)).toList(),
				meta.associations().stream().map(association -> quotedAssociation(association, dialect)).toList());
	}

	private static Column quotedColumn(Column column, Dialect dialect) {
		return new Column(column.field(), dialect.quoteIdentifier(column.column()), column.javaType(),
				column.getter(), column.setter(), column.id(), column.generated());
	}

	private static Association quotedAssociation(Association association, Dialect dialect) {
		return new Association(association.field(), association.getter(), association.setter(),
				association.collectionType(), association.elementType(),
				dialect.quoteIdentifier(association.foreignKeyColumn()), quoted(association.target(), dialect),
				association.eager(), association.toOne(), association.foreignKeyGetter());
	}

	/** 非主键列，用于 UPDATE 的 SET 片段和自增主键实体的 INSERT。 */
	List<Column> updateColumns() {
		return this.columns.stream().filter(column -> !column.id()).toList();
	}

	/**
	 * 字段投影在 SELECT 模板里的列占位标记，例如 {@code SELECT {cols} FROM basic_user ORDER BY id}。
	 * 与运行期 {@code Sql#COLUMNS_MARKER} 是同一个字面量（两个模块互不依赖，故各留一份）。
	 */
	static final String PROJECTION_MARKER = "{cols}";

	/**
	 * 投影时<em>不可省略</em>的字段：主键（一对多装配与分页稳定顺序都靠它）、
	 * 以及多对一装配要读的外键字段（{@code attachXxx} 从父实体上取外键值去 {@code IN} 子表主键）。
	 * 这些列即使被用户排除也照样进 SELECT，否则裁剪列会把级联悄悄打断。
	 */
	Set<String> projectionRequiredFields() {
		Set<String> required = new LinkedHashSet<>();
		required.add(this.id.field());
		for (Association association : this.associations) {
			if (!association.eager() || !association.toOne()) {
				continue;
			}
			this.columns.stream()
				.filter(column -> column.getter().equals(association.foreignKeyGetter()))
				.findFirst()
				.ifPresent(column -> required.add(column.field()));
		}
		return required;
	}

	/** 是否存在可被投影掉的列：全是必需列时投影对该实体没有意义，不生成模板与精简取值代码。 */
	boolean projectionEligible() {
		Set<String> required = projectionRequiredFields();
		return this.columns.stream().anyMatch(column -> !required.contains(column.field()));
	}

	/** 主键类型的装箱形态，用于从结果集按类型取关联外键。 */
	String idValueType() {
		return switch (this.id.javaType()) {
			case "byte" -> "java.lang.Byte";
			case "short" -> "java.lang.Short";
			case "int" -> "java.lang.Integer";
			case "long" -> "java.lang.Long";
			case "float" -> "java.lang.Float";
			case "double" -> "java.lang.Double";
			case "boolean" -> "java.lang.Boolean";
			case "char" -> "java.lang.Character";
			default -> this.id.javaType();
		};
	}

	/**
	 * 单列映射。
	 *
	 * @param field 实体字段名
	 * @param column 数据库列名
	 * @param javaType 字段类型（基本类型字面名或全限定名）
	 * @param getter 读取方法名
	 * @param setter 写入方法名
	 * @param id 是否主键
	 * @param generated 是否数据库自增（{@code @GeneratedValue}）
	 */
	record Column(String field, String column, String javaType, String getter, String setter, boolean id,
			boolean generated) {

		boolean primitive() {
			return !this.javaType.contains(".") && !this.javaType.endsWith("[]");
		}
	}

	/**
	 * 关联：父实体上的集合字段（一对多）或单值字段（多对一）。
	 *
	 * <p>加载形态固定为「两条语句 + 按外键分组装配」，不是 {@code JOIN} 笛卡尔展开，
	 * 行数受 {@code FetchPolicy.associationLimit()} 约束。一对多按父主键分组写回集合，
	 * 多对一按父表上的外键列把子实体挂到单值字段上。</p>
	 *
	 * @param field 关联字段名
	 * @param getter 读取方法名
	 * @param setter 写入方法名
	 * @param collectionType 集合类型全限定名（{@code java.util.List} / {@code java.util.Set} /
	 *            {@code java.util.Collection}）；多对一时为 {@code null}
	 * @param elementType 元素（子实体）类型全限定名
	 * @param foreignKeyColumn 关联所依据的外键列名：一对多时为子表指回父表主键的列；
	 *            多对一时为父表上指向子表主键的列
	 * @param target 子实体元数据（表名与列清单）
	 * @param eager 是否在查询后立即装配（{@code fetch = LAZY} 时为 false）
	 * @param toOne 是否为多对一（单值）关联；false 表示一对多（集合）
	 * @param foreignKeyGetter 多对一时，父实体上读取外键值的 getter 名（父表上的外键列对应字段）；
	 *            一对多时为 {@code null}（直接读父主键）
	 */
	record Association(String field, String getter, String setter, String collectionType, String elementType,
			String foreignKeyColumn, EntityMetadata target, boolean eager, boolean toOne, String foreignKeyGetter) {

		/** 缺省构造：一对多关联（历史调用兼容）。 */
		Association(String field, String getter, String setter, String collectionType, String elementType,
				String foreignKeyColumn, EntityMetadata target, boolean eager) {
			this(field, getter, setter, collectionType, elementType, foreignKeyColumn, target, eager, false, null);
		}

		/** properties 里的语句键：一对多为 {@code ordersByParentIds}，多对一为 {@code addressByIds}。 */
		String statementKey() {
			return this.field + (this.toOne ? "ByIds" : "ByParentIds");
		}

		/** 生成的子行映射器字段名，例如 {@code orderItems} → {@code ORDER_ITEMS_ROW_MAPPER}。 */
		String mapperField() {
			return EntityIntrospector.snakeCase(this.field).toUpperCase() + "_ROW_MAPPER";
		}

		/** 生成的子实体构造方法名，例如 {@code orderItems} → {@code orderItemRow}。 */
		String rowMethod() {
			String singular = this.field.endsWith("s") ? this.field.substring(0, this.field.length() - 1)
					: this.field;
			return singular.substring(0, 1).toLowerCase() + singular.substring(1) + "Row";
		}

		/** 生成的装配方法名，例如 {@code orderItems} → {@code attachOrderItems}。 */
		String attachMethod() {
			return "attach" + this.field.substring(0, 1).toUpperCase() + this.field.substring(1);
		}

		/** 子实体主键列名（分组顺序与结果稳定用）。 */
		String targetIdColumn() {
			return this.target.id().column();
		}

		/**
		 * 是否参与写侧级联：只有一对多、且读侧会自动装配（{@code fetch ≠ LAZY}）的集合才算。
		 *
		 * <p>判定条件刻意与读侧装配范围一致：{@code fetch = LAZY} 的集合读出来是空的，
		 * 若让它参与「先删后插」，一次「读—改—存」就会把库里真实存在的子行删掉且不再回填。
		 * 因此 {@code LAZY} 同时退出读装配与写级联。</p>
		 */
		boolean writable() {
			return !this.toOne && this.eager;
		}

		/** 子表 INSERT 语句键：{@code orders} → {@code ordersInsert}（新生子行，主键交给数据库生成）。 */
		String insertStatementKey() {
			return this.field + "Insert";
		}

		/** 带显式主键的子表 INSERT 语句键：{@code orders} → {@code ordersInsertWithId}（沿用集合里带回的主键）。 */
		String insertWithIdKey() {
			return this.field + "InsertWithId";
		}

		/** 按父主键删子行的语句键：{@code orders} → {@code ordersDeleteByParent}。 */
		String deleteByParentKey() {
			return this.field + "DeleteByParent";
		}

		/** 按父主键集合删子行的语句键：{@code orders} → {@code ordersDeleteByParentIds}。 */
		String deleteByParentIdsKey() {
			return this.field + "DeleteByParentIds";
		}

		/** 根表整体清空时删子行的语句键：{@code orders} → {@code ordersDeleteAll}。 */
		String deleteAllKey() {
			return this.field + "DeleteAll";
		}

		/** 生成的写侧级联方法名：{@code orders} → {@code associateOrders}。 */
		String associateMethod() {
			return "associate" + Character.toUpperCase(this.field.charAt(0)) + this.field.substring(1);
		}

		/** 子实体上映射到外键列的那个字段；没映射成字段时返回 {@code null}（INSERT 时外键单独占一列）。 */
		Column targetForeignKeyColumn() {
			for (Column column : this.target.columns()) {
				if (column.column().equals(this.foreignKeyColumn)) {
					return column;
				}
			}
			return null;
		}
	}
}
