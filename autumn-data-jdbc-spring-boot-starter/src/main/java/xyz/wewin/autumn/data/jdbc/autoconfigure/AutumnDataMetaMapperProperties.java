package xyz.wewin.autumn.data.jdbc.autoconfigure;

import java.util.LinkedHashSet;
import java.util.Set;

import org.springframework.boot.context.properties.ConfigurationProperties;

import xyz.wewin.autumn.data.meta.jdbc.support.MetaCache;

/**
 * 动态表 CRUD 配置（前缀 {@code autumn.data.meta.mapper}）。
 */
@ConfigurationProperties(prefix = "autumn.data.meta.mapper")
public class AutumnDataMetaMapperProperties {

	/** 是否安装 {@code MetaMapper} 静态门面（默认开启）。 */
	private boolean enabled = true;

	/** 默认池名；{@code MetaMapper} 的静态方法走这个池。 */
	private String defaultPoolName = "default";

	/** {@code findList} 未显式限行时的默认上限。 */
	private int defaultListLimit = 1000;

	/**
	 * 逻辑删除列名（大小写不敏感）：命中后查询自动追加 {@code = 0}。
	 * 设为空集合可关闭自动识别。
	 */
	private Set<String> logicDeleteColumns = new LinkedHashSet<>(
			Set.of("deleted_flag", "del_flag", "is_deleted"));

	/**
	 * 系统生成根目录配置（默认 {@code meta-data}）：框架运行时自动生成的产物固定落在
	 * {@code {根}/xml/}（生成的默认语句 XML）与 {@code {根}/class/}（生成的 MetaClass 定义 JSON），
	 * 业务命名空间套在类型目录下（{@code xml/{命名空间}-default/}、{@code class/{命名空间}-default/}）；默认命名空间扁平。
	 * 不按数据源分层：读写池连的是同一套库，共用同一份文件。
	 * 支持逗号 / 分号分隔多根与 {@code classpath:} 前缀。
	 * 约定优于配置：值为默认 {@code meta-data} 时走
	 * 「/opt/meta-data > 工程内 meta-data > classpath」约定链；显式配了根列表就完全按声明顺序，
	 * 不再追加约定项（自定义优先，且不会被 /opt 压过）；写入落第一个可写根，/opt 可写时同样可写。
	 * 空串表示不再读写生成目录。
	 */
	private String metaDirectory = "meta-data";

	/**
	 * 用户自定义（手写）根目录配置（默认 {@code meta-data-custom}）：与 {@link #metaDirectory} 结构同构，
	 * 根下同样是 {@code xml/}（手写语句 XML）与 {@code class/}（手写 MetaClass 定义 JSON），
	 * 业务命名空间同样套在类型目录下（{@code xml/{命名空间}-default/}、{@code class/{命名空间}-default/}）；
	 * 默认命名空间扁平。框架只读、绝不改写；读优先级在前——同 id 语句 / 同路径定义覆盖生成目录里的版本。
	 * 支持逗号 / 分号分隔多根与 {@code classpath:} 前缀。
	 * 约定优于配置：值为默认 {@code meta-data-custom} 时走
	 * 「/opt/meta-data-custom > 工程内 meta-data-custom > classpath」约定链；显式配了就完全按声明顺序，
	 * 不再追加约定项；空串表示不读自定义目录。
	 */
	private String customDirectory = "meta-data-custom";

	/**
	 * 生成的语句 XML（{@code xml/}）/ MetaClass 定义 JSON（{@code class/}）缺失时是否按表结构生成一份模板。
	 * 关掉它只影响「落盘」，默认语句与表结构仍照常在内存里工作。
	 */
	private boolean generateFiles = true;

	/**
	 * 按表缓存（表结构快照 / 动态实体 / 执行计划）各自的条目上限，默认一万张表。
	 * 触顶按 LRU 淘汰冷表，下次访问自动重建，内存不随表数量无限增长。
	 */
	private int tableCacheSize = MetaCache.DEFAULT_MAXIMUM_SIZE;

	/**
	 * 语句 XML 解析结果的缓存上限，默认 1000 张表；生成文件与自定义手写文件分开计数。
	 * 淘汰后下次访问重新从磁盘读取，磁盘文件是唯一真源，便于人工调整 SQL。
	 */
	private int statementCacheSize = 1000;

	public boolean isEnabled() {
		return this.enabled;
	}

	public void setEnabled(boolean enabled) {
		this.enabled = enabled;
	}

	public String getDefaultPoolName() {
		return this.defaultPoolName;
	}

	public void setDefaultPoolName(String defaultPoolName) {
		this.defaultPoolName = defaultPoolName;
	}

	public int getDefaultListLimit() {
		return this.defaultListLimit;
	}

	public void setDefaultListLimit(int defaultListLimit) {
		this.defaultListLimit = defaultListLimit;
	}

	public Set<String> getLogicDeleteColumns() {
		return this.logicDeleteColumns;
	}

	public void setLogicDeleteColumns(Set<String> logicDeleteColumns) {
		this.logicDeleteColumns = logicDeleteColumns;
	}

	public String getMetaDirectory() {
		return this.metaDirectory;
	}

	public void setMetaDirectory(String metaDirectory) {
		this.metaDirectory = metaDirectory;
	}

	public String getCustomDirectory() {
		return this.customDirectory;
	}

	public void setCustomDirectory(String customDirectory) {
		this.customDirectory = customDirectory;
	}

	public boolean isGenerateFiles() {
		return this.generateFiles;
	}

	public void setGenerateFiles(boolean generateFiles) {
		this.generateFiles = generateFiles;
	}

	public int getTableCacheSize() {
		return this.tableCacheSize;
	}

	public void setTableCacheSize(int tableCacheSize) {
		this.tableCacheSize = tableCacheSize;
	}

	public int getStatementCacheSize() {
		return this.statementCacheSize;
	}

	public void setStatementCacheSize(int statementCacheSize) {
		this.statementCacheSize = statementCacheSize;
	}

}
