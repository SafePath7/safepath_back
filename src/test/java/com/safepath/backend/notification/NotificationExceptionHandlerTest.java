package com.safepath.backend.notification;

import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.google.firebase.messaging.FirebaseMessagingException;
import com.safepath.backend.notification.exception.NotificationExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class NotificationExceptionHandlerTest {

	@Test
	void messagingFailureReturnsSafeProblemDetail() throws Exception {
		NotificationService service = mock(NotificationService.class);
		FirebaseMessagingException failure = mock(FirebaseMessagingException.class);
		when(service.sendSosToGuardians(nullable(String.class))).thenThrow(failure);
		var mvc = MockMvcBuilders.standaloneSetup(new NotificationController(service))
				.setControllerAdvice(new NotificationExceptionHandler()).build();

		mvc.perform(post("/api/notifications/sos"))
				.andExpect(status().isBadGateway())
				.andExpect(jsonPath("$.code").value("NOTIFICATION_DELIVERY_FAILED"))
				.andExpect(jsonPath("$.detail").value("알림 서비스에 전송하지 못했습니다."));
	}

	@Test
	void blankTokenRemainsBadRequest() throws Exception {
		var mvc = MockMvcBuilders.standaloneSetup(new NotificationController(mock(NotificationService.class)))
				.setControllerAdvice(new NotificationExceptionHandler()).build();

		mvc.perform(put("/api/notifications/fcm-token").contentType(MediaType.APPLICATION_JSON)
				.content("{\"fcmToken\":\" \"}"))
				.andExpect(status().isBadRequest());
	}
}
