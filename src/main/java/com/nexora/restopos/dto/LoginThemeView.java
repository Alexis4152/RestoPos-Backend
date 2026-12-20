package com.nexora.restopos.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Lo que el Login necesita saber de su tema: si se muestra el de temporada del mes. El mes
 * en sí lo decide el front con la hora de México, así que aquí no viaja. Lo usan igual el
 * endpoint público (sin sesión) y el panel de SUPER_ADMIN: no lleva nada sensible.
 */
@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class LoginThemeView {
    private boolean seasonalEnabled;
}
