package com.nexora.restopos.dto;

import jakarta.validation.constraints.Future;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/** Ventanas de mantenimiento (ver MaintenanceWindowService). */
public final class MaintenanceDtos {

    private MaintenanceDtos() {}

    @Data
    public static class Create {
        @NotNull(message = "Elige el inicio")
        @Future(message = "El inicio debe ser en el futuro")
        private LocalDateTime startAt;

        @NotNull(message = "Elige el fin estimado")
        private LocalDateTime endAt;
    }

    @Data
    public static class Extend {
        @NotNull(message = "Elige la nueva hora de fin")
        private LocalDateTime endAt;
    }

    /** {@code phase}: SCHEDULED (todavía no empieza) o ACTIVE (en curso). */
    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class View {
        private Long id;
        private LocalDateTime startAt;
        private LocalDateTime endAt;
        private String phase;
    }
}
