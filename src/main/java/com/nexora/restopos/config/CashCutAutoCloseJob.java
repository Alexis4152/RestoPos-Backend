package com.nexora.restopos.config;

import com.nexora.restopos.model.CashCut;
import com.nexora.restopos.model.CashCutStatus;
import com.nexora.restopos.model.Tienda;
import com.nexora.restopos.repository.CashCutRepository;
import com.nexora.restopos.repository.TiendaRepository;
import com.nexora.restopos.service.CashCloseSchedule;
import com.nexora.restopos.service.CashCutService;
import com.nexora.restopos.service.CashDayCloseService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Cierre automático de caja, con la hora de cada tienda ({@link Tienda#getCashCloseTime()};
 * sin hora, la tienda no tiene cierre automático). Revisa cada minuto; al llegar la hora de
 * una tienda:
 * <ol>
 *   <li>cierra sus cortes que sigan abiertos (sin conteo; {@code closedBy} queda en null
 *   para indicar que lo cerró el sistema);</li>
 *   <li>manda el reporte de fin de día de cada caja suya que no lo hizo con su botón
 *   "Corte de fin de día" (un correo por caja) y vuelve a abrir sus cajas.</li>
 * </ol>
 * Corre una vez por cada ocurrencia de la hora: la última ejecución se guarda en la tienda
 * ({@link Tienda#getLastCashCloseAt()}), así que un reinicio no lo repite. Si el servidor
 * estaba apagado a esa hora, corre al volver dentro de
 * {@link CashCloseSchedule#CATCH_UP_WINDOW}; ver {@link CashCloseSchedule#isDue}.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class CashCutAutoCloseJob {

    private final TiendaRepository tiendaRepository;
    private final CashCutRepository cashCutRepository;
    private final CashCutService cashCutService;
    private final CashDayCloseService dayCloseService;

    @Scheduled(fixedRate = 60_000)
    public void checkAndRun() {
        LocalDateTime now = LocalDateTime.now();
        for (Tienda tienda : tiendaRepository.findAllByOrderByNameAsc()) {
            // Revisión rápida sin bloquear; claimScheduledRun lo vuelve a revisar con la tienda bloqueada.
            if (!Boolean.TRUE.equals(tienda.getIsActive())
                    || !CashCloseSchedule.isDue(tienda.getCashCloseTime(), tienda.getLastCashCloseAt(), now)) continue;
            try {
                runFor(tienda, now);
            } catch (RuntimeException e) {
                log.error("Falló el cierre automático de la tienda {}: {}", tienda.getName(), e.getMessage());
            }
        }
    }

    private void runFor(Tienda tienda, LocalDateTime now) {
        if (!dayCloseService.claimScheduledRun(tienda.getId(), now)) return;
        log.info("Cierre automático de la tienda {} (hora {})", tienda.getName(), tienda.getCashCloseTime());
        closeOpenCuts(tienda);
        // Reporta las cajas con cortes sin reportar (las que no hicieron su corte de fin de
        // día) y los cortes sin caja, y vuelve a abrir las cajas de la tienda.
        dayCloseService.runScheduledDayEnd(tienda.getId());
    }

    /**
     * Cierra uno por uno los cortes abiertos de la tienda. Cada cierre va en su propia
     * transacción: si uno falla, los demás se cierran igual.
     */
    private void closeOpenCuts(Tienda tienda) {
        List<CashCut> openCuts = cashCutRepository.findAllByTiendaIdAndStatus(tienda.getId(), CashCutStatus.OPEN);
        if (openCuts.isEmpty()) return;
        log.info("Cierre automático de {}: {} corte(s) abierto(s) por cerrar", tienda.getName(), openCuts.size());
        for (CashCut cut : openCuts) {
            try {
                cashCutService.autoClose(cut.getId());
            } catch (Exception e) {
                log.error("No se pudo autocerrar el corte #{}: {}", cut.getId(), e.getMessage());
            }
        }
    }
}
