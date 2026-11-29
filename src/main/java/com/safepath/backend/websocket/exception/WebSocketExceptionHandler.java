package com.safepath.backend.websocket.exception;

import com.safepath.backend.websocket.LocationUpdateController;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.handler.annotation.MessageExceptionHandler;
import org.springframework.messaging.handler.annotation.support.MethodArgumentNotValidException;
import org.springframework.messaging.converter.MessageConversionException;
import org.springframework.messaging.simp.annotation.SendToUser;
import org.springframework.web.bind.annotation.ControllerAdvice;

@ControllerAdvice(assignableTypes = LocationUpdateController.class)
public class WebSocketExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(WebSocketExceptionHandler.class);

    @MessageExceptionHandler({MethodArgumentNotValidException.class, MessageConversionException.class})
    @SendToUser(value = "/topic/errors", broadcast = false)
    public ErrorResponse handleInvalidMessage(Exception exception) {
        return new ErrorResponse("INVALID_MESSAGE", "위치 메시지의 형식과 필수값을 확인해 주세요.");
    }

    @MessageExceptionHandler(IllegalArgumentException.class)
    @SendToUser(value = "/topic/errors", broadcast = false)
    public ErrorResponse handleInvalidRequest(IllegalArgumentException exception) {
        return new ErrorResponse("LOCATION_REQUEST_REJECTED", "위치 요청을 처리할 수 없습니다. 채널 참여와 권한을 확인해 주세요.");
    }

    @MessageExceptionHandler(Exception.class)
    @SendToUser(value = "/topic/errors", broadcast = false)
    public ErrorResponse handleUnexpectedFailure(Exception exception) {
        log.error("WebSocket location request failed: {}", exception.getClass().getSimpleName());
        return new ErrorResponse("LOCATION_PROCESSING_FAILED", "위치 요청 처리 중 오류가 발생했습니다.");
    }

    public record ErrorResponse(String code, String message) { }
}
