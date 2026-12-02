package xyz.wewin.autumn.data.meta.jdbc.engine.view;

import java.math.BigDecimal;

/** 普通 POJO resultType 的测试载体：无参构造 + 私有字段 + setter。 */
public class OrderView {

	private String orderNo;

	private BigDecimal amount;

	private int status;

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

	public int getStatus() {
		return this.status;
	}

	public void setStatus(int status) {
		this.status = status;
	}
}
