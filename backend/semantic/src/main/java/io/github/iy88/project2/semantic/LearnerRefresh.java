package io.github.iy88.project2.semantic;

import io.github.iy88.project2.contracts.semantic.SemanticAccountPort;
import io.github.iy88.project2.contracts.semantic.SemanticLearningPort;
import io.github.iy88.project2.contracts.semantic.SemanticLearningPort.LearnerScanRef;
import io.github.iy88.project2.contracts.semantic.SemanticSourcePort;
import io.github.iy88.project2.semantic.async.PageResult;
import io.github.iy88.project2.semantic.async.PreparedPage;
import io.github.iy88.project2.semantic.async.SemanticDirty;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

@Service
record LearnerRefresh(SemanticLearningPort learning, SemanticAccountPort accounts, SemanticSourcePort source,
        ProfileStore profiles, SemanticDirty dirty, SemanticSettings settings, JsonMapper json) {
    record Scan(LearnerScanRef learners, UUID upperProfile, UUID afterLearner, UUID afterProfile,
            boolean learnersDone, boolean profilesDone) { }

    PreparedPage prepare(String gen, long revision, UUID batch, String checkpoint) {
        if (!gen.equals(source.currentGeneration())) {
            return PageResult::complete;
        }
        if (checkpoint == null) {
            var scan = new Scan(learning.openSectionLearnerScan(), profiles.upper(), null, null, false, false);
            return () -> PageResult.next(json.writeValueAsString(scan));
        }
        Scan scan = json.readValue(checkpoint, Scan.class);
        var page = scan.learnersDone() ? null : learning.readSectionLearnerAccounts(
                scan.learners(), scan.afterLearner(), settings.scanSize);
        var existing = scan.profilesDone() ? List.<UUID>of()
                : profiles.page(scan.upperProfile(), scan.afterProfile(), settings.scanSize);
        var ids = new java.util.TreeSet<>(existing);
        if (page != null) {
            ids.addAll(page.accountIds());
        }
        var next = new Scan(scan.learners(), scan.upperProfile(), page == null ? null : page.nextAfterAccountId(),
                existing.isEmpty() ? null : existing.getLast(), page == null || page.complete(),
                existing.size() < settings.scanSize);
        return () -> {
            if (!gen.equals(source.currentGeneration())) {
                return PageResult.complete();
            }
            var eligible = accounts.eligibleAccounts(ids);
            for (var account : ids) {
                if (eligible.contains(account)) {
                    dirty.dispatchLearner(gen, revision, account, batch);
                } else {
                    profiles.clear(account);
                }
            }
            return next.learnersDone() && next.profilesDone() ? PageResult.complete()
                    : PageResult.next(json.writeValueAsString(next));
        };
    }
}
