package com.safepath.backend.risk.dto;

import java.util.List;

public record RiskSessionHistoryPageResponse<T>(List<T> items, boolean hasNext) {}
