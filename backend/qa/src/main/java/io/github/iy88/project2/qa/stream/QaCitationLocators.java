package io.github.iy88.project2.qa.stream;

import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Validates and deduplicates citation locators while preserving their declared order. */
public final class QaCitationLocators {
    private QaCitationLocators() {
    }

    public static List<QaViews.LocatorView> fromRecord(QaPorts.Locator locator) {
        if (locator == null) {
            return List.of();
        }
        QaViews.LocatorView view = valid(locator.unitRef(), locator.start(), locator.end());
        return view == null ? List.of() : List.of(view);
    }

    public static List<QaViews.LocatorView> sanitize(List<QaViews.LocatorView> locators) {
        if (locators == null || locators.isEmpty()) {
            return List.of();
        }
        Map<String, QaViews.LocatorView> unique = new LinkedHashMap<>();
        for (QaViews.LocatorView locator : locators) {
            if (locator == null) {
                continue;
            }
            QaViews.LocatorView valid = valid(locator.unitRef(), locator.start(), locator.end());
            if (valid != null) {
                unique.putIfAbsent(key(valid), valid);
            }
        }
        return List.copyOf(unique.values());
    }

    public static QaViews.LocatorView valid(String unitRef, Integer start, Integer end) {
        if (unitRef == null || unitRef.isBlank()) {
            return null;
        }
        if ((start == null) != (end == null)) {
            return null;
        }
        if (start != null && (start < 0 || end < start)) {
            return null;
        }
        return new QaViews.LocatorView(unitRef, start, end);
    }

    private static String key(QaViews.LocatorView locator) {
        return locator.unitRef() + "\u0000" + locator.start() + "\u0000" + locator.end();
    }
}
