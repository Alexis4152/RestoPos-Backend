package com.nexora.restopos.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;

/**
 * Ajuste global de la pantalla de inicio de sesión: si se muestra el tema de temporada del
 * mes (Reyes, Día de las Madres, Navidad, etc. — ver {@code loginThemes.js} en el front) o el
 * diseño sin adornos. Es de plataforma (el Login es el mismo para todas las tiendas), así que
 * solo un SUPER_ADMIN lo cambia, desde {@code /api/admin/login-theme}.
 * <p>
 * Solo debe existir una fila; si la tabla está vacía se considera activado (ver
 * {@code LoginThemeService}) y la fila se crea la primera vez que alguien lo cambia.
 */
@Entity
@Table(name = "login_theme_config")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class LoginThemeConfig {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "seasonal_enabled", nullable = false)
    @Builder.Default
    private Boolean seasonalEnabled = true;

    @UpdateTimestamp
    private LocalDateTime updatedAt;

    @JsonIgnoreProperties({"role", "tienda", "createdBy", "updatedBy", "deletedBy"})
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "updated_by_user_id")
    private User updatedBy;
}
