package io.github.iy88.project2.maintenance.database;

import io.github.iy88.project2.course.CourseReviewService;
import io.github.iy88.project2.course.CourseSupport.Actor;
import io.github.iy88.project2.course.PracticeViews.Edit;
import io.github.iy88.project2.maintenance.database.DemoCourseCatalog.Entry;
import io.github.iy88.project2.maintenance.database.DemoCourseRows.BindingSpec;
import io.github.iy88.project2.maintenance.database.DemoCourseRows.ChapterData;
import io.github.iy88.project2.maintenance.database.DemoCourseRows.ReferenceSpec;
import io.github.iy88.project2.maintenance.database.DemoCourseRows.SectionData;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class DemoCourseSeed {
    private static final long INITIAL_REVISION = 7;
    private final DemoContext ctx;
    private final DemoSeedRuntime runtime;
    private final Actor teacher;
    private final Actor admin;

    private DemoCourseSeed(DemoContext ctx, DemoSeedRuntime runtime) {
        this.ctx = ctx;
        this.runtime = runtime;
        teacher = new Actor(ctx.account("field0").id(), "TEACHER", false);
        admin = new Actor(ctx.account("dean").id(), "ADMIN", true);
    }

    static void seed(DemoContext ctx, DemoSeedRuntime runtime) {
        var seed = new DemoCourseSeed(ctx, runtime);
        for (String key : DemoCourseCatalog.KEYS) {
            seed.publish(ctx.catalog.get(key));
        }
        seed.seminar();
        DemoCourseHistory.seedHandoff(ctx);
    }

    private void publish(Entry entry) {
        var course = entry.course();
        String key = course.key();
        UUID id = ctx.id("course:" + key);
        UUID draft = ctx.id("course-content:" + key + ":draft");
        var created = ctx.next();
        DemoCourseRows.insertCourse(ctx, id, course.name(), created, INITIAL_REVISION, INITIAL_REVISION, null,
                null, 0L, "NOT_PUBLISHED", null);
        var category = DemoCourseRows.insertCategory(ctx, course.category(), course.category(), created);
        List<UUID> tags = tags(entry);
        DemoCourseRows.insertProgramMaintainers(ctx, key, id, created, ctx.next(), true);
        String type = DemoCourseHistory.prepare(ctx, entry, id, category, tags);
        var content = buildContent(entry);
        DemoCourseRows.insertContent(ctx, key, "draft", draft, id, "DRAFT", 0, course.name(), course.intro(),
                category, tags, content.chapters(), content.bindings(), content.references(), created);
        long revision = editPractices(entry, key, id);
        var request = runtime.reviews().submit(teacher, id, new CourseReviewService.Submission(type, revision,
                "已核对章节、补充讲义和练习答案，请审核。"));
        var approved = runtime.reviews().decide(admin, request.requestId(),
                new CourseReviewService.Decision("APPROVE", revision, null, false, null));
        UUID candidate = approved.publishedContentId();
        if (candidate == null) {
            throw new IllegalStateException("Expected a frozen academy candidate: " + key);
        }
        ctx.courses.put(key, new DemoContext.CourseRef(id, draft, Map.of("draft", draft, "c0", candidate),
                content.chapterRefs(), content.referenceRefs()));
    }

    private List<UUID> tags(Entry entry) {
        List<UUID> result = new ArrayList<>();
        for (String tag : entry.course().tags()) {
            UUID tagId = ctx.id("tag:" + DemoCourseRows.normalize(tag));
            DemoCourseRows.insertDirectoryRow(ctx, "course_tag", tagId, tag, null, true, ctx.next());
            result.add(tagId);
        }
        return List.copyOf(result);
    }

    private long editPractices(Entry entry, String key, UUID id) {
        var service = runtime.practices();
        long revision = service.edit(teacher, id,
                new Edit(INITIAL_REVISION, null, entry.course().questions())).draftRevision();
        var chapters = entry.course().chapters();
        for (int chapter = 0; chapter < chapters.size(); chapter++) {
            var sections = chapters.get(chapter).sections();
            for (int section = 0; section < sections.size(); section++) {
                var questions = sections.get(section).questions();
                if (questions != null && !questions.isEmpty()) {
                    var sectionId = ctx.id(key + ":section:" + chapter + ":" + section);
                    revision = service.edit(teacher, id, new Edit(revision, sectionId, questions)).draftRevision();
                }
            }
        }
        runtime.refreshDraft();
        return revision;
    }

    private void seminar() {
        String key = "seminar";
        var entry = ctx.catalog.get("software");
        String name = "软件工程 · 预约系统案例研讨";
        var created = ctx.next();
        UUID id = ctx.id("course:" + key);
        DemoCourseRows.insertCourse(ctx, id, name, created, INITIAL_REVISION, INITIAL_REVISION,
                null, null, 0L, "NOT_PUBLISHED", null);
        DemoCourseRows.insertProgramMaintainers(ctx, key, id, created, ctx.next(), true);
        DemoCourseRows.insertContent(ctx, key, "draft", ctx.id("course-content:seminar:draft"), id,
                "DRAFT", 0, name, "沿着摄影器材预约的需求、设计和交付过程，讨论版本变化与验收证据。",
                ctx.id("category:" + entry.course().category()), tags(entry), entry.chapters(),
                List.of(), Map.of(), created);
        long revision = editPractices(entry, key, id);
        runtime.reviews().submit(teacher, id,
                new CourseReviewService.Submission("FIRST_PUBLISH", revision, "请复核预约案例与各节练习答案。"));
    }

    private Content buildContent(Entry entry) {
        String key = entry.course().key();
        var content = new Content();
        content.bindings.add(new BindingSpec("COURSE", null, entry.course().fileName()));
        if ("probability".equals(key)) {
            content.bindings.add(new BindingSpec("COURSE", null, "safety.pdf"));
        }
        for (int chapter = 0; chapter < entry.chapters().size(); chapter++) {
            var source = entry.chapters().get(chapter);
            List<SectionData> sections = new ArrayList<>();
            List<UUID> sectionIds = new ArrayList<>();
            for (int section = 0; section < source.sections().size(); section++) {
                String position = chapter + ":" + section;
                UUID sectionId = ctx.id(key + ":section:" + position);
                sectionIds.add(sectionId);
                var body = source.sections().get(section);
                String extra = supplement(entry, sectionId, position, content);
                sections.add(new SectionData(body.title(), body.markdown() + extra));
            }
            content.chapters.add(new ChapterData(source.title(), List.copyOf(sections)));
            content.chapterRefs.add(new DemoContext.ChapterRef(ctx.id(key + ":chapter:" + chapter), sectionIds));
        }
        return content;
    }

    private String supplement(Entry entry, UUID sectionId, String position, Content content) {
        List<ReferenceSpec> references = new ArrayList<>();
        var example = entry.supplement();
        if (position.equals(example.chapter() + ":" + example.section())) {
            references.add(reference(sectionId, example.fileName(), "DOWNLOAD"));
        }
        String note = "probability".equals(entry.course().key()) ? pairedData(sectionId, position, references) : "";
        if (references.isEmpty()) {
            return "";
        }
        content.references.put(position, references);
        var refs = new ArrayList<DemoContext.ReferenceRef>();
        StringBuilder text = new StringBuilder("\n\n### 补充案例\n\n").append(note);
        for (var reference : references) {
            content.bindings.add(new BindingSpec("SECTION", sectionId, reference.materialKey()));
            refs.add(new DemoContext.ReferenceRef(reference.referenceId(), reference.materialKey(), reference.displayMode()));
            text.append("::material{ref=\"").append(reference.referenceId()).append("\"}\n\n");
        }
        content.referenceRefs.put(sectionId, refs);
        return text.toString().stripTrailing();
    }

    private ReferenceSpec reference(UUID section, String file, String mode) {
        return new ReferenceSpec(ctx.id("course-reference:" + section + ":" + file), file, mode);
    }

    private String pairedData(UUID sectionId, String position, List<ReferenceSpec> references) {
        return switch (position) {
            case "0:0" -> {
                references.add(reference(sectionId, "sites.jpg", "IMAGE"));
                references.add(reference(sectionId, "guide.pdf", "PDF"));
                yield "点位与时刻的有序对构成观测结果。图中广场、林下、水岸依次记为 A、B、C。"
                        + "事件“选中水岸”和“选中下午”的交集恰好包含所有下午在 C 点取得的记录。\n\n";
            }
            case "0:1" -> {
                references.add(reference(sectionId, "field.docx", "DOWNLOAD"));
                yield "每次抽到的是一个测量时刻。同一时刻的三个读数应一起进入样本，"
                        + "若把它们当作三次独立抽取，就会夸大独立信息量。\n\n";
            }
            case "3:0" -> {
                references.add(reference(sectionId, "observations.xlsx", "DOWNLOAD"));
                references.add(reference(sectionId, "curve.png", "IMAGE"));
                yield "以六个时刻等概率抽样，广场与林下温差的期望就是六个配对差值的均值。"
                        + "14 时的差为 $36.4-31.6=4.8$ ℃。它只是一个可能取值，不能替代整天的平均效应。\n\n";
            }
            case "4:2" -> {
                references.add(reference(sectionId, "seminar.pptx", "DOWNLOAD"));
                yield "只重复同一个午后的测量，不能保证样本均值收敛到全年均值。"
                        + "先说明抽样时间和目标总体，再讨论样本量。\n\n";
            }
            default -> "";
        };
    }

    private record Content(List<ChapterData> chapters, List<DemoContext.ChapterRef> chapterRefs,
            List<BindingSpec> bindings, Map<String, List<ReferenceSpec>> references,
            Map<UUID, List<DemoContext.ReferenceRef>> referenceRefs) {
        Content() {
            this(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new LinkedHashMap<>(), new LinkedHashMap<>());
        }
    }
}
