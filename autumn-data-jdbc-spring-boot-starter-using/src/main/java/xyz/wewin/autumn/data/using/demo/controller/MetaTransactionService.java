package xyz.wewin.autumn.data.using.demo.controller;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import xyz.wewin.autumn.data.common.meta.MetaClass;
import xyz.wewin.autumn.data.meta.jdbc.MetaMapper;

/**
 * 演示「Spring 事务管理器 + autumn-data 动态仓储」落在同一个事务边界上。
 *
 * <p>独立成 Bean 而不是写在控制器里：{@code @Transactional} 靠代理生效，同类内部自调用不会走代理。
 * 这里混用两种数据访问方式——动态层 {@link MetaMapper} 与 Spring 原生 {@link JdbcOperations}——
 * 两者都通过同一个 DataSource 加入外层事务，因此：
 * <ul>
 *   <li>JdbcTemplate 改过的行，事务内的 MetaMapper 立刻能读出来（同一连接，未提交可见）；</li>
 *   <li>抛异常时两边的写一起回滚，不会留下半截数据。</li>
 * </ul>
 *
 * <p>事务管理器来自 starter 自动配置（容器已有任意 {@code TransactionManager} 时退让，
 * 否则补一个 {@code JdbcTransactionManager}），所以使用方只引 starter + 配数据源即可。</p>
 */
@Service
public class MetaTransactionService {

	private final JdbcOperations jdbc;

	private final PlatformTransactionManager transactionManager;

	public MetaTransactionService(JdbcOperations jdbc, PlatformTransactionManager transactionManager) {
		this.jdbc = jdbc;
		this.transactionManager = transactionManager;
	}

	/**
	 * 声明式事务提交：动态层写一行 → JdbcTemplate 改同一行 → 事务内再用动态层读回来。
	 * {@code remarkInTx} 只有两侧共用同一连接时才会是非 null。
	 */
	@Transactional
	public Map<String, Object> commitMixed(String formNo) {
		MetaClass saved = insert(formNo, "tx-commit");
		int jdbcUpdated = this.jdbc.update("UPDATE " + MetaDataController.TABLE + " SET remark = ? WHERE id = ?",
				"tx-mixed", saved.get("id"));
		MetaClass inTx = MetaMapper.findById(MetaDataController.TABLE, saved.get("id")).orElseThrow();
		Map<String, Object> out = linked("txActive", TransactionSynchronizationManager.isActualTransactionActive(),
				"id", saved.get("id"), "jdbcUpdated", jdbcUpdated,
				"remarkInTx", inTx.getString("remark"), "title", inTx.getString("title"));
		return out;
	}

	/** RuntimeException：Spring 默认回滚。 */
	@Transactional
	public void rollbackOnRuntimeException(String formNo) {
		insert(formNo, "tx-rollback-runtime");
		throw new IllegalStateException("demo rollback: " + formNo);
	}

	/** 受检异常：Spring 默认不回滚，显式 rollbackFor 才回滚。 */
	@Transactional(rollbackFor = Exception.class)
	public void rollbackOnCheckedException(String formNo) throws Exception {
		insert(formNo, "tx-rollback-checked");
		throw new Exception("demo checked rollback: " + formNo);
	}

	/**
	 * 编程式事务：不依赖 AOP 代理，验证动态层也能直接加入 {@link TransactionTemplate} 的事务。
	 */
	public Map<String, Object> programmaticRollback(String formNo) {
		TransactionTemplate template = new TransactionTemplate(this.transactionManager);
		template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
		try {
			template.executeWithoutResult(status -> {
				insert(formNo, "tx-rollback-programmatic");
				throw new IllegalStateException("demo programmatic rollback: " + formNo);
			});
		}
		catch (IllegalStateException expected) {
			return linked("rolledBack", true, "reason", expected.getMessage(), "rows", countByFormNo(formNo));
		}
		return linked("rolledBack", false, "reason", "no exception was thrown", "rows", countByFormNo(formNo));
	}

	/** 硬查物理行：绕开 MetaMapper 的逻辑删除过滤，回滚验证必须看真实行数。 */
	public long countByFormNo(String formNo) {
		Long count = this.jdbc.queryForObject("SELECT COUNT(*) FROM " + MetaDataController.TABLE
				+ " WHERE form_no = ?", Long.class, formNo);
		return count == null ? 0L : count;
	}

	private static MetaClass insert(String formNo, String title) {
		MetaClass row = MetaMapper.newEntity(MetaDataController.TABLE);
		row.set("form_no", formNo);
		row.set("title", title);
		row.set("amount", new BigDecimal("3.21"));
		row.set("status", 7);
		return MetaMapper.save(row);
	}

	private static Map<String, Object> linked(Object... nameValues) {
		Map<String, Object> out = new LinkedHashMap<>();
		for (int i = 0; i < nameValues.length; i += 2) {
			out.put((String) nameValues[i], nameValues[i + 1]);
		}
		return out;
	}
}
