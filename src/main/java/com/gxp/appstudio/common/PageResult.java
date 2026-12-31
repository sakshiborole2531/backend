package com.gxp.appstudio.common;

import java.util.List;
import java.util.function.Function;
import org.springframework.data.domain.Page;

public record PageResult<T>(List<T> items, long total, int page, int size) {

    public static final int MAX_SIZE = 200;

    public static <S, T> PageResult<T> of(Page<S> page, Function<S, T> map) {
        return new PageResult<>(page.getContent().stream().map(map).toList(), page.getTotalElements(), page.getNumber(), page.getSize());
    }

    public static int size(int wanted) {
        return Math.clamp(wanted, 1, MAX_SIZE);
    }

    /** Search text for ILIKE, with its wildcards taken literally. */
    public static String like(String text) {
        String clean = text == null ? "" : text.strip();
        return clean.isEmpty() ? "" : "%" + clean.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }
}
