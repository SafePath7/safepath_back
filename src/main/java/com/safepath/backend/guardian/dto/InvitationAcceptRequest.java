package com.safepath.backend.guardian.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record InvitationAcceptRequest(@NotBlank @Size(max = 200) String code) {}
