package com.nexora.restopos.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/**
 * Pago mixto de una cuenta: dos pagos con métodos distintos (ej. una parte en efectivo y el resto
 * con tarjeta) que juntos cubren TODA la cuenta. Se registran juntos o ninguno (ver
 * PagoService#registrarMixto). La propina, si la hay, va en el primero.
 */
@Data
public class PagoMixtoRequest {
    @NotNull(message = "Indica los pagos")
    @Size(min = 2, max = 2, message = "Un pago mixto lleva dos métodos")
    @Valid
    private List<PagoRequest> pagos;
}
