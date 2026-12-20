package com.nexora.restopos.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.LocalDateTime;

/**
 * Reporte de fin de día de una caja (o de los cortes sin caja de una tienda): el correo con
 * el Excel de sus cortes. Se guarda ANTES de mandarlo para poder reintentar si el correo
 * falla (ver {@code CashDayReportService}), reenviarlo o descargarlo desde el historial de
 * cortes. Sus cortes apuntan a él con {@link CashCut#getDayReport()}.
 */
@Entity
@Table(name = "cash_day_reports")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class CashDayReport {

    /** Quién lo originó: el botón "Corte de fin de día", el job nocturno o un reenvío manual. */
    public enum Trigger { MANUAL, SCHEDULED, RESEND }

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @JsonIgnore
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "tienda_id", nullable = false)
    private Tienda tienda;

    /** Caja reportada; null para los cortes sin caja (anteriores a las cajas). */
    @JsonIgnore
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "cash_register_id")
    private CashRegister cashRegister;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Trigger reportTrigger;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    @Builder.Default
    private CashDayReportStatus status = CashDayReportStatus.PENDING;

    /** Intentos de envío hechos (automáticos y manuales). */
    @Column(nullable = false)
    @Builder.Default
    private Integer attempts = 0;

    private LocalDateTime lastAttemptAt;

    /** Hasta cuándo reintenta solo (las 8:00 a. m. siguientes a su creación, mínimo 3 horas). */
    private LocalDateTime retryUntil;

    private LocalDateTime sentAt;

    /** Último reenvío manual desde el historial que salió bien; null si nunca se reenvió. */
    private LocalDateTime resentAt;

    /** Destinatarios a los que ya les llegó, separados por coma (para no duplicarles al reintentar). */
    @Column(columnDefinition = "TEXT")
    private String sentTo;

    /** Último error del envío; null si el último intento salió bien. */
    @Column(columnDefinition = "TEXT")
    private String lastError;

    @CreationTimestamp
    private LocalDateTime createdAt;

    @JsonProperty("registerName")
    public String getRegisterName() {
        return cashRegister != null ? cashRegister.getName() : null;
    }
}
