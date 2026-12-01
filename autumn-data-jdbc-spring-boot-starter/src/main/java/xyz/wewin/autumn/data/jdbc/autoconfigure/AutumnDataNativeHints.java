package xyz.wewin.autumn.data.jdbc.autoconfigure;

import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;

import xyz.wewin.autumn.data.common.meta.MetaClass;
import xyz.wewin.autumn.data.common.meta.MetaCollection;
import xyz.wewin.autumn.data.common.meta.MetaProperty;

/**
 * GraalVM Native Image 运行期声明（经 {@code META-INF/spring/aot.factories} 注册，
 * Spring AOT 构建期会把这些声明合并进 native-image 的 reachability metadata）。
 *
 * <p>动态层全程不生成类、不反射，唯一需要声明的是三件「给外部框架看」的东西：</p>
 * <ol>
 *     <li>{@link MetaClass}/{@link MetaProperty}/{@link MetaCollection} 的公开方法：
 *     Jackson 序列化返回值里的参数实体（{@code insertedParams} 之类）时按 getter 取属性，
 *     不声明的话 native 里只会输出 {@code {}}；</li>
 *     <li>{@code meta-model.json}：{@code MetaUtil} 类加载时读取的元模型；</li>
 *     <li>classpath 兜底语句库 {@code meta-data/**}{@code .xml}，以及编译期处理器产出的
 *     {@code META-INF/autumn-data/repositories} 清单（{@code RepositoryRegistrar} 用
 *     {@link ClassLoader#getResources(String)} 读取，native 默认不打包资源）。</li>
 * </ol>
 */
public class AutumnDataNativeHints implements RuntimeHintsRegistrar {

	@Override
	public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
		hints.reflection().registerType(MetaClass.class, MemberCategory.INVOKE_PUBLIC_METHODS);
		hints.reflection().registerType(MetaProperty.class, MemberCategory.INVOKE_PUBLIC_METHODS);
		hints.reflection().registerType(MetaCollection.class, MemberCategory.INVOKE_PUBLIC_METHODS);
		hints.resources().registerPattern("meta-model.json");
		hints.resources().registerPattern("meta-data/**/*.xml");
		hints.resources().registerPattern("META-INF/autumn-data/repositories");
	}
}
