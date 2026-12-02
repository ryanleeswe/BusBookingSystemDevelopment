package com.example.busbooking.api.headers;

import com.example.busbooking.business.result.PageResult;
import org.springframework.http.HttpHeaders;

/** Serializes business pagination metadata into additive HTTP response headers. */
public final class PaginationHeaders {
    private PaginationHeaders() {}

    public static HttpHeaders from(PageResult<?> page) {
        HttpHeaders headers = new HttpHeaders();
        headers.add("X-Page-Number", Integer.toString(page.page()));
        headers.add("X-Page-Size", Integer.toString(page.size()));
        headers.add("X-Total-Elements", Long.toString(page.totalElements()));
        headers.add("X-Total-Pages", Long.toString(page.totalPages()));
        headers.add("X-First-Page", Boolean.toString(page.first()));
        headers.add("X-Last-Page", Boolean.toString(page.last()));
        return headers;
    }
}
