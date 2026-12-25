package xyz.wewin.autumn.data.using.demo.entity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * 静态仓储线的示例实体：有真实 Java 字段、列名在编译期就定死。
 *
 * <p>与动态表的 {@code MetaClass} 是两条线：这里的列清单来自本类的字段与 JPA 注解，
 * 由 {@code autumn-data-jdbc-compiler} 在编译期读出来生成 SQL 常量与行映射代码，
 * 运行期不读数据库元数据、不生成代理、不做反射。列名缺省按字段名转下划线
 * （{@code createdAt → created_at}），需要别的名字用 {@code @Column(name)} 覆盖。</p>
 *
 * <p>对应表结构见 {@code src/main/resources/db/demo-product-schema.sql}：
 * 主键自增、{@code sku} 唯一、逻辑状态 {@code status}（1 上架 / 0 下架）。</p>
 */
@Entity
@Table(name = "demo_product")
public class Product {

	@Id
	@GeneratedValue
	private Long id;

	/** 商品编号，业务唯一键（演示派生查询 findBySku）。 */
	private String sku;

	private String name;

	private BigDecimal price;

	private Integer stock;

	/** 1 上架 / 0 下架。 */
	private Integer status;

	@Column(name = "created_at")
	private LocalDateTime createdAt;

	public Long getId() {
		return this.id;
	}

	public void setId(Long id) {
		this.id = id;
	}

	public String getSku() {
		return this.sku;
	}

	public void setSku(String sku) {
		this.sku = sku;
	}

	public String getName() {
		return this.name;
	}

	public void setName(String name) {
		this.name = name;
	}

	public BigDecimal getPrice() {
		return this.price;
	}

	public void setPrice(BigDecimal price) {
		this.price = price;
	}

	public Integer getStock() {
		return this.stock;
	}

	public void setStock(Integer stock) {
		this.stock = stock;
	}

	public Integer getStatus() {
		return this.status;
	}

	public void setStatus(Integer status) {
		this.status = status;
	}

	public LocalDateTime getCreatedAt() {
		return this.createdAt;
	}

	public void setCreatedAt(LocalDateTime createdAt) {
		this.createdAt = createdAt;
	}
}
