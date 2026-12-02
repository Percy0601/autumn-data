package xyz.wewin.autumn.data.jdbc.runtime;

import java.sql.Connection;
import java.sql.SQLException;

import javax.sql.DataSource;

/**
 * 原生 JDBC 实现的 {@link ConnectionSource}：自己持有连接、管理 autocommit 与提交/回滚。
 * 无 Spring 时直接使用（如 {@link Autumn} 引导）。
 *
 * <p>未调用 {@link #begin()} 时连接保持 autocommit=true，每条语句自动提交；调用 {@link #begin()}
 * 后关闭 autocommit，直到 {@link #commit()}/{@link #rollback()}/{@link #close()}。</p>
 *
 * <p>不支持嵌套显式事务：重复 {@code begin()} 会直接报错，避免「一次 commit 结束整个事务」的歧义。</p>
 */
public class JdbcConnectionSource implements ConnectionSource {

	private final DataSource dataSource;

	private Connection connection;

	private boolean transactionActive;

	public JdbcConnectionSource(DataSource dataSource) {
		this.dataSource = dataSource;
	}

	@Override
	public Connection getConnection() throws SQLException {
		if (this.connection == null) {
			this.connection = this.dataSource.getConnection();
			this.connection.setAutoCommit(!this.transactionActive);
		}
		return this.connection;
	}

	@Override
	public void begin() throws SQLException {
		if (this.transactionActive) {
			throw new IllegalStateException("nested explicit transaction is not supported");
		}
		Connection conn = getConnection();
		conn.setAutoCommit(false);
		this.transactionActive = true;
	}

	@Override
	public void commit() throws SQLException {
		endTransaction(true);
	}

	@Override
	public void rollback() throws SQLException {
		endTransaction(false);
	}

	@Override
	public void close() throws SQLException {
		if (this.transactionActive) {
			rollback();
			return;
		}
		Connection conn = this.connection;
		this.connection = null;
		if (conn != null) {
			conn.close();
		}
	}

	@Override
	public boolean isTransactionActive() {
		return this.transactionActive;
	}

	private void endTransaction(boolean commit) throws SQLException {
		if (!this.transactionActive || this.connection == null) {
			return;
		}
		Connection conn = this.connection;
		SQLException failure = null;
		try {
			if (commit) {
				conn.commit();
			}
			else {
				conn.rollback();
			}
		}
		catch (SQLException ex) {
			failure = ex;
		}
		finally {
			this.transactionActive = false;
			this.connection = null;
			try {
				conn.setAutoCommit(true);
			}
			catch (SQLException ex) {
				failure = record(failure, ex);
			}
			try {
				conn.close();
			}
			catch (SQLException ex) {
				failure = record(failure, ex);
			}
		}
		if (failure != null) {
			throw failure;
		}
	}

	private static SQLException record(SQLException primary, SQLException extra) {
		if (primary == null) {
			return extra;
		}
		primary.addSuppressed(extra);
		return primary;
	}
}
