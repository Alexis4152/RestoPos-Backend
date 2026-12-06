package com.nexora.restopos.controller;

import com.nexora.restopos.dto.ApiResponse;
import com.nexora.restopos.dto.ArcoDtos;
import com.nexora.restopos.service.ArcoRequestService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/**
 * Formulario público de derechos ARCO y seguimiento por link, sin sesión. Va bajo /api/public/**
 * (PublicRateLimitInterceptor): nadie lo puede usar para inundar de correos ni probar links al azar.
 */
@RestController
@RequestMapping("/api/public/arco-requests")
@RequiredArgsConstructor
public class PublicArcoController {

    private final ArcoRequestService arcoRequestService;

    @PostMapping
    public ApiResponse<Void> create(@Valid @RequestBody ArcoDtos.Create req) {
        arcoRequestService.createPublic(req);
        return ApiResponse.ok(null, "Revisa tu correo para confirmar tu solicitud");
    }

    /** Abrir el link confirma el correo (si faltaba) y regresa cómo va la solicitud. */
    @GetMapping("/track/{token}")
    public ApiResponse<ArcoDtos.View> track(@PathVariable String token) {
        return ApiResponse.ok(arcoRequestService.trackByToken(token));
    }

    @PostMapping("/track/{token}/answer-info")
    public ApiResponse<ArcoDtos.View> answerInfo(@PathVariable String token, @Valid @RequestBody ArcoDtos.InfoAnswer req) {
        return ApiResponse.ok(arcoRequestService.answerInfoByToken(token, req), "Tu respuesta fue enviada");
    }
}
