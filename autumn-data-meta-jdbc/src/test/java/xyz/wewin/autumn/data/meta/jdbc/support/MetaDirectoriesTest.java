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
	void inMemoryModeHasNoRootsAtAll() {
		MetaDirectories directories = MetaDirectories.of(" ");

		assertThat(directories.inMemory()).isTrue();
		assertThat(directories.readDirectories()).isEmpty();
		assertThat(directories.classpathRoots()).isEmpty();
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
