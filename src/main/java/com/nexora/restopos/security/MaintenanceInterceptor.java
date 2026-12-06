package com.nexora.restopos.security;

import com.nexora.restopos.model.User;
import com.nexora.restopos.service.MaintenanceWindowService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Durante una ventana de mantenimiento en curso corta toda petición del personal que no sea
 * SUPER_ADMIN, también de sesiones que ya estaban abiertas (en su siguiente acción ven la pantalla
 * de mantenimiento). Responde 503 vía MaintenanceModeException.
 * <p>
 * No aplica a lo público ({@code /api/public/**}: de ahí lee el login el aviso, y la página web de
 * los restaurantes sigue igual, como en Demo PV) ni a {@code /api/auth/**}: login y refresh hacen su
 * propia revisión en AuthService y el logout debe funcionar siempre.
 */
@Component
@RequiredArgsConstructor
public class MaintenanceInterceptor implements HandlerInterceptor {

    private final MaintenanceWindowService maintenanceWindowService;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String path = request.getRequestURI();
        if (!path.startsWith("/api/") || path.startsWith("/api/public/") || path.startsWith("/api/auth/")) {
            return true;
        }
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof User user) {
            maintenanceWindowService.assertCanOperate(user);
        }
        return true;
    }
}
