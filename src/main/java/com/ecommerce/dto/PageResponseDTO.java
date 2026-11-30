package com.ecommerce.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.data.domain.Page;

import java.util.List;

/**
 * Explicit pagination envelope. Serializing Spring's {@code PageImpl} straight to JSON
 * is unsupported (its own serializer warns that the structure is unstable across
 * versions), so responses are mapped to this record instead: the wire shape can then
 * only change when this class changes.
 */
public record PageResponseDTO<T>(
        @Schema(description = "Items on this page")
        List<T> content,

        @Schema(description = "Zero-based page index", example = "0")
        int page,

        @Schema(description = "Requested page size", example = "10")
        int size,

        @Schema(description = "Total matching items across all pages", example = "42")
        long totalElements,

        @Schema(description = "Total number of pages", example = "5")
        int totalPages,

        @Schema(description = "True when this is the first page", example = "true")
        boolean first,

        @Schema(description = "True when this is the last page", example = "false")
        boolean last
) {

    public static <T> PageResponseDTO<T> from(Page<T> page) {
        return new PageResponseDTO<>(
                List.copyOf(page.getContent()),
                page.getNumber(),
                page.getSize(),
                page.getTotalElements(),
                page.getTotalPages(),
                page.isFirst(),
                page.isLast()
        );
    }
}
