package com.nexora.restopos.controller;

import com.nexora.restopos.dto.ApiResponse;
import com.nexora.restopos.dto.ModificadorGrupoCopiableView;
import com.nexora.restopos.dto.ModificadorGrupoRequest;
import com.nexora.restopos.model.ModificadorGrupo;
import com.nexora.restopos.model.User;
import com.nexora.restopos.service.ModificadorGrupoService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * Grupos de modificadores de un producto (ej. "Término de cocción", "Extras"), expuestos bajo
 * {@code /api/products/{productoId}/modificador-grupos} (listar/crear) y
 * {@code /api/modificador-grupos/{id}} (editar/eliminar). La lectura está disponible desde
 * {@code MENU} (administración del catálogo) y {@code ORDERS}/{@code TAKEAWAY} (toma de
 * órdenes, para saber qué mostrarle al mesero al agregar el producto); la escritura, a un
 * nivel de administrador (ADMIN, o SUPER_ADMIN/SUPERVISOR actuando sobre una tienda elegida).
 */
@RestController
@RequiredArgsConstructor
public class ModificadorGrupoController {

    private final ModificadorGrupoService modificadorGrupoService;
    private final com.nexora.restopos.service.AuditoriaService auditoriaService;

    @GetMapping("/api/products/{productoId}/modificador-grupos")
    @PreAuthorize("@sectionAccess.checkAny('MENU', 'ORDERS', 'TAKEAWAY')")
    public ResponseEntity<ApiResponse<List<ModificadorGrupo>>> list(@PathVariable Long productoId,
                                                                     @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(modificadorGrupoService.findAllByProducto(productoId, actor), null));
    }

    /** Grupos de otros productos de la misma categoría, para copiarlos a este — ver ModificadorGrupoService#findCopiablesDeLaMismaCategoria. */
    @GetMapping("/api/products/{productoId}/modificador-grupos/copiables")
    @PreAuthorize("@sectionAccess.checkAction('MENU', 'EDITAR')")
    public ResponseEntity<ApiResponse<List<ModificadorGrupoCopiableView>>> copiables(@PathVariable Long productoId,
                                                                                      @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(modificadorGrupoService.findCopiablesDeLaMismaCategoria(productoId, actor), null));
    }

    @PostMapping("/api/products/{productoId}/modificador-grupos")
    @PreAuthorize("@sectionAccess.checkAction('MENU', 'EDITAR')")
    public ResponseEntity<ApiResponse<ModificadorGrupo>> create(@PathVariable Long productoId,
                                                                 @Valid @RequestBody ModificadorGrupoRequest req,
                                                                 @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(auditoriaService.registrar(actor, "GRUPO_MODIFICADORES_CREADO", "ModificadorGrupo", modificadorGrupoService.create(productoId, req, actor), null, req), "Grupo creado"));
    }

    /** Nuevo orden de los grupos del producto: lista con los ids de todos sus grupos activos, el primero arriba. */
    @PutMapping("/api/products/{productoId}/modificador-grupos/orden")
    @PreAuthorize("@sectionAccess.checkAction('MENU', 'EDITAR')")
    public ResponseEntity<ApiResponse<List<ModificadorGrupo>>> reordenar(@PathVariable Long productoId,
                                                                          @RequestBody List<Long> grupoIds,
                                                                          @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(modificadorGrupoService.reordenar(productoId, grupoIds, actor), "Orden guardado"));
    }

    @PutMapping("/api/modificador-grupos/{id}")
    @PreAuthorize("@sectionAccess.checkAction('MENU', 'EDITAR')")
    public ResponseEntity<ApiResponse<ModificadorGrupo>> update(@PathVariable Long id,
                                                                 @Valid @RequestBody ModificadorGrupoRequest req,
                                                                 @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(auditoriaService.registrar(actor, "GRUPO_MODIFICADORES_EDITADO", "ModificadorGrupo", modificadorGrupoService.update(id, req, actor), null, req), "Grupo actualizado"));
    }

    /** Grupo de Extras: cambiar el precio de un extra desde la toma de orden (se guarda en el platillo). */
    @PatchMapping("/api/modificador-opciones/{id}/precio")
    @PreAuthorize("@sectionAccess.checkAny('MENU', 'ORDERS', 'TAKEAWAY')")
    public ResponseEntity<ApiResponse<com.nexora.restopos.model.ModificadorOpcion>> cambiarPrecioExtra(
            @PathVariable Long id, @Valid @RequestBody com.nexora.restopos.dto.ExtrasVentaDtos.Precio req,
            @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(modificadorGrupoService.cambiarPrecioExtra(id, req, actor), "Precio guardado"));
    }

    /** Supervisor, al tomar la orden: nombre y precio nuevos de una opción ({"nombre", "precioExtra"}). */
    @PatchMapping("/api/modificador-opciones/{id}")
    @PreAuthorize("@sectionAccess.checkAction('ORDERS', 'OPCIONES')")
    public ResponseEntity<ApiResponse<com.nexora.restopos.model.ModificadorOpcion>> editarOpcionVenta(
            @PathVariable Long id, @RequestBody com.nexora.restopos.dto.ExtrasVentaDtos.Opcion req,
            @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(modificadorGrupoService.editarOpcionVenta(id, req, actor), "Opción guardada"));
    }

    /** Supervisor, al tomar la orden: quita la opción del platillo (ya no se ofrece). */
    @DeleteMapping("/api/modificador-opciones/{id}")
    @PreAuthorize("@sectionAccess.checkAction('ORDERS', 'OPCIONES')")
    public ResponseEntity<ApiResponse<Void>> quitarOpcionVenta(@PathVariable Long id, @AuthenticationPrincipal User actor) {
        modificadorGrupoService.quitarOpcionVenta(id, actor);
        return ResponseEntity.ok(ApiResponse.ok(null, "Opción quitada"));
    }

    /** Grupo de Extras: agregar un extra nuevo (nombre y precio) desde la toma de orden. */
    @PostMapping("/api/modificador-grupos/{id}/extras")
    @PreAuthorize("@sectionAccess.checkAny('MENU', 'ORDERS', 'TAKEAWAY')")
    public ResponseEntity<ApiResponse<com.nexora.restopos.model.ModificadorOpcion>> agregarExtra(
            @PathVariable Long id, @Valid @RequestBody com.nexora.restopos.dto.ExtrasVentaDtos.Nuevo req,
            @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(modificadorGrupoService.agregarExtra(id, req, actor), "Extra agregado"));
    }

    @DeleteMapping("/api/modificador-grupos/{id}")
    @PreAuthorize("@sectionAccess.checkAction('MENU', 'EDITAR')")
    public ResponseEntity<ApiResponse<Void>> delete(@PathVariable Long id, @AuthenticationPrincipal User actor) {
        Object antesBorrado = com.nexora.restopos.service.AuditoriaService.mapa("grupo", modificadorGrupoService.findById(id, actor).getNombre());
        modificadorGrupoService.delete(id, actor);
        auditoriaService.log(actor, "GRUPO_MODIFICADORES_ELIMINADO", "ModificadorGrupo", id, antesBorrado, null, null);
        return ResponseEntity.ok(ApiResponse.ok(null, "Grupo eliminado"));
    }
}
