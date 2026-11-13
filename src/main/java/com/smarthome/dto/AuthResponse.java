package com.smarthome.dto;

public record AuthResponse(String accessToken, String refreshToken, long expiresIn, UserView user) {
}
