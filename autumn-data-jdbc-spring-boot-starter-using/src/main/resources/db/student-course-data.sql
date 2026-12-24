-- ============================================================
-- 学生选课系统示例数据（一次性执行）
--
-- 前提：刚建完表（student-course-schema.sql），自增主键从 1 开始；
--       学生段按主键覆盖可重复执行，其余（院系 / 教师 / 课程 / 教学班 / 选课）会撞唯一键，只在首次初始化时跑。
-- 关联用固定主键写死：学生 1（张三）/ 2（李四）、院系 1~2、教师 1~3、课程 1~4、教学班 1~4，
-- 选课记录挂在学生 1 / 2 上。
-- ============================================================

-- 学生段按主键覆盖（幂等）：库里若已初始化过这两条学生，补选课数据时不会主键冲突
INSERT INTO meta_student (id, name, amount, qty, created_at) VALUES
(1, '张三', 88.50, 3, CURRENT_TIMESTAMP)
ON DUPLICATE KEY UPDATE name = '张三', amount = 88.50, qty = 3;

INSERT INTO meta_student (id, name, amount, qty, created_at) VALUES
(2, '李四', 92.00, 4, CURRENT_TIMESTAMP)
ON DUPLICATE KEY UPDATE name = '李四', amount = 92.00, qty = 4;

INSERT INTO meta_department (id, dept_no, dept_name, dean, phone) VALUES
(1, 'D01', '计算机学院', '王建国', '010-62780001'),
(2, 'D02', '数学学院',   '赵强',   '010-62780002');

INSERT INTO meta_teacher (id, teacher_no, name, gender, title, dept_id, phone) VALUES
(1, 'T001', '王建国', 1, '教授',   1, '13800001001'),
(2, 'T002', '李梅',   2, '副教授', 1, '13800001002'),
(3, 'T003', '赵强',   1, '教授',   2, '13800001003');

INSERT INTO meta_course (id, course_no, course_name, credit, hours, course_type, dept_id) VALUES
(1, 'CS101', '数据结构',     4.0, 64, 1, 1),
(2, 'CS102', '操作系统',     3.5, 56, 1, 1),
(3, 'MA201', '高等数学',     5.0, 80, 1, 2),
(4, 'CS201', '人工智能导论', 2.0, 32, 2, 1);

INSERT INTO meta_course_offering (id, offering_no, course_id, teacher_id, term, capacity, enrolled, class_time, location, status) VALUES
(1, 'OF-2026F-CS101-01', 1, 1, '2026-2027-1', 60,  2, '周一 1-2 节', '教三-301', 1),
(2, 'OF-2026F-CS102-01', 2, 2, '2026-2027-1', 50,  1, '周二 3-4 节', '教三-205', 1),
(3, 'OF-2026F-MA201-01', 3, 3, '2026-2027-1', 100, 1, '周三 1-2 节', '教二-101', 1),
(4, 'OF-2026F-CS201-01', 4, 1, '2026-2027-1', 40,  0, '周四 5-6 节', '教三-402', 1);

INSERT INTO meta_enrollment (student_id, offering_id, status) VALUES
(1, 1, 1),
(1, 2, 1),
(2, 1, 1),
(2, 3, 1);