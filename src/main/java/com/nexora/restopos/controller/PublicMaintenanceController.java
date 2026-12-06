package com.nexora.restopos.controller;

import com.nexora.restopos.dto.ApiResponse;
import com.nexora.restopos.dto.MaintenanceDtos;
import com.nexora.restopos.service.MaintenanceWindowService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Para el login (sin sesión): la ventana en curso o la próxima programada; data null si no hay. */
@RestController
@RequestMapping("/api/public/maintenance-window")
@RequiredArgsConstructor
public class PublicMaintenanceController {

    private final MaintenanceWindowService maintenanceWindowService;

    @GetMapping
    public ApiResponse<MaintenanceDtos.View> current() {
        return ApiResponse.ok(maintenanceWindowService.current().orElse(null));
    }
}
