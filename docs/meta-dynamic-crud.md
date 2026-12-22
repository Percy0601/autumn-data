# 动态表 CRUD（autumn-data-meta-jdbc）

面向运行期设计出来的单据 / 基础资料：**低代码平台的底层基座**。表结构在运行期变化，服务不重启、
工程不重新编译，就能按表名做 CRUD。实体统一用 `autumn-data-common` 的
[`MetaClass`](../autumn-data-common/src/main/java/xyz/wewin/autumn/data/common/meta/MetaClass.java)：
每行一份属性列表，每个属性带 Java 类型 / JDBC 类型 / 主键 / 自增信息，读写都不用反射、不生成类。

两条线职责分明：`autumn-data-jdbc` + `autumn-data-jdbc-compiler` 是**编译期生成实现、完全静态**的仓储；
本模块是**完全动态、轻量、弹性懒加载**的另一条路径，只共用 common 的方言 / XML AST / `SqlBuild`。
硬约束：**重活推迟到首次访问**、**所有按表 / 按池增长的容器有界且 LRU**、**表结构变化可热更新**。

## 目录约定

**路径里没有数据源**：数据源只是连接（读写池、主从池），连的是同一套库；语句 XML、MetaClass JSON、VO
描述的都是「表结构 + 业务语义」，与连哪个池无关。目录只按**命名空间**分层，于是读池和写池共用
同一份文件、同一份解析结果，也不会落出多份内容相同的产物。

**默认命名空间是主路径**：文件直接落在根下，不套任何 `-default` 目录。两个根**结构同构**——`meta-data`
由框架运行时自动生成（`xml/` 放生成的默认语句，`class/` 放生成的 MetaClass 定义），`meta-data-custom`
归使用方手写（框架只读、绝不改写），`xml/` 放自定义 SQL，`class/` 放自定义实体类定义：

```
meta-data/                      框架生成根（运行时自动生成）
  xml/{表名}.xml                七条默认 SQL（框架运行时自动生成；结构指纹变化整份重写）
  class/{包路径}/{表名}.json    MetaClass 定义（框架缺失时生成模板）

meta-data-custom/               用户自定义根（使用方资产；框架只读、绝不覆盖；优先读取）
  xml/{表名}.xml                手写 SQL（同 id 覆盖生成的默认语句）
  class/{包路径}/{表名}.json    MetaClass 定义（手写优先于生成的 class 定义）
  class/{表名}.json             兼容：同目录下扁平布局（仅当文件内声明的全称与请求一致时命中）
```

**业务划分按命名空间分层**：命名空间非 `default` 时，在两个根的 `xml/`、`class/` 下套一层固定后缀
`-default`（已带后缀不重复加，`erp` → `erp-default`）：

```
meta-data/xml/{命名空间}-default/{表名}.xml
meta-data/class/{命名空间}-default/{包路径}/{表名}.json
meta-data-custom/xml/{命名空间}-default/{表名}.xml
meta-data-custom/class/{命名空间}-default/{包路径}/{表名}.json
```

`-default` 后缀顺带把业务作用域目录和根下固定的 `xml` / `class` 隔开：命名空间恰好叫 `class` 时，
不会和根下的 `class/` 撞在一起。

旧布局不再读取：`{root}/{数据源}-default/{命名空间}-default/...`、`spec/xml/...`、`spec/{包路径}/{表名}.json`。
升级时把使用方手写资产从 `{根}/spec/...`（或 `{根}/{命名空间}-default/spec/...`）搬到
`meta-data-custom/xml/...`、`meta-data-custom/class/...`（业务命名空间同样套 `{命名空间}-default/`）。

- 两个根各自是一条**读链**，都遵循**约定优于配置**：配置值为各自默认名（`meta-data` / `meta-data-custom`）时
  走约定链 **`/opt/<根名>` > 工程内 `<根名>` > classpath**（classpath 永远最后、只读；自定义系统目录是生成
  系统目录的同父目录名加 `-custom`，默认 `/opt/meta-data-custom`）；显式配置了根列表就**完全按配置顺序**，
  不再自动追加 `/opt`、工程目录与 classpath —— 自定义优先于约定，显式配置也永远不会被 `/opt` 压过。
- **读优先级**：语句同 id 时自定义 XML 覆盖生成文件里的默认语句；定义文件按 `meta-data-custom/class` 在前、
  `meta-data/class` 在后，classpath 同理（`meta-data-custom` 前缀在前）。读文件按链取第一个命中。
- **写文件只落生成链第一个可写目录根**（classpath 从不写；`/opt` 可写时框架同样往里落生成物）；
  自定义根框架只读，绝不写入。
- `autumn.data.meta.mapper.meta-directory`（生成链，默认 `meta-data`）与
  `autumn.data.meta.mapper.custom-directory`（自定义链，默认 `meta-data-custom`）都可配置多个根
  （逗号 / 分号 / 换行分隔），条目可写普通路径或 `classpath:meta-data`；**声明顺序即优先级**；
  空串表示该链为空。
- `MetaDirectories.of(...)` 与 `resolve(...)` 完全等价，所有入口共用同一条读链；旧版不带自定义根参数的
  构造入口保留兼容，默认不读自定义目录。
- 系统目录位置可用 `-Dautumn.data.meta.system-root=/path` 覆盖（测试 / 非常规部署用）。
- 默认 classpath 资源根是 `meta-data` 与 `meta-data-custom`：默认命名空间扁平为
  `classpath:meta-data/xml/{表名}.xml`（自定义为 `classpath:meta-data-custom/xml/{表名}.xml`），
  业务命名空间套在类型目录下为 `classpath:meta-data/xml/{命名空间}-default/{表名}.xml`
  （自定义同理 `classpath:meta-data-custom/...`）。
- `xml` / `class` 在 `meta-data` 下归框架（运行时自动生成），在 `meta-data-custom` 下归使用方手写；
  **SQL 同 id 时自定义覆盖生成的默认语句**，因此可以换掉任何一条默认语句。
- `MetaMapper.of(池, 命名空间)` 把连接与业务边界固定在客户端句柄上；**池名只决定连哪台库，不进路径**，
  `of("read-pool", "erp")` 与 `of("write-pool", "erp")` 共用同一套目录下的同一份语句。
  单数据源无需调用它，静态门面默认走 `default`。

## 实体：一份 JSON 就是一个类定义

定义文件按**标准 Java 包路径**寻址：全称 = `namespace + "." + name`，文件在
`{包根}/{namespace 的点换成目录}/{name}.json`。例如 `PUBLIC.DEMO_ORDER` ↔
`PUBLIC/DEMO_ORDER.json`，`com.acme.sales.Order` ↔ `com/acme/sales/Order.json`。
框架运行时生成的模板写 `meta-data/class/{包路径}/{表名}.json`；使用方手写定义放在
`meta-data-custom/class/{包路径}/{表名}.json`（手写优先于生成的 class 定义）。
扁平布局 `meta-data-custom/class/{表名}.json` 仍兼容读取，但只有在文件里声明的 `namespace + name` 与请求全称一致时才算命中，
避免「同名不同包」被误认。完整可复制示例：
[`docs/examples/meta-data-custom/class/example-default/DEMO_ORDER.json`](examples/meta-data-custom/class/example-default/DEMO_ORDER.json)。

全称的每一段**不要求是合法 Java 标识符**（`-`、`$`、数字开头都可以，贴合运行期建表的真实表名 / schema），
但仍必须是全称（至少两段、段内不含路径分隔符 / 空白 / Windows 非法字符、不允许空段）；
落盘时每段统一过 `safeFileName(...)` 做路径安全化，例如 `SYS$DATA.ORDER-ITEM` ↔
`meta-data-custom/class/SYS_DATA/ORDER-ITEM.json`，既不会越界，也不会把同名不同包的定义误认。

```json
{
  "name" : "DEMO_ORDER",
  "namespace" : "PUBLIC",
  "metaType" : "ENTITY",
  "logicDeleteColumn" : null,
  "comment" : "按表结构生成一次；定义优先，只写你想改的键，其余以数据库为准",
  "properties" : [
    { "name" : "ID", "type" : "java.lang.Long", "jdbcType" : -5, "sqlTypeName" : "BIGINT", "nullable" : false, "primaryKey" : true, "autoIncrement" : true, "defaultValue" : null },
    { "name" : "AMOUNT", "type" : "java.math.BigDecimal", "jdbcType" : 3, "sqlTypeName" : "DECIMAL", "nullable" : true, "primaryKey" : false, "autoIncrement" : false, "defaultValue" : null }
  ]
}
```

语义：

| 键 | 作用 |
| --- | --- |
| `name` | 类名 = 物理表名；与表名不一致时告警并以库里的表名为准，避免 SQL 指错表 |
| `namespace` | 落到 `MetaClass.namespace`（schema），同时是全称的包段；参与结构指纹 |
| `metaType` | `ENTITY` / `VO` / `DTO`，默认 `ENTITY` |
| `logicDeleteColumn` | 指定逻辑删除列；为空时沿用自动探测 / 全局配置 |
| `comment` | 给人看的说明，框架忽略 |
| `properties[].type` | 字段 Java 类型全限定名；**读行时按它收口值**，所以 `property("AMOUNT").getType()` 与实际值一致 |
| `properties[].jdbcType` | JDBC 类型码（数字），绑定 / 校验用 |
| 其余属性键 | `typeName` / `sqlTypeName` / `nullable` / `primaryKey` / `autoIncrement` / `defaultValue` |

合并规则：**定义里写了的键以定义为准，没写的键从 `DatabaseMetaData` 补齐**；定义里声明但库里没有的列
会被忽略并告警。文件按时长 / 大小缓存，改完下一次访问自动生效。定义文件按命名空间读取：同一命名空间下，读池与写池共享同一份实体定义与同一份语句。

读出来的行是普通 `MetaClass`，但类型描述完整：

```java
MetaClass row = MetaMapper.findById("demo_order", 1L).orElseThrow();
row.getBigDecimal("amount");                       // 类型化读取
row.property("amount").getType();                  // java.math.BigDecimal
row.getProperties().stream().map(MetaProperty::getName).toList();
```

`MetaMapper.entityType(table)` 恒返回 `MetaClass.class`；普通动态表没有 javac、没有 `defineClass`、没有反射代理，
Native Image / JRE 环境同样可跑。

## 语句的 resultType：全称，MetaClass 优先

`<select>` 上的 `resultType` 决定**行形状**，不再由“语句挂在哪张表”决定。规则只有一条：

1. 必须是**全称**：MetaClass 的 `namespace.name`（如 `PUBLIC.DEMO_ORDER`）或 Java 类的 `com.acme.Order`；
   简单名、`map`、`metaclass` 等旧写法直接报错。
2. 先按全称找 MetaClass 定义（`meta-data-custom/class/<包路径>/<类名>.json` 优先，其次 `meta-data/class/<包路径>/<类名>.json`，兼容扁平文件）；找到就按定义返回 `MetaClass`。
3. 找不到再 `Class.forName`，按 Java 类反射映射。
4. **同名同路径两边都存在时以 MetaClass 为准**，不会因为 classpath 里恰好有个同名 Java 类而换掉行形状。

```xml
<!-- 返回定义里的 PUBLIC.DEMO_ORDER：属性按定义声明收口，结果集多出来的列补成动态属性 -->
<select id="viewOrder" resultType="PUBLIC.DEMO_ORDER">
    SELECT o.order_no, o.amount, c.customer_name
    FROM ${table} o JOIN customer c ON c.customer_no = o.customer_no
</select>

<!-- 返回 Java 实例：列名 order_no / amount / status 按大小写、下划线、驼峰不敏感匹配字段或 setter -->
<select id="orderView" resultType="com.acme.sales.OrderView">
    SELECT order_no, amount, status FROM ${table}
</select>
```

Java 类一侧的约束：

- 支持普通类（无参构造 + 非 final 字段 / `setXxx`）和 `record`（按规范构造器组件填值）；
- 抽象类、接口、没有无参构造的普通类会在第一次解析时报清楚原因；
- 反射映射只发生在**显式声明 Java resultType 的语句**上，默认七条语句和未声明 resultType 的语句仍走零反射读取器；
- GraalVM native image 下需要为这些 Java 返回类型注册反射 hint；没注册时运行期会报明确异常，不会静默返回空对象。

调用边界也要对上：普通 `selectList/selectOne/selectPage` 只接收 `MetaClass` 行，遇到 Java 类 resultType 会提示改用类型化重载：

```java
List<MetaClass> metaRows = MetaMapper.selectList("form_order", "viewOrder", params, MetaClass.class);
List<OrderView> beans = MetaMapper.selectList("form_order", "orderView", params, OrderView.class);
Optional<OrderView> one = MetaMapper.selectOne("form_order", "orderView", params, OrderView.class);
Page<OrderView> page = MetaMapper.selectPage("form_order", "orderView", params, Pageable.of(0, 20),
        OrderView.class);
```

有 `<resultMap>` 时只认映射表点名的列（与 MyBatis 的 resultMap 语义一致），未出现在结果集里的定义属性保持空值，
未映射的结果列不再额外收集；没有 `<resultMap>` 时按结果集列逐个匹配，定义里没声明的列补成动态属性，值不丢。

## SQL：meta-data-custom 手写 + meta-data 生成

完整可复制示例（覆盖 `<sql>/<include>`、`<resultMap>`、`<if>/<where>/<trim>/<foreach>/<choose>`、
`${table}`、`#{}`、`changed('col')`、默认语句覆盖）：
[`docs/examples/meta-data-custom/xml/example-default/DEMO_ORDER.xml`](examples/meta-data-custom/xml/example-default/DEMO_ORDER.xml)。

`meta-data/xml/{表名}.xml`（业务命名空间在 `xml/{命名空间}-default/{表名}.xml`）是框架运行时生成的完整文档，文件头带指纹：

```xml
<!-- AUTUMN-DATA GENERATED fingerprint=4-xxxx -->
<mapper namespace="default">
    <sql id="__autumn_columns">...</sql>
    <sql id="__autumn_where">...<where>...</where></sql>
    <select id="findList">...</select>
    <select id="findPage">...</select>
    <select id="findOne">...</select>
    <select id="findById">...</select>
    <insert id="save">...<if test="changed('col')">...</if>...</insert>
    <update id="update">...</update>
    <update id="delete">...</update>   <!-- 有逻辑删除列时是 UPDATE，否则 DELETE -->
</mapper>
```

- 七条默认语句固定为 `findList / findPage / findOne / findById / save / update / delete`，
  核心 CRUD 也读这七条语句，不在 Java 侧另拼 SQL。
- 指纹 = 生成器版本 + 表结构哈希（列顺序、名字、类型、主键、自增、可空）。指纹变了 **生成的 xml 整份重写**，
  没有生成块合并逻辑；使用方不要改生成的 xml 文件。
- 自定义文件（`meta-data-custom/xml/{表名}.xml`）框架只读。同 id 时自定义覆盖生成的默认语句，因此可以写一条 `<select id="findOne">`
  换掉默认语义，或写 `<delete id="delete">` 决定逻辑删 / 物理删。
- 只读 classpath / 纯内存模式（`generate-files=false`）下生成的 xml 文件不落盘，默认语句在内存兜底，
  默认语句照样可用。

SQL 方言与静态线完全共用 `autumn-data-common` 的 XML AST：`#{}` 解析期摘成 JDBC 绑定（值不进 SQL 文本），
`${}` 只做标识符拼接且过白名单，`${table}` 由框架按方言填好表名。`test` 只认 MyBatis 写法
（`a != null` / `a == 'x'` / `!a` / `a && b`），另有内置谓词 `changed('col')` 读实体变更集，
区分「这一列没动」和「显式置 NULL」。`<resultMap>` 在解析期展开成「结果列 → 属性名」映射。

## XML 文件驱动的自定义查询（不挂表，`MetaCustomMapper`）

表驱动之外，还可以按「**XML 文件路径 + 语句 id**」直接调用一份自定义查询 XML，不挂在任何表下，
适合联表 join、聚合 group by、函数、子查询这类复杂查询。示例：
[`meta-data-custom/xml/report/student_report.xml`](../meta-data-custom/xml/report/student_report.xml)。

**和 `MetaMapper` 完全分开**：`MetaMapper` / `MetaMapperClient` 的表驱动 API 保持原样，第一个参数永远是表名；
XML 驱动是独立门面 `MetaCustomMapper`（默认池静态方法），第一个参数是 XML 文件路径，第二个是语句 id，
返回泛型（`MetaClass` 或调用方声明的 VO）。多数据源用 `MetaMapper.of(pool)` 拿到的 `MetaMapperClient`
上的同名 `xml*` 方法（`xmlSelectList / xmlSelectOne / xmlSelectCount / xmlSelectPage / xmlSqlFor / xmlStatementIds`）。

**约定**：自定义 XML 只承载**查询类** `<select>`——列表 / 单行 / count / group by / 分页都是查询；
写操作（新增 / 修改 / 删除）用框架默认的 `save / update / delete`，不在自定义 XML 里写。
门面没有 `execute`；文件里的 `<insert>/<update>/<delete>` 不会被列出（`statementIds` 只列 `<select>`），
调用报「only support `<select>`」。

| 方法 | 说明 |
|---|---|
| `selectList(xmlPath, id, criteria[, limit][, type])` | 列表；`limit` 只跑一条 SELECT 不 count；`type` 为 VO 类 |
| `selectOne(xmlPath, id, criteria[, type])` | 单行，自动限 1 行，返回 `Optional` |
| `selectCount(xmlPath, id, criteria)` | 返回单个数字的 `<select>`：`COUNT(*)`、group by 计数、`SUM` 等 |
| `selectPage(xmlPath, id, criteria, pageable[, type])` | 分页，计数自动包一层 `SELECT COUNT(*) FROM (...)`，group by 也能翻页 |
| `sqlFor(xmlPath, id, criteria)` | 只抽取不执行，看渲染后的 SQL 与绑定值 |
| `statementIds(xmlPath)` | 列文件里可调用的查询语句 id |
| `criteria()` | 新建 `MetaCriteria` 条件构造器；各查询方法也可传 `null` 表示无条件 |

**条件参数是 `MetaCriteria`**（与表驱动共用同一个条件构造器，不挂表的 SQL 也能用
`eq/ne/gt/ge/lt/le/like/likeLeft/likeRight/notLike/in/notIn/between/notBetween/isNull/isNotNull`
以及 `and(..)/or(..)/not(..)` 嵌套分组与 `orderBy`）。条件列写自定义 SQL 里的列或别名限定列
（`column` / `alias.column`，只允许 ASCII 字母数字 `_` `$` 与点分段，不做表元数据校验、不加引号、
不追加逻辑删除过滤），值仍然全部走 `?` 绑定。

XML 用两个框架占位符接收条件，语句不声明却传了对应条件会直接报错（不静默忽略）：

| 占位符 | 展开结果 |
|---|---|
| `${criteria}` | 有条件是 `" AND (" + 条件 + ")"`，无条件为空串。推荐写 `<where>${criteria}</where>`（`<where>` 自动剥掉首部 `AND` 并补 `WHERE`）；已有 `WHERE ...` 的语句直接接在后面（如 `WHERE e.status = 1 ${criteria}`） |
| `${criteria.orderBy}` | 有排序是 `" ORDER BY 列 ASC/DESC, ..."`，无排序为空串；放在语句排序位置 |

**XML 文件路径解析**（相对路径以自定义链的 `{根}/xml/` 为根，文件放在自定义根 `xml/` 下任意子目录、任意文件名）：

1. `classpath:` 前缀：先按 `classpath:{自定义根}/xml/{路径}` 找，也接受 `classpath:meta-data-custom/xml/{路径}`；
2. 绝对路径，或相对工作目录已存在的文件：直接读该文件；
3. 相对路径（如 `report/student_report.xml`）：依次在 `{自定义根}/xml/`、`{自定义根}/` 下找，
   最后找 classpath 的 `{根}/xml/` 前缀；不得含 `..`，必须以 `.xml` 结尾。

**热重读**：文件进 XML 查询缓存，按「修改时间 + 长度」判活，改文件、先无后有、删掉再加回来都**不需要重启**；
classpath 内资源按目标文件时间戳判活（打包进 jar 后固定）。

**返回类型**：

- 语句不写 `resultType`：返回按结果集列动态构造的 `MetaClass`（每列是一个属性，带 JDBC 类型，
  `name` = 语句 id，`metaType` = DTO）；声明了 `<resultMap>` 时只映射点名的列（列别名 → 属性名）；
  传 `MetaClass.class` 也走这条；
- 语句写 `resultType`（全称）：写 MetaClass 定义全称返回该定义驱动的 `MetaClass`；
  写 Java VO 类全称（普通类或 `record`）则用类型化重载 `selectList(..., XxxVo.class)` /
  `selectOne(..., XxxVo.class)` / `selectPage(..., pageable, XxxVo.class)` 返回 VO；
  非类型化重载遇到 Java 类 resultType 会提示改用类型化重载。

```java
// 自定义 XML 查询：第一个参数文件路径，第二个参数语句 id，第三个参数 MetaCriteria 条件
MetaCriteria criteria = MetaCustomMapper.criteria()
        .eq("s.id", 1L)
        .like("c.course_name", "计算机")
        .orderByAsc("s.id", "c.course_no");
List<MetaClass> rows = MetaCustomMapper.selectList("report/student_report.xml", "studentCourses", criteria);
Optional<MetaClass> best = MetaCustomMapper.selectOne("report/student_report.xml", "bestEnrollment",
        MetaCustomMapper.criteria().in("c.course_no", "CS101", "MA201").not(w -> w.eq("s.name", "退课生")));
long count = MetaCustomMapper.selectCount("report/student_report.xml", "courseCount",
        MetaCustomMapper.criteria().eq("e.student_id", 1L));
Page<MetaClass> stats = MetaCustomMapper.selectPage("report/student_report.xml", "courseStats",
        MetaCustomMapper.criteria().notIn("c.course_no", "XX999"), Pageable.of(0, 2));  // group by 也能翻页
MetaCustomMapper.statementIds("report/student_report.xml");          // 文件里可调用的查询语句 id

// resultType 声明为 Java VO：用类型化重载，返回 VO 列表 / 分页
List<CourseStat> vo = MetaCustomMapper.selectList("report/student_report.xml", "courseStatsVo",
        MetaCustomMapper.criteria().gt("c.course_no", "A"), CourseStat.class);
Page<CourseStat> voPage = MetaCustomMapper.selectPage("report/student_report.xml", "courseStatsVo",
        null, Pageable.of(0, 2), CourseStat.class);
```

注意：`selectOne` 会自动限 1 行（SQL 里不要再写 `LIMIT 1`，否则会拼出两个 LIMIT）；
`MetaCriteria` 的值不能为 `null`，要判空用 `isNull(column)` / `isNotNull(column)`；
写操作走默认 `MetaMapper.save / update / delete`。

HTTP 演示端点（独立控制器 `MetaCustomDataController`，原 `MetaDataController` 未改）：

- `GET /metadata/custom/statements?file=report/student_report.xml`：列出文件里可调用的语句 id；
- `POST /metadata/custom/query`：请求体 `{ "file": "report/student_report.xml", "id": "studentCourses", "mode": "list|one|count|page", "where": {"and":[{"field":"c.course_name","op":"like","value":"数据"},{"not":{"field":"s.id","op":"in","value":[2,3]}}]}, "orderBy": [{"field":"e.score","desc":true}], "page": 0, "size": 10 }`，
  返回文件、语句 id、可用语句、条件回显、编译后的 `sql` 与绑定实参 `args`，以及按 `mode` 对应的
  `rows` / `row` / `count` 或分页字段；语句 `resultType` 为 Java VO 时再传 `"type": "VO 全称"` 走类型化重载返回 VO。

## API

```java
// 启动：单数据源一行装配，不必给池起名（Spring Boot 下由 starter 自动完成，无需手动 install）
MetaMapper.install(dataSource);
// 多数据源退路：MetaMapper.install(MetaMapperEngine.forDataSource("primary", dataSource));
MetaMapperClient client = MetaMapper.of("tenant-a", "erp");   // 池 + 命名空间

// 查询：返回通用 MetaClass
MetaClass row = MetaMapper.findById("form_order", 1L).orElseThrow();
MetaClass query = new MetaClass();
query.set("status", 1);
MetaMapper.findOne("form_order", query);
MetaMapper.findList("form_order", query);
Page<MetaClass> page = MetaMapper.findPage("form_order", query, Pageable.of(0, 20));
long total = page.total();                                   // 总数就是分页的 total

// 写入：只写赋过值 / 改过的列
MetaClass order = MetaMapper.defaultClient().newEntity("form_order");
order.set("order_no", "A001");
order.set("amount", "12.50");
MetaMapper.save(order);                                      // 自增主键回填并清脏
MetaMapper.saveAll(List.of(order, MetaMapper.defaultClient().newEntity("form_order")));
order.set("status", 2);
MetaMapper.update(order);                                    // 部分更新，写 null 才是置空
MetaMapper.delete(order);                                    // 执行 XML 里的 delete 语句

// 自定义语句（表驱动：第一个参数传表名）
client.selectList("form_order", "search", query);
client.selectOne("form_order", "byOrderNo", query);
client.selectCount("form_order", "countMatching", query);
client.selectPage("form_order", "search", query, Pageable.of(0, 20));
client.execute("form_order", "patch", query);
MarkedSql sql = client.sqlFor("form_order", "search", query); // 只看文本与绑定值
client.statementIds("form_order");                            // 默认 + meta-data-custom 自定义
client.ensureStatementFile("form_order");                     // 显式生成 / 刷新 xml/ 下的默认语句文件

// resultType 为 Java 类时用类型化重载（普通重载只接 MetaClass 行）
List<OrderView> beans = client.selectList("form_order", "orderView", query, OrderView.class);
Optional<OrderView> one = client.selectOne("form_order", "orderView", query, OrderView.class);
Page<OrderView> beanPage = client.selectPage("form_order", "orderView", query, Pageable.of(0, 20),
        OrderView.class);

// 缓存
MetaMapper.refresh("form_order");                    // 表结构 + 模型 + 语句 + 计划一起清
MetaMapper.cacheStats();
client.clearTableCache("form_order");                // 只清表结构快照
client.clearEntityCache("form_order");               // 只清实体模型读取器
client.clearStatementCache("form_order");            // 只清语句 AST 与执行计划
MetaClass rebuilt = client.reload("form_order");     // 清完立即回读元数据
```

静态门面只保留常用路径：`findById / findOne / findList / findPage`、`save / saveAll / update / delete`、
`selectList / selectOne / selectCount / selectPage / execute / sqlFor`，加上
`install / of / engine / entityType / statementIds / ensureStatementFile / refresh / cacheStats`。
限行查询 `findList(table, params, limit)` 只在 client 上。

## 有界缓存

统一走 `MetaCache` 接口（API 对齐 Caffeine），实现 `MetaLruCache`，工厂 `MetaCaches`，JDK-only：

| 缓存 | key | 上限配置 |
| --- | --- | --- |
| `MetaTableRegistry` 表快照 / 手工覆盖 | 表名 | `table-cache-size`（10000） |
| `MetaEntityRegistry` 实体模型 | 表名 + 结构指纹 | `table-cache-size` |
| `MetaModelStore` JSON 定义 | 文件 + 时间戳 | `table-cache-size` |
| `MetaSqlFileStore` auto / custom / 默认模板 | 命名空间 / 表、结构指纹 | `statement-cache-size`（1000） |
| `MetaPlanCache` 执行计划 | 形状指纹 + SQL 文本 | `table-cache-size` |
| `MetaMapperEngine` 池客户端 | 池名 | `table-cache-size` |

`refresh` 与在途加载并发时，失效会一并摘掉该 key 的加载占位，慢加载结束后不会把旧结构写回缓存。

## 配置

```properties
# 约定优于配置：不配（默认 meta-data / meta-data-custom）走 /opt/<根名> > 工程内 <根名> > classpath
# 显式配了就完全按声明顺序，不再自动追加约定项；空串 = 该链为空
autumn.data.meta.mapper.meta-directory=meta-data
# 用户自定义根（与生成根结构同构：xml/ + class/；框架只读、优先读取）
autumn.data.meta.mapper.custom-directory=meta-data-custom
# 自定义优先级（顺序即优先级，/opt 不会压过显式配置）：
# autumn.data.meta.mapper.meta-directory=/data/meta,/opt/meta-data,classpath:meta-data
# autumn.data.meta.mapper.custom-directory=/data/meta-custom,classpath:meta-data-custom
# autumn.data.meta.mapper.meta-directory=classpath:meta-data
autumn.data.meta.mapper.generate-files=true               # 是否落盘（默认语句在内存始终可用）
autumn.data.meta.mapper.table-cache-size=10000
autumn.data.meta.mapper.statement-cache-size=1000
autumn.data.meta.mapper.default-list-limit=1000
autumn.data.meta.mapper.logic-delete-columns=deleted_flag,del_flag,is_deleted
```

系统目录位置可用 `-Dautumn.data.meta.system-root=/path` 覆盖（默认 `/opt/meta-data`，自定义系统目录为同父目录
`-custom`，默认 `/opt/meta-data-custom`）。写文件只落生成链第一个可写目录根（`/opt` 可写时框架同样可以写入）；
读文件按读链取第一个命中。若希望 `/opt` 只读、生成物落工程目录，把 `/opt` 挂成只读即可，
或显式配置 `meta-directory=/opt/meta-data,<工程目录>` 自己排顺序。

Spring Boot 集成在 `autumn-data-jdbc-spring-boot-starter`：`SpringConnectionSource` 让动态层加入
`@Transactional`，连接池由 Boot 的 `DataSource` 提供。事务注解要放在独立 Bean（`@Service`）的方法上，
同类内部自调用不走代理；`starter-using` 的 `MetaTransactionService` / `POST /metadata/rows/batch`
是批量保存、任一行失败整批回滚的现成示例。

## 示例与验证

- 完整 JSON / XML 示例：`docs/examples/meta-data-custom/`，同内容复制到
  `autumn-data-meta-jdbc/src/test/resources/meta-data-custom/`，由 `MetaExampleDefinitionTest` 用真实 H2 表跑通；
- 上层用法：`autumn-data-jdbc-spring-boot-starter-using` 的 `MetaMapperXmlUsingTest`（自定义 / 生成 xml 分工、
  手写文件不改写、结构变化只重写生成的 xml、classpath 手写语句、删除语义、注入边界）与
  `MetaDataControllerTest`（HTTP 端到端）；
- 工作目录产物：生成物在 `target/meta-data/{xml,class}/`（默认命名空间，`class` 下按 `{schema}/{表名}.json` 放生成的
  类定义）或 `target/meta-data/{xml,class}/{命名空间}-default/`；用户手写资产放
  `target/meta-data-custom/{xml,class}/...`（与生成根同构）。

跑法：`mvn -B clean test`。
