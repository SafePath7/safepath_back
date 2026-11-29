package com.safepath.backend.session.controller;

import com.safepath.backend.common.exception.ApiExceptionHandler;
import com.safepath.backend.monitoring.controller.GuardianMonitoringController;
import com.safepath.backend.monitoring.service.GuardianMonitoringQueryService;
import com.safepath.backend.session.exception.SafeReturnSessionExceptionHandler;
import com.safepath.backend.session.model.SafetyStatus;
import com.safepath.backend.session.service.SessionSafetyStatusService;
import com.safepath.backend.user.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SessionInternalErrorMvcTest {

	@Test
	void activeSessionIndexErrorReturnsSafeInternalError() throws Exception {
		var query = mock(GuardianMonitoringQueryService.class);
		var failure = new IllegalStateException("Synthetic active session index mismatch");
		when(query.findActiveSession(eq(1L), any())).thenThrow(failure);

		expectSafeInternalError(mvc(query).perform(get("/api/guardian/monitoring/sessions/users/1/active")), failure);
	}

	@Test
	void channelReverseMappingErrorReturnsSafeInternalError() throws Exception {
		expectChannelLookupFailure(new IllegalStateException("Synthetic channel reverse mapping mismatch"));
	}

	@Test
	void unexpectedIllegalStateReturnsSafeInternalError() throws Exception {
		expectChannelLookupFailure(new IllegalStateException("Synthetic unexpected state"));
	}

	@Test
	void otherRuntimeExceptionStillReturnsSafeInternalError() throws Exception {
		expectChannelLookupFailure(new UnsupportedOperationException("Synthetic fallback error"));
	}

	@Test
	void safetyStatusIllegalStateReturnsSafeInternalError() throws Exception {
		var service = mock(SessionSafetyStatusService.class);
		var users = mock(UserService.class);
		var sessionId = UUID.randomUUID();
		var failure = new IllegalStateException("Synthetic safety status failure");
		when(users.findUserIdByFirebaseUid("synthetic-owner")).thenReturn(Optional.of(42L));
		when(service.update(sessionId, 42L, SafetyStatus.EMERGENCY)).thenThrow(failure);
		var mvc = MockMvcBuilders.standaloneSetup(new SessionSafetyStatusController(service, users))
				.setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
				.setControllerAdvice(new SafeReturnSessionExceptionHandler(), new ApiExceptionHandler())
				.build();

		var context = SecurityContextHolder.createEmptyContext();
		context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated("synthetic-owner", null, List.of()));
		SecurityContextHolder.setContext(context);
		try {
			expectSafeInternalError(mvc.perform(patch("/api/internal/sessions/{id}/safety-status", sessionId)
					.contentType(MediaType.APPLICATION_JSON)
					.content("{\"safetyStatus\":\"EMERGENCY\"}")), failure);
		} finally {
			SecurityContextHolder.clearContext();
		}
	}

	private static void expectChannelLookupFailure(RuntimeException failure) throws Exception {
		var query = mock(GuardianMonitoringQueryService.class);
		var sessionId = UUID.randomUUID();
		when(query.getGuardianChannelId(eq(sessionId), any())).thenThrow(failure);

		expectSafeInternalError(mvc(query).perform(get("/api/guardian/monitoring/sessions/{id}/channel", sessionId)),
				failure);
	}

	private static void expectSafeInternalError(ResultActions result, RuntimeException failure) throws Exception {
		result.andExpect(status().isInternalServerError())
				.andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
				.andExpect(jsonPath("$.message").value("An internal error occurred."))
				.andExpect(content().string(not(containsString(failure.getMessage()))));
	}

	private static MockMvc mvc(GuardianMonitoringQueryService query) {
		return MockMvcBuilders.standaloneSetup(new GuardianMonitoringController(query))
				.setControllerAdvice(new SafeReturnSessionExceptionHandler(), new ApiExceptionHandler())
				.build();
	}
}
