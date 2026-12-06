package com.nexora.restopos.config;

import com.nexora.restopos.service.ArcoRequestService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Cada hora: purga las solicitudes ARCO del formulario público que nunca confirmaron su correo
 * (más de 3 días) y cierra como "no presentadas" las que esperaban información del titular y se
 * les venció el plazo (ver ArcoRequestService#maintenance).
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class ArcoMaintenanceJob {

    private final ArcoRequestService arcoRequestService;

    @Scheduled(fixedRate = 60 * 60_000, initialDelay = 5 * 60_000)
    public void run() {
        try {
            int n = arcoRequestService.maintenance();
            if (n > 0) log.info("Mantenimiento de solicitudes ARCO: {} fila(s) afectada(s)", n);
        } catch (RuntimeException e) {
            log.error("Falló el mantenimiento de solicitudes ARCO: {}", e.getMessage());
        }
    }
}
