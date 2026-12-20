package com.nexora.restopos.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;

/**
 * Horario global del cierre automático de cortes de caja, de cuando era uno solo para
 * todas las tiendas. Hoy cada tienda tiene el suyo ({@link Tienda#getCashCloseTime()}); esta
 * fila única (id=1) queda solo como:
 * <ul>
 *   <li>origen de la migración: al arrancar, {@code CashCutScheduleInitializer} copia esta
 *   hora a las tiendas una sola vez ({@link #copiedToTiendasAt});</li>
 *   <li>hora con la que nace una tienda nueva, si estaba habilitado
 *   ({@code TiendaService#create}).</li>
 * </ul>
 */
@Entity
@Table(name = "cash_cut_schedule")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class CashCutSchedule {

    @Id
    private Long id;

    /** Hora (0-23) del cierre automático. */
    @Column(nullable = false)
    private Integer closeHour;

    /** Minuto (0-59) del cierre automático. */
    @Column(nullable = false)
    private Integer closeMinute;

    /** Si es {@code false}, las tiendas no heredan esta hora (quedan sin cierre automático). */
    @Column(nullable = false)
    @Builder.Default
    private Boolean enabled = false;

    /** Cuándo se copió esta hora a las tiendas (null = todavía no). Se hace una sola vez. */
    private LocalDateTime copiedToTiendasAt;

    // LAZY: evita cargar en cadena el Role/Tienda de ese usuario (mismo motivo que en las demás entidades)
    @JsonIgnoreProperties({"role", "tienda", "createdBy", "updatedBy", "deletedBy"})
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "updated_by_user_id")
    private User updatedBy;

    @UpdateTimestamp
    private LocalDateTime updatedAt;

    /** La hora como "HH:mm", el formato de {@link Tienda#getCashCloseTime()}. */
    public String timeText() {
        return String.format("%02d:%02d", closeHour, closeMinute);
    }
}
