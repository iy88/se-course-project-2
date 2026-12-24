package io.github.iy88.project2.maintenance.database;

import io.github.iy88.project2.course.CourseReviewService;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

final class DemoCourseCatalog {
    private static final long DRAFT_REVISION = 1L;

    private static final List<Category> CATEGORIES = List.of(
            new Category("course0", List.of(
                    new Lesson("campus-shade", "course1", "一条路上的日照与阴影", "量出晨昏的影长，比较同一路线在不同时间的遮阴比例。", "用影长估算太阳高度"),
                    new Lesson("terrain-contours", "course6", "用等高线读懂校园坡地", "从等高距、线条疏密和走向判断坡地上的高差和坡度。", "在等高线图上比较两段坡"),
                    new Lesson("stream-sediment", "handoff", "溪流带来了什么", "用透明容器里的分层现象解释河流搬运与沉积。", "记录颗粒沉降顺序"),
                    new Lesson("soil-temperature", "course4", "土壤表面的冷与暖", "比较裸土、草地和铺装如何改变近地表温度。", "安排一次配对地表观测"))),
            new Category("course1", List.of(
                    new Lesson("bus-stop-access", "course6", "从公交站走到校门", "用公交站到校门的步行审计识别换乘阻碍。", "绘制换乘路径和阻点"),
                    new Lesson("campus-plaza", "course0", "广场里的停留空间", "用定点计数比较广场不同位置的停留活动。", "把停留位置标到平面图"),
                    new Lesson("crossing-audit", "course7", "一次过街需要多久", "记录过街等待和实际通行时间，判断高峰时段的过街需求。", "比较通行窗口和完成时间"),
                    new Lesson("bike-parking", "course1", "给共享单车找个位置", "用入口流量、停车占用和通行净宽评价候选停车点。", "比较两个停车点方案"))),
            new Category("course2", List.of(
                    new Lesson("cloud-watch", "course4", "午后的云量记录", "把目视云量转成统一的八分量，绘制一天的云量变化。", "按固定时间观察天空"),
                    new Lesson("dew-point", "course3", "草叶上的露水从哪来", "用叶面温度和露点比较同一清晨的凝结条件。", "判断叶面是否可能凝结"),
                    new Lesson("pressure-trend", "course1", "从气压趋势读天气", "区分持续变化和测量扰动，解释气压记录能说明什么。", "用气压序列比较变化速率"),
                    new Lesson("day-night-cycle", "course0", "一天中最热是什么时候", "对照逐时气温和日照强度，观察日变化的时间差。", "比较日照峰值和气温峰值"))),
            new Category("course3", List.of(
                    new Lesson("pollinator-visits", "course3", "花坛里的访花者", "在限定观察窗里记录访花事件，比较两种花的访问频率。", "设计访花计数表"),
                    new Lesson("forest-litter", "course5", "落叶怎样回到土壤", "用同地点分组实验比较潮湿和干燥条件下的凋落物变化。", "用干质量比较分解快慢"),
                    new Lesson("pond-habitats", "handoff", "池塘边的微生境", "对照岸边植被、水面和底质记下不同微生境的可见生物。", "从岸上完成分带记录"),
                    new Lesson("tree-canopy", "course0", "树冠下有什么植物", "用成对样方比较树冠覆盖与林下植物丰富度。", "统一样方面积和识别口径"))),
            new Category("course4", List.of(
                    new Lesson("infiltration-test", "course3", "雨水渗进土里有多快", "用相同面积的简易渗透环比较不同地表的入渗速率。", "把水量换算成入渗深度"),
                    new Lesson("runoff-volume", "course4", "一场雨能产生多少径流", "把雨量、面积和径流系数换算成屋顶与草地的径流量。", "估算两种地表的出流量"),
                    new Lesson("river-stage", "handoff", "水位升高就是流量增大吗", "通过两组水位、断面面积与流速数据理解水位和流量。", "用断面面积估计流量"),
                    new Lesson("water-budget", "course1", "给小池塘记一本水账", "汇总补水、蒸发和外排，计算池塘一周的净蓄水变化。", "核对水量收支"))),
            new Category("course5", List.of(
                    new Lesson("historical-photos", "course1", "两张旧照片里的河岸", "通过固定地标对齐不同时期照片，记录可证实的河岸变化。", "建立照片对照表"),
                    new Lesson("market-water-use", "course7", "老市场的公共用水点", "把水井、龙头和洗涤点的可核对记录整理为街区地图。", "给每个用水地点标注证据"),
                    new Lesson("park-timeline", "course0", "一座公园的改造时间线", "核对方案公布、工程开工和开放公告，编写公园改造记录。", "把不同类型的日期落在时间线"),
                    new Lesson("rainfall-archives", "course4", "校史中的暴雨记载", "对读校园记录和雨量观测，区分灾情描述与观测证据。", "标注地点、时段与证据来源"))),
            new Category("course6", List.of(
                    new Lesson("map-scale", "course7", "从纸图估算真实距离", "用比例尺测量直线和折线路径，比较估算误差。", "把图上长度换算成实地距离"),
                    new Lesson("campus-map-layers", "course0", "做一张校园地图的图层", "区分点、线、面，设计可维护的校园地理要素表。", "给设施、道路和场地选几何类型"),
                    new Lesson("service-buffers", "course1", "饮水点覆盖了哪些教室", "用缓冲区做初筛，再用步行网络修正服务范围。", "比较地图半径与实际步行条件"),
                    new Lesson("mapping-samples", "course4", "把采样记录标在地图上", "把采样点、时间和数值对应起来，制作带图例和缺测标记的地图。", "核对坐标再分级显示"))),
            new Category("course7", List.of(
                    new Lesson("sensor-calibration", "course2", "温度记录仪的比对校准", "安排同一环境下的成对读数，估算仪器的稳定偏差。", "计算差值并决定是否校正"),
                    new Lesson("particulate-series", "course6", "校园颗粒物读数怎么比", "固定测点和时长，分析颗粒物逐时记录中的波动。", "用中位数与极值报告一组读数"),
                    new Lesson("water-turbidity", "handoff", "把水样浑浊程度记录下来", "用统一水深和背景记录可见程度，并写清估计的不确定性。", "用浊度管比较重复读数"),
                    new Lesson("light-monitoring", "course7", "路灯下的照度调查", "沿步道布置固定测点，比较路灯之间的照度变化。", "用照度剖面标出暗点"))));

    private DemoCourseCatalog() { }

    static List<String> courseKeysUsingCover(String sampleCourseKey) {
        return CATEGORIES.stream().flatMap(category -> category.lessons().stream())
                .filter(lesson -> lesson.coverSampleCourseKey().equals(sampleCourseKey))
                .map(Lesson::key).toList();
    }

    static void seed(DemoContext ctx, CourseReviewService reviews) throws IOException {
        for (Category category : CATEGORIES) {
            UUID categoryId = ctx.id("category:" + category.sampleCourseKey());
            for (Lesson lesson : category.lessons()) {
                String markdown = DemoCourseRows.readMarkdown(lesson.key() + ".md");
                var section = new DemoCourseRows.SectionData(lesson.sectionTitle(), markdown);
                var chapter = new DemoCourseRows.ChapterData("观测与分析", List.of(section));
                publish(ctx, reviews, categoryId, lesson.key(), lesson.name(), lesson.intro(), chapter);
            }
        }
    }

    static void publish(DemoContext ctx, CourseReviewService reviews, UUID categoryId, String key,
            String name, String intro, DemoCourseRows.ChapterData chapter) {
        UUID courseId = ctx.id("course:" + key);
        UUID draftId = ctx.id("course-content:" + key + ":draft");
        Instant created = ctx.next();
        DemoCourseRows.insertCourse(ctx, courseId, name, created, DRAFT_REVISION, DRAFT_REVISION,
                null, null, 0L, "NOT_PUBLISHED", null);
        DemoCourseRows.insertCourseMaintainer(ctx, courseId, "field0", "field0", created);
        DemoCourseRows.insertMaintainerEvent(ctx, courseId, "field0", "ADDED", "field0", "TEACHER", created);
        DemoCourseRows.insertContent(ctx, key, "draft", draftId, courseId, "DRAFT", 0L, name, intro,
                categoryId, List.of(), List.of(chapter), List.of(), Map.of(), created);
        UUID candidateId = DemoCourseSeed.approveFirstPublication(ctx, reviews, courseId, DRAFT_REVISION);
        var sections = IntStream.range(0, chapter.sections().size())
                .mapToObj(index -> ctx.id(key + ":section:0:" + index)).toList();
        var chapterRef = new DemoContext.ChapterRef(ctx.id(key + ":chapter:0"), sections);
        ctx.courses.put(key, new DemoContext.CourseRef(courseId, draftId,
                Map.of("draft", draftId, "c0", candidateId), List.of(chapterRef), Map.of()));
    }

    private record Category(String sampleCourseKey, List<Lesson> lessons) { }

    private record Lesson(String key, String coverSampleCourseKey, String name, String intro, String sectionTitle) { }
}
