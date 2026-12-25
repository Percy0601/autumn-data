package xyz.wewin.autumn.data.meta.jdbc.dialect;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import xyz.wewin.autumn.data.common.dialect.Dialect;
import xyz.wewin.autumn.data.common.meta.MetaClass;
import xyz.wewin.autumn.data.common.meta.MetaProperty;
import xyz.wewin.autumn.data.jdbc.page.Page;
import xyz.wewin.autumn.data.jdbc.page.Pageable;
import xyz.wewin.autumn.data.jdbc.runtime.AutumnJdbc;
import xyz.wewin.autumn.data.jdbc.runtime.FetchPolicy;
import xyz.wewin.autumn.data.jdbc.runtime.JdbcConnectionSource;
import xyz.wewin.autumn.data.meta.jdbc.engine.MetaMapperClient;
import xyz.wewin.autumn.data.meta.jdbc.entity.MetaEntityRegistry;
import xyz.wewin.autumn.data.meta.jdbc.metadata.MetaTable;
import xyz.wewin.autumn.data.meta.jdbc.metadata.MetaTableRegistry;
import xyz.wewin.autumn.data.meta.jdbc.sql.MarkedSql;
import xyz.wewin.autumn.data.meta.jdbc.sql.MetaCriteria;
import xyz.wewin.autumn.data.meta.jdbc.sql.MetaPlanCache;
import xyz.wewin.autumn.data.meta.jdbc.sql.MetaSqlFileStore;
import xyz.wewin.autumn.data.meta.jdbc.sql.MetaSqlGenerator;
import xyz.wewin.autumn.data.meta.jdbc.support.MetaDirectories;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 真实数据库矩阵的公共用例：同一套动态层场景分别在真实 MySQL、真实 PostgreSQL 上跑一遍。
 *
 * <p>和 {@code MetaMapperDialectTest} 的区别很关键：那个类用 H2 的
 * {@code MODE=MySQL} / {@code MODE=PostgreSQL} 验证「方言产出的 SQL 能被这两种语法环境接受」，
 * 这里连的是真库，验证的是<b>驱动元数据、真库目录、真库执行计划、真库类型与 NULL 语义</b>——
 * 自增键回填、{@code DatabaseMetaData} 的自增/可空/类型识别、逻辑删除过滤、参数化分页、
 * 批量写入这些只靠 H2 兼容模式证明不了的东西。</p>
 *
 * <p>连不上就 skip：本机没装某个库时整套用例 Assumptions 跳过，另一端 CI 起 service 后两套都跑。</p>
 */
abstract class AbstractDialectMatrixTest {

	/** 逻辑删除列：两类库都用数值列，顺便覆盖「未删除字面量 0」的分支。 */
	private static final String LOGIC_DELETE_COLUMN = "deleted_flag";

	private static final AtomicInteger TABLE_SEQ = new AtomicInteger();

	@TempDir
	Path mapperDirectory;

	private DataSource dataSource;

	private MetaTableRegistry registry;

	private MetaMapperClient client;

	private String table;

	/** 该库的连接参数；空表示本机没给，整套用例跳过。 */
	protected abstract Optional<DialectMatrixConfig.Db> target();

	/** 生产代码里的方言实现，不用 H2 兼容模式替代。 */
	protected abstract Dialect dialect();

	/** 驱动自带的 DataSource：矩阵不引入连接池，避免把池的行为混进方言结论。 */
	protected abstract DataSource newDataSource(DialectMatrixConfig.Db db) throws SQLException;

	/** 建表 DDL：两类库的差别只有自增主键写法与时间类型名。 */
	protected abstract String createTableDdl(String tableName);

	@BeforeEach
	void setUp() throws Exception {
		DialectMatrixConfig.Db db = target().orElse(null);
		Assumptions.assumeTrue(db != null, () -> "未配置 " + dialect().productName()
				+ " 真实库连接，跳过矩阵；参数见 docs/dialect-matrix.md");
		this.dataSource = newDataSource(db);
		this.table = "matrix_order_" + TABLE_SEQ.incrementAndGet();
		execute(createTableDdl(this.table));

		JdbcConnectionSource connections = new JdbcConnectionSource(this.dataSource);
		AutumnJdbc jdbc = new AutumnJdbc(connections, dialect(), FetchPolicy.defaults());
		this.registry = new MetaTableRegistry(this.dataSource, dialect(), Set.of(LOGIC_DELETE_COLUMN));
		MetaSqlFileStore statements = new MetaSqlFileStore(MetaDirectories.of(this.mapperDirectory.toString()),
				getClass().getClassLoader(), 10_000, new MetaSqlGenerator(dialect()), true);
		this.client = new MetaMapperClient("matrix", jdbc, connections, this.registry, new MetaEntityRegistry(),
				new MetaPlanCache(), 1000, statements);
	}

	@AfterEach
	void tearDown() {
		if (this.dataSource == null || this.table == null) {
			return;
		}
		try {
			execute("DROP TABLE IF EXISTS " + this.table);
		}
		catch (Exception ex) {
			// 清库失败不遮蔽真正的断言结果；表名带自增序号，不会影响后续用例
		}
	}

	@Test
	void metadataSnapshotComesFromRealCatalog() {
		MetaTable snapshot = this.registry.require(this.table);

		assertThat(snapshot.columns()).extracting(MetaProperty::getName)
				.contains("id", "order_no", "amount", "status", "created_at", LOGIC_DELETE_COLUMN);
		MetaProperty primaryKey = snapshot.singlePrimaryKey();
		assertThat(primaryKey.getName()).isEqualTo("id");
		assertThat(primaryKey.isAutoIncrement())
				.as("%s 的自增主键必须被驱动元数据识别，否则 save 拿不回自增键", dialect().productName())
				.isTrue();
		assertThat(snapshot.findColumn("order_no").getJdbcType()).isEqualTo(Types.VARCHAR);
		assertThat(snapshot.findColumn("order_no").isNullable()).isFalse();
		assertThat(snapshot.findColumn("amount").getJdbcType()).isIn(Types.DECIMAL, Types.NUMERIC);
		assertThat(snapshot.findColumn("created_at").getJdbcType()).isEqualTo(Types.TIMESTAMP);
		assertThat(snapshot.logicDeleteColumn()).isEqualTo(LOGIC_DELETE_COLUMN);
	}

	@Test
	void saveBackfillsGeneratedKeyAndKeepsColumnTypes() {
		MetaClass saved = this.client.save(row("order_no", "M001", "amount", new BigDecimal("12.34"), "status", 1,
				"created_at", Timestamp.valueOf("2026-01-02 03:04:05")));

		assertThat(saved.get("id")).isInstanceOf(Number.class);
		MetaClass loaded = this.client.findById(this.table, saved.get("id")).orElseThrow();
		assertThat(loaded.getString("order_no")).isEqualTo("M001");
		assertThat(loaded.getBigDecimal("amount")).isEqualByComparingTo("12.34");
		assertThat(loaded.getInt("status")).isEqualTo(1);
		assertThat(loaded.get("created_at")).isNotNull();
		assertThat(loaded.getInt(LOGIC_DELETE_COLUMN)).isZero();
	}

	@Test
	void updateWritesOnlyChangedColumns() {
		MetaClass saved = this.client.save(row("order_no", "M002", "amount", new BigDecimal("5.00"), "status", 1));

		MetaClass patch = this.client.newEntity(this.table);
		patch.set("id", saved.get("id"));
		patch.set("status", 2);
		MarkedSql sql = this.client.sqlFor(this.table, "update", patch);
		assertThat(sql.sql()).contains(dialect().quoteIdentifier("status"))
				.doesNotContain(dialect().quoteIdentifier("order_no"));
		assertThat(this.client.update(patch)).isEqualTo(1);

		MetaClass reloaded = this.client.findById(this.table, saved.get("id")).orElseThrow();
		assertThat(reloaded.getInt("status")).isEqualTo(2);
		assertThat(reloaded.getString("order_no")).isEqualTo("M002");
		assertThat(reloaded.getBigDecimal("amount")).isEqualByComparingTo("5.00");
	}

	@Test
	void deleteFollowsLogicDeleteColumn() throws SQLException {
		MetaClass saved = this.client.save(row("order_no", "M003", "status", 1));

		MetaClass target = this.client.newEntity(this.table);
		target.set("id", saved.get("id"));
		assertThat(this.client.delete(target)).isEqualTo(1);

		assertThat(this.client.findById(this.table, saved.get("id"))).isEmpty();
		assertThat(deletedFlagOf(saved.get("id"))).isEqualTo(1);
	}

	@Test
	void criteriaCompilesToWhereThatRealDatabaseAccepts() {
		this.client.save(row("order_no", "M001", "amount", new BigDecimal("10.00"), "status", 1));
		this.client.save(row("order_no", "M002", "amount", new BigDecimal("20.00"), "status", 1));
		this.client.save(row("order_no", "M003", "amount", new BigDecimal("30.00"), "status", 2));

		List<MetaClass> rows = this.client.findList(this.table, new MetaCriteria()
				.like("order_no", "M00")
				.in("status", 1, 2)
				.and(nested -> nested.eq("status", 2).or().gt("amount", 15))
				.orderByDesc("amount"));

		assertThat(rows).extracting(row -> row.getString("order_no")).containsExactly("M003", "M002");
		assertThat(this.client.findList(this.table, new MetaCriteria().between("amount", 15, 25)))
				.extracting(row -> row.getString("order_no")).containsExactly("M002");
		assertThat(this.client.findList(this.table, new MetaCriteria().isNull("created_at"))).hasSize(3);
	}

	@Test
	void pagingUsesDialectLimitSyntax() {
		for (int i = 1; i <= 5; i++) {
			this.client.save(row("order_no", "P00" + i, "status", 1));
		}

		Page<MetaClass> first = this.client.findPage(this.table, new MetaCriteria().orderByAsc("id"),
				Pageable.of(0, 2));
		Page<MetaClass> second = this.client.findPage(this.table, new MetaCriteria().orderByAsc("id"),
				Pageable.of(1, 2));

		assertThat(first.total()).isEqualTo(5);
		assertThat(first.content()).extracting(row -> row.getString("order_no")).containsExactly("P001", "P002");
		assertThat(second.content()).extracting(row -> row.getString("order_no")).containsExactly("P003", "P004");
		assertThat(dialect().limitClause().fragment()).containsIgnoringCase("limit");
	}

	@Test
	void batchSaveWritesEveryRow() {
		List<MetaClass> saved = this.client.saveAll(List.of(
				row("order_no", "B001", "status", 1),
				row("order_no", "B002", "status", 1),
				row("order_no", "B003", "status", 2)));

		assertThat(saved).hasSize(3).allSatisfy(row -> assertThat(row.get("id")).isInstanceOf(Number.class));
		assertThat(this.client.findList(this.table, new MetaClass())).hasSize(3);
	}

	@Test
	void generatedStatementsQuoteWithCurrentDialect() {
		this.client.save(row("order_no", "Q001", "status", 1));

		assertThat(this.client.statementIds(this.table))
				.contains("findById", "findList", "findPage", "save", "update", "delete");

		MarkedSql sql = this.client.sqlFor(this.table, new MetaCriteria().eq("order_no", "Q001"));
		assertThat(sql.sql()).contains("FROM " + dialect().quoteIdentifier(this.table))
				.contains(dialect().quoteIdentifier("order_no"))
				.contains(LOGIC_DELETE_COLUMN);
		assertThat(sql.values()).contains("Q001");
	}

	private MetaClass row(Object... nameValues) {
		MetaClass entity = this.client.newEntity(this.table);
		for (int i = 0; i < nameValues.length; i += 2) {
			entity.set((String) nameValues[i], nameValues[i + 1]);
		}
		return entity;
	}

	/** 绕过框架直接查逻辑删除列，确认「行还在、只是被过滤」。 */
	private int deletedFlagOf(Object id) throws SQLException {
		try (Connection connection = this.dataSource.getConnection();
				PreparedStatement statement = connection.prepareStatement(
						"SELECT " + LOGIC_DELETE_COLUMN + " FROM " + this.table + " WHERE id = ?")) {
			statement.setObject(1, id);
			try (ResultSet resultSet = statement.executeQuery()) {
				return resultSet.next() ? resultSet.getInt(1) : -1;
			}
		}
	}

	private void execute(String sql) throws SQLException {
		try (Connection connection = this.dataSource.getConnection();
				Statement statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

}
