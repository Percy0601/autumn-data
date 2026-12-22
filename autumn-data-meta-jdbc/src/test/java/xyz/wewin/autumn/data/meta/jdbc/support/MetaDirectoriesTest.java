package xyz.wewin.autumn.data.meta.jdbc.support;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import xyz.wewin.autumn.data.meta.jdbc.MetaSqlException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 读链顺序（约定优于配置 / 自定义覆盖约定）、写点选择与 MetaClass 全称 / 包路径换算。
 */
class MetaDirectoriesTest {

	@TempDir
	Path root;

	@Test
	void explicitRootsOverrideTheConventionChain() throws IOException {
		Path configured = this.root.resolve("configured");
		Path system = this.root.resolve("system");
		Files.createDirectories(system);
		String previous = System.getProperty(MetaDirectories.SYSTEM_ROOT_PROPERTY);
		try {
			System.setProperty(MetaDirectories.SYSTEM_ROOT_PROPERTY, system.toString());
			MetaDirectories directories = MetaDirectories.resolve(configured.toString());

			// 自定义优先于约定：/opt、工程内 meta-data、classpath 都不再叠加
			assertThat(directories.readDirectories()).containsExactly(configured);
			assertThat(directories.classpathRoots()).isEmpty();
			// 显式配置永远不会被 /opt 压过
			assertThat(directories.writeDirectory()).isEqualTo(configured);
			assertThat(directories.writable()).isTrue();
		}
		finally {
			restore(previous);
		}
	}

	@Test
	void defaultConfiguredValueFallsBackToSystemFirst() throws IOException {
		Path system = this.root.resolve("system");
		Files.createDirectories(system);
		String previous = System.getProperty(MetaDirectories.SYSTEM_ROOT_PROPERTY);
		try {
			System.setProperty(MetaDirectories.SYSTEM_ROOT_PROPERTY, system.toString());
			MetaDirectories directories = MetaDirectories.resolve(MetaDirectories.DEFAULT_ROOT);

			assertThat(directories.readDirectories()).containsExactly(system, Path.of(MetaDirectories.DEFAULT_ROOT));
			assertThat(directories.classpathRoots()).containsExactly(MetaDirectories.DEFAULT_ROOT);
			// /opt 可写时框架同样往里落生成物
			assertThat(directories.writeDirectory()).isEqualTo(system);
		}
		finally {
			restore(previous);
		}
	}

	@Test
	void ofMatchesResolveAndKeepsConfiguredOrder() {
		Path first = this.root.resolve("a");
		Path second = this.root.resolve("b");
		String configured = first + "," + second;

		MetaDirectories of = MetaDirectories.of(configured);
		MetaDirectories resolved = MetaDirectories.resolve(configured);

		// 统一叠加：of() 与 resolve() 完全等价，声明顺序即优先级
		assertThat(of.readDirectories()).containsExactly(first, second);
		assertThat(resolved.readDirectories()).containsExactly(first, second);
		assertThat(of.classpathRoots()).isEmpty();
		assertThat(resolved.classpathRoots()).isEmpty();
		assertThat(of.writeDirectory()).isEqualTo(first);
		assertThat(resolved.writeDirectory()).isEqualTo(first);
	}

	@Test
	void ofWithDefaultValueAlsoUsesTheConventionChain() throws IOException {
		Path system = this.root.resolve("system");
		Files.createDirectories(system);
		String previous = System.getProperty(MetaDirectories.SYSTEM_ROOT_PROPERTY);
		try {
			System.setProperty(MetaDirectories.SYSTEM_ROOT_PROPERTY, system.toString());
			MetaDirectories directories = MetaDirectories.of(MetaDirectories.DEFAULT_ROOT);

			assertThat(directories.readDirectories()).containsExactly(system, Path.of(MetaDirectories.DEFAULT_ROOT));
			assertThat(directories.writeDirectory()).isEqualTo(system);
		}
		finally {
			restore(previous);
		}
	}

	@Test
	void classpathOnlyNeverWrites() {
		MetaDirectories directories = MetaDirectories.of("classpath:tenant-meta");

		assertThat(directories.readDirectories()).isEmpty();
		assertThat(directories.classpathRoots()).containsExactly("tenant-meta");
		assertThat(directories.writeDirectory()).isNull();
		assertThat(directories.writable()).isFalse();
	}

	@Test
	void generatedArtifactsLiveUnderXmlAndClass() {
		MetaDirectories directories = MetaDirectories.classpathOnly();

		// 框架生成物：根下固定 xml/ 与 class/，业务命名空间套在类型目录里
		assertThat(directories.autoXmlResources("default", "form_order"))
				.containsExactly("meta-data/xml/form_order.xml");
		assertThat(directories.autoXmlResources("erp", "form_order"))
				.containsExactly("meta-data/xml/erp-default/form_order.xml");
		assertThat(directories.classClasspathPrefixes("default")).containsExactly("meta-data/class");
		assertThat(directories.classClasspathPrefixes("erp")).containsExactly("meta-data/class/erp-default");
		// 用户自定义根（meta-data-custom）：与生成根结构同构，同样 xml/ + class/，业务命名空间套在类型目录里
		assertThat(directories.customXmlResources("default", "form_order"))
				.containsExactly("meta-data-custom/xml/form_order.xml");
		assertThat(directories.customXmlResources("erp", "form_order"))
				.containsExactly("meta-data-custom/xml/erp-default/form_order.xml");
		assertThat(directories.customClassClasspathPrefixes("default")).containsExactly("meta-data-custom/class");
		assertThat(directories.customClassClasspathPrefixes("erp"))
				.containsExactly("meta-data-custom/class/erp-default");
		// 定义读链：用户自定义 class 在前（优先），生成的 class 在后
		assertThat(directories.definitionClasspathPrefixes("default"))
				.containsExactly("meta-data-custom/class", "meta-data/class");
		assertThat(directories.definitionClasspathPrefixes("erp"))
				.containsExactly("meta-data-custom/class/erp-default", "meta-data/class/erp-default");
	}

	@Test
	void twoRootsShareTheSameXmlClassLayoutAndCustomReadsFirst() {
		Path generated = this.root.resolve("meta-data");
		Path custom = this.root.resolve("meta-data-custom");
		MetaDirectories directories = MetaDirectories.of(generated.toString(), custom.toString());

		assertThat(directories.readDirectories()).containsExactly(generated);
		assertThat(directories.customReadDirectories()).containsExactly(custom);
		// 写点永远只在生成根；自定义根框架只读
		assertThat(directories.writeDirectory()).isEqualTo(generated);
		// 结构同构：自定义根同样是 xml/ + class/，业务命名空间同样套在类型目录里
		assertThat(directories.customXmlDirectory("default")).isEqualTo(custom.resolve("xml"));
		assertThat(directories.customXmlDirectory("erp")).isEqualTo(custom.resolve("xml").resolve("erp-default"));
		assertThat(directories.customClassDirectory("default")).isEqualTo(custom.resolve("class"));
		assertThat(directories.customClassDirectory("erp")).isEqualTo(custom.resolve("class").resolve("erp-default"));
		// 定义目录读链：自定义 class 在前，生成 class 在后
		assertThat(directories.definitionDirectories("erp")).containsExactly(
				custom.resolve("class").resolve("erp-default"), generated.resolve("class").resolve("erp-default"));
	}

	@Test
	void customDefaultValueFallsBackToParallelConventionChain() throws IOException {
		Path system = this.root.resolve("meta-data");
		Files.createDirectories(system);
		// 自定义系统目录与生成系统目录同父目录，目录名加 -custom（默认 /opt/meta-data-custom）
		Path systemCustom = this.root.resolve("meta-data-custom");
		Files.createDirectories(systemCustom);
		String previous = System.getProperty(MetaDirectories.SYSTEM_ROOT_PROPERTY);
		try {
			System.setProperty(MetaDirectories.SYSTEM_ROOT_PROPERTY, system.toString());
			MetaDirectories directories = MetaDirectories.resolve(MetaDirectories.DEFAULT_ROOT,
					MetaDirectories.DEFAULT_CUSTOM_ROOT);

			assertThat(directories.readDirectories()).containsExactly(system, Path.of(MetaDirectories.DEFAULT_ROOT));
			assertThat(directories.customReadDirectories())
					.containsExactly(systemCustom, Path.of(MetaDirectories.DEFAULT_CUSTOM_ROOT));
			assertThat(directories.classpathRoots()).containsExactly(MetaDirectories.CLASSPATH_ROOT);
			assertThat(directories.customClasspathRoots()).containsExactly(MetaDirectories.CLASSPATH_CUSTOM_ROOT);
			assertThat(directories.writeDirectory()).isEqualTo(system);
		}
		finally {
			restore(previous);
		}
	}

	@Test
	void inMemoryModeHasNoRootsAtAll() {
		MetaDirectories directories = MetaDirectories.of(" ");

		assertThat(directories.inMemory()).isTrue();
		assertThat(directories.readDirectories()).isEmpty();
		assertThat(directories.classpathRoots()).isEmpty();
		assertThat(directories.customReadDirectories()).isEmpty();
		assertThat(directories.customClasspathRoots()).isEmpty();
		assertThat(directories.writeDirectory()).isNull();
	}

	@Test
	void metaClassFullNameMapsToPackagePath() {
		assertThat(MetaClassNames.path("PUBLIC.DEMO_ORDER", ".json")).isEqualTo("PUBLIC/DEMO_ORDER.json");
		assertThat(MetaClassNames.path("com.acme.sales.Order", ".json")).isEqualTo("com/acme/sales/Order.json");
		assertThat(MetaClassNames.pathPrefix("com.acme.sales")).isEqualTo("com/acme/sales");
		assertThat(MetaClassNames.join("PUBLIC", "DEMO_ORDER")).isEqualTo("PUBLIC.DEMO_ORDER");
		assertThat(MetaClassNames.join("", "DEMO_ORDER")).isEqualTo("DEMO_ORDER");
	}

	@Test
	void fullNamesNeedNotBeJavaIdentifiersButStayPathSafe() {
		// 运行期建表的真实表名 / schema：-、$、数字开头都合法
		assertThat(MetaClassNames.isQualified("PUBLIC.1ORDER")).isTrue();
		assertThat(MetaClassNames.isQualified("SYS$DATA.ORDER-ITEM")).isTrue();
		assertThat(MetaClassNames.path("SYS$DATA.ORDER-ITEM", ".json"))
				.isEqualTo("SYS_DATA/ORDER-ITEM.json");
		// 路径安全化：任意段都拼不出 .. 或绝对路径
		assertThat(MetaClassNames.pathPrefix("../etc")).doesNotContain("..").doesNotStartWith("/");
		assertThat(MetaClassNames.pathPrefix("a/../../b")).doesNotContain("..");

		assertThatThrownBy(() -> MetaClassNames.requireQualified("PUBLIC.DEMO/ORDER"))
				.isInstanceOf(MetaSqlException.class);
		assertThatThrownBy(() -> MetaClassNames.requireQualified("PUBLIC.DEMO ORDER"))
				.isInstanceOf(MetaSqlException.class);
	}

	@Test
	void simpleNamesAreNotValidResultTypes() {
		assertThatThrownBy(() -> MetaClassNames.requireQualified("DEMO_ORDER"))
				.isInstanceOf(MetaSqlException.class)
				.hasMessageContaining("must be fully qualified");
		assertThatThrownBy(() -> MetaClassNames.requireQualified("map"))
				.isInstanceOf(MetaSqlException.class);
		assertThatThrownBy(() -> MetaClassNames.requireQualified("PUBLIC..ORDER"))
				.isInstanceOf(MetaSqlException.class);
	}

	private static void restore(String previous) {
		if (previous == null) {
			System.clearProperty(MetaDirectories.SYSTEM_ROOT_PROPERTY);
		}
		else {
			System.setProperty(MetaDirectories.SYSTEM_ROOT_PROPERTY, previous);
		}
	}
}
