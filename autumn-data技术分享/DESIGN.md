# autumn-data 技术分享 — 设计规范

## 全局视觉约定

### ① 画布与安全区
- 画布 1280×720，padding 上下左右 60px，内容区 1160×600（y 60–660）
- 四区：页眉 60–84（眉题 14px muted + 贯通 1px 细线）、标题 108–165（36px Bold）、正文 189–646、页脚 670–700（14px，左口径右页码）
- 封面 / 目录 / 章节 / 结尾页无页脚

### ② 配色（科技互联网）
| 角色 | 色值 |
|---|---|
| 底色 bg | #FFFFFF |
| 正文色 | #12377F |
| 主色 accent | #175EEC |
| 辅色 | #8FBDF5 |
| 强调色 | #0036D8 |
| 浅色（卡底） | #E0ECFA |
| 分隔色 | #C9DCF5 |
| 辅助字 muted | #5C769E |
| 深底 deep_bg | #0C2050 |
| 深底字 on_deep | #FFFFFF |
| 主色深档 accent_t | #0E3FA8 |
- 主色只用于结论条、锚点数字、关键结论短语；正文页主色 ≤5%，Hero 页 15–20%
- 结论条全篇仅第 4、19 页使用；一页描边/浅底卡 ≤3

### ③ 字体系统
- 中文与西文：Microsoft YaHei（eaFontFamily 同）；代码块用等宽字体
- 封面主标 88px Bold / 章节大字 64px Bold / 巨型数字 72px Bold / 页面主标 36px Bold / 卡片小标 24px Bold / 正文 18px Regular / 标签 16px / 脚注 14px

### ④ 视觉母题
- 内容页主标题下 1px 贯通细线（#C9DCF5），页脚左下「autumn-data」署名与右下页码

### ⑤ 配图清单
- 全篇结构化图形使用内联 SVG / Box 流程链，不生成位图；无摄影素材

## 逐页设计

| # | title | type | role | rhythm | layout | visual | density | anti_pattern | description |
|---|---|---|---|---|---|---|---|---|---|
| 01 | autumn-data 技术分享 | cover | hero | peak | 大字报式 | 深底满版 + 88px 主标 | 约 60 字 / 留白 45% | 禁卡片拼贴、禁页脚 | 主题：编译期静态仓储与运行期动态表 CRUD，零反射代理、核心零 Spring |
| 02 | 目录 | catalog | supporting | valley | 经典纵排 | 4 章编号纵排清单 | 约 80 字 / 留白 50% | 禁卡片、禁简述 | 01 定位与选型、02 静态仓储、03 动态表、04 对标与落地 |
| 03 | 01 定位与选型 | section | transition | transition | 极简章节条 | 超大编号 + 章节名 | 约 30 字 / 留白 65% | 禁正文段落 | 交代 Spring Data JDBC 与 MyBatis 之间的定位 |
| 04 | 为什么要再做一套数据访问层 | content | supporting | valley | 对比式 + 结论条 | 三列对照 + 底部结论条 | 约 260 字 / 留白 18% | 禁对称卡片均分 | Spring Data JDBC 方法名与编译期安全的取舍、MyBatis 手写 SQL 与动态表缺口、autumn 的切入口 |
| 05 | 七模块分层：静态与动态两条线 | content | supporting | valley | 分层架构（S1） | SVG 分层架构图 | 约 220 字 / 留白 20% | 禁等宽卡片横排 | common / jdbc / compiler / starter / meta-jdbc / starter-using / benchmark 的依赖与职责 |
| 06 | 三条硬约束与职责边界 | content | supporting | valley | 左标题色块 + 右内容（C5） | 左侧主色块 + 右侧三条编号块 | 约 240 字 / 留白 22% | 禁三等分卡片 | 零反射代理、核心零 Spring、一套 XML AST；静态线与动态线各自适用边界 |
| 07 | 02 静态仓储：使用与原理 | section | transition | transition | 极简章节条 | 超大编号 + 章节名 | 约 30 字 / 留白 65% | 禁正文段落 | 从接口写法到编译期生成 |
| 08 | 静态线快速上手 | content | supporting | valley | 左代码右要点（a） | CodeBlock 占 62% + 右侧步骤 | 约 160 字 + 代码 16 行 / 留白 15% | 禁对半分 | Maven BOM + proc=full + @AutumnRepository + findByStatus |
| 09 | 静态线能力清单 | content | supporting | valley | 详述面板（C8） | 2×3 分组功能矩阵 | 约 300 字 / 留白 15% | 禁空泛卖点词 | 派生查询关键词、VO 投影、@Query、聚合保存/级联删除、分页排序、方言引号 |
| 10 | 实现原理①：编译期生成链 | content | hero | peak | 流程链（F1） | 5 步横向流程 + 产物条 | 约 230 字 / 留白 22% | 禁等宽卡片横排 | APT → EntityIntrospector → DerivedQueryParser → CrudSqlGenerator → ImplementationSource → 清单与 Bean 注册 |
| 11 | 03 动态表：使用与原理 | section | transition | transition | 极简章节条 | 超大编号 + 章节名 | 约 30 字 / 留白 65% | 禁正文段落 | 运行期建表、不重启直接读写 |
| 12 | 动态线快速上手 | content | supporting | valley | 代码主导（b） | CodeBlock 占 58% + 下方三条要点 | 约 170 字 + 代码 17 行 / 留白 15% | 禁对半分 | install / newEntity / save / findById / findPage / MetaCriteria / of(池, 命名空间) |
| 13 | 动态资产与写入语义 | content | supporting | valley | 左标题色块 + 右内容（C5） | 左侧语义块 + 右侧三行资产说明 | 约 280 字 / 留白 16% | 禁卡片均分 | JSON 类定义、两份 XML（生成 vs 手写）、七条默认语句、changed('col') 变更集、逻辑删除语义 |
| 14 | 实现原理②：动态执行链 | content | supporting | valley | 流程链（F1） | 6 步流程 + LRU 缓存带 | 约 250 字 / 留白 18% | 禁大段文字 | 表结构懒加载 → JSON 定义覆盖 → 指纹生成 XML → AST 解释执行 → MetaClassShapeRowMapper 类型收口 |
| 15 | 实现原理③：事务与连接分层 | content | supporting | valley | 分层架构（S1） | SVG 连接源分层图 | 约 230 字 / 留白 20% | 禁装饰性图标 | ConnectionSource SPI、JdbcConnectionSource / SpringConnectionSource、PerThread 包装、inTransaction、Native Image |
| 16 | 04 对标、优缺点与落地 | section | transition | transition | 极简章节条 | 超大编号 + 章节名 | 约 30 字 / 留白 65% | 禁正文段落 | 横向比较与选型 |
| 17 | 三方对照：Spring Data JDBC / MyBatis / autumn-data | content | supporting | valley | 表格壳（D10） | 6 维对比表 | 约 280 字 / 留白 14% | 禁裸行列文字 | 解析时机、SQL 形态、代理与反射、依赖重量、动态表能力、Native Image |
| 18 | 性能实证与口径 | content | hero | peak | 单图主图 + 洞察（D2） | 横向条形图 + 读数条 | 约 210 字 / 留白 20% | 禁饼图、禁截断轴 | 100 行列表 26.36 vs 56.54 µs，纯映射 30.84 vs 64.93 µs；历史口径与写入路径短板 |
| 19 | 优点与代价 | content | supporting | valley | 对比式 + 结论条 | 左右两栏逐条对读 | 约 320 字 / 留白 14% | 禁对称均分卡片 | 5 条优势对 5 条真实代价（生态、方法名表达力、变更集成本、列索引开销、JDK 25） |
| 20 | 选型建议与落地路径 | content | supporting | valley | 编号块（C3） | 三类场景 + 运行命令 | 约 260 字 / 留白 18% | 禁页页结论条 | 何时用静态线、何时用动态线、何时仍选 MyBatis；构建与示例命令 |
| 21 | Q&A | ending | hero | peak | 收束金句 + 落款 | 深底大字 + 落款 | 约 40 字 / 留白 55% | 禁只写谢谢 | 收束主张与仓库地址、交流邀请 |
