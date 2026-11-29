package com.ecommerce.dto;

import com.ecommerce.entity.Role;

public record AuthResponseDTO(
        String accessToken,
        String tokenType,
        long expiresInMs,
        Long userId,
        String email,
        String fullName,
        Role role
) {
}