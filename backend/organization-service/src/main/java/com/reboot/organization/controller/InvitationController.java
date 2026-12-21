package com.reboot.organization.controller;

import com.reboot.organization.config.JwtPrincipal;
import com.reboot.organization.dto.*;
import com.reboot.organization.service.MembershipService;
import org.slf4j.MDC;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/organizations")
public class InvitationController {
    private final MembershipService memberships;

    public InvitationController(MembershipService memberships) { this.memberships = memberships; }

    @GetMapping("/invitations/mine")
    public ApiResponseDto<List<MembershipResponseDto>> pending(@AuthenticationPrincipal JwtPrincipal actor) {
        return new ApiResponseDto<>(memberships.pending(actor.userId()), new ApiMetaDto(MDC.get("requestId")));
    }

    @PostMapping("/{organizationId}/members/{memberId}/accept")
    public ApiResponseDto<MembershipResponseDto> accept(@AuthenticationPrincipal JwtPrincipal actor,
            @PathVariable UUID organizationId, @PathVariable UUID memberId) {
        return new ApiResponseDto<>(memberships.accept(organizationId, memberId, actor.userId()),
                new ApiMetaDto(MDC.get("requestId")));
    }
}
