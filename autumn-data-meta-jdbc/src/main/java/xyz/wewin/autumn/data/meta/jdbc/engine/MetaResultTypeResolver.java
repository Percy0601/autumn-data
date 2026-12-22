package xyz.wewin.autumn.data.meta.jdbc.engine;

import java.util.logging.Level;
import java.util.logging.Logger;

import xyz.wewin.autumn.data.common.meta.MetaClass;
import xyz.wewin.autumn.data.meta.jdbc.MetaSqlException;
import xyz.wewin.autumn.data.meta.jdbc.metadata.MetaModelStore;
import xyz.wewin.autumn.data.meta.jdbc.support.MetaClassNames;

/**
 * 把 XML 语句上的 {@code resultType} 解析成“行形状”。
 *
 * <p>规则只有一条：<b>全称，先 MetaClass、后 Java 类</b>。</p>
 * <ol>
 *   <li>按 MetaClass 全称（{@code namespace.name}，如 {@code PUBLIC.DEMO_ORDER}）在实体定义读链里找
 *       {@code class/<包路径>/<类名>.json}（自定义 {@code meta-data-custom/class} 优先于生成
 *       {@code meta-data/class}；兼容同目录下不带包路径的 {@code <类名>.json}）；找到就用定义里的属性；</li>
 *   <li>找不到再把全称当作 Java 类，走 {@code Class.forName}；</li>
 *   <li>两边都不存在 → 报错，并明确指出两种合法写法。</li>
 * </ol>
 *
 * <p>同名同路径时以 MetaClass 为准：即使 classpath 上真有一个同名 Java 类，只要定义文件存在，
 * 就按元数据定义返回 {@link MetaClass}，不会去加载那个 Java 类。这样“元数据优先”在部署上是可预测的，
 * 不会因为依赖里多了一个同名类而悄悄换掉行形状。</p>
 */
public final class MetaResultTypeResolver {

	private static final Logger LOG = Logger.getLogger(MetaResultTypeResolver.class.getName());

	private final MetaModelStore definitions;

	private final ClassLoader classLoader;

	public MetaResultTypeResolver(MetaModelStore definitions, ClassLoader classLoader) {
		this.definitions = definitions;
		this.classLoader = classLoader == null ? MetaResultTypeResolver.class.getClassLoader() : classLoader;
	}

	/**
	 * 解析语句的 resultType。
	 *
	 * @param resultType XML 上的 resultType；{@code null} / 空白表示没声明，返回 {@code null}
	 * @throws MetaSqlException 不是全称，或既不是 MetaClass 定义也不是可加载的 Java 类
	 */
	public MetaResultShape resolve(String resultType) {
		if (resultType == null || resultType.isBlank()) {
			return null;
		}
		MetaClassNames.Fqn fqn = MetaClassNames.requireQualified(resultType.trim());
		MetaClass metaClass = this.definitions.definition(fqn.value()).orElse(null);
		if (metaClass != null) {
			return new MetaResultShape(fqn.value(), metaClass, null);
		}
		try {
			Class<?> javaClass = Class.forName(fqn.value(), false, this.classLoader);
			return new MetaResultShape(fqn.value(), null, javaClass);
		}
		catch (ClassNotFoundException | NoClassDefFoundError ex) {
			LOG.log(Level.FINE, "resultType ''{0}'' is neither a meta-class definition nor a Java class",
					fqn.value());
			throw new MetaSqlException("resultType '" + fqn.value() + "' cannot be resolved: no meta-class"
					+ " definition at meta-data-custom/class/" + fqn.packageName().replace('.', '/') + "/"
					+ fqn.simpleName() + ".json (or meta-data/class/...), and no such Java class on the"
					+ " classpath");
		}
	}

	/**
	 * 解析结果：MetaClass 定义与 Java 类二选一，同时非空。
	 */
	public record MetaResultShape(String name, MetaClass metaClass, Class<?> javaClass) {

		public boolean isMetaClass() {
			return this.metaClass != null;
		}

		public MetaClass requireMetaClass() {
			if (this.metaClass == null) {
				throw new MetaSqlException("resultType '" + this.name + "' resolves to Java class "
						+ this.javaClass.getName() + ", not a meta-class");
			}
			return this.metaClass;
		}

		public Class<?> requireJavaClass() {
			if (this.javaClass == null) {
				throw new MetaSqlException("resultType '" + this.name
						+ "' resolves to a meta-class definition, not a Java class");
			}
			return this.javaClass;
		}
	}
}
