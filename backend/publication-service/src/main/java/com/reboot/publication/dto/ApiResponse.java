package com.reboot.publication.dto;

public record ApiResponse<T>(T data, ApiMeta meta) {
}
