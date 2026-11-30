package com.nexora.restopos.controller;

import com.nexora.restopos.dto.ApiResponse;
import com.nexora.restopos.dto.CashMovementRequest;
import com.nexora.restopos.dto.CashRegisterRequest;
import com.nexora.restopos.dto.CashRegisterStatusDto;
import com.nexora.restopos.dto.HandoverDto;
import com.nexora.restopos.dto.HandoverResolveRequest;
import com.nexora.restopos.dto.PageResponse;
import com.nexora.restopos.dto.ReportRecipientsRequest;
import com.nexora.restopos.model.CashMovement;
import com.nexora.restopos.model.CashRegister;
import com.nexora.restopos.model.User;
import com.nexora.restopos.service.CashMovementService;
import com.nexora.restopos.service.CashReportRecipientService;
import com.nexora.restopos.service.CashRegisterService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * Cajas de la tienda ({@code /api/cash-registers}): su estado, alta/edición, movimientos
 * con la caja cerrada y las entregas entre turnos. Ver el estado de las cajas y la lista
 * de personal lo necesita cualquiera con {@code CASH_CUTS} (para elegir caja al abrir y
 * para los selects de aportes); el resto es solo de administradores/supervisores.
 */
@RestController
@RequestMapping("/api/cash-registers")
@RequiredArgsConstructor
public class CashRegisterController {

    // Columnas ordenables de "Últimas entregas de caja" (clave del frontend -> propiedad JPQL).
    private static final java.util.Map<String, String> SORT_HANDOVERS = java.util.Map.of("register", "cr.name", "from", "pu.name",
            "to", "openedAt", "expected", "expectedOpeningAmount", "status", "handoverStatus");
    private static final org.springframework.data.domain.Sort DEFAULT_SORT_HANDOVERS =
            org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Direction.DESC, "openedAt");

    private final CashRegisterService cashRegisterService;
    private final CashMovementService cashMovementService;
    private final CashReportRecipientService recipientService;
    private final com.nexora.restopos.service.AuditoriaService auditoriaService;

    @GetMapping
    @PreAuthorize("@sectionAccess.check('CASH_CUTS')")
    public ResponseEntity<ApiResponse<List<CashRegisterStatusDto>>> list(@AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(cashRegisterService.listStatus(actor), null));
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'SUPERVISOR')")
    public ResponseEntity<ApiResponse<CashRegister>> create(@Valid @RequestBody CashRegisterRequest req,
                                                             @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(auditoriaService.registrar(actor, "CAJA_CREADA", "CashRegister", cashRegisterService.create(req, actor), null, req), "Caja creada"));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'SUPERVISOR')")
    public ResponseEntity<ApiResponse<CashRegister>> update(@PathVariable Long id,
                                                             @Valid @RequestBody CashRegisterRequest req,
                                                             @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(auditoriaService.registrar(actor, "CAJA_EDITADA", "CashRegister", cashRegisterService.update(id, req, actor), null, req), "Caja actualizada"));
    }

    /** Reabre una caja que ya hizo su corte de fin de día (solo administrador/supervisor). */
    @PostMapping("/{id}/reopen-day")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'SUPERVISOR')")
    public ResponseEntity<ApiResponse<CashRegister>> reopenDay(@PathVariable Long id, @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(auditoriaService.registrar(actor, "CAJA_DIA_REABIERTO", "CashRegister", cashRegisterService.reopenDay(id, actor), null, null), "Caja reabierta"));
    }

    /** Movimiento de efectivo con la caja cerrada: un cajero, solo gastos o retiros al recibirla. */
    @PostMapping("/{id}/movements")
    @PreAuthorize("@sectionAccess.checkAction('CASH_CUTS', 'MOVIMIENTOS')")
    public ResponseEntity<ApiResponse<CashMovement>> closedMovement(@PathVariable Long id,
                                                                     @Valid @RequestBody CashMovementRequest req,
                                                                     @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(auditoriaService.registrar(actor, "MOVIMIENTO_EFECTIVO_CAJA_CERRADA", "CashMovement", cashMovementService.registerOnClosedRegister(id, req, actor), null, req), "Movimiento registrado"));
    }

    /** Personal de la tienda para los selects de quién puso/retiró/pagó dinero. */
    @GetMapping("/people")
    @PreAuthorize("@sectionAccess.check('CASH_CUTS')")
    public ResponseEntity<ApiResponse<List<CashRegisterService.PersonDto>>> people(@AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(cashRegisterService.people(actor), null));
    }

    /** A quién le llega el reporte de fin de día de la tienda (y la lista efectiva). */
    @GetMapping("/report-recipients")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'SUPERVISOR')")
    public ResponseEntity<ApiResponse<CashReportRecipientService.RecipientsConfig>> reportRecipients(@AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(recipientService.get(actor), null));
    }

    /** Configura los destinatarios del reporte de fin de día (solo SUPERVISOR o SUPER_ADMIN). */
    @PutMapping("/report-recipients")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'SUPERVISOR')")
    public ResponseEntity<ApiResponse<CashReportRecipientService.RecipientsConfig>> updateReportRecipients(
            @Valid @RequestBody ReportRecipientsRequest req, @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(auditoriaService.registrar(actor, "DESTINATARIOS_REPORTE_CAJA", "CashRegister", recipientService.update(req, actor), null, req), "Destinatarios guardados"));
    }

    @GetMapping("/handovers")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'SUPERVISOR')")
    public ResponseEntity<ApiResponse<PageResponse<HandoverDto>>> handovers(@RequestParam(required = false) String sort,
                                                                            @RequestParam(required = false) String dir,
                                                                            @RequestParam(defaultValue = "0") int page,
                                                                            @RequestParam(defaultValue = "10") int size,
                                                                            @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(PageResponse.of(cashRegisterService.handovers(
                com.nexora.restopos.util.SortParams.page(page, size, sort, dir, SORT_HANDOVERS, DEFAULT_SORT_HANDOVERS), actor)), null));
    }

    @GetMapping("/handovers/unresolved-count")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'SUPERVISOR')")
    public ResponseEntity<ApiResponse<Long>> unresolvedCount(@AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(cashRegisterService.unresolvedCount(actor), null));
    }

    @PostMapping("/handovers/{cutId}/resolve")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'SUPERVISOR')")
    public ResponseEntity<ApiResponse<HandoverDto>> resolve(@PathVariable Long cutId,
                                                            @Valid @RequestBody HandoverResolveRequest req,
                                                            @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(auditoriaService.registrar(actor, "RESOLVER_ENTREGA_CAJA", "CashCut", cashRegisterService.resolveHandover(cutId, req, actor), null, req), "Diferencia resuelta"));
    }
}
