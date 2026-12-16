package com.example.busbooking.business.command;

import com.example.busbooking.domain.exception.BusinessException;

/** Framework-independent paging input shared by trip use cases and repository ports. */
public record PageQuery(int page, int size) {
    public static final int DEFAULT_PAGE = 0;
    public static final int DEFAULT_SIZE = 20;
    public static final int MAX_SIZE = 100;

    public PageQuery {
        if (page < 0) {
            throw new BusinessException("Page must be greater than or equal to zero");
        }
        if (size < 1 || size > MAX_SIZE) {
            throw new BusinessException("Page size must be between 1 and " + MAX_SIZE);
        }
    }
}
