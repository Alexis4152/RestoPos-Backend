package com.nexora.restopos.controller;

import com.nexora.restopos.dto.ApiResponse;
import com.nexora.restopos.model.CostoEnvio;
import com.nexora.restopos.model.User;
import com.nexora.restopos.service.CostoEnvioService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;

/**
 * Costos de envío a domicilio de la tienda, bajo {@code /api/costos-envio}. Los consulta quien
 * captura pedidos (para elegir cuál aplica); agregarlos, editarlos, activarlos, elegir el
 * predeterminado y borrarlos es de admin o superior (Datos de la tienda).
 */
@RestController
@RequestMapping("/api/costos-envio")
@RequiredArgsConstructor
public class CostoEnvioController {

    private final CostoEnvioService costoEnvioService;

    /** Cuerpo de alta y edición: {"nombre": "Zona norte", "costo": 50}. */
    public record CostoEnvioRequest(String nombre, BigDecimal costo) {}

    @GetMapping
    @PreAuthorize("@sectionAccess.checkAny('ORDERS', 'TAKEAWAY', 'DELIVERY')")
    public ResponseEntity<ApiResponse<List<CostoEnvio>>> listar(@AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(costoEnvioService.listar(actor)));
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERVISOR', 'SUPER_ADMIN')")
    public ResponseEntity<ApiResponse<CostoEnvio>> crear(@RequestBody CostoEnvioRequest req, @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(costoEnvioService.crear(req.nombre(), req.costo(), actor), "Costo de envío agregado"));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERVISOR', 'SUPER_ADMIN')")
    public ResponseEntity<ApiResponse<CostoEnvio>> editar(@PathVariable Long id, @RequestBody CostoEnvioRequest req,
                                                          @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(costoEnvioService.editar(id, req.nombre(), req.costo(), actor), "Costo de envío actualizado"));
    }

    /** {"activo": false} lo deja de ofrecer al capturar pedidos; {"activo": true} lo vuelve a ofrecer. */
    @PatchMapping("/{id}/activo")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERVISOR', 'SUPER_ADMIN')")
    public ResponseEntity<ApiResponse<CostoEnvio>> activo(@PathVariable Long id, @RequestBody java.util.Map<String, Boolean> body,
                                                          @AuthenticationPrincipal User actor) {
        boolean activo = Boolean.TRUE.equals(body.get("activo"));
        return ResponseEntity.ok(ApiResponse.ok(costoEnvioService.cambiarActivo(id, activo, actor), activo ? "Costo activado" : "Costo desactivado"));
    }

    @PatchMapping("/{id}/predeterminado")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERVISOR', 'SUPER_ADMIN')")
    public ResponseEntity<ApiResponse<CostoEnvio>> predeterminado(@PathVariable Long id, @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(costoEnvioService.predeterminar(id, actor), "Costo predeterminado actualizado"));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERVISOR', 'SUPER_ADMIN')")
    public ResponseEntity<ApiResponse<Void>> borrar(@PathVariable Long id, @AuthenticationPrincipal User actor) {
        costoEnvioService.borrar(id, actor);
        return ResponseEntity.ok(ApiResponse.ok(null, "Costo de envío borrado"));
    }
}
