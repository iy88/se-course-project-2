package io.github.iy88.project2.maintenance.database;

import io.github.iy88.project2.contracts.semantic.SemanticEventOutbox;
import io.github.iy88.project2.course.PracticeViews.Item;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Fixture attempts refer to the actual frozen papers queued for publication, never to editable drafts. */
final class DemoPracticeSeed {
    private final DemoContext ctx;
    private final SemanticEventOutbox events;
    private final UUID student;

    private DemoPracticeSeed(DemoContext ctx, SemanticEventOutbox events) {
        this.ctx = ctx;
        this.events = events;
        student = ctx.account("student").id();
    }

    static void seed(DemoContext ctx, SemanticEventOutbox events) {
        var demo = new DemoPracticeSeed(ctx, events);
        for (String key : List.of("probability", "vision", "software")) {
            demo.favorite(ctx.courses.get(key).courseId(), key);
            demo.practice(key, true);
            demo.practice(key, false);
        }
    }

    private void favorite(UUID course, String key) {
        ctx.insert("""
                INSERT INTO public.course_favorite (id, account_id, course_id, saved_at) VALUES (?, ?, ?, ?)
                """, ctx.id("saved-course:" + key), student, course, DemoContext.ts(ctx.next()));
    }

    private void practice(String key, boolean courseLevel) {
        var ref = ctx.courses.get(key);
        UUID content = ref.contentIds().get("c0");
        var entry = ctx.catalog.get(key);
        var supplement = entry.supplement();
        int chapter = supplement.chapter();
        int section = supplement.section();
        UUID sectionId = courseLevel ? null : ref.chapters().get(chapter).sectionIds().get(section);
        var source = entry.course().chapters().get(chapter).sections().get(section);
        List<Item> items = courseLevel ? entry.course().questions() : source.questions();
        UUID version = ctx.jdbc.queryForObject("""
                SELECT id FROM public.course_practice
                WHERE content_id = ? AND section_id IS NOT DISTINCT FROM ?::uuid
                """, UUID.class, content, sectionId);
        ctx.insert("""
                INSERT INTO public.practice_favorite (id, account_id, course_id, section_id, saved_at)
                VALUES (?, ?, ?, ?, ?)
                """, ctx.id("saved-paper:" + version), student, ref.courseId(), sectionId, DemoContext.ts(ctx.next()));
        UUID attempt = ctx.id("attempt:" + version);
        var selected = new ArrayList<>(items.stream().map(Item::answer).toList());
        int index = courseLevel ? 1 : 0;
        Item missed = items.get(index);
        selected.set(index, (missed.answer() + 1) % missed.options().size());
        var submitted = ctx.next();
        ctx.insert("""
                INSERT INTO public.practice_attempt (id, account_id, version_id, selections, correct_count, submitted_at)
                VALUES (?, ?, ?, ?::jsonb, ?, ?)
                """, attempt, student, version, DemoCourseCatalog.JSON.writeValueAsString(selected),
                items.size() - 1, DemoContext.ts(submitted));
        UUID event = ctx.id("practice-event:" + version);
        ctx.insert("""
                INSERT INTO public.learning_visit (event_id, account_id, course_id, content_id, section_id,
                    visit_id, actor_role, counts_as_student, occurred_at, practice_title)
                VALUES (?, ?, ?, ?, ?, ?, 'STUDENT', true, ?, ?)
                """, event, student, ref.courseId(), content, sectionId, attempt, DemoContext.ts(submitted),
                courseLevel ? "课程作业" : source.title());
        if (sectionId != null) {
            events.learningConfirmed(student, event.toString(), submitted);
        }
        ctx.insert("""
                INSERT INTO public.practice_mistake (id, account_id, version_id, attempt_id, question_index,
                    snapshot, selection, added_at)
                VALUES (?, ?, ?, ?, ?, ?::jsonb, ?, ?)
                """, ctx.id("mistake:" + version), student, version, attempt, index,
                DemoCourseCatalog.JSON.writeValueAsString(missed), selected.get(index), DemoContext.ts(ctx.next()));
    }
}
