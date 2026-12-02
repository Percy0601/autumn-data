package xyz.wewin.autumn.data.jdbc.spring;

import java.sql.Connection;
import java.sql.SQLException;

import javax.sql.DataSource;

import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import xyz.wewin.autumn.data.jdbc.runtime.ConnectionSource;

/**
 * Spring 环境下的 {@link ConnectionSource}：连接委托给 Spring 的 {@code DataSourceUtils}，
 * 复用当前 {@code @Transactional} / 事务同步绑定的连接。
 *
 * <p>事务语义（对标 MyBatis 的 {@code SpringManagedTransaction}）：</p>
 * <ul>
 *   <li>事务同步激活：取的是 Spring 绑定的同一连接，{@code begin/commit/rollback} 全部 no-op，
 *       提交/回滚与连接释放由 spring-tx 负责；</li>
 *   <li>无 Spring 事务时手动 {@code begin()}：关闭 autocommit 开启本地事务，
 *       {@code commit/rollback} 自管；</li>
 *   <li>自动提交模式：由 {@link ConnectionSource#endOperation()} 在操作边界归还连接，
 *       一次操作内的分页 / 批处理始终复用同一条连接。</li>
 * </ul>
 */
public class SpringConnectionSource implements ConnectionSource {

	private final DataSource dataSource;

	private Connection current;

	private boolean manualTransaction;

	public SpringConnectionSource(DataSource dataSource) {
		this.dataSource = dataSource;
	}

	@Override
	public Connection getConnection() throws SQLException {
		// 事务同步激活时交给 Spring 绑定连接；不要缓存，也不在这里释放。
		if (springManaged()) {
			return DataSourceUtils.getConnection(this.dataSource);
		}
		if (this.current == null) {
			this.current = DataSourceUtils.getConnection(this.dataSource);
		}
		return this.current;
	}

	@Override
	public void begin() throws SQLException {
		if (springManaged()) {
			return;
		}
		if (this.manualTransaction) {
			throw new IllegalStateException("nested explicit transaction is not supported");
		}
		Connection conn = getConnection();
		conn.setAutoCommit(false);
		this.manualTransaction = true;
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
		if (this.manualTransaction && this.current != null) {
			rollback();
			return;
		}
		Connection conn = this.current;
		this.current = null;
		this.manualTransaction = false;
		release(conn);
	}

	@Override
	public boolean isTransactionActive() {
		return this.manualTransaction || TransactionSynchronizationManager.isActualTransactionActive();
	}

	private boolean springManaged() {
		return TransactionSynchronizationManager.isSynchronizationActive();
	}

	private void endTransaction(boolean commit) throws SQLException {
		if (springManaged()) {
			return;
		}
		if (!this.manualTransaction || this.current == null) {
			return;
		}
		Connection conn = this.current;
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
			this.manualTransaction = false;
			this.current = null;
			try {
				conn.setAutoCommit(true);
			}
			catch (SQLException ex) {
				failure = record(failure, ex);
			}
			release(conn);
		}
		if (failure != null) {
			throw failure;
		}
	}

	private void release(Connection conn) {
		if (conn != null && !DataSourceUtils.isConnectionTransactional(conn, this.dataSource)) {
			DataSourceUtils.releaseConnection(conn, this.dataSource);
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
