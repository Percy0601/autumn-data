package xyz.wewin.autumn.data.meta.jdbc.sql;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import xyz.wewin.autumn.data.common.dialect.DefaultDialect;
import xyz.wewin.autumn.data.meta.jdbc.support.MetaDirectories;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 自定义目录 {@code meta-data-custom/xml} 手写语句库：懒加载、宽松解析、按修改时间重读。
 *
 * <p>寻址只有「命名空间 + 表」两段：数据源是连接维度，不进路径。测试里把临时目录当自定义根，
 * 生成目录不参与（生成链留空）。</p>
 */
class MetaSqlFileStoreTest {

	@TempDir
	Path root;

	@Test
	void loadsLazilyAndCachesTheParsedFile() throws IOException {
		write("ns", "form_order", "<select id=\"findRows\">SELECT 1 FROM form_order</select>");
		MetaSqlFileStore store = store(directories(this.root));

		assertThat(store.size()).isZero(); // 构造时不扫目录
		assertThat(store.customSize()).isZero();

		assertThat(store.statement("ns", "form_order", "findRows")).isNotNull();
		assertThat(store.customSize()).isEqualTo(1);
		assertThat(store.statement("ns", "form_order", "findRows")).isNotNull();
		assertThat(store.customSize()).isEqualTo(1); // 命中缓存，不重复解析
	}

	@Test
	void missingFileIsNotAnError() {
		MetaSqlFileStore store = store(directories(this.root));

		assertThat(store.statements("ns", "form_order")).isEmpty();
		assertThat(store.statement("ns", "form_order", "findRows")).isNull();
		assertThat(store.statementIds("ns", "form_order")).isEmpty();
		assertThat(store.location("ns", "form_order")).isEqualTo("in-memory"); // 生成链为空，没有生成文件位置
		assertThat(store.customLocation("ns", "form_order")).contains("form_order.xml");
	}

	@Test
	void statementsWithoutMapperRootAreWrapped() throws IOException {
		// 一个文件里只写几条语句，不写 <?xml?> 与 <mapper> 壳
		write("ns", "form_order", """
				<select id="findRows">SELECT * FROM form_order</select>
				<update id="updateStatus">UPDATE form_order SET status = #{status} WHERE id = #{id}</update>
				""");
		MetaSqlFileStore store = store(directories(this.root));

		assertThat(store.statementIds("ns", "form_order")).containsExactly("findRows", "updateStatus");
		assertThat(store.statement("ns", "form_order", "updateStatus").type())
				.isEqualTo(xyz.wewin.autumn.data.common.mapper.MapperDefinition.StatementType.UPDATE);
	}

	@Test
	void mapperRootWithoutNamespaceIsFilledIn() throws IOException {
		write("ns", "form_order", """
				<?xml version="1.0" encoding="UTF-8"?>
				<mapper>
				    <select id="findRows">SELECT * FROM form_order</select>
				</mapper>
				""");
		MetaSqlFileStore store = store(directories(this.root));

		assertThat(store.statement("ns", "form_order", "findRows")).isNotNull();
	}

	@Test
	void sameTableUnderDifferentNamespacesDoesNotCollide() throws IOException {
		write("tenant_a", "form_order", "<select id=\"findRows\">SELECT 'a' AS tag FROM form_order</select>");
		write("tenant_b", "form_order", "<select id=\"findRows\">SELECT 'b' AS tag FROM form_order</select>");
		MetaSqlFileStore store = store(directories(this.root));

		assertThat(store.statement("tenant_a", "form_order", "findRows").render(java.util.Map.of()).sql())
				.contains("'a'");
		assertThat(store.statement("tenant_b", "form_order", "findRows").render(java.util.Map.of()).sql())
				.contains("'b'");
		assertThat(store.customSize()).isEqualTo(2);
	}

	@Test
	void namespaceDirectorySitsInsideTheTypeDirectoryWithTheDefaultSuffix() throws IOException {
		// 业务命名空间套在 xml/ 下：{自定义根}/xml/{命名空间}-default/{表名}.xml；默认命名空间扁平
		write("ns", "form_order", "<select id=\"findRows\">SELECT 1 FROM form_order</select>");
		write("default", "form_order", "<select id=\"findRows\">SELECT 2 FROM form_order</select>");

		assertThat(this.root.resolve("xml").resolve("ns-default").resolve("form_order.xml")).isRegularFile();
		assertThat(this.root.resolve("xml").resolve("form_order.xml")).isRegularFile();
		assertThat(this.root.resolve("spec")).doesNotExist();
	}

	@Test
	void readsTheFirstRootInTheChain() throws IOException {
		Path second = this.root.resolve("second");
		write("ns", "form_order", "<select id=\"findRows\">SELECT 'first' AS tag FROM form_order</select>");
		Path file = MetaDirectories.of("", second.toString()).customXmlDirectory("ns").resolve("form_order.xml");
		Files.createDirectories(file.getParent());
		Files.writeString(file, "<select id=\"findRows\">SELECT 'second' AS tag FROM form_order</select>",
				StandardCharsets.UTF_8);

		MetaSqlFileStore store = store(directories(this.root, second));

		assertThat(store.statement("ns", "form_order", "findRows").render(java.util.Map.of()).sql())
				.contains("'first'");
	}

	@Test
	void readsTheFileAgainAfterItChanges() throws IOException {
		Path file = write("ns", "form_order", "<select id=\"findRows\">SELECT 1 AS tag FROM form_order</select>");
		MetaSqlFileStore store = store(directories(this.root));
		assertThat(store.statement("ns", "form_order", "findRows").render(java.util.Map.of()).sql())
				.contains("1 AS tag");

		// 改文件：长度变了，下次访问必须重读，不需要重启也不需要显式刷新
		Files.writeString(file, "<select id=\"findRows\">SELECT 2222 AS tag, 3333 AS extra FROM form_order</select>",
				StandardCharsets.UTF_8);

		assertThat(store.statement("ns", "form_order", "findRows").render(java.util.Map.of()).sql())
				.contains("2222 AS tag");
	}

	@Test
	void refreshDropsTheParsedCopy() throws IOException {
		write("ns", "form_order", "<select id=\"findRows\">SELECT 1 AS tag FROM form_order</select>");
		MetaSqlFileStore store = store(directories(this.root));
		assertThat(store.statement("ns", "form_order", "findRows")).isNotNull();
		assertThat(store.customSize()).isEqualTo(1);

		store.refresh("ns", "form_order");
		assertThat(store.customSize()).isZero();

		store.refreshAll();
		assertThat(store.customSize()).isZero();
	}

	@Test
	void pathSegmentsCannotEscapeTheRoot() {
		MetaSqlFileStore store = store(directories(this.root));

		// ".." 被收口成安全文件名：不会读到根目录之外，只是找不到文件
		assertThat(store.statements("..", "form_order")).isEmpty();
		assertThat(store.statements("ns", "../../etc/passwd")).isEmpty();
	}

	/** 临时目录当自定义根；生成链为空（不读生成目录、不落盘）。 */
	private static MetaDirectories directories(Path... roots) {
		StringBuilder configured = new StringBuilder();
		for (Path root : roots) {
			if (configured.length() > 0) {
				configured.append(',');
			}
			configured.append(root);
		}
		return MetaDirectories.of("", configured.toString());
	}

	private static MetaSqlFileStore store(MetaDirectories directories) {
		return new MetaSqlFileStore(directories, MetaSqlFileStoreTest.class.getClassLoader(), 16,
				new MetaSqlGenerator(new DefaultDialect()), false);
	}

	private Path write(String namespace, String table, String content) throws IOException {
		Path file = MetaDirectories.of("", this.root.toString()).customXmlDirectory(namespace)
				.resolve(table + ".xml");
		Files.createDirectories(file.getParent());
		Files.writeString(file, content, StandardCharsets.UTF_8);
		return file;
	}

}