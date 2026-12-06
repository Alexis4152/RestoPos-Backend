package com.nexora.restopos.controller;

import com.nexora.restopos.dto.ApiResponse;
import com.nexora.restopos.dto.ArcoDtos;
import com.nexora.restopos.model.ArcoRequestStatus;
import com.nexora.restopos.model.User;
import com.nexora.restopos.service.ArcoRequestService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** Atención de las solicitudes ARCO: solo SUPER_ADMIN (el responsable es la plataforma, no un restaurante). */
@RestController
@RequestMapping("/api/admin/arco-requests")
@RequiredArgsConstructor
@PreAuthorize("hasRole('SUPER_ADMIN')")
public class AdminArcoRequestController {

    private final ArcoRequestService arcoRequestService;

    @GetMapping
    public ApiResponse<List<ArcoDtos.View>> list(@RequestParam(required = false) ArcoRequestStatus status) {
        return ApiResponse.ok(arcoRequestService.list(status));
    }

    @GetMapping("/pending-count")
    public ApiResponse<Long> pendingCount() {
        return ApiResponse.ok(arcoRequestService.countPending());
    }

    @GetMapping("/{id}")
    public ApiResponse<ArcoDtos.View> get(@PathVariable Long id) {
        return ApiResponse.ok(arcoRequestService.getById(id));
    }

    @PostMapping("/in-person")
    public ApiResponse<ArcoDtos.View> createInPerson(@Valid @RequestBody ArcoDtos.InPersonCreate req, @AuthenticationPrincipal User actor) {
        return ApiResponse.ok(arcoRequestService.createInPerson(req, actor), "Solicitud registrada");
    }

    @PostMapping("/{id}/verify-identity")
    public ApiResponse<ArcoDtos.View> verifyIdentity(@PathVariable Long id, @Valid @RequestBody ArcoDtos.VerifyIdentity req,
                                                     @AuthenticationPrincipal User actor) {
        return ApiResponse.ok(arcoRequestService.verifyIdentity(id, req, actor), "Identidad verificada");
    }

    @PostMapping("/{id}/request-info")
    public ApiResponse<ArcoDtos.View> requestInfo(@PathVariable Long id, @Valid @RequestBody ArcoDtos.InfoRequest req,
                                                  @AuthenticationPrincipal User actor) {
        return ApiResponse.ok(arcoRequestService.requestInfo(id, req, actor), "Se le pidió información al titular");
    }

    @PostMapping("/{id}/extend")
    public ApiResponse<ArcoDtos.View> extend(@PathVariable Long id, @Valid @RequestBody ArcoDtos.Extend req,
                                             @AuthenticationPrincipal User actor) {
        return ApiResponse.ok(arcoRequestService.extend(id, req, actor), "Plazo extendido");
    }

    @PostMapping("/{id}/respond")
    public ApiResponse<ArcoDtos.View> respond(@PathVariable Long id, @Valid @RequestBody ArcoDtos.Respond req,
                                              @AuthenticationPrincipal User actor) {
        return ApiResponse.ok(arcoRequestService.respond(id, req, actor), "Solicitud respondida");
    }

    @PostMapping("/{id}/execute")
    public ApiResponse<ArcoDtos.View> execute(@PathVariable Long id, @Valid @RequestBody ArcoDtos.Execute req,
                                              @AuthenticationPrincipal User actor) {
        return ApiResponse.ok(arcoRequestService.execute(id, req, actor), "Solicitud llevada a cabo y cerrada");
    }

    @GetMapping(value = "/{id}/constancia.pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    public ResponseEntity<byte[]> constancia(@PathVariable Long id) {
        return ResponseEntity.ok()
                .header("Content-Disposition", "inline; filename=\"constancia-arco-" + id + ".pdf\"")
                .body(arcoRequestService.constanciaPdf(id));
    }
}
