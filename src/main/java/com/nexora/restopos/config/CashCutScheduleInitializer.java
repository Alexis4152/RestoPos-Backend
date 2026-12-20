package com.nexora.restopos.config;

import com.nexora.restopos.model.CashCutSchedule;
import com.nexora.restopos.model.Tienda;
import com.nexora.restopos.repository.CashCutScheduleRepository;
import com.nexora.restopos.repository.TiendaRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * Al arrancar:
 * <ol>
 *   <li>Siembra la fila (id=1) del horario global de cierre si no existe (23:00,
 *   deshabilitado: nadie quiere que empiece a cerrar cortes reales sin configurarlo).</li>
 *   <li>Una sola vez, pasa la hora global a cada tienda ({@link Tienda#getCashCloseTime()}):
 *   si estaba habilitado, todas las tiendas sin hora toman esa, así nada cambia para quien
 *   ya tenía el cierre automático. Marca {@code copiedToTiendasAt} para no repetirlo.</li>
 * </ol>
 * La tienda queda marcada como "ya corrió ahora" ({@code lastCashCloseAt}): si el deploy
 * cae justo después de la hora de cierre, el cierre de esa noche (que ya hizo la versión
 * anterior) no se repite.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class CashCutScheduleInitializer implements CommandLineRunner {

    private final CashCutScheduleRepository scheduleRepository;
    private final TiendaRepository tiendaRepository;

    @Override
    @Transactional
    public void run(String... args) {
        CashCutSchedule schedule = scheduleRepository.findById(1L).orElseGet(() -> {
            log.info("Horario de cierre automático de cortes sembrado (23:00, deshabilitado)");
            return scheduleRepository.save(CashCutSchedule.builder()
                    .id(1L).closeHour(23).closeMinute(0).enabled(false).build());
        });
        if (schedule.getCopiedToTiendasAt() != null) return;

        LocalDateTime now = LocalDateTime.now();
        int copied = 0;
        if (Boolean.TRUE.equals(schedule.getEnabled())) {
            for (Tienda tienda : tiendaRepository.findAllByOrderByNameAsc()) {
                if (tienda.getCashCloseTime() != null) continue;
                tienda.setCashCloseTime(schedule.timeText());
                tienda.setLastCashCloseAt(now);
                tiendaRepository.save(tienda);
                copied++;
            }
        }
        schedule.setCopiedToTiendasAt(now);
        scheduleRepository.save(schedule);
        log.info("Cierre automático por tienda: la hora global {} ({}) se copió a {} tienda(s)",
                schedule.timeText(), Boolean.TRUE.equals(schedule.getEnabled()) ? "habilitada" : "deshabilitada", copied);
    }
}
