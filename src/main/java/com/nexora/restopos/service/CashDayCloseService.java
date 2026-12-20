package com.nexora.restopos.service;

import com.nexora.restopos.model.CashCut;
import com.nexora.restopos.model.CashDayReport;
import com.nexora.restopos.model.CashRegister;
import com.nexora.restopos.model.Tienda;
import com.nexora.restopos.repository.CashCutRepository;
import com.nexora.restopos.repository.CashRegisterRepository;
import com.nexora.restopos.repository.TiendaRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Fin de día de las cajas. Cada caja reporta, en un solo correo con un solo Excel, sus
 * cortes desde su último fin de día (los traspasos del día más el corte final) y queda
 * bloqueada hasta que se reabre. El reporte se guarda y se envía con reintentos (ver
 * {@link CashDayReportService}).
 * <ul>
 *   <li>{@link #finishDay}: lo dispara el botón "Corte de fin de día" de una caja.</li>
 *   <li>{@link #claimScheduledRun} + {@link #runScheduledDayEnd}: los dispara el cierre
 *   automático de cada tienda, a su hora ({@code CashCutAutoCloseJob}) — reporta las cajas
 *   de la tienda que tengan cortes sin reportar y las vuelve a abrir.</li>
 * </ul>
 * Si la tienda no tiene cierre automático o falla, una caja bloqueada se reabre sola (ver
 * {@link #isDayClosed}).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class CashDayCloseService {

    private final EntityLocks entityLocks;
    private final CashRegisterRepository registerRepository;
    private final CashCutRepository cashCutRepository;
    private final TiendaRepository tiendaRepository;
    private final CashDayReportService reportService;

    /**
     * {@code true} si la caja hizo su fin de día y todavía no se reabre: ni por el cierre
     * automático de su tienda ni por tiempo ({@link CashCloseSchedule#reopenAt}).
     */
    public static boolean isDayClosed(CashRegister r) {
        return Boolean.TRUE.equals(r.getDayClosed()) && r.getLastDayCloseAt() != null
                && LocalDateTime.now().isBefore(CashCloseSchedule.reopenAt(r.getLastDayCloseAt()));
    }

    /**
     * Fin de día de una caja: manda el reporte de sus cortes desde su último fin de día (o
     * desde el inicio del día de negocio, la primera vez) y la bloquea. Corre en la misma
     * transacción que el cierre del corte final, así que ese corte ya va incluido.
     *
     * @return cuántos cortes se reportaron
     */
    @Transactional
    public int finishDay(Long registerId) {
        CashRegister r = registerRepository.findByIdForUpdate(registerId).map(entityLocks::fresh).orElseThrow();
        List<CashCut> cuts = unreportedCuts(r);
        r.setLastDayCloseAt(LocalDateTime.now());
        r.setDayClosed(true);
        registerRepository.save(r);
        // La tienda del corte (EAGER, entidad real) y no la de la caja (proxy LAZY).
        if (!cuts.isEmpty()) reportService.create(cuts.get(0).getTienda(), r, cuts, CashDayReport.Trigger.MANUAL);
        return cuts.size();
    }

    /**
     * Aparta el cierre automático de una tienda para esta pasada: si le toca
     * ({@link CashCloseSchedule#isDue}), marca que ya corrió y devuelve {@code true}. Con la
     * tienda bloqueada, así dos servidores (o dos pasadas del job) nunca lo corren doble. Se
     * marca antes de cerrar: si algo falla a medias, no se repite en la siguiente pasada.
     */
    @Transactional
    public boolean claimScheduledRun(Long tiendaId, LocalDateTime now) {
        Tienda tienda = tiendaRepository.findByIdForUpdate(tiendaId).map(entityLocks::fresh).orElse(null);
        if (tienda == null || !Boolean.TRUE.equals(tienda.getIsActive())) return false;
        if (!CashCloseSchedule.isDue(tienda.getCashCloseTime(), tienda.getLastCashCloseAt(), now)) return false;
        tienda.setLastCashCloseAt(now);
        tiendaRepository.save(tienda);
        return true;
    }

    /**
     * Lo que hace el cierre automático de una tienda (después de cerrar sus cortes que
     * seguían abiertos): reporta cada caja de la tienda que tenga cortes sin reportar,
     * reporta sus cortes sin caja (anteriores a las cajas) y vuelve a abrir sus cajas.
     */
    @Transactional
    public void runScheduledDayEnd(Long tiendaId) {
        LocalDateTime now = LocalDateTime.now();
        for (CashRegister r : registerRepository.findByTiendaIdOrderByIdAsc(tiendaId)) {
            try {
                List<CashCut> cuts = unreportedCuts(r);
                if (!cuts.isEmpty()) {
                    reportService.create(cuts.get(0).getTienda(), r, cuts, CashDayReport.Trigger.SCHEDULED);
                    r.setLastDayCloseAt(now);
                }
                r.setDayClosed(false);
                registerRepository.save(r);
            } catch (RuntimeException e) {
                log.error("Fin de día programado: no se pudo procesar la caja #{}: {}", r.getId(), e.getMessage());
            }
        }
        // Del inicio del día de negocio: si el cierre es de madrugada, incluye la noche anterior.
        List<CashCut> legacy = cashCutRepository.findUnlinkedClosedWithoutRegisterBetween(
                tiendaId, CashCloseSchedule.businessDayStart(now), now);
        reportWithoutRegister(legacy, CashDayReport.Trigger.SCHEDULED);
    }

    /**
     * Cortes sin caja (anteriores a las cajas): un reporte por tienda. Se saltan los que ya
     * salieron en un reporte (p. ej. su propio corte de fin de día).
     */
    public void reportWithoutRegister(List<CashCut> cuts, CashDayReport.Trigger trigger) {
        Map<Long, List<CashCut>> byTienda = new LinkedHashMap<>();
        for (CashCut cut : cuts) {
            if (cut.getTienda() == null || cut.getDayReport() != null) continue;
            byTienda.computeIfAbsent(cut.getTienda().getId(), k -> new ArrayList<>()).add(cut);
        }
        for (List<CashCut> group : byTienda.values()) {
            reportService.create(group.get(0).getTienda(), null, group, trigger);
        }
    }

    private List<CashCut> unreportedCuts(CashRegister r) {
        return cashCutRepository.findClosedByRegisterSince(r.getId(), reportedUntil(r));
    }

    /**
     * Hasta dónde llegó el último reporte de la caja. La primera vez, el inicio del día de
     * negocio: un fin de día de madrugada incluye la noche anterior.
     */
    private static LocalDateTime reportedUntil(CashRegister r) {
        return r.getLastDayCloseAt() != null ? r.getLastDayCloseAt()
                : CashCloseSchedule.businessDayStart(LocalDateTime.now());
    }
}
