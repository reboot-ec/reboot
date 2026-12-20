package com.reboot.device.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Response metadata")
public record ApiMeta(@Schema(description = "Request correlation identifier") String requestId) {
}
