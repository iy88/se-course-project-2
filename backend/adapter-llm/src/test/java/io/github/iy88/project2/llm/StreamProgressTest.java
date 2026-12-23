package io.github.iy88.project2.llm;

import io.reactivex.processors.PublishProcessor;
import io.reactivex.schedulers.TestScheduler;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class StreamProgressTest {
    @Test
    void continuousDeltasKeepStreamAliveAcrossOriginalDeadlineAndStopTimersAfterCompletion() {
        var scheduler = new TestScheduler();
        var progress = new StreamProgress(scheduler, 120000, 90000);
        var frames = PublishProcessor.<String>create();
        var observer = progress.watch(frames).doOnNext(delta -> progress.advanced()).test();
        for (int i = 0; i < 20; i++) {
            scheduler.advanceTimeBy(70, TimeUnit.SECONDS);
            frames.onNext(i < 15 ? "thinking" : "content");
        }
        frames.onComplete();
        scheduler.advanceTimeBy(1, TimeUnit.HOURS);
        observer.assertValueCount(20).assertNoErrors().assertComplete();
    }

    @Test
    void emptyFramesDoNotExtendTimeToFirstDelta() {
        var scheduler = new TestScheduler();
        var progress = new StreamProgress(scheduler, 120000, 90000);
        var frames = PublishProcessor.<String>create();
        var observer = progress.watch(frames).test();
        scheduler.advanceTimeBy(100, TimeUnit.SECONDS);
        frames.onNext("metadata");
        observer.assertNotTerminated();
        scheduler.advanceTimeBy(20, TimeUnit.SECONDS);
        observer.assertErrorMessage("GENERATION_FIRST_RESPONSE_TIMEOUT");
        org.junit.jupiter.api.Assertions.assertFalse(frames.hasSubscribers());
    }

    @Test
    void stalledStreamIsCancelledEvenWhenMetadataKeepsArriving() {
        var scheduler = new TestScheduler();
        var progress = new StreamProgress(scheduler, 120000, 90000);
        var frames = PublishProcessor.<String>create();
        var observer = progress.watch(frames).test();
        scheduler.advanceTimeBy(100, TimeUnit.SECONDS);
        progress.advanced();
        scheduler.advanceTimeBy(80, TimeUnit.SECONDS);
        frames.onNext("keepalive");
        observer.assertNotTerminated();
        scheduler.advanceTimeBy(10, TimeUnit.SECONDS);
        observer.assertErrorMessage("GENERATION_IDLE_TIMEOUT");
        org.junit.jupiter.api.Assertions.assertFalse(frames.hasSubscribers());
    }
}
