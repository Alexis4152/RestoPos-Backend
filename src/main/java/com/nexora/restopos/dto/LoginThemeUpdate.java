package com.nexora.restopos.dto;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

/** Cuerpo de {@code PUT /api/admin/login-theme}. */
@Data
public class LoginThemeUpdate {
    @NotNull(message = "Indica si el tema de temporada está activado")
    private Boolean seasonalEnabled;
}
