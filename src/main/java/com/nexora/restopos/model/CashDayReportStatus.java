package com.nexora.restopos.model;

/** Estado del envío por correo de un {@link CashDayReport}. */
public enum CashDayReportStatus {
    /** Por enviar o reintentando (cada 5 min hasta su {@code retryUntil}). */
    PENDING,
    /** Ya les llegó a todos los destinatarios. */
    SENT,
    /** Se agotaron los reintentos sin lograrlo: queda para reenviarlo a mano. */
    FAILED
}
