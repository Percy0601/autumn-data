package xyz.wewin.autumn.data.meta.jdbc.support;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 动态层的目录约定：<b>系统生成目录 {@value #DEFAULT_ROOT} 与用户自定义目录 {@value #DEFAULT_CUSTOM_ROOT}
 * 结构同构</b>，根下都只有 {@code xml} / {@code class} 两个固定目录。
 *
 * <p><b>目录不按数据源分层</b>：数据源只是连接（读写池、主从池），同一套库的结构与语义一致；
 * 语句 XML、MetaClass JSON 描述的都是「表结构 + 业务语义」，与连哪个池无关。按数据源分目录
 * 只会得到多份内容相同的产物、各解析一遍，读写池也共享不到同一份 AST，因此只按<b>命名空间</b>分层。</p>
 *
 * <pre>
 * meta-data/                系统生成（运行时自动生成，框架唯一的写点）
 *   xml/{表名}.xml            生成的默认语句（结构指纹变了整份重写）
 *   class/{包路径}/{表名}.json 生成的 MetaClass 定义模板（缺失时生成，之后不重写）
 * meta-data-custom/         用户自定义（手写；框架只读、绝不改写，优先级在前）
 *   xml/{表名}.xml            手写语句：同 id 覆盖生成的默认语句
 *   class/{包路径}/{表名}.json 手写定义：优先于生成的 class 定义
 * </pre>
 *
 * <p><b>默认命名空间</b>直接落在各根的 {@code xml/} / {@code class/} 下，不套任何 {@code -default} 目录。</p>
 *
 * <p><b>业务划分</b>（命名空间非 {@code default}）：命名空间套在类型目录里，两个根规则一致——
 * {@code {根}/xml/{命名空间}-default/{表名}.xml}、{@code {根}/class/{命名空间}-default/{包路径}/{表名}.json}
 * （{@code -default} 后缀把作用域目录与根下的固定目录 {@code xml} / {@code class} 隔开，
 * 命名空间恰好叫 {@code xml} 或 {@code class} 时也不会撞）。</p>
 *
 * <p>旧的 {@code {根}/spec/...} 手写布局、旧的两级 {@code {根}/{数据源}-default/{命名空间}-default/...}
 * 布局<b>不再读取</b>：升级时把手写资产搬到 {@code meta-data-custom/xml}、{@code meta-data-custom/class}。</p>
 *
 * <h2>两条读链：约定优于配置</h2>
 * <p>生成根（{@code metaDirectory}）与自定义根（{@code customDirectory}）各自是一条读链，
 * 互不影响。不配置（配置值就是各自的默认名）时走<b>约定链</b>，按优先级读取：</p>
 * <ol>
 *   <li>系统目录（生成 {@code /opt/meta-data}、自定义 {@code /opt/meta-data-custom}，存在时；
 *       可用 {@value #SYSTEM_ROOT_PROPERTY} 覆盖前者位置，测试用）；</li>
 *   <li>工程内同名目录（{@code meta-data} / {@code meta-data-custom}）；</li>
 *   <li>classpath 上的同名资源根（只读兜底）。</li>
 * </ol>
 * <p>一旦显式配置了某条链的根列表，这条链就<b>完全按配置给出的顺序</b>，不再自动追加 {@code /opt}、
 * 工程目录与 classpath —— 自定义优先于约定；显式配置也永远不会被 {@code /opt} 压过。
 * 多个根用逗号 / 分号 / 换行分隔，条目可写普通路径或 {@code classpath:} 前缀。空串表示这条链为空。</p>
 *
 * <p>写文件只落生成链里“第一个可写目录根”，classpath 永远不写，自定义链框架从不写；
 * {@code /opt} 可写时框架同样往里落生成物。{@link #of(String, String)} 与
 * {@link #resolve(String, String)} 完全等价。</p>
 *
 * <p>自定义根同时是 classpath 资源根名：只读部署时手写语句从
 * {@code classpath:meta-data-custom/xml/{表名}.xml}（默认命名空间）或
 * {@code classpath:meta-data-custom/xml/{命名空间}-default/{表名}.xml} 读取。
 * 两条链都为空串表示纯内存模式：不读盘、不读 classpath、不落盘。</p>
 */
public final class MetaDirectories {

	/** 系统生成根目录名；也是生成 classpath 资源根名。 */
	public static final String DEFAULT_ROOT = "meta-data";

	/** 用户自定义（手写）根目录名；也是自定义 classpath 资源根名。 */
	public static final String DEFAULT_CUSTOM_ROOT = "meta-data-custom";

	/** 生成 classpath 资源根（默认与磁盘根同名）。 */
	public static final String CLASSPATH_ROOT = DEFAULT_ROOT;

	/** 自定义 classpath 资源根（默认与磁盘根同名）。 */
	public static final String CLASSPATH_CUSTOM_ROOT = DEFAULT_CUSTOM_ROOT;

	/** 系统级元数据生成目录：容器 / 只读镜像里挂载的规范位置。 */
	public static final String SYSTEM_ROOT = "/opt/meta-data";

	/** 允许测试或部署覆盖系统生成目录位置（默认 {@value #SYSTEM_ROOT}）；自定义系统目录取同父目录的 {@code <目录名>-custom}。 */
	public static final String SYSTEM_ROOT_PROPERTY = "autumn.data.meta.system-root";

	/** 配置值前缀：`classpath:meta-data` 表示 classpath 资源根。 */
	public static final String CLASSPATH_SCHEME = "classpath:";

	/** 命名空间目录后缀：把作用域目录和根下的固定目录 {@code xml} / {@code class} 隔开。 */
	public static final String DEFAULT_SUFFIX = "-default";

	/** 默认命名空间名：目录扁平落在根下。 */
	public static final String DEFAULT_SEGMENT = "default";

	public static final String XML = "xml";
	public static final String CLASS = "class";

	private static final Logger LOG = Logger.getLogger(MetaDirectories.class.getName());

	/** 生成根读链（{@code meta-data}）；classpath 根也在一起排队，保证“配置的 classpath”也能排在目录之前。 */
	private final List<Root> roots;

	/** 自定义根读链（{@code meta-data-custom}）：只读，优先级在前。 */
	private final List<Root> customRoots;

	/** 生成物写文件的落点：生成读链里第一个可写目录根；全是 classpath / 纯内存时为 {@code null}。 */
	private final Path writeDirectory;

	private MetaDirectories(List<Root> roots, List<Root> customRoots, Path writeDirectory) {
		this.roots = List.copyOf(roots);
		this.customRoots = List.copyOf(customRoots);
		this.writeDirectory = writeDirectory;
	}

	// ------------------------------------------------------------------
	// 构造：约定链 / 显式根列表 / 纯 classpath / 纯内存
	// ------------------------------------------------------------------

	/** 约定链：生成 {@code /opt/meta-data > 工程内 meta-data > classpath:meta-data}，自定义同理（{@code meta-data-custom}）。 */
	public static MetaDirectories defaults() {
		return resolve(DEFAULT_ROOT, DEFAULT_CUSTOM_ROOT);
	}

	/**
	 * 单参入口：只配生成根，自定义根为空（不读自定义目录）。要同时配自定义目录用
	 * {@link #of(String, String)}。
	 */
	public static MetaDirectories of(String rootDirectory) {
		return resolve(rootDirectory, "");
	}

	/** 与 {@link #resolve(String, String)} 完全等价：生成根 + 自定义根。 */
	public static MetaDirectories of(String metaDirectory, String customDirectory) {
		return resolve(metaDirectory, customDirectory);
	}

	/** 只配生成根（自定义根为空），等价于 {@code resolve(configured, "")}。 */
	public static MetaDirectories resolve(String configured) {
		return resolve(configured, "");
	}

	/**
	 * 约定优于配置：生成根的值等于 {@value #DEFAULT_ROOT}、自定义根的值等于 {@value #DEFAULT_CUSTOM_ROOT}
	 * 时各自走系统 / 工程 / classpath 约定链；显式配了根列表就<b>只认这些根</b>，声明顺序即优先级。
	 * 空串表示这条链为空；两条链都为空即纯内存模式。
	 */
	public static MetaDirectories resolve(String configuredMeta, String configuredCustom) {
		List<Root> roots = resolveChain(configuredMeta, DEFAULT_ROOT, MetaDirectories::defaultConventionChain);
		List<Root> customRoots = resolveChain(configuredCustom, DEFAULT_CUSTOM_ROOT,
				MetaDirectories::customConventionChain);
		return new MetaDirectories(roots, customRoots, selectWriteDirectory(roots));
	}

	/** 只读 classpath：生成与自定义两条 chain 各取默认 classpath 根，不写盘。 */
	public static MetaDirectories classpathOnly() {
		return new MetaDirectories(List.of(Root.classpath(CLASSPATH_ROOT)),
				List.of(Root.classpath(CLASSPATH_CUSTOM_ROOT)), null);
	}

	/** 纯内存：不读盘、不读 classpath、不写盘。 */
	public static MetaDirectories none() {
		return new MetaDirectories(List.of(), List.of(), null);
	}

	private static List<Root> resolveChain(String configured, String defaultName, Supplier<List<Root>> convention) {
		String value = trim(configured);
		if (value.isEmpty()) {
			return List.of();
		}
		if (!defaultName.equals(value)) {
			return List.copyOf(parse(value));
		}
		return convention.get();
	}

	// ------------------------------------------------------------------
	// 读链 / 写点
	// ------------------------------------------------------------------

	/** 是否纯内存模式（两条链都没有任何读根）。 */
	public boolean inMemory() {
		return this.roots.isEmpty() && this.customRoots.isEmpty();
	}

	/** 生成读链里的目录根（按优先级）。 */
	public List<Path> readDirectories() {
		return directoryRoots(this.roots);
	}

	/** 生成读链里的 classpath 资源根前缀（按优先级，不带前后斜杠）。 */
	public List<String> classpathRoots() {
		return classpathRoots(this.roots);
	}

	/** 自定义读链里的目录根（按优先级）；框架只读、绝不写。 */
	public List<Path> customReadDirectories() {
		return directoryRoots(this.customRoots);
	}

	/**
	 * 自定义链上所有磁盘根的 {@code {根}/xml} 目录（不分命名空间、不套 {@code -default}），
	 * 供「XML 文件路径驱动」的自定义查询按相对路径定位文件。
	 */
	public List<Path> customXmlRootDirectories() {
		List<Path> directories = new ArrayList<>(this.customRoots.size());
		for (Root root : this.customRoots) {
			if (!root.isClasspath()) {
				directories.add(root.directory().resolve(XML));
			}
		}
		return List.copyOf(directories);
	}

	/** 自定义链上所有 classpath 根的 {@code {根}/xml} 前缀（不分命名空间、不套 {@code -default}）。 */
	public List<String> customXmlClasspathRoots() {
		List<String> prefixes = new ArrayList<>(this.customRoots.size());
		for (Root root : this.customRoots) {
			if (root.isClasspath()) {
				prefixes.add(joinPath(normalizePrefix(root.classpathPrefix()), XML));
			}
		}
		return List.copyOf(prefixes);
	}

	/** 自定义读链里的 classpath 资源根前缀（按优先级，不带前后斜杠）。 */
	public List<String> customClasspathRoots() {
		return classpathRoots(this.customRoots);
	}

	/** 写文件的落点（生成链第一个可写目录根）；没有可写目录根时返回 {@code null}。 */
	public Path writeDirectory() {
		return this.writeDirectory;
	}

	/** 生成链是否有可写目录根（纯内存 / classpath 恒为 false）。 */
	public boolean writable() {
		return this.writeDirectory != null;
	}

	private static List<Path> directoryRoots(List<Root> chain) {
		return chain.stream().filter(root -> !root.isClasspath()).map(Root::directory).toList();
	}

	private static List<String> classpathRoots(List<Root> chain) {
		return chain.stream().filter(Root::isClasspath).map(Root::classpathPrefix).toList();
	}

	// ------------------------------------------------------------------
	// 目录段
	// ------------------------------------------------------------------

	/** 命名空间目录段：名字后面固定加 {@value #DEFAULT_SUFFIX}；已经带后缀的不再重复加。 */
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

	/**
	 * 是否默认命名空间：{@code default}（含 {@code default-default} 写法或空白）。
	 * 默认命名空间扁平落在根下，不再套 {@code -default}。
	 */
	public static boolean isDefaultNamespace(String namespace) {
		if (namespace == null || namespace.isBlank()) {
			return true;
		}
		String safe = safeFileName(namespace.trim());
		return safe.equals(DEFAULT_SEGMENT) || safe.equals(DEFAULT_SEGMENT + DEFAULT_SUFFIX);
	}

	/** 作用域相对类型目录的分层段：非默认命名空间是 {@code [命名空间段]}，默认命名空间为空（扁平）。 */
	private static String[] scopeSegments(String namespace) {
		return isDefaultNamespace(namespace) ? new String[0] : new String[] { namespaceSegment(namespace) };
	}

	/** 按若干路径段展开一个根。 */
	private static Path resolve(Path base, String... segments) {
		Path path = base;
		for (String segment : segments) {
			path = path.resolve(segment);
		}
		return path;
	}

	// ------------------------------------------------------------------
	// 生成目录（meta-data）
	// ------------------------------------------------------------------

	/**
	 * 框架生成的默认语句目录（写点）：{@code {写根}/xml}；业务命名空间套一层
	 * {@code {命名空间}-default}，即 {@code {写根}/xml/{命名空间}-default}。
	 */
	public Path autoXmlDirectory(String namespace) {
		return generatedDirectory(namespace, XML);
	}

	/** 框架生成的默认语句目录（全部生成读根，按优先级）。 */
	public List<Path> autoXmlDirectories(String namespace) {
		return directories(this.roots, namespace, XML);
	}

	/**
	 * 框架生成的 MetaClass 定义目录（写点）：{@code {写根}/class}，其下按 {@code {包路径}/{表名}.json}
	 * 放置定义文件；业务命名空间套一层 {@code {写根}/class/{命名空间}-default}。
	 */
	public Path classDirectory(String namespace) {
		return generatedDirectory(namespace, CLASS);
	}

	/** 框架生成的 MetaClass 定义目录（全部生成读根，按优先级）。 */
	public List<Path> classDirectories(String namespace) {
		return directories(this.roots, namespace, CLASS);
	}

	private Path generatedDirectory(String namespace, String kind) {
		if (this.writeDirectory == null) {
			return null;
		}
		return resolve(this.writeDirectory.resolve(kind), scopeSegments(namespace));
	}

	// ------------------------------------------------------------------
	// 自定义目录（meta-data-custom）：框架只读
	// ------------------------------------------------------------------

	/**
	 * 用户手写语句目录（自定义链第一个目录根）：{@code {自定义根}/xml}[/{命名空间}-default]。
	 * 框架只读、绝不写入；这里只用于定位 / 诊断 / 测试预置手写文件。纯 classpath / 无自定义根返回 {@code null}。
	 */
	public Path customXmlDirectory(String namespace) {
		return customDirectory(namespace, XML);
	}

	/** 用户手写语句目录（全部自定义目录根，按优先级）。 */
	public List<Path> customXmlDirectories(String namespace) {
		return directories(this.customRoots, namespace, XML);
	}

	/**
	 * 用户手写 MetaClass 定义目录（自定义链第一个目录根）：{@code {自定义根}/class}[/{命名空间}-default]，
	 * 其下按 {@code {包路径}/{表名}.json} 放置定义文件（兼容旧扁平 {@code {表名}.json}）。
	 */
	public Path customClassDirectory(String namespace) {
		return customDirectory(namespace, CLASS);
	}

	/** 用户手写 MetaClass 定义目录（全部自定义目录根，按优先级）。 */
	public List<Path> customClassDirectories(String namespace) {
		return directories(this.customRoots, namespace, CLASS);
	}

	private Path customDirectory(String namespace, String kind) {
		for (Root root : this.customRoots) {
			if (!root.isClasspath()) {
				return resolve(root.directory().resolve(kind), scopeSegments(namespace));
			}
		}
		return null;
	}

	private static List<Path> directories(List<Root> chain, String namespace, String kind) {
		List<Path> directories = new ArrayList<>(chain.size());
		for (Root root : chain) {
			if (root.isClasspath()) {
				continue;
			}
			directories.add(resolve(root.directory().resolve(kind), scopeSegments(namespace)));
		}
		return List.copyOf(directories);
	}

	/** 定义读链（全部读根，按优先级）：使用方手写的自定义 class 在前，框架生成的 class 在后。 */
	public List<Path> definitionDirectories(String namespace) {
		List<Path> directories = new ArrayList<>();
		directories.addAll(customClassDirectories(namespace));
		directories.addAll(classDirectories(namespace));
		return List.copyOf(directories);
	}

	// ------------------------------------------------------------------
	// classpath 资源路径
	// ------------------------------------------------------------------

	/** 生成 chain 上框架语句的 classpath 资源路径（按优先级）：{@code {根}/xml[/{命名空间}-default]/{表名}.xml}。 */
	public List<String> autoXmlResources(String namespace, String table) {
		return xmlResources(this.roots, namespace, table);
	}

	/** 自定义 chain 上手写语句的 classpath 资源路径（按优先级）：{@code {根}/xml[/{命名空间}-default]/{表名}.xml}。 */
	public List<String> customXmlResources(String namespace, String table) {
		return xmlResources(this.customRoots, namespace, table);
	}

	private static List<String> xmlResources(List<Root> chain, String namespace, String table) {
		List<String> resources = new ArrayList<>(chain.size());
		String file = "/" + safeFileName(table) + ".xml";
		for (Root root : chain) {
			if (!root.isClasspath()) {
				continue;
			}
			resources.add(joinPath(joinPath(normalizePrefix(root.classpathPrefix()), XML), scopeSegments(namespace))
					+ file);
		}
		return List.copyOf(resources);
	}

	/** 生成 chain 上的实体定义根 {@code {根}/class[/{命名空间}-default]}，按优先级。 */
	public List<String> classClasspathPrefixes(String namespace) {
		return classpathPrefixes(this.roots, namespace);
	}

	/** 自定义 chain 上的实体定义根 {@code {根}/class[/{命名空间}-default]}，按优先级。 */
	public List<String> customClassClasspathPrefixes(String namespace) {
		return classpathPrefixes(this.customRoots, namespace);
	}

	private static List<String> classpathPrefixes(List<Root> chain, String namespace) {
		List<String> prefixes = new ArrayList<>(chain.size());
		for (Root root : chain) {
			if (!root.isClasspath()) {
				continue;
			}
			prefixes.add(joinPath(joinPath(normalizePrefix(root.classpathPrefix()), CLASS), scopeSegments(namespace)));
		}
		return List.copyOf(prefixes);
	}

	/** 定义 classpath 读链（按优先级）：使用方自定义 class 在前，框架生成的 class 在后。 */
	public List<String> definitionClasspathPrefixes(String namespace) {
		List<String> prefixes = new ArrayList<>();
		prefixes.addAll(customClassClasspathPrefixes(namespace));
		prefixes.addAll(classClasspathPrefixes(namespace));
		return List.copyOf(prefixes);
	}

	private static String joinPath(String base, String... segments) {
		StringBuilder out = new StringBuilder(base);
		for (String segment : segments) {
			out.append('/').append(segment);
		}
		return out.toString();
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
		if (inMemory()) {
			return "MetaDirectories(in-memory)";
		}
		return "MetaDirectories" + this.roots
				+ (this.customRoots.isEmpty() ? "" : ", custom=" + this.customRoots);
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

	private static List<Root> defaultConventionChain() {
		List<Root> roots = new ArrayList<>();
		Path system = systemRoot();
		if (Files.isDirectory(system)) {
			addRoot(roots, Root.directory(system));
		}
		addRoot(roots, Root.directory(Paths.get(DEFAULT_ROOT)));
		addRoot(roots, Root.classpath(CLASSPATH_ROOT));
		return roots;
	}

	private static List<Root> customConventionChain() {
		List<Root> roots = new ArrayList<>();
		Path system = customSystemRoot();
		if (Files.isDirectory(system)) {
			addRoot(roots, Root.directory(system));
		}
		addRoot(roots, Root.directory(Paths.get(DEFAULT_CUSTOM_ROOT)));
		addRoot(roots, Root.classpath(CLASSPATH_CUSTOM_ROOT));
		return roots;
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

	/** 系统级生成目录（默认 {@value #SYSTEM_ROOT}，可用 {@value #SYSTEM_ROOT_PROPERTY} 覆盖）。 */
	private static Path systemRoot() {
		String configured = trim(System.getProperty(SYSTEM_ROOT_PROPERTY));
		return Paths.get(configured.isEmpty() ? SYSTEM_ROOT : configured);
	}

	/** 系统级自定义目录：与 {@link #systemRoot()} 同父目录，目录名后加 {@code -custom}（默认 {@code /opt/meta-data-custom}）。 */
	private static Path customSystemRoot() {
		Path system = systemRoot();
		Path name = system.getFileName();
		return system.resolveSibling((name == null ? DEFAULT_CUSTOM_ROOT : name.toString()) + "-custom");
	}

	/** 生成链落点：读链里第一个“可创建 / 可写”的目录；全部存在但只读时返回 {@code null}（改走内存）。 */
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