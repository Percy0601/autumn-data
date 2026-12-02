package xyz.wewin.autumn.data.meta.jdbc.support;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 动态层的目录约定：数据源 / 命名空间分层，spec 归使用方、auto 归框架。
 *
 * <pre>
 * &lt;root&gt;/
 *   {数据源}-default/{命名空间}-default/
 *     spec/
 *       vo/       用户手写 VO 的约定位置（框架不读写）
 *       xml/      用户手写语句：框架只读、绝不覆盖
 *       {namespace}/{表名}.json   MetaClass 定义（包路径布局，优先级高于同目录 {表名}.json）
 *       {表名}.json              旧布局，仍兼容读取
 *     auto/
 *       entity/   保留目录（统一 MetaClass 后不再生成实体源码）
 *       xml/      框架生成的七条默认语句（指纹变了整份重写）
 * </pre>
 *
 * <h2>根目录是一条读链：约定优于配置</h2>
 * <p>不配置（配置值就是 {@value #DEFAULT_ROOT}，或空白）时走<b>约定链</b>，按优先级读取：</p>
 * <ol>
 *   <li>系统目录 {@code /opt/meta-data}（存在时；可用 {@value #SYSTEM_ROOT_PROPERTY} 覆盖，测试用）；</li>
 *   <li>工程内 {@value #DEFAULT_ROOT}；</li>
 *   <li>classpath 上的 {@value #CLASSPATH_ROOT}（只读兜底）。</li>
 * </ol>
 * <p>一旦显式配置了根列表，就<b>完全按配置给出的顺序</b>，不再自动追加 {@code /opt}、
 * 工程目录与 classpath —— 自定义优先于约定；显式配置也永远不会被 {@code /opt} 压过。
 * 多个根用逗号 / 分号 / 换行分隔，条目可写普通路径或 {@code classpath:} 前缀。</p>
 *
 * <p>读文件按链取第一个命中；写文件落“第一个可写目录根”，classpath 永远不写；
 * {@code /opt} 可写时框架同样往里落生成物。{@link #of(String)} 与 {@link #resolve(String)}
 * 完全等价，所有入口共用同一条读链（不再有严格模式）。</p>
 *
 * <p>{@code root} 同时是 classpath 资源根名：只读部署时手写语句从
 * {@code classpath:meta-data/{数据源}-default/{命名空间}-default/spec/xml/{表名}.xml} 读取。
 * 空串表示纯内存模式：产物只在内存里生成，不留盘。</p>
 */
public final class MetaDirectories {

	/** 默认根目录名；也是 classpath 资源根名。 */
	public static final String DEFAULT_ROOT = "meta-data";

	/** classpath 资源根（默认与磁盘根同名）。 */
	public static final String CLASSPATH_ROOT = DEFAULT_ROOT;

	/** 系统级元数据目录：容器 / 只读镜像里挂载的规范位置。 */
	public static final String SYSTEM_ROOT = "/opt/meta-data";

	/** 允许测试或部署覆盖系统目录位置（默认 {@value #SYSTEM_ROOT}）。 */
	public static final String SYSTEM_ROOT_PROPERTY = "autumn.data.meta.system-root";

	/** 配置值前缀：`classpath:meta-data` 表示 classpath 资源根。 */
	public static final String CLASSPATH_SCHEME = "classpath:";

	/** 数据源 / 命名空间目录的固定后缀。 */
	public static final String DEFAULT_SUFFIX = "-default";

	/** 未显式指定时用于 share 目录的默认段。 */
	public static final String DEFAULT_SEGMENT = "default";

	public static final String SPEC = "spec";
	public static final String AUTO = "auto";
	public static final String VO = "vo";
	public static final String XML = "xml";
	public static final String ENTITY = "entity";

	private static final Logger LOG = Logger.getLogger(MetaDirectories.class.getName());

	/** 读链顺序；classpath 根也在一起排队，保证“配置的 classpath”也能排在目录之前。 */
	private final List<Root> roots;

	/** 写文件的落点：读链里第一个可写目录根；全是 classpath / 纯内存时为 {@code null}。 */
	private final Path writeDirectory;

	private MetaDirectories(List<Root> roots, Path writeDirectory) {
		this.roots = List.copyOf(roots);
		this.writeDirectory = writeDirectory;
	}

	// ------------------------------------------------------------------
	// 构造：严格模式 / 完整读链 / 纯 classpath / 纯内存
	// ------------------------------------------------------------------

	/** 约定链：{@code /opt/meta-data} > 工程内 meta-data > classpath。 */
	public static MetaDirectories defaults() {
		return resolve(DEFAULT_ROOT);
	}

	/**
	 * 与 {@link #resolve(String)} 完全等价，保留这个入口只为兼容既有调用方。
	 *
	 * <p>配置值等于 {@value #DEFAULT_ROOT} 时走约定链（含 {@code /opt}）；其它值则完全按
	 * 配置给出的顺序，不再叠加约定项。空白字符串按纯内存模式处理。</p>
	 */
	public static MetaDirectories of(String rootDirectory) {
		return resolve(rootDirectory);
	}

	/**
	 * 约定优于配置：没配（值等于 {@value #DEFAULT_ROOT}）走系统 / 工程 / classpath 约定链；
	 * 显式配了根列表就<b>只认这些根</b>，声明顺序即优先级，自定义覆盖约定。
	 * 空串为纯内存模式。
	 */
	public static MetaDirectories resolve(String configured) {
		String value = trim(configured);
		if (value.isEmpty()) {
			return none();
		}
		if (!DEFAULT_ROOT.equals(value)) {
			List<Root> roots = parse(value);
			return roots.isEmpty() ? none() : new MetaDirectories(roots, selectWriteDirectory(roots));
		}
		List<Root> roots = new ArrayList<>();
		Path system = systemRoot();
		if (Files.isDirectory(system)) {
			addRoot(roots, Root.directory(system));
		}
		addRoot(roots, Root.directory(Paths.get(DEFAULT_ROOT)));
		addRoot(roots, Root.classpath(CLASSPATH_ROOT));
		return new MetaDirectories(roots, selectWriteDirectory(roots));
	}

	/** 只读 classpath：没有磁盘根，也不写盘。 */
	public static MetaDirectories classpathOnly() {
		return new MetaDirectories(List.of(Root.classpath(CLASSPATH_ROOT)), null);
	}

	/** 纯内存：不读盘、不读 classpath、不写盘。 */
	public static MetaDirectories none() {
		return new MetaDirectories(List.of(), null);
	}

	// ------------------------------------------------------------------
	// 读链 / 写点
	// ------------------------------------------------------------------

	/** 是否纯内存模式（没有任何读根）。 */
	public boolean inMemory() {
		return this.roots.isEmpty();
	}

	/** 读链里的目录根（按优先级）。 */
	public List<Path> readDirectories() {
		return this.roots.stream().filter(root -> !root.isClasspath()).map(Root::directory).toList();
	}

	/** 读链里的 classpath 资源根前缀（按优先级，不带前后斜杠）。 */
	public List<String> classpathRoots() {
		return this.roots.stream().filter(Root::isClasspath).map(Root::classpathPrefix).toList();
	}

	/** 写文件的落点；没有可写目录根时返回 {@code null}。 */
	public Path writeDirectory() {
		return this.writeDirectory;
	}

	/** 兼容旧 API：等价于 {@link #writeDirectory()}。 */
	public Path rootDirectory() {
		return this.writeDirectory;
	}

	/** 一个根是否可写（纯内存 / classpath 恒为 false）。 */
	public boolean writable() {
		return this.writeDirectory != null;
	}

	// ------------------------------------------------------------------
	// 目录段
	// ------------------------------------------------------------------

	/**
	 * 数据源目录段：名字后面固定加 {@value #DEFAULT_SUFFIX}；已经带后缀的不再重复加。
	 */
	public static String datasourceSegment(String datasource) {
		return segment(datasource, "datasource");
	}

	/** 命名空间目录段，规则同 {@link #datasourceSegment(String)}。 */
	public static String namespaceSegment(String namespace) {
		return segment(namespace, "namespace");
	}

	private static String segment(String name, String label) {
		if (name == null || name.isBlank()) {
			throw new IllegalArgumentException(label + " must not be blank");
		}
		String safe = safeFileName(name.trim());
		return safe.endsWith(DEFAULT_SUFFIX) ? safe : safe + DEFAULT_SUFFIX;
	}

	/** 数据源 + 命名空间这一层目录（写点）；纯内存 / 只读 classpath 返回 {@code null}。 */
	public Path scopeDirectory(String datasource, String namespace) {
		return this.writeDirectory == null ? null
				: this.writeDirectory.resolve(datasourceSegment(datasource)).resolve(namespaceSegment(namespace));
	}

	/** 数据源 + 命名空间这一层目录（全部读根，按优先级）。 */
	public List<Path> scopeDirectories(String datasource, String namespace) {
		List<Path> directories = new ArrayList<>(this.roots.size());
		for (Root root : this.roots) {
			if (!root.isClasspath()) {
				directories.add(root.directory().resolve(datasourceSegment(datasource))
						.resolve(namespaceSegment(namespace)));
			}
		}
		return List.copyOf(directories);
	}

	/** 用户手写 VO 的约定目录（框架不读写，仅供使用方 / 文档引用）。 */
	public Path specVoDirectory(String datasource, String namespace) {
		return subDirectory(scopeDirectory(datasource, namespace), SPEC, VO);
	}

	/** 用户手写语句目录（写点）：框架只读、绝不覆盖，测试 / 诊断需要定位时用它。 */
	public Path specXmlDirectory(String datasource, String namespace) {
		return subDirectory(scopeDirectory(datasource, namespace), SPEC, XML);
	}

	/** 用户手写语句目录（全部读根，按优先级）。 */
	public List<Path> specXmlDirectories(String datasource, String namespace) {
		return subDirectories(scopeDirectories(datasource, namespace), SPEC, XML);
	}

	/**
	 * 实体定义目录（{@code spec/} 根下，写点）：{@code {namespace}/{表名}.json} 是规范布局，
	 * {@code {表名}.json} 是兼容旧布局。纯内存模式返回 {@code null}。
	 */
	public Path specDirectory(String datasource, String namespace) {
		return scopeDirectory(datasource, namespace) == null ? null
				: scopeDirectory(datasource, namespace).resolve(SPEC);
	}

	/** 实体定义目录（全部读根，按优先级）。 */
	public List<Path> specDirectories(String datasource, String namespace) {
		return subDirectories(scopeDirectories(datasource, namespace), SPEC, null);
	}

	/** 实体源码的保留目录；统一 MetaClass 后框架不再写这里。 */
	public Path autoEntityDirectory(String datasource, String namespace) {
		return subDirectory(scopeDirectory(datasource, namespace), AUTO, ENTITY);
	}

	/** 框架生成的默认语句目录（写点）。 */
	public Path autoXmlDirectory(String datasource, String namespace) {
		return subDirectory(scopeDirectory(datasource, namespace), AUTO, XML);
	}

	/** 框架生成的默认语句目录（全部读根，按优先级）。 */
	public List<Path> autoXmlDirectories(String datasource, String namespace) {
		return subDirectories(scopeDirectories(datasource, namespace), AUTO, XML);
	}

	/**
	 * 共享实体注册表用的目录：实体只由表结构决定、全引擎共享，落在默认段下。
	 */
	public Path autoEntityDirectory() {
		return autoEntityDirectory(DEFAULT_SEGMENT, DEFAULT_SEGMENT);
	}

	private static Path subDirectory(Path base, String first, String second) {
		if (base == null) {
			return null;
		}
		Path directory = base.resolve(first);
		return second == null ? directory : directory.resolve(second);
	}

	private static List<Path> subDirectories(List<Path> bases, String first, String second) {
		List<Path> directories = new ArrayList<>(bases.size());
		for (Path base : bases) {
			directories.add(subDirectory(base, first, second));
		}
		return List.copyOf(directories);
	}

	// ------------------------------------------------------------------
	// classpath 资源路径
	// ------------------------------------------------------------------

	/** classpath 上手写语句的资源路径（不带前导斜杠，默认根）。 */
	public static String specXmlResource(String datasource, String namespace, String table) {
		return classpathResource(CLASSPATH_ROOT, datasource, namespace, SPEC, XML, table);
	}

	/** classpath 上框架生成语句的资源路径（不带前导斜杠，默认根）。 */
	public static String autoXmlResource(String datasource, String namespace, String table) {
		return classpathResource(CLASSPATH_ROOT, datasource, namespace, AUTO, XML, table);
	}

	/** 所有读根上手写语句的 classpath 资源路径（按优先级）。 */
	public List<String> specXmlResources(String datasource, String namespace, String table) {
		return classpathResources(SPEC, XML, datasource, namespace, table);
	}

	/** 所有读根上框架语句的 classpath 资源路径（按优先级）。 */
	public List<String> autoXmlResources(String datasource, String namespace, String table) {
		return classpathResources(AUTO, XML, datasource, namespace, table);
	}

	/** classpath 上的实体定义根（{@code {根}/{ds}-default/{ns}-default/spec}），按优先级。 */
	public List<String> specClasspathPrefixes(String datasource, String namespace) {
		List<String> prefixes = new ArrayList<>(this.roots.size());
		for (Root root : this.roots) {
			if (root.isClasspath()) {
				prefixes.add(root.classpathPrefix() + "/" + datasourceSegment(datasource) + "/"
						+ namespaceSegment(namespace) + "/" + SPEC);
			}
		}
		return List.copyOf(prefixes);
	}

	private List<String> classpathResources(String kind, String sub, String datasource, String namespace,
			String table) {
		List<String> resources = new ArrayList<>(this.roots.size());
		for (Root root : this.roots) {
			if (!root.isClasspath()) {
				continue;
			}
			resources.add(classpathResource(root.classpathPrefix(), datasource, namespace, kind, sub, table));
		}
		return List.copyOf(resources);
	}

	private static String classpathResource(String root, String datasource, String namespace, String kind, String sub,
			String table) {
		return normalizePrefix(root) + "/" + datasourceSegment(datasource) + "/" + namespaceSegment(namespace)
				+ "/" + kind + "/" + sub + "/" + safeFileName(table) + ".xml";
	}

	/** 写文件前确保目录存在；失败只说明落不了盘，内存路径照样可用，因此不抛。 */
	public static boolean ensure(Path directory) {
		if (directory == null) {
			return false;
		}
		try {
			Files.createDirectories(directory);
			return true;
		}
		catch (IOException ex) {
			LOG.log(Level.WARNING, "failed to create directory ''{0}''; falling back to in-memory",
					new Object[] { directory, ex });
			return false;
		}
	}

	/** 把表名 / 元类名收口成安全文件名：路径分隔符与 {@code ..} 不得越出子目录。 */
	public static String safeFileName(String name) {
		String safe = name.replaceAll("[^A-Za-z0-9_.-]", "_").replace("..", "_");
		return (safe.isEmpty() || safe.startsWith(".")) ? "_" + safe : safe;
	}

	@Override
	public String toString() {
		return this.roots.isEmpty() ? "MetaDirectories(in-memory)" : "MetaDirectories" + this.roots;
	}

	// ------------------------------------------------------------------
	// 内部：根解析
	// ------------------------------------------------------------------

	/** 一个读根：磁盘目录或 classpath 资源前缀。 */
	public record Root(Kind kind, Path directory, String classpathPrefix) {

		public enum Kind {
			DIRECTORY, CLASSPATH
		}

		public static Root directory(Path path) {
			return new Root(Kind.DIRECTORY, path, null);
		}

		public static Root classpath(String prefix) {
			return new Root(Kind.CLASSPATH, null, normalizePrefix(prefix));
		}

		public boolean isClasspath() {
			return this.kind == Kind.CLASSPATH;
		}
	}

	private static List<Root> parse(String value) {
		List<Root> roots = new ArrayList<>();
		for (String raw : value.split("[,;\\n]")) {
			String entry = trim(raw);
			if (entry.isEmpty()) {
				continue;
			}
			if (startsWithClasspathScheme(entry)) {
				String prefix = entry.substring(CLASSPATH_SCHEME.length()).trim();
				if (prefix.isEmpty()) {
					LOG.log(Level.WARNING, "classpath root ''{0}'' has no prefix; ignored", entry);
					continue;
				}
				addRoot(roots, Root.classpath(prefix));
			}
			else {
				addRoot(roots, Root.directory(Paths.get(entry)));
			}
		}
		return roots;
	}

	private static boolean startsWithClasspathScheme(String entry) {
		return entry.regionMatches(true, 0, CLASSPATH_SCHEME, 0, CLASSPATH_SCHEME.length());
	}

	private static void addRoot(List<Root> roots, Root candidate) {
		for (Root existing : roots) {
			if (candidate.isClasspath() && existing.isClasspath()
					&& candidate.classpathPrefix().equals(existing.classpathPrefix())) {
				return;
			}
			if (!candidate.isClasspath() && !existing.isClasspath()
					&& samePath(candidate.directory(), existing.directory())) {
				return;
			}
		}
		roots.add(candidate);
	}

	private static boolean samePath(Path left, Path right) {
		return normalizePath(left).equals(normalizePath(right));
	}

	private static String normalizePath(Path path) {
		return path.toAbsolutePath().normalize().toString().replace('\\', '/')
				.toLowerCase(Locale.ROOT);
	}

	private static String normalizePrefix(String prefix) {
		String value = trim(prefix);
		while (value.startsWith("/")) {
			value = value.substring(1);
		}
		while (value.endsWith("/")) {
			value = value.substring(0, value.length() - 1);
		}
		return value.isEmpty() ? CLASSPATH_ROOT : value;
	}

	private static Path systemRoot() {
		String configured = trim(System.getProperty(SYSTEM_ROOT_PROPERTY));
		return Paths.get(configured.isEmpty() ? SYSTEM_ROOT : configured);
	}

	/** 落点：读链里第一个“可创建 / 可写”的目录；全部存在但只读时返回 {@code null}（改走内存）。 */
	private static Path selectWriteDirectory(List<Root> roots) {
		for (Root root : roots) {
			if (root.isClasspath()) {
				continue;
			}
			Path directory = root.directory();
			if (Files.exists(directory) && !Files.isWritable(directory)) {
				continue;
			}
			return directory;
		}
		return null;
	}

	private static String trim(String value) {
		return value == null ? "" : value.trim();
	}
}
