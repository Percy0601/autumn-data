package xyz.wewin.autumn.data.meta.jdbc.engine.view;

import java.math.BigDecimal;

/**
 * 与同名 MetaClass 定义共存的 Java 类：用于验证“同名同路径以 meta-class 为准”。
 */
public class MetaOrder {

	private String orderNo;

	private BigDecimal amount;

	public String getOrderNo() {
		return this.orderNo;
	}

	public void setOrderNo(String orderNo) {
		this.orderNo = orderNo;
	}

	public BigDecimal getAmount() {
		return this.amount;
	}

	public void setAmount(BigDecimal amount) {
		this.amount = amount;
	}
}
