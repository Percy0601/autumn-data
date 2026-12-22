package xyz.wewin.autumn.data.meta.jdbc;

import java.util.List;
import java.util.Optional;

import xyz.wewin.autumn.data.common.meta.MetaClass;
import xyz.wewin.autumn.data.jdbc.page.Page;
import xyz.wewin.autumn.data.jdbc.page.Pageable;
import xyz.wewin.autumn.data.meta.jdbc.engine.MetaMapperClient;
import xyz.wewin.autumn.data.meta.jdbc.sql.MarkedSql;
import xyz.wewin.autumn.data.meta.jdbc.sql.MetaCriteria;

/**
 * XML 文件驱动的自定义查询门面：<b>不挂表</b>，第一个参数是 XML 文件路径，第二个参数是语句 id，
 * 第三个参数是{@link MetaCriteria 条件构造器}（{@code null} 或空条件表示不带条件），返回 {@link MetaClass}
 * 或调用方声明的泛型 VO。
 *
 * <p>和 {@link MetaMapper} 的表驱动 API 完全分开：{@code MetaMapper} 第一个参数永远是表名（表级语句
 * 来自该表的 auto + {@code meta-data-custom/xml/{表名}.xml}，可覆盖默认写语句），这里第一个参数永远是
 * XML 文件路径（{@code meta-data-custom/xml/} 下任意子目录、任意文件名）。</p>
 *
 * <h2>约定：自定义 XML 只承载查询类 {@code <select>}</h2>
 * <ul>
 *   <li><b>列表</b> —— {@link #selectList(String, String, MetaCriteria)} / 限行 / 类型化重载；</li>
 *   <li><b>单行</b> —— {@link #selectOne(String, String, MetaCriteria)}（自动限 1 行，SQL 里不要再写 LIMIT）；</li>
 *   <li><b>计数 / group by 单数字</b> —— {@link #selectCount(String, String, MetaCriteria)}；</li>
 *   <li><b>分页</b> —— {@link #selectPage(String, String, MetaCriteria, Pageable)}，计数自动包一层
 *       {@code SELECT COUNT(*) FROM (...)}，group by 也能直接翻页。</li>
 * </ul>
 * <p>写操作（新增 / 修改 / 删除）用框架默认的 {@code MetaMapper.save / update / delete}，
 * 文件里的 {@code <insert>}/{@code <update>}/{@code <delete>} 不会被本门面的任何方法执行，
 * 也不会出现在 {@link #statementIds(String)} 里。</p>
 *
 * <h2>条件：用 {@link MetaCriteria}，不是 MetaClass</h2>
 * <p>自定义 SQL 不挂表，条件列直接写手写 SQL 里的列或别名限定列（{@code column} / {@code alias.column}），
 * 支持 {@code eq/ne/gt/ge/lt/le/like/likeLeft/likeRight/notLike/in/notIn/between/notBetween/isNull/isNotNull}
 * 与 {@code and(..)/or(..)/not(..)} 任意嵌套分组，以及 {@code orderByAsc/orderByDesc/orderBy}：
 * 值全部进 {@code ?} 绑定槽，列引用先过标识符白名单再拼 SQL。用 {@link #criteria()} 或
 * {@code new MetaCriteria()} 构造。</p>
 *
 * <p>XML 里用两个框架片段占位符接收条件（写法与 MyBatis 的 {@code ${}} 一致）：</p>
 * <ul>
 *   <li>{@code ${criteria}} —— WHERE 条件片段：有条件的语句<b>必须</b>声明它，建议放在 {@code <where>} 里，
 *       展开为 {@code " AND (条件)"}，{@code <where>} 会剥掉首部的 AND 并补 {@code WHERE}；
 *       放在已有 {@code WHERE ...} 之后时正好接上 {@code AND (...)}；条件为空时展开为空串。
 *       语句没声明而调用时给了条件会直接报错，不会静默忽略条件；</li>
 *   <li>{@code ${criteria.orderBy}} —— 排序片段：展开为 {@code " ORDER BY 列 ASC, 列 DESC"}（不含排序时为空串）。
 *       语句里用 {@code ${criteria.orderBy}} 替换固定 ORDER BY 即可让排序由 criteria 决定；给了排序但语句
 *       没声明会直接报错。</li>
 * </ul>
 *
 * <pre>{@code
 * <!-- meta-data-custom/xml/report/student_report.xml -->
 * <select id="studentCourses">
 *     SELECT s.id AS student_id, s.name AS student_name, c.course_no, c.course_name, e.score
 *     FROM meta_student s
 *     JOIN meta_enrollment e ON e.student_id = s.id
 *     JOIN meta_course_offering o ON o.id = e.offering_id
 *     JOIN meta_course c ON c.id = o.course_id
 *     <where>${criteria}</where>
 *     ${criteria.orderBy}
 * </select>
 * }</pre>
 *
 * <h2>XML 文件路径</h2>
 * <ol>
 *   <li>{@code classpath:} 前缀：按自定义链的 {@code classpath:{根}/xml/} 找，也接受
 *       {@code classpath:meta-data-custom/xml/...} 这种从自定义根写起的完整资源路径；</li>
 *   <li>绝对路径，或相对工作目录已存在的文件：直接读那个文件；</li>
 *   <li>相对路径（如 {@code report/student_report.xml}）：依次在自定义链的 {@code {根}/xml/}、
 *       {@code {根}/} 下找，最后找 classpath 的 {@code {根}/xml/} 前缀。</li>
 * </ol>
 * <p>路径必须以 {@code .xml} 结尾、不得含 {@code ..}。文件按「修改时间 + 长度」判活：
 * 改文件、先无后有、删掉再加回来都<b>不需要重启</b>，下一次调用自动用新内容。</p>
 *
 * <h2>返回类型（泛型）</h2>
 * <ul>
 *   <li>语句不写 {@code resultType}：返回按结果集列动态构造的 {@link MetaClass}（每列一个属性，
 *       带 JDBC 类型，行名 = 语句 id，metaType = DTO）；声明了 {@code <resultMap>} 时只映射点名的列
 *       （列别名 → 属性名）。非类型化方法与 {@code MetaClass.class} 都走这条；</li>
 *   <li>语句写 {@code resultType="全称"}：MetaClass 定义全称 → 该定义驱动的 {@link MetaClass}；
 *       Java VO 类全称（普通类或 record）→ 必须用类型化重载（{@code selectList(..., XxxVo.class)} /
 *       {@code selectOne(..., XxxVo.class)} / {@code selectPage(..., pageable, XxxVo.class)}），
 *       按列标签 → 字段 / setter / record 组件名映射（下划线 / 驼峰不敏感）。</li>
 * </ul>
 *
 * <h2>示例</h2>
 * <pre>{@code
 * // 1) 列表 + 灵活条件（like / in / notIn / or / not 分组）+ 排序，返回动态 MetaClass
 * MetaCriteria criteria = MetaCustomMapper.criteria()
 *         .like("c.course_name", "数据")
 *         .and(w -> w.ge("e.score", 85).or().isNotNull("e.score"))
 *         .not(w -> w.in("c.course_no", "CS101"))
 *         .orderByDesc("e.score");
 * List<MetaClass> courses = MetaCustomMapper.selectList("report/student_report.xml", "studentCourses", criteria);
 * Optional<MetaClass> first = MetaCustomMapper.selectOne("report/student_report.xml", "bestEnrollment",
 *         MetaCustomMapper.criteria().eq("c.course_no", "MA201"));
 * long count = MetaCustomMapper.selectCount("report/student_report.xml", "courseCount",
 *         MetaCustomMapper.criteria().eq("e.student_id", 1L));
 * Page<MetaClass> stats = MetaCustomMapper.selectPage("report/student_report.xml", "courseStats",
 *         MetaCustomMapper.criteria().like("c.course_name", "数学"), Pageable.of(0, 2));
 *
 * // 2) resultType 声明为 Java VO：类型化重载，返回 VO 列表 / 分页
 * List<CourseStat> vo = MetaCustomMapper.selectList("report/student_report.xml", "courseStatsVo", null,
 *         CourseStat.class);
 * Page<CourseStat> voPage = MetaCustomMapper.selectPage("report/student_report.xml", "courseStatsVo", null,
 *         Pageable.of(0, 2), CourseStat.class);
 *
 * // 3) 只看渲染后的 SQL 与绑定值；列文件里可调用的查询语句 id
 * MarkedSql sql = MetaCustomMapper.sqlFor("report/student_report.xml", "studentCourses", criteria);
 * List<String> ids = MetaCustomMapper.statementIds("report/student_report.xml");
 * }</pre>
 *
 * <p>默认池直接用静态方法；多数据源 / 业务命名空间用 {@link MetaMapper#of(String)} 或
 * {@link MetaMapper#of(String, String)} 拿到的 {@link MetaMapperClient} 上同名 {@code xml*} 方法
 * （{@code xmlSelectList / xmlSelectOne / xmlSelectCount / xmlSelectPage / xmlSqlFor / xmlStatementIds}）。
 * 自定义查询文件与表结构无关，语句只按文件路径寻址，不随命名空间/表刷新而失效。</p>
 */
public final class MetaCustomMapper {

	private MetaCustomMapper() {
	}

	/** 默认池客户端（{@code MetaMapper.install(...)} 安装的引擎）。 */
	private static MetaMapperClient client() {
		return MetaMapper.defaultClient();
	}

	/** 新建条件构造器：等价于 {@code new MetaCriteria()}，链式追加 eq / like / in / notIn / and / or / not / orderBy 等。 */
	public static MetaCriteria criteria() {
		return new MetaCriteria();
	}

	// ------------------------------------------------------------------
	// 查询：第一个参数 XML 文件路径，第二个参数语句 id，第三个参数 MetaCriteria 条件（可为 null）
	// ------------------------------------------------------------------

	/** 只抽取不执行：看看这条语句配这份条件拼成了什么 SQL、绑了哪几个值。 */
	public static MarkedSql sqlFor(String xmlPath, String statementId, MetaCriteria criteria) {
		return client().xmlSqlFor(xmlPath, statementId, criteria);
	}

	/** 列表查询，返回动态 {@link MetaClass}（语句不写 resultType 时）或 resultType 声明的 MetaClass 定义。 */
	public static List<MetaClass> selectList(String xmlPath, String statementId, MetaCriteria criteria) {
		return client().xmlSelectList(xmlPath, statementId, criteria);
	}

	/** 列表查询，限行（只跑一条 SELECT，不 count），返回动态 {@link MetaClass}。 */
	public static List<MetaClass> selectList(String xmlPath, String statementId, MetaCriteria criteria, long limit) {
		return client().xmlSelectList(xmlPath, statementId, criteria, limit);
	}

	/** 类型化列表：语句 {@code resultType} 为 Java VO 类 / MetaClass 定义时用，返回调用方声明的泛型。 */
	public static <T> List<T> selectList(String xmlPath, String statementId, MetaCriteria criteria, Class<T> type) {
		return client().xmlSelectList(xmlPath, statementId, criteria, type);
	}

	/** 限行 + 类型化列表（只跑一条 SELECT，不 count）。 */
	public static <T> List<T> selectList(String xmlPath, String statementId, MetaCriteria criteria, long limit,
			Class<T> type) {
		return client().xmlSelectList(xmlPath, statementId, criteria, limit, type);
	}

	/** 单行查询（自动限 1 行，SQL 里不要再写 LIMIT）：没命中返回空。 */
	public static Optional<MetaClass> selectOne(String xmlPath, String statementId, MetaCriteria criteria) {
		return client().xmlSelectOne(xmlPath, statementId, criteria);
	}

	/** 类型化单行：resultType 声明为 Java VO 或 MetaClass 定义时用。 */
	public static <T> Optional<T> selectOne(String xmlPath, String statementId, MetaCriteria criteria, Class<T> type) {
		return client().xmlSelectOne(xmlPath, statementId, criteria, type);
	}

	/** 执行返回单个数字的 {@code <select>}（{@code COUNT(*)}、group by 计数、SUM 等）。 */
	public static long selectCount(String xmlPath, String statementId, MetaCriteria criteria) {
		return client().xmlSelectCount(xmlPath, statementId, criteria);
	}

	/** 分页查询：内容用语句本身，计数自动包一层 {@code SELECT COUNT(*) FROM (...)}，group by 也能直接翻页。 */
	public static Page<MetaClass> selectPage(String xmlPath, String statementId, MetaCriteria criteria,
			Pageable pageable) {
		return client().xmlSelectPage(xmlPath, statementId, criteria, pageable);
	}

	/** 类型化分页：resultType 声明为 Java VO 或 MetaClass 定义时用。 */
	public static <T> Page<T> selectPage(String xmlPath, String statementId, MetaCriteria criteria, Pageable pageable,
			Class<T> type) {
		return client().xmlSelectPage(xmlPath, statementId, criteria, pageable, type);
	}

	/** 该 XML 文件里可调用的查询语句 id（只列 {@code <select>}，文件找不到时报错并列出找过的位置）。 */
	public static List<String> statementIds(String xmlPath) {
		return client().xmlStatementIds(xmlPath);
	}
}