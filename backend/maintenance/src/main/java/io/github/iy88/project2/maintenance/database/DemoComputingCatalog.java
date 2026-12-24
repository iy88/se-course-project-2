package io.github.iy88.project2.maintenance.database;

import io.github.iy88.project2.course.CourseReviewService;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

final class DemoComputingCatalog {
    private static final List<Subject> SUBJECTS = List.of(
            new Subject("networks", "计算机网络", List.of(
                    new Course("net-dns", "DNS 如何找到选课系统", "跟踪一次域名查询，解释换服务器后两台电脑为何连到不同地址。",
                            "从域名到入口地址", List.of("浏览器先问谁", "沿着委派找到答案", "旧地址还会用多久")),
                    new Course("net-tcp", "TCP 怎样补齐丢失的数据", "用一份分段传输的课表，推算字节序号、累计确认和重传范围。",
                            "拼回一份完整课表", List.of("给字节编号", "中间一段丢了", "重传与重复提交")),
                    new Course("http-cache", "HTTP 缓存与选课余量", "读懂两次课程查询的请求头，解释页面显示有余量时为什么仍会选课失败。",
                            "刷新页面时发生了什么", List.of("课表能复用多久", "用 ETag 核对版本", "最后一个名额由谁决定")),
                    new Course("net-proxy", "反向代理怎样分配选课请求", "用三台后端的请求记录，比较轮询、故障摘除和超时重试。",
                            "选课高峰的请求去向", List.of("从一个入口到三台后端", "慢请求拖住了谁", "代理超时后能重试吗")))),
            new Subject("databases", "数据库系统", List.of(
                    new Course("db-index", "用 B+ 树查一张课表", "把选课记录按联合索引排序，数一数读取个人课表要访问哪些叶页。",
                            "从查询条件到索引页", List.of("手排一棵小索引树", "联合索引的列顺序", "用执行计划核对猜想")),
                    new Course("db-seats", "数据库事务与最后一个名额", "交错执行两位同学的选课请求，观察并发写入、行锁和事务回滚。",
                            "两个人同时选课", List.of("两次查询都看见余量一", "让扣座带上条件", "选课记录写失败怎么办")),
                    new Course("db-retry", "重复提交与选课幂等性", "从一次丢失的响应出发，用唯一约束和请求回执避免重试多扣名额。",
                            "一次选课，两次提交", List.of("超时能确定失败吗", "用唯一约束挡住重复选课", "为同一次请求保存回执")),
                    new Course("db-outbox", "选课成功后如何可靠通知", "沿着选课事务、发件箱和消息消费记录，定位漏发与重复通知的原因。",
                            "从数据库提交到站内信", List.of("提交和发信之间的空隙", "把待发事件写进事务", "同一条消息到了两次")))));

    private DemoComputingCatalog() { }

    static List<String> courseKeys() {
        return SUBJECTS.stream().flatMap(subject -> subject.courses().stream()).map(Course::key).toList();
    }

    static void seed(DemoContext ctx, CourseReviewService reviews) throws IOException {
        for (Subject subject : SUBJECTS) {
            UUID categoryId = DemoCourseRows.insertCategory(ctx, subject.key(), subject.name(), ctx.next());
            for (Course course : subject.courses()) {
                var sections = new ArrayList<DemoCourseRows.SectionData>();
                for (String title : course.sections()) {
                    String file = "computing/" + course.key() + "-" + (sections.size() + 1) + ".md";
                    sections.add(new DemoCourseRows.SectionData(title, DemoCourseRows.readMarkdown(file)));
                }
                var chapter = new DemoCourseRows.ChapterData(course.chapter(), List.copyOf(sections));
                DemoCourseCatalog.publish(ctx, reviews, categoryId, course.key(), course.name(), course.intro(), chapter);
            }
        }
    }

    private record Subject(String key, String name, List<Course> courses) { }

    private record Course(String key, String name, String intro, String chapter, List<String> sections) { }
}
