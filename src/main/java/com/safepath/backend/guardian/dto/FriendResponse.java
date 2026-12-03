package com.safepath.backend.guardian.dto;

/** A friend selectable at safe-return start: the backend member ID and the SafePath profile name. */
public record FriendResponse(long memberId, String name) {}
