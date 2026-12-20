package com.nexora.restopos.config;

import com.nexora.restopos.model.CashDayReport;
import com.nexora.restopos.model.CashDayReportStatus;
import com.nexora.restopos.repository.CashDayReportRepository;
import com.nexora.restopos.service.CashDayReportService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * Reintenta cada 5 minutos los reportes de fin de día que no se pudieron enviar, hasta las
 * 8:00 a. m. siguientes a su creación, y al menos 3 horas (su {@code retryUntil}); pasada esa hora quedan como
 * {@link CashDayReportStatus#FAILED} para reenviarlos a mano desde el historial de cortes.
 * Ver {@link CashDayReportService}.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class CashDayReportRetryJob {

    private static final int RETRY_EVERY_MINUTES = 5;

    private final CashDayReportRepository reportRepository;
    private final CashDayReportService reportService;

    @Scheduled(fixedRate = RETRY_EVERY_MINUTES * 60_000, initialDelay = 60_000)
    public void retryPending() {
        LocalDateTime now = LocalDateTime.now();
        // Margen de un minuto: el intento inicial (o el reintento anterior) cuenta como reciente.
        LocalDateTime recent = now.minusMinutes(RETRY_EVERY_MINUTES - 1);
        for (CashDayReport r : reportRepository.findByStatusOrderByIdAsc(CashDayReportStatus.PENDING)) {
            try {
                if (r.getRetryUntil() != null && now.isAfter(r.getRetryUntil())) {
                    reportService.expire(r.getId());
                } else if (r.getLastAttemptAt() == null || r.getLastAttemptAt().isBefore(recent)) {
                    reportService.deliver(r.getId());
                }
            } catch (RuntimeException e) {
                log.error("Reintento del reporte de fin de día #{} falló: {}", r.getId(), e.getMessage());
            }
        }
    }
}
