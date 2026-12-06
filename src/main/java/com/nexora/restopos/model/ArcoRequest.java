package com.nexora.restopos.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.nexora.restopos.security.EncryptedStringConverter;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * Solicitud de derechos ARCO (Acceso, Rectificación, Cancelación, Oposición, Revocación,
 * Limitación; ver {@link ArcoRequestType}) sobre los datos personales que el sistema guarda de
 * alguien: un cliente de la página web de un restaurante (cuenta, direcciones, pedidos,
 * reservaciones, opiniones), alguien que pidió en caja (directorio de clientes) o el personal.
 * <p>
 * No está ligada a ninguna {@link Tienda}: el responsable es Nexora Systems (la plataforma), así
 * que solo SUPER_ADMIN las ve y las atiende.
 * <p>
 * Canales: {@link ArcoRequestChannel#WEB} (formulario público, hay que confirmar el correo con
 * el link que se manda antes de que corra el plazo), {@link ArcoRequestChannel#ACCOUNT} (desde la
 * cuenta del personal o del cliente de la página web, ya autenticado) e {@link
 * ArcoRequestChannel#IN_PERSON} (registrada por el SUPER_ADMIN para alguien verificado en persona).
 * A diferencia de Demo PV, el formulario público no exige tener cuenta: en un restaurante mucha
 * gente pide como invitado y también tiene derechos sobre sus datos; el link de confirmación ya
 * prueba que controla ese correo.
 * <p>
 * Plazo ({@code dueDate}): 20 días hábiles desde que se recibe formalmente, con una sola
 * extensión de otros 20 (ver {@link com.nexora.restopos.util.BusinessCalendar}).
 */
@Entity
@Table(name = "arco_requests")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class ArcoRequest {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "requester_name", nullable = false, length = 150)
    private String requesterName;

    // Null solo en solicitudes de mostrador de alguien sin correo.
    @Column(name = "requester_email", length = 150)
    private String requesterEmail;

    @Column(name = "requester_phone", length = 30)
    private String requesterPhone;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ArcoRequestType type;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 15)
    @Builder.Default
    private ArcoRequestStatus status = ArcoRequestStatus.PENDING;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    @Builder.Default
    private ArcoRequestChannel channel = ArcoRequestChannel.WEB;

    /** Lo que la persona escribió explicando su solicitud (opcional). */
    @Column(columnDefinition = "TEXT")
    private String details;

    // ── Representante (alguien actuando a nombre de otra persona) ──
    @Column(nullable = false)
    @Builder.Default
    private Boolean representative = false;

    @Column(name = "representative_name", length = 150)
    private String representativeName;

    /** Aceptó el aviso de privacidad al levantarla. */
    @Column(name = "privacy_notice_accepted", nullable = false)
    @Builder.Default
    private Boolean privacyNoticeAccepted = false;

    // ── Seguimiento por link ──
    /** SHA-256 del token del link de seguimiento (nunca se guarda el token en claro aquí). */
    @JsonIgnore
    @Column(name = "tracking_token_hash", length = 64, unique = true)
    private String trackingTokenHash;

    /** Copia cifrada del token, para volver a mandar el link (ej. al pedirle información). */
    @JsonIgnore
    @Convert(converter = EncryptedStringConverter.class)
    @Column(name = "tracking_token_enc", columnDefinition = "TEXT")
    private String trackingTokenEnc;

    // ── Recepción formal (arranca el plazo legal) ──
    @Column(name = "received_at")
    private LocalDateTime receivedAt;

    @Column(name = "email_verified_at")
    private LocalDateTime emailVerifiedAt;

    @Column(name = "due_date")
    private LocalDate dueDate;

    // ── Verificación de identidad ──
    @Column(name = "identity_verified_at")
    private LocalDateTime identityVerifiedAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "identity_method", length = 15)
    private ArcoIdentityMethod identityMethod;

    @JsonIgnore
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "identity_verified_by_user_id")
    private User identityVerifiedBy;

    @Column(name = "identity_notes", columnDefinition = "TEXT")
    private String identityNotes;

    // ── Solicitud de más información al titular ──
    @Column(name = "info_request", columnDefinition = "TEXT")
    private String infoRequest;

    /** 10 días hábiles desde que se pidió; si no responde a tiempo pasa a {@code NOT_FILED}. */
    @Column(name = "info_due")
    private LocalDate infoDue;

    @Column(name = "info_response", columnDefinition = "TEXT")
    private String infoResponse;

    // ── Extensión del plazo (una sola vez) ──
    @Column(nullable = false)
    @Builder.Default
    private Boolean extended = false;

    @Column(name = "extension_reason", columnDefinition = "TEXT")
    private String extensionReason;

    // ── Respuesta legal ──
    @Enumerated(EnumType.STRING)
    @Column(length = 15)
    private ArcoOutcome outcome;

    /** Obligatorio cuando el resultado es PARCIAL o IMPROCEDENTE. */
    @Column(name = "legal_basis", columnDefinition = "TEXT")
    private String legalBasis;

    @Column(name = "resolution_notes", columnDefinition = "TEXT")
    private String resolutionNotes;

    @Column(name = "resolved_at")
    private LocalDateTime resolvedAt;

    @JsonIgnore
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "resolved_by_user_id")
    private User resolvedBy;

    // ── Ejecución (solo si quedó APPROVED) ──
    /** 15 días hábiles desde que se aprobó. */
    @Column(name = "execution_due")
    private LocalDate executionDue;

    @Column(name = "executed_at")
    private LocalDateTime executedAt;

    @JsonIgnore
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "executed_by_user_id")
    private User executedBy;

    @Column(name = "execution_summary", columnDefinition = "TEXT")
    private String executionSummary;

    @CreationTimestamp
    @Column(name = "created_at")
    private LocalDateTime createdAt;

    /** Cuenta del personal con ese correo (si la hay). Alimenta "Mis solicitudes ARCO" del personal. */
    @JsonIgnore
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "requester_user_id")
    private User requesterUser;

    /** Cliente de la página web que la levantó desde su cuenta. Alimenta su "Mis solicitudes ARCO". */
    @JsonIgnore
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "requester_cliente_id")
    private Cliente requesterCliente;

    /** Quién la registró en mostrador (canal IN_PERSON). */
    @JsonIgnore
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "created_by_user_id")
    private User createdBy;
}
