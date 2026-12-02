# autumn meta jdbc 优化交付概览

提交：`1b14f0b`（已推送到 `origin/main`）

## 做了什么

**1. 死代码清理（仅内部符号，公开 API 保留）**
- 删除 `SqlTextParser.java`（180 行，全仓唯一使用者是同批删除的 `SqlTemplate.ofText`）
- 删除 `SqlTemplate.ofText`、`MetaTable.autoIncrementColumn/requireColumn/hasColumn`、`MetaShapeModel.rowType`、`MetaDirectories.onDisk`
- 保留 `standalone()` / `classpath()` / `clearCaches()` / `MetaTableRegistry.register()`：虽无仓内代码引用，但属你后续要调整的上层 API 或有文档承诺

**2. 性能优化（benchmark 实测列索引占 meta 逐行读取 75% 开销）**
- `MetaEntityColumns.index()` 改为每结果集建一次索引：ThreadLocal 缓存 + 弱引用持有 ResultSet，换结果集自动重建，不泄漏连接
- 生成类 read、GENERIC reader、MetaMappedRowMapper 三条路径零签名变更自动受益
- 新增 `MetaEntityColumnsTest`（2 个语义锁：逐行复用 / 换结果集重建）
- 顺带：`MarkedSql` 占位符只扫一次；`MetaSqlFileStore.stamp` 由两次 stat 合为一次 `readAttributes`

**3. 文档精简**
- README 381 → 118 行；删「当前进度（初始化阶段）」34 条开发日志、合并与专题文档重复的大段 CRUD 细节为链接
- 34 条日志逐字迁入 `docs/CHANGELOG.md`，信息不丢失

## 验证
- `mvn -B clean test`：8 模块全绿，meta-jdbc 98 用例（含新增 2 个）
- `git status`：工作区干净，与 `origin/main` 同步
