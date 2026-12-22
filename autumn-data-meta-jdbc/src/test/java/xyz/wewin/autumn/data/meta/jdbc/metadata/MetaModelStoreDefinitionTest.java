package xyz.wewin.autumn.data.meta.jdbc.metadata;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Types;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import xyz.wewin.autumn.data.common.meta.MetaClass;
import xyz.wewin.autumn.data.common.meta.MetaProperty;
import xyz.wewin.autumn.data.common.meta.MetaType;
import xyz.wewin.autumn.data.meta.jdbc.support.MetaDirectories;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 定义文件：包路径布局优先、旧布局兼容、按全称独立解析。
 */
class MetaModelStoreDefinitionTest {

	private static final String DEFINITION = """
			{
			  "name" : "DEMO_ORDER",
			  "namespace" : "PUBLIC",
			  "metaType" : "ENTITY",
			  "properties" : [
			    { "name" : "order_no", "type" : "java.lang.String", "jdbcType" : 12 },
			    { "name" : "amount", "type" : "java.math.BigDecimal", "jdbcType" : 3 }
			  ]
			}
			""";

	@TempDir
	Path customRoot;

	@Test
	void loadsDefinitionByPackagePath() throws IOException {
		write(this.customRoot.resolve("PUBLIC/DEMO_ORDER.json"), DEFINITION);

		MetaClass definition = new MetaModelStore(this.customRoot, false, 16).definition("PUBLIC.DEMO_ORDER")
				.orElseThrow();

		assertThat(definition.getName()).isEqualTo("DEMO_ORDER");
		assertThat(definition.getNamespace()).isEqualTo("PUBLIC");
		assertThat(definition.getMetaType()).isEqualTo(MetaType.META_TYPE_ENTITY);
		assertThat(definition.getProperties()).extracting(MetaProperty::getName)
				.containsExactly("order_no", "amount");
		assertThat(definition.getProperties()).extracting(MetaProperty::getType)
				.containsExactly("java.lang.String", "java.math.BigDecimal");
	}

	@Test
	void fallsBackToLegacyFlatFile() throws IOException {
		write(this.customRoot.resolve("DEMO_ORDER.json"), DEFINITION);

		MetaClass definition = new MetaModelStore(this.customRoot, false, 16).definition("PUBLIC.DEMO_ORDER")
				.orElseThrow();

		assertThat(definition.getName()).isEqualTo("DEMO_ORDER");
		assertThat(definition.getNamespace()).isEqualTo("PUBLIC");
	}

	@Test
	void readsDefinitionFromClasspathChain() {
		MetaModelStore store = new MetaModelStore(MetaDirectories.classpathOnly(), "example", false, 16,
				getClass().getClassLoader());

		// test resources 里的示例定义：classpath 根 + 命名空间段，和磁盘同一套寻址规则
		MetaClass definition = store.definition("PUBLIC.DEMO_ORDER").orElseThrow();

		assertThat(definition.getName()).isEqualTo("DEMO_ORDER");
		assertThat(definition.getNamespace()).isEqualTo("PUBLIC");
		assertThat(definition.getProperties()).extracting(MetaProperty::getName)
				.containsExactly("ID", "USER_ID", "ORDER_NO", "AMOUNT");
	}

	@Test
	void unknownFullNameIsEmpty() {
		assertThat(new MetaModelStore(this.customRoot, false, 16).definition("PUBLIC.NOT_THERE")).isEmpty();
	}

	@Test
	void legacyFileWithDifferentFullNameIsNotUsed() throws IOException {
		write(this.customRoot.resolve("DEMO_ORDER.json"), """
				{ "name" : "SOMETHING_ELSE", "namespace" : "PUBLIC", "properties" : [] }
				""");

		assertThat(new MetaModelStore(this.customRoot, false, 16).definition("PUBLIC.DEMO_ORDER")).isEmpty();
	}

	@Test
	void applyFindsDefinitionUnderNamespaceDirectory() throws IOException {
		write(this.customRoot.resolve("PUBLIC/DEMO_ORDER.json"), DEFINITION);

		MetaTable merged = new MetaModelStore(this.customRoot, false, 16).apply(table());

		assertThat(merged.columns()).extracting(MetaProperty::getName)
				.containsExactly("order_no", "amount", "extra_col");
		assertThat(merged.findColumn("amount").getType()).isEqualTo("java.math.BigDecimal");
		assertThat(merged.findColumn("extra_col").getType()).isEqualTo("java.lang.String");
	}

	private static MetaTable table() {
		MetaClass metaClass = new MetaClass();
		metaClass.setName("DEMO_ORDER");
		metaClass.setNamespace("PUBLIC");
		metaClass.setProperties(List.of(column("order_no", Types.VARCHAR), column("amount", Types.DECIMAL),
				column("extra_col", Types.VARCHAR)));
		return new MetaTable(metaClass, null);
	}

	private static MetaProperty column(String name, int jdbcType) {
		MetaProperty property = new MetaProperty();
		property.setName(name);
		property.setJdbcType(jdbcType);
		property.setType(MetaJdbcTypes.javaTypeName(jdbcType));
		property.setNullable(true);
		return property;
	}

	private static void write(Path file, String content) throws IOException {
		Files.createDirectories(file.getParent());
		Files.writeString(file, content, StandardCharsets.UTF_8);
	}
}
