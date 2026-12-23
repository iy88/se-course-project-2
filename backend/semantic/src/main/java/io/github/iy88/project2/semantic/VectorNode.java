package io.github.iy88.project2.semantic;

import java.util.UUID;

record VectorNode(String key, UUID course, UUID content, long epoch, UUID section, UUID chapter, String digest) {
    static String key(UUID course, UUID section) {
        return section == null ? "COURSE:" + course : "SECTION:" + course + ":" + section;
    }
}
