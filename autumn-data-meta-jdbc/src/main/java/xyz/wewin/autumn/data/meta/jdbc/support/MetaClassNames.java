package xyz.wewin.autumn.data.meta.jdbc.support;

import xyz.wewin.autumn.data.meta.jdbc.MetaSqlException;

/**
 * MetaClass 全称与文件路径的换算：全称 = {@code namespace + "." + name}，
 * 路径按标准 Java 包的约定把点换成目录。
 *
 * <pre>
 * PUBLIC.DEMO_ORDER          → PUBLIC/DEMO_ORDER.json
 * com.acme.sales.Order       → com/acme/sales/Order.json
 * SYS$DATA.ORDER-ITEM        → SYS_DATA/ORDER-ITEM.json
 * </pre>
 *
 * <p>resultType 只接受全称：至少两段，每段非空且不含路径分隔符、空白、控制字符与
 * Windows 非法字符。段<b>不要求</b>是合法 Java 标识符 —— MetaClass 全称来自 schema / 表名，
 * 低代码平台里 {@code -}、{@code $}、数字开头都很常见；落盘时每段统一过
 * {@link MetaDirectories#safeFileName(String)}，因此不会越出目录，也不会被同名不同包的
 * 定义误认（由文件里声明的 {@code namespace + name} 二次核对）。</p>
 *
 * <p>简单名、{@code map}、{@code metaclass} 这些旧写法一律拒绝，避免“同一个名字到底指哪个类”
 * 的歧义。</p>
 */
public final class MetaClassNames {

	private MetaClassNames() {
	}

	/** 解析后的全称：原始值 / 包名 / 类名。 */
	public record Fqn(String value, String packageName, String simpleName) {

		/** 该全称是否带包（单段名只在兼容旧定义时出现，不用于 resultType）。 */
		public boolean qualified() {
			return !this.packageName.isEmpty();
		}
	}

	/**
	 * 解析并校验一个全称。
	 *
	 * @throws MetaSqlException 名字为空、少于两段或存在非法路径段
	 */
	public static Fqn parse(String fullyQualifiedName) {
		String value = fullyQualifiedName == null ? "" : fullyQualifiedName.trim();
		if (value.isEmpty()) {
			throw invalid(value, "must not be blank");
		}
		int lastDot = value.lastIndexOf('.');
		if (lastDot < 0) {
			throw invalid(value, "must be fully qualified (package.ClassName), simple names are not accepted");
		}
		String packageName = value.substring(0, lastDot);
		String simpleName = value.substring(lastDot + 1);
		if (packageName.isEmpty() || simpleName.isEmpty()) {
			throw invalid(value, "must be fully qualified (package.ClassName)");
		}
		if (value.startsWith(".") || value.endsWith(".") || value.contains("..")) {
			throw invalid(value, "must not contain empty name segments");
		}
		for (String segment : packageName.split("\\.")) {
			if (!isPathSegment(segment)) {
				throw invalid(value, "package segment '" + segment + "' is not a valid path segment");
			}
		}
		if (!isPathSegment(simpleName)) {
			throw invalid(value, "class name '" + simpleName + "' is not a valid path segment");
		}
		return new Fqn(value, packageName, simpleName);
	}

	/** resultType 入口：不是全称直接报错，并给出两种合法写法。 */
	public static Fqn requireQualified(String resultType) {
		try {
			return parse(resultType);
		}
		catch (MetaSqlException ex) {
			throw new MetaSqlException("resultType '" + (resultType == null ? "" : resultType)
					+ "' must be fully qualified (" + ex.getMessage() + "): a meta-class FQN such as"
					+ " PUBLIC.DEMO_ORDER, or a Java class such as com.acme.Order (legacy simple names /"
					+ " map / metaclass are no longer accepted)", ex);
		}
	}

	/** namespace + name → 全称；namespace 为空时退化成单段名（仅旧定义兼容用）。 */
	public static String join(String namespace, String name) {
		String simple = name == null ? "" : name.trim();
		String prefix = namespace == null ? "" : namespace.trim();
		return prefix.isEmpty() ? simple : prefix + "." + simple;
	}

	/**
	 * 包名 → 目录前缀；每段过 {@link MetaDirectories#safeFileName(String)}，
	 * 保证来自 schema / 表名的任意字符串都不会拼出 {@code ..} 或绝对路径。
	 */
	public static String pathPrefix(String packageName) {
		if (packageName == null || packageName.isBlank()) {
			return "";
		}
		StringBuilder out = new StringBuilder();
		for (String segment : packageName.trim().split("\\.")) {
			if (segment.isEmpty()) {
				continue;
			}
			if (out.length() > 0) {
				out.append('/');
			}
			out.append(MetaDirectories.safeFileName(segment));
		}
		return out.toString();
	}

	/** 全称 → 相对路径（不带前导斜杠）。 */
	public static String path(String fullyQualifiedName, String suffix) {
		return path(parse(fullyQualifiedName), suffix);
	}

	/** 解析结果 → 相对路径（不带前导斜杠）。 */
	public static String path(Fqn fqn, String suffix) {
		String name = MetaDirectories.safeFileName(fqn.simpleName());
		String prefix = pathPrefix(fqn.packageName());
		return prefix.isEmpty() ? name + suffix : prefix + "/" + name + suffix;
	}

	/** 是否是可用于 resultType 的全称（不抛异常）。 */
	public static boolean isQualified(String name) {
		try {
			parse(name);
			return true;
		}
		catch (MetaSqlException ex) {
			return false;
		}
	}

	/** 段内禁止路径分隔符、Windows 非法字符、空白与控制字符；不要求 Java 标识符。 */
	private static boolean isPathSegment(String value) {
		if (value == null || value.isBlank()) {
			return false;
		}
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			if (Character.isWhitespace(c) || Character.isISOControl(c)
					|| "/\\:*?\"<>|".indexOf(c) >= 0) {
				return false;
			}
		}
		return true;
	}

	private static MetaSqlException invalid(String value, String reason) {
		return new MetaSqlException("invalid meta-class name '" + value + "': " + reason);
	}
}
