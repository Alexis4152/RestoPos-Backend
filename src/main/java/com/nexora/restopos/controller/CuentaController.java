package com.nexora.restopos.controller;

import com.nexora.restopos.dto.ApiResponse;
import com.nexora.restopos.dto.CancelRequest;
import com.nexora.restopos.dto.CuentaCreateRequest;
import com.nexora.restopos.dto.TicketEmailRequest;
import com.nexora.restopos.model.Cuenta;
import com.nexora.restopos.model.User;
import com.nexora.restopos.service.CuentaService;
import com.nexora.restopos.service.EmailService;
import com.nexora.restopos.service.EscPosTicketService;
import com.nexora.restopos.service.TicketPdfService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * Controlador de cuentas (cobro de una orden, total/por comensal/personalizada) y su ticket,
 * expuesto bajo {@code /api/orders/{ordenId}/accounts} y {@code /api/accounts}.
 */
@RestController
@RequiredArgsConstructor
public class CuentaController {

    private final CuentaService cuentaService;
    private final com.nexora.restopos.service.OpinionService opinionService;
    private final TicketPdfService ticketPdfService;
    private final EscPosTicketService escPosTicketService;
    private final EmailService emailService;
    private final com.nexora.restopos.service.ImpresionCuentaPolicy impresionCuentaPolicy;

    @PostMapping("/api/orders/{ordenId}/accounts")
    @PreAuthorize("@sectionAccess.checkAction('ORDERS', 'GENERAR_CUENTA')")
    public ResponseEntity<ApiResponse<Cuenta>> crear(@PathVariable Long ordenId, @Valid @RequestBody CuentaCreateRequest req,
                                                      @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(cuentaService.crearEnCaja(ordenId, req, actor), "Cuenta generada"));
    }

    @GetMapping("/api/orders/{ordenId}/accounts")
    @PreAuthorize("@sectionAccess.check('ORDERS')")
    public ResponseEntity<ApiResponse<List<Cuenta>>> listByOrden(@PathVariable Long ordenId, @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(cuentaService.findAllByOrden(ordenId, actor), null));
    }

    /** Enlace y QR "califica tu visita" de una cuenta de mesa, para mostrarlo en pantalla. */
    @GetMapping("/api/accounts/{id}/opinion-qr")
    @PreAuthorize("@sectionAccess.check('ORDERS')")
    public ResponseEntity<ApiResponse<com.nexora.restopos.dto.OpinionDtos.EnlaceQr>> opinionQr(@PathVariable Long id, @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(opinionService.enlaceQr(cuentaService.findById(id, actor))));
    }

    @GetMapping("/api/accounts/{id}")
    @PreAuthorize("@sectionAccess.check('ORDERS')")
    public ResponseEntity<ApiResponse<Cuenta>> get(@PathVariable Long id, @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(cuentaService.findById(id, actor), null));
    }

    @PostMapping("/api/accounts/{id}/cancel")
    @PreAuthorize("@sectionAccess.checkAction('ORDERS', 'CANCELAR_CUENTA')")
    public ResponseEntity<ApiResponse<Void>> cancelar(@PathVariable Long id, @RequestBody(required = false) CancelRequest req,
                                                       @AuthenticationPrincipal User actor) {
        cuentaService.cancelar(id, req != null ? req.getMotivo() : null, actor);
        return ResponseEntity.ok(ApiResponse.ok(null, "Cuenta cancelada"));
    }

    @GetMapping("/api/accounts/{id}/ticket")
    @PreAuthorize("@sectionAccess.check('ORDERS')")
    public ResponseEntity<byte[]> ticket(@PathVariable Long id, @AuthenticationPrincipal User actor) {
        Cuenta cuenta = cuentaService.findById(id, actor);
        impresionCuentaPolicy.assertPuedeImprimir(cuenta, actor);
        byte[] pdf = ticketPdfService.generate(cuenta);
        String folio = cuenta.getTicketFolio() != null ? cuenta.getTicketFolio() : String.valueOf(cuenta.getId());
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"ticket-" + folio + ".pdf\"")
                .body(pdf);
    }

    /**
     * Arma el ticket de una cuenta ya cobrada en formato ESC/POS, listo para que el navegador
     * se lo pase directo a QZ Tray (ver {@link EscPosTicketService} para el porqué del
     * formato). Requiere acceso a {@code ORDERS} o {@code SALES}: se usa tanto al cobrar
     * (Detalle de orden) como al reimprimir desde el módulo de Ventas.
     */
    @GetMapping("/api/accounts/{id}/ticket-escpos")
    @PreAuthorize("@sectionAccess.checkAny('ORDERS', 'SALES')")
    public ResponseEntity<ApiResponse<String>> ticketEscPos(@PathVariable Long id,
                                                            @RequestParam(defaultValue = "1") int copias,
                                                            @RequestParam(defaultValue = "true") boolean abrirCajon,
                                                            @RequestParam(defaultValue = "false") boolean soloCajon,
                                                            @RequestParam(defaultValue = "58") int ancho,
                                                            @AuthenticationPrincipal User actor) {
        Cuenta cuenta = cuentaService.findById(id, actor);
        if (!soloCajon) impresionCuentaPolicy.assertPuedeImprimir(cuenta, actor);
        // soloCajon: al cobrar ya no se imprime ticket, solo se abre el cajón si hubo efectivo.
        // abrirCajon=false: reimpresión después de cobrar, sin volver a abrir el cajón.
        String hex = soloCajon ? escPosTicketService.soloCajon(cuenta) : escPosTicketService.build(cuenta, copias, abrirCajon, ancho);
        return ResponseEntity.ok(ApiResponse.ok(hex));
    }

    /**
     * Igual que {@link #ticketEscPos}, pero cada copia por separado: el frontend manda cada una
     * como un trabajo de impresión distinto para que la impresora corte entre copias.
     */
    @GetMapping("/api/accounts/{id}/ticket-escpos-copias")
    @PreAuthorize("@sectionAccess.checkAnyAction('ORDERS:IMPRIMIR_CUENTA', 'SALES:REIMPRIMIR')")
    public ResponseEntity<ApiResponse<java.util.List<String>>> ticketEscPosCopias(@PathVariable Long id,
                                                                                  @RequestParam(defaultValue = "1") int copias,
                                                                                  @RequestParam(defaultValue = "true") boolean abrirCajon,
                                                                                  @RequestParam(defaultValue = "58") int ancho,
                                                                                  @AuthenticationPrincipal User actor) {
        Cuenta cuenta = cuentaService.findById(id, actor);
        impresionCuentaPolicy.assertPuedeImprimir(cuenta, actor);
        return ResponseEntity.ok(ApiResponse.ok(escPosTicketService.buildCopias(cuenta, copias, abrirCajon, ancho)));
    }

    /** Una sola copia de la cuenta (ESC/POS hex): {@code copia} = CLIENTE o COMERCIO. */
    @GetMapping("/api/accounts/{id}/ticket-escpos-recibo")
    @PreAuthorize("@sectionAccess.checkAnyAction('ORDERS:IMPRIMIR_CUENTA', 'SALES:REIMPRIMIR')")
    public ResponseEntity<ApiResponse<String>> ticketEscPosRecibo(@PathVariable Long id,
                                                                  @RequestParam(defaultValue = "CLIENTE") String copia,
                                                                  @RequestParam(defaultValue = "58") int ancho,
                                                                  @AuthenticationPrincipal User actor) {
        Cuenta cuenta = cuentaService.findById(id, actor);
        impresionCuentaPolicy.assertPuedeImprimir(cuenta, actor);
        return ResponseEntity.ok(ApiResponse.ok(escPosTicketService.buildRecibo(cuenta, copia, ancho)));
    }

    @PostMapping("/api/accounts/{id}/ticket/email")
    @PreAuthorize("@sectionAccess.check('ORDERS')")
    public ResponseEntity<ApiResponse<Void>> emailTicket(@PathVariable Long id, @Valid @RequestBody TicketEmailRequest req,
                                                          @AuthenticationPrincipal User actor) {
        Cuenta cuenta = cuentaService.findById(id, actor);
        emailService.sendTicketEmail(cuenta, req.getEmail());
        return ResponseEntity.ok(ApiResponse.ok(null, "Ticket enviado"));
    }
}
