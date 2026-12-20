package com.nexora.restopos.service;

import com.nexora.restopos.dto.LoginThemeView;
import com.nexora.restopos.model.LoginThemeConfig;
import com.nexora.restopos.model.User;
import com.nexora.restopos.repository.LoginThemeConfigRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Administra la fila única de {@link LoginThemeConfig}: si el Login muestra el tema de
 * temporada del mes. Leerla es público (lo consulta el Login sin sesión); cambiarla es
 * exclusivo de SUPER_ADMIN, ver {@code AdminLoginThemeController}.
 */
@Service
@RequiredArgsConstructor
public class LoginThemeService {

    private final LoginThemeConfigRepository loginThemeConfigRepository;

    /**
     * Estado vigente. Sin fila todavía (nadie lo ha cambiado nunca) cuenta como activado:
     * el tema de temporada es el comportamiento por defecto. No escribe nada, para que el
     * endpoint público siga siendo de solo lectura.
     */
    @Transactional(readOnly = true)
    public LoginThemeView get() {
        boolean enabled = loginThemeConfigRepository.findAll().stream().findFirst()
                .map(c -> !Boolean.FALSE.equals(c.getSeasonalEnabled()))
                .orElse(true);
        return LoginThemeView.builder().seasonalEnabled(enabled).build();
    }

    /**
     * Activa o desactiva el tema de temporada en el Login de todas las tiendas. Crea la fila
     * si todavía no existe.
     *
     * @param seasonalEnabled {@code true} para mostrar el tema del mes, {@code false} para el
     *        diseño sin adornos
     * @param actor quien hace el cambio, queda registrado como {@code updatedBy}
     */
    @Transactional
    public LoginThemeView update(boolean seasonalEnabled, User actor) {
        LoginThemeConfig config = loginThemeConfigRepository.findAll().stream().findFirst()
                .orElseGet(LoginThemeConfig::new);
        config.setSeasonalEnabled(seasonalEnabled);
        config.setUpdatedBy(actor);
        loginThemeConfigRepository.save(config);
        return LoginThemeView.builder().seasonalEnabled(seasonalEnabled).build();
    }
}
