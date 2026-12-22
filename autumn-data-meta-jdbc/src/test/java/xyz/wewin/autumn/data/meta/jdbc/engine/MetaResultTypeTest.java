package xyz.wewin.autumn.data.meta.jdbc.engine;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.sql.Types;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import xyz.wewin.autumn.data.common.dialect.H2Dialect;
import xyz.wewin.autumn.data.common.meta.MetaClass;
import xyz.wewin.autumn.data.common.meta.MetaProperty;
import xyz.wewin.autumn.data.jdbc.page.Page;
import xyz.wewin.autumn.data.jdbc.page.Pageable;
import xyz.wewin.autumn.data.jdbc.runtime.AutumnJdbc;
import xyz.wewin.autumn.data.jdbc.runtime.ConnectionSource;
import xyz.wewin.autumn.data.jdbc.runtime.FetchPolicy;
import xyz.wewin.autumn.data.jdbc.runtime.JdbcConnectionSource;
import xyz.wewin.autumn.data.jdbc.runtime.PerThreadConnectionSource;
import xyz.wewin.autumn.data.meta.jdbc.MetaSqlException;
import xyz.wewin.autumn.data.meta.jdbc.engine.view.MetaOrder;
import xyz.wewin.autumn.data.meta.jdbc.engine.view.OrderRecord;
import xyz.wewin.autumn.data.meta.jdbc.engine.view.OrderView;
import xyz.wewin.autumn.data.meta.jdbc.entity.MetaEntityRegistry;
import xyz.wewin.autumn.data.meta.jdbc.metadata.MetaModelStore;
import xyz.wewin.autumn.data.meta.jdbc.metadata.MetaTableRegistry;
import xyz.wewin.autumn.data.meta.jdbc.sql.MetaPlanCache;
import xyz.wewin.autumn.data.meta.jdbc.sql.MetaSqlFileStore;
import xyz.wewin.autumn.data.meta.jdbc.sql.MetaSqlGenerator;
import xyz.wewin.autumn.data.meta.jdbc.support.MetaDirectories;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * resultType 全称解析：MetaClass 定义优先、Java 类回退、同名同路径以 MetaClass 为准。
 */
class MetaResultTypeTest {

	private static final AtomicInteger DB_SEQ = new AtomicInteger();

	private static final MetaEntityRegistry ENTITIES = new MetaEntityRegistry();

	private static final String STATEMENTS = """
			<?xml version="1.0" encoding="UTF-8"?>
			<mapper namespace="test/default/form_order">
			    <resultMap id="recordMap" type="xyz.wewin.autumn.data.meta.jdbc.engine.view.OrderRecord">
			        <result column="no" property="order_no"/>
			        <result column="total" property="amount"/>
			    </resultMap>
			    <select id="asMetaClass" resultType="PUBLIC.DEMO_ORDER">
			        SELECT order_no, amount, status FROM ${table} ORDER BY id
			    </select>
			    <select id="asBean" resultType="xyz.wewin.autumn.data.meta.jdbc.engine.view.OrderView">
			        SELECT order_no, amount, status FROM ${table} ORDER BY id
			    </select>
			    <select id="asRecord" resultType="xyz.wewin.autumn.data.meta.jdbc.engine.view.OrderRecord">
			        SELECT order_no, amount FROM ${table} ORDER BY id
			    </select>
			    <select id="asRecordAliased" resultMap="recordMap"
			            resultType="xyz.wewin.autumn.data.meta.jdbc.engine.view.OrderRecord">
			        SELECT order_no AS no, amount AS total FROM ${table} ORDER BY id
			    </select>
			    <select id="sameName" resultType="xyz.wewin.autumn.data.meta.jdbc.engine.view.MetaOrder">
			        SELECT order_no, amount FROM ${table} ORDER BY id
			    </select>
			    <select id="simple" resultType="DEMO_ORDER">
			        SELECT order_no FROM ${table}
			    </select>
			    <select id="missing" resultType="no.such.Order">
			        SELECT order_no FROM ${table}
			    </select>
			    <select id="plain">
			        SELECT order_no, amount FROM ${table} ORDER BY id
			    </select>
			</mapper>
			""";

	private static final String META_ORDER = """
			{
			  "name" : "MetaOrder",
			  "namespace" : "xyz.wewin.autumn.data.meta.jdbc.engine.view",
			  "properties" : [
			    { "name" : "order_no", "type" : "java.lang.String" },
			    { "name" : "amount", "type" : "java.math.BigDecimal" }
			  ]
			}
			""";

	private static final String DEMO_ORDER = """
			{
			  "name" : "DEMO_ORDER",
			  "namespace" : "PUBLIC",
			  "properties" : [
			    { "name" : "order_no", "type" : "java.lang.String" },
			    { "name" : "amount", "type" : "java.math.BigDecimal" }
			  ]
			}
			""";

	private JdbcDataSource dataSource;

	private ConnectionSource connectionSource;

	private MetaMapperClient client;

	@TempDir
	Path root;

	/** 自定义根（meta-data-custom）：手写 MetaClass 定义在 class/ 下、手写语句在 xml/ 下，框架只读。 */
	@TempDir
	Path customRoot;

	private MetaDirectories directories() {
		return MetaDirectories.of(this.root.toString(), this.customRoot.toString());
	}

	@BeforeEach
	void setUp() throws Exception {
		this.dataSource = new JdbcDataSource();
		this.dataSource.setURL("jdbc:h2:mem:meta_result_type_" + DB_SEQ.incrementAndGet()
				+ ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
		this.dataSource.setUser("sa");
		try (Connection connection = this.dataSource.getConnection();
				Statement statement = connection.createStatement()) {
			statement.execute("CREATE TABLE form_order ("
					+ "id BIGINT AUTO_INCREMENT PRIMARY KEY, "
					+ "order_no VARCHAR(32) NOT NULL, "
					+ "amount DECIMAL(12,2), "
					+ "status INT, "
					+ "deleted_flag INT NOT NULL DEFAULT 0)");
			statement.execute("INSERT INTO form_order (order_no, amount, status) VALUES "
					+ "('A1', 10.50, 1), ('A2', 20.00, 2)");
		}

		// 命名空间是 default：定义和语句都落在根下，不再套 -default 目录
		// 生成根 meta-data 与自定义根 meta-data-custom 各一个临时子目录，手写定义 / 语句落自定义根
		MetaDirectories directories = directories();
		write(this.customRoot.resolve("class/PUBLIC/DEMO_ORDER.json"), DEMO_ORDER);
		write(this.customRoot.resolve("class/xyz/wewin/autumn/data/meta/jdbc/engine/view/MetaOrder.json"), META_ORDER);
		write(directories.customXmlDirectory("default").resolve("form_order.xml"), STATEMENTS);

		this.connectionSource = new PerThreadConnectionSource(() -> new JdbcConnectionSource(this.dataSource));
		AutumnJdbc jdbc = new AutumnJdbc(this.connectionSource, new H2Dialect(), FetchPolicy.defaults());
		MetaModelStore models = new MetaModelStore(directories, "default", false, 1000,
				getClass().getClassLoader());
		MetaTableRegistry registry = new MetaTableRegistry(this.dataSource, new H2Dialect(),
				Set.of("deleted_flag"), models, 1000);
		MetaSqlFileStore statements = new MetaSqlFileStore(directories, getClass().getClassLoader(), 1000,
				new MetaSqlGenerator(new H2Dialect()), true);
		this.client = new MetaMapperClient("test", jdbc, this.connectionSource, registry, ENTITIES,
				new MetaPlanCache(), 1000, statements);
	}

	@Test
	void metaClassResultTypeUsesDefinitionBeyondTableColumns() {
		List<MetaClass> rows = this.client.selectList("form_order", "asMetaClass", params(), MetaClass.class);

		assertThat(rows).hasSize(2);
		MetaClass row = rows.get(0);
		assertThat(row.getName()).isEqualTo("DEMO_ORDER");
		assertThat(row.getNamespace()).isEqualTo("PUBLIC");
		assertThat(row.getString("order_no")).isEqualTo("A1");
		assertThat(row.getBigDecimal("amount")).isEqualByComparingTo("10.50");
		// 定义里没声明的结果列不丢：补成动态属性，并按 JDBC 元数据带上类型
		MetaProperty status = row.property("status");
		assertThat(status).isNotNull();
		assertThat(status.getJdbcType()).isEqualTo(Types.INTEGER);
		assertThat(status.getType()).isEqualTo(Integer.class.getName());
		assertThat(row.getInt("status")).isEqualTo(1);
	}

	@Test
	void javaClassResultTypeMapsTheDeclaredType() {
		List<OrderView> beans = this.client.selectList("form_order", "asBean", params(), OrderView.class);
		assertThat(beans).extracting(OrderView::getOrderNo).containsExactly("A1", "A2");
		assertThat(beans.get(0).getAmount()).isEqualByComparingTo("10.50");
		assertThat(beans.get(1).getStatus()).isEqualTo(2);

		List<OrderRecord> records = this.client.selectList("form_order", "asRecord", params(), OrderRecord.class);
		assertThat(records).extracting(OrderRecord::orderNo).containsExactly("A1", "A2");
		assertThat(records.get(1).amount()).isEqualByComparingTo("20.00");

		// resultMap 的列别名在 record 上同样生效：no / total → order_no / amount
		List<OrderRecord> aliased = this.client.selectList("form_order", "asRecordAliased", params(),
				OrderRecord.class);
		assertThat(aliased).extracting(OrderRecord::orderNo).containsExactly("A1", "A2");
		assertThat(aliased.get(0).amount()).isEqualByComparingTo("10.50");
	}

	@Test
	void metaClassWinsWhenMetaAndJavaShareTheSameName() {
		// 同名 Java 类确实存在，但定义文件也在：按定义返回 MetaClass
		List<MetaClass> rows = this.client.selectList("form_order", "sameName", params(), MetaClass.class);
		assertThat(rows.get(0).getName()).isEqualTo("MetaOrder");
		assertThat(rows.get(0).getNamespace())
				.isEqualTo("xyz.wewin.autumn.data.meta.jdbc.engine.view");

		// 声明成 Java 类就冲突了：元数据优先，明确拒绝，而不是悄悄换成 Java 实例
		assertThatThrownBy(() -> this.client.selectList("form_order", "sameName", params(), MetaOrder.class))
				.isInstanceOf(MetaSqlException.class)
				.hasMessageContaining("resolves to a meta-class");
	}

	@Test
	void nonTypedCallRefusesJavaClassResultType() {
		assertThatThrownBy(() -> this.client.selectList("form_order", "asBean", params()))
				.isInstanceOf(MetaSqlException.class)
				.hasMessageContaining("use selectList/selectOne/selectPage");
	}

	@Test
	void resultTypeMustBeFullyQualified() {
		assertThatThrownBy(() -> this.client.selectList("form_order", "simple", params(), MetaClass.class))
				.isInstanceOf(MetaSqlException.class)
				.hasMessageContaining("must be fully qualified");
	}

	@Test
	void unresolvedResultTypeReportsBothLookups() {
		assertThatThrownBy(() -> this.client.selectList("form_order", "missing", params(), MetaClass.class))
				.isInstanceOf(MetaSqlException.class)
				.hasMessageContaining("no meta-class definition")
				.hasMessageContaining("no such Java class");
	}

	@Test
	void typedOneAndPageFollowTheSameRule() {
		OrderView one = this.client.selectOne("form_order", "asBean", params(), OrderView.class).orElseThrow();
		assertThat(one.getOrderNo()).isEqualTo("A1");

		Page<OrderView> page = this.client.selectPage("form_order", "asBean", params(), Pageable.of(0, 1),
				OrderView.class);
		assertThat(page.content()).extracting(OrderView::getOrderNo).containsExactly("A1");
		assertThat(page.total()).isEqualTo(2);
	}

	@Test
	void typedMetaClassWithoutResultTypeFallsBackToTableShape() {
		List<MetaClass> rows = this.client.selectList("form_order", "plain", params(), MetaClass.class);

		assertThat(rows).hasSize(2);
		assertThat(rows.get(0).getName()).isEqualTo("form_order");
		assertThat(rows.get(0).getString("order_no")).isEqualTo("A1");
	}

	private static MetaClass params() {
		return new MetaClass();
	}

	private static void write(Path file, String content) throws IOException {
		Files.createDirectories(file.getParent());
		Files.writeString(file, content, StandardCharsets.UTF_8);
	}
}
