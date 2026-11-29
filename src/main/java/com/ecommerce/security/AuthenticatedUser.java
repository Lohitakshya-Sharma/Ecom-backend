package com.ecommerce.security;

import com.ecommerce.entity.Role;
import java.security.Principal;

public record AuthenticatedUser(
        Long userId,
        String email,
        Role role
) implements Principal {

    @Override
    public String getName() {
        return email;
    }

    public boolean isAdmin() {
        return role == Role.ADMIN;
    }
}