# 变更记录

本文收录 README 精简前的开发进度清单（迁移于 2026-11-23），保留当时的实现细节与技术取舍。
当前能力以 [README.md](../README.md) 与 [docs/meta-dynamic-crud.md](meta-dynamic-crud.md) 为准。

## 未发布

开发线版本 `1.1.0-SNAPSHOT`（`1.0.0-RELEASE` 已发布到 Maven Central，README 中的坐标仍指已发布版本，发 1.1.0 时再统一替换）。

### 使用方示例补齐静态仓储线与自定义资产模板

此前 `using` 模块只演示动态线（`MetaClass` + `MetaMapper`），静态线（`@AutumnRepository` + 实体类 +
编译期生成实现）只有处理器自测里的内存源码，使用方看不到「一个有实体类的工程长什么样」：

- [x] 新增实体 `Product`（`demo_product` 表，JPA 注解，`createdAt → created_at` 走字段名转下划线）。
- [x] 新增 `ProductRepository`：标准 CRUD + `PagingRepository#findAll(Pageable)`、派生查询
      `findByStatusOrderByPriceDesc` / `findBySku`、派生条件 + 排序 + 分页 `findAllByStatusOrderByPriceDesc`、
      `countByStatus`、派生删除 `deleteBySku`、`@Query` 的 VO 投影 `findSummaries` 与一条 UPDATE `addStock`。
- [x] 新增 `AutumnDataController`（`/products/*`）：按上述方法逐个开端点，`GET /products/wire` 回实现类名与
      所在位置，用来确认拿到的是 `…ProductRepositoryImpl`（编译期生成）而不是 JDK 代理。
- [x] 新增 record VO `ProductSummary`（只查三列，行映射走构造器）。
- [x] `demo_product` 表不再依赖手动脚本：`sql/demo-product-schema.sql` 幂等建表 + 三条种子，
      主应用 `spring.sql.init.mode=always` 启动即执行；学生选课那套表仍按原方式手动初始化。
- [x] 模板资产落到 `src/main/resources/meta-data-custom/{xml,class}/example-default/`：
      手写语句 XML 与 MetaClass 定义 JSON 各一份，复制即可改；`CustomTemplateAssetsTest` 守模板还能解析。
- [x] 测试：`AutumnDataControllerTest` 覆盖直调与真实 HTTP，`using` 模块用例数 58 → 60。
      该测试类独占一个内存库（`mem:autumn-using-products`）：模块里同时存在 MOCK 与 RANDOM_PORT 两套
      `@SpringBootTest` 上下文，共用 `mem:autumn-using-test` 时第二个上下文会再跑一遍 `spring.sql.init`，
      导致 `MetaDataControllerTest` 的「批量失败整批回滚」断言失守（本类引入前只有一套上下文，问题不显现）。
- [x] 建表脚本改走文件系统：`sql/demo-product-schema.sql` + `spring.sql.init.schema-locations=file:./sql/…`，
      不再打包进 jar / native 镜像。此前它放在 classpath，JVM 上正常、native 启动直接失败
      （`No schema scripts found at location 'classpath:db/demo-product-schema.sql'`，资源没进镜像）。
      改法不是加资源 hint，而是把「会改的运行时资产」移出镜像：改 DDL 不用重编译，
      动态层自定义目录本来也是文件系统优先（`/opt/meta-data-custom` → 工程内 `meta-data-custom` → classpath）。
- [x] Native Image 实测（Windows + GraalVM 25.0.4.1.1，native-image 约 10 分钟）：镜像 101.8 MiB、
      冷启动 0.248 秒；静态线 `/products/wire` 确认实现类是编译期生成的 `ProductRepositoryImpl`（非 `$Proxy`），
      派生查询 / 分页 / 自增键回填 / VO 投影 / `@Query` UPDATE 与动态线 `/metadata/schema`、`/metadata/rows/{id}`、
      `/metadata/custom/statements` 全部 200，两条线在同一个 native 进程里并存。
- [x] 修正 `using` 模块 `pom.xml` 两处 `<mainClass>` 的坏值（`xyz.we-win.autumn…` → `xyz.wewin.autumn…`），
      该错值会让 `process-aot` 直接 `ClassNotFoundException`，`-Pnative` 构建不可用。
- [x] 建表脚本外置后的启动兜底（此前在 `target/` 目录直接启动会炸：
      `No schema scripts found at location 'file:./sql/demo-product-schema.sql'`）：
      构建期 `maven-resources-plugin` 把模块 `sql/` 复制到 `target/sql`；运行期新增 `SchemaScriptProvisioner`
      （`ApplicationContextInitializer`，容器 refresh 之前执行）在脚本缺失时按
      「工作目录 → 上一级 → 可执行文件目录 → 它的上一级」找同名脚本复制过去，实在没有就抛可操作的报错。
      仍然不读 classpath，镜像里只留代码；单测 `SchemaScriptProvisionerTest` 6 例。
- [x] Native 实测（VS 2026 + GraalVM 25.4.4.1.1，native-image 6 分 37 秒，镜像 101.6 MiB）：
      `target/` 下直接跑 0.175s 起、`/products` 200；删掉 `target/sql` 后由 `SchemaScriptProvisioner`
      从模块目录补脚本，0.166s 起；把 exe 单独交付到 `dist/bin`（sql 放 `bin/sql`）、工作目录在 `dist` 时
      0.176s 起、`/products/wire` 200 —— 三条路径都不再出现
      `No schema scripts found at location 'file:./sql/demo-product-schema.sql'`，`using` 模块用例数 60 → 66。

### MySQL / PostgreSQL 真实库方言矩阵

原先「方言能被接受」只有 H2 的 `MODE=MySQL` / `MODE=PostgreSQL` 一条证据链，证明不了驱动元数据、
自增键回填、真库解析器与分页语序。补一套连真库的矩阵：

- [x] 新增 `autumn-data-meta-jdbc` 的 `dialect` 测试包：`AbstractDialectMatrixTest` 承载 8 个场景
      （元数据快照 / 自增键回填与类型 / 变更集更新 / 逻辑删除 / 条件树 / 参数化分页 / 批量写入 / 生成语句的方言引用），
      `MySqlMatrixTest`、`PostgreSqlMatrixTest` 各自提供 DDL 与驱动 DataSource。
- [x] 连接参数由外部给（`autumn.test.mysql.url|user|password`、`autumn.test.postgres.*`，同名环境变量兜底）：
      不给参数时整套用例 `Assumptions` skip，常规 `mvn test` 不受影响（当前 161 个用例里 16 个为此跳过）。
- [x] 只覆盖两个库都有的列类型与写法（`BIGINT` / `VARCHAR` / `DECIMAL` / `INT` / 时间，表名列名全小写不加引号），
      单库独有类型仍留在方言自身单测里。
- [x] `autumn-data-meta-jdbc` 加 `mysql-connector-j`、`postgresql` 两个 test-scope 驱动（版本由 Spring Boot BOM 管理）。
- [x] 新增 `.github/workflows/build.yml`：`build`（H2 全量）+ `mysql-matrix`（`mysql:8.4` service）+ `postgres-matrix`（`postgres:17` service）。
- [x] 新增 [dialect-matrix.md](dialect-matrix.md)，README 补运行方式与文档入口。

### 语句文件寻址不再依赖表名大小写

在 Linux 上跑全量（真库矩阵同开）时暴露的既有缺陷：H2 / Oracle 从 `DatabaseMetaData` 回的表名是大写，
语句文件寻址又是按 `MetaTable.name()` 拼 `{表名}.xml`，于是手写在 `meta-data-custom/xml/erp-default/single_order.xml`
的自定义语句只在 Windows（文件系统大小写不敏感）能读到，Linux 上被当成「自定义文件不存在」，
自定义 id 全部丢失（`MetaSingleDataSourceTest.businessNamespaceReadsLayeredDirectories` 直接失败）。

- [x] `MetaSqlFileStore.locate` 精确文件名取不到时，按所在目录做一次不区分大小写的兜底匹配，
      命中后记真实路径做指纹，缓存失效语义不变；auto / custom 两条读链共用同一 `locate`，两边行为一致。
- [x] 命中不改变写回策略：生成文件仍按当前表名落盘，不额外引入大写↔小写重命名。

## 1.0.0-RELEASE（2026-12-25）首个正式版本，发布到 Maven Central

首个正式版本，落点为「零反射 JDBC 仓储（编译期）+ 动态表 CRUD（运行期）」，坐标与发布工程一并收口。

- [x] 坐标统一到 `xyz.we-win.autumn`（与 autumn-service-framework 同一个已通过 Sonatype 验证的命名空间；
      原 `xyz.wewin.autumn` 对应的 `wewin.xyz` 没有验证 TXT 记录，直接发会被 Central 拒）。版本 `0.0.1-SNAPSHOT` → `1.0.0-RELEASE`。
      Java 包名保持 `xyz.wewin.autumn.*` 不变（包名与 Maven groupId 无耦合）。
- [x] 新增 `autumn-data-bom`：import 一次即可省略全部模块版本号，解决此前 README 依赖片段无 `<version>` 的问题。
- [x] starter 自带注解处理器：`autumn-data-jdbc-spring-boot-starter` 直接依赖 `autumn-data-jdbc-compiler`，
      使用方配 `<maven.compiler.proc>full</maven.compiler.proc>` 就能生成 `@AutumnRepository` 实现，不必再写 `annotationProcessorPaths`
      （与 autumn-service-framework 1.1.0 的 starter 做法一致）。
- [x] 解除模块环：compiler 的测试依赖由 starter 改为 `autumn-data-jdbc`（生成代码只需要 `AutumnJdbc` / `RowMapper` 与仓储注解，
      不涉及 Spring），否则 starter → compiler → starter 会构成 reactor 循环。
- [x] 处理器模块自身编译关掉注解处理（`maven.compiler.proc=none`）：资源先于 classes 落盘，
      开着 proc 会让 javac 解析自己注册的 `META-INF/services` 并报 `Provider ...AutoRepositoryProcessor not found`。
- [x] `jakarta.persistence-api` 提升为 `autumn-data-jdbc` 的编译期传递依赖：实体沿用 JPA 注解，
      此前只声明在 compiler 的 provided 里，使用方按 README 只引 starter 会报「程序包 jakarta.persistence 不存在」。
- [x] 补齐 Maven Central 发布工程（参照 autumn-service-framework 根 POM）：`licenses` / `developers` / `scm`（tag `v1.0.0-RELEASE`）/
      `distributionManagement`（central.sonatype.com 的 releases 与 snapshots）/ `central-publishing-maven-plugin` 0.12.0 /
      `maven-source-plugin` 3.4.0 / `maven-javadoc-plugin` 3.12.0，签名器 `maven-gpg-plugin` 3.2.8 只在 `-Prelease` 下启用。
- [x] `autumn-data-jdbc-spring-boot-starter-using` 与 `autumn-data-benchmark` 用 `skipPublishing=true` 排除
      （`central-publishing` 不识别 `maven.deploy.skip`）。
- [x] 修复 javadoc 生成失败（`attach-javadocs` 报 10 errors）：自定义 `@date` 块标签未注册、`</p>` 悬空、
      record 组件缺 `@param`。配置改为 `doclint=none` + 注册 `date` 标签，与 autumn-service-framework 一致。
- [x] 验证：9 模块（含 BOM）`mvn -B clean install` BUILD SUCCESS，355 个用例全绿；5 个发布模块的
      `jar / sources / javadoc` 三类产物齐全；另起独立使用方工程只引 starter + `proc=full`，
      自动生成 `OrderRepositoryImpl` 与 `META-INF/autumn-data/repositories` 清单。

## 2026-12-24 学生选课库补齐 meta_student 主表

- [x] `starter-using` 的 `db/student-course-schema.sql` 补齐 `meta_student` 建表（此前只在测试资源
      `test-schema.sql` 里有 DDL，空库初始化后 `MetaDataController.findById` / 自定义 XML 查询会因缺表报错）：
      `id / name / amount / qty / created_at` 五列，主键自增，列注释与表注释随建表落库，仍带 `IF NOT EXISTS` 幂等。
- [x] `db/student-course-data.sql` 补学生种子：1 张三（88.50 / 3）、2 李四（92.00 / 4），
      与已有选课记录里的 `student_id` 口径一致；脚本头部说明同步为「学生 + 院系 / 教师 / 课程 / 教学班 / 选课」。
- [x] 已在 H2 `autumn_data` 库执行 schema 并灌入学生种子，自增起点 `RESTART WITH 100`（避开固定主键 1~2）；
      运行中的 using 应用 `GET /meta-data/rows/1` 返回张三，`POST /metadata/custom/query` 的
      `report/student_report.xml#studentCourses` 四表 JOIN 编译与执行正常。
- [x] `MetaCustomDataController` 的 `where` 允许空节点：省略 / `null` / `{}` / `[]` 一律等价于「不带条件」，
      不再抛 `condition node at where must be a non-empty JSON object`（之前前端传 `"where": {}` 直接 500）；
      新增用例 `emptyWhereObjectMeansNoCondition` 覆盖空对象与空数组 + 排序的组合。
- [x] `meta-data-custom/xml/report/student_report.xml` 增加 `studentsByIds` 示例语句（按条件树查 `meta_student`，
      `<where>${criteria}</where>` + `${criteria.orderBy}`），配合 `/metadata/custom/query` 演示 in 条件、排序与分页。

## 2026-12-23 依赖版本统一到根 POM 并升级

- [x] 版本唯一维护点收敛到根 `pom.xml` 的 `<properties>`：一组覆盖 `spring-boot-dependencies` BOM 同名属性
      （`jakarta-persistence` / `json-path` / `h2` / `hikaricp` / `slf4j` / `junit-jupiter` / `mockito` /
      `assertj` / `native-build-tools-plugin`），一组是 BOM 不管的 `mybatis` / `jmh`，由根 `dependencyManagement` 引用。
      子模块一律不写依赖 `<version>`，重复的编码 / `java.version` 属性也全部删掉（继承根 POM）。
      `<parent><version>` 因 Maven 限制保留字面量 4.2.1。
- [x] 升级：Spring Boot 父 POM 4.2.0 → 4.2.1（Spring Framework 7.1.1 / Tomcat 11.0.30 / H2 2.5.252 /
      HikariCP 7.1.0 / slf4j 2.0.20 / JUnit 6.1.3 / Mockito 5.24.0 / AssertJ 3.27.7）、
      MyBatis 3.5.19 → 3.6.0、native-maven-plugin 1.1.20 → 1.1.21（由 BOM 插件管理提供）、
      slf4j-nop 2.0.17 → 2.0.20。json-path 3.0.0 与 JMH 1.37 已是 Central 最新稳定版，保持不动；
      jakarta-persistence 3.2.0 亦为稳定线最新（4.0.0-M8 仍是里程碑版，不升）。
- [x] 验证：`mvn -B clean test` 全 8 模块 BUILD SUCCESS，354 个用例全绿；`dependency:tree` 复核实际解析版本；
      `help:effective-pom` 确认 native 插件 1.1.21；JMH `BenchmarkList` 由注解处理器正常生成。

## 2026-12-22 自定义查询补齐 XML 文件驱动（不挂表，只支持查询）

- [x] 新增独立门面 `MetaCustomMapper`：「XML 文件路径 + 语句 id」驱动的自定义查询，不挂在任何表下，
  也不生成默认语句。原有 `MetaMapper` / `MetaMapperClient` 的表驱动 API 保持原样（第一个参数永远是表名），
  底层实现是 `MetaMapperClient` 上新增的 `xmlSqlFor / xmlSelectList / xmlSelectOne / xmlSelectCount /
  xmlSelectPage / xmlStatementIds`；`MetaCustomMapper` 提供 `criteria()` 构造 `MetaCriteria` 条件。
- [x] 自定义查询的条件参数是 `MetaCriteria`（不是 `MetaClass` 参数）：支持
  `eq/ne/gt/ge/lt/le/like/likeLeft/likeRight/notLike/in/notIn/between/notBetween/isNull/isNotNull`
  与 `and/or/not` 嵌套分组、`orderBy`；列按自定义 SQL 的 `column` / `alias.column` 自由引用校验
  （ASCII 字母数字 `_$` 与点分段，不做表元数据校验、不追加逻辑删除过滤），值全部 `?` 绑定。
  `SqlTemplate` 新增 `hasVariable(name)` 与 `MarkedSql` 片段注入；`MetaCriteria` 新增
  `hasOrder / freeWhereSql / freeOrderBy`；XML 用 `${criteria}`（展开 `" AND (条件)"`，放
  `<where>` 自动剥首部 AND）和 `${criteria.orderBy}`（展开 `" ORDER BY ..."`）接收，
  条件/排序存在但模板未声明占位符直接抛 `MetaSqlException`。
- [x] 约定自定义 XML 只承载查询类 `<select>`（列表 / 单行 / count / group by / 分页，返回 `MetaClass` 或 VO 泛型）；
  文件里的 `<insert>/<update>/<delete>` 不被 `statementIds` 列出、调用报「only support `<select>`」；
  写操作仍走默认 `save / update / delete`。
- [x] `MetaSqlFileStore`：新增 `xmlFiles` 缓存与 `customQueryStatements / customQueryStatementIds /
      requireCustomQuery`；路径按 `classpath:` → 绝对/工作目录存在文件 → 自定义链 `{根}/xml/`、
      `{根}/` → classpath `{根}/xml/` 解析（禁 `..`，必须 `.xml` 结尾）；按修改时间 + 长度判活，
      改文件 / 先无后有 / 删了再加都不需要重启。顺带修复：表级自定义文件在首次查询（尚无文件）后补入不生效。
- [x] `MetaPlanCompiler.compile(MarkedSql)` / `MetaPlanCache.plan(MarkedSql)`：无表查询计划，槽全按普通值槽；
      新增 `MetaXmlRowMapper`（无 `resultType` 时按结果集列动态造 `MetaClass`，支持 `<resultMap>` 列别名）。
      `cacheStats` 新增 `xmlFiles`，`MetaDirectories` 新增 `customXmlRootDirectories / customXmlClasspathRoots`。
- [x] 演示：`meta-data-custom/xml/report/student_report.xml`（join / group by / VO / count / selectOne，
  全部用 `${criteria}` / `${criteria.orderBy}`）、`meta-data-custom/xml/meta_student.xml`（表级 select 示例）、
  独立控制器 `MetaCustomDataController`（`GET /metadata/custom/statements?file=..`、
  `POST /metadata/custom/query` 接收 JSON 条件树 `{file,id,mode,where,orderBy,page,size}`）、`CourseStat` VO；
  原 `MetaDataController` 保持未改。新增 `MetaXmlQueryTest`（11 例）、`MetaXmlFileStoreTest`、
  `MetaCustomDataControllerTest`（6 例），meta-jdbc 145 例与 using 42 例通过。

## 2026-12-22 自定义目录定名 meta-data-custom（与生成根同构）

- [x] 使用方手写资产从旧 `spec/` 独立成与生成根 `meta-data` **同构**的只读根 `meta-data-custom`
      （下同 `xml/`、`class/`；默认命名空间扁平、业务命名空间套 `{命名空间}-default/`），**优先读取**：
      同 id 自定义 XML 覆盖生成默认语句，定义文件按 `customClassDirectories` 在前、`classDirectories` 在后。
      框架只写生成链第一个可写根，自定义根绝不写入；旧 `{根}/spec/...` 布局不再读取。
- [x] `MetaMapperOptions` 新增 `customDirectory`（默认 `meta-data-custom`），Spring 属性新增
      `autumn.data.meta.mapper.custom-directory`；两条链各自遵守约定优于配置（默认名走
      `/opt/<根名> > 工程内 <根名> > classpath`，自定义系统目录为同父目录名加 `-custom`）。
      旧 5/6/7 参构造器保留但自定义链置空。
- [x] `MetaDirectories` 删除 `SPEC`、`spec*`、`scope*`，新增 `DEFAULT_CUSTOM_ROOT`、`custom*`、
      `definitionDirectories` / `definitionClasspathPrefixes`；`MetaSqlFileStore` 的 spec 术语全量改为 custom
      （缓存 stats key `specTables` → `customTables`）；starter `AutumnDataNativeHints` 增加
      `meta-data-custom/**` 资源 pattern 与 XML resultType 扫描。
- [x] 测试资源与 docs 示例迁到 `meta-data-custom/{xml,class}/...`；`MetaDirectoriesTest` 新增同构布局、
      自定义优先、约定链兜底用例；全量 `mvn -B test` 8 模块通过。

## 2026-12-22 生成目录重定义：meta-data/{xml,class}

- [x] 框架生成物从 `{根}/auto/xml/{表名}.xml`、`{根}/spec/{包路径}/{表名}.json` 改为
      `{根}/xml/{表名}.xml`（生成的默认语句）与 `{根}/class/{包路径}/{表名}.json`（生成的 MetaClass 定义），
      业务命名空间套在类型目录下（`{根}/xml/{命名空间}-default/`、`{根}/class/{命名空间}-default/`）。
- [x] `MetaDirectories`：删除 `AUTO` 常量，新增 `CLASS`、`classDirectory(s)`、`definitionDirectories`、
      `classClasspathPrefixes`、`definitionClasspathPrefixes`；`autoXml*` 改指向 `xml/`。
      `MetaModelStore` 读链改为「手写 spec 优先，生成的 class 在后」，生成模板落 `class/`。
- [x] 使用方手写的 `spec/`（`spec/xml`、`spec/{包路径}/{表名}.json`）暂保持旧布局与优先级（spec 覆盖生成的语句），
      新布局留待后续确定。
- [x] 演示模块可写根 `target/autumn-meta` 改为 `target/meta-data`；`MetaSingleDataSourceTest`、
      `MetaDirectoriesTest` 增加 `xml/`、`class/` 布局断言；文档与示例注释同步。

## 2026-12-21 动态表保存接入 Spring 声明式事务

- [x] `starter-using` 的 `MetaTransactionService` 恢复实现并改为挂在当前 `meta_student` 演示表上：
      `@Transactional(rollbackFor = Exception.class)` 的 `save(table, json)` 与 `saveAll(table, jsonArray)`，
      控制器 `POST /metadata/rows` 委托给前者，新增 `POST /metadata/rows/batch` 委托给后者。
- [x] `MetaDataControllerTest` 新增 4 例：批量提交、任一行违反约束整批回滚、非数组/空数组拒绝、
      HTTP 批量提交与回滚；全类 29 例通过。
- [x] 说明：动态层 `MetaMapper` 经 `SpringConnectionSource`（`DataSourceUtils`）本来就能加入 Spring 事务，
      之前不生效的原因是保存逻辑直接写在控制器里、没有代理 Bean 上的事务边界；`@Transactional` 放在独立
      `@Service` 上即可，同类自调用不会走代理。README 里指向不存在端点的旧描述同步改正。

## 2026-12-16 目录去掉数据源层

- [x] 动态层寻址只剩**命名空间 + 表**：数据源是连接维度（读写池、主从池连同一套库），
      `spec/xml`、`auto/xml`、`spec/{包路径}.json` 不该按池分目录。`MetaDirectories` 删掉
      `datasourceSegment` / `isDefaultScope`，改名 `isDefaultNamespace`；`MetaSqlFileStore`、
      `MetaModelStore`、`MetaMapperClient` 的 `datasource` 参数一并去掉。
- [x] 新布局：默认命名空间 `{root}/spec|auto/...`（扁平），业务命名空间 `{root}/{命名空间}-default/spec|auto/...`。
      `-default` 后缀保留，用来把作用域目录和根下固定的 `spec` / `auto` 隔开。
- [x] **破坏性**：旧的两级 `{root}/{数据源}-default/{命名空间}-default/...` 不再读取（数据源不在路径里，
      那一层无法推导）。升级时把文件搬到新位置：默认命名空间搬到根下，业务命名空间保留 `{命名空间}-default/`。
- [x] 收益：读池与写池共用同一份语句文件与同一份解析结果（此前按池名做缓存 key，同表读池写池各解析一遍）。
- [x] 清理：删掉未被调用的 `rootDirectory()`、`specVoDirectory()`、`specXmlResource` / `autoXmlResource`
      与旧布局读兼容分支；`MetaCache.DEFAULT_MAXIMUM_SIZE` 从 100 恢复为文档与测试约定的 10 000。
- [x] 测试资源同步迁移（`meta-data/{命名空间}-default/spec`、`meta-data/spec`），README / docs 目录章节重写；
      meta-jdbc 114 例、starter 48 例、starter-using 10 例全过。

## 2026-12-02 事务演示端点与 GraalVM native 实测

- [x] `starter-using` 新增 `MetaTransactionService`（独立 Bean，`@Transactional` 走代理）：
      动态层 + JdbcTemplate 同事务提交、RuntimeException 默认回滚、受检异常 `rollbackFor` 回滚、
      `TransactionTemplate` 编程式回滚；控制器暴露 `POST /metadata/tx/commit` 与
      `POST /metadata/tx/rollback?mode=runtime|checked|programmatic`。
- [x] `MetaDataControllerTest` 补 2 例（事务三回滚 + HTTP 冒烟、非事务读连接归还回归），
      5 例全过；全 reactor `mvn -B clean test` EXIT=0。
- [x] GraalVM native 实测：`mvn -Pnative package -pl autumn-data-jdbc-spring-boot-starter-using -am -DskipTests`
      产出 101 MiB exe，启动 0.134 s；动态建表、CRUD、分页、XML 语句、缓存诊断与全部事务端点均 HTTP 200，
      运行日志无警告 / 异常。Windows 非交互式 shell 需先设 `INCLUDE`/`LIB` 指向 MSVC + Windows SDK，
      否则 `cl.exe` 找不到 `stdio.h`（native-image 自动探测到的编译器不会自动注入 SDK 环境）。

## 2026-12-02 JDBC 数据访问层收口

- [x] 统一 `ConnectionSource` 操作边界：静态仓储与动态层共用嵌套计数，最外层才归还连接；
      修复非事务态静态仓储借连接不还、分页 / 批处理被拆到多条连接的问题。
- [x] 显式事务状态健壮化：拒绝嵌套 `begin()`，提交 / 回滚 / 关闭均复位 autocommit 并关闭连接，
      未提交事务在 `close()` 时先回滚；`Autumn` 改为按线程隔离的连接源。
- [x] Spring starter 补齐事务管理器兜底（`JdbcTransactionManager`），自动配置排在 Boot 事务配置之后；
      静态 / 动态两条线复用同一个 `Dialect` Bean 与同一默认池名。
- [x] MySQL / PostgreSQL 语法收口：标识符引号转义、`Locale.ROOT` 与兼容产品识别、布尔逻辑删除字面量、
      auto XML 指纹包含方言（版本升到 5），换库后整份重写生成语句。
- [x] 性能：`MetaClass.property()` 改为惰性索引，避免删除运行期生成子类后逐列线性扫描。
- [x] GraalVM Native：补齐 spec JSON / 仓储清单资源 hints、生成仓储实现与 XML `resultType` 反射 hints；
      APT 与 common 自带 native-image metadata；核心 JDBC 模块移除未使用的 Hikari / JPA / slf4j 依赖。
- [x] 新增连接生命周期、事务注解、方言兼容、MetaClass 索引、生成器方言与 native hints 测试；
      全 reactor 37 suite / 279 用例通过。

## 2026-11-25 动态层收敛（以本节为准，下面为历史记录）

- [x] 目录统一为 `{root}/{数据源}-default/{命名空间}-default/{spec,auto}`：`spec/xml` 手写只读，
      `auto/xml` 框架生成整份重写，`spec/vo` 只是使用方约定的 VO 目录（框架不读写）。
- [x] 删除 VO / shape 整套逻辑（`selectShape*` / `registerShapeStatement(s)` / `.vo.xml` /
      `MetaShape*`）、删除运行期 javac 代码生成（`MetaEntityCompiler` / `MetaEntitySource` /
      `MetaEntityStrategy` / CODE / GENERIC 双档）。实体统一为 common 的 `MetaClass`。
- [x] `MetaModelStore` 落地为 `spec/{表名}.json` 类定义：顶层 name / namespace / metaType /
      logicDeleteColumn / properties 全字段解析，定义优先、缺列由数据库补齐；读行按
      `properties[].type` 收口（`MetaValueReader.asType`）。
- [x] `MetaSqlGenerator` 不再维护 GENERATED START/END 块；auto XML 整份生成，指纹头
      `AUTUMN-DATA GENERATED fingerprint=...`，版本升到 4；spec 同 id 覆盖 auto。
- [x] 缓存重命名：`BoundedCache → MetaCache`、`BoundedCaches → MetaCaches`、
      `LruCache → LruMetaCache`（含文件名与测试）。
- [x] `SqlBuild` 从 meta-jdbc 迁到 common（compiler 生成代码共用），`entity-codegen` 配置删除。
- [x] using 模块清理 demo 业务（library / training / vo / 多数据源示例），只保留动态表
      HTTP 端点与集成测试；配置示例与文档同步重写。
- [x] 新增完整可复制示例：`docs/examples/meta-data/.../DEMO_ORDER.json` 与
      `.../spec/xml/DEMO_ORDER.xml`，由 `MetaExampleDefinitionTest` 在 H2 上端到端验证。
- [x] Spring Boot 父 POM 从 4.1.2 升到 4.2.0（4.2 线最新正式版），实际解析到 Spring Framework
      7.1.0；全 reactor 232 用例通过。

## 初始化阶段进度（原 README「当前进度」章节，逐条保留）

- [x] 根 POM / `.gitignore` / `.gitattributes` / Maven Wrapper
- [x] `autumn-data-jdbc` 模块骨架 + 多数据库 `Dialect`
- [x] 新增 `autumn-data-common`：收编 jdbc / meta 两套重复 `Dialect` 为公共底座，各模块改为依赖它
- [x] `autumn-data-meta-jdbc` 模块骨架（原 `autumn-data-meta`，方言已收编至 `autumn-data-common`）
- [x] `autumn-data-common` 新增 `MetaDataSource`：多连接池注册表（`name → DataSource`，懒加载 + 多池模式 3 分钟轮询回收空闲 Hikari 池 + 默认池保护）
- [x] `autumn-data-common` 新增 `GlobalScheduler`：框架内**唯一**的定时任务线程池（懒启动的单线程守护调度器，任务抛异常只记日志、不静默停止排期）；`MetaDataSource` 的空闲池轮询改为挂在其上，组件「停止」只 `cancel` 自己的 future，不再各自 `Executors.newXxx` 建池
- [x] Spring Data 派生查询（方法名约定）规范文档：[docs/spring-data-derived-query.md](spring-data-derived-query.md)
- [x] 依赖分层实证对照（MyBatis / Spring Data / starter-jdbc）：[docs/dependency-layering.md](dependency-layering.md)
- [x] 依赖精简：`autumn-data-jdbc` 去掉 `spring-boot-starter-jdbc`，只留 `HikariCP` + `slf4j-api` + `jakarta.persistence-api`
- [x] 新增 `autumn-data-jdbc-spring-boot-starter`（`Dialect` 自动配置 + `autumn.data.jdbc.*` 配置项 + 冒烟测试）
- [x] 新增 `autumn-data-jdbc-spring-boot-starter-using`（使用方示例：只引 starter，H2 集成测试验证开箱体验；不发布）
- [x] 新增 `autumn-data-jdbc-compiler`（JSR-269：`@AutumnRepository` 约定校验 + 实现类生成）
- [x] compiler：实体元数据提取（`@Entity`/`@Table`/`@Id`/`@Column`/`@GeneratedValue`/`@OneToMany`）→ CRUD SQL + `RowMapper` 生成，SQL 编译期内联为生成类 `private static final String` 常量（运行期零资源加载、零解析）
- [x] compiler：分页（`PagingRepository.findAll(Pageable)` + 方言 limit/offset + 总数回查）、批量读写（`saveAll` 分块 + 生成键回填）、一对多两条语句批量装配（父查询 + 子表 `IN` 查询）
- [x] starter：`AutumnJdbc` 运行期门面 + `autumn.data.jdbc.association-limit`（默认 1000）/ `batch-size`（默认 100）配置项
- [x] 事务验证：生成实现走 `DataSourceUtils` 取连接，`@Transactional` 下提交与异常回滚均已实测
- [x] 仓储清单（`META-INF/autumn-data/repositories`）改为**合并写入**：增量编译只重编改动的文件时不再把其他仓储从清单里抹掉（该缺陷的表现是启动报 `required a bean of type 'X' that could not be found`，而实现类 .class 明明在）；`RepositoryRegistrar` 同时跳过清单里指向已删除仓储的残留行并告警
- [x] 派生查询解析器（`DerivedQueryParser`，按 docs/spring-data-derived-query.md 第 1~6 节）：`find/read/get/query/search` + `count` + `exists`、关键词表、`And`/`Or`/`OrderBy`、`List`/`Optional` 返回；SQL 同样编译期内联
- [x] 派生查询支持一层关联条件：`findByOrdersOrderNo` 编译期展开成 `EXISTS` 相关子查询（半连接，父行不重复、不影响一对多装配），外键列取自 `@JoinColumn` 或 `mappedBy`
- [x] 派生查询 / `@Query` 支持**自定义返回类型（VO / DTO 投影）**：`List<Vo>` / `Optional<Vo>` / `Page<Vo>`，VO 为 `public record`（规范构造器）或普通类（无参构造 + `setXxx`）；派生查询按实体字段映射 VO 成员并只 `SELECT` 所需列，`@Query` 按结果集列标签映射（成员名转下划线，`@Column(name)` 可覆盖）；生成显式构造 / setter 调用，运行期零反射、零列名匹配，成员对不上实体字段时在方法声明处报错（示例见 `autumn-data-jdbc-spring-boot-starter-using` 的 `demo/vo`）
- [x] compiler：解析不了的接口方法（未知属性/关键词、参数或返回类型不符、`Distinct`/`First`/`deleteBy`/两层以上关联）在**方法声明处**报错，不再静默跳过后由 javac 报「实现类未覆盖…」
- [x] 一次性取数上下文（`AutumnDataContextHolder`，按线程保存 + `wrap` 线程池透传）：分页关联加载三态（`DEFAULT` 阈值级联 / `CASCADE` 强制级联 / `DISABLED` 强制关闭）与**字段投影**（`selectFields` / `excludeFields` 运行期真裁剪 `SELECT` 列清单，主键与多对一外键编译期判定为不可省略，级联不被裁剪打断）；被最近一次取实体行的查询消费后自动清除，无需手动 `clear`
- [x] starter 多数据源接管（`autumn.data.meta.enabled=true`，默认关闭）：`SpringMetaDataSource` 继承 Spring 的 `AbstractDataSource` 成为应用唯一的 `DataSource`（配置排在 `DataSourceAutoConfiguration` 之前，Boot 建池自动退让），底层就是 `MetaDataSource` 注册表；默认池参数仍来自 `spring.datasource.*`（含 `spring.datasource.hikari.*` 调优项），额外池 `autumn.data.meta.pools.<名称>.*` 懒建 + 空闲回收，运行期 `register(name, supplier)` 可继续追加；Spring 事务只绑默认池，`@Transactional` 提交/回滚实测不变（using 模块有示例与集成测试）
- [x] `autumn-data-meta-jdbc` 动态表 CRUD：`MetaMapper` 静态门面 + `of(池, 命名空间)` 绑定客户端 + `DatabaseMetaData` 元数据快照 + `refresh` 热更新；查询条件 = 参数实体 + XML `<if>`，写入范围 = 实体变更集（`changed('col')`），删除语义由 XML 的 `delete` 语句决定（有逻辑删除列默认逻辑删除、否则物理删除）；96 个 H2 用例 + using 模块 6 个上层用法示例覆盖「建表 → 不重启读写 → 加列 refresh → 复合主键 → 默认语句落 XML（七条生成块，手写文件首次访问自动插入）→ 自定义语句保留/覆盖 → VO 语句独立 `.vo.xml` 且只创建一次 → 磁盘改 SQL 自动重读 → 缓存分级清理与 reload」
- [ ] 动态表 CRUD 接入 Spring 事务（当前单方法内自提交，跨方法 `@Transactional` 暂不生效）
- [ ] `OrderBy` 之外的排序入参（`findAllBy(Sort)`）与 `Pageable` 排序
- [ ] `autumn-data-meta-jdbc` 同步去 Spring 依赖（同样挪到各自 starter）
- [x] `autumn-data-meta-jdbc` 跨表 / 自定义结果形状查询：语句在 XML 上声明 `resultType="map"`（历史名字）或 `resultType="metaclass"`（显式名字），`selectShape/selectShapeOne/selectShapePage` 返回 `List<MetaClass>` / `Optional<MetaClass>` / `Page<MetaClass>`；**每条语句按结果列生成一个具体的 `MetaClass` 子类**（类名由语句 id 派生，包名带 schema/表名/列形状指纹，字段与 typed getter 真实声明，静态 `READER` 按列序号零反射读取），行上可直接读 `getClass().getName()/getPackageName()/getSimpleName()`，需要 `Map` 时 `row.toMap()`；用于 JOIN 其它表、分组聚合这类结果形状不由单表结构决定的查询；SQL 写在锚定表的 VO 语句文件（`{表名}.vo.xml`）里，参数实体 / `<if>/<foreach>` / `${}` 白名单 / 绑定槽编译 / 分页包子查询计数全部复用同一条链路；形状语句与实体入口互相显式拒绝（不静默丢列），时序值归一成 `java.time`，native 模式回退通用 `MetaClass`。示例：`MetaDataController#joinQuery`（`meta_demo_form` LEFT JOIN `meta_demo_customer` + 按客户聚合，`map`/`metaclass` 两种写法各一条语句，返回具体类名/包名）
- [x] `autumn-data-meta-jdbc`：**语句库** `MetaSqlFileStore`——实体语句 `{表名}.xml` + VO 语句 `{表名}.vo.xml`（`{根}/{数据源}/{命名空间}/` 下），首次访问生成七条默认语句（`findList/findPage/findOne/findById/save/update/delete`）的 `GENERATED START/END` 块；表结构变化只重写该块，标记之外的自定义语句逐字保留；VO 文件只在首次注册时写入，已存在则绝不覆盖；`SqlTemplate` 解释执行 common 的同一套 MyBatis XML 语法（另有内置谓词 `changed('col')`），`#{}` 解析期摘成 JDBC 绑定、`${}` 只放标识符白名单；命名语句走 `sqlFor/selectList/selectOne/selectCount/execute`，参数一律是 `MetaClass`
- [x] `autumn-data-meta-jdbc` SQL 三段：抽取（`MarkedSql`：文本 + 每槽列引用 + 本次实参）→ 再转换（`MetaSqlPlan`：类型判断、列查找、setter 一次做完，按形状缓存）→ 执行（零槽走 `Statement`，有槽走 `PreparedStatement`），动态形状也能吃到游标/执行计划复用
- [x] XML 方言下沉 `autumn-data-common`（`TemplateParser` / `TemplateNode` / `MapperXmlParser`），编译期生成器与动态运行期共用一棵 AST；**动态 SQL 只认 MyBatis 语法**（`<#if>` 这类模板引擎指令本来就不是合法 XML，`test` 表达式也只认 `a != null` / `a == 'x'` / `!a` / `a && b`，不再兼容 `name??` / `name?has_content`）
- [x] `autumn-data-meta-jdbc` 运行期生成实体类：`MetaMapper` 门面统一返回 `MetaClass`，实例是按 `DatabaseMetaData` 用 `StringBuilder` 直接拼 Java 源码、`javax.tools.JavaCompiler` **内存编译**、内存 `ClassLoader` 加载的 `MetaClass` 子类（真实字段/getter/setter + 类型化 `getProperties()`，逐行映射零反射）；不建临时目录、不落 `.class`，类与 ClassLoader 可随缓存淘汰被 GC；结构指纹决定包名，加列 `refresh` 后生成新类、旧实例不受影响；源码可配置落盘以便固化成静态类（**已移除 FreeMarker 依赖与 `.ftl` 模板**）
- [x] GraalVM Native Image：`MetaEntityStrategy` 两档，native 里 `auto` 自动退到 **GENERIC**（不生成类、不编译、零反射，行数据直接写通用 `MetaClass`），CRUD / 语句 XML / resultMap / 分页 / json-path 序列化语义不变；`entity-codegen` 可显式覆盖，native 下强制 `code` 启动即失败；语句 XML 按磁盘工作目录读取，不声明进镜像资源
- [x] 按动态定位收口：删除零引用的 `MetaConfiguration`（编译期静态 Mapper 注册、无界 `HashMap`）与 `MetaSqlSession`（JDK 动态代理反射、需预注册）；所有按表 / 按池增长的内存容器（表快照、手工登记覆盖、动态实体类、Mapper AST、池 client）统一走 `BoundedCache` 有界 LRU，默认上限 10_000
