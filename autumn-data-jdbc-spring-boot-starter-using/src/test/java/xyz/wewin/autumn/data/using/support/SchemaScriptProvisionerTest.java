package xyz.wewin.autumn.data.using.support;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link SchemaScriptProvisioner} 的路径解析与补齐逻辑：不启动 Spring，只验证文件层面。
 *
 * <p>覆盖三种真实启动姿势：模块根目录跑（脚本在）、target/ 目录跑（脚本靠构建复制或这里补）、
 * 脚本彻底缺失（启动前就给出可操作的报错，而不是让 Spring 抛一句只有路径的异常）。</p>
 */
class SchemaScriptProvisionerTest {

	private static final String LOCATION = "file:./sql/demo-product-schema.sql";

	@Test
	void keepsExistingScriptUntouched(@TempDir Path moduleDir) throws Exception {
		Path script = moduleDir.resolve("sql/demo-product-schema.sql");
		Files.createDirectories(script.getParent());
		Files.writeString(script, "-- 手改过的脚本");

		List<Path> resolved = SchemaScriptProvisioner.provision(LOCATION, moduleDir, null);

		assertThat(resolved).containsExactly(script);
		assertThat(Files.readString(script)).isEqualTo("-- 手改过的脚本");
	}

	@Test
	void copiesScriptFromModuleDirectoryWhenRunningInsideTarget(@TempDir Path moduleDir) throws Exception {
		// 模拟 mvn 之后的目录：模块根目录有 sql/，target/ 里没有
		Path script = moduleDir.resolve("sql/demo-product-schema.sql");
		Files.createDirectories(script.getParent());
		Files.writeString(script, "CREATE TABLE IF NOT EXISTS demo_product (id BIGINT);");
		Path target = Files.createDirectories(moduleDir.resolve("target"));

		List<Path> resolved = SchemaScriptProvisioner.provision(LOCATION, target, target);

		Path expected = target.resolve("sql/demo-product-schema.sql");
		assertThat(resolved).containsExactly(expected);
		assertThat(Files.readString(expected)).isEqualTo("CREATE TABLE IF NOT EXISTS demo_product (id BIGINT);");
	}

	@Test
	void copiesFromExecutableDirectoryWhenWorkingDirHasNothing(@TempDir Path root) throws Exception {
		// 模拟把可执行文件单独放到 bin/ 交付：sql/ 与可执行文件同级
		Path bin = Files.createDirectories(root.resolve("bin"));
		Path script = bin.resolve("sql/demo-product-schema.sql");
		Files.createDirectories(script.getParent());
		Files.writeString(script, "CREATE TABLE t (id INT);");
		Path workDir = Files.createDirectories(root.resolve("elsewhere"));

		List<Path> resolved = SchemaScriptProvisioner.provision(LOCATION, workDir, bin);

		Path expected = workDir.resolve("sql/demo-product-schema.sql");
		assertThat(resolved).containsExactly(expected);
		assertThat(Files.readString(expected)).isEqualTo("CREATE TABLE t (id INT);");
	}

	@Test
	void failsWithActionableMessageWhenScriptIsMissingEverywhere(@TempDir Path workDir) {
		assertThatThrownBy(() -> SchemaScriptProvisioner.provision(LOCATION, workDir, workDir))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("找不到建表脚本")
				.hasMessageContaining("target/sql")
				.hasMessageContaining("spring.sql.init.schema-locations");
	}

	@Test
	void ignoresOptionalAndNonFileLocations(@TempDir Path workDir) {
		assertThat(SchemaScriptProvisioner.provision(
				"optional:file:./sql/none.sql,classpath:db/test-schema.sql,,", workDir, null)).isEmpty();
	}

	@Test
	void ignoresBlankConfiguration(@TempDir Path workDir) {
		assertThat(SchemaScriptProvisioner.provision(null, workDir, null)).isEmpty();
		assertThat(SchemaScriptProvisioner.provision("  ", workDir, null)).isEmpty();
	}
}
