package xyz.wewin.autumn.data.meta.jdbc.sql;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import xyz.wewin.autumn.data.common.dialect.DefaultDialect;
import xyz.wewin.autumn.data.meta.jdbc.MetaSqlException;
import xyz.wewin.autumn.data.meta.jdbc.support.MetaDirectories;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * XML 文件驱动的自定义查询（不挂表）：文件定位、只读查询、热重读。
 */
class MetaXmlFileStoreTest {

	@TempDir
	Path customRoot;

	@TempDir
	Path metaRoot;

	@Test
	void resolvesRelativePathUnderCustomXmlRoot() throws IOException {
		write("report/student_report.xml", select("q1"));
		write("simple.xml", select("q2"));
		MetaSqlFileStore store = store(this.customRoot.toString());

		assertThat(store.customQueryStatementIds("report/student_report.xml")).containsExactly("q1");
		assertThat(store.customQueryStatementIds("simple.xml")).containsExactly("q2");
		// Windows 风格分隔符同样能定位
		assertThat(store.customQueryStatementIds("report\\student_report.xml")).containsExactly("q1");
	}

	@Test
	void absolutePathIsReadDirectly() throws IOException {
		Path outside = this.metaRoot.resolve("anywhere/deep/report.xml");
		Files.createDirectories(outside.getParent());
		Files.writeString(outside, select("absolute"), StandardCharsets.UTF_8);
		MetaSqlFileStore store = store(this.customRoot.toString());

		assertThat(store.customQueryStatementIds(outside.toString())).containsExactly("absolute");
	}

	@Test
	void classpathPrefixResolvesUnderCustomXmlClasspathRoot() {
		MetaSqlFileStore store = store("classpath:meta-data-custom");

		// 测试资源里的 meta-data-custom/xml/example-default/DEMO_ORDER.xml
		assertThat(store.customQueryStatementIds("classpath:example-default/DEMO_ORDER.xml"))
				.containsExactly("search", "byOrderNo", "countMatching", "findOne");
		// 相对路径也按自定义链的 classpath xml 前缀兜底
		assertThat(store.customQueryStatementIds("example-default/DEMO_ORDER.xml"))
				.containsExactly("search", "byOrderNo", "countMatching", "findOne");
		// 从自定义根写起的完整资源路径同样可以
		assertThat(store.customQueryStatementIds("classpath:meta-data-custom/xml/example-default/DEMO_ORDER.xml"))
				.containsExactly("search", "byOrderNo", "countMatching", "findOne");
	}

	@Test
	void onlySelectStatementsAreCallableAsCustomQueries() {
		MetaSqlFileStore store = store("classpath:meta-data-custom");

		// 文件里的 <insert>/<update>/<delete> 不列入可调用查询，也不会被 requireCustomQuery 放行
		assertThatThrownBy(() -> store.requireCustomQuery("classpath:example-default/DEMO_ORDER.xml",
				"quickAdd"))
				.isInstanceOf(MetaSqlException.class)
				.hasMessageContaining("only support <select>");
		assertThat(store.requireCustomQuery("classpath:example-default/DEMO_ORDER.xml", "search").id())
				.isEqualTo("search");
	}

	@Test
	void missingStatementIdListsAvailableIds() {
		MetaSqlFileStore store = store("classpath:meta-data-custom");

		assertThatThrownBy(() -> store.requireCustomQuery("classpath:example-default/DEMO_ORDER.xml", "nope"))
				.isInstanceOf(MetaSqlException.class)
				.hasMessageContaining("no statement 'nope'")
				.hasMessageContaining("search");
	}

	@Test
	void invalidPathsAreRejectedWithClearErrors() {
		MetaSqlFileStore store = store(this.customRoot.toString());

		assertThatThrownBy(() -> store.customQueryStatements(" ")).isInstanceOf(MetaSqlException.class)
				.hasMessageContaining("must not be blank");
		assertThatThrownBy(() -> store.customQueryStatements("report/student_report")).isInstanceOf(MetaSqlException.class)
				.hasMessageContaining("must end with .xml");
		assertThatThrownBy(() -> store.customQueryStatements("../outside.xml")).isInstanceOf(MetaSqlException.class)
				.hasMessageContaining("must not contain '..'");
		assertThatThrownBy(() -> store.customQueryStatements("report/missing.xml")).isInstanceOf(MetaSqlException.class)
				.hasMessageContaining("XML file not found")
				.hasMessageContaining("searched:");
	}

	@Test
	void readsAgainAfterFileChangesWithoutRestart() throws IOException {
		Path file = write("report/live.xml", select("q1"));
		MetaSqlFileStore store = store(this.customRoot.toString());
		assertThat(store.customQueryStatementIds("report/live.xml")).containsExactly("q1");

		// 改文件（长度变了）：下次访问自动重读，不需要重启也不需要显式刷新
		Files.writeString(file, "<mapper namespace=\"r\"><select id=\"q1\">SELECT 1</select>"
				+ "<select id=\"q2\">SELECT 2</select></mapper>", StandardCharsets.UTF_8);

		assertThat(store.customQueryStatementIds("report/live.xml")).containsExactly("q1", "q2");
	}

	@Test
	void fileAddedLaterOrRemovedAndReAddedWorks() throws IOException {
		MetaSqlFileStore store = store(this.customRoot.toString());

		// 先没有这份文件：报找不到
		assertThatThrownBy(() -> store.customQueryStatements("report/late.xml"))
				.isInstanceOf(MetaSqlException.class)
				.hasMessageContaining("XML file not found");
		// 事后补进来：不重启直接生效
		Path file = write("report/late.xml", select("late"));
		assertThat(store.customQueryStatementIds("report/late.xml")).containsExactly("late");
		// 删掉：再次报找不到（不会拿缓存里的旧内容继续跑）
		Files.delete(file);
		assertThatThrownBy(() -> store.customQueryStatements("report/late.xml"))
				.isInstanceOf(MetaSqlException.class)
				.hasMessageContaining("XML file not found");
		// 再加回来：重新生效
		Files.writeString(file, select("back"), StandardCharsets.UTF_8);
		assertThat(store.customQueryStatementIds("report/late.xml")).containsExactly("back");
		assertThat(store.xmlFileSize()).isEqualTo(1);
	}

	@Test
	void tableLevelCustomFileAddedAfterFirstLookupIsPickedUp() throws IOException {
		MetaSqlFileStore store = store(this.customRoot.toString());
		// 纯文件视图：先查一次（此时没有自定义文件），结果被放进缓存
		assertThat(store.statementIds("default", "meta_student")).isEmpty();

		// 事后补一份表级自定义文件：缓存里的“空结果”不能挡住它
		write("meta_student.xml", "<mapper namespace=\"meta_student\">"
				+ "<select id=\"customOne\">SELECT 1</select></mapper>");

		assertThat(store.statementIds("default", "meta_student")).containsExactly("customOne");
	}

	private static String select(String id) {
		return "<mapper namespace=\"r\"><select id=\"" + id + "\">SELECT 1</select></mapper>";
	}

	private MetaSqlFileStore store(String customChain) {
		return new MetaSqlFileStore(MetaDirectories.of(this.metaRoot.toString(), customChain),
				getClass().getClassLoader(), 16, new MetaSqlGenerator(new DefaultDialect()), true);
	}

	private Path write(String relative, String content) throws IOException {
		Path file = this.customRoot.resolve("xml").resolve(relative);
		Files.createDirectories(file.getParent());
		Files.writeString(file, content, StandardCharsets.UTF_8);
		return file;
	}
}