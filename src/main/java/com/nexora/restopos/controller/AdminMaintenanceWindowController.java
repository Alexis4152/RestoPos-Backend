package com.nexora.restopos.controller;

import com.nexora.restopos.dto.ApiResponse;
import com.nexora.restopos.dto.MaintenanceDtos;
import com.nexora.restopos.model.User;
import com.nexora.restopos.service.MaintenanceWindowService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/** Programar, prolongar, terminar y cancelar ventanas de mantenimiento: solo SUPER_ADMIN. */
@RestController
@RequestMapping("/api/admin/maintenance-windows")
@RequiredArgsConstructor
@PreAuthorize("hasRole('SUPER_ADMIN')")
public class AdminMaintenanceWindowController {

    private final MaintenanceWindowService maintenanceWindowService;

    @GetMapping("/current")
    public ApiResponse<MaintenanceDtos.View> current() {
        return ApiResponse.ok(maintenanceWindowService.current().orElse(null));
    }

    @PostMapping
    public ApiResponse<MaintenanceDtos.View> schedule(@Valid @RequestBody MaintenanceDtos.Create req, @AuthenticationPrincipal User actor) {
        return ApiResponse.ok(maintenanceWindowService.schedule(req, actor), "Ventana de mantenimiento programada");
    }

    @PutMapping("/{id}/extend")
    public ApiResponse<MaintenanceDtos.View> extend(@PathVariable Long id, @Valid @RequestBody MaintenanceDtos.Extend req,
                                                    @AuthenticationPrincipal User actor) {
        return ApiResponse.ok(maintenanceWindowService.extend(id, req, actor), "Ventana de mantenimiento prolongada");
    }

    @PutMapping("/{id}/finish")
    public ApiResponse<MaintenanceDtos.View> finish(@PathVariable Long id, @AuthenticationPrincipal User actor) {
        return ApiResponse.ok(maintenanceWindowService.finishNow(id, actor), "Mantenimiento terminado");
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> cancel(@PathVariable Long id, @AuthenticationPrincipal User actor) {
        maintenanceWindowService.cancel(id, actor);
        return ApiResponse.ok(null, "Ventana de mantenimiento cancelada");
    }
}
