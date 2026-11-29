package com.safepath.backend.route.dto;

import com.safepath.backend.route.deviation.RouteDeviationService.DeviationAnswer;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

public record RouteDeviationResponseRequest(@NotNull UUID questionId, @NotNull DeviationAnswer answer) { }
