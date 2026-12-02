package xyz.wewin.autumn.data.jdbc.runtime;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * 按「当前线程 + 当前 {@link ConnectionSource}」记录操作嵌套深度。
 *
 * <p>{@link AutumnJdbc} 与动态层都会声明操作边界；分页、批量、复合查询内部又会调用别的公开方法。
 * 只有最外层操作结束时才允许归还连接，避免一次操作被拆到多条连接上。</p>
 */
final class ConnectionOperations {

	private static final ThreadLocal<Map<ConnectionSource, Integer>> DEPTH = new ThreadLocal<>();

	private ConnectionOperations() {
	}

	static void begin(ConnectionSource source) {
		Map<ConnectionSource, Integer> map = DEPTH.get();
		if (map == null) {
			map = new IdentityHashMap<>();
			DEPTH.set(map);
		}
		map.merge(source, 1, Integer::sum);
	}

	/** @return true 表示最外层操作结束，可以归还连接 */
	static boolean end(ConnectionSource source) {
		Map<ConnectionSource, Integer> map = DEPTH.get();
		if (map == null) {
			return true;
		}
		Integer depth = map.get(source);
		if (depth == null || depth <= 1) {
			map.remove(source);
			if (map.isEmpty()) {
				DEPTH.remove();
			}
			return true;
		}
		map.put(source, depth - 1);
		return false;
	}
}
