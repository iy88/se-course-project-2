package io.github.iy88.project2.maintenance.database;

import io.github.iy88.project2.course.CourseReviewService;
import io.github.iy88.project2.course.CourseSupport;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class DemoCourseSeed {
    private static final String[] COURSE_NAMES = {
            "城市热岛调查：从校园出发", "河岸步道的无障碍设计", "风从哪里来：校园风场",
            "一平方米的生物多样性", "看懂一张降雨过程图", "老街树木的年轮档案",
            "地图上的十五分钟", "校园噪声地图"
    };
    private static final String[] COURSE_INTROS = {
            "同一天、同一所学校，为什么广场和树下会相差 4.8 ℃？跟随三个观测小组，完成从布点、记录到解释温差的全过程。",
            "沿一条从校门到水岸的路线，辨识坡度、转角与遮阴造成的出行障碍。",
            "用飘带和简易风向标追踪建筑转角处的气流变化。",
            "从两块草地样方出发，练习辨认物种与估算覆盖率。",
            "区分降雨强度与累计雨量，解释短历时降雨如何影响径流。",
            "通过街树生长记录，寻找老街改造留下的时间线索。",
            "在步行路网中衡量公共设施的可达性，比较直线半径与沿路距离。",
            "选择教室、道路与操场三个声环境，比较不同时间的读数。"
    };
    private static final String[] COURSE_CATEGORIES = {
            "自然地理", "城乡规划", "大气科学", "生态学", "水文学", "环境史", "地理信息科学", "环境监测"
    };
    private static final String[][] COURSE_TAGS = {
            {"城市气候", "实地调查"}, {"通行设计", "场地测绘"}, {"局地风", "气流观测"},
            {"样方调查", "物种丰富度"}, {"降水", "地表径流"}, {"树木年轮", "街区变迁"},
            {"路网分析", "公共服务"}, {"声环境", "分贝"}
    };
    private static final String[] LAB_CHAPTERS = {
            "步行审计", "风向观测", "布设样方", "降雨过程", "读懂树芯", "估计步行距离", "采集声音"
    };
    private static final String[] LAB_SECTIONS = {
            "转角处的净宽", "迎风面与背风面", "边界上的植物", "峰值与总量", "宽窄变化",
            "被围墙截断的近路", "同一地点的两次观测"
    };
    private static final String[] LAB_MARKDOWN = {
            "course-1-section-0.md", "course-2-section-0.md", "course-3-section-0.md",
            "course-4-section-0.md", "course-5-section-0.md", "course-6-section-0.md",
            "course-7-section-0.md"
    };
    private static final String[] MAIN_DISPLAY_MODES = {
            "PDF", "IMAGE", "DOWNLOAD", "DOWNLOAD", "IMAGE", "DOWNLOAD"
    };
    private static final String WIND_INTRO_SUFFIX = " 新学期观测点移至图书馆东南角。";
    private static final String MAP_INTRO_SUFFIX = " 第二版增加过街等待时间，请按每个路口等待 45 秒重新估算。";
    private static final String DEFAULT_REVIEW_NOTE = "已完成教学内容与课堂任务编排，请复核。";
    private static final Pattern MAIN_MARKER = Pattern.compile("@(\\d)");

    private DemoCourseSeed() { }

    static void seed(DemoContext ctx, CourseReviewService reviews) throws IOException {
        DemoCourseRows.MainContent main = prepareMainContent(ctx);
        seedMain(ctx, main, reviews);
        seedBank(ctx);
        seedWind(ctx);
        seedEcology(ctx);
        seedRain(ctx);
        seedStreet(ctx);
        seedMap(ctx);
        seedNoise(ctx);
        seedHandoff(ctx);
        DemoCourseCatalog.seed(ctx, reviews);
        DemoComputingCatalog.seed(ctx, reviews);
    }

    private static DemoCourseRows.MainContent prepareMainContent(DemoContext ctx) throws IOException {
        String[][] resources = {
                {"course-0-ch0-s0.md", "course-0-ch0-s1.md"},
                {"course-0-ch1-s0.md", "course-0-ch1-s1.md"}
        };
        String[][] titles = {
                {"在广场、林下和水岸布点", "校准温度计与填写记录单"},
                {"从六次配对读数画出温差曲线", "用三张幻灯片讲清证据边界"}
        };
        List<DemoCourseRows.ChapterData> chapters = new ArrayList<>();
        Map<String, List<DemoCourseRows.ReferenceSpec>> refsBySection = new LinkedHashMap<>();
        for (int chapterIndex = 0; chapterIndex < 2; chapterIndex++) {
            List<DemoCourseRows.SectionData> sections = new ArrayList<>();
            for (int sectionIndex = 0; sectionIndex < 2; sectionIndex++) {
                String raw = DemoCourseRows.readMarkdown(resources[chapterIndex][sectionIndex]);
                Matcher matcher = MAIN_MARKER.matcher(raw);
                StringBuilder body = new StringBuilder();
                List<DemoCourseRows.ReferenceSpec> refs = new ArrayList<>();
                while (matcher.find()) {
                    int materialIndex = Integer.parseInt(matcher.group(1));
                    UUID referenceId = ctx.id("course-reference:course0:file" + materialIndex);
                    refs.add(new DemoCourseRows.ReferenceSpec(referenceId, materialIndex, MAIN_DISPLAY_MODES[materialIndex]));
                    matcher.appendReplacement(body, Matcher.quoteReplacement(
                            "::material{ref=\"" + referenceId + "\"}"));
                }
                matcher.appendTail(body);
                refsBySection.put(chapterIndex + ":" + sectionIndex, List.copyOf(refs));
                sections.add(new DemoCourseRows.SectionData(titles[chapterIndex][sectionIndex], body.toString()));
            }
            chapters.add(new DemoCourseRows.ChapterData(chapterIndex == 0 ? "设计一次可比较的观测" : "读数、解释与表达",
                    List.copyOf(sections)));
        }
        return new DemoCourseRows.MainContent(List.copyOf(chapters), Map.copyOf(refsBySection));
    }

    private static void seedMain(DemoContext ctx, DemoCourseRows.MainContent main, CourseReviewService reviews) {
        String key = "course0";
        UUID courseId = ctx.id("course:" + key);
        Instant created = ctx.next();
        Map<UUID, List<DemoContext.ReferenceRef>> mainRefs = new LinkedHashMap<>();
        for (int chapterIndex = 0; chapterIndex < 2; chapterIndex++) {
            for (int sectionIndex = 0; sectionIndex < 2; sectionIndex++) {
                UUID sectionId = ctx.id(key + ":section:" + chapterIndex + ":" + sectionIndex);
                List<DemoContext.ReferenceRef> converted = new ArrayList<>();
                for (DemoCourseRows.ReferenceSpec ref : main.refsBySection().get(chapterIndex + ":" + sectionIndex)) {
                    converted.add(new DemoContext.ReferenceRef(ref.referenceId(), ref.materialIndex(),
                            ref.displayMode()));
                }
                mainRefs.put(sectionId, List.copyOf(converted));
            }
        }
        List<DemoContext.ChapterRef> chapterRefs = List.of(
                new DemoContext.ChapterRef(ctx.id(key + ":chapter:0"),
                        List.of(ctx.id(key + ":section:0:0"), ctx.id(key + ":section:0:1"))),
                new DemoContext.ChapterRef(ctx.id(key + ":chapter:1"),
                        List.of(ctx.id(key + ":section:1:0"), ctx.id(key + ":section:1:1"))));
        DemoCourseRows.insertCourse(ctx, courseId, COURSE_NAMES[0], created, 7, 7L, null, null, 0L,
                "NOT_PUBLISHED", null);
        UUID categoryId = ctx.id("category:" + key);
        List<UUID> tagIds = DemoCourseRows.insertDirectories(ctx, key, courseId, COURSE_CATEGORIES[0], COURSE_TAGS[0],
                false, created);
        Instant collaborate = ctx.next();
        DemoCourseRows.insertProgramMaintainers(ctx, key, courseId, created, collaborate, true);
        UUID draftId = ctx.id("course-content:" + key + ":draft");
        DemoCourseRows.insertContent(ctx, key, "draft", draftId, courseId, "DRAFT", 0, COURSE_NAMES[0],
                COURSE_INTROS[0], categoryId, tagIds, main.chapters(), DemoCourseRows.mainBindings(ctx, main, key),
                main.refsBySection(), created);
        UUID candidateId = approveFirstPublication(ctx, reviews, courseId, 7L);
        ctx.courses.put(key, new DemoContext.CourseRef(courseId, draftId,
                Map.of("draft", draftId, "c0", candidateId), chapterRefs, mainRefs));
    }

    static UUID approveFirstPublication(DemoContext ctx, CourseReviewService reviews, UUID courseId, long revision) {
        var submitted = reviews.submit(new CourseSupport.Actor(ctx.account("field0").id(), "TEACHER", false),
                courseId, new CourseReviewService.Submission("FIRST_PUBLISH", revision, DEFAULT_REVIEW_NOTE));
        var decided = reviews.decide(new CourseSupport.Actor(ctx.account("dean").id(), "ADMIN", true),
                submitted.requestId(), new CourseReviewService.Decision("APPROVE", revision, null, false, null));
        if (decided.publishedContentId() == null) {
            throw new IllegalStateException("The first review did not create a publication candidate: " + courseId);
        }
        return decided.publishedContentId();
    }

    private static void seedBank(DemoContext ctx) {
        String key = "course1";
        UUID courseId = ctx.id("course:" + key);
        Instant created = ctx.next();
        UUID draftId = ctx.id("course-content:" + key + ":draft");
        UUID contentId = ctx.id("course-content:" + key + ":p1");
        UUID chapterId = ctx.id(key + ":chapter:0");
        UUID sectionId = ctx.id(key + ":section:0:0");
        ctx.courses.put(key, new DemoContext.CourseRef(courseId, draftId,
                Map.of("draft", draftId, "c1", contentId),
                List.of(new DemoContext.ChapterRef(chapterId, List.of(sectionId))), Map.of()));
        boolean courseNew = DemoCourseRows.insertCourse(ctx, courseId, COURSE_NAMES[1], created, 3, 3L, null, null, 0L,
                "NOT_PUBLISHED", null);
        UUID categoryId = ctx.id("category:" + key);
        List<UUID> tagIds = DemoCourseRows.insertDirectories(ctx, key, courseId, COURSE_CATEGORIES[1], COURSE_TAGS[1],
                false, created);
        Instant collaborate = ctx.next();
        DemoCourseRows.insertProgramMaintainers(ctx, key, courseId, created, collaborate, true);
        List<DemoCourseRows.ChapterData> chapters = List.of(new DemoCourseRows.ChapterData(LAB_CHAPTERS[0],
                List.of(new DemoCourseRows.SectionData(LAB_SECTIONS[0], DemoCourseRows.readMarkdownUnchecked(LAB_MARKDOWN[0])))));
        DemoCourseRows.insertContent(ctx, key, "draft", draftId, courseId, "DRAFT", 0, COURSE_NAMES[1], COURSE_INTROS[1],
                categoryId, tagIds, chapters, List.of(), Map.of(), created);
        Instant submitted = ctx.next();
        DemoCourseRows.insertContent(ctx, key, "p1", contentId, courseId, "PUBLISHED", 3, COURSE_NAMES[1], COURSE_INTROS[1],
                categoryId, tagIds, chapters, List.of(), Map.of(), submitted);
        String requirement = "请补录轮椅转弯处的净宽，并附测量草图。";
        Instant rejectedAt = ctx.next();
        UUID requestId = ctx.id("review-request:course1:r1");
        DemoCourseRows.insertReviewRequest(ctx, requestId, courseId, "FIRST_PUBLISH", "REJECTED", 3, "field0", "TEACHER",
                "dean", "ADMIN", requirement, true, requirement, submitted, rejectedAt, contentId, null, null, null);
        UUID itemId = ctx.id("maintenance-item:" + key);
        Instant claimedAt = ctx.next();
        Instant updatedAt = ctx.next();
        Instant transferAt = ctx.next();
        String progress = "已完成坡道复测，等测绘组核对转角净宽。";
        UUID transferId = ctx.id("maintenance-transfer:" + key + ":1");
        DemoCourseRows.insertMaintenanceItem(ctx, itemId, courseId, requestId, requirement, "ASSIGNED", "OPEN", "field0",
                4, progress, null, transferAt, null, rejectedAt);
        ctx.insert("""
                INSERT INTO public.course_maintenance_transfer (
                    id, item_id, from_account_id, target_account_id, status, requested_at,
                    resolved_at, close_reason
                ) VALUES (?, ?, ?, ?, 'PENDING', ?, NULL, NULL)
                ON CONFLICT DO NOTHING
                """, transferId, itemId, ctx.account("field0").id(), ctx.account("field1").id(),
                DemoContext.ts(transferAt));
        DemoCourseRows.insertMaintenanceEvent(ctx, itemId, 1, "CREATED", "ACCOUNT", "dean",
                null, null, null, null, requirement, null, null, rejectedAt);
        ctx.notify("COURSE_MAINTENANCE_ITEM", itemId, "history:1", "COURSE_POOL_AVAILABLE", rejectedAt,
                ctx.includingAdministrators("field0", "field1", "field2"), null);
        DemoCourseRows.insertMaintenanceEvent(ctx, itemId, 2, "CLAIMED", "ACCOUNT", "field0", null, "field0", null, null,
                null, null, null, claimedAt);
        ctx.notify("COURSE_MAINTENANCE_ITEM", itemId, "history:2", "COURSE_CLAIMED", claimedAt,
                ctx.includingAdministrators("field0"), null);
        DemoCourseRows.insertMaintenanceEvent(ctx, itemId, 3, "PROGRESS_UPDATED", "ACCOUNT", "field0", "field0", "field0",
                null, null, null, progress, null, updatedAt);
        ctx.notify("COURSE_MAINTENANCE_ITEM", itemId, "history:3", "COURSE_PROGRESS_UPDATED", updatedAt,
                ctx.includingAdministrators("field0"), null);
        DemoCourseRows.insertMaintenanceEvent(ctx, itemId, 4, "TRANSFER_REQUESTED", "ACCOUNT", "field0", "field0", "field0",
                transferId, "field1", null, null, null, transferAt);
        ctx.notify("COURSE_MAINTENANCE_ITEM", itemId, "history:4", "COURSE_TRANSFER_REQUESTED", transferAt,
                List.of(ctx.account("field1").id()), transferId);
        DemoCourseRows.insertReceipt(ctx, itemId, key, 2, "field0", "CLAIM", 1, null, null, null, null, claimedAt);
        DemoCourseRows.insertReceipt(ctx, itemId, key, 3, "field0", "UPDATE_PROGRESS", 2, null, null, progress, null,
                updatedAt);
        DemoCourseRows.insertReceipt(ctx, itemId, key, 4, "field0", "REQUEST_TRANSFER", 3, ctx.account("field1").id(), null,
                null, null, transferAt);
        if (courseNew) {
            DemoCourseRows.updateCourseActivity(ctx, courseId, null, 0L, "NOT_PUBLISHED", null, rejectedAt);
        }
    }

    private static void seedWind(DemoContext ctx) {
        String key = "course2";
        UUID courseId = ctx.id("course:" + key);
        Instant created = ctx.next();
        UUID draftId = ctx.id("course-content:" + key + ":draft");
        UUID c1 = ctx.id("course-content:" + key + ":p1");
        UUID c2 = ctx.id("course-content:" + key + ":p2");
        UUID c3 = ctx.id("course-content:" + key + ":p3");
        UUID chapterId = ctx.id(key + ":chapter:0");
        UUID sectionId = ctx.id(key + ":section:0:0");
        ctx.courses.put(key, new DemoContext.CourseRef(courseId, draftId,
                Map.of("draft", draftId, "c1", c1, "c2", c2, "c3", c3),
                List.of(new DemoContext.ChapterRef(chapterId, List.of(sectionId))), Map.of()));
        boolean courseNew = DemoCourseRows.insertCourse(ctx, courseId, COURSE_NAMES[2], created, 5, 5L, null, null, 2L,
                "PENDING_PUBLICATION", null);
        UUID categoryId = ctx.id("category:" + key);
        List<UUID> tagIds = DemoCourseRows.insertDirectories(ctx, key, courseId, COURSE_CATEGORIES[2], COURSE_TAGS[2],
                true, created);
        Instant collaborate = ctx.next();
        DemoCourseRows.insertProgramMaintainers(ctx, key, courseId, created, collaborate, false);
        String baseBody = DemoCourseRows.readMarkdownUnchecked(LAB_MARKDOWN[1]);
        String revisedBody = DemoCourseRows.readMarkdownUnchecked("course-2-section-0-revised.md");
        String finalIntro = COURSE_INTROS[2] + WIND_INTRO_SUFFIX;
        List<DemoCourseRows.ChapterData> draftChapters = List.of(new DemoCourseRows.ChapterData(LAB_CHAPTERS[1],
                List.of(new DemoCourseRows.SectionData(LAB_SECTIONS[1], revisedBody))));
        DemoCourseRows.insertContent(ctx, key, "draft", draftId, courseId, "DRAFT", 0, COURSE_NAMES[2], finalIntro,
                categoryId, tagIds, draftChapters, List.of(), Map.of(), created);
        Instant submitted1 = ctx.next();
        DemoCourseRows.insertContent(ctx, key, "p1", c1, courseId, "PUBLISHED", 3, COURSE_NAMES[2], COURSE_INTROS[2],
                categoryId, tagIds, List.of(new DemoCourseRows.ChapterData(LAB_CHAPTERS[1],
                        List.of(new DemoCourseRows.SectionData(LAB_SECTIONS[1], baseBody)))), List.of(), Map.of(),
                submitted1);
        String rejectReason = "请补一个飘带朝向与来风方向相反的具体例题。";
        Instant rejected1 = ctx.next();
        UUID r1 = ctx.id("review-request:course2:r1");
        DemoCourseRows.insertReviewRequest(ctx, r1, courseId, "FIRST_PUBLISH", "REJECTED", 3, "field0", "TEACHER",
                "dean", "ADMIN", rejectReason, true, rejectReason, submitted1, rejected1, c1, null, null, null);
        windMaintenance(ctx, key, courseId, r1, rejectReason, rejected1);
        Instant submitted2 = ctx.next();
        DemoCourseRows.insertContent(ctx, key, "p2", c2, courseId, "PUBLISHED", 4, COURSE_NAMES[2], COURSE_INTROS[2],
                categoryId, tagIds, List.of(new DemoCourseRows.ChapterData(LAB_CHAPTERS[1],
                        List.of(new DemoCourseRows.SectionData(LAB_SECTIONS[1], revisedBody)))), List.of(), Map.of(),
                submitted2);
        UUID r2 = ctx.id("review-request:course2:r2");
        Instant decided2 = ctx.next();
        UUID snapshot1 = ctx.id("snapshot:course2:first");
        DemoCourseRows.insertReviewRequest(ctx, r2, courseId, "FIRST_PUBLISH", "APPROVED", 4, "field2", "TEACHER",
                "dean", "ADMIN", "已按审查意见补充西风判读示例，请复核。", false, null, submitted2,
                decided2, c2, c2, snapshot1, null);
        DemoCourseRows.insertSnapshot(ctx, snapshot1, courseId, "FIRST_PUBLISH", c2, true, r2, decided2);
        Instant offlineSubmitted = ctx.next();
        UUID r3 = ctx.id("review-request:course2:r3");
        Instant offlineDecided = ctx.next();
        UUID snapshot2 = ctx.id("snapshot:course2:offline");
        DemoCourseRows.insertReviewRequest(ctx, r3, courseId, "OFFLINE", "APPROVED", 4, "field2", "TEACHER",
                "dean", "ADMIN", "观测楼冬季维修，暂时关闭楼角观测点。", false, null, offlineSubmitted,
                offlineDecided, null, null, snapshot2, snapshot1);
        DemoCourseRows.insertSnapshot(ctx, snapshot2, courseId, "OFFLINE", c2, false, r3, offlineDecided);
        Instant submitted3 = ctx.next();
        DemoCourseRows.insertContent(ctx, key, "p3", c3, courseId, "PUBLISHED", 5, COURSE_NAMES[2], finalIntro,
                categoryId, tagIds, List.of(new DemoCourseRows.ChapterData(LAB_CHAPTERS[1],
                        List.of(new DemoCourseRows.SectionData(LAB_SECTIONS[1], revisedBody)))), List.of(), Map.of(),
                submitted3);
        UUID r4 = ctx.id("review-request:course2:r4");
        Instant decided4 = ctx.next();
        DemoCourseRows.insertReviewRequest(ctx, r4, courseId, "REPUBLISH", "APPROVED", 5, "field2", "TEACHER",
                "dean", "ADMIN", "图书馆新观测点已完成安全检查，恢复教学。", false, null, submitted3,
                decided4, c3, c3, null, snapshot1);
        String digest = DemoCourseRows.freezeDigest(ctx.jdbc, c3);
        DemoCourseRows.insertPublication(ctx, c3, courseId, null, 2, digest, decided4);
        DemoCourseRows.insertCourseSearchOutbox(ctx, courseId, c3, 2, digest, null, decided4);
        if (courseNew) {
            DemoCourseRows.updateCourseActivity(ctx, courseId, null, 2L, "PENDING_PUBLICATION", decided2, decided4);
        }
    }

    private static void seedEcology(DemoContext ctx) {
        String key = "course3";
        UUID courseId = ctx.id("course:" + key);
        Instant created = ctx.next();
        UUID draftId = ctx.id("course-content:" + key + ":draft");
        UUID contentId = ctx.id("course-content:" + key + ":p1");
        UUID chapterId = ctx.id(key + ":chapter:0");
        UUID sectionId = ctx.id(key + ":section:0:0");
        ctx.courses.put(key, new DemoContext.CourseRef(courseId, draftId,
                Map.of("draft", draftId, "c1", contentId),
                List.of(new DemoContext.ChapterRef(chapterId, List.of(sectionId))), Map.of()));
        boolean courseNew = DemoCourseRows.insertCourse(ctx, courseId, COURSE_NAMES[3], created, 3, 3L, null, null, 0L,
                "NOT_PUBLISHED", null);
        UUID categoryId = ctx.id("category:" + key);
        List<UUID> tagIds = DemoCourseRows.insertDirectories(ctx, key, courseId, COURSE_CATEGORIES[3], COURSE_TAGS[3],
                false, created);
        Instant collaborate = ctx.next();
        DemoCourseRows.insertProgramMaintainers(ctx, key, courseId, created, collaborate, true);
        List<DemoCourseRows.ChapterData> chapters = List.of(new DemoCourseRows.ChapterData(LAB_CHAPTERS[2],
                List.of(new DemoCourseRows.SectionData(LAB_SECTIONS[2], DemoCourseRows.readMarkdownUnchecked(LAB_MARKDOWN[2])))));
        DemoCourseRows.insertContent(ctx, key, "draft", draftId, courseId, "DRAFT", 0, COURSE_NAMES[3], COURSE_INTROS[3],
                categoryId, tagIds, chapters, List.of(), Map.of(), created);
        Instant submitted = ctx.next();
        DemoCourseRows.insertContent(ctx, key, "p1", contentId, courseId, "PUBLISHED", 3, COURSE_NAMES[3], COURSE_INTROS[3],
                categoryId, tagIds, chapters, List.of(), Map.of(), submitted);
        DemoCourseRows.insertReviewRequest(ctx, ctx.id("review-request:course3:r1"), courseId, "FIRST_PUBLISH", "OPEN", 3,
                "field0", "TEACHER", null, null, DEFAULT_REVIEW_NOTE, false, null, submitted, null,
                contentId, null, null, null);
        notifyReviewSubmitted(ctx, ctx.id("review-request:course3:r1"), submitted);
        if (courseNew) {
            DemoCourseRows.updateCourseActivity(ctx, courseId, null, 0L, "NOT_PUBLISHED", null, submitted);
        }
    }

    private static void seedRain(DemoContext ctx) {
        String key = "course4";
        UUID courseId = ctx.id("course:" + key);
        Instant created = ctx.next();
        UUID draftId = ctx.id("course-content:" + key + ":draft");
        UUID contentId = ctx.id("course-content:" + key + ":p1");
        UUID chapterId = ctx.id(key + ":chapter:0");
        UUID sectionId = ctx.id(key + ":section:0:0");
        ctx.courses.put(key, new DemoContext.CourseRef(courseId, draftId,
                Map.of("draft", draftId, "c1", contentId),
                List.of(new DemoContext.ChapterRef(chapterId, List.of(sectionId))), Map.of()));
        boolean courseNew = DemoCourseRows.insertCourse(ctx, courseId, COURSE_NAMES[4], created, 3, 3L, null, null, 0L,
                "NOT_PUBLISHED", null);
        UUID categoryId = ctx.id("category:" + key);
        List<UUID> tagIds = DemoCourseRows.insertDirectories(ctx, key, courseId, COURSE_CATEGORIES[4], COURSE_TAGS[4],
                false, created);
        Instant collaborate = ctx.next();
        DemoCourseRows.insertProgramMaintainers(ctx, key, courseId, created, collaborate, true);
        List<DemoCourseRows.ChapterData> chapters = List.of(new DemoCourseRows.ChapterData(LAB_CHAPTERS[3],
                List.of(new DemoCourseRows.SectionData(LAB_SECTIONS[3], DemoCourseRows.readMarkdownUnchecked(LAB_MARKDOWN[3])))));
        DemoCourseRows.insertContent(ctx, key, "draft", draftId, courseId, "DRAFT", 0, COURSE_NAMES[4], COURSE_INTROS[4],
                categoryId, tagIds, chapters, List.of(), Map.of(), created);
        Instant submitted = ctx.next();
        DemoCourseRows.insertContent(ctx, key, "p1", contentId, courseId, "PUBLISHED", 3, COURSE_NAMES[4], COURSE_INTROS[4],
                categoryId, tagIds, chapters, List.of(), Map.of(), submitted);
        Instant withdrawn = ctx.next();
        DemoCourseRows.insertReviewRequest(ctx, ctx.id("review-request:course4:r1"), courseId, "FIRST_PUBLISH", "WITHDRAWN",
                3, "field0", "TEACHER", null, null, DEFAULT_REVIEW_NOTE, false, null, submitted, withdrawn,
                contentId, null, null, null);
        if (courseNew) {
            DemoCourseRows.updateCourseActivity(ctx, courseId, null, 0L, "NOT_PUBLISHED", null, withdrawn);
        }
    }

    private static void seedStreet(DemoContext ctx) {
        String key = "course5";
        UUID courseId = ctx.id("course:" + key);
        Instant created = ctx.next();
        UUID draftId = ctx.id("course-content:" + key + ":draft");
        UUID contentId = ctx.id("course-content:" + key + ":p1");
        UUID chapterId = ctx.id(key + ":chapter:0");
        UUID sectionId = ctx.id(key + ":section:0:0");
        ctx.courses.put(key, new DemoContext.CourseRef(courseId, draftId,
                Map.of("draft", draftId, "c1", contentId),
                List.of(new DemoContext.ChapterRef(chapterId, List.of(sectionId))), Map.of()));
        boolean courseNew = DemoCourseRows.insertCourse(ctx, courseId, COURSE_NAMES[5], created, 3, 3L, null, null, 2L,
                "OFFLINE", null);
        UUID categoryId = ctx.id("category:" + key);
        List<UUID> tagIds = DemoCourseRows.insertDirectories(ctx, key, courseId, COURSE_CATEGORIES[5], COURSE_TAGS[5],
                true, created);
        Instant collaborate = ctx.next();
        DemoCourseRows.insertProgramMaintainers(ctx, key, courseId, created, collaborate, true);
        List<DemoCourseRows.ChapterData> chapters = List.of(new DemoCourseRows.ChapterData(LAB_CHAPTERS[4],
                List.of(new DemoCourseRows.SectionData(LAB_SECTIONS[4], DemoCourseRows.readMarkdownUnchecked(LAB_MARKDOWN[4])))));
        DemoCourseRows.insertContent(ctx, key, "draft", draftId, courseId, "DRAFT", 0, COURSE_NAMES[5], COURSE_INTROS[5],
                categoryId, tagIds, chapters, List.of(), Map.of(), created);
        Instant submitted = ctx.next();
        DemoCourseRows.insertContent(ctx, key, "p1", contentId, courseId, "PUBLISHED", 3, COURSE_NAMES[5], COURSE_INTROS[5],
                categoryId, tagIds, chapters, List.of(), Map.of(), submitted);
        Instant decided = ctx.next();
        UUID r1 = ctx.id("review-request:course5:r1");
        UUID snapshot1 = ctx.id("snapshot:course5:first");
        DemoCourseRows.insertReviewRequest(ctx, r1, courseId, "FIRST_PUBLISH", "APPROVED", 3, "field0", "TEACHER",
                "dean", "ADMIN", DEFAULT_REVIEW_NOTE, false, null, submitted, decided, contentId,
                contentId, snapshot1, null);
        DemoCourseRows.insertSnapshot(ctx, snapshot1, courseId, "FIRST_PUBLISH", contentId, true, r1, decided);
        Instant offlineSubmitted = ctx.next();
        Instant offlineDecided = ctx.next();
        UUID r2 = ctx.id("review-request:course5:r2");
        UUID snapshot2 = ctx.id("snapshot:course5:offline");
        DemoCourseRows.insertReviewRequest(ctx, r2, courseId, "OFFLINE", "APPROVED", 3, "field0", "TEACHER",
                "dean", "ADMIN", "街道改造已经完成，旧观测路线封闭，归档本期课程。", false, null,
                offlineSubmitted, offlineDecided, null, null, snapshot2, snapshot1);
        DemoCourseRows.insertSnapshot(ctx, snapshot2, courseId, "OFFLINE", contentId, false, r2, offlineDecided);
        if (courseNew) {
            DemoCourseRows.updateCourseActivity(ctx, courseId, null, 2L, "OFFLINE", decided, offlineDecided);
        }
    }

    private static void seedMap(DemoContext ctx) {
        String key = "course6";
        UUID courseId = ctx.id("course:" + key);
        Instant created = ctx.next();
        UUID draftId = ctx.id("course-content:" + key + ":draft");
        UUID c1 = ctx.id("course-content:" + key + ":p1");
        UUID c2 = ctx.id("course-content:" + key + ":p2");
        UUID chapterId = ctx.id(key + ":chapter:0");
        UUID sectionId = ctx.id(key + ":section:0:0");
        ctx.courses.put(key, new DemoContext.CourseRef(courseId, draftId,
                Map.of("draft", draftId, "c1", c1, "c2", c2),
                List.of(new DemoContext.ChapterRef(chapterId, List.of(sectionId))), Map.of()));
        boolean courseNew = DemoCourseRows.insertCourse(ctx, courseId, COURSE_NAMES[6], created, 4, 4L, null, null, 1L,
                "PENDING_PUBLICATION", null);
        UUID categoryId = ctx.id("category:" + key);
        List<UUID> tagIds = DemoCourseRows.insertDirectories(ctx, key, courseId, COURSE_CATEGORIES[6], COURSE_TAGS[6],
                true, created);
        Instant collaborate = ctx.next();
        DemoCourseRows.insertProgramMaintainers(ctx, key, courseId, created, collaborate, true);
        String updatedIntro = COURSE_INTROS[6] + MAP_INTRO_SUFFIX;
        String markdown = DemoCourseRows.readMarkdownUnchecked(LAB_MARKDOWN[5]);
        List<DemoCourseRows.ChapterData> chapters = List.of(new DemoCourseRows.ChapterData(LAB_CHAPTERS[5],
                List.of(new DemoCourseRows.SectionData(LAB_SECTIONS[5], markdown))));
        DemoCourseRows.insertContent(ctx, key, "draft", draftId, courseId, "DRAFT", 0, COURSE_NAMES[6], updatedIntro,
                categoryId, tagIds, chapters, List.of(), Map.of(), created);
        Instant submitted1 = ctx.next();
        DemoCourseRows.insertContent(ctx, key, "p1", c1, courseId, "PUBLISHED", 3, COURSE_NAMES[6], COURSE_INTROS[6],
                categoryId, tagIds, chapters, List.of(), Map.of(), submitted1);
        Instant decided1 = ctx.next();
        UUID r1 = ctx.id("review-request:course6:r1");
        UUID snapshot1 = ctx.id("snapshot:course6:first");
        DemoCourseRows.insertReviewRequest(ctx, r1, courseId, "FIRST_PUBLISH", "APPROVED", 3, "field0", "TEACHER",
                "dean", "ADMIN", DEFAULT_REVIEW_NOTE, false, null, submitted1, decided1, c1, c1, snapshot1, null);
        DemoCourseRows.insertSnapshot(ctx, snapshot1, courseId, "FIRST_PUBLISH", c1, true, r1, decided1);
        Instant submitted2 = ctx.next();
        DemoCourseRows.insertContent(ctx, key, "p2", c2, courseId, "PUBLISHED", 4, COURSE_NAMES[6], updatedIntro,
                categoryId, tagIds, chapters, List.of(), Map.of(), submitted2);
        Instant decided2 = ctx.next();
        UUID r2 = ctx.id("review-request:course6:r2");
        DemoCourseRows.insertReviewRequest(ctx, r2, courseId, "UPDATE_PUBLISH", "APPROVED", 4, "field0", "TEACHER",
                "dean", "ADMIN", "加入路口等待时间，便于比较直线距离与实际通行成本。", false, null,
                submitted2, decided2, c2, c2, null, snapshot1);
        String digest = DemoCourseRows.freezeDigest(ctx.jdbc, c2);
        DemoCourseRows.insertPublication(ctx, c2, courseId, c1, 1, digest, decided2);
        DemoCourseRows.insertCourseSearchOutbox(ctx, courseId, c2, 1, digest, c1, decided2);
        Instant offlineSubmitted = ctx.next();
        UUID r3 = ctx.id("review-request:course6:r3");
        DemoCourseRows.insertReviewRequest(ctx, r3, courseId, "OFFLINE", "OPEN", 4,
                "field0", "TEACHER", null, null, "新学期校门位置调整，申请暂停使用旧底图。", false, null,
                offlineSubmitted, null, null, null, null, snapshot1);
        notifyReviewSubmitted(ctx, r3, offlineSubmitted);
        if (courseNew) {
            DemoCourseRows.updateCourseActivity(ctx, courseId, c1, 1L, "PENDING_PUBLICATION", decided1, decided2);
        }
    }

    private static void seedNoise(DemoContext ctx) {
        String key = "course7";
        UUID courseId = ctx.id("course:" + key);
        Instant created = ctx.next();
        UUID draftId = ctx.id("course-content:" + key + ":draft");
        UUID chapterId = ctx.id(key + ":chapter:0");
        UUID sectionId = ctx.id(key + ":section:0:0");
        ctx.courses.put(key, new DemoContext.CourseRef(courseId, draftId, Map.of("draft", draftId),
                List.of(new DemoContext.ChapterRef(chapterId, List.of(sectionId))), Map.of()));
        boolean courseNew = DemoCourseRows.insertCourse(ctx, courseId, COURSE_NAMES[7], created, 3, 3L, null, null, 0L,
                "NOT_PUBLISHED", null);
        UUID categoryId = ctx.id("category:" + key);
        List<UUID> tagIds = DemoCourseRows.insertDirectories(ctx, key, courseId, COURSE_CATEGORIES[7], COURSE_TAGS[7],
                false, created);
        Instant collaborate = ctx.next();
        DemoCourseRows.insertProgramMaintainers(ctx, key, courseId, created, collaborate, true);
        List<DemoCourseRows.ChapterData> chapters = List.of(new DemoCourseRows.ChapterData(LAB_CHAPTERS[6],
                List.of(new DemoCourseRows.SectionData(LAB_SECTIONS[6], DemoCourseRows.readMarkdownUnchecked(LAB_MARKDOWN[6])))));
        DemoCourseRows.insertContent(ctx, key, "draft", draftId, courseId, "DRAFT", 0, COURSE_NAMES[7], COURSE_INTROS[7],
                categoryId, tagIds, chapters, List.of(), Map.of(), created);
        if (courseNew) {
            DemoCourseRows.updateCourseActivity(ctx, courseId, null, 0L, "NOT_PUBLISHED", null, created);
        }
    }

    private static void seedHandoff(DemoContext ctx) {
        String key = "handoff";
        UUID courseId = ctx.id("course:" + key);
        Instant created = ctx.next();
        UUID draftId = ctx.id("course-content:" + key + ":draft");
        UUID contentId = ctx.id("course-content:" + key + ":p1");
        UUID chapterId = ctx.id(key + ":chapter:0");
        UUID sectionId = ctx.id(key + ":section:0:0");
        ctx.courses.put(key, new DemoContext.CourseRef(courseId, draftId,
                Map.of("draft", draftId, "c1", contentId),
                List.of(new DemoContext.ChapterRef(chapterId, List.of(sectionId))), Map.of()));
        boolean courseNew = DemoCourseRows.insertCourse(ctx, courseId, "河口潮位读数实习", created, 2, 2L, null, null, 0L,
                "NOT_PUBLISHED", null);
        ctx.next();
        DemoCourseRows.insertMaintainerEvent(ctx, courseId, "field0", "ADDED", "field0", "TEACHER", created);
        List<DemoCourseRows.ChapterData> chapters = List.of(new DemoCourseRows.ChapterData("水尺观测",
                List.of(new DemoCourseRows.SectionData("寻找基准面", DemoCourseRows.readMarkdownUnchecked("handoff-section-0.md")))));
        DemoCourseRows.insertContent(ctx, key, "draft", draftId, courseId, "DRAFT", 0, "河口潮位读数实习",
                "观察同一根水尺在涨潮和落潮时的刻度，绘制潮位随时间的变化。", null, List.of(), chapters,
                List.of(), Map.of(), created);
        Instant submitted = ctx.next();
        DemoCourseRows.insertContent(ctx, key, "p1", contentId, courseId, "PUBLISHED", 2, "河口潮位读数实习",
                "观察同一根水尺在涨潮和落潮时的刻度，绘制潮位随时间的变化。", null, List.of(), chapters,
                List.of(), Map.of(), submitted);
        Instant removedAt = ctx.next();
        ctx.insert("""
                INSERT INTO public.course_maintainer_event (
                    id, course_id, account_id, change_type, actor_id, actor_role, occurred_at
                ) VALUES (?, ?, ?, 'ADMIN_REVOKED', ?, 'ADMIN', ?)
                ON CONFLICT DO NOTHING
                """, ctx.id("maintainer-event:" + key + ":remove-field0"), courseId,
                ctx.account("field0").id(), ctx.account("dean").id(), DemoContext.ts(removedAt));
        String requirement = "补全水尺零点示意图，复核实习期间的潮汐安全窗口。";
        Instant rejectedAt = ctx.next();
        UUID requestId = ctx.id("review-request:handoff:r1");
        DemoCourseRows.insertReviewRequest(ctx, requestId, courseId, "FIRST_PUBLISH", "REJECTED", 2, "field0", "TEACHER",
                "dean", "ADMIN", requirement, true, requirement, submitted, rejectedAt, contentId, null, null, null);
        UUID itemId = ctx.id("maintenance-item:" + key);
        Instant assignAt = ctx.next();
        DemoCourseRows.insertMaintenanceItem(ctx, itemId, courseId, requestId, requirement, "ASSIGNED", "OPEN", "guest",
                2, null, null, assignAt, null, rejectedAt);
        DemoCourseRows.insertMaintenanceEvent(ctx, itemId, 1, "CREATED", "ACCOUNT", "dean", null, null, null, null,
                requirement, null, null, rejectedAt);
        ctx.notify("COURSE_MAINTENANCE_ITEM", itemId, "history:1", "COURSE_ADMIN_FALLBACK", rejectedAt,
                ctx.activeAdministratorIds(), null);
        DemoCourseRows.insertMaintenanceEvent(ctx, itemId, 2, "ADMIN_ASSIGNED", "ACCOUNT", "dean", null, "guest", null,
                "guest", null, null, null, assignAt);
        ctx.notify("COURSE_MAINTENANCE_ITEM", itemId, "history:2", "COURSE_ASSIGNED", assignAt,
                List.of(ctx.account("guest").id()), null);
        ctx.insert("""
                INSERT INTO public.course_maintainer (
                    id, course_id, account_id, granted_by, granted_at
                ) VALUES (?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """, ctx.id(key + ":maintainer:guest"), courseId, ctx.account("guest").id(),
                ctx.account("dean").id(), DemoContext.ts(assignAt));
        DemoCourseRows.insertMaintainerEvent(ctx, courseId, "guest", "ADMIN_ASSIGNED", "dean", "ADMIN", assignAt);
        DemoCourseRows.insertReceipt(ctx, itemId, key, 2, "dean", "ASSIGN_FALLBACK", 1, ctx.account("guest").id(), null,
                null, null, assignAt);
        if (courseNew) {
            DemoCourseRows.updateCourseActivity(ctx, courseId, null, 0L, "NOT_PUBLISHED", null, assignAt);
        }
    }

    private static void windMaintenance(DemoContext ctx, String key, UUID courseId, UUID r1,
            String rejectReason, Instant rejected1) {
        UUID itemId = ctx.id("maintenance-item:" + key);
        Instant t2 = ctx.next();
        Instant t3 = ctx.next();
        Instant t4 = ctx.next();
        Instant t5 = ctx.next();
        Instant t6 = ctx.next();
        Instant t7 = ctx.next();
        Instant t8 = ctx.next();
        String progress = "已复核风向定义，正在补充课堂练习。";
        String conclusion = "已补充飘带向东对应西风的自检例题。";
        DemoCourseRows.insertMaintenanceItem(ctx, itemId, courseId, r1, rejectReason, null, "CLOSED", null, 8, progress,
                conclusion, t8, t8, rejected1);
        DemoCourseRows.contextInsertTransfers(ctx, itemId, key, t3, t4, t5, t6);
        ctx.notify("COURSE_MAINTENANCE_ITEM", itemId, "history:1", "COURSE_POOL_AVAILABLE", rejected1,
                ctx.includingAdministrators("field0", "field1", "field2"), null);
        UUID transferA = ctx.id("maintenance-transfer:" + key + ":a");
        DemoCourseRows.insertMaintenanceEvent(ctx, itemId, 1, "CREATED", "ACCOUNT", "dean", null, null, null, null,
                rejectReason, null, null, rejected1);
        DemoCourseRows.insertMaintenanceEvent(ctx, itemId, 2, "CLAIMED", "ACCOUNT", "field0", null, "field0", null, null,
                null, null, null, t2);
        ctx.notify("COURSE_MAINTENANCE_ITEM", itemId, "history:2", "COURSE_CLAIMED", t2,
                ctx.includingAdministrators("field0"), null);
        DemoCourseRows.insertMaintenanceEvent(ctx, itemId, 3, "TRANSFER_REQUESTED", "ACCOUNT", "field0", "field0", "field0",
                transferA, "field1", null, null, null, t3);
        ctx.notify("COURSE_MAINTENANCE_ITEM", itemId, "history:3", "COURSE_TRANSFER_REQUESTED", t3,
                List.of(ctx.account("field1").id()), transferA);
        DemoCourseRows.insertMaintenanceEvent(ctx, itemId, 4, "TRANSFER_REJECTED", "ACCOUNT", "field1", "field0", "field0",
                transferA, "field1", null, null, null, t4);
        ctx.notify("COURSE_MAINTENANCE_ITEM", itemId, "history:4", "COURSE_TRANSFER_RESOLVED", t4,
                ctx.includingAdministrators("field0", "field1"), null);
        UUID transferB = ctx.id("maintenance-transfer:" + key + ":b");
        DemoCourseRows.insertMaintenanceEvent(ctx, itemId, 5, "TRANSFER_REQUESTED", "ACCOUNT", "field0", "field0", "field0",
                transferB, "field2", null, null, null, t5);
        ctx.notify("COURSE_MAINTENANCE_ITEM", itemId, "history:5", "COURSE_TRANSFER_REQUESTED", t5,
                List.of(ctx.account("field2").id()), transferB);
        DemoCourseRows.insertMaintenanceEvent(ctx, itemId, 6, "TRANSFER_ACCEPTED", "ACCOUNT", "field2", "field0", "field2",
                transferB, "field2", null, null, null, t6);
        ctx.notify("COURSE_MAINTENANCE_ITEM", itemId, "history:6", "COURSE_TRANSFER_RESOLVED", t6,
                ctx.includingAdministrators("field0", "field2"), null);
        DemoCourseRows.insertMaintenanceEvent(ctx, itemId, 7, "PROGRESS_UPDATED", "ACCOUNT", "field2", "field2", "field2",
                null, null, null, progress, null, t7);
        ctx.notify("COURSE_MAINTENANCE_ITEM", itemId, "history:7", "COURSE_PROGRESS_UPDATED", t7,
                ctx.includingAdministrators("field2"), null);
        DemoCourseRows.insertMaintenanceEvent(ctx, itemId, 8, "COMPLETED", "ACCOUNT", "field2", "field2", null, null, null,
                null, null, conclusion, t8);
        ctx.notify("COURSE_MAINTENANCE_ITEM", itemId, "history:8", "COURSE_COMPLETED", t8,
                ctx.includingAdministrators("field2"), null);
        DemoCourseRows.insertReceipt(ctx, itemId, key, 2, "field0", "CLAIM", 1, null, null, null, null, t2);
        DemoCourseRows.insertReceipt(ctx, itemId, key, 3, "field0", "REQUEST_TRANSFER", 2, ctx.account("field1").id(),
                null, null, null, t3);
        DemoCourseRows.insertReceipt(ctx, itemId, key, 4, "field1", "REJECT_TRANSFER", 3, null, transferA, null, null, t4);
        DemoCourseRows.insertReceipt(ctx, itemId, key, 5, "field0", "REQUEST_TRANSFER", 4, ctx.account("field2").id(),
                null, null, null, t5);
        DemoCourseRows.insertReceipt(ctx, itemId, key, 6, "field2", "ACCEPT_TRANSFER", 5, null, transferB, null, null, t6);
        DemoCourseRows.insertReceipt(ctx, itemId, key, 7, "field2", "UPDATE_PROGRESS", 6, null, null, progress, null, t7);
        DemoCourseRows.insertReceipt(ctx, itemId, key, 8, "field2", "COMPLETE", 7, null, null, null, conclusion, t8);
    }

    private static void notifyReviewSubmitted(DemoContext ctx, UUID requestId, Instant submittedAt) {
        ctx.notify("COURSE_REVIEW_REQUEST", requestId, "submitted", "COURSE_REVIEW_SUBMITTED", submittedAt,
                ctx.activeAdministratorIds(), null);
    }
}
