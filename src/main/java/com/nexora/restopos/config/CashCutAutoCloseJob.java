package com.nexora.restopos.config;

import com.nexora.restopos.model.CashCut;
import com.nexora.restopos.model.CashCutSchedule;
import com.nexora.restopos.model.CashCutStatus;
import com.nexora.restopos.repository.CashCutRepository;
import com.nexora.restopos.repository.CashCutScheduleRepository;
import com.nexora.restopos.service.CashDayCloseService;
import com.nexora.restopos.service.CashCutService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Job programado que implementa el cierre automático de cortes de caja a la hora global
 * configurada en {@link CashCutSchedule}. Se ejecuta en todas las tiendas por igual: no hay
 * un horario por tienda, es una única hora para todo el sistema.
 *
 * <p>Al llegar la hora, cierra todos los cortes que sigan abiertos y manda el reporte de fin
 * de día de cada caja que no lo hizo con su botón "Corte de fin de día" (un correo por caja
 * con sus cortes sin reportar). Un traspaso ({@code CashCutService.close}) no manda correo; el
 * "Corte de fin de día" sí manda el de su caja, y esa caja ya no se vuelve a reportar aquí.
 * Los reportes se guardan y se reintentan si el correo falla (ver {@code CashDayReportService}).</p>
 */
// Revisa cada minuto si ya es la hora configurada en cash_cut_schedule (global para todo el
// sistema) y, de ser así, corre el fin de día descrito arriba.
@Component
@RequiredArgsConstructor
@Slf4j
public class CashCutAutoCloseJob {

    private final CashCutScheduleRepository scheduleRepository;
    private final CashCutRepository cashCutRepository;
    private final CashCutService cashCutService;
    private final CashDayCloseService dayCloseService;

    // en memoria: si la app se reinicia justo en el minuto exacto, en el peor caso
    // corre dos veces ese día — aceptable, cerrar un corte ya cerrado simplemente no hace nada.
    private LocalDate lastRunDate;

    /**
     * Punto de entrada del job, invocado cada 60 segundos por el scheduler de Spring
     * ({@code fixedRate = 60_000}). Sale de inmediato si el horario está deshabilitado, si
     * la hora/minuto actuales no coinciden con {@link CashCutSchedule#getCloseHour()} /
     * {@link CashCutSchedule#getCloseMinute()}, o si ya se ejecutó hoy (guard en memoria
     * {@link #lastRunDate}). Cuando sí corresponde ejecutar, cierra todos los cortes abiertos
     * y envía el reporte diario consolidado por tienda.
     */
    @Scheduled(fixedRate = 60_000)
    public void checkAndRun() {
        CashCutSchedule schedule = scheduleRepository.findById(1L).orElse(null);
        if (schedule == null || !Boolean.TRUE.equals(schedule.getEnabled())) return;

        LocalDateTime now = LocalDateTime.now();
        if (now.getHour() != schedule.getCloseHour() || now.getMinute() != schedule.getCloseMinute()) return;
        if (now.toLocalDate().equals(lastRunDate)) return;
        lastRunDate = now.toLocalDate();

        closeAllOpenCuts();
        // Reporta las cajas con cortes sin reportar (las que no hicieron su corte de fin de
        // día) y los cortes sin caja, y vuelve a abrir todas las cajas para el día siguiente.
        try {
            dayCloseService.runScheduledDayEnd();
        } catch (RuntimeException e) {
            log.error("Falló el fin de día programado: {}", e.getMessage());
        }
    }

    /**
     * Cierra, uno por uno, todos los {@link CashCut} que sigan en estado {@code OPEN} sin
     * importar a qué tienda pertenezcan. Cada cierre se envuelve en su propio try/catch para
     * que si uno falla no impida cerrar el resto de los cortes pendientes.
     */
    private void closeAllOpenCuts() {
        List<CashCut> openCuts = cashCutRepository.findAllByStatus(CashCutStatus.OPEN);
        if (openCuts.isEmpty()) return;

        log.info("Cierre automático de cortes: {} corte(s) abierto(s) por cerrar", openCuts.size());
        for (CashCut cut : openCuts) {
            try {
                cashCutService.autoClose(cut.getId());
            } catch (Exception e) {
                log.error("No se pudo autocerrar el corte #{}: {}", cut.getId(), e.getMessage());
            }
        }
    }

}
