package xyz.wewin.autumn.data.meta.jdbc.engine;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import xyz.wewin.autumn.data.common.mapper.MapperDefinition.ResultMapping;
import xyz.wewin.autumn.data.common.meta.MetaValueReader;
import xyz.wewin.autumn.data.jdbc.runtime.RowMapper;
import xyz.wewin.autumn.data.meta.jdbc.MetaSqlException;
import xyz.wewin.autumn.data.meta.jdbc.entity.MetaEntityColumns;
import xyz.wewin.autumn.data.meta.jdbc.metadata.MetaJdbcTypes;

/**
 * Java 类 resultType 的反射行映射：列标签 → 字段 / setter / record 组件。
 *
 * <p>只用于使用方在 XML 里显式声明的 Java 返回类型（{@code resultType="com.acme.Order"}），
 * 普通动态表仍走无反射的 {@link xyz.wewin.autumn.data.meta.jdbc.entity.MetaEntityModel} 读取器。
 * 名字匹配与动态层一致：大小写、下划线 / 驼峰都不敏感（{@code order_no} ↔ {@code orderNo}）。</p>
 *
 * <p>支持两种 Java 形状：</p>
 * <ul>
 *   <li><b>record</b> —— 按规范构造器的组件顺序填值，缺列给 null / 原始类型零值；</li>
 *   <li><b>普通类</b> —— 无参构造 + 非静态、非 final 字段（含继承链），字段不可写时退到
 *       {@code setXxx}。</li>
 * </ul>
 *
 * <p>GraalVM native image 下反射需要为这些返回类型注册 hint（与任何反射映射一样）；
 * 未注册时会在运行期得到明确的 {@link MetaSqlException}，不会静默返回空对象。</p>
 */
final class JavaBeanRowMapper<T> implements RowMapper<T> {

	private final Class<T> type;

	private final List<ResultMapping> mappings;

	private final BeanPlan plan;

	JavaBeanRowMapper(Class<T> type, List<ResultMapping> mappings) {
		this.type = type;
		this.mappings = List.copyOf(mappings);
		this.plan = BeanPlan.of(type);
	}

	@Override
	public T mapRow(ResultSet rs, int rowNum) throws SQLException {
		Map<String, Integer> labels = MetaEntityColumns.index(rs);
		Map<String, Integer> normalized = normalized(labels);
		return this.plan.record() ? mapRecord(rs, labels, normalized) : mapBean(rs, labels, normalized);
	}

	private T mapRecord(ResultSet rs, Map<String, Integer> labels, Map<String, Integer> normalized)
			throws SQLException {
		RecordComponent[] components = this.plan.components();
		Object[] values = new Object[components.length];
		for (int i = 0; i < components.length; i++) {
			values[i] = zero(components[i].getType());
		}
		if (this.mappings.isEmpty()) {
			for (int i = 0; i < components.length; i++) {
				RecordComponent component = components[i];
				Integer index = find(labels, normalized, component.getName());
				if (index != null) {
					values[i] = convert(rs.getObject(index), component.getType(), component.getName());
				}
			}
		}
		else {
			// 有 resultMap 时按映射表落值；映射表的 property 指向 record 组件名
			for (ResultMapping mapping : this.mappings) {
				Integer index = labels.get(mapping.column().toLowerCase(Locale.ROOT));
				if (index == null) {
					continue;
				}
				int componentIndex = componentIndex(components, mapping.property());
				if (componentIndex >= 0) {
					RecordComponent component = components[componentIndex];
					values[componentIndex] = convert(rs.getObject(index), component.getType(), component.getName());
				}
			}
		}
		try {
			return this.type.cast(this.plan.constructor().newInstance(values));
		}
		catch (ReflectiveOperationException ex) {
			throw new MetaSqlException("failed to instantiate record " + this.type.getName()
					+ " for resultType mapping", ex);
		}
	}

	private static int componentIndex(RecordComponent[] components, String property) {
		String normalized = MetaClassShapeRowMapper.identifier(property);
		for (int i = 0; i < components.length; i++) {
			if (MetaClassShapeRowMapper.identifier(components[i].getName()).equals(normalized)) {
				return i;
			}
		}
		return -1;
	}

	private T mapBean(ResultSet rs, Map<String, Integer> labels, Map<String, Integer> normalized)
			throws SQLException {
		T instance;
		try {
			instance = this.type.cast(this.plan.constructor().newInstance());
		}
		catch (ReflectiveOperationException ex) {
			throw new MetaSqlException("failed to instantiate " + this.type.getName()
					+ " for resultType mapping", ex);
		}
		if (this.mappings.isEmpty()) {
			for (Map.Entry<String, Integer> label : labels.entrySet()) {
				write(instance, label.getKey(), rs, label.getValue());
			}
			return instance;
		}
		for (ResultMapping mapping : this.mappings) {
			Integer index = labels.get(mapping.column().toLowerCase(Locale.ROOT));
			if (index != null) {
				write(instance, mapping.property(), rs, index);
			}
		}
		return instance;
	}

	private void write(T instance, String name, ResultSet rs, int index) throws SQLException {
		Member member = this.plan.members().get(MetaClassShapeRowMapper.identifier(name));
		if (member == null) {
			return;
		}
		Object value = convert(rs.getObject(index), member.type(), name);
		if (value == null && member.type().isPrimitive()) {
			return;
		}
		try {
			member.write(instance, value);
		}
		catch (ReflectiveOperationException ex) {
			throw new MetaSqlException("failed to write result column '" + name + "' into " + this.type.getName()
					+ "." + member.name(), ex);
		}
	}

	/**
	 * 结果集值 → Java 字段类型。先按声明类型收口，再处理反射映射里常见的几种跨类型：
	 * 枚举、{@code java.util.Date}、{@code OffsetDateTime}、{@code byte[]}。
	 */
	private static Object convert(Object raw, Class<?> target, String column) {
		Object value = MetaJdbcTypes.value(raw);
		if (value == null) {
			return null;
		}
		if (target == Object.class || target.isInstance(value)) {
			return value;
		}
		if (target == byte[].class && value instanceof byte[] bytes) {
			return bytes;
		}
		if (target.isEnum()) {
			String text = MetaValueReader.asString(value).trim();
			for (Object constant : target.getEnumConstants()) {
				Enum<?> candidate = (Enum<?>) constant;
				if (candidate.name().equals(text) || candidate.name().equalsIgnoreCase(text)) {
					return candidate;
				}
			}
			throw new MetaSqlException("result column '" + column + "' value '" + text
					+ "' is not a constant of enum " + target.getName());
		}
		if (target == java.util.Date.class && value instanceof LocalDateTime dateTime) {
			return Timestamp.valueOf(dateTime);
		}
		if (target == OffsetDateTime.class && value instanceof LocalDateTime dateTime) {
			return dateTime.atZone(java.time.ZoneId.systemDefault()).toOffsetDateTime();
		}
		Object converted = MetaValueReader.asType(value, target.getName());
		if (converted == null || wrap(target).isInstance(converted)) {
			return converted;
		}
		throw new MetaSqlException("result column '" + column + "' cannot be converted from " + value.getClass()
				+ " to " + target.getName());
	}

	private static Class<?> wrap(Class<?> type) {
		if (!type.isPrimitive()) {
			return type;
		}
		return switch (type.getName()) {
			case "int" -> Integer.class;
			case "long" -> Long.class;
			case "double" -> Double.class;
			case "float" -> Float.class;
			case "short" -> Short.class;
			case "byte" -> Byte.class;
			case "boolean" -> Boolean.class;
			case "char" -> Character.class;
			default -> type;
		};
	}

	private static Object zero(Class<?> type) {
		if (!type.isPrimitive()) {
			return null;
		}
		return switch (type.getName()) {
			case "boolean" -> false;
			case "char" -> (char) 0;
			case "byte" -> (byte) 0;
			case "short" -> (short) 0;
			case "int" -> 0;
			case "long" -> 0L;
			case "float" -> 0f;
			case "double" -> 0d;
			default -> null;
		};
	}

	/** 列标签 → 归一标识符 → 序号；与字段 / setter / record 组件同名匹配。 */
	private static Map<String, Integer> normalized(Map<String, Integer> labels) {
		Map<String, Integer> normalized = new LinkedHashMap<>();
		for (Map.Entry<String, Integer> label : labels.entrySet()) {
			normalized.putIfAbsent(MetaClassShapeRowMapper.identifier(label.getKey()), label.getValue());
		}
		return normalized;
	}

	private static Integer find(Map<String, Integer> labels, Map<String, Integer> normalized, String name) {
		Integer direct = labels.get(name.toLowerCase(Locale.ROOT));
		return direct != null ? direct : normalized.get(MetaClassShapeRowMapper.identifier(name));
	}

	/** 一个可写成员：字段或 setter。 */
	private record Member(String name, Class<?> type, Field field, Method setter) {

		void write(Object instance, Object value) throws ReflectiveOperationException {
			if (this.field != null) {
				this.field.set(instance, value);
				return;
			}
			this.setter.invoke(instance, value);
		}
	}

	/** 类形状：record 组件 / 普通类字段与 setter / 唯一构造器。 */
	private record BeanPlan(Constructor<?> constructor, RecordComponent[] components, Map<String, Member> members) {

		boolean record() {
			return this.components != null;
		}

		static BeanPlan of(Class<?> type) {
			if (type.isInterface() || type.isEnum() || type.isAnnotation() || type.isArray() || Modifier.isAbstract(type.getModifiers())) {
				throw new MetaSqlException("resultType " + type.getName()
						+ " is not instantiable for row mapping; use a class, record or meta-class definition");
			}
			if (type.isRecord()) {
				try {
					Constructor<?> canonical = type.getDeclaredConstructor(
							java.util.Arrays.stream(type.getRecordComponents()).map(RecordComponent::getType)
									.toArray(Class<?>[]::new));
					canonical.trySetAccessible();
					return new BeanPlan(canonical, type.getRecordComponents(), Map.of());
				}
				catch (NoSuchMethodException ex) {
					throw new MetaSqlException("record " + type.getName() + " has no canonical constructor", ex);
				}
			}
			Constructor<?> constructor;
			try {
				constructor = type.getDeclaredConstructor();
				constructor.trySetAccessible();
			}
			catch (NoSuchMethodException ex) {
				throw new MetaSqlException("resultType " + type.getName() + " needs a no-arg constructor"
						+ " (or use a record); reflection mapping cannot pick another constructor", ex);
			}
			Map<String, Member> members = new LinkedHashMap<>();
			for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
				for (Field field : current.getDeclaredFields()) {
					if (Modifier.isStatic(field.getModifiers()) || field.isSynthetic()
							|| Modifier.isFinal(field.getModifiers())) {
						continue;
					}
					field.trySetAccessible();
					members.putIfAbsent(MetaClassShapeRowMapper.identifier(field.getName()),
							new Member(field.getName(), field.getType(), field, null));
				}
			}
			for (Method method : type.getMethods()) {
				if (Modifier.isStatic(method.getModifiers()) || method.isSynthetic() || method.getParameterCount() != 1
						|| !method.getName().startsWith("set") || method.getName().length() < 4) {
					continue;
				}
				String property = decapitalize(method.getName().substring(3));
				members.putIfAbsent(MetaClassShapeRowMapper.identifier(property),
						new Member(property, method.getParameterTypes()[0], null, method));
			}
			return new BeanPlan(constructor, null, Map.copyOf(members));
		}

		private static String decapitalize(String name) {
			if (name.isEmpty() || (name.length() > 1 && Character.isUpperCase(name.charAt(1)))) {
				return name;
			}
			return Character.toLowerCase(name.charAt(0)) + name.substring(1);
		}
	}
}
