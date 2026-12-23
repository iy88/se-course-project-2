package io.github.iy88.project2.qa.stream;

/** One connection's acquired lease scopes; renewal is atomic across all scopes. */
interface SseLeaseGroup {
    boolean renew();

    void release();
}
