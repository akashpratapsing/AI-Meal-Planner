package com.mealplanner.model;

import java.util.List;

public enum Role {
    ROLE_USER,
    ROLE_ADMIN;

    /**
     * Normalizes and validates role strings (accepts both USER/ADMIN and ROLE_USER/ROLE_ADMIN).
     */
    public static List<String> normalizeRoles(List<String> rawRoles) {
        if (rawRoles == null || rawRoles.isEmpty()) {
            return List.of(ROLE_USER.name());
        }

        return rawRoles.stream()
                .filter(r -> r != null && !r.isBlank())
                .map(r -> {
                    String normalized = r.trim().toUpperCase();
                    if (!normalized.startsWith("ROLE_")) {
                        normalized = "ROLE_" + normalized;
                    }
                    try {
                        return Role.valueOf(normalized).name();
                    } catch (IllegalArgumentException ex) {
                        throw new IllegalArgumentException("Invalid role: " + r);
                    }
                })
                .distinct()
                .toList();
    }
}

