package com.example.EasyApply.common;

import org.springframework.data.domain.Page;

import java.util.List;
import java.util.function.Function;

/** Stable JSON shape for paginated lists (Spring's {@code Page} serialization is not a stable API). */
public record PageResponse<T>(List<T> items, int page, int size, long totalItems, int totalPages) {

    public static <E, T> PageResponse<T> of(Page<E> page, Function<E, T> mapper) {
        return new PageResponse<>(
                page.getContent().stream().map(mapper).toList(),
                page.getNumber(),
                page.getSize(),
                page.getTotalElements(),
                page.getTotalPages()
        );
    }

    /** Clamp user-supplied paging parameters. */
    public static int safeSize(Integer size, int defaultSize, int max) {
        if (size == null || size <= 0) {
            return defaultSize;
        }
        return Math.min(size, max);
    }

    public static int safePage(Integer page) {
        return page == null || page < 0 ? 0 : page;
    }
}
