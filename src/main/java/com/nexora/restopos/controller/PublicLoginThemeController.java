package com.nexora.restopos.controller;

import com.nexora.restopos.dto.ApiResponse;
import com.nexora.restopos.dto.LoginThemeView;
import com.nexora.restopos.service.LoginThemeService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Lo consulta {@code Login.jsx} sin sesión (ver {@code SecurityConfig}, {@code /api/public/**})
 * para saber si muestra el tema de temporada del mes o el diseño sin adornos.
 */
@RestController
@RequestMapping("/api/public/login-theme")
@RequiredArgsConstructor
public class PublicLoginThemeController {

    private final LoginThemeService loginThemeService;

    @GetMapping
    public ApiResponse<LoginThemeView> current() {
        return ApiResponse.ok(loginThemeService.get());
    }
}
