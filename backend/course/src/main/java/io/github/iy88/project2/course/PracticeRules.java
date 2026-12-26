package io.github.iy88.project2.course;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.iy88.project2.course.PracticeViews.Item;
import java.util.List;
import java.util.Objects;
import java.util.stream.IntStream;

final class PracticeRules {
    private static final ObjectMapper JSON = new ObjectMapper();

    private PracticeRules() { }

    static String encode(Object input) {
        try {
            return JSON.writeValueAsString(input);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Cannot encode practice", failure);
        }
    }

    static Item item(String snapshot) {
        return read(snapshot, new TypeReference<>() { });
    }

    static List<Item> items(PracticeEntity version) {
        return read(version.questions, new TypeReference<>() { });
    }

    static List<Integer> selections(PracticeAttemptEntity attempt) {
        return read(attempt.selections, new TypeReference<>() { });
    }

    private static <T> T read(String json, TypeReference<T> type) {
        try {
            return JSON.readValue(json, type);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Cannot read stored practice", failure);
        }
    }

    static List<Item> validate(List<Item> questions) {
        if (questions == null || questions.size() > 40) {
            throw invalid();
        }
        var items = questions.stream().map(PracticeRules::validateItem).toList();
        if (items.stream().mapToInt(item -> item.stem().length()
                + item.options().stream().mapToInt(String::length).sum()).sum() > 16000) {
            throw CourseFailure.invalidInput("PRACTICE_TOO_LONG", "题干和选项总长度不能超过 16000 个字符。");
        }
        return items;
    }

    private static Item validateItem(Item item) {
        if (item == null || !List.of("SINGLE", "BOOLEAN").contains(Objects.toString(item.kind(), ""))
                || item.options() == null || item.options().size() < 2 || item.options().size() > 6) {
            throw invalid();
        }
        var options = item.options().stream().map(value -> text(value, 500)).toList();
        if (options.stream().distinct().count() != options.size()
                || "BOOLEAN".equals(item.kind()) && !options.equals(List.of("正确", "错误"))
                || !inRange(item.answer(), options.size())) {
            throw invalid();
        }
        return new Item(item.kind(), text(item.stem(), 2000), options, item.answer());
    }

    private static String text(String value, int limit) {
        if (value == null || value.isBlank() || value.length() > limit || value.indexOf(0) >= 0) {
            throw invalid();
        }
        return value.strip();
    }

    private static CourseFailure invalid() {
        return CourseFailure.invalidInput("INVALID_PRACTICE", "请检查题干、选项和标准答案。");
    }

    private static boolean inRange(Integer index, int size) {
        return index != null && index >= 0 && index < size;
    }

    static int grade(List<Item> items, List<Integer> selections) {
        if (selections == null || selections.size() != items.size()
                || IntStream.range(0, items.size()).anyMatch(i ->
                        !inRange(selections.get(i), items.get(i).options().size()))) {
            throw CourseFailure.invalidInput("INVALID_SELECTIONS", "请为每道题选择一个有效选项。");
        }
        return (int) IntStream.range(0, items.size())
                .filter(i -> items.get(i).answer().equals(selections.get(i))).count();
    }

    static String context(List<Item> items, Integer index) {
        if (index != null && !inRange(index, items.size())) {
            throw CourseFailure.invalidInput("INVALID_QUESTION", "题号不存在。");
        }
        var text = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (index != null && index != i) {
                continue;
            }
            var item = items.get(i);
            text.append("第").append(i + 1).append("题 ").append(item.stem()).append('\n');
            for (int option = 0; option < item.options().size(); option++) {
                text.append((char) ('A' + option)).append(". ").append(item.options().get(option)).append('\n');
            }
        }
        return text.toString();
    }
}
