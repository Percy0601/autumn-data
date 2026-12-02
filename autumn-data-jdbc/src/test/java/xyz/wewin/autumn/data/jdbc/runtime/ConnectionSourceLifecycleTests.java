package xyz.wewin.autumn.data.jdbc.runtime;

import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.List;
import java.util.logging.Logger;

import javax.sql.DataSource;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import xyz.wewin.autumn.data.common.dialect.H2Dialect;
import xyz.wewin.autumn.data.jdbc.page.Page;
import xyz.wewin.autumn.data.jdbc.page.Pageable;

import static org.assertj.core.api.Assertions.assertThat;

class ConnectionSourceLifecycleTests {

	@Test
	void pageUsesOneConnectionForSelectAndCount() {
		CountingDataSource dataSource = dataSource("jdbc:h2:mem:lifecycle-page;DB_CLOSE_DELAY=-1");
		ConnectionSource connectionSource = connectionSource(dataSource);
		AutumnJdbc jdbc = jdbc(connectionSource, FetchPolicy.defaults());
		jdbc.update("CREATE TABLE lifecycle_page (id INT PRIMARY KEY)");
		jdbc.update("INSERT INTO lifecycle_page (id) VALUES (1), (2)");
		dataSource.count = 0;

		Page<Integer> page = jdbc.page("SELECT id FROM lifecycle_page ORDER BY id",
				"SELECT COUNT(*) FROM lifecycle_page", (rs, rowNum) -> rs.getInt(1), Pageable.of(0, 1));

		assertThat(page.content()).containsExactly(1);
		assertThat(page.total()).isEqualTo(2L);
		assertThat(dataSource.count).isEqualTo(1);
	}

	@Test
	void batchChunksUseOneConnection() {
		CountingDataSource dataSource = dataSource("jdbc:h2:mem:lifecycle-batch;DB_CLOSE_DELAY=-1");
		ConnectionSource connectionSource = connectionSource(dataSource);
		AutumnJdbc jdbc = jdbc(connectionSource, new FetchPolicy(1000, 1));
		jdbc.update("CREATE TABLE lifecycle_batch (id INT PRIMARY KEY)");
		dataSource.count = 0;

		int[] result = jdbc.batchUpdate("INSERT INTO lifecycle_batch (id) VALUES (?)",
				List.of(new Object[] { 1 }, new Object[] { 2 }, new Object[] { 3 }));

		assertThat(result).containsExactly(1, 1, 1);
		assertThat(dataSource.count).isEqualTo(1);
	}

	@Test
	void explicitTransactionSharesConnectionAcrossOperationsAndClosesAfterCommit() throws SQLException {
		CountingDataSource dataSource = dataSource("jdbc:h2:mem:lifecycle-tx;DB_CLOSE_DELAY=-1");
		JdbcConnectionSource connectionSource = new JdbcConnectionSource(dataSource);
		AutumnJdbc jdbc = jdbc(connectionSource, FetchPolicy.defaults());
		jdbc.update("CREATE TABLE lifecycle_tx (id INT PRIMARY KEY)");
		dataSource.count = 0;

		connectionSource.begin();
		jdbc.update("INSERT INTO lifecycle_tx (id) VALUES (?)", 1);
		jdbc.update("INSERT INTO lifecycle_tx (id) VALUES (?)", 2);
		assertThat(dataSource.count).isEqualTo(1);
		assertThat(connectionSource.isTransactionActive()).isTrue();

		connectionSource.commit();
		assertThat(connectionSource.isTransactionActive()).isFalse();
		assertThat(jdbc.count("SELECT COUNT(*) FROM lifecycle_tx")).isEqualTo(2L);
		assertThat(dataSource.count).isEqualTo(2);
	}

	@Test
	void closeRollsBackUncommittedTransaction() throws SQLException {
		CountingDataSource dataSource = dataSource("jdbc:h2:mem:lifecycle-rollback;DB_CLOSE_DELAY=-1");
		JdbcConnectionSource connectionSource = new JdbcConnectionSource(dataSource);
		AutumnJdbc jdbc = jdbc(connectionSource, FetchPolicy.defaults());
		jdbc.update("CREATE TABLE lifecycle_rollback (id INT PRIMARY KEY)");

		connectionSource.begin();
		jdbc.update("INSERT INTO lifecycle_rollback (id) VALUES (?)", 1);
		connectionSource.close();

		assertThat(jdbc.count("SELECT COUNT(*) FROM lifecycle_rollback")).isZero();
	}

	private static CountingDataSource dataSource(String url) {
		return new CountingDataSource(url);
	}

	private static ConnectionSource connectionSource(CountingDataSource dataSource) {
		return new PerThreadConnectionSource(() -> new JdbcConnectionSource(dataSource));
	}

	private static AutumnJdbc jdbc(ConnectionSource connectionSource, FetchPolicy fetchPolicy) {
		return new AutumnJdbc(connectionSource, new H2Dialect(), fetchPolicy);
	}

	private static final class CountingDataSource implements DataSource {

		private final JdbcDataSource delegate = new JdbcDataSource();

		private int count;

		private CountingDataSource(String url) {
			this.delegate.setURL(url);
		}

		@Override
		public Connection getConnection() throws SQLException {
			this.count++;
			return this.delegate.getConnection();
		}

		@Override
		public Connection getConnection(String username, String password) throws SQLException {
			this.count++;
			return this.delegate.getConnection(username, password);
		}

		@Override
		public PrintWriter getLogWriter() throws SQLException {
			return this.delegate.getLogWriter();
		}

		@Override
		public void setLogWriter(PrintWriter out) throws SQLException {
			this.delegate.setLogWriter(out);
		}

		@Override
		public void setLoginTimeout(int seconds) throws SQLException {
			this.delegate.setLoginTimeout(seconds);
		}

		@Override
		public int getLoginTimeout() throws SQLException {
			return this.delegate.getLoginTimeout();
		}

		@Override
		public Logger getParentLogger() throws SQLFeatureNotSupportedException {
			return Logger.getLogger("autumn-data-test");
		}

		@Override
		public <T> T unwrap(Class<T> iface) throws SQLException {
			if (iface.isInstance(this)) {
				return iface.cast(this);
			}
			throw new SQLException("not a wrapper for " + iface.getName());
		}

		@Override
		public boolean isWrapperFor(Class<?> iface) throws SQLException {
			return iface.isInstance(this);
		}
	}
}
