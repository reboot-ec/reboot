package com.reboot.device.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

@Schema(description = "Paginated results")
public record PageResponse<T>(
        List<T> items,
        int page,
        int pageSize,
        long totalElements,
        int totalPages) {
}
