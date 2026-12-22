package xyz.wewin.autumn.data.meta.jdbc;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import javax.sql.DataSource;

import xyz.wewin.autumn.data.common.meta.MetaClass;
import xyz.wewin.autumn.data.jdbc.page.Page;
import xyz.wewin.autumn.data.jdbc.page.Pageable;
import xyz.wewin.autumn.data.meta.jdbc.engine.MetaMapperClient;
import xyz.wewin.autumn.data.meta.jdbc.engine.MetaMapperEngine;
import xyz.wewin.autumn.data.meta.jdbc.engine.MetaMapperOptions;
import xyz.wewin.autumn.data.meta.jdbc.sql.MarkedSql;
import xyz.wewin.autumn.data.meta.jdbc.sql.MetaCriteria;
import xyz.wewin.autumn.data.meta.jdbc.sql.MetaSqlFileStore;
import xyz.wewin.autumn.data.meta.jdbc.sql.MetaSqlGenerator;

/**
 * 动态表 CRUD 的静态门面，读写的操作对象一律是 {@link MetaClass}。
 *
 * <p><b>默认语句与自定义语句的唯一来源是 XML 语句文件</b>（结构化条件查询另走 {@link MetaCriteria}
 * 构造器，同样编译成参数化 SQL）。一张表两份文件，两个根目录结构同构：框架生成的默认语句在
 * {@code meta-data/xml/{表名}.xml}（业务命名空间 {@code meta-data/xml/{命名空间}-default/{表名}.xml}），
 * 使用方手写语句在 {@code meta-data-custom/xml/{表名}.xml}（业务命名空间
 * {@code meta-data-custom/xml/{命名空间}-default/{表名}.xml}）；
 * 路径里没有数据源，读写池共用同一份语句。
 * 语法与 MyBatis 一致
 * （{@code #{}} 绑定、{@code ${}} 标识符、{@code <if>/<where>/<trim>/<foreach>/<choose>}、
 * {@code <sql>/<include>}、{@code <resultMap>}）。框架在生成的 xml 文件里按表结构生成七条默认语句：</p>
 *
 * <pre>
 * findList / findPage / findOne / findById / save / update / delete
 * </pre>
 *
 * <p>自定义文件（{@code meta-data-custom}）归使用方所有，框架只读；表结构变化时框架<b>整份重写生成的 xml 文件</b>，
 * 自定义文件一个字不改。同 id 时自定义覆盖 auto，因此想换语义就在 {@code meta-data-custom/xml} 里写一条同名语句。
 * 文件读过后进有界缓存，磁盘文件按「修改时间 + 长度」自动重读，classpath 内资源只读一次。</p>
 *
 * <p><b>查询条件有两种写法</b>：简单的等值条件传一个 {@link MetaClass}，赋了值的列才进 WHERE；
 * 比较、模糊、IN、区间、判空、and/or/not 分组与排序用条件构造器 {@link MetaCriteria}
 * （MyBatis-Plus {@code Wrapper} 风格的链式 API，编译成只含标识符与 {@code ?} 的参数化 SELECT，
 * 与默认语句共用列类型收口、执行计划缓存与分页计数）；更复杂的联表 / 函数 / 子查询仍写在
 * {@code meta-data-custom/xml} 的自定义语句里，用 {@code selectList/selectOne/selectCount/selectPage/execute} 按 id 调用。</p>
 *
 * <p><b>不挂表的自定义查询</b>用 {@link MetaCustomMapper}：第一个参数是 XML 文件路径
 * （{@code meta-data-custom/xml/} 下任意位置，如 {@code report/student_report.xml}、绝对路径或 {@code classpath:} 前缀），
 * 第二个参数是语句 id，第三个参数是 {@link MetaCriteria} 条件（{@code null} 表示无条件；XML 里用
 * {@code ${criteria}} / {@code ${criteria.orderBy}} 接收，列写 SQL 里的 {@code column} 或 {@code alias.column}），
 * 返回值可以是 {@link MetaClass} 或调用方声明的 VO 泛型；它只支持查询类 {@code <select>}，
 * 写操作仍走本类的 {@code save/update/delete}。</p>
 *
 * <p><b>门面只留常用路径</b>：读只有 {@code findById/findOne/findList/findPage} 四条，
 * 总数就是 {@code findPage(...).total()}、存在性就是 {@code findOne(...).isPresent()}，
 * 不再提供 {@code count/exists/findByKey} 这类换个写法的同义方法；限行/计数走分页或命名语句。
 * 分级清缓存、重载、实体类诊断这些运维入口收敛到 {@link #defaultClient()}，静态门面只留
 * {@link #refresh(String)} 与 {@link #cacheStats()}。</p>
 *
 * <p><b>写哪几列 = 实体的变更集</b>：默认 {@code save}/{@code update} 用框架内置谓词
 * {@code changed('col')}（{@link MetaClass#isChanged(String)}），因此「显式置 NULL」和
 * 「这一列没动」是两件事，读出来的行改过的列才进 UPDATE。</p>
 *
 * <p>进出都是 {@link MetaClass}：每行一份属性列表，属性上带 Java / JDBC 类型、主键与自增信息，
 * {@code getProperties()} 保留列类型描述；没有运行期代码生成，Native Image 下同样可跑。</p>
 *
 * <pre>{@code
 * MetaMapper.install(dataSource);                               // 单数据源：一行装配，无需池名
 * // 多数据源退路：MetaMapper.install(MetaMapperEngine.forDataSource("primary", dataSource));
 *
 * MetaClass order = MetaMapper.defaultClient().newEntity("form_order");
 * order.set("order_no", "A001");
 * order.set("amount", new BigDecimal("12.50"));
 * MetaMapper.save(order);                                   // 自增主键回填到 order 上
 *
 * MetaClass query = new MetaClass();
 * query.set("status", 1);
 * List<MetaClass> rows = MetaMapper.findList("form_order", query);
 * Page<MetaClass> page = MetaMapper.findPage("form_order", query, Pageable.of(0, 20));
 *
 * MetaMapper.delete(order);                                 // 执行 XML 里的 delete 语句
 * MetaMapper.of("read-pool", "erp").findById("form_order", 1L);   // 池决定连接，命名空间决定语句文件
 * }</pre>
 *
 * <p>默认池直接用静态方法；多数据源 / 业务划分用 {@link #of(String, String)} 把「哪个库、哪个命名空间」
 * 固定在调用边界上，不塞进 {@code ThreadLocal}。静态字段只有一个 {@code volatile} 引擎引用，
 * 不缓存表结构、不持有连接，因此可被容器安全替换。</p>
 */
public final class MetaMapper {

	/** 默认命名空间：生成语句落在 {@code {根}/xml/{表名}.xml}（扁平根）。 */
	public static final String DEFAULT_NAMESPACE = MetaSqlFileStore.DEFAULT_NAMESPACE;

	/** 框架自动生成的七条默认语句 id。 */
	public static final List<String> DEFAULT_STATEMENT_IDS = MetaSqlGenerator.DEFAULT_IDS;

	private static volatile MetaMapperEngine engine;

	private MetaMapper() {
	}

	/** 安装引擎；容器启动/测试初始化时调用，重复安装会替换旧引擎。 */
	public static synchronized void install(MetaMapperEngine metaMapperEngine) {
		engine = Objects.requireNonNull(metaMapperEngine, "metaMapperEngine");
	}

	/**
	 * 单数据源一行安装（主路径）：不必起池名、不读注册表，静态方法直接走这一个库。
	 * 等价于 {@code install(MetaMapperEngine.of(dataSource))}；需要自定义策略用带 options 的重载。
	 */
	public static void install(DataSource dataSource) {
		install(MetaMapperEngine.of(dataSource));
	}

	public static void install(DataSource dataSource, MetaMapperOptions options) {
		install(MetaMapperEngine.of(dataSource, options));
	}

	/** 当前引擎；未安装时 fail-fast。 */
	public static MetaMapperEngine engine() {
		MetaMapperEngine current = engine;
		if (current == null) {
			throw new IllegalStateException("MetaMapper is not installed; call MetaMapper.install(...) first");
		}
		return current;
	}

	/** 指定数据源池的绑定客户端（默认命名空间）。 */
	public static MetaMapperClient of(String poolName) {
		return engine().client(poolName);
	}

	/** 指定「数据源池 + 命名空间」的绑定客户端：池决定连接，命名空间决定语句文件。 */
	public static MetaMapperClient of(String poolName, String namespace) {
		return engine().client(poolName, namespace);
	}

	/** 默认池客户端。 */
	public static MetaMapperClient defaultClient() {
		return engine().defaultClient();
	}

	/** 当前表结构对应的实体类型：统一为 {@link MetaClass}，列类型信息在属性列表上。 */
	public static Class<? extends MetaClass> entityType(String tableName) {
		return defaultClient().entityType(tableName);
	}

	// ------------------------------------------------------------------
	// 查询（默认池）
	// ------------------------------------------------------------------

	public static Optional<MetaClass> findById(String tableName, Object id) {
		return defaultClient().findById(tableName, id);
	}

	/** 条件来自参数实体：赋了值的列按 XML 里的 {@code <if>} 进 WHERE，传 {@code null} 表示无条件。 */
	public static Optional<MetaClass> findOne(String tableName, MetaClass params) {
		return defaultClient().findOne(tableName, params);
	}

	public static List<MetaClass> findList(String tableName, MetaClass params) {
		return defaultClient().findList(tableName, params);
	}

	/** 分页：{@code page.total()} 就是满足条件的总行数，也是取总数的唯一入口。 */
	public static Page<MetaClass> findPage(String tableName, MetaClass params, Pageable pageable) {
		return defaultClient().findPage(tableName, params, pageable);
	}

	// ------------------------------------------------------------------
	// 条件构造器查询（默认池）：MyBatis-Plus Wrapper 风格
	// ------------------------------------------------------------------

	/** 条件构造器单行：按条件取第一行（默认主键序）；无命中返回空。 */
	public static Optional<MetaClass> findOne(String tableName, MetaCriteria criteria) {
		return defaultClient().findOne(tableName, criteria);
	}

	public static List<MetaClass> findList(String tableName, MetaCriteria criteria) {
		return defaultClient().findList(tableName, criteria);
	}

	/** 条件构造器限行列表：只跑一条 SELECT，不算总数。 */
	public static List<MetaClass> findList(String tableName, MetaCriteria criteria, long limit) {
		return defaultClient().findList(tableName, criteria, limit);
	}

	/** 条件构造器分页：{@code page.total()} 就是满足条件的总行数。 */
	public static Page<MetaClass> findPage(String tableName, MetaCriteria criteria, Pageable pageable) {
		return defaultClient().findPage(tableName, criteria, pageable);
	}

	/** 只抽取不执行：查看条件构造器拼成了什么 SQL、绑了哪几个值。 */
	public static MarkedSql sqlFor(String tableName, MetaCriteria criteria) {
		return defaultClient().sqlFor(tableName, criteria);
	}

	// ------------------------------------------------------------------
	// 保存 / 更新 / 删除（默认池）
	// ------------------------------------------------------------------

	/** 新增：写实体上赋过值的列，自增主键回填到实体上。 */
	public static MetaClass save(MetaClass entity) {
		return defaultClient().save(entity);
	}

	/** 批量新增：赋值的列一致时走 JDBC batch，否则逐条 {@link #save(MetaClass)}。 */
	public static List<MetaClass> saveAll(List<MetaClass> entities) {
		return defaultClient().saveAll(entities);
	}

	/** 部分更新：只写实体上改过的列，WHERE 用实体上的主键。 */
	public static int update(MetaClass entity) {
		return defaultClient().update(entity);
	}

	/** 删除：执行 XML 里的 {@code delete} 语句（有逻辑删除列时默认是逻辑删除，否则物理删除）。 */
	public static int delete(MetaClass entity) {
		return defaultClient().delete(entity);
	}

	// ------------------------------------------------------------------
	// 自定义语句：同一份 XML 里按 id 调用（默认池，表驱动）
	// 不挂表的 XML 文件驱动自定义查询见 {@link MetaCustomMapper}
	// ------------------------------------------------------------------

	/** 只抽取不执行：看看这条命名语句拼成了什么、绑了哪几个值。 */
	public static MarkedSql sqlFor(String tableName, String statementId, MetaClass params) {
		return defaultClient().sqlFor(tableName, statementId, params);
	}

	public static List<MetaClass> selectList(String tableName, String statementId, MetaClass params) {
		return defaultClient().selectList(tableName, statementId, params);
	}

	/**
	 * 类型化列表：语句 {@code resultType} 必须是全称（MetaClass 或 Java 类），
	 * 解析规则与 {@link MetaMapperClient} 一致。
	 */
	public static <T> List<T> selectList(String tableName, String statementId, MetaClass params, Class<T> type) {
		return defaultClient().selectList(tableName, statementId, params, type);
	}

	public static Optional<MetaClass> selectOne(String tableName, String statementId, MetaClass params) {
		return defaultClient().selectOne(tableName, statementId, params);
	}

	/** 类型化单行：{@code resultType} 决定返回的是 MetaClass 还是 Java 实例。 */
	public static <T> Optional<T> selectOne(String tableName, String statementId, MetaClass params, Class<T> type) {
		return defaultClient().selectOne(tableName, statementId, params, type);
	}

	/** 执行返回单个数字的 {@code <select>}（{@code COUNT(*)} 之类）。 */
	public static long selectCount(String tableName, String statementId, MetaClass params) {
		return defaultClient().selectCount(tableName, statementId, params);
	}

	/** 按命名语句分页：内容用语句本身，计数自动包一层子查询。 */
	public static Page<MetaClass> selectPage(String tableName, String statementId, MetaClass params,
			Pageable pageable) {
		return defaultClient().selectPage(tableName, statementId, params, pageable);
	}

	/** 类型化分页：{@code resultType} 的解析规则同 {@link #selectList(String, String, MetaClass, Class)}。 */
	public static <T> Page<T> selectPage(String tableName, String statementId, MetaClass params, Pageable pageable,
			Class<T> type) {
		return defaultClient().selectPage(tableName, statementId, params, pageable, type);
	}

	/** 执行 {@code <insert>}/{@code <update>}/{@code <delete>} 语句，返回影响行数。 */
	public static int execute(String tableName, String statementId, MetaClass params) {
		return defaultClient().execute(tableName, statementId, params);
	}

	/** 该表全部可见的语句 id：七条默认 + 文件里的自定义。 */
	public static List<String> statementIds(String tableName) {
		return defaultClient().statementIds(tableName);
	}

	/** 显式生成 / 更新该表的 XML 文件并返回其位置（想立刻看到文件时用；首次访问也会自动做）。 */
	public static String ensureStatementFile(String tableName) {
		return defaultClient().ensureStatementFile(tableName);
	}

	// ------------------------------------------------------------------
	// 缓存：日常刷新 / 诊断（默认池）；分级清理与重载走 defaultClient()
	// ------------------------------------------------------------------

	/** 表结构变化后的标准入口：清默认池的元数据快照、实体类、语句与计划缓存，下次访问自动重建。 */
	public static void refresh(String tableName) {
		defaultClient().refresh(tableName);
	}

	/** 默认池里已有快照的表全部重读一遍。 */
	public static void refreshAll() {
		defaultClient().refreshAll();
	}

	/** 默认池各级缓存的条目数与上限。 */
	public static Map<String, Object> cacheStats() {
		return defaultClient().cacheStats();
	}
}
