package com.nexora.restopos.service;

import com.nexora.restopos.model.CashCut;
import com.nexora.restopos.model.CashCutStatus;
import com.nexora.restopos.model.CashDayReport;
import com.nexora.restopos.model.CashDayReportStatus;
import com.nexora.restopos.model.CashRegister;
import com.nexora.restopos.model.Tienda;
import com.nexora.restopos.repository.CashCutRepository;
import com.nexora.restopos.repository.CashDayReportRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Reportes de fin de día (correo con el Excel de los cortes de una caja) con entrega
 * garantizada:
 * <ol>
 *   <li>{@link #create}: el fin de día (botón o job nocturno) guarda el reporte y liga sus
 *   cortes; justo después de confirmar la transacción se intenta el envío
 *   ({@link CashDayReportDispatcher}).</li>
 *   <li>Si falla, {@code CashDayReportRetryJob} reintenta cada 5 min hasta las 8:00 a. m.
 *   siguientes, y al menos 3 horas ({@link #retryUntilFor}); después queda
 *   {@link CashDayReportStatus#FAILED}.</li>
 *   <li>Desde el historial de cortes, el super admin o el supervisor descargan el Excel
 *   ({@link #excelFor}) y un admin puede reenviarlo a todos los destinatarios ({@link #resendFor}).</li>
 * </ol>
 * Al reintentar solo se manda a quienes todavía no les llegó ({@code sentTo}).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class CashDayReportService {

    /** Hora límite de los reintentos automáticos. */
    static final LocalTime RETRY_LIMIT = LocalTime.of(8, 0);

    /** Tiempo mínimo de reintentos, aunque la hora límite llegue antes. */
    static final java.time.Duration RETRY_MIN = java.time.Duration.ofHours(3);

    private final CashDayReportRepository reportRepository;
    private final CashCutRepository cashCutRepository;
    private final CashCutReportExcelService excelService;
    private final CashReportRecipientService recipientService;
    private final EmailService emailService;
    private final ApplicationEventPublisher events;

    /** Aviso para intentar el envío cuando ya se confirmó la transacción que creó el reporte. */
    public record ReportCreated(Long reportId) {}

    /** Excel listo para descargar. */
    public record ExcelFile(String fileName, byte[] content) {}

    /**
     * Guarda el reporte de fin de día de una caja (o de los cortes sin caja de una tienda),
     * liga sus cortes y programa el envío para cuando se confirme la transacción.
     */
    @Transactional
    public CashDayReport create(Tienda tienda, CashRegister register, List<CashCut> cuts, CashDayReport.Trigger trigger) {
        LocalDateTime now = LocalDateTime.now();
        CashDayReport report = reportRepository.save(CashDayReport.builder()
                .tienda(tienda).cashRegister(register).reportTrigger(trigger)
                .retryUntil(retryUntilFor(now)).build());
        for (CashCut cut : cuts) {
            cut.setDayReport(report);
            cashCutRepository.save(cut);
        }
        events.publishEvent(new ReportCreated(report.getId()));
        return report;
    }

    /**
     * Intento automático (el inicial o un reintento): solo si sigue pendiente, y solo a los
     * destinatarios a los que todavía no les llega.
     */
    @Transactional
    public CashDayReport deliver(Long reportId) {
        CashDayReport report = reportRepository.findByIdForUpdate(reportId).orElse(null);
        if (report == null || report.getStatus() != CashDayReportStatus.PENDING) return report;
        return send(report, false);
    }

    /** Marca como fallido un reporte que llegó a su hora límite sin enviarse. */
    @Transactional
    public void expire(Long reportId) {
        reportRepository.findByIdForUpdate(reportId).ifPresent(r -> {
            if (r.getStatus() != CashDayReportStatus.PENDING) return;
            r.setStatus(CashDayReportStatus.FAILED);
            reportRepository.save(r);
            log.warn("Reporte de fin de día #{} sin enviar después de {} intento(s): {}", r.getId(), r.getAttempts(), r.getLastError());
        });
    }

    /**
     * Reenvío manual desde el historial de cortes: a TODOS los destinatarios, aunque ya se
     * hubiera enviado. Si el corte es anterior a que se guardaran los reportes, primero arma
     * el de su caja y día (ver {@link #legacyCuts}).
     *
     * @param cut corte ya validado contra los permisos de quien reenvía
     */
    @Transactional
    public CashDayReport resendFor(CashCut cut) {
        CashDayReport report;
        if (cut.getDayReport() != null) {
            report = reportRepository.findByIdForUpdate(cut.getDayReport().getId()).orElseThrow();
        } else {
            List<CashCut> cuts = legacyCuts(cut);
            report = reportRepository.save(CashDayReport.builder()
                    .tienda(cut.getTienda()).cashRegister(cut.getCashRegister())
                    .reportTrigger(CashDayReport.Trigger.RESEND)
                    .retryUntil(retryUntilFor(LocalDateTime.now())).build());
            for (CashCut c : cuts) {
                c.setDayReport(report);
                cashCutRepository.save(c);
            }
        }
        return send(report, true);
    }

    /** Excel del reporte de fin de día de un corte (el mismo que se manda por correo). */
    @Transactional(readOnly = true)
    public ExcelFile excelFor(CashCut cut) {
        CashDayReport report = cut.getDayReport();
        List<CashCut> cuts;
        Tienda tienda;
        CashRegister register;
        LocalDate day;
        if (report != null) {
            cuts = cashCutRepository.findByDayReportIdOrderByClosedAtAsc(report.getId());
            tienda = report.getTienda();
            register = report.getCashRegister();
            day = CashCloseSchedule.businessDay(report.getCreatedAt() != null ? report.getCreatedAt() : LocalDateTime.now());
        } else {
            cuts = legacyCuts(cut);
            tienda = cut.getTienda();
            register = cut.getCashRegister();
            day = cut.getClosedAt().toLocalDate();
        }
        return new ExcelFile(fileName(register, tienda, day), excelService.build(tienda, cuts));
    }

    // ── Envío ───────────────────────────────────────────────────────────────────

    private CashDayReport send(CashDayReport report, boolean manual) {
        LocalDateTime now = LocalDateTime.now();
        report.setAttempts(report.getAttempts() + 1);
        report.setLastAttemptAt(now);

        Set<String> already = manual ? new LinkedHashSet<>() : parse(report.getSentTo());
        String error = null;
        try {
            List<CashCut> cuts = cashCutRepository.findByDayReportIdOrderByClosedAtAsc(report.getId());
            if (cuts.isEmpty()) throw new IllegalStateException("El reporte no tiene cortes");
            Tienda tienda = report.getTienda();
            Set<String> recipients = recipientService.resolveEmails(tienda);
            if (recipients.isEmpty()) throw new IllegalStateException("La tienda no tiene destinatarios para el reporte de caja");

            byte[] excel = excelService.build(tienda, cuts);
            String name = fileName(report.getCashRegister(), tienda,
                    CashCloseSchedule.businessDay(report.getCreatedAt() != null ? report.getCreatedAt() : now));
            String registerName = report.getCashRegister() != null ? report.getCashRegister().getName() : null;
            for (String email : recipients) {
                if (already.contains(email)) continue;
                try {
                    emailService.sendCashDayReport(tienda, registerName, cuts.size(), excel, name, email);
                    already.add(email);
                } catch (RuntimeException e) {
                    error = email + ": " + e.getMessage();
                }
            }
            if (error == null && !already.containsAll(recipients)) error = "No se envió a todos los destinatarios";
        } catch (RuntimeException e) {
            error = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        }

        report.setSentTo(already.isEmpty() ? null : String.join(",", already));
        report.setLastError(error);
        if (error == null) {
            report.setStatus(CashDayReportStatus.SENT);
            report.setSentAt(now);
            if (manual) report.setResentAt(now); // el historial lo muestra como "Reenviado"
        } else if (report.getRetryUntil() == null || now.isAfter(report.getRetryUntil())) {
            // Fuera de la ventana de reintentos: un reenvío manual fallido no reactiva los automáticos.
            report.setStatus(CashDayReportStatus.FAILED);
        } else {
            report.setStatus(CashDayReportStatus.PENDING);
        }
        log.info("Reporte de fin de día #{}: intento {} → {}{}", report.getId(), report.getAttempts(), report.getStatus(),
                error != null ? " (" + error + ")" : "");
        return reportRepository.save(report);
    }

    // ── Cortes de antes de que se guardaran los reportes ─────────────────────────────

    /**
     * Cortes de antes de que se guardaran los reportes: los de la misma caja (o, sin caja, de
     * la misma tienda) cerrados el mismo día que {@code cut} y que ya pasaron por un fin de día.
     *
     * @throws IllegalStateException si el corte todavía no entra en ningún fin de día
     */
    private List<CashCut> legacyCuts(CashCut cut) {
        if (cut.getStatus() != CashCutStatus.CLOSED || cut.getClosedAt() == null) {
            throw new IllegalStateException("El corte sigue abierto: todavía no tiene reporte de fin de día");
        }
        if (!cut.isDayReportAvailable()) {
            throw new IllegalStateException("Este corte todavía no entra en un corte de fin de día");
        }
        LocalDateTime from = cut.getClosedAt().toLocalDate().atStartOfDay();
        LocalDateTime to = from.plusDays(1);
        CashRegister register = cut.getCashRegister();
        if (register == null) {
            return cashCutRepository.findUnlinkedClosedWithoutRegisterBetween(cut.getTienda().getId(), from, to);
        }
        LocalDateTime lastClose = register.getLastDayCloseAt();
        return cashCutRepository.findUnlinkedClosedByRegisterBetween(register.getId(), from, to).stream()
                .filter(c -> lastClose == null || !c.getClosedAt().isAfter(lastClose))
                .toList();
    }

    // ── Utilidades ──────────────────────────────────────────────────────────────

    /**
     * Hasta cuándo se reintenta un reporte creado en {@code from}: las 8:00 a. m. siguientes,
     * pero nunca menos de 3 horas (un fin de día hecho a las 7:00 a. m. no queda con una hora).
     */
    static LocalDateTime retryUntilFor(LocalDateTime from) {
        LocalDateTime limit = from.toLocalDate().atTime(RETRY_LIMIT);
        if (!limit.isAfter(from)) limit = limit.plusDays(1);
        LocalDateTime min = from.plus(RETRY_MIN);
        return limit.isBefore(min) ? min : limit;
    }

    private static String fileName(CashRegister register, Tienda tienda, LocalDate day) {
        String base = register != null ? "fin-de-dia-" + register.getName() : "cierre-caja-" + tienda.getName();
        return base.replaceAll("[^A-Za-z0-9_-]+", "-") + "-" + day.format(DateTimeFormatter.ISO_LOCAL_DATE) + ".xlsx";
    }

    private static Set<String> parse(String csv) {
        if (csv == null || csv.isBlank()) return new LinkedHashSet<>();
        return Arrays.stream(csv.split(",")).map(String::trim).filter(s -> !s.isEmpty())
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }
}
