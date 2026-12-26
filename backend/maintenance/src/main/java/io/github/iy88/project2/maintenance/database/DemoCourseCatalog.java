package io.github.iy88.project2.maintenance.database;

import io.github.iy88.project2.course.PracticeViews.Item;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/** Author-written text lives in the catalog. Never package or upload the source slides. */
final class DemoCourseCatalog {
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final List<String> KEYS = List.of("probability", "stochastic", "vision", "learning",
            "software", "automata", "j2ee", "cpp");
    private static final List<String> GROUPS = List.of("math", "vision", "computing", "enterprise", "programming");

    private DemoCourseCatalog() { }

    record Course(String key, String category, String name, String intro, List<String> tags,
            List<Chapter> chapters, List<Item> questions, Handout handout) {
        String fileName() {
            return key + "-reader.docx";
        }
    }

    record Chapter(String title, List<Section> sections) { }

    record Section(String title, String file, List<Item> questions) { }

    record Handout(String title, List<Part> parts) { }

    record Part(String title, String text) { }

    record Entry(Course course, List<DemoCourseRows.ChapterData> chapters, Supplement supplement) { }

    record Supplement(String key, int chapter, int section, Handout handout) {
        String fileName() {
            return key + "-case.docx";
        }
    }

    static Map<String, Entry> read() throws IOException {
        Map<String, Entry> entries = new LinkedHashMap<>();
        List<Supplement> cases = List.of(JSON.readValue(resource("cases.json"), Supplement[].class));
        for (String group : GROUPS) {
            Course[] courses = JSON.readValue(resource(group + "/catalog.json"), Course[].class);
            for (Course course : courses) {
                var example = cases.stream().filter(item -> item.key.equals(course.key)).findFirst().orElseThrow();
                var chapters = chapters(group, course);
                chapters.get(example.chapter).sections().get(example.section);
                if (entries.put(course.key, new Entry(course, chapters, example)) != null) {
                    throw new IOException("Duplicate course: " + course.key);
                }
            }
        }
        if (entries.size() != KEYS.size() || !entries.keySet().containsAll(KEYS)) {
            throw new IOException("Incomplete course catalog");
        }
        return Map.copyOf(entries);
    }

    private static List<DemoCourseRows.ChapterData> chapters(String group, Course course) throws IOException {
        if (course.chapters.size() < 5 || course.questions.size() < 5 || course.tags.isEmpty()) {
            throw new IOException("Incomplete course: " + course.key);
        }
        var chapters = new ArrayList<DemoCourseRows.ChapterData>();
        for (Chapter chapter : course.chapters) {
            if (chapter.sections.size() < 4 || chapter.sections.stream().noneMatch(DemoCourseCatalog::hasPractice)) {
                throw new IOException("Incomplete chapter: " + chapter.title);
            }
            var sections = new ArrayList<DemoCourseRows.SectionData>();
            for (Section section : chapter.sections) {
                if (!section.file.matches("[a-z][a-z0-9]*-[0-9]+\\.md")) {
                    throw new IOException("Invalid section resource");
                }
                String body = resource(group + "/" + section.file).strip();
                if (body.codePoints().filter(c -> Character.UnicodeScript.of(c)
                        == Character.UnicodeScript.HAN).count() < 850) {
                    throw new IOException("Short section: " + section.title);
                }
                sections.add(new DemoCourseRows.SectionData(section.title, body));
            }
            chapters.add(new DemoCourseRows.ChapterData(chapter.title, List.copyOf(sections)));
        }
        return List.copyOf(chapters);
    }

    private static boolean hasPractice(Section section) {
        return section.questions != null && !section.questions.isEmpty();
    }

    private static String resource(String path) throws IOException {
        try (InputStream stream = DemoCourseCatalog.class.getResourceAsStream("/demo/academy/" + path)) {
            if (stream == null) {
                throw new IOException("Missing course resource: " + path);
            }
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
