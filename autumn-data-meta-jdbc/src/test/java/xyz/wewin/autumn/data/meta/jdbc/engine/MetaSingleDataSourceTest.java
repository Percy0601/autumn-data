package xyz.wewin.autumn.data.meta.jdbc.engine;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import xyz.wewin.autumn.data.common.meta.MetaClass;
import xyz.wewin.autumn.data.jdbc.runtime.FetchPolicy;
import xyz.wewin.autumn.data.meta.jdbc.MetaMapper;
import xyz.wewin.autumn.data.meta.jdbc.support.MetaDirectories;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 单数据源主路径：零池名引导 + 默认作用域目录扁平 + 旧两级 -default 布局读兼容。
 */
class MetaSingleDataSourceTest {

	private static final AtomicInteger DB_SEQ = new AtomicInteger();

	@TempDir
	Path root;

	@Test
	void installWithoutPoolNameDoesCrudAndWritesFlatDirectories() throws Exception {
		JdbcDataSource dataSource = dataSource();
		createTable(dataSource);
		MetaMapperOptions options = options();

		// 零池名引导：默认池名固定为 default，不必先注册数据源
		MetaMapperEngine engine = MetaMapperEngine.of(dataSource, options);
		assertThat(engine.defaultPoolName()).isEqualTo(MetaMapperEngine.DEFAULT_POOL_NAME);
		MetaMapper.install(engine);

		MetaClass row = MetaMapper.defaultClient().newEntity("single_order");
		row.set("order_no", "S-001");
		row.set("amount", "12.50");
		MetaMapper.save(row);
		assertThat(row.get("id")).isNotNull();
		assertThat(MetaMapper.findById("single_order", row.get("id"))).isPresent();

		// 默认作用域：auto 文件落在扁平的 {root}/auto/xml，不再套 -default 两层
		Path auto = Path.of(MetaMapper.ensureStatementFile("single_order"));
		assertThat(auto).isRegularFile();
		assertThat(auto).startsWith(this.root.resolve("auto").resolve("xml"));
		assertThat(this.root.resolve("default-default")).doesNotExist();
	}

	@Test
	void defaultScopeReadsLegacyTwoLevelLayout() throws Exception {
		JdbcDataSource dataSource = dataSource();
		createTable(dataSource);

		// spec 语句放在旧的两级 -default 布局里
		Path legacy = this.root.resolve("default-default").resolve("default-default")
				.resolve("spec").resolve("xml").resolve("single_order.xml");
		Files.createDirectories(legacy.getParent());
		Files.writeString(legacy, """
				<mapper namespace="single">
				    <select id="byNo">SELECT order_no FROM single_order WHERE order_no = #{order_no}</select>
				</mapper>
				""", StandardCharsets.UTF_8);

		MetaMapper.install(dataSource, options());
		assertThat(MetaMapper.statementIds("single_order")).contains("byNo");
		assertThat(MetaMapper.selectList("single_order", "byNo", params("order_no", "none"))).isEmpty();
	}

	@Test
	void explicitPoolStillUsesLayeredDirectories() {
		// 非默认作用域维持分层，退路不受扁平化影响
		MetaDirectories directories = MetaDirectories.of(this.root.toString());
		assertThat(directories.specXmlDirectory("default", "default")).isEqualTo(this.root.resolve("spec").resolve("xml"));
		assertThat(directories.specXmlDirectory("tenant-a", "erp"))
				.isEqualTo(this.root.resolve("tenant-a-default").resolve("erp-default")
						.resolve("spec").resolve("xml"));
	}

	private MetaMapperOptions options() {
		return new MetaMapperOptions(1000, FetchPolicy.defaults(), Set.of(), this.root.toString(), true);
	}

	private static JdbcDataSource dataSource() {
		JdbcDataSource ds = new JdbcDataSource();
		ds.setURL("jdbc:h2:mem:single_" + DB_SEQ.incrementAndGet() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
		ds.setUser("sa");
		return ds;
	}

	private static void createTable(JdbcDataSource dataSource) throws Exception {
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
			statement.execute("CREATE TABLE single_order ("
					+ "id BIGINT AUTO_INCREMENT PRIMARY KEY, order_no VARCHAR(32) NOT NULL, "
					+ "amount DECIMAL(12,2))");
		}
	}

	private static MetaClass params(Object... nameValues) {
		MetaClass entity = new MetaClass();
		for (int i = 0; i < nameValues.length; i += 2) {
			entity.set((String) nameValues[i], nameValues[i + 1]);
		}
		return entity;
	}
}
