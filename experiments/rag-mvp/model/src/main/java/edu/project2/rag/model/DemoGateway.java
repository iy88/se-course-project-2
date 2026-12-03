package edu.project2.rag.model;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

public final class DemoGateway implements ModelGateway {
    private static final Pattern FIRST_SOURCE = Pattern.compile("(?m)^(⟦S1:[0-9a-f]{16}⟧) [^\\r\\n]*\\R");

    @Override
    public List<float[]> embed(List<String> texts, boolean query) {
        return texts.stream().map(text -> {
            var vector = new float[DIMENSIONS];
            for (String token : tokens(text)) {
                vector[Math.floorMod(token.hashCode(), DIMENSIONS)]++;
            }
            return vector;
        }).toList();
    }

    @Override
    public List<RankedIndex> rerank(String query, List<String> documents) {
        var queryTokens = tokens(query);
        return IntStream.range(0, documents.size())
                .mapToObj(index -> {
                    var matches = tokens(documents.get(index));
                    matches.retainAll(queryTokens);
                    return new RankedIndex(index, matches.size() / (double) Math.max(1, queryTokens.size()));
                })
                .sorted(Comparator.comparingDouble(RankedIndex::score).reversed())
                .toList();
    }

    @Override
    public void streamAnswer(String systemPrompt, String userPrompt, List<ImageInput> images,
            Consumer<String> onThinking, Consumer<String> onText) {
        var firstSource = FIRST_SOURCE.matcher(userPrompt);
        if (!firstSource.find()) {
            onText.accept("### 本地演示\n\n没有可用的资料切片。");
            return;
        }
        String firstExcerpt = userPrompt.substring(firstSource.end()).split("\\R\\R", 2)[0];
        for (String part : List.of("### 本地演示\n\n", "检索到的首条资料如下 " + firstSource.group(1) + "。\n\n",
                firstExcerpt, "\n\n**数据来源**：排在首位的本地样例切片。")) {
            if (Thread.currentThread().isInterrupted()) {
                throw new CancellationException();
            }
            onText.accept(part);
            try {
                Thread.sleep(180);
            }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new CancellationException();
            }
        }
    }

    private static Set<String> tokens(String text) {
        int[] letters = text.toLowerCase(Locale.ROOT).codePoints().filter(Character::isLetterOrDigit).toArray();
        Set<String> tokens = new HashSet<>();
        for (int i = 0; i < letters.length; i++) {
            tokens.add(new String(letters, i, Math.min(2, letters.length - i)));
        }
        if (tokens.isEmpty()) {
            tokens.add(text);
        }
        return tokens;
    }

}
