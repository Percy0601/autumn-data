package xyz.wewin.autumn.data.common.dialect;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.sql.Types;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;

import xyz.wewin.autumn.data.common.meta.MetaProperty;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DialectCompatibilityTests {

	@Test
	void resolvesMySqlAndCompatibleProducts() throws SQLException {
		assertThat(resolve("MySQL")).isInstanceOf(MySqlDialect.class);
		assertThat(resolve("MariaDB")).isInstanceOf(MySqlDialect.class);
		assertThat(resolve("TiDB")).isInstanceOf(MySqlDialect.class);
		assertThat(resolve("OceanBase")).isInstanceOf(MySqlDialect.class);
	}

	@Test
	void resolvesPostgreSqlAndH2() throws SQLException {
		assertThat(resolve("PostgreSQL")).isInstanceOf(PostgreSqlDialect.class);
		assertThat(resolve("H2")).isInstanceOf(H2Dialect.class);
	}

	@Test
	void unknownProductFallsBackToDefaultDialect() throws SQLException {
		assertThat(resolve("UnknownDB")).isInstanceOf(DefaultDialect.class);
	}

	@Test
	void quoteIdentifierEscapesEmbeddedQuoteCharacters() {
		assertThat(new MySqlDialect().quoteIdentifier("a`b")).isEqualTo("`a``b`");
		assertThat(new PostgreSqlDialect().quoteIdentifier("a\"b")).isEqualTo("\"a\"\"b\"");
		assertThat(new DefaultDialect().quoteIdentifier("a\"b")).isEqualTo("\"a\"\"b\"");
	}

	@Test
	void logicDeleteLiteralFollowsColumnType() {
		MetaProperty numeric = new MetaProperty();
		numeric.setJdbcType(Types.INTEGER);
		assertThat(new MySqlDialect().logicNotDeletedLiteral(numeric)).isEqualTo("0");
		assertThat(new MySqlDialect().logicDeletedLiteral(numeric)).isEqualTo("1");

		MetaProperty bool = new MetaProperty();
		bool.setJdbcType(Types.BOOLEAN);
		assertThat(new PostgreSqlDialect().logicNotDeletedLiteral(bool)).isEqualTo("FALSE");
		assertThat(new PostgreSqlDialect().logicDeletedLiteral(bool)).isEqualTo("TRUE");

		MetaProperty boolByName = new MetaProperty();
		boolByName.setSqlTypeName("bool");
		assertThat(new PostgreSqlDialect().logicNotDeletedLiteral(boolByName)).isEqualTo("FALSE");
	}

	@Test
	void paginationClauseUsesDatabaseSpecificOrder() {
		assertThat(new MySqlDialect().limitClause().bind(10L, 2L)).containsExactly(2L, 10L);
		assertThat(new PostgreSqlDialect().limitClause().bind(10L, 2L)).containsExactly(10L, 2L);
	}

	private static Dialect resolve(String productName) throws SQLException {
		DataSource dataSource = mock(DataSource.class);
		Connection connection = mock(Connection.class);
		DatabaseMetaData metadata = mock(DatabaseMetaData.class);
		when(dataSource.getConnection()).thenReturn(connection);
		when(connection.getMetaData()).thenReturn(metadata);
		when(metadata.getDatabaseProductName()).thenReturn(productName);
		return DialectResolver.resolve(dataSource);
	}
}
