package xyz.wewin.autumn.data.meta.jdbc.engine;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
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
import xyz.wewin.autumn.data.common.meta.MetaType;
import xyz.wewin.autumn.data.jdbc.page.Page;
import xyz.wewin.autumn.data.jdbc.page.Pageable;
import xyz.wewin.autumn.data.jdbc.runtime.AutumnJdbc;
import xyz.wewin.autumn.data.jdbc.runtime.ConnectionSource;
import xyz.wewin.autumn.data.jdbc.runtime.FetchPolicy;
import xyz.wewin.autumn.data.jdbc.runtime.JdbcConnectionSource;
import xyz.wewin.autumn.data.jdbc.runtime.PerThreadConnectionSource;
import xyz.wewin.autumn.data.meta.jdbc.MetaCustomMapper;
import xyz.wewin.autumn.data.meta.jdbc.MetaMapper;
import xyz.wewin.autumn.data.meta.jdbc.MetaSqlException;
import xyz.wewin.autumn.data.meta.jdbc.engine.view.CourseStat;
import xyz.wewin.autumn.data.meta.jdbc.entity.MetaEntityRegistry;
import xyz.wewin.autumn.data.meta.jdbc.metadata.MetaModelStore;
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
 * XML 文件驱动的自定义查询：MetaCustomMapper（第一个参数 XML 文件路径、第二个语句 id、第三个 MetaCriteria 条件）
 * 在主库上的行为。
 *
 * <p>覆盖：不挂表的 join / group by / count / selectOne / 分页、动态 MetaClass 返回、resultType VO 返回、
 * MetaCriteria 的 like / in / notIn / between / and-or-not 分组 / 排序、条件占位符缺失报错、
 * 只支持 {@code <select>}（写语句 / execute 拒绝）、热改 XML 立即生效、与表驱动 API 共存。</p>
 */
class MetaXmlQueryTest {

	private static final AtomicInteger DB_SEQ = new AtomicInteger();

	private static final MetaEntityRegistry ENTITIES = new MetaEntityRegistry();

	private static final String REPORT = "report/student_report.xml";

	private static final String REPORT_XML = """
			<?xml version="1.0" encoding="UTF-8"?>
			<mapper namespace="report">
			    <select id="studentCourses">
			        SELECT s.id AS student_id, s.name AS student_name,
			               c.course_no, c.course_name, o.offering_no, o.term, e.score
			        FROM meta_student s
			        JOIN meta_enrollment e ON e.student_id = s.id AND e.status = 1 AND e.deleted_flag = 0
			        JOIN meta_course_offering o ON o.id = e.offering_id AND o.deleted_flag = 0
			        JOIN meta_course c ON c.id = o.course_id
			        <where>${criteria}</where>
			        ${criteria.orderBy}
			    </select>
			    <select id="courseStats">
			        SELECT c.course_no, c.course_name,
			               COUNT(e.id) AS enrolled,
			               AVG(e.score) AS avg_score
			        FROM meta_course c
			        LEFT JOIN meta_course_offering o ON o.course_id = c.id AND o.deleted_flag = 0
			        LEFT JOIN meta_enrollment e ON e.offering_id = o.id AND e.status = 1 AND e.deleted_flag = 0
			        <where>${criteria}</where>
			        GROUP BY c.course_no, c.course_name
			        ORDER BY enrolled DESC, c.course_no
			    </select>
			    <select id="courseStatsVo" resultType="xyz.wewin.autumn.data.meta.jdbc.engine.view.CourseStat">
			        SELECT c.course_no,
			               c.course_name,
			               COUNT(e.id) AS enrolled,
			               AVG(e.score) AS avg_score
			        FROM meta_course c
			        LEFT JOIN meta_course_offering o ON o.course_id = c.id AND o.deleted_flag = 0
			        LEFT JOIN meta_enrollment e ON e.offering_id = o.id AND e.status = 1 AND e.deleted_flag = 0
			        <where>${criteria}</where>
			        GROUP BY c.course_no, c.course_name
			        ORDER BY enrolled DESC, c.course_no
			    </select>
			    <select id="courseCount">
			        SELECT COUNT(*)
			        FROM meta_enrollment e
			        WHERE e.status = 1 AND e.deleted_flag = 0 ${criteria}
			    </select>
			    <select id="bestEnrollment">
			        SELECT s.name AS student_name, c.course_name, e.score
			        FROM meta_enrollment e
			        JOIN meta_student s ON s.id = e.student_id
			        JOIN meta_course_offering o ON o.id = e.offering_id
			        JOIN meta_course c ON c.id = o.course_id
			        WHERE e.status = 1 AND e.deleted_flag = 0 AND e.score IS NOT NULL ${criteria}
			        ORDER BY e.score DESC, e.id
			    </select>
			    <!-- 没有声明 ${criteria} / ${criteria.orderBy} 的语句：无条件可查，带条件或排序会直接报错 -->
			    <select id="allCourses">
			        SELECT course_no, course_name FROM meta_course ORDER BY course_no
			    </select>
			    <!-- 自定义 XML 只承载查询：写语句留在文件里也不可调用 -->
			    <update id="bumpScore">
			        UPDATE meta_enrollment SET score = score + 1 WHERE id = #{id}
			    </update>
			</mapper>
			""";

	private JdbcDataSource dataSource;

	private ConnectionSource connectionSource;

	private MetaMapperClient client;

	@TempDir
	Path metaRoot;

	@TempDir
	Path customRoot;

	@BeforeEach
	void setUp() throws Exception {
		this.dataSource = new JdbcDataSource();
		this.dataSource.setURL("jdbc:h2:mem:meta_xml_query_" + DB_SEQ.incrementAndGet()
				+ ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
		this.dataSource.setUser("sa");
		try (Connection connection = this.dataSource.getConnection();
				Statement statement = connection.createStatement()) {
			statement.execute("CREATE TABLE meta_student (id BIGINT AUTO_INCREMENT PRIMARY KEY, "
					+ "name VARCHAR(32) NOT NULL, amount DECIMAL(12,2), qty INT)");
			statement.execute("CREATE TABLE meta_course (id BIGINT AUTO_INCREMENT PRIMARY KEY, "
					+ "course_no VARCHAR(32) NOT NULL, course_name VARCHAR(64) NOT NULL, credit DECIMAL(4,1))");
			statement.execute("CREATE TABLE meta_course_offering (id BIGINT AUTO_INCREMENT PRIMARY KEY, "
					+ "offering_no VARCHAR(32) NOT NULL, course_id BIGINT NOT NULL, term VARCHAR(32), "
					+ "class_time VARCHAR(64), deleted_flag INT NOT NULL DEFAULT 0)");
			statement.execute("CREATE TABLE meta_enrollment (id BIGINT AUTO_INCREMENT PRIMARY KEY, "
					+ "student_id BIGINT NOT NULL, offering_id BIGINT NOT NULL, status INT NOT NULL DEFAULT 1, "
					+ "score DECIMAL(5,2), deleted_flag INT NOT NULL DEFAULT 0)");
			statement.execute("INSERT INTO meta_student (id, name, amount, qty) VALUES "
					+ "(1, '张三', 88.50, 3), (2, '李四', 92.00, 4), (3, '王五', 12.30, 1)");
			statement.execute("INSERT INTO meta_course (id, course_no, course_name, credit) VALUES "
					+ "(1, 'CS101', '计算机基础', 4.0), (2, 'MA201', '高等数学', 5.0)");
			statement.execute("INSERT INTO meta_course_offering (id, offering_no, course_id, term, class_time, deleted_flag) VALUES "
					+ "(1, 'OFF-01', 1, '2026春', '周一 1-2', 0), (2, 'OFF-02', 2, '2026春', '周二 3-4', 0)");
			statement.execute("INSERT INTO meta_enrollment (id, student_id, offering_id, status, score, deleted_flag) VALUES "
					+ "(1, 1, 1, 1, 88.50, 0), (2, 1, 2, 1, 90.00, 0), (3, 2, 1, 1, 92.00, 0), "
					+ "(4, 2, 2, 0, NULL, 0), (5, 3, 1, 1, NULL, 0)");
		}
		write(this.customRoot.resolve("xml").resolve(REPORT), REPORT_XML);

		MetaDirectories directories = MetaDirectories.of(this.metaRoot.toString(), this.customRoot.toString());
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
	void joinQueryReturnsDynamicMetaClassRows() {
		MetaCriteria criteria = new MetaCriteria().eq("s.id", 1L).orderByAsc("s.id", "c.course_no");

		List<MetaClass> rows = this.client.xmlSelectList(REPORT, "studentCourses", criteria);

		// 张三：CS101 + MA201 两条选课明细；李四/王五的不出现
		assertThat(rows).hasSize(2);
		MetaClass first = rows.get(0);
		assertThat(first.getName()).isEqualTo("studentCourses");
		assertThat(first.getMetaType()).isEqualTo(MetaType.META_TYPE_DTO);
		assertThat(first.getString("student_name")).isEqualTo("张三");
		assertThat(first.getString("course_no")).isEqualTo("CS101");
		assertThat(first.getBigDecimal("score")).isEqualByComparingTo("88.50");
		assertThat(rows.get(1).getString("course_no")).isEqualTo("MA201");

		// 所有列都进属性表，且带 JDBC 元数据
		assertThat(first.property("offering_no")).isNotNull();
		assertThat(first.property("term").getValue()).isEqualTo("2026春");
	}

	@Test
	void criteriaSupportsFlexibleOperatorsGroupsAndOrdering() {
		// IN
		assertThat(this.client.xmlSelectList(REPORT, "studentCourses",
				new MetaCriteria().in("s.id", 1L, 2L))).hasSize(3);
		// NOT IN
		assertThat(this.client.xmlSelectList(REPORT, "studentCourses",
				new MetaCriteria().notIn("s.id", 1L)))
				.extracting(row -> row.getString("student_name")).containsExactlyInAnyOrder("李四", "王五");
		// LIKE
		assertThat(this.client.xmlSelectList(REPORT, "studentCourses",
				new MetaCriteria().like("c.course_name", "计算机"))).hasSize(3);
		// NOT (分组)
		assertThat(this.client.xmlSelectList(REPORT, "studentCourses",
				new MetaCriteria().not(w -> w.in("c.course_no", "CS101"))))
				.extracting(row -> row.getString("course_no")).containsExactly("MA201");
		// OR 分组：数学课，或成绩 >= 92
		assertThat(this.client.xmlSelectList(REPORT, "studentCourses",
				new MetaCriteria().and(w -> w.like("c.course_name", "数学").or().ge("e.score", 92))))
				.hasSize(2);
		// BETWEEN / IS NULL / IS NOT NULL
		assertThat(this.client.xmlSelectList(REPORT, "studentCourses",
				new MetaCriteria().between("e.score", 88, 91))).hasSize(2);
		assertThat(this.client.xmlSelectList(REPORT, "studentCourses",
				new MetaCriteria().isNull("e.score"))).hasSize(1);
		assertThat(this.client.xmlSelectList(REPORT, "studentCourses",
				new MetaCriteria().isNotNull("e.score"))).hasSize(3);
		// 排序由 criteria.orderByDesc / ${criteria.orderBy} 决定
		assertThat(this.client.xmlSelectList(REPORT, "studentCourses",
				new MetaCriteria().isNotNull("e.score").orderByDesc("e.score")))
				.extracting(row -> row.getBigDecimal("score").stripTrailingZeros().toPlainString())
				.containsExactly("92", "90", "88.5");
	}

	@Test
	void groupByQueryReturnsAggregatesAndPages() {
		List<MetaClass> stats = this.client.xmlSelectList(REPORT, "courseStats", null);
		assertThat(stats).extracting(row -> row.getString("course_no")).containsExactly("CS101", "MA201");
		assertThat(stats.get(0).getLong("enrolled")).isEqualTo(3L);
		assertThat(stats.get(0).getBigDecimal("avg_score")).isEqualByComparingTo("90.25");
		assertThat(stats.get(1).getLong("enrolled")).isEqualTo(1L);
		assertThat(stats.get(1).getBigDecimal("avg_score")).isEqualByComparingTo("90.00");

		// 分页：计数自动包一层子查询，group by 也能直接翻页
		Page<MetaClass> page = this.client.xmlSelectPage(REPORT, "courseStats", null, Pageable.of(0, 1));
		assertThat(page.total()).isEqualTo(2);
		assertThat(page.content()).hasSize(1);
		assertThat(page.content().get(0).getString("course_no")).isEqualTo("CS101");

		// LIKE 条件走 MetaCriteria
		assertThat(this.client.xmlSelectList(REPORT, "courseStats", new MetaCriteria().like("c.course_name", "数学")))
				.extracting(row -> row.getString("course_no")).containsExactly("MA201");
	}

	@Test
	void typedQueriesMapToVoClassOrMetaClass() {
		List<CourseStat> stats = this.client.xmlSelectList(REPORT, "courseStatsVo", null, CourseStat.class);
		assertThat(stats).hasSize(2);
		CourseStat first = stats.get(0);
		assertThat(first.courseNo()).isEqualTo("CS101");
		assertThat(first.courseName()).isEqualTo("计算机基础");
		assertThat(first.enrolled()).isEqualTo(3L);
		assertThat(first.avgScore()).isEqualByComparingTo("90.25");

		Page<CourseStat> page = this.client.xmlSelectPage(REPORT, "courseStatsVo", null,
				Pageable.of(0, 1), CourseStat.class);
		assertThat(page.total()).isEqualTo(2);
		assertThat(page.content()).extracting(CourseStat::courseNo).containsExactly("CS101");

		// VO 语句同样能接条件
		assertThat(this.client.xmlSelectList(REPORT, "courseStatsVo",
				new MetaCriteria().eq("c.course_no", "MA201"), CourseStat.class))
				.extracting(CourseStat::courseNo).containsExactly("MA201");

		// 类型化调用也接受 MetaClass（无 resultType 的语句按结果集列动态造行）
		List<MetaClass> dynamicRows = this.client.xmlSelectList(REPORT, "studentCourses",
				new MetaCriteria().orderByAsc("s.id", "c.course_no"), MetaClass.class);
		assertThat(dynamicRows).hasSize(4);
		assertThat(dynamicRows.get(0).getName()).isEqualTo("studentCourses");
	}

	@Test
	void selectOneAndSelectCountWork() {
		Optional<MetaClass> best = this.client.xmlSelectOne(REPORT, "bestEnrollment", null);
		assertThat(best).isPresent();
		assertThat(best.get().getString("student_name")).isEqualTo("李四");
		assertThat(best.get().getBigDecimal("score")).isEqualByComparingTo("92.00");

		Optional<MetaClass> bestMa = this.client.xmlSelectOne(REPORT, "bestEnrollment",
				new MetaCriteria().eq("c.course_no", "MA201"));
		assertThat(bestMa).isPresent();
		assertThat(bestMa.get().getString("student_name")).isEqualTo("张三");

		assertThat(this.client.xmlSelectCount(REPORT, "courseCount", null)).isEqualTo(4L);
		assertThat(this.client.xmlSelectCount(REPORT, "courseCount",
				new MetaCriteria().eq("e.student_id", 1L))).isEqualTo(2L);
	}

	@Test
	void sqlForShowsRenderedSqlAndArgs() {
		MetaCriteria criteria = new MetaCriteria().eq("s.id", 1L).like("c.course_name", "计算机")
				.orderByDesc("e.score");

		MarkedSql sql = this.client.xmlSqlFor(REPORT, "studentCourses", criteria);

		assertThat(sql.sql()).contains("FROM meta_student s")
				.contains("WHERE (s.id = ? AND c.course_name LIKE ?)")
				.contains("ORDER BY e.score DESC");
		assertThat(sql.values()).containsExactly(1L, "%计算机%");
	}

	@Test
	void criteriaMustMatchStatementPlaceholders() {
		// 无条件：语句没有 ${criteria} 也能正常查
		assertThat(this.client.xmlSelectList(REPORT, "allCourses", null)).hasSize(2);

		// 给了条件但语句没声明 ${criteria}：直接报错，不静默忽略
		assertThatThrownBy(() -> this.client.xmlSelectList(REPORT, "allCourses",
				new MetaCriteria().eq("course_no", "CS101")))
				.isInstanceOf(MetaSqlException.class)
				.hasMessageContaining("does not declare ${criteria}");

		// 给了排序但语句没声明 ${criteria.orderBy}：直接报错
		assertThatThrownBy(() -> this.client.xmlSelectList(REPORT, "allCourses",
				new MetaCriteria().orderByDesc("credit")))
				.isInstanceOf(MetaSqlException.class)
				.hasMessageContaining("does not declare ${criteria.orderBy}");

		// 自由列引用白名单：表达式注入被拒绝
		assertThatThrownBy(() -> this.client.xmlSqlFor(REPORT, "studentCourses",
				new MetaCriteria().eq("s.id OR 1=1", 1)))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("invalid SQL column reference");
		assertThatThrownBy(() -> this.client.xmlSqlFor(REPORT, "studentCourses",
				new MetaCriteria().like("c.course_name' --", "x")))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("invalid SQL column reference");
	}

	@Test
	void xmlDrivenStatementsAreQueryOnly() {
		// 文件里的 <update> 不可通过自定义查询调用
		assertThatThrownBy(() -> this.client.xmlSelectList(REPORT, "bumpScore", null))
				.isInstanceOf(MetaSqlException.class)
				.hasMessageContaining("only support <select>");
		// sqlFor 同样只放行 <select>
		assertThatThrownBy(() -> this.client.xmlSqlFor(REPORT, "bumpScore", null))
				.isInstanceOf(MetaSqlException.class)
				.hasMessageContaining("only support <select>");
		// 表驱动 API 保持原样：MetaMapperClient 没有把 XML 路径当表名处理，execute 拿 XML 路径只会报表不存在
		assertThatThrownBy(() -> this.client.execute(REPORT, "bumpScore", new MetaClass()))
				.isInstanceOf(MetaSqlException.class)
				.hasMessageContaining("table not found in database metadata");
		// 不存在的语句 id
		assertThatThrownBy(() -> this.client.xmlSelectList(REPORT, "nope", null))
				.isInstanceOf(MetaSqlException.class)
				.hasMessageContaining("no statement 'nope'");
		// statementIds 只列查询语句
		assertThat(this.client.xmlStatementIds(REPORT)).containsExactly("studentCourses", "courseStats",
				"courseStatsVo", "courseCount", "bestEnrollment", "allCourses");
		// VO resultType 不能走非类型化重载
		assertThatThrownBy(() -> this.client.xmlSelectList(REPORT, "courseStatsVo", null))
				.isInstanceOf(MetaSqlException.class)
				.hasMessageContaining("use selectList/selectOne/selectPage");
		// 没写 resultType 的语句不能要求 VO 类型
		assertThatThrownBy(() -> this.client.xmlSelectList(REPORT, "courseStats", null, CourseStat.class))
				.isInstanceOf(MetaSqlException.class)
				.hasMessageContaining("has no resultType");
		// 文件不存在：错误里给出找过的位置
		assertThatThrownBy(() -> this.client.xmlSelectList("report/missing.xml", "q", null))
				.isInstanceOf(MetaSqlException.class)
				.hasMessageContaining("XML file not found")
				.hasMessageContaining("searched:");
	}

	@Test
	void editingXmlTakesEffectWithoutRestart() throws IOException {
		assertThat(this.client.xmlSelectList(REPORT, "studentCourses", new MetaCriteria().eq("s.id", 1L)))
				.hasSize(2);

		// 把语句改成只查 MA201：保存即生效，不需要重启也不需要清缓存
		Path file = this.customRoot.resolve("xml").resolve(REPORT);
		String edited = REPORT_XML.replace("<where>${criteria}</where>",
				"<where>${criteria} AND c.course_no = 'MA201'</where>");
		assertThat(edited).isNotEqualTo(REPORT_XML);
		Files.writeString(file, edited, StandardCharsets.UTF_8);

		List<MetaClass> rows = this.client.xmlSelectList(REPORT, "studentCourses", new MetaCriteria().eq("s.id", 1L));
		assertThat(rows).hasSize(1);
		assertThat(rows.get(0).getString("course_no")).isEqualTo("MA201");
	}

	@Test
	void metaCustomMapperFacadeQueriesByXmlPathStatementIdAndCriteria() {
		// 门面走默认池客户端：这里把默认池绑到本测试的 client 上
		MetaMapper.install(new MetaMapperEngine("default", pool -> this.client));

		// criteria() 创建空条件构造器；也可以传 null 表示无条件
		assertThat(MetaCustomMapper.criteria()).isNotNull().satisfies(c -> assertThat(c.isEmpty()).isTrue());
		MetaCriteria student = MetaCustomMapper.criteria().eq("s.id", 1L).orderByAsc("s.id", "c.course_no");
		List<MetaClass> rows = MetaCustomMapper.selectList(REPORT, "studentCourses", student);
		assertThat(rows).hasSize(2);
		assertThat(rows.get(0).getString("student_name")).isEqualTo("张三");
		assertThat(MetaCustomMapper.selectList(REPORT, "studentCourses", null)).hasSize(4);
		assertThat(MetaCustomMapper.selectList(REPORT, "studentCourses",
				MetaCustomMapper.criteria().orderByAsc("s.id", "c.course_no"), 2L)).hasSize(2);

		// 泛型返回：VO 走类型化重载，返回调用方声明的类型
		List<CourseStat> vo = MetaCustomMapper.selectList(REPORT, "courseStatsVo", null, CourseStat.class);
		assertThat(vo).extracting(CourseStat::courseNo).containsExactly("CS101", "MA201");
		assertThat(vo.get(0).enrolled()).isEqualTo(3L);
		Page<CourseStat> voPage = MetaCustomMapper.selectPage(REPORT, "courseStatsVo", null,
				Pageable.of(0, 1), CourseStat.class);
		assertThat(voPage.total()).isEqualTo(2);
		assertThat(voPage.content()).extracting(CourseStat::courseNo).containsExactly("CS101");

		// 单行 / 计数 / 分页 / SQL 预览 / 语句清单
		assertThat(MetaCustomMapper.selectOne(REPORT, "bestEnrollment", null)).isPresent();
		assertThat(MetaCustomMapper.selectCount(REPORT, "courseCount",
				MetaCustomMapper.criteria().eq("e.student_id", 1L))).isEqualTo(2L);
		assertThat(MetaCustomMapper.selectPage(REPORT, "courseStats", null, Pageable.of(0, 1)).total())
				.isEqualTo(2);
		assertThat(MetaCustomMapper.sqlFor(REPORT, "studentCourses", student).values()).containsExactly(1L);
		assertThat(MetaCustomMapper.statementIds(REPORT)).containsExactly("studentCourses", "courseStats",
				"courseStatsVo", "courseCount", "bestEnrollment", "allCourses");
	}

	@Test
	void tableDrivenCustomStatementsStillWork() throws IOException {
		write(this.customRoot.resolve("xml/meta_student.xml"), """
				<mapper namespace="meta_student">
				    <select id="lowAmount">
				        SELECT id, name, amount FROM meta_student
				        <where>
				            <if test="maxAmount != null">AND amount &lt; #{maxAmount}</if>
				        </where>
				        ORDER BY amount
				    </select>
				</mapper>
				""");
		MetaClass params = new MetaClass();
		params.set("maxAmount", 90);

		List<MetaClass> rows = this.client.selectList("meta_student", "lowAmount", params);

		assertThat(rows).extracting(row -> row.getString("name")).containsExactly("王五", "张三");
		// 表级路径下默认语句照旧可用
		assertThat(this.client.findById("meta_student", 1L)).isPresent();
		assertThat(this.client.statementIds("meta_student")).contains("lowAmount", "findList", "save", "delete");
	}

	private static void write(Path file, String content) throws IOException {
		Files.createDirectories(file.getParent());
		Files.writeString(file, content, StandardCharsets.UTF_8);
	}
}