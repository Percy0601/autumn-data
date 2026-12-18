package xyz.wewin.autumn.data.meta.jdbc.engine;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import xyz.wewin.autumn.data.common.dialect.H2Dialect;
import xyz.wewin.autumn.data.common.meta.MetaClass;
import xyz.wewin.autumn.data.jdbc.page.Page;
import xyz.wewin.autumn.data.jdbc.page.Pageable;
import xyz.wewin.autumn.data.jdbc.runtime.AutumnJdbc;
import xyz.wewin.autumn.data.jdbc.runtime.ConnectionSource;
import xyz.wewin.autumn.data.jdbc.runtime.FetchPolicy;
import xyz.wewin.autumn.data.jdbc.runtime.JdbcConnectionSource;
import xyz.wewin.autumn.data.jdbc.runtime.PerThreadConnectionSource;
import xyz.wewin.autumn.data.meta.jdbc.entity.MetaEntityRegistry;
import xyz.wewin.autumn.data.meta.jdbc.metadata.MetaTableRegistry;
import xyz.wewin.autumn.data.meta.jdbc.sql.MarkedSql;
import xyz.wewin.autumn.data.meta.jdbc.sql.MetaCriteria;
import xyz.wewin.autumn.data.meta.jdbc.sql.MetaPlanCache;
import xyz.wewin.autumn.data.meta.jdbc.sql.MetaSqlFileStore;
import xyz.wewin.autumn.data.meta.jdbc.sql.MetaSqlGenerator;
import xyz.wewin.autumn.data.meta.jdbc.support.MetaDirectories;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 条件构造器 {@link MetaCriteria} 的 H2 集成测试：分组 / 模糊 / IN / 区间 / 判空 → 参数化 SQL →
 * 与默认语句同一套执行计划（列类型收口、逻辑删除过滤、分页计数）。
 */
class MetaCriteriaTest {

	private static final AtomicInteger DB_SEQ = new AtomicInteger();

	/** 同构的表只建一次读取器，避免每个用例都重新读一遍元数据。 */
	private static final MetaEntityRegistry ENTITIES = new MetaEntityRegistry();

	private JdbcDataSource dataSource;

	private MetaMapperClient client;

	@TempDir
	Path xmlDirectory;

	@BeforeEach
	void setUp() throws Exception {
		this.dataSource = new JdbcDataSource();
		this.dataSource.setURL("jdbc:h2:mem:meta_criteria_" + DB_SEQ.incrementAndGet()
				+ ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
		this.dataSource.setUser("sa");
		try (Connection connection = this.dataSource.getConnection(); Statement statement = connection.createStatement()) {
			statement.execute("CREATE TABLE form_order ("
					+ "id BIGINT AUTO_INCREMENT PRIMARY KEY, "
					+ "order_no VARCHAR(32) NOT NULL, "
					+ "amount DECIMAL(12,2), "
					+ "status INT, "
					+ "create_time TIMESTAMP, "
					+ "deleted_flag INT NOT NULL DEFAULT 0)");
			// A004 逻辑已删（deleted_flag=1）且 status=2：用来验证 OR 分组不会被逻辑删除过滤条件漏掉
			statement.execute("INSERT INTO form_order (order_no, amount, status, create_time, deleted_flag) VALUES "
					+ "('A001', 10.00, 1, TIMESTAMP '2026-11-01 10:00:00', 0), "
					+ "('A002', 20.00, 2, NULL, 0), "
					+ "('A003', 30.00, 3, TIMESTAMP '2026-11-03 10:00:00', 0), "
					+ "('A004', 40.00, 2, TIMESTAMP '2026-11-04 10:00:00', 1), "
					+ "('A005', 50.00, 1, TIMESTAMP '2026-11-05 10:00:00', 0)");
		}
		ConnectionSource connectionSource = new PerThreadConnectionSource(
				() -> new JdbcConnectionSource(this.dataSource));
		AutumnJdbc jdbc = new AutumnJdbc(connectionSource, new H2Dialect(), FetchPolicy.defaults());
		MetaTableRegistry registry = new MetaTableRegistry(this.dataSource, new H2Dialect(), Set.of("deleted_flag"));
		MetaSqlGenerator generator = new MetaSqlGenerator(new H2Dialect());
		MetaSqlFileStore statements = new MetaSqlFileStore(MetaDirectories.of(this.xmlDirectory.toString()),
				getClass().getClassLoader(), 10_000, generator, true);
		this.client = new MetaMapperClient("test", jdbc, connectionSource, registry,
				ENTITIES, new MetaPlanCache(), 1000, statements);
	}

	@Test
	void criteriaCompilesNestedGroupsIntoBoundSql() {
		MetaCriteria criteria = new MetaCriteria()
				.ge("status", 1)
				.and(w -> w.like("order_no", "A00").or().gt("amount", 25))
				.not(w -> w.isNull("create_time"))
				.orderByDesc("amount");

		MarkedSql sql = this.client.sqlFor("form_order", criteria);

		assertThat(sql.sql()).startsWith("SELECT \"id\", \"order_no\", \"amount\", \"status\", "
				+ "\"create_time\", \"deleted_flag\" FROM \"form_order\"");
		assertThat(sql.sql()).contains("WHERE (\"status\" >= ? AND (\"order_no\" LIKE ? OR \"amount\" > ?) "
				+ "AND NOT (\"create_time\" IS NULL)) AND \"deleted_flag\" = 0");
		assertThat(sql.sql()).endsWith("ORDER BY \"amount\" DESC");
		assertThat(sql.refs()).containsExactly("status", "pattern:order_no", "amount");
		assertThat(sql.values()).containsExactly(1, "%A00%", 25);
	}

	@Test
	void emptyCriteriaPagesAllNonDeletedRowsByPrimaryKey() {
		assertThat(orderNos(new MetaCriteria())).containsExactly("A001", "A002", "A003", "A005");
	}

	@Test
	void criteriaAppliesNestedGroupsLikeAndNotIsNull() {
		List<MetaClass> rows = this.client.findList("form_order", new MetaCriteria()
				.ge("status", 1)
				.and(w -> w.like("order_no", "A00").or().gt("amount", 40))
				.not(w -> w.isNull("create_time")));

		// A002 被 NOT IS NULL 过滤，A004 被逻辑删除过滤
		assertThat(names(rows)).containsExactly("A001", "A003", "A005");
	}

	@Test
	void orGroupIsNotBrokenByLogicDeleteFilter() {
		List<MetaClass> rows = this.client.findList("form_order",
				new MetaCriteria().eq("status", 2).or().eq("status", 3));

		// 逻辑删除过滤要作用在整组 OR 条件上：A004 与 A002 同为 status=2，但 A004 已删必须排除
		assertThat(names(rows)).containsExactly("A002", "A003");
	}

	@Test
	void criteriaPageCountsTotalAndOrders() {
		Page<MetaClass> first = this.client.findPage("form_order",
				new MetaCriteria().ge("status", 1).orderByAsc("amount"), Pageable.of(0, 2));
		assertThat(first.total()).isEqualTo(4L);
		assertThat(names(first.content())).containsExactly("A001", "A002");

		Page<MetaClass> second = this.client.findPage("form_order",
				new MetaCriteria().ge("status", 1).orderByAsc("amount"), Pageable.of(1, 2));
		assertThat(second.total()).isEqualTo(4L);
		assertThat(names(second.content())).containsExactly("A003", "A005");
	}

	@Test
	void criteriaSupportsInBetweenIsNullAndNotVariants() {
		assertThat(orderNos(new MetaCriteria().in("order_no", List.of("A001", "A003", "A004"))))
				.containsExactly("A001", "A003");
		assertThat(orderNos(new MetaCriteria().between("amount", 10, 20))).containsExactly("A001", "A002");
		assertThat(orderNos(new MetaCriteria().isNull("create_time"))).containsExactly("A002");
		assertThat(orderNos(new MetaCriteria().notIn("status", 1, 2))).containsExactly("A003");
		assertThat(orderNos(new MetaCriteria().notBetween("amount", 15, 45))).containsExactly("A001", "A005");
		assertThat(orderNos(new MetaCriteria().likeLeft("order_no", "001"))).containsExactly("A001");
		assertThat(orderNos(new MetaCriteria().likeRight("order_no", "A00")))
				.containsExactly("A001", "A002", "A003", "A005");
		assertThat(orderNos(new MetaCriteria().notLike("order_no", "A00"))).isEmpty();
	}

	@Test
	void criteriaFindOneReturnsFirstRowOrEmpty() {
		Optional<MetaClass> first = this.client.findOne("form_order",
				new MetaCriteria().eq("status", 1).orderByDesc("amount"));
		assertThat(first).isPresent();
		assertThat(first.get().getString("order_no")).isEqualTo("A005");

		assertThat(this.client.findOne("form_order", new MetaCriteria().eq("order_no", "NOPE"))).isEmpty();
	}

	@Test
	void criteriaRejectsUnknownColumnsAndInvalidArguments() {
		assertThatThrownBy(() -> this.client.findList("form_order", new MetaCriteria().eq("nickname", "x")))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("unknown column 'nickname'")
				.hasMessageContaining("form_order")
				.hasMessageContaining("order_no");
		assertThatThrownBy(() -> this.client.findList("form_order", new MetaCriteria().orderByAsc("missing")))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("unknown column 'missing'");
		assertThatThrownBy(() -> new MetaCriteria().eq("status", null))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("non-null");
		assertThatThrownBy(() -> new MetaCriteria().in("status", List.of()))
				.hasMessageContaining("at least one value");
		assertThatThrownBy(() -> new MetaCriteria().between("amount", 1, null))
				.hasMessageContaining("two non-null values");
		assertThatThrownBy(() -> new MetaCriteria().and(w -> { }))
				.hasMessageContaining("at least one condition");
	}

	private List<String> orderNos(MetaCriteria criteria) {
		return names(this.client.findList("form_order", criteria));
	}

	private static List<String> names(List<MetaClass> rows) {
		return rows.stream().map(row -> row.getString("order_no")).toList();
	}
}