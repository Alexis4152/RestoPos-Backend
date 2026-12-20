package com.nexora.restopos.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Primer intento de envío de un reporte de fin de día, en segundo plano y solo DESPUÉS de
 * confirmar la transacción que lo creó: si el fin de día se revierte, no sale ningún correo.
 * Si este intento falla, lo retoma {@code CashDayReportRetryJob}.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class CashDayReportDispatcher {

    private final CashDayReportService reportService;

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onCreated(CashDayReportService.ReportCreated event) {
        try {
            reportService.deliver(event.reportId());
        } catch (RuntimeException e) {
            log.error("Primer envío del reporte de fin de día #{} falló: {}", event.reportId(), e.getMessage());
        }
    }
}
