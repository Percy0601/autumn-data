package xyz.wewin.autumn.data.meta.jdbc.sql;

import java.math.BigDecimal;
import java.sql.Types;
import java.util.List;

import org.junit.jupiter.api.Test;

import xyz.wewin.autumn.data.common.dialect.MySqlDialect;
import xyz.wewin.autumn.data.common.dialect.PostgreSqlDialect;
import xyz.wewin.autumn.data.common.meta.MetaClass;
import xyz.wewin.autumn.data.common.meta.MetaProperty;
import xyz.wewin.autumn.data.meta.jdbc.metadata.MetaTable;

import static org.assertj.core.api.Assertions.assertThat;

class MetaSqlGeneratorDialectTests {

	@Test
	void fingerprintContainsDialectSoSwitchingDatabaseRewritesAutoXml() {
		MetaTable table = table(Types.INTEGER);
		MetaSqlGenerator mysql = new MetaSqlGenerator(new MySqlDialect());
		MetaSqlGenerator postgres = new MetaSqlGenerator(new PostgreSqlDialect());

		assertThat(mysql.fingerprint(table)).contains("mysql").isNotEqualTo(postgres.fingerprint(table));
		assertThat(postgres.fingerprint(table)).contains("postgresql");
		assertThat(MetaSqlGenerator.fingerprintOf(mysql.fullDocument(table, "ns")))
				.isEqualTo(mysql.fingerprint(table));
	}

	@Test
	void mySqlGeneratedSqlUsesBackticksAndNumericLogicDeleteLiterals() {
		MetaTable table = tableWithLogicDelete(Types.INTEGER);
		String xml = new MetaSqlGenerator(new MySqlDialect()).fullDocument(table, "ns");

		assertThat(xml).contains("`form_order`").contains("`deleted` = 0").contains("`deleted` = 1");
	}

	@Test
	void postgreSqlGeneratedSqlUsesDoubleQuotesAndBooleanLogicDeleteLiterals() {
		MetaTable table = tableWithLogicDelete(Types.BOOLEAN);
		String xml = new MetaSqlGenerator(new PostgreSqlDialect()).fullDocument(table, "ns");

		assertThat(xml).contains("\"form_order\"").contains("\"deleted\" = FALSE")
				.contains("\"deleted\" = TRUE");
	}

	private static MetaTable table(int logicType) {
		return tableWithLogicDelete(logicType);
	}

	private static MetaTable tableWithLogicDelete(int logicType) {
		MetaClass meta = new MetaClass();
		meta.setName("form_order");
		meta.setProperties(List.of(column("id", Types.BIGINT, Long.class.getName(), true),
				column("amount", Types.DECIMAL, BigDecimal.class.getName(), false),
				column("deleted", logicType, Boolean.class.getName(), false)));
		return new MetaTable(meta, "deleted");
	}

	private static MetaProperty column(String name, int jdbcType, String javaType, boolean primaryKey) {
		MetaProperty property = new MetaProperty();
		property.setName(name);
		property.setJdbcType(jdbcType);
		property.setType(javaType);
		property.setPrimaryKey(primaryKey);
		return property;
	}
}
