package com.nexora.restopos.controller;

import com.nexora.restopos.dto.ApiResponse;
import com.nexora.restopos.dto.ArqueoResolveRequest;
import com.nexora.restopos.dto.CashCutCloseRequest;
import com.nexora.restopos.dto.CashCutForceCloseRequest;
import com.nexora.restopos.dto.CashCutOpenRequest;
import com.nexora.restopos.dto.CashMovementRequest;
import com.nexora.restopos.dto.CashCutSummary;
import com.nexora.restopos.dto.PageResponse;
import com.nexora.restopos.model.CashCut;
import com.nexora.restopos.model.CashCutStatus;
import com.nexora.restopos.model.CashDayReport;
import com.nexora.restopos.model.CashDayReportStatus;
import com.nexora.restopos.model.CashMovement;
import com.nexora.restopos.model.HandoverStatus;
import com.nexora.restopos.model.User;
import com.nexora.restopos.service.CashCutService;
import com.nexora.restopos.service.CashDayReportService;
import com.nexora.restopos.service.CashMovementService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Controlador de cortes de caja ("CashCut"), expuesto bajo {@code /api/cash-cuts}.
 * <p>
 * Cada cajero/vendedor abre su corte recibiendo una caja y lo cierra con arqueo
 * (efectivo esperado vs. contado); el historial completo en forma de tabla solo lo puede consultar
 * un ADMIN (de su propia tienda) o SUPER_ADMIN (de todas). El resto de las
 * operaciones sobre el corte propio están protegidas por la sección dinámica
 * {@code CASH_CUTS} (o {@code DASHBOARD} cuando el dato se reutiliza en un widget).
 */
@RestController
@RequestMapping("/api/cash-cuts")
@RequiredArgsConstructor
public class CashCutController {

    private final CashCutService cashCutService;
    private final CashMovementService cashMovementService;
    private final CashDayReportService dayReportService;
    private final com.nexora.restopos.service.AuditoriaService auditoriaService;

    // Columnas ordenables de la tabla (clave que manda el frontend -> propiedad JPQL);
    // cualquier otra clave usa el orden por defecto. Ver SortParams.
    private static final java.util.Map<String, String> SORT_CASH_CUTS = java.util.Map.of("id", "id", "register", "cr.name",
            "opened", "openedAt", "closed", "closedAt", "cashier", "cu.name", "sales", "totalSales", "status", "status");
    private static final org.springframework.data.domain.Sort DEFAULT_SORT_CASH_CUTS =
            org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Direction.DESC, "openedAt");

    // tabla/historial de cortes: solo ADMIN (de su propia tienda) o SUPER_ADMIN (todas)
    /**
     * Lista paginada del historial de cortes de caja, con filtros opcionales por
     * rango de fechas y estado. Solo accesible para ADMIN (limitado a su tienda)
     * o SUPER_ADMIN (todas las tiendas).
     *
     * @param from   fecha/hora inicial del rango (opcional)
     * @param to     fecha/hora final del rango (opcional)
     * @param status estado del corte a filtrar (opcional)
     * @param userId cajero dueño del corte a filtrar (opcional, ver {@link #cashiers})
     * @param page   número de página (base 0, por defecto 0)
     * @param size   tamaño de página (por defecto 20)
     * @param actor  usuario autenticado; determina el filtro por tienda
     */
    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'SUPERVISOR')")
    public ResponseEntity<ApiResponse<PageResponse<CashCut>>> list(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
            @RequestParam(required = false) CashCutStatus status,
            @RequestParam(required = false) Long userId,
            @RequestParam(required = false) HandoverStatus arqueoStatus,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) String dir,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @AuthenticationPrincipal User actor) {
        Pageable pageable = com.nexora.restopos.util.SortParams.page(page, size, sort, dir, SORT_CASH_CUTS, DEFAULT_SORT_CASH_CUTS);
        Page<CashCut> result = cashCutService.findAll(from, to, status, userId, arqueoStatus, pageable, actor);
        return ResponseEntity.ok(ApiResponse.ok(PageResponse.of(result), null));
    }

    /**
     * Cajeros distintos con al menos un corte de caja en la tienda del actor, para poblar
     * el filtro "Cajero" del historial — a propósito NO reusa {@code UserController} (que
     * exige la sección {@code USERS}, que un ADMIN podría no tener habilitada): esta lista
     * solo trae id/nombre y cuelga del mismo permiso que el propio historial.
     *
     * @param actor usuario autenticado; determina el filtro por tienda
     */
    @GetMapping("/cashiers")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'SUPERVISOR')")
    public ResponseEntity<ApiResponse<List<CashierDto>>> cashiers(@AuthenticationPrincipal User actor) {
        List<CashierDto> result = cashCutService.listCashiers(actor).stream()
                .map(row -> new CashierDto((Long) row[0], (String) row[1]))
                .toList();
        return ResponseEntity.ok(ApiResponse.ok(result, null));
    }

    /** Fila mínima {@code (id, nombre)} para el filtro "Cajero" — nunca expone el resto del {@link User}. */
    public record CashierDto(Long id, String name) {}

    // usado también por el widget del Dashboard, por eso admite ambas secciones
    /**
     * Obtiene el corte de caja actualmente abierto (si existe) del usuario
     * autenticado. Accesible desde la sección {@code CASH_CUTS} o desde el
     * {@code DASHBOARD}, ya que este dato también alimenta un widget del panel.
     *
     * @param actor usuario autenticado cuyo corte abierto se busca
     */
    @GetMapping("/open")
    @PreAuthorize("@sectionAccess.checkAny('CASH_CUTS', 'DASHBOARD')")
    public ResponseEntity<ApiResponse<CashCut>> getOpen(@AuthenticationPrincipal User actor) {
        Optional<CashCut> open = cashCutService.findOpen(actor);
        return ResponseEntity.ok(ApiResponse.ok(open.orElse(null), null));
    }

    /**
     * Igual que {@link #getOpen}, pero para el widget del Inicio: para SUPER_ADMIN/SUPERVISOR
     * responde con el corte abierto de la tienda donde actúan (no tienen corte propio).
     */
    @GetMapping("/open-for-dashboard")
    @PreAuthorize("@sectionAccess.checkAny('CASH_CUTS', 'DASHBOARD')")
    public ResponseEntity<ApiResponse<CashCut>> getOpenForDashboard(@AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(cashCutService.findOpenForDashboard(actor).orElse(null), null));
    }

    /** Cobros cancelados del turno, con quién los canceló (tabla "Movimientos del turno"). */
    @GetMapping("/{id}/cancelled-payments")
    @PreAuthorize("@sectionAccess.check('CASH_CUTS')")
    public ResponseEntity<ApiResponse<List<com.nexora.restopos.dto.CutPaymentRow>>> cancelledPayments(@PathVariable Long id,
                                                                                                      @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(cashCutService.cancelledPayments(id, actor), null));
    }

    /** Devoluciones de cobros hechas en el turno (en efectivo salen de la caja; las demás son informativas). */
    @GetMapping("/{id}/refunds")
    @PreAuthorize("@sectionAccess.check('CASH_CUTS')")
    public ResponseEntity<ApiResponse<List<com.nexora.restopos.dto.CutPaymentRow>>> refunds(@PathVariable Long id,
                                                                                            @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(cashCutService.refunds(id, actor), null));
    }

    // corte propio del día de hoy (abierto o ya cerrado) — para que quien lo cerró lo pueda seguir viendo
    /**
     * Obtiene el corte de caja del usuario autenticado correspondiente al día de
     * hoy, ya sea que siga abierto o que ya haya sido cerrado. Permite que quien
     * cerró su corte lo pueda seguir consultando el resto del día.
     *
     * @param actor usuario autenticado cuyo corte del día se busca
     */
    @GetMapping("/mine/today")
    @PreAuthorize("@sectionAccess.check('CASH_CUTS')")
    public ResponseEntity<ApiResponse<CashCut>> getMineToday(@AuthenticationPrincipal User actor) {
        Optional<CashCut> mine = cashCutService.findMineToday(actor);
        return ResponseEntity.ok(ApiResponse.ok(mine.orElse(null), null));
    }

    /**
     * Obtiene el detalle de un corte de caja por su id, sujeto al filtro de
     * tienda/propiedad aplicado por el service.
     *
     * @param id    identificador del corte
     * @param actor usuario autenticado
     */
    @GetMapping("/{id}")
    @PreAuthorize("@sectionAccess.check('CASH_CUTS')")
    public ResponseEntity<ApiResponse<CashCut>> get(@PathVariable Long id, @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(cashCutService.findById(id, actor), null));
    }

    /**
     * Obtiene el resumen (totales por método de pago, diferencias, etc.) de un
     * corte de caja específico.
     *
     * @param id    identificador del corte
     * @param actor usuario autenticado
     */
    @GetMapping("/{id}/summary")
    @PreAuthorize("@sectionAccess.check('CASH_CUTS')")
    public ResponseEntity<ApiResponse<CashCutSummary>> summary(@PathVariable Long id, @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(cashCutService.summary(id, actor), null));
    }

    /**
     * Abre un corte recibiendo una caja: el cajero indica cuánto efectivo contó y confirma
     * que está de acuerdo (ver {@link CashCutService#open}). Requiere {@code CASH_CUTS}.
     */
    @PostMapping("/open")
    @PreAuthorize("@sectionAccess.checkAction('CASH_CUTS', 'MI_CORTE')")
    public ResponseEntity<ApiResponse<CashCut>> open(@Valid @RequestBody CashCutOpenRequest req,
                                                      @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(auditoriaService.registrar(actor, "ABRIR_CORTE", "CashCut", cashCutService.open(req, actor), null, req), "Corte abierto"));
    }

    /**
     * Cierra un corte con arqueo: el efectivo contado queda en la caja para el siguiente
     * turno (ver {@link CashCutService#close}).
     */
    @PostMapping("/{id}/close")
    @PreAuthorize("@sectionAccess.checkAction('CASH_CUTS', 'MI_CORTE')")
    public ResponseEntity<ApiResponse<CashCut>> close(@PathVariable Long id,
                                                       @Valid @RequestBody CashCutCloseRequest req,
                                                       @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(auditoriaService.registrar(actor, "CERRAR_CORTE", "CashCut", cashCutService.close(id, req, actor), null, req), "Corte cerrado"));
    }

    /** Cortes con diferencia de arqueo sin resolver (contador de la pestaña Historial). */
    @GetMapping("/count-differences/unresolved-count")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'SUPERVISOR')")
    public ResponseEntity<ApiResponse<Long>> unresolvedArqueoCount(@AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(cashCutService.unresolvedArqueoCount(actor), null));
    }

    /** Resuelve la diferencia del arqueo de cierre (faltante, sobrante o error de conteo). */
    @PostMapping("/{id}/resolve-count")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'SUPERVISOR')")
    public ResponseEntity<ApiResponse<CashCut>> resolveCount(@PathVariable Long id,
                                                              @Valid @RequestBody ArqueoResolveRequest req,
                                                              @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(auditoriaService.registrar(actor, "RESOLVER_DIFERENCIA_CORTE", "CashCut", cashCutService.resolveArqueo(id, req, actor), null, req), "Diferencia resuelta"));
    }

    /**
     * Corte de fin de día de la caja: cierre con arqueo + reporte del día de esa caja a los
     * destinatarios de la tienda + la caja queda bloqueada hasta el job o el día siguiente.
     */
    @PostMapping("/{id}/end-of-day")
    @PreAuthorize("@sectionAccess.checkAction('CASH_CUTS', 'MI_CORTE')")
    public ResponseEntity<ApiResponse<CashCut>> endOfDay(@PathVariable Long id,
                                                          @Valid @RequestBody CashCutCloseRequest req,
                                                          @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(auditoriaService.registrar(actor, "CORTE_FIN_DE_DIA", "CashCut", cashCutService.endOfDay(id, req, actor), null, req), "Corte de fin de día realizado"));
    }

    /**
     * Descarga el Excel del reporte de fin de día en el que va este corte (el mismo que se
     * manda por correo). Para el historial de cortes.
     */
    @GetMapping("/{id}/day-report.xlsx")
    // Sin ADMIN: el Excel trae los ingresos del día (dato sensible del dueño). El ADMIN sí
    // puede reenviarlo (le llega a los destinatarios configurados, no a él).
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'SUPERVISOR')")
    public ResponseEntity<byte[]> dayReportExcel(@PathVariable Long id, @AuthenticationPrincipal User actor) {
        CashDayReportService.ExcelFile file = dayReportService.excelFor(cashCutService.findById(id, actor));
        return ResponseEntity.ok()
                .header("Content-Type", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
                .header("Content-Disposition", "attachment; filename=\"" + file.fileName() + "\"")
                .header("Access-Control-Expose-Headers", "Content-Disposition")
                .body(file.content());
    }

    /**
     * Reenvía por correo el reporte de fin de día en el que va este corte, a todos los
     * destinatarios de la tienda (aunque ya se hubiera enviado). Responde con el estado en
     * que quedó el reporte.
     */
    @PostMapping("/{id}/day-report/resend")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'SUPERVISOR')")
    public ResponseEntity<ApiResponse<CashDayReport>> resendDayReport(@PathVariable Long id, @AuthenticationPrincipal User actor) {
        CashDayReport report = auditoriaService.registrar(actor, "REENVIAR_FIN_DE_DIA", "CashDayReport",
                dayReportService.resendFor(cashCutService.findById(id, actor)), null,
                com.nexora.restopos.service.AuditoriaService.mapa("corte", id));
        String msg = report.getStatus() == CashDayReportStatus.SENT
                ? "Reporte de fin de día reenviado"
                : "No se pudo enviar el reporte: " + report.getLastError();
        return ResponseEntity.ok(ApiResponse.ok(report, msg));
    }

    /** Cierre forzado por un administrador, indicando cómo se contó el efectivo. */
    @PostMapping("/{id}/force-close")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'SUPERVISOR')")
    public ResponseEntity<ApiResponse<CashCut>> forceClose(@PathVariable Long id,
                                                            @Valid @RequestBody CashCutForceCloseRequest req,
                                                            @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(auditoriaService.registrar(actor, "FORZAR_CIERRE_CORTE", "CashCut", cashCutService.forceClose(id, req, actor), null, req), "Corte cerrado"));
    }

    /** Movimientos de efectivo (gastos, retiros, aportes...) registrados en un corte. */
    @GetMapping("/{id}/movements")
    @PreAuthorize("@sectionAccess.check('CASH_CUTS')")
    public ResponseEntity<ApiResponse<List<CashMovement>>> movements(@PathVariable Long id, @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(cashCutService.movements(id, actor), null));
    }

    /** Movimientos con la caja cerrada que el corte vio al recibir la caja. */
    @GetMapping("/{id}/received-movements")
    @PreAuthorize("@sectionAccess.check('CASH_CUTS')")
    public ResponseEntity<ApiResponse<List<CashMovement>>> receivedMovements(@PathVariable Long id, @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(cashCutService.receivedMovements(id, actor), null));
    }

    /**
     * Registra un movimiento de efectivo en un corte abierto. Lo hace el dueño del corte o
     * un administrador; los retiros, solo administradores (ver {@link CashMovementService#registerOnCut}).
     */
    @PostMapping("/{id}/movements")
    @PreAuthorize("@sectionAccess.checkAction('CASH_CUTS', 'MOVIMIENTOS')")
    public ResponseEntity<ApiResponse<CashMovement>> addMovement(@PathVariable Long id,
                                                                  @Valid @RequestBody CashMovementRequest req,
                                                                  @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(auditoriaService.registrar(actor, "MOVIMIENTO_EFECTIVO", "CashMovement", cashMovementService.registerOnCut(id, req, actor), null, req), "Movimiento registrado"));
    }

    /** Sube la foto de un comprobante; devuelve su ruta para mandarla en el movimiento/pago. */
    @PostMapping(value = "/receipts", consumes = "multipart/form-data")
    @PreAuthorize("@sectionAccess.checkAction('CASH_CUTS', 'MOVIMIENTOS')")
    public ResponseEntity<ApiResponse<String>> uploadReceipt(@RequestParam("file") MultipartFile file,
                                                              @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(cashMovementService.uploadReceipt(file, actor), "Comprobante cargado"));
    }
}
