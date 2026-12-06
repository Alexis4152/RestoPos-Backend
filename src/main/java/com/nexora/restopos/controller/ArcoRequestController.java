package com.nexora.restopos.controller;

import com.nexora.restopos.dto.ApiResponse;
import com.nexora.restopos.dto.ArcoDtos;
import com.nexora.restopos.model.User;
import com.nexora.restopos.service.ArcoRequestService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** "Mis solicitudes ARCO" del personal (cualquier rol): cada quien ve y levanta solo las suyas. */
@RestController
@RequestMapping("/api/arco-requests")
@RequiredArgsConstructor
public class ArcoRequestController {

    private final ArcoRequestService arcoRequestService;

    @GetMapping("/mine")
    public ApiResponse<List<ArcoDtos.View>> mine(@AuthenticationPrincipal User actor) {
        return ApiResponse.ok(arcoRequestService.listMine(actor));
    }

    @PostMapping
    public ApiResponse<Void> create(@Valid @RequestBody ArcoDtos.Create req, @AuthenticationPrincipal User actor) {
        arcoRequestService.createOwn(req, actor);
        return ApiResponse.ok(null, "Tu solicitud fue enviada");
    }

    @PostMapping("/{id}/answer-info")
    public ApiResponse<ArcoDtos.View> answerInfo(@PathVariable Long id, @Valid @RequestBody ArcoDtos.InfoAnswer req,
                                                 @AuthenticationPrincipal User actor) {
        return ApiResponse.ok(arcoRequestService.answerInfoMine(id, req, actor), "Tu respuesta fue enviada");
    }
}
