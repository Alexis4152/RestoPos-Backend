package com.nexora.restopos.controller;

import com.nexora.restopos.dto.ApiResponse;
import com.nexora.restopos.dto.ArcoDtos;
import com.nexora.restopos.model.Cliente;
import com.nexora.restopos.service.ArcoRequestService;
import com.nexora.restopos.service.ClienteService;
import com.nexora.restopos.service.PublicSiteService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** "Mis solicitudes ARCO" de un cliente con cuenta en la página web de un restaurante. */
@RestController
@RequestMapping("/api/public/r/{slug}/clientes/me/arco")
@RequiredArgsConstructor
public class ClienteArcoController {

    private static final String CLIENTE_HEADER = "X-Cliente-Token";

    private final ArcoRequestService arcoRequestService;
    private final ClienteService clienteService;
    private final PublicSiteService publicSiteService;

    private Cliente cliente(String slug, String token) {
        return clienteService.autenticar(publicSiteService.resolve(slug), token);
    }

    @GetMapping
    public ApiResponse<List<ArcoDtos.View>> mine(@PathVariable String slug,
                                                 @RequestHeader(value = CLIENTE_HEADER, required = false) String token) {
        return ApiResponse.ok(arcoRequestService.listMineCliente(cliente(slug, token)));
    }

    @PostMapping
    public ApiResponse<Void> create(@PathVariable String slug,
                                    @RequestHeader(value = CLIENTE_HEADER, required = false) String token,
                                    @Valid @RequestBody ArcoDtos.Create req) {
        arcoRequestService.createOwnCliente(req, cliente(slug, token));
        return ApiResponse.ok(null, "Tu solicitud fue enviada");
    }

    @PostMapping("/{id}/answer-info")
    public ApiResponse<ArcoDtos.View> answerInfo(@PathVariable String slug, @PathVariable Long id,
                                                 @RequestHeader(value = CLIENTE_HEADER, required = false) String token,
                                                 @Valid @RequestBody ArcoDtos.InfoAnswer req) {
        return ApiResponse.ok(arcoRequestService.answerInfoMineCliente(id, req, cliente(slug, token)), "Tu respuesta fue enviada");
    }
}
