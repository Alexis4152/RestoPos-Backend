package com.nexora.restopos.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;

/**
 * Ventana de mantenimiento programada por el SUPER_ADMIN. Es de la plataforma (todas las tiendas),
 * no de una tienda. No guarda estado: si está programada o en curso se calcula siempre contra la
 * hora actual (ver MaintenanceWindowService#toView), así nunca se desfasa ni depende de un job.
 * Las que ya terminaron se quedan como historial.
 */
@Entity
@Table(name = "maintenance_windows")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class MaintenanceWindow {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "start_at", nullable = false)
    private LocalDateTime startAt;

    @Column(name = "end_at", nullable = false)
    private LocalDateTime endAt;

    @JsonIgnore
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "created_by_user_id")
    private User createdBy;

    @JsonIgnore
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "updated_by_user_id")
    private User updatedBy;

    @CreationTimestamp
    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
