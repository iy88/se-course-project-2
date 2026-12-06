package io.github.iy88.project2.http;

import java.util.List;

public record Page<T>(List<T> items, int page, int size, long total) { }
