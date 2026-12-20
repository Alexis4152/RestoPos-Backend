package com.nexora.restopos.dto;

import jakarta.validation.constraints.Pattern;
import lombok.Data;

/**
 * Hora del cierre automático de caja de una tienda ({@code PUT /api/tiendas/{id}/cash-close},
 * solo SUPER_ADMIN). {@code time} null o vacío = sin cierre automático.
 */
@Data
public class TiendaCashCloseRequest {
    @Pattern(regexp = "^$|^([01]\\d|2[0-3]):[0-5]\\d$", message = "La hora debe tener el formato HH:mm (00:00 a 23:59)")
    private String time;
}
