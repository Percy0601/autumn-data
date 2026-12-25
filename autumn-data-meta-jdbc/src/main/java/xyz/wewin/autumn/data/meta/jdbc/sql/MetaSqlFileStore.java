package xyz.wewin.autumn.data.meta.jdbc.sql;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

import xyz.wewin.autumn.data.common.dialect.DefaultDialect;
import xyz.wewin.autumn.data.common.mapper.MapperDefinition.StatementDefinition;
import xyz.wewin.autumn.data.common.mapper.MapperDefinition.StatementType;
import xyz.wewin.autumn.data.common.mapper.MapperXmlParser;
import xyz.wewin.autumn.data.meta.jdbc.MetaSqlException;
import xyz.wewin.autumn.data.meta.jdbc.metadata.MetaTable;
import xyz.wewin.autumn.data.meta.jdbc.support.MetaCache;
import xyz.wewin.autumn.data.meta.jdbc.support.MetaCaches;
import xyz.wewin.autumn.data.meta.jdbc.support.MetaDirectories;

/**
 * <b>唯一的语句库</b>：每张表两份 XML，分别由框架和使用方所有，两个根目录结构同构。
 *
 * <pre>{@code
 * meta-data/xml/{表名}.xml                               系统生成，表结构变化整份重写（运行时自动生成）
 * meta-data/xml/{命名空间}-default/{表名}.xml            同上，业务命名空间套 {命名空间}-default 一层
 * meta-data-custom/xml/{表名}.xml                        使用方手写，框架只读不写
 * meta-data-custom/xml/{命名空间}-default/{表名}.xml     同上，业务命名空间
 * }</pre>
 *
 * <p>默认命名空间的路径是扁平的：{@code {生成根}/xml/...} 与 {@code {自定义根}/xml/...}。
 * 路径里<b>没有数据源</b>：数据源只是连接（读写池、主从池），同一套库的结构一致，语句按
 * 「命名空间 + 表」寻址；读池和写池因此共用同一份解析结果，不会各解析一遍。</p>
 *
 * <p>两份文件用同一套 MyBatis 语法（{@code autumn-data-common} 的 XML AST）：
 * {@code #{}} 绑定、{@code ${}} 标识符、{@code <if>/<where>/<trim>/<foreach>/<choose>}、
 * {@code <sql>/<include>}、{@code <resultMap>}，另有内置谓词 {@code changed('col')}。</p>
 *
 * <h2>职责边界</h2>
 * <ul>
 *   <li><b>auto 文件</b>（生成根 {@code meta-data}）：七条默认语句（findList / findPage / findOne / findById / save / update / delete）。
 *       文件头的 {@code AUTUMN-DATA GENERATED fingerprint=...} 注释记着结构指纹；指纹变了整份重写，
 *       没有生成块、不做局部合并——使用方不该改这个文件。</li>
 *   <li><b>自定义文件</b>（自定义根 {@code meta-data-custom}）：使用方的自定义语句。框架<b>只读、绝不创建也不覆盖</b>；磁盘或 classpath
 *       （{@code classpath:meta-data-custom/xml/{表名}.xml}、{@code classpath:meta-data-custom/xml/{命名空间}-default/{表名}.xml}）
 *       有一份就解析一份。同 id 时自定义文件覆盖 auto，因此可以覆盖任意一条默认语句来换语义（含 delete 的逻辑/物理删除）。</li>
 * </ul>
 *
 * <h2>生成 / 落盘时机</h2>
 * <ul>
 *   <li>生成根磁盘可写且 {@code generateFiles=true}：auto 文件不存在或指纹过期时整份写回；自定义文件只读。</li>
 *   <li>只读 classpath 或纯内存模式（{@code generateFiles=false}）：auto 文件不落盘，改写后的内容只在内存
 *       使用，默认语句照样可用；classpath 里的自定义文件保持只读。</li>
 * </ul>
 *
 * <h2>缓存</h2>
 * auto 与自定义文件各一级有界 LRU，按「修改时间 + 长度」自动重读（classpath 不可变，读一次即固定），
 * auto 额外按结构指纹判活。构造时不扫目录、不读文件，全部懒加载。
 */
public final class MetaSqlFileStore {

	private static final Logger LOG = Logger.getLogger(MetaSqlFileStore.class.getName());

	/** 默认命名空间。 */
	public static final String DEFAULT_NAMESPACE = "default";

	/** 文件系统根目录的系统属性名；{@code null}/空白表示只读 classpath。 */
	public static final String ROOT_PROPERTY = "autumn.data.meta.sql.root";

	private final MetaDirectories directories;

	private final ClassLoader classLoader;

	private final MetaSqlGenerator generator;

	private final boolean generateFiles;

	/** 框架生成的 auto 文件缓存（含七条默认语句）。 */
	private final MetaCache<String, SqlFile> autoFiles;

	/** 使用方手写的自定义文件缓存。 */
	private final MetaCache<String, SqlFile> customFiles;

	/** XML 文件驱动的自定义查询缓存：按文件实际位置寻址，不挂表。 */
	private final MetaCache<String, SqlFile> xmlFiles;

	/** 结构指纹 → 七条默认语句（避免每次访问都重新解析生成模板）。 */
	private final MetaCache<String, Map<String, SqlTemplate>> defaults;

	// ------------------------------------------------------------------
	// 构造
	// ------------------------------------------------------------------

	/** 只读 classpath；不生成文件（诊断、纯读取场景）。 */
	public MetaSqlFileStore(Path rootDirectory) {
		this(rootDirectory == null ? MetaDirectories.classpathOnly() : MetaDirectories.of(rootDirectory.toString()),
				defaultClassLoader(), MetaCache.DEFAULT_MAXIMUM_SIZE, new MetaSqlGenerator(new DefaultDialect()),
				false);
	}

	public MetaSqlFileStore(Path rootDirectory, ClassLoader classLoader, int maximumSize) {
		this(rootDirectory == null ? MetaDirectories.classpathOnly() : MetaDirectories.of(rootDirectory.toString()),
				classLoader, maximumSize, new MetaSqlGenerator(new DefaultDialect()), false);
	}

	/**
	 * @param directories   读链（{@code null} 表示只读 classpath）；读按根链取第一个命中，写落第一个可写根
	 * @param classLoader   读 classpath 用；{@code null} 时取线程上下文加载器
	 * @param maximumSize   各级缓存上限
	 * @param generator     默认语句生成器（决定方言引号）
	 * @param generateFiles 是否把生成的 auto 文件写回磁盘
	 */
	public MetaSqlFileStore(MetaDirectories directories, ClassLoader classLoader, int maximumSize,
			MetaSqlGenerator generator, boolean generateFiles) {
		if (generator == null) {
			throw new IllegalArgumentException("generator must not be null");
		}
		this.directories = directories == null ? MetaDirectories.classpathOnly() : directories;
		this.classLoader = classLoader == null ? defaultClassLoader() : classLoader;
		this.generator = generator;
		this.generateFiles = generateFiles;
		this.autoFiles = MetaCaches.lru(maximumSize);
		this.customFiles = MetaCaches.lru(maximumSize);
		this.xmlFiles = MetaCaches.lru(maximumSize);
		this.defaults = MetaCaches.lru(maximumSize);
	}

	/** 只读 classpath；文件系统根取系统属性 {@value #ROOT_PROPERTY}。 */
	public static MetaSqlFileStore classpath() {
		return classpath(defaultClassLoader(), new MetaSqlGenerator(new DefaultDialect()));
	}

	public static MetaSqlFileStore classpath(ClassLoader classLoader, MetaSqlGenerator generator) {
		String root = System.getProperty(ROOT_PROPERTY);
		MetaDirectories dirs = root == null || root.isBlank() ? MetaDirectories.classpathOnly()
				: MetaDirectories.of(root.trim());
		return new MetaSqlFileStore(dirs, classLoader, MetaCache.DEFAULT_MAXIMUM_SIZE, generator, false);
	}

	/** 默认语句生成器（客户端用它给 {@code ${table}} 填方言引号后的表名）。 */
	public MetaSqlGenerator generator() {
		return this.generator;
	}

	// ------------------------------------------------------------------
	// 主入口：带表结构，保证七条默认语句一定可用
	// ------------------------------------------------------------------

	/**
	 * 该 (命名空间, 表) 下的全部语句：自定义手写语句 + auto 默认语句。
	 *
	 * <p>传入 {@link MetaTable} 才会触发生成/落盘与默认语句兜底；返回的是解析后的
	 * {@link SqlTemplate}（AST + 解释器），不可修改。自定义同 id 覆盖 auto。</p>
	 */
	public Map<String, SqlTemplate> statements(String namespace, MetaTable table) {
		if (table == null) {
			throw new IllegalArgumentException("table must not be null");
		}
		return statements(namespace, table.name(), table);
	}

	/** 取一条语句；两边都没有返回 {@code null}。 */
	public SqlTemplate statement(String namespace, MetaTable table, String statementId) {
		return statements(namespace, table).get(requireId(statementId));
	}

	/** 该表可用的语句 id（诊断用）。 */
	public List<String> statementIds(String namespace, MetaTable table) {
		return List.copyOf(statements(namespace, table).keySet());
	}

	/** 缺失时给出「两份文件在哪、有哪些 id」的清晰错误。 */
	public SqlTemplate requireStatement(String namespace, MetaTable table, String statementId) {
		Map<String, SqlTemplate> all = statements(namespace, table);
		SqlTemplate found = all.get(requireId(statementId));
		if (found == null) {
			throw new MetaSqlException("no statement '" + statementId + "' for table '" + table.name() + "' under "
					+ namespace + " (" + location(namespace, table.name()) + "); available: " + all.keySet());
		}
		return found;
	}

	/** 幂等地确保该表的 auto 文件已按当前结构生成（首次访问也会自动做）。 */
	public String ensure(String namespace, MetaTable table) {
		statements(namespace, table);
		SqlFile cached = this.autoFiles.getIfPresent(key(namespace, table.name()));
		return cached == null ? describeAuto(namespace, table.name()) : cached.location();
	}

	// ------------------------------------------------------------------
	// XML 文件驱动的自定义查询：按「XML 文件路径 + 语句 id」寻址，不挂表
	// ------------------------------------------------------------------

	/**
	 * 自定义查询 XML 文件里的全部语句（不挂表、不生成、不补默认）。
	 *
	 * <p>路径解析顺序（文件按<b>修改时间 + 长度</b>自动重读：改文件、先无后有、删掉再加回来都生效，不需要重启）：</p>
	 * <ol>
	 *   <li>{@code classpath:} 前缀：先按自定义链的 {@code classpath:{根}/xml/} 前缀找，再按自定义根写起的完整资源路径找；</li>
	 *   <li>绝对路径，或相对工作目录已存在的文件路径：直接读那个文件；</li>
	 *   <li>相对路径：依次在自定义链的 {@code {根}/xml/}、{@code {根}/} 下找，最后找 classpath 的 {@code {根}/xml/} 前缀。</li>
	 * </ol>
	 *
	 * @param xmlPath XML 文件路径，必须以 {@code .xml} 结尾（或带 {@code classpath:} 前缀），不得含 {@code ..}
	 * @throws MetaSqlException 路径非法或文件找不到（错误里列出找过的位置）
	 */
	public Map<String, SqlTemplate> customQueryStatements(String xmlPath) {
		XmlTarget target = locateXml(xmlPath);
		String key = target.location();
		SqlFile cached = this.xmlFiles.getIfPresent(key);
		if (cached != null && !cached.stale()) {
			return cached.statements();
		}
		this.xmlFiles.invalidate(key);
		SqlFile loaded = this.xmlFiles.get(key, ignored -> loadXmlFile(target));
		return loaded == null ? Map.of() : loaded.statements();
	}

	/** 自定义查询 XML 文件里可调用的语句 id（只列 {@code <select>}，自动生成不是自定义查询的职责）。 */
	public List<String> customQueryStatementIds(String xmlPath) {
		List<String> ids = new ArrayList<>();
		for (Map.Entry<String, SqlTemplate> entry : customQueryStatements(xmlPath).entrySet()) {
			if (entry.getValue().type() == StatementType.SELECT) {
				ids.add(entry.getKey());
			}
		}
		return List.copyOf(ids);
	}

	/**
	 * 取一条自定义查询语句。自定义 XML 只承载查询：{@code <select>} 的查询、count、group by、
	 * 分页（计数自动包一层子查询）都走它；{@code <insert>}/{@code <update>}/{@code <delete>} 不放行，
	 * 写操作由默认的 save / update / delete 负责。
	 */
	public SqlTemplate requireCustomQuery(String xmlPath, String statementId) {
		Map<String, SqlTemplate> all = customQueryStatements(xmlPath);
		String id = requireId(statementId);
		SqlTemplate found = all.get(id);
		if (found == null) {
			throw new MetaSqlException("no statement '" + id + "' in XML file '" + xmlPath + "'; available: "
					+ all.keySet());
		}
		if (found.type() != StatementType.SELECT) {
			throw new MetaSqlException("statement '" + id + "' in XML file '" + xmlPath + "' is "
					+ switch (found.type()) {
						case INSERT -> "an <insert>";
						case UPDATE -> "an <update>";
						case DELETE -> "a <delete>";
						case SELECT -> "a <select>";
					} + "; custom XML queries only support <select> (query / count / group by / page), "
					+ "writes use the default save / update / delete");
		}
		return found;
	}

	private XmlTarget locateXml(String xmlPath) {
		String raw = xmlPath == null ? "" : xmlPath.trim();
		if (raw.isEmpty()) {
			throw new MetaSqlException("XML file path must not be blank");
		}
		List<String> searched = new ArrayList<>();
		if (raw.regionMatches(true, 0, MetaDirectories.CLASSPATH_SCHEME, 0,
				MetaDirectories.CLASSPATH_SCHEME.length())) {
			String resource = raw.substring(MetaDirectories.CLASSPATH_SCHEME.length()).replace('\\', '/');
			while (resource.startsWith("/")) {
				resource = resource.substring(1);
			}
			checkXmlRelative(resource);
			XmlTarget found = locateClasspathXml(resource, searched);
			if (found != null) {
				return found;
			}
			throw xmlNotFound(raw, searched);
		}
		Path direct = pathOrNull(raw);
		if (direct != null && (direct.isAbsolute() || Files.isRegularFile(direct))) {
			searched.add(direct.toString());
			if (Files.isRegularFile(direct)) {
				return new XmlTarget(direct.toString(), direct, null, direct, stamp(direct));
			}
			throw xmlNotFound(raw, searched);
		}
		String relative = raw.replace('\\', '/');
		checkXmlRelative(relative);
		for (Path root : this.directories.customXmlRootDirectories()) {
			XmlTarget found = locateUnder(root, relative, searched);
			if (found != null) {
				return found;
			}
		}
		for (Path root : this.directories.customReadDirectories()) {
			XmlTarget found = locateUnder(root, relative, searched);
			if (found != null) {
				return found;
			}
		}
		XmlTarget found = locateClasspathXml(relative, searched);
		if (found != null) {
			return found;
		}
		throw xmlNotFound(raw, searched);
	}

	private static XmlTarget locateUnder(Path root, String relative, List<String> searched) {
		Path base = root.normalize();
		Path candidate = base.resolve(relative).normalize();
		if (!candidate.startsWith(base)) {
			return null;
		}
		searched.add(candidate.toString());
		if (!Files.isRegularFile(candidate)) {
			return null;
		}
		return new XmlTarget(candidate.toString(), candidate, null, candidate, stamp(candidate));
	}

	private XmlTarget locateClasspathXml(String resource, List<String> searched) {
		for (String prefix : this.directories.customXmlClasspathRoots()) {
			XmlTarget target = classpathTarget(prefix + "/" + resource, searched);
			if (target != null) {
				return target;
			}
		}
		// 允许从自定义根写起：classpath:meta-data-custom/xml/report/x.xml
		for (String prefix : this.directories.customClasspathRoots()) {
			if (resource.startsWith(prefix + "/")) {
				XmlTarget target = classpathTarget(resource, searched);
				if (target != null) {
					return target;
				}
				break;
			}
		}
		return null;
	}

	private XmlTarget classpathTarget(String resource, List<String> searched) {
		String location = "classpath:" + resource;
		searched.add(location);
		URL url = this.classLoader.getResource(resource);
		if (url == null) {
			return null;
		}
		Path asFile = asFile(url);
		return new XmlTarget(location, null, url, asFile, asFile == null ? -1L : stamp(asFile));
	}

	private SqlFile loadXmlFile(XmlTarget target) {
		String content;
		if (target.file() != null) {
			content = readIfExists(target.file());
		}
		else {
			content = read(target.url(), target.location().substring("classpath:".length()));
		}
		if (content == null) {
			throw new MetaSqlException("XML file '" + target.location() + "' could not be read; it may have been removed");
		}
		Map<String, SqlTemplate> parsed = parse(withMapperRoot(content), target.location());
		return new SqlFile(target.location(), parsed, target.stampPath(), target.stamp(), null);
	}

	private static void checkXmlRelative(String relative) {
		if (!relative.toLowerCase(Locale.ROOT).endsWith(".xml")) {
			throw new MetaSqlException("XML file path must end with .xml: '" + relative + "'");
		}
		for (String part : relative.split("/")) {
			if ("..".equals(part)) {
				throw new MetaSqlException("XML file path must not contain '..': '" + relative + "'");
			}
		}
	}

	private static Path pathOrNull(String raw) {
		try {
			return Path.of(raw);
		}
		catch (RuntimeException ex) {
			return null;
		}
	}

	private static MetaSqlException xmlNotFound(String raw, List<String> searched) {
		return new MetaSqlException("XML file not found: '" + raw + "'; searched: " + searched
				+ ". Put custom query XML under {custom root}/xml/ and pass the relative path"
				+ " (e.g. 'report/student_report.xml' or 'classpath:report/student_report.xml'),"
				+ " or pass an absolute file path");
	}

	// ------------------------------------------------------------------
	// 纯文件视图：不带表结构，不生成、不补默认（诊断 / 兼容）
	// ------------------------------------------------------------------

	public Map<String, SqlTemplate> statements(String namespace, String table) {
		return statements(namespace, table, null);
	}

	public SqlTemplate statement(String namespace, String table, String statementId) {
		return statements(namespace, table).get(requireId(statementId));
	}

	public List<String> statementIds(String namespace, String table) {
		return List.copyOf(statements(namespace, table).keySet());
	}

	private Map<String, SqlTemplate> statements(String namespace, String table, MetaTable meta) {
		Map<String, SqlTemplate> auto = loadAuto(namespace, table, meta).statements();
		Map<String, SqlTemplate> custom = loadCustom(namespace, table).statements();
		if (custom.isEmpty()) {
			return auto;
		}
		// 自定义优先：同 id 覆盖 auto 的默认语句，便于换掉删除语义 / 条件 / 列清单。
		Map<String, SqlTemplate> merged = new LinkedHashMap<>(auto);
		merged.putAll(custom);
		return Collections.unmodifiableMap(merged);
	}

	// ------------------------------------------------------------------
	// 缓存装载
	// ------------------------------------------------------------------

	/** auto 文件：指纹过期或磁盘变化时整份重写。 */
	private SqlFile loadAuto(String namespace, String table, MetaTable meta) {
		String key = key(namespace, table);
		String fingerprint = meta == null ? null : this.generator.fingerprint(meta);
		SqlFile cached = this.autoFiles.getIfPresent(key);
		if (cached != null && !cached.stale() && sameFingerprint(cached.fingerprint(), fingerprint)) {
			return cached;
		}
		this.autoFiles.invalidate(key);
		SqlFile loaded = this.autoFiles.get(key, ignored -> loadAutoFile(namespace, table, meta, fingerprint));
		return loaded == null ? emptyFile(describeAuto(namespace, table)) : loaded;
	}

	private SqlFile loadAutoFile(String namespace, String table, MetaTable meta, String fingerprint) {
		Source source = locate(autoTargets(namespace, table), describeAuto(namespace, table));
		if (source.content() == null) {
			// 磁盘没有：按根链逐个找 classpath 资源
			for (String resource : this.directories.autoXmlResources(namespace, table)) {
				Source classpath = readClasspath(resource);
				if (classpath.content() != null) {
					source = classpath;
					break;
				}
			}
		}
		String content = source.content();
		Path stampPath = source.stampPath();
		long stamp = source.stamp();
		Path writeTarget = autoTarget(namespace, table);
		Path writtenPath = null;

		if (meta != null) {
			if (content == null) {
				String generated = this.generator.fullDocument(meta, namespace);
				if (this.generateFiles && writeTarget != null && write(writeTarget, generated)) {
					content = generated;
					stampPath = writeTarget;
					stamp = stamp(writeTarget);
					writtenPath = writeTarget;
				}
				else {
					content = this.generator.statementsDocument(meta);
					stampPath = null;
					stamp = -1L;
				}
			}
			else if (!fingerprint.equals(MetaSqlGenerator.fingerprintOf(content))) {
				// 指纹过期：整份重写。优先写回读到的那份；只读根 / classpath 只能在内存里改写。
				String generated = this.generator.fullDocument(meta, namespace);
				Path writable = writableSource(source, writeTarget);
				if (this.generateFiles && writable != null && write(writable, generated)) {
					content = generated;
					stampPath = writable;
					stamp = stamp(writable);
					writtenPath = writable;
				}
				else {
					content = generated;
					stampPath = null;
					stamp = -1L;
				}
			}
		}
		// 写盘成功后 location 必须是真实落点：ensure() 的返回值会被 Path.of(...) 直接使用，
		// 而“预期位置”描述串里含 " or " 与 "classpath:"，在 Windows 上不是合法路径。
		String location = writtenPath != null ? writtenPath.toString() : source.location();
		// 纯文件视图下没有 auto 文件也没有表结构：空语句集，不能把 null 交给 XML 解析器。
		Map<String, SqlTemplate> parsed = content == null ? Map.of() : parse(withMapperRoot(content), location);
		Map<String, SqlTemplate> result = new LinkedHashMap<>(parsed);
		if (meta != null) {
			// 内存兜底：auto 文件里缺的默认语句补上，文件里已有的同名 id 优先。
			for (Map.Entry<String, SqlTemplate> entry : defaults(meta).entrySet()) {
				result.putIfAbsent(entry.getKey(), entry.getValue());
			}
		}
		return new SqlFile(location, Collections.unmodifiableMap(result), stampPath, stamp, fingerprint);
	}

	/** 自定义文件（{@code meta-data-custom}）：只读磁盘 / classpath，框架绝不写。 */
	private SqlFile loadCustom(String namespace, String table) {
		String key = key(namespace, table);
		SqlFile cached = this.customFiles.getIfPresent(key);
		if (cached != null && !cached.stale()) {
			return cached;
		}
		this.customFiles.invalidate(key);
		SqlFile loaded = this.customFiles.get(key, ignored -> loadCustomFile(namespace, table));
		return loaded == null ? emptyFile(describeCustom(namespace, table)) : loaded;
	}

	private SqlFile loadCustomFile(String namespace, String table) {
		Source source = locate(customTargets(namespace, table), describeCustom(namespace, table));
		if (source.content() == null) {
			for (String resource : this.directories.customXmlResources(namespace, table)) {
				Source classpath = readClasspath(resource);
				if (classpath.content() != null) {
					source = classpath;
					break;
				}
			}
		}
		Path watch = source.stampPath();
		if (source.content() == null) {
			// 还没有这份自定义文件：拿第一个预期落点当哨兵，文件事后补进来时 stale() 能看到并重读。
			List<Path> targets = customTargets(namespace, table);
			watch = targets.isEmpty() ? null : targets.get(0);
		}
		Map<String, SqlTemplate> parsed = source.content() == null ? Map.of()
				: parse(withMapperRoot(source.content()), source.location());
		return new SqlFile(source.location(), parsed, watch, source.stamp(), null);
	}

	private Map<String, SqlTemplate> defaults(MetaTable table) {
		String fingerprint = this.generator.fingerprint(table);
		return this.defaults.get(fingerprint,
				ignored -> parse(this.generator.statementsDocument(table), "generated defaults for " + table.name()));
	}

	/** 解析一份 XML：允许自定义语句覆盖同名默认 id。 */
	private static Map<String, SqlTemplate> parse(String content, String location) {
		Map<String, SqlTemplate> statements = new LinkedHashMap<>();
		for (StatementDefinition statement : MapperXmlParser.parse(content, location).statements()) {
			statements.put(statement.id(), new SqlTemplate(statement));
		}
		return statements.isEmpty() ? Map.of() : Collections.unmodifiableMap(statements);
	}

	// ------------------------------------------------------------------
	// 缓存控制 / 诊断
	// ------------------------------------------------------------------

	/** 该表 auto 文件解析到的来源（磁盘路径或 classpath 资源），诊断用。 */
	public String location(String namespace, String table) {
		SqlFile cached = this.autoFiles.getIfPresent(key(namespace, table));
		return cached == null ? describeAuto(namespace, table) : cached.location();
	}

	/** 自定义文件实际路径（未加载时给出预期磁盘路径）。 */
	public String customLocation(String namespace, String table) {
		SqlFile cached = this.customFiles.getIfPresent(key(namespace, table));
		return cached == null ? describeCustom(namespace, table) : cached.location();
	}

	/** 自定义文件预期落点路径；没有自定义目录根时返回 {@code null}。 */
	public String customFile(String namespace, String table) {
		Path target = customTarget(namespace, table);
		return target == null ? null : target.toString();
	}

	/** 丢掉一张表的两份解析结果，下次访问重新读盘。 */
	public void refresh(String namespace, String table) {
		String key = key(namespace, table);
		this.autoFiles.invalidate(key);
		this.customFiles.invalidate(key);
	}

	public void refreshAll() {
		this.autoFiles.invalidateAll();
		this.customFiles.invalidateAll();
		this.xmlFiles.invalidateAll();
		this.defaults.invalidateAll();
	}

	public long size() {
		return this.autoFiles.estimatedSize();
	}

	/** 已缓存的自定义文件数（诊断用）。 */
	public long customSize() {
		return this.customFiles.estimatedSize();
	}

	/** 已缓存的 XML 文件驱动查询文件数（诊断用）。 */
	public long xmlFileSize() {
		return this.xmlFiles.estimatedSize();
	}

	public int maximumSize() {
		return this.autoFiles.maximumSize();
	}

	// ------------------------------------------------------------------
	// 文件寻址 / IO
	// ------------------------------------------------------------------

	private Path autoTarget(String namespace, String table) {
		Path directory = this.directories.autoXmlDirectory(namespace);
		return directory == null ? null : directory.resolve(safe(table) + ".xml");
	}

	private Path customTarget(String namespace, String table) {
		Path directory = this.directories.customXmlDirectory(namespace);
		return directory == null ? null : directory.resolve(safe(table) + ".xml");
	}

	private List<Path> autoTargets(String namespace, String table) {
		return targets(this.directories.autoXmlDirectories(namespace), table);
	}

	private List<Path> customTargets(String namespace, String table) {
		return targets(this.directories.customXmlDirectories(namespace), table);
	}

	private static List<Path> targets(List<Path> directories, String table) {
		List<Path> targets = new ArrayList<>(directories.size());
		for (Path directory : directories) {
			targets.add(directory.resolve(safe(table) + ".xml"));
		}
		return List.copyOf(targets);
	}

	private String describeAuto(String namespace, String table) {
		List<String> locations = new ArrayList<>();
		for (Path target : autoTargets(namespace, table)) {
			locations.add(target.toString());
		}
		for (String resource : this.directories.autoXmlResources(namespace, table)) {
			locations.add("classpath:" + resource);
		}
		return locations.isEmpty() ? "in-memory" : String.join(" or ", locations);
	}

	private String describeCustom(String namespace, String table) {
		List<String> locations = new ArrayList<>();
		for (Path target : customTargets(namespace, table)) {
			locations.add(target.toString());
		}
		for (String resource : this.directories.customXmlResources(namespace, table)) {
			locations.add("classpath:" + resource);
		}
		return locations.isEmpty() ? "in-memory" : String.join(" or ", locations);
	}

	/** 按读链顺序找第一份存在的内容；都找不到时返回“预期位置”描述。 */
	private static Source locate(List<Path> targets, String description) {
		for (Path target : targets) {
			String content = readIfExists(target);
			if (content != null) {
				return new Source(content, target.toString(), target, stamp(target));
			}
			// 表名大小写随方言而变（H2 / Oracle 回大写，MySQL / PostgreSQL 回小写），文件寻址不能
			// 依赖调用方猜对大小写：精确文件名取不到时按目录做一次不区分大小写的兜底，
			// 否则同一份手写 XML 在 Windows（文件系统不敏感）能读到、在 Linux 上读不到。
			Path actual = matchIgnoringCase(target);
			if (actual != null) {
				String matched = readIfExists(actual);
				if (matched != null) {
					return new Source(matched, actual.toString(), actual, stamp(actual));
				}
			}
		}
		return new Source(null, description, null, -1L);
	}

	/** 同一目录内按文件名不区分大小写找这份文件；找不到返回 {@code null}。 */
	private static Path matchIgnoringCase(Path target) {
		Path parent = target.getParent();
		Path fileName = target.getFileName();
		if (parent == null || fileName == null || !Files.isDirectory(parent)) {
			return null;
		}
		String expected = fileName.toString();
		try (DirectoryStream<Path> entries = Files.newDirectoryStream(parent)) {
			for (Path entry : entries) {
				String candidate = String.valueOf(entry.getFileName());
				if (!candidate.equals(expected) && candidate.equalsIgnoreCase(expected)) {
					return entry;
				}
			}
		}
		catch (IOException ex) {
			return null;
		}
		return null;
	}

	/**
	 * 指纹过期时写回哪份：读到的那份可写就原地重写；classpath 资源不写，改落磁盘写点；
	 * 只读磁盘根不写（写了也会被同一份旧文件挡住，只能在内存里改写）。
	 */
	private static Path writableSource(Source source, Path writeTarget) {
		if (source.classpath()) {
			return writeTarget;
		}
		Path path = source.stampPath();
		if (path != null && Files.isRegularFile(path) && Files.isWritable(path)) {
			return path;
		}
		return null;
	}

	private Source readClasspath(String resource) {
		URL url = this.classLoader.getResource(resource);
		if (url == null) {
			return new Source(null, "classpath:" + resource, null, -1L);
		}
		Path asFile = asFile(url);
		return new Source(read(url, resource), "classpath:" + resource, asFile,
				asFile == null ? -1L : stamp(asFile));
	}

	private static String safe(String table) {
		if (table == null || table.isBlank()) {
			throw new MetaSqlException("table name must not be blank");
		}
		return MetaDirectories.safeFileName(table.trim());
	}

	/**
	 * 补壳：没有 {@code <mapper>} 根就把内容整体包一层；有根但漏了 {@code namespace} 就补上。
	 */
	static String withMapperRoot(String content) {
		if (content == null || content.isBlank()) {
			return null;
		}
		int at = content.indexOf("<mapper");
		if (at < 0) {
			return "<mapper namespace=\"meta\">\n" + stripDeclaration(content) + "\n</mapper>";
		}
		int end = content.indexOf('>', at);
		if (end < 0) {
			return content;
		}
		String openTag = content.substring(at, end);
		if (openTag.contains("namespace")) {
			return content;
		}
		return content.substring(0, at) + openTag + " namespace=\"meta\"" + content.substring(end);
	}

	private static String stripDeclaration(String content) {
		int at = content.indexOf("<?xml");
		if (at < 0) {
			return content;
		}
		int end = content.indexOf("?>", at);
		return end < 0 ? content : content.substring(0, at) + content.substring(end + 2);
	}

	private static boolean write(Path file, String content) {
		if (file == null) {
			return false;
		}
		try {
			Files.createDirectories(file.getParent());
			Files.writeString(file, content, StandardCharsets.UTF_8);
			return true;
		}
		catch (IOException ex) {
			LOG.log(Level.WARNING, "failed to write statement file ''{0}''; using the content in memory",
					new Object[] { file, ex });
			return false;
		}
	}

	private static String readIfExists(Path file) {
		if (!Files.isRegularFile(file)) {
			return null;
		}
		try {
			return Files.readString(file, StandardCharsets.UTF_8);
		}
		catch (IOException ex) {
			throw new MetaSqlException("failed to read statement file '" + file + "'", ex);
		}
	}

	private static String read(URL url, String resource) {
		try (InputStream input = url.openStream()) {
			return new String(input.readAllBytes(), StandardCharsets.UTF_8);
		}
		catch (IOException ex) {
			throw new MetaSqlException("failed to read statement resource 'classpath:" + resource + "'", ex);
		}
	}

	private static String key(String namespace, String table) {
		if (table == null || table.isBlank()) {
			throw new MetaSqlException("table name must not be blank");
		}
		return segment(namespace) + "/" + table.trim().toLowerCase(Locale.ROOT);
	}

	private static String segment(String name) {
		if (name == null || name.isBlank()) {
			throw new MetaSqlException("namespace must not be blank");
		}
		return MetaDirectories.safeFileName(name.trim());
	}

	private static boolean sameFingerprint(String cached, String requested) {
		return requested == null ? cached == null : requested.equals(cached);
	}

	private static long stamp(Path file) {
		try {
			BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class);
			return attributes.lastModifiedTime().toMillis() * 31 + attributes.size();
		}
		catch (IOException ex) {
			return -1L;
		}
	}

	private static Path asFile(URL url) {
		if (!"file".equals(url.getProtocol())) {
			return null;
		}
		try {
			return java.nio.file.Paths.get(url.toURI());
		}
		catch (Exception ex) {
			return null;
		}
	}

	private static String requireId(String statementId) {
		if (statementId == null || statementId.isBlank()) {
			throw new MetaSqlException("statement id must not be blank");
		}
		return statementId;
	}

	private static ClassLoader defaultClassLoader() {
		ClassLoader loader = Thread.currentThread().getContextClassLoader();
		return loader == null ? MetaSqlFileStore.class.getClassLoader() : loader;
	}

	/** 一次文件读取的结果：内容、来源描述、判活用的磁盘文件与时间戳。 */
	private record Source(String content, String location, Path stampPath, long stamp) {

		/** classpath 资源（包括从 jar / target/classes 解析出的文件）不原地重写。 */
		boolean classpath() {
			return this.location != null && this.location.startsWith("classpath:");
		}
	}

	/** XML 文件驱动查询的定位结果：磁盘文件或 classpath 资源，另带判活用时间戳。 */
	private record XmlTarget(String location, Path file, URL url, Path stampPath, long stamp) {
	}

	/** 一份文件解析后的结果；{@link #stale()} 决定下次访问要不要重读。 */
	private record SqlFile(String location, Map<String, SqlTemplate> statements, Path file, long lastModified,
			String fingerprint) {

		boolean stale() {
			if (this.file == null) {
				return false;
			}
			if (!Files.isRegularFile(this.file)) {
				return true;
			}
			return stamp(this.file) != this.lastModified;
		}
	}

	private static SqlFile emptyFile(String location) {
		return new SqlFile(location, Map.of(), null, -1L, null);
	}
}