package edu.project2.rag;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
final class RagController {
    private static final Logger LOG = LoggerFactory.getLogger(RagController.class);
    private static final int MAX_PROMPT_LENGTH = 1200;
    private final RagService rag;
    private final CorpusIndex corpus;
    private final RagApplication.Settings settings;

    RagController(RagService rag, CorpusIndex corpus, RagApplication.Settings settings) {
        this.rag = rag;
        this.corpus = corpus;
        this.settings = settings;
    }

    @GetMapping("/api/config")
    Map<String, Object> config() {
        return Map.of("mode", settings.mode(), "chatModel", settings.chatModel(),
                "embeddingModel", settings.embeddingModel(), "rerankModel", settings.rerankModel(),
                "chunks", corpus.chunkCount(), "recallLimit", CorpusIndex.RECALL_LIMIT,
                "contextLimit", RagService.CONTEXT_LIMIT);
    }

    @PostMapping("/api/recall")
    Map<String, Object> recall(@RequestBody PromptRequest request) {
        String question = request.prompt() == null ? "" : request.prompt().strip();
        if (question.isEmpty() || question.length() > MAX_PROMPT_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请输入 1–1200 字的问题。");
        }
        if (!corpus.isReady()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "语料索引正在初始化。");
        }
        long start = System.nanoTime();
        var result = rag.recall(question);
        return Map.of("hits", result.hits(), "embeddingMs", milliseconds(result.embeddingNanos()),
                "retrievalMs", milliseconds(result.searchNanos()), "recallMs", milliseconds(System.nanoTime() - start));
    }

    @PostMapping(value = "/api/ask", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    ResponseEntity<SseEmitter> ask(@RequestBody PromptRequest request) {
        String question = request.prompt() == null ? "" : request.prompt().strip();
        if (question.isEmpty() || question.length() > MAX_PROMPT_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请输入 1–1200 字的问题。");
        }
        if (!corpus.isReady()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "语料索引正在初始化。");
        }

        SseEmitter emitter = new SseEmitter(120_000L);
        Thread worker = Thread.ofVirtual().name("rag-answer").unstarted(() -> run(question, emitter));
        emitter.onCompletion(worker::interrupt);
        emitter.onError(error -> worker.interrupt());
        emitter.onTimeout(() -> {
            worker.interrupt();
            emitter.complete();
        });
        worker.start();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Accel-Buffering", "no").body(emitter);
    }

    private void run(String question, SseEmitter emitter) {
        long requestStart = System.nanoTime();
        String stage = "召回";
        try {
            send(emitter, "stage", Map.of("name", "recall"));
            long recallStart = System.nanoTime();
            var recalled = rag.recall(question);
            long recallNanos = System.nanoTime() - recallStart;
            send(emitter, "recall", recalled.hits());

            stage = "重排";
            long rerankStart = System.nanoTime();
            var ranked = rag.rerank(question, recalled.hits());
            long rerankNanos = System.nanoTime() - rerankStart;
            send(emitter, "rerank", ranked);
            long contextStart = System.nanoTime();
            var prompt = rag.prompt(question, ranked);
            long contextNanos = System.nanoTime() - contextStart;
            send(emitter, "context", prompt.trace());

            stage = "生成";
            long generationStart = System.nanoTime();
            var firstDeltaNanos = new AtomicLong();
            rag.answer(prompt, thinking -> send(emitter, "thinking", Map.of("text", thinking)), text -> {
                firstDeltaNanos.compareAndSet(0, System.nanoTime() - generationStart);
                send(emitter, "delta", Map.of("text", text));
            });
            long end = System.nanoTime();
            var timings = new Timings(milliseconds(recalled.embeddingNanos()), milliseconds(recalled.searchNanos()),
                    milliseconds(recallNanos), milliseconds(rerankNanos), milliseconds(contextNanos),
                    milliseconds(firstDeltaNanos.get()), milliseconds(end - generationStart),
                    milliseconds(end - requestStart));
            send(emitter, "done", Map.of("status", "completed", "timingsMs", timings));
            emitter.complete();
        }
        catch (UncheckedIOException e) {
            emitter.completeWithError(e.getCause());
        }
        catch (RuntimeException e) {
            if (!Thread.currentThread().isInterrupted()) {
                LOG.warn("RAG {}失败，异常类型 {}", stage, e.getClass().getSimpleName());
                try {
                    send(emitter, "error", Map.of("message", stage + "失败，请检查后端配置、数据库连接或百炼服务状态。"));
                    emitter.complete();
                }
                catch (UncheckedIOException disconnect) {
                    emitter.completeWithError(disconnect.getCause());
                }
            }
        }
    }

    private static double milliseconds(long nanoseconds) {
        return nanoseconds / 1_000_000.0;
    }

    private static void send(SseEmitter emitter, String name, Object data) {
        try {
            emitter.send(SseEmitter.event().name(name).data(data, MediaType.APPLICATION_JSON));
        }
        catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    record PromptRequest(String prompt) {}

    record Timings(double embedding, double elasticsearch, double recall, double rerank, double context,
            double generationFirstDelta, double generation, double serverTotal) {}
}
