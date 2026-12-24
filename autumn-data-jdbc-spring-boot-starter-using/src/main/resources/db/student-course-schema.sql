-- ============================================================
-- using 示例库 · 学生选课系统 DDL
-- 目标：H2（MODE=MySQL）/ MySQL 8
--
-- 一共六张表：学生主表 meta_student（id/name/amount/qty/created_at，同时是
-- MetaDataController.findById 类型化 getter 的演示表）＋ 下面五张选课表：
--   meta_department       院系
--   meta_teacher          教师
--   meta_course           课程
--   meta_course_offering  开课（教学班：某学期某课程由某教师开）
--   meta_enrollment       选课记录（学生 × 教学班）
-- 关系：department 1—N teacher / course；course + teacher 1—N offering；
--       student × offering 1—N enrollment（student_id 指向 meta_student.id）。
--
-- 约定与 db/schema.sql 一致：
--   * 不做外键约束，关联列由业务保证 + 索引兜底；
--   * 逻辑删除列 deleted_flag（0 正常，1 已删）；
--   * 幂等：建表全部 IF NOT EXISTS，索引用表内 KEY 声明（随建表一起幂等创建），
--     重复执行只补缺失的表，不碰已有表与数据。
--   * 表注释、列注释都写在 CREATE TABLE 里（COMMENT 子句，MySQL 8 / H2 MySQL 模式通用），
--     建表即落库，information_schema 的 remarks 可直接查。
--
-- 执行（H2 TCP 服务已起在 9092）：
--   java -cp "D:\opt\h2\bin\h2-2.5.252.jar" org.h2.tools.RunScript ^
--     -url "jdbc:h2:tcp://localhost:9092/autumn_data;MODE=MySQL;DATABASE_TO_LOWER=TRUE" ^
--     -user sa -password "" -script "autumn-data-jdbc-spring-boot-starter-using\src\main\resources\db\student-course-schema.sql"
-- 示例数据（可选、只跑一次）：同目录 student-course-data.sql
-- ============================================================

CREATE TABLE IF NOT EXISTS meta_student (
    id         BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    name       VARCHAR(64)   NOT NULL COMMENT '学生姓名',
    amount     DECIMAL(12, 2) COMMENT '金额（演示各类型化 getter 用）',
    qty        INT           COMMENT '数量（演示各类型化 getter 用）',
    created_at TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id)
) COMMENT '学生（选课主表）';

CREATE TABLE IF NOT EXISTS meta_department (
    id          BIGINT      NOT NULL AUTO_INCREMENT COMMENT '主键',
    dept_no     VARCHAR(32) NOT NULL COMMENT '院系编号，如 D01',
    dept_name   VARCHAR(64) NOT NULL COMMENT '院系名称',
    dean        VARCHAR(64) COMMENT '院长姓名',
    phone       VARCHAR(32) COMMENT '院系联系电话',
    create_time TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    CONSTRAINT uk_meta_department_no UNIQUE (dept_no)
) COMMENT '院系';

CREATE TABLE IF NOT EXISTS meta_teacher (
    id          BIGINT      NOT NULL AUTO_INCREMENT COMMENT '主键',
    teacher_no  VARCHAR(32) NOT NULL COMMENT '教师工号，如 T001',
    name        VARCHAR(64) NOT NULL COMMENT '姓名',
    gender      INT         NOT NULL DEFAULT 0 COMMENT '性别：0 未知 / 1 男 / 2 女',
    title       VARCHAR(32) COMMENT '职称：教授 / 副教授 / 讲师…',
    dept_id     BIGINT      NOT NULL COMMENT '所属院系，meta_department.id',
    phone       VARCHAR(32) COMMENT '手机号',
    create_time TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    CONSTRAINT uk_meta_teacher_no UNIQUE (teacher_no),
    KEY idx_meta_teacher_dept (dept_id)
) COMMENT '教师';

CREATE TABLE IF NOT EXISTS meta_course (
    id          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    course_no   VARCHAR(32)  NOT NULL COMMENT '课程编号，如 CS101',
    course_name VARCHAR(128) NOT NULL COMMENT '课程名称',
    credit      DECIMAL(4, 1) NOT NULL DEFAULT 0 COMMENT '学分',
    hours       INT          NOT NULL DEFAULT 0 COMMENT '总学时',
    course_type INT          NOT NULL DEFAULT 1 COMMENT '课程类型：1 必修 / 2 选修 / 3 通识',
    dept_id     BIGINT       NOT NULL COMMENT '开课院系，meta_department.id',
    create_time TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    CONSTRAINT uk_meta_course_no UNIQUE (course_no),
    KEY idx_meta_course_dept (dept_id)
) COMMENT '课程';

CREATE TABLE IF NOT EXISTS meta_course_offering (
    id           BIGINT      NOT NULL AUTO_INCREMENT COMMENT '主键',
    offering_no  VARCHAR(32) NOT NULL COMMENT '教学班号，如 OF-2026F-CS101-01',
    course_id    BIGINT      NOT NULL COMMENT '课程，meta_course.id',
    teacher_id   BIGINT      NOT NULL COMMENT '授课教师，meta_teacher.id',
    term         VARCHAR(16) NOT NULL COMMENT '学期，如 2026-2027-1',
    capacity     INT         NOT NULL DEFAULT 50 COMMENT '容量（选课人数上限）',
    enrolled     INT         NOT NULL DEFAULT 0 COMMENT '已选人数（选课 / 退课时同步维护）',
    class_time   VARCHAR(64) COMMENT '上课时间，如 周一 1-2 节',
    location     VARCHAR(64) COMMENT '上课地点，如 教三-301',
    status       INT         NOT NULL DEFAULT 1 COMMENT '状态：0 未开放 / 1 选课中 / 2 已结束',
    deleted_flag INT         NOT NULL DEFAULT 0 COMMENT '逻辑删除：0 正常 / 1 已删',
    create_time  TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    CONSTRAINT uk_meta_course_offering_no UNIQUE (offering_no),
    KEY idx_meta_offering_course (course_id),
    KEY idx_meta_offering_teacher (teacher_id),
    KEY idx_meta_offering_term (term)
) COMMENT '开课（教学班：某学期某课程由某教师开设）';

CREATE TABLE IF NOT EXISTS meta_enrollment (
    id           BIGINT      NOT NULL AUTO_INCREMENT COMMENT '主键',
    student_id   BIGINT      NOT NULL COMMENT '学生，meta_student.id',
    offering_id  BIGINT      NOT NULL COMMENT '教学班，meta_course_offering.id',
    select_time  TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '选课时间',
    status       INT         NOT NULL DEFAULT 1 COMMENT '状态：1 已选 / 0 已退',
    score        DECIMAL(5, 2) COMMENT '成绩（百分制），未出分为 NULL',
    deleted_flag INT         NOT NULL DEFAULT 0 COMMENT '逻辑删除：0 正常 / 1 已删',
    create_time  TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    CONSTRAINT uk_meta_enrollment_student_offering UNIQUE (student_id, offering_id),
    KEY idx_meta_enrollment_offering (offering_id)
) COMMENT '选课记录（学生 × 教学班）';