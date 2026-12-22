package xyz.wewin.autumn.data.meta.jdbc.metadata;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

import com.jayway.jsonpath.Configuration;

import xyz.wewin.autumn.data.common.meta.MetaClass;
import xyz.wewin.autumn.data.common.meta.MetaProperty;
import xyz.wewin.autumn.data.common.meta.MetaType;
import xyz.wewin.autumn.data.meta.jdbc.MetaSqlException;
import xyz.wewin.autumn.data.meta.jdbc.support.MetaCache;
import xyz.wewin.autumn.data.meta.jdbc.support.MetaCaches;
import xyz.wewin.autumn.data.meta.jdbc.support.MetaClassNames;
import xyz.wewin.autumn.data.meta.jdbc.support.MetaDirectories;

/**
 * 实体定义仓库：读链 = 使用方手写的自定义目录 {@code meta-data-custom/class/...}（默认命名空间扁平，
 * 业务命名空间为 {@code meta-data-custom/class/{命名空间}-default/...}）在前，框架生成的
 * {@code meta-data/class/...} 在后；生成的模板落 {@code meta-data/class/}，自定义文件框架只读。
 *
 * <p>定义里描述的是表结构、列类型与业务语义，与连哪个数据源无关，所以目录只按命名空间分层，
 * 读写池共用同一份定义。</p>
 *
 * <p>数据库元数据是事实，这份 JSON 是使用方对事实的<b>解释</b>：列的 Java 类型、谁是主键、
 * 哪个是逻辑删除列、投影顺序都可以在这里定下来而不用改表。合并规则是
 * <b>定义里出现的字段以定义为准，定义里没写的字段用库补齐</b>。</p>
 *
 * <h2>两种寻址方式</h2>
 * <ul>
 *   <li><b>按表</b>：{@code class/{namespace}/{表名}.json} 优先，兼容扁平 {@code class/{表名}.json}；
 *       这个文件同时承担“类定义 + 表结构解释”两个职责，由 {@link #apply(MetaTable)} 合并。</li>
 *   <li><b>按全称</b>：MetaClass 全称 = {@code namespace + "." + name}（如 {@code PUBLIC.DEMO_ORDER}），
 *       文件路径按标准 Java 包的约定把点换成目录：{@code class/PUBLIC/DEMO_ORDER.json}
 *       （自定义目录 {@code meta-data-custom/class/PUBLIC/DEMO_ORDER.json} 优先于生成目录
 *       {@code meta-data/class/PUBLIC/DEMO_ORDER.json}）；同时兼容同目录下不带包路径的 {@code DEMO_ORDER.json}。</li>
 * </ul>
 *
 * <p>手写的自定义文件由使用方维护，框架只读；生成的 {@code meta-data/class/} 文件<b>只在缺失时按库结构生成一份模板</b>、
 * 之后永不重写。定义里的列在库里不存在时丢弃并告警。解析结果按「文件 + 修改时间 + 大小」进有界 LRU，
 * 改过下次就生效，不重启。</p>
 */
public final class MetaModelStore {

	private static final Logger LOG = Logger.getLogger(MetaModelStore.class.getName());

	private static final String SUFFIX = ".json";

	/** 实体定义目录（读链，按优先级）。 */
	private final List<Path> readDirectories;

	/** classpath 上的实体定义根（自定义 {@code meta-data-custom/class} 在前、生成 {@code meta-data/class} 在后，按优先级）。 */
	private final List<String> classpathPrefixes;

	/** 生成模板的落点：生成链第一个可写目录根的 class 目录。 */
	private final Path writeDirectory;

	private final boolean generateFiles;

	private final ClassLoader classLoader;

	private final MetaCache<String, Map<String, Object>> definitions;

	/**
	 * 单目录兼容构造：只读 / 只写这一个定义目录，不叠加 classpath。
	 *
	 * @param directory     定义目录（{@code .../class}）；{@code null} 表示不读不写
	 * @param generateFiles 目录里没有该表定义时是否按库结构生成一份模板
	 * @param maximumSize   定义条目上限
	 */
	public MetaModelStore(Path directory, boolean generateFiles, int maximumSize) {
		this(directory == null ? List.of() : List.of(directory), List.of(), directory, generateFiles, maximumSize,
				defaultClassLoader());
	}

	/**
	 * 读链构造：按 {@link MetaDirectories} 的根顺序读定义，写落第一个可写根。
	 *
	 * @param directories   读链
	 * @param namespace     命名空间段
	 * @param generateFiles 缺失时是否生成模板
	 * @param maximumSize   定义条目上限
	 * @param classLoader   读 classpath 定义用；{@code null} 时取线程上下文加载器
	 */
	public MetaModelStore(MetaDirectories directories, String namespace, boolean generateFiles, int maximumSize,
			ClassLoader classLoader) {
		// 读链：手写自定义 class 优先，其后是框架生成的 class；生成模板落 meta-data/class/。
		this(directories == null ? List.of() : directories.definitionDirectories(namespace),
				directories == null ? List.of() : directories.definitionClasspathPrefixes(namespace),
				directories == null ? null : directories.classDirectory(namespace), generateFiles,
				maximumSize, classLoader);
	}

	private MetaModelStore(List<Path> readDirectories, List<String> classpathPrefixes, Path writeDirectory,
			boolean generateFiles, int maximumSize, ClassLoader classLoader) {
		this.readDirectories = List.copyOf(readDirectories);
		this.classpathPrefixes = List.copyOf(classpathPrefixes);
		this.writeDirectory = writeDirectory;
		this.generateFiles = generateFiles;
		this.classLoader = classLoader == null ? defaultClassLoader() : classLoader;
		this.definitions = MetaCaches.lru(maximumSize);
	}

	/** 纯内存：没有定义文件，表结构完全以数据库为准。 */
	public static MetaModelStore none() {
		return new MetaModelStore(List.of(), List.of(), null, false, 16, defaultClassLoader());
	}

	/** 把库结构快照与该表的定义合并成最终快照。 */
	public MetaTable apply(MetaTable fromDatabase) {
		Located located = locateForTable(fromDatabase.name(), fromDatabase.schema());
		if (located == null) {
			Path generated = generateTemplate(fromDatabase);
			if (generated == null) {
				return fromDatabase;
			}
			located = locate(generated, normalize(fromDatabase.name()) + '@' + generated);
		}
		return located == null || located.definition() == null ? fromDatabase
				: merged(fromDatabase, located.definition());
	}

	/**
	 * 按 MetaClass 全称取一份独立定义（不依赖数据库、不合并表结构）。
	 *
	 * <p>解析顺序：包路径文件（先自定义 class 后生成的 class）→ 兼容同目录下不带包路径的 {类名}.json。
	 * 找不到返回 {@link Optional#empty()}，由调用方决定回退到 Java 类还是报错。</p>
	 */
	public Optional<MetaClass> definition(String fullyQualifiedName) {
		MetaClassNames.Fqn fqn = MetaClassNames.parse(fullyQualifiedName);
		Located located = locateDefinition(fqn);
		if (located == null || located.definition() == null) {
			return Optional.empty();
		}
		return Optional.of(metaClassOf(fqn, located.definition(),
				located.file() == null ? "classpath" : located.file().toString()));
	}

	/** 丢掉解析结果（定义文件本身不会被重写）。 */
	public void refresh(String tableName) {
		String marker = normalize(tableName) + SUFFIX;
		this.definitions.invalidateIf(key -> key.startsWith("table:" + normalize(tableName) + '@')
				|| key.toLowerCase(Locale.ROOT).contains("/" + marker));
	}

	public void refreshAll() {
		this.definitions.invalidateAll();
	}

	public long size() {
		return this.definitions.estimatedSize();
	}

	/** 该表的定义文件路径（规范布局，写点）；纯内存模式返回 {@code null}。 */
	public Path file(String tableName) {
		return this.writeDirectory == null ? null
				: this.writeDirectory.resolve(MetaDirectories.safeFileName(tableName) + SUFFIX);
	}

	// ------------------------------------------------------------------
	// 定义寻址：按表 / 按全称
	// ------------------------------------------------------------------

	private Located locateForTable(String tableName, String namespace) {
		List<Candidate> candidates = new ArrayList<>();
		String table = MetaDirectories.safeFileName(tableName);
		for (Path directory : this.readDirectories) {
			if (namespace != null && !namespace.isBlank()) {
				candidates.add(new Candidate(directory.resolve(MetaClassNames.pathPrefix(namespace))
						.resolve(table + SUFFIX), null));
			}
			candidates.add(new Candidate(directory.resolve(table + SUFFIX), null));
		}
		for (String prefix : this.classpathPrefixes) {
			if (namespace != null && !namespace.isBlank()) {
				candidates.add(new Candidate(null, prefix + "/" + MetaClassNames.pathPrefix(namespace) + "/"
						+ table + SUFFIX));
			}
			candidates.add(new Candidate(null, prefix + "/" + table + SUFFIX));
		}
		return first(candidates, normalize(tableName), null);
	}

	private Located locateDefinition(MetaClassNames.Fqn fqn) {
		List<Candidate> candidates = new ArrayList<>();
		String path = MetaClassNames.path(fqn, SUFFIX);
		String legacy = MetaDirectories.safeFileName(fqn.simpleName()) + SUFFIX;
		for (Path directory : this.readDirectories) {
			candidates.add(new Candidate(directory.resolve(path), null));
			candidates.add(new Candidate(directory.resolve(legacy), null));
		}
		for (String prefix : this.classpathPrefixes) {
			candidates.add(new Candidate(null, prefix + "/" + path));
			candidates.add(new Candidate(null, prefix + "/" + legacy));
		}
		// 旧布局只按文件名找，必须再核对文件里声明的全称：同名但不同包的类不能被误认。
		return first(candidates, "fqn:" + fqn.value(), definition -> declaredFqn(definition, fqn)
				.equalsIgnoreCase(fqn.value()));
	}

	private Located first(List<Candidate> candidates, String cachePrefix,
			java.util.function.Predicate<Map<String, Object>> filter) {
		for (Candidate candidate : candidates) {
			if (candidate.file() != null) {
				if (!Files.isRegularFile(candidate.file())) {
					continue;
				}
				String key = cachePrefix + '@' + candidate.file() + '@' + stamp(candidate.file());
				Map<String, Object> definition = read(candidate.file(), key);
				if (definition != null && (filter == null || filter.test(definition))) {
					return new Located(candidate.file(), definition);
				}
			}
			else if (candidate.resource() != null) {
				URL url = this.classLoader.getResource(candidate.resource());
				if (url == null) {
					continue;
				}
				String key = cachePrefix + "@classpath:" + candidate.resource();
				Map<String, Object> definition = readResource(url, candidate.resource(), key);
				if (definition != null && (filter == null || filter.test(definition))) {
					return new Located(null, definition);
				}
			}
		}
		return null;
	}

	/** 文件里声明的全称；没写 name / namespace 时用路径反推。 */
	private static String declaredFqn(Map<String, Object> definition, MetaClassNames.Fqn fqn) {
		String name = text(definition.get("name"));
		String namespace = text(definition.get("namespace"));
		return MetaClassNames.join(namespace == null || namespace.isBlank() ? fqn.packageName() : namespace,
				name == null || name.isBlank() ? fqn.simpleName() : name);
	}

	private Located locate(Path file, String key) {
		if (file == null || !Files.isRegularFile(file)) {
			return null;
		}
		Map<String, Object> definition = read(file, key);
		return definition == null ? null : new Located(file, definition);
	}

	/** 生成一份定义模板：规范布局 {@code class/{包路径}/{表名}.json}；已存在就不动。 */
	private Path generateTemplate(MetaTable fromDatabase) {
		if (!this.generateFiles || this.writeDirectory == null) {
			return null;
		}
		Path file = this.writeDirectory
				.resolve(MetaClassNames.pathPrefix(fromDatabase.schema()))
				.resolve(MetaDirectories.safeFileName(fromDatabase.name()) + SUFFIX);
		if (Files.isRegularFile(file)) {
			return file;
		}
		try {
			Files.createDirectories(file.getParent());
			Files.writeString(file, toJson(fromDatabase), StandardCharsets.UTF_8);
			return file;
		}
		catch (IOException ex) {
			LOG.log(Level.WARNING, "failed to write entity definition ''{0}''; using database metadata only",
					new Object[] { file, ex });
			return null;
		}
	}

	// ------------------------------------------------------------------
	// 合并：定义优先，缺字段用库补齐
	// ------------------------------------------------------------------

	private static MetaTable merged(MetaTable fromDatabase, Map<String, Object> definition) {
		Map<String, MetaProperty> byName = new LinkedHashMap<>();
		for (MetaProperty column : fromDatabase.columns()) {
			byName.put(normalize(column.getName()), column);
		}
		List<MetaProperty> merged = new ArrayList<>(fromDatabase.columns().size());
		Set<String> taken = new LinkedHashSet<>();
		for (Map<String, Object> declared : declaredProperties(definition)) {
			String name = text(declared.get("name"));
			MetaProperty column = name == null ? null : byName.get(normalize(name));
			if (column == null) {
				LOG.log(Level.WARNING, "entity definition for table ''{0}'' declares column ''{1}'' that the "
						+ "database does not have; the declaration is ignored",
						new Object[] { fromDatabase.name(), name });
				continue;
			}
			if (!taken.add(normalize(name))) {
				continue;
			}
			merged.add(override(column, declared));
		}
		for (MetaProperty column : fromDatabase.columns()) {
			if (!taken.contains(normalize(column.getName()))) {
				merged.add(column);
			}
		}
		MetaClass metaClass = new MetaClass();
		// 顶层就是类定义：name 必须与物理表一致（不一致只告警，防止 SQL 指错表），
		// namespace / metaType 按定义覆盖；comment 是给使用方看的说明，框架忽略。
		String declaredName = text(definition.get("name"));
		if (declaredName != null && !normalize(declaredName).equals(normalize(fromDatabase.name()))) {
			LOG.log(Level.WARNING, "entity definition name ''{0}'' differs from table ''{1}'; table name wins",
					new Object[] { declaredName, fromDatabase.name() });
		}
		metaClass.setName(fromDatabase.name());
		String declaredNamespace = text(definition.get("namespace"));
		metaClass.setNamespace(declaredNamespace == null ? fromDatabase.schema() : declaredNamespace);
		metaClass.setMetaType(metaType(definition));
		metaClass.setProperties(merged);
		return new MetaTable(metaClass, logicDeleteColumn(definition, merged, fromDatabase.logicDeleteColumn()));
	}

	/** 独立定义 → 可用的 MetaClass：属性按 JSON 声明完整建出来，不等数据库补齐。 */
	private static MetaClass metaClassOf(MetaClassNames.Fqn fqn, Map<String, Object> definition, String location) {
		MetaClass metaClass = new MetaClass();
		String declaredName = text(definition.get("name"));
		String declaredNamespace = text(definition.get("namespace"));
		metaClass.setName(declaredName == null || declaredName.isBlank() ? fqn.simpleName() : declaredName);
		metaClass.setNamespace(declaredNamespace == null || declaredNamespace.isBlank() ? fqn.packageName()
				: declaredNamespace);
		metaClass.setMetaType(metaType(definition));
		metaClass.setProperties(properties(definition));
		String declared = MetaClassNames.join(metaClass.getNamespace(), metaClass.getName());
		if (!declared.equalsIgnoreCase(fqn.value())) {
			LOG.log(Level.WARNING, "meta-class definition ''{0}'' declares ''{1}', which does not match its "
					+ "file path; the declaration is used", new Object[] { location, declared });
		}
		return metaClass;
	}

	private static List<MetaProperty> properties(Map<String, Object> definition) {
		List<MetaProperty> properties = new ArrayList<>();
		for (Map<String, Object> declared : declaredProperties(definition)) {
			String name = text(declared.get("name"));
			if (name == null || name.isBlank()) {
				LOG.log(Level.WARNING, "meta-class definition declares a property without a name; ignored");
				continue;
			}
			MetaProperty property = new MetaProperty();
			property.setName(name);
			property.setType(text(declared.get("type")));
			property.setTypeName(text(declared.get("typeName")));
			property.setJdbcType(number(declared.get("jdbcType"), java.sql.Types.VARCHAR));
			property.setSqlTypeName(text(declared.get("sqlTypeName")));
			property.setNullable(!Boolean.FALSE.equals(declared.get("nullable")));
			property.setPrimaryKey(Boolean.TRUE.equals(declared.get("primaryKey")));
			property.setAutoIncrement(Boolean.TRUE.equals(declared.get("autoIncrement")));
			property.setDefaultValue(text(declared.get("defaultValue")));
			properties.add(property);
		}
		return properties;
	}

	private static MetaType metaType(Map<String, Object> definition) {
		String declared = text(definition.get("metaType"));
		if (declared == null || declared.isBlank()) {
			return MetaType.META_TYPE_ENTITY;
		}
		try {
			return MetaType.of(declared);
		}
		catch (IllegalArgumentException ex) {
			LOG.log(Level.WARNING, "entity definition has unknown metaType ''{0}'; ENTITY is used", declared);
			return MetaType.META_TYPE_ENTITY;
		}
	}

	/** 只覆盖定义里真的写了的键；没写的键保持库里的值。 */
	private static MetaProperty override(MetaProperty column, Map<String, Object> declared) {
		MetaProperty merged = copy(column);
		if (declared.containsKey("type")) {
			merged.setType(text(declared.get("type")));
		}
		if (declared.containsKey("typeName")) {
			merged.setTypeName(text(declared.get("typeName")));
		}
		if (declared.containsKey("jdbcType")) {
			merged.setJdbcType(number(declared.get("jdbcType"), merged.getJdbcType()));
		}
		if (declared.containsKey("sqlTypeName")) {
			merged.setSqlTypeName(text(declared.get("sqlTypeName")));
		}
		if (declared.containsKey("nullable")) {
			merged.setNullable(Boolean.TRUE.equals(declared.get("nullable")));
		}
		if (declared.containsKey("primaryKey")) {
			merged.setPrimaryKey(Boolean.TRUE.equals(declared.get("primaryKey")));
		}
		if (declared.containsKey("autoIncrement")) {
			merged.setAutoIncrement(Boolean.TRUE.equals(declared.get("autoIncrement")));
		}
		if (declared.containsKey("defaultValue")) {
			merged.setDefaultValue(text(declared.get("defaultValue")));
		}
		return merged;
	}

	private static MetaProperty copy(MetaProperty source) {
		MetaProperty copy = new MetaProperty();
		copy.setName(source.getName());
		copy.setType(source.getType());
		copy.setTypeName(source.getTypeName());
		copy.setJdbcType(source.getJdbcType());
		copy.setSqlTypeName(source.getSqlTypeName());
		copy.setNullable(source.isNullable());
		copy.setPrimaryKey(source.isPrimaryKey());
		copy.setAutoIncrement(source.isAutoIncrement());
		copy.setDefaultValue(source.getDefaultValue());
		return copy;
	}

	private static String logicDeleteColumn(Map<String, Object> definition, List<MetaProperty> columns,
			String fromDatabase) {
		String declared = text(definition.get("logicDeleteColumn"));
		if (declared == null || declared.isBlank()) {
			return fromDatabase;
		}
		for (MetaProperty column : columns) {
			if (normalize(column.getName()).equals(normalize(declared))) {
				return column.getName();
			}
		}
		LOG.log(Level.WARNING, "entity definition declares logic delete column ''{0}'' which is not a column"
				+ " of this table; falling back to the configured detection", declared);
		return fromDatabase;
	}

	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> declaredProperties(Map<String, Object> definition) {
		Object raw = definition.get("properties");
		if (raw == null) {
			return List.of();
		}
		if (!(raw instanceof List)) {
			throw new MetaSqlException("entity definition field 'properties' must be a JSON array");
		}
		List<Map<String, Object>> result = new ArrayList<>();
		for (Object item : (List<Object>) raw) {
			if (!(item instanceof Map)) {
				throw new MetaSqlException("entity definition property must be a JSON object");
			}
			result.add((Map<String, Object>) item);
		}
		return result;
	}

	// ------------------------------------------------------------------
	// 读写
	// ------------------------------------------------------------------

	private Map<String, Object> read(Path file, String key) {
		return this.definitions.get(key, ignored -> parse(readString(file), file.toString()));
	}

	private Map<String, Object> readResource(URL url, String resource, String key) {
		return this.definitions.get(key, ignored -> parse(readString(url, resource), "classpath:" + resource));
	}

	private static Map<String, Object> parse(String content, String location) {
		if (content == null) {
			return null;
		}
		Object parsed = Configuration.defaultConfiguration().jsonProvider().parse(content);
		if (!(parsed instanceof Map)) {
			throw new MetaSqlException("entity definition '" + location + "' must be a JSON object");
		}
		@SuppressWarnings("unchecked")
		Map<String, Object> definition = (Map<String, Object>) parsed;
		return definition;
	}

	private static String readString(Path file) {
		try {
			return Files.readString(file, StandardCharsets.UTF_8);
		}
		catch (IOException ex) {
			throw new MetaSqlException("failed to read entity definition '" + file + "'", ex);
		}
	}

	private static String readString(URL url, String resource) {
		try (InputStream input = url.openStream()) {
			return new String(input.readAllBytes(), StandardCharsets.UTF_8);
		}
		catch (IOException ex) {
			throw new MetaSqlException("failed to read entity definition 'classpath:" + resource + "'", ex);
		}
	}

	private static String stamp(Path file) {
		try {
			var attrs = Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class);
			return attrs.lastModifiedTime().toMillis() + ":" + attrs.size();
		}
		catch (IOException ex) {
			throw new MetaSqlException("failed to stat entity definition '" + file + "'", ex);
		}
	}

	/** 人类可读的定义模板：字段顺序与列顺序都按库里的来。 */
	static String toJson(MetaTable table) {
		StringBuilder out = new StringBuilder(512);
		out.append("{\n");
		out.append("  \"name\" : ").append(string(table.name())).append(",\n");
		out.append("  \"namespace\" : ").append(table.schema() == null ? "null" : string(table.schema())).append(",\n");
		out.append("  \"metaType\" : ").append(string(MetaType.META_TYPE_ENTITY.getCode())).append(",\n");
		out.append("  \"logicDeleteColumn\" : ")
				.append(table.logicDeleteColumn() == null ? "null" : string(table.logicDeleteColumn())).append(",\n");
		out.append("  \"comment\" : \"按表结构生成一次；只写你想改的键，其余以数据库为准\",\n");
		out.append("  \"properties\" : [\n");
		List<MetaProperty> columns = table.columns();
		for (int i = 0; i < columns.size(); i++) {
			MetaProperty column = columns.get(i);
			out.append("    { \"name\" : ").append(string(column.getName()))
					.append(", \"type\" : ").append(string(column.getType()))
					.append(", \"jdbcType\" : ").append(column.getJdbcType())
					.append(", \"sqlTypeName\" : ").append(string(column.getSqlTypeName()))
					.append(", \"nullable\" : ").append(column.isNullable())
					.append(", \"primaryKey\" : ").append(column.isPrimaryKey())
					.append(", \"autoIncrement\" : ").append(column.isAutoIncrement())
					.append(", \"defaultValue\" : ").append(string(column.getDefaultValue()))
					.append(" }").append(i < columns.size() - 1 ? "," : "").append('\n');
		}
		out.append("  ]\n");
		return out.append("}\n").toString();
	}

	private static String text(Object value) {
		return value == null ? null : String.valueOf(value);
	}

	private static int number(Object value, int fallback) {
		if (value instanceof Number number) {
			return number.intValue();
		}
		String text = text(value);
		if (text == null || text.isBlank()) {
			return fallback;
		}
		try {
			return Integer.parseInt(text.trim());
		}
		catch (NumberFormatException ex) {
			throw new MetaSqlException("entity definition field 'jdbcType' is not a number: " + text, ex);
		}
	}

	/** JSON 字符串字面量：控制字符与引号一律转义。 */
	private static String string(String value) {
		if (value == null) {
			return "null";
		}
		StringBuilder out = new StringBuilder(value.length() + 2).append('"');
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			switch (c) {
				case '"' -> out.append("\\\"");
				case '\\' -> out.append("\\\\");
				case '\n' -> out.append("\\n");
				case '\r' -> out.append("\\r");
				case '\t' -> out.append("\\t");
				default -> out.append(c < 0x20 ? String.format("\\u%04x", (int) c) : c);
			}
		}
		return out.append('"').toString();
	}

	// ------------------------------------------------------------------
	// 内部
	// ------------------------------------------------------------------

	private record Candidate(Path file, String resource) {
	}

	private record Located(Path file, Map<String, Object> definition) {
	}

	private static ClassLoader defaultClassLoader() {
		ClassLoader loader = Thread.currentThread().getContextClassLoader();
		return loader == null ? MetaModelStore.class.getClassLoader() : loader;
	}

	private static String normalize(String name) {
		return name == null ? "" : name.toLowerCase(Locale.ROOT);
	}
}
