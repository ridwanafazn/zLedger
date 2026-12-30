package com.kiosq.zledger.dto;

import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Wrapper standar untuk response pagination.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PageResponse<T> {

    private List<T> content;
    private PageMetadata page;
    private List<SortInfo> sort;
    private FilterInfo filters;

    public static <T> PageResponse<T> of(List<T> content, long total, int page, int size) {
        int pages = (int) ((total + size - 1) / size);
        return PageResponse.<T>builder().content(content)
                .page(PageMetadata.builder()
                        .number(page).size(size).totalElements(total).totalPages(pages)
                        .first(page == 0).last(page + 1 >= pages).numberOfElements(content.size()).build())
                .build();
    }

    @Data
    @Builder
    @AllArgsConstructor
    public static class PageMetadata {
        private int number;
        private int size;
        private long totalElements;
        private int totalPages;
        private boolean first;
        private boolean last;
        private int numberOfElements;
    }

    @Data
    @Builder
    @AllArgsConstructor
    public static class SortInfo {
        private String field;
        private String direction;
    }

    @Data
    @Builder
    @AllArgsConstructor
    public static class FilterInfo {
        // Dynamic fields based on endpoint
    }
}