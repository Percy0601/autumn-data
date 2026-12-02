package xyz.wewin.autumn.data.jdbc.runtime;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * 连接与事务的抽象（对标 MyBatis 的 {@code Transaction}）。
 *
 * <p>核心零 Spring：默认实现 {@link JdbcConnectionSource} 用原生 JDBC 管理连接与提交/回滚；
 * 在 Spring 环境下由 starter 提供 {@code SpringConnectionSource} 适配器，把连接交给 Spring 的
 * {@code DataSourceUtils}，从而复用已有 {@code @Transactional} 绑定的连接。</p>
 *
 * <p>调用方用 {@link #beginOperation()} / {@link #endOperation()} 声明一次数据访问边界：
 * 方法内多条语句共用同一条连接，最外层结束时才由 {@link #release()} 归还。显式事务或 Spring
 * 事务期间 {@code release()} 不归还，由事务管理器负责收尾。</p>
 */
public interface ConnectionSource {

	/** 取一条连接（同一事务范围内应返回同一连接）。 */
	Connection getConnection() throws SQLException;

	/** 开启事务（autocommit=false）。无 Spring 时由自带实现直接管理。 */
	void begin() throws SQLException;

	/** 提交。Spring 环境下若已在 Spring 事务中则为 no-op。 */
	void commit() throws SQLException;

	/** 回滚。Spring 环境下若已在 Spring 事务中则为 no-op。 */
	void rollback() throws SQLException;

	/** 归还/关闭连接。Spring 环境下由 {@code DataSourceUtils} 释放（不真正关闭池连接）。 */
	void close() throws SQLException;

	/** 是否处于显式事务中（autocommit 已关闭且未提交/回滚）。 */
	boolean isTransactionActive();

	/** 声明一次数据访问操作开始；允许嵌套，只有最外层结束才归还连接。 */
	default void beginOperation() {
		ConnectionOperations.begin(this);
	}

	/** 声明一次数据访问操作结束；最外层会触发 {@link #release()}。 */
	default void endOperation() throws SQLException {
		if (ConnectionOperations.end(this)) {
			release();
		}
	}

	/** 操作结束后的连接归还：显式事务 / Spring 事务期间不归还。 */
	default void release() throws SQLException {
		if (!isTransactionActive()) {
			close();
		}
	}
}
