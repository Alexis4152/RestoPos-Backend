package com.nexora.restopos.dto;

import com.nexora.restopos.model.ArcoIdentityMethod;
import com.nexora.restopos.model.ArcoOutcome;
import com.nexora.restopos.model.ArcoRequestType;
import jakarta.validation.constraints.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** Peticiones y respuestas de las solicitudes de derechos ARCO (ver ArcoRequestService). */
public final class ArcoDtos {

    private ArcoDtos() {}

    /**
     * Levantar una solicitud. Formulario público: nombre y correo obligatorios (se confirma el
     * correo con un link). Desde una cuenta (personal o cliente de la página web): nombre y correo
     * se toman de la cuenta y se ignoran aquí; si el tipo exige identidad fuerte, {@code password}
     * es obligatoria.
     */
    @Data
    public static class Create {
        @Size(max = 150, message = "El nombre no puede tener más de 150 caracteres")
        private String requesterName;

        @Email(message = "Correo inválido")
        @Size(max = 150, message = "El correo no puede tener más de 150 caracteres")
        private String requesterEmail;

        @Pattern(regexp = "[0-9]{10}", message = "El teléfono debe tener 10 dígitos")
        private String requesterPhone;

        @NotNull(message = "Elige qué tipo de solicitud quieres hacer")
        private ArcoRequestType type;

        @Size(max = 2000, message = "El detalle no puede tener más de 2000 caracteres")
        private String details;

        private Boolean representative;

        @Size(max = 150, message = "El nombre no puede tener más de 150 caracteres")
        private String representativeName;

        private String password;

        @AssertTrue(message = "Debes aceptar el aviso de privacidad")
        private boolean acceptPrivacyNotice;
    }

    /** Registrar en mostrador (SUPER_ADMIN) a alguien verificado en persona, con o sin cuenta. */
    @Data
    public static class InPersonCreate {
        @NotBlank(message = "El nombre es obligatorio")
        @Size(max = 150, message = "El nombre no puede tener más de 150 caracteres")
        private String requesterName;

        @Email(message = "Correo inválido")
        @Size(max = 150, message = "El correo no puede tener más de 150 caracteres")
        private String requesterEmail;

        @Pattern(regexp = "[0-9]{10}", message = "El teléfono debe tener 10 dígitos")
        private String requesterPhone;

        @NotNull(message = "Elige qué tipo de solicitud quiere hacer")
        private ArcoRequestType type;

        @Size(max = 2000, message = "El detalle no puede tener más de 2000 caracteres")
        private String details;

        private Boolean representative;

        @Size(max = 150, message = "El nombre no puede tener más de 150 caracteres")
        private String representativeName;

        @NotBlank(message = "Explica cómo verificaste su identidad")
        @Size(max = 500, message = "La nota no puede tener más de 500 caracteres")
        private String identityNotes;
    }

    @Data
    public static class VerifyIdentity {
        @NotNull(message = "Elige cómo verificaste su identidad")
        private ArcoIdentityMethod method;

        @NotBlank(message = "Explica cómo la verificaste")
        @Size(max = 500, message = "No puede tener más de 500 caracteres")
        private String notes;
    }

    @Data
    public static class InfoRequest {
        @NotBlank(message = "Explica qué información necesitas")
        @Size(max = 1000, message = "No puede tener más de 1000 caracteres")
        private String infoRequest;
    }

    @Data
    public static class InfoAnswer {
        @NotBlank(message = "Escribe tu respuesta")
        @Size(max = 2000, message = "No puede tener más de 2000 caracteres")
        private String answer;
    }

    @Data
    public static class Extend {
        @NotBlank(message = "Explica por qué necesitas más plazo")
        @Size(max = 1000, message = "No puede tener más de 1000 caracteres")
        private String reason;
    }

    /** Respuesta legal: procede, procede en parte o es improcedente ({@code legalBasis} obligatorio si no procede del todo). */
    @Data
    public static class Respond {
        @NotNull(message = "Elige el resultado")
        private ArcoOutcome outcome;

        @Size(max = 2000, message = "No puede tener más de 2000 caracteres")
        private String legalBasis;

        @NotBlank(message = "Explica tu respuesta (queda como constancia)")
        @Size(max = 2000, message = "No puede tener más de 2000 caracteres")
        private String notes;
    }

    @Data
    public static class Execute {
        @NotBlank(message = "Describe qué hiciste (queda como constancia)")
        @Size(max = 2000, message = "No puede tener más de 2000 caracteres")
        private String summary;
    }

    /** Aceptación de Términos y Aviso de privacidad del personal al entrar (POST /api/auth/accept-legal-terms). */
    @Data
    public static class AcceptLegalTerms {
        @AssertTrue(message = "Debes aceptar los Términos y condiciones")
        private boolean acceptTerms;

        @AssertTrue(message = "Debes confirmar que leíste el Aviso de privacidad")
        private boolean acceptPrivacyNotice;
    }

    /** Una solicitud completa: para el SUPER_ADMIN, "Mis solicitudes" y el seguimiento por link. */
    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class View {
        private Long id;
        private String requesterName;
        private String requesterEmail;
        private String requesterPhone;
        private String type;
        private String status;
        private String channel;
        private String details;
        private Boolean representative;
        private String representativeName;
        /** Restaurante del cliente de la página web que la levantó desde su cuenta (null en los demás canales). */
        private String clienteTienda;

        private LocalDateTime createdAt;
        private LocalDateTime receivedAt;
        private LocalDateTime emailVerifiedAt;
        private LocalDate dueDate;

        private LocalDateTime identityVerifiedAt;
        private String identityMethod;
        private String identityNotes;

        private String infoRequest;
        private LocalDate infoDue;
        private String infoResponse;

        private Boolean extended;
        private String extensionReason;

        private String outcome;
        private String legalBasis;
        private String resolutionNotes;
        private LocalDateTime resolvedAt;
        private String resolvedByName;

        private LocalDate executionDue;
        private LocalDateTime executedAt;
        private String executedByName;
        private String executionSummary;

        private String createdByName;
    }
}
