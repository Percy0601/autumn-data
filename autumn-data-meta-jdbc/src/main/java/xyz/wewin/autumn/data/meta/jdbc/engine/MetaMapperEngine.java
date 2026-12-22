package xyz.wewin.autumn.data.meta.jdbc.engine;

import java.util.Map;
import java.util.function.Function;

import javax.sql.DataSource;

import xyz.wewin.autumn.data.common.datasource.MetaDataSource;
import xyz.wewin.autumn.data.common.dialect.Dialect;
import xyz.wewin.autumn.data.common.dialect.DialectResolver;
import xyz.wewin.autumn.data.jdbc.runtime.AutumnJdbc;
import xyz.wewin.autumn.data.jdbc.runtime.ConnectionSource;
import xyz.wewin.autumn.data.jdbc.runtime.JdbcConnectionSource;
import xyz.wewin.autumn.data.jdbc.runtime.PerThreadConnectionSource;
import xyz.wewin.autumn.data.meta.jdbc.MetaSqlException;
import xyz.wewin.autumn.data.meta.jdbc.entity.MetaEntityRegistry;
import xyz.wewin.autumn.data.meta.jdbc.metadata.MetaModelStore;
import xyz.wewin.autumn.data.meta.jdbc.metadata.MetaTableRegistry;
import xyz.wewin.autumn.data.meta.jdbc.sql.MetaPlanCache;
import xyz.wewin.autumn.data.meta.jdbc.sql.MetaSqlFileStore;
import xyz.wewin.autumn.data.meta.jdbc.sql.MetaSqlGenerator;
import xyz.wewin.autumn.data.meta.jdbc.support.MetaCache;
import xyz.wewin.autumn.data.meta.jdbc.support.MetaCaches;
import xyz.wewin.autumn.data.meta.jdbc.support.MetaDirectories;

/**
 * 动态查询引擎：按池名懒建并缓存 {@link MetaMapperClient}。
 *
 * <p><b>单数据源是主路径</b>：{@link #of(DataSource)} / {@link #of(DataSource, MetaMapperOptions)}
 * 一行装配，池名固定为 {@link #DEFAULT_POOL_NAME}、目录落在扁平的默认命名空间，不必先注册数据源、
 * 也不必给池起名。多数应用到此为止。</p>
 *
 * <p>引擎本身是实例对象（静态门面只持有一个 {@code volatile} 引用），因此多数据源、测试时的
 * 多实例、Spring 容器关闭后的替换都不会互相串。默认池由构造参数固定，其余池名按需创建。</p>
 *
 * <p>所有池<b>共享一个 {@link MetaEntityRegistry}</b>：实体模型只由表结构决定，与连的是哪个库
 * 无关，同构的表只编译一次。池名 → client 本身也是有界 LRU：低代码/多租户场景下池名可能动态增长，
 * 触顶淘汰冷池，下次访问按需重建（旧 client 上正在执行的操作持有引用，不受影响）。</p>
 *
 * <p>核心模块不依赖 Spring：{@link #standalone(String)} 用 {@link MetaDataSource} 注册表 +
 * JDBC 连接源；连接源本身可以替换（{@link #forDataSource(String, DataSource, MetaMapperOptions,
 * Function)}），Spring 集成层就是靠这个入口把连接交给 {@code SpringConnectionSource}——
 * 于是连接来自 Spring 的连接池，语句也复用当前 {@code @Transactional} 绑定的连接。</p>
 */
public final class MetaMapperEngine {

	/** 单数据源默认池名：零池名引导入口用它，语句目录随之落在扁平的默认命名空间。 */
	public static final String DEFAULT_POOL_NAME = "default";

	private final String defaultPoolName;

	private final Function<String, MetaMapperClient> clientFactory;

	private final MetaEntityRegistry entityRegistry;

	private final MetaCache<String, MetaMapperClient> clients;

	public MetaMapperEngine(String defaultPoolName, Function<String, MetaMapperClient> clientFactory) {
		this(defaultPoolName, clientFactory, new MetaEntityRegistry());
	}

	public MetaMapperEngine(String defaultPoolName, Function<String, MetaMapperClient> clientFactory,
			MetaEntityRegistry entityRegistry) {
		this(defaultPoolName, clientFactory, entityRegistry, MetaCache.DEFAULT_MAXIMUM_SIZE);
	}

	/** @param poolCacheSize 池名 → client 的缓存上限（默认 {@value MetaCache#DEFAULT_MAXIMUM_SIZE}） */
	public MetaMapperEngine(String defaultPoolName, Function<String, MetaMapperClient> clientFactory,
			MetaEntityRegistry entityRegistry, int poolCacheSize) {
		if (defaultPoolName == null || defaultPoolName.isBlank()) {
			throw new IllegalArgumentException("defaultPoolName must not be blank");
		}
		if (clientFactory == null) {
			throw new IllegalArgumentException("clientFactory must not be null");
		}
		this.defaultPoolName = defaultPoolName;
		this.clientFactory = clientFactory;
		this.entityRegistry = entityRegistry == null ? new MetaEntityRegistry() : entityRegistry;
		this.clients = MetaCaches.lru(poolCacheSize);
	}

	// ------------------------------------------------------------------
	// 单数据源引导（主路径）：不必给池起名字，也不依赖 MetaDataSource 注册表
	// ------------------------------------------------------------------

	/**
	 * 单数据源引导：直接用传入的 {@link DataSource}，默认池名取 {@link #DEFAULT_POOL_NAME}，
	 * 目录落在扁平的默认作用域（见 {@link MetaDirectories}）。连接源为 {@link JdbcConnectionSource}，
	 * 需要加入 Spring 事务请用带连接源工厂的重载。
	 */
	public static MetaMapperEngine of(DataSource dataSource) {
		return of(dataSource, MetaMapperOptions.defaults());
	}

	public static MetaMapperEngine of(DataSource dataSource, MetaMapperOptions options) {
		return of(dataSource, options, JdbcConnectionSource::new);
	}

	public static MetaMapperEngine of(DataSource dataSource, MetaMapperOptions options,
			Function<DataSource, ConnectionSource> connectionSources) {
		return forDataSource(DEFAULT_POOL_NAME, dataSource, options, connectionSources);
	}

	/** 显式方言：与 {@link #forDataSource(String, DataSource, MetaMapperOptions, Function, Dialect)} 一致。 */
	public static MetaMapperEngine of(DataSource dataSource, MetaMapperOptions options,
			Function<DataSource, ConnectionSource> connectionSources, Dialect dialect) {
		return forDataSource(DEFAULT_POOL_NAME, dataSource, options, connectionSources, dialect);
	}

	/**
	 * 无 Spring 引导：池来自 {@link MetaDataSource} 注册表，连接源按线程持有、操作结束归还。
	 */
	public static MetaMapperEngine standalone(String defaultPoolName) {
		return standalone(defaultPoolName, MetaMapperOptions.defaults());
	}

	public static MetaMapperEngine standalone(String defaultPoolName, MetaMapperOptions options) {
		MetaEntityRegistry entities = entityRegistry(options);
		return new MetaMapperEngine(defaultPoolName, poolName -> {
			DataSource dataSource;
			try {
				dataSource = MetaDataSource.get(poolName);
			}
			catch (IllegalArgumentException ex) {
				throw new MetaSqlException("no data source registered under pool name '" + poolName + "'", ex);
			}
			return createClient(poolName, dataSource, options, entities, JdbcConnectionSource::new);
		}, entities, options.tableCacheSize());
	}

	/**
	 * 单数据源引导：默认池直接用传入的 {@link DataSource}，不要求先注册进
	 * {@link MetaDataSource}；其他池名仍然从注册表取。
	 *
	 * <p>连接源默认是 {@link JdbcConnectionSource}（自己持有连接、操作结束归还）。需要加入 Spring
	 * 事务时用带连接源工厂的重载，把连接源换成 {@code SpringConnectionSource}。</p>
	 */
	public static MetaMapperEngine forDataSource(String defaultPoolName, DataSource dataSource) {
		return forDataSource(defaultPoolName, dataSource, MetaMapperOptions.defaults());
	}

	public static MetaMapperEngine forDataSource(String defaultPoolName, DataSource dataSource,
			MetaMapperOptions options) {
		return forDataSource(defaultPoolName, dataSource, options, JdbcConnectionSource::new);
	}

	/**
	 * 可替换连接源的引导：{@code connectionSources} 按「线程 → 连接源」实例化（每个线程一份，
	 * 因为连接源大多持有“当前连接”字段，共享会串连接）。每个池的方言按该池的
	 * {@link DataSource} 元数据独立识别。
	 */
	public static MetaMapperEngine forDataSource(String defaultPoolName, DataSource dataSource,
			MetaMapperOptions options, Function<DataSource, ConnectionSource> connectionSources) {
		validateForDataSource(dataSource, connectionSources);
		MetaEntityRegistry entities = entityRegistry(options);
		return new MetaMapperEngine(defaultPoolName, poolName -> {
			DataSource target = targetDataSource(defaultPoolName, dataSource, poolName);
			return createClient(poolName, target, options, entities, connectionSources);
		}, entities, options.tableCacheSize());
	}

	/**
	 * 与四参重载一致，但显式指定 {@link Dialect}：Spring 集成层用容器里已解析 / 已配置的方言，
	 * 避免静态仓储与动态层出现两套方言来源。
	 */
	public static MetaMapperEngine forDataSource(String defaultPoolName, DataSource dataSource,
			MetaMapperOptions options, Function<DataSource, ConnectionSource> connectionSources, Dialect dialect) {
		validateForDataSource(dataSource, connectionSources);
		if (dialect == null) {
			throw new IllegalArgumentException("dialect must not be null");
		}
		MetaEntityRegistry entities = entityRegistry(options);
		return new MetaMapperEngine(defaultPoolName, poolName -> {
			DataSource target = targetDataSource(defaultPoolName, dataSource, poolName);
			return createClient(poolName, target, options, entities, connectionSources, dialect);
		}, entities, options.tableCacheSize());
	}

	private static void validateForDataSource(DataSource dataSource,
			Function<DataSource, ConnectionSource> connectionSources) {
		if (dataSource == null) {
			throw new IllegalArgumentException("dataSource must not be null");
		}
		if (connectionSources == null) {
			throw new IllegalArgumentException("connectionSources must not be null");
		}
	}

	private static DataSource targetDataSource(String defaultPoolName, DataSource dataSource, String poolName) {
		return poolName.equals(defaultPoolName) ? dataSource : MetaDataSource.get(poolName);
	}

	/** 实体模型注册表：统一通用 MetaClass，全引擎共享一份。 */
	private static MetaEntityRegistry entityRegistry(MetaMapperOptions options) {
		return new MetaEntityRegistry(options.tableCacheSize());
	}

	private static MetaMapperClient createClient(String poolName, DataSource dataSource, MetaMapperOptions options,
			MetaEntityRegistry entities, Function<DataSource, ConnectionSource> connectionSources) {
		return createClient(poolName, dataSource, options, entities, connectionSources,
				DialectResolver.resolve(dataSource));
	}

	private static MetaMapperClient createClient(String poolName, DataSource dataSource, MetaMapperOptions options,
			MetaEntityRegistry entities, Function<DataSource, ConnectionSource> connectionSources, Dialect dialect) {
		ConnectionSource connectionSource = new PerThreadConnectionSource(
				() -> connectionSources.apply(dataSource));
		AutumnJdbc jdbc = new AutumnJdbc(connectionSource, dialect, options.fetchPolicy());
		MetaDirectories directories = options.directories();
		String namespace = MetaSqlFileStore.DEFAULT_NAMESPACE;
		MetaModelStore models = new MetaModelStore(directories, namespace, options.generateFiles(),
				options.tableCacheSize(), MetaMapperEngine.class.getClassLoader());
		MetaTableRegistry registry = new MetaTableRegistry(dataSource, dialect, options.logicDeleteColumns(),
				models, options.tableCacheSize());
		// 唯一的语句库：meta-data/xml（框架运行时生成）+ meta-data-custom/xml（使用方手写），按 命名空间/表名 寻址。
		// 路径里没有池名：读池、写池连的是同一套库，共用同一份语句与同一份解析结果。
		MetaSqlGenerator generator = new MetaSqlGenerator(dialect);
		MetaSqlFileStore statements = new MetaSqlFileStore(directories,
				MetaMapperEngine.class.getClassLoader(), options.statementCacheSize(), generator,
				options.generateFiles());
		return new MetaMapperClient(poolName, jdbc, connectionSource, registry, entities,
				new MetaPlanCache(options.tableCacheSize()), options.defaultListLimit(), statements);
	}

	/** 默认池名。 */
	public String defaultPoolName() {
		return this.defaultPoolName;
	}

	/** 动态实体类注册表（诊断 / 整体刷新用）。 */
	public MetaEntityRegistry entityRegistry() {
		return this.entityRegistry;
	}

	/** 默认池客户端。 */
	public MetaMapperClient defaultClient() {
		return client(this.defaultPoolName);
	}

	/** 指定池客户端；首次访问才创建。 */
	public MetaMapperClient client(String poolName) {
		if (poolName == null || poolName.isBlank()) {
			throw new IllegalArgumentException("poolName must not be blank");
		}
		return this.clients.get(poolName, name -> {
			MetaMapperClient client = this.clientFactory.apply(name);
			if (client == null) {
				throw new MetaSqlException("client factory returned null for pool '" + name + "'");
			}
			return client;
		});
	}

	/**
	 * 指定池 + 命名空间的客户端：在池客户端上切一个轻量命名空间视图，共享全部注册表与缓存。
	 * 语句落到 {@code meta-data/xml/[{命名空间}-default/]{表名}.xml}，与池名无关。
	 */
	public MetaMapperClient client(String poolName, String namespace) {
		return client(poolName).forNamespace(namespace);
	}

	/** 已实例化的池名 → client（只读快照，诊断用）。 */
	public Map<String, MetaMapperClient> clients() {
		return this.clients.asMap();
	}

	/**
	 * 清掉<b>所有已创建池</b>的派生缓存（表结构、实体类、语句、执行计划）。
	 *
	 * <p>实体类注册表在引擎内共享，逐池清一次即可覆盖所有池；语句只有 XML 一个来源，
	 * 清掉的是解析结果与执行计划缓存，磁盘文件不动。没有实例化过的池不在内存里，自然无需处理。</p>
	 */
	public void clearCaches() {
		for (MetaMapperClient client : this.clients.asMap().values()) {
			client.refreshAll();
		}
		this.entityRegistry.refreshAll();
	}
}
