package xyz.wewin.autumn.data.using;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 使用方示例应用：模拟真实业务工程「只引 starter + 配 spring.datasource」的形态。
 *
 * <p>仓储实现由 autumn-data-jdbc-compiler 在编译期生成，由 starter 的注册器装成 Bean，
 * 使用方不需要任何装配代码。</p>
 *
 * <p>Native Image 下不需要额外登记资源：建表脚本走文件系统（{@code file:./sql/…}），
 * 自定义语句目录也优先读文件系统（{@code /opt/meta-data-custom} / 工程内 {@code meta-data-custom}），
 * 镜像里只留代码，改脚本不用重编。</p>
 */
@SpringBootApplication
public class UsingApplication {

	static void main(String[] args) {
		SpringApplication.run(UsingApplication.class, args);
	}
}
