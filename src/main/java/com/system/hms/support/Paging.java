package com.system.hms.support;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Page-size rules shared by every paged endpoint. */
public final class Paging {

    private Paging() {
    }

    public static int clampSize(int size) {
        return Math.min(Math.max(size, 1), 200);
    }

    public static int pageOffset(int page, int size) {
        return Math.max(page, 0) * size;
    }

    public static Map<String, Object> pageOf(List<Map<String, Object>> content, long total, int page, int size) {
        int totalPages = size > 0 ? (int) ((total + size - 1) / size) : 0;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("content", content);
        body.put("page", Math.max(page, 0));
        body.put("size", size);
        body.put("totalElements", total);
        body.put("totalPages", totalPages);
        return body;
    }

}
