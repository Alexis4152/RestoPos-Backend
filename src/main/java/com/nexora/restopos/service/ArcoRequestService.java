package com.nexora.restopos.service;

import com.nexora.restopos.dto.ArcoDtos;
import com.nexora.restopos.model.*;
import com.nexora.restopos.repository.*;
import com.nexora.restopos.util.BusinessCalendar;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Ciclo completo de una solicitud de derechos ARCO (ver {@link ArcoRequest} y el diagrama de
 * estados en {@link ArcoRequestStatus}). Se levanta por el formulario público, desde la cuenta
 * (personal o cliente de la página web) o en mostrador; la atiende el SUPER_ADMIN: verifica
 * identidad, pide información si hace falta, responde y la lleva a cabo.
 * <p>
 * Al llevarla a cabo, Acceso arma solo el resumen de los datos que hay de la persona y
 * Cancelación desactiva su cuenta del personal y anonimiza sus cuentas de cliente, sus fichas del
 * directorio y sus reservaciones. Los pedidos y cuentas cobradas no se tocan (obligación fiscal).
 * Los demás tipos los resuelve el SUPER_ADMIN a mano y describe qué hizo.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ArcoRequestService {

    private static final int RESPONSE_BUSINESS_DAYS = 20;
    private static final int INFO_RESPONSE_BUSINESS_DAYS = 10;
    private static final int EXECUTION_BUSINESS_DAYS = 15;
    private static final String BAJA = "Cliente dado de baja";
    private static final DateTimeFormatter DIA = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private final ArcoRequestRepository repository;
    private final UserRepository userRepository;
    private final ClienteRepository clienteRepository;
    private final ClienteSesionRepository clienteSesionRepository;
    private final ClienteDirectorioRepository directorioRepository;
    private final OrdenRepository ordenRepository;
    private final ReservacionRepository reservacionRepository;
    private final OpinionRepository opinionRepository;
    private final EmailService emailService;
    private final ArcoConstanciaPdfService constanciaPdfService;
    private final PasswordEncoder passwordEncoder;
    private final SecureRandom secureRandom = new SecureRandom();

    @Value("${app.frontend.url}")
    private String frontendUrl;

    // ── Alta ─────────────────────────────────────────────────────────────────────────────

    /**
     * Formulario público, sin sesión (canal WEB). Queda {@code PENDING_EMAIL} hasta que la persona
     * entra al link que se le manda: así nadie levanta una solicitud a nombre de un correo ajeno.
     */
    @Transactional
    public void createPublic(ArcoDtos.Create req) {
        String name = requireText(req.getRequesterName(), "Tu nombre es obligatorio");
        String email = requireText(req.getRequesterEmail(), "Tu correo es obligatorio").toLowerCase();
        validateRepresentative(req.getRepresentative(), req.getRepresentativeName());

        String rawToken = generateToken();
        ArcoRequest saved = repository.save(base(req)
                .requesterName(name)
                .requesterEmail(email)
                .channel(ArcoRequestChannel.WEB)
                .status(ArcoRequestStatus.PENDING_EMAIL)
                .trackingTokenHash(hash(rawToken))
                .trackingTokenEnc(rawToken)
                .requesterUser(userRepository.findFirstByEmailIgnoreCase(email).orElse(null))
                .build());
        log.info("Solicitud ARCO {} ({}) creada desde el formulario público, falta confirmar el correo", saved.getId(), saved.getType());
        emailService.sendArcoConfirmEmail(saved, trackingUrl(rawToken), email);
    }

    /** Desde la cuenta del personal (canal ACCOUNT): nombre y correo de la sesión; contraseña si es de identidad fuerte. */
    @Transactional
    public void createOwn(ArcoDtos.Create req, User actor) {
        validateRepresentative(req.getRepresentative(), req.getRepresentativeName());
        boolean strong = req.getType().needsStrongIdentity();
        if (strong && (req.getPassword() == null || !passwordEncoder.matches(req.getPassword(), actor.getPassword()))) {
            throw new IllegalArgumentException("Tu contraseña no es correcta");
        }
        ArcoRequest saved = repository.save(recibida(base(req), strong)
                .requesterName(actor.getName())
                .requesterEmail(actor.getEmail())
                .requesterUser(actor)
                .build());
        log.info("Solicitud ARCO {} ({}) creada desde la cuenta de {}", saved.getId(), saved.getType(), actor.getEmail());
        notifyAdminsNewRequest(saved);
    }

    /**
     * Desde la cuenta de un cliente de la página web (canal ACCOUNT). Pide el correo ya confirmado:
     * Cancelación y Acceso alcanzan todo lo que hay con ese correo en cualquier restaurante.
     */
    @Transactional
    public void createOwnCliente(ArcoDtos.Create req, Cliente cliente) {
        if (!Boolean.TRUE.equals(cliente.getEmailVerificado())) {
            throw new IllegalStateException("Confirma tu correo antes de hacer una solicitud sobre tus datos");
        }
        validateRepresentative(req.getRepresentative(), req.getRepresentativeName());
        boolean strong = req.getType().needsStrongIdentity();
        if (strong && (req.getPassword() == null || !passwordEncoder.matches(req.getPassword(), cliente.getPasswordHash()))) {
            throw new IllegalArgumentException("Tu contraseña no es correcta");
        }
        ArcoRequest saved = repository.save(recibida(base(req), strong)
                .requesterName(cliente.getNombre())
                .requesterEmail(cliente.getEmail())
                .requesterPhone(blankToNull(req.getRequesterPhone()) != null ? req.getRequesterPhone().trim() : digitos10(cliente.getTelefono()))
                .requesterCliente(cliente)
                .requesterUser(userRepository.findFirstByEmailIgnoreCase(cliente.getEmail()).orElse(null))
                .build());
        log.info("Solicitud ARCO {} ({}) creada desde la cuenta de cliente {}", saved.getId(), saved.getType(), cliente.getId());
        notifyAdminsNewRequest(saved);
    }

    /** Registrada en mostrador por el SUPER_ADMIN (canal IN_PERSON), identidad ya verificada. */
    @Transactional
    public ArcoDtos.View createInPerson(ArcoDtos.InPersonCreate req, User actor) {
        validateRepresentative(req.getRepresentative(), req.getRepresentativeName());
        String email = blankToNull(req.getRequesterEmail());
        if (email != null) email = email.toLowerCase();
        LocalDateTime now = LocalDateTime.now();
        String rawToken = generateToken();
        ArcoRequest saved = repository.save(ArcoRequest.builder()
                .requesterName(req.getRequesterName().trim())
                .requesterEmail(email)
                .requesterPhone(blankToNull(req.getRequesterPhone()))
                .type(req.getType())
                .details(blankToNull(req.getDetails()))
                .representative(Boolean.TRUE.equals(req.getRepresentative()))
                .representativeName(blankToNull(req.getRepresentativeName()))
                .privacyNoticeAccepted(true)
                .channel(ArcoRequestChannel.IN_PERSON)
                .status(ArcoRequestStatus.PENDING)
                .receivedAt(now)
                .dueDate(BusinessCalendar.addBusinessDays(now.toLocalDate(), RESPONSE_BUSINESS_DAYS))
                .trackingTokenHash(hash(rawToken))
                .trackingTokenEnc(rawToken)
                .requesterUser(email != null ? userRepository.findFirstByEmailIgnoreCase(email).orElse(null) : null)
                .identityVerifiedAt(now)
                .identityMethod(ArcoIdentityMethod.IN_PERSON)
                .identityVerifiedBy(actor)
                .identityNotes(req.getIdentityNotes().trim())
                .createdBy(actor)
                .build());
        log.info("Solicitud ARCO {} ({}) registrada en mostrador por {}", saved.getId(), saved.getType(), actor.getEmail());
        notifyAdminsNewRequest(saved);
        return toView(saved);
    }

    private ArcoRequest.ArcoRequestBuilder base(ArcoDtos.Create req) {
        return ArcoRequest.builder()
                .requesterPhone(blankToNull(req.getRequesterPhone()))
                .type(req.getType())
                .details(blankToNull(req.getDetails()))
                .representative(Boolean.TRUE.equals(req.getRepresentative()))
                .representativeName(blankToNull(req.getRepresentativeName()))
                .privacyNoticeAccepted(req.isAcceptPrivacyNotice());
    }

    /** Canal ACCOUNT: se recibe en el momento (la sesión ya prueba el correo) y, si dio su contraseña, la identidad queda verificada. */
    private ArcoRequest.ArcoRequestBuilder recibida(ArcoRequest.ArcoRequestBuilder b, boolean conContrasena) {
        LocalDateTime now = LocalDateTime.now();
        String rawToken = generateToken();
        b.channel(ArcoRequestChannel.ACCOUNT)
                .status(ArcoRequestStatus.PENDING)
                .receivedAt(now)
                .dueDate(BusinessCalendar.addBusinessDays(now.toLocalDate(), RESPONSE_BUSINESS_DAYS))
                .trackingTokenHash(hash(rawToken))
                .trackingTokenEnc(rawToken);
        if (conContrasena) {
            b.identityVerifiedAt(now)
                    .identityMethod(ArcoIdentityMethod.PASSWORD)
                    .identityNotes("Confirmó su contraseña al levantar la solicitud desde su cuenta.");
        }
        return b;
    }

    // ── Seguimiento por link (sin sesión) ───────────────────────────────────────────────

    /** Abrir el link de seguimiento confirma el correo si faltaba: arranca el plazo y se avisa al SUPER_ADMIN. */
    @Transactional
    public ArcoDtos.View trackByToken(String rawToken) {
        ArcoRequest entity = repository.findByTrackingTokenHash(hash(rawToken))
                .orElseThrow(() -> new IllegalArgumentException("El enlace no es válido o ya venció"));
        if (entity.getStatus() == ArcoRequestStatus.PENDING_EMAIL) {
            LocalDateTime now = LocalDateTime.now();
            entity.setEmailVerifiedAt(now);
            entity.setReceivedAt(now);
            entity.setDueDate(BusinessCalendar.addBusinessDays(now.toLocalDate(), RESPONSE_BUSINESS_DAYS));
            entity.setStatus(ArcoRequestStatus.PENDING);
            entity = repository.save(entity);
            log.info("Solicitud ARCO {} confirmó su correo, arranca el plazo legal", entity.getId());
            notifyAdminsNewRequest(entity);
        }
        return toView(entity);
    }

    @Transactional
    public ArcoDtos.View answerInfoByToken(String rawToken, ArcoDtos.InfoAnswer req) {
        ArcoRequest entity = repository.findByTrackingTokenHash(hash(rawToken))
                .orElseThrow(() -> new IllegalArgumentException("El enlace no es válido o ya venció"));
        return answerInfo(entity, req);
    }

    @Transactional
    public ArcoDtos.View answerInfoMine(Long id, ArcoDtos.InfoAnswer req, User actor) {
        ArcoRequest entity = findOrThrow(id);
        if (entity.getRequesterUser() == null || !entity.getRequesterUser().getId().equals(actor.getId())) {
            throw new AccessDeniedException("Esta solicitud no es tuya");
        }
        return answerInfo(entity, req);
    }

    @Transactional
    public ArcoDtos.View answerInfoMineCliente(Long id, ArcoDtos.InfoAnswer req, Cliente cliente) {
        ArcoRequest entity = findOrThrow(id);
        if (entity.getRequesterCliente() == null || !entity.getRequesterCliente().getId().equals(cliente.getId())) {
            throw new AccessDeniedException("Esta solicitud no es tuya");
        }
        return answerInfo(entity, req);
    }

    private ArcoDtos.View answerInfo(ArcoRequest entity, ArcoDtos.InfoAnswer req) {
        if (entity.getStatus() != ArcoRequestStatus.INFO_REQUESTED) {
            throw new IllegalStateException("Esta solicitud no está esperando información");
        }
        entity.setInfoResponse(req.getAnswer().trim());
        entity.setStatus(ArcoRequestStatus.PENDING);
        ArcoRequest saved = repository.save(entity);
        for (User admin : userRepository.findActiveSuperAdmins()) {
            emailService.sendArcoInfoAnsweredEmail(saved, adminLink(), admin.getEmail());
        }
        return toView(saved);
    }

    // ── Consulta ─────────────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<ArcoDtos.View> list(ArcoRequestStatus status) {
        return repository.search(status).stream().map(this::toView).toList();
    }

    @Transactional(readOnly = true)
    public long countPending() {
        return repository.countOpen();
    }

    @Transactional(readOnly = true)
    public List<ArcoDtos.View> listMine(User actor) {
        return repository.findByRequesterUserIdOrderByCreatedAtDesc(actor.getId()).stream().map(this::toView).toList();
    }

    @Transactional(readOnly = true)
    public List<ArcoDtos.View> listMineCliente(Cliente cliente) {
        return repository.findByRequesterClienteIdOrderByCreatedAtDesc(cliente.getId()).stream().map(this::toView).toList();
    }

    @Transactional(readOnly = true)
    public ArcoDtos.View getById(Long id) {
        return toView(findOrThrow(id));
    }

    @Transactional(readOnly = true)
    public byte[] constanciaPdf(Long id) {
        return constanciaPdfService.generate(findOrThrow(id));
    }

    // ── Atención (SUPER_ADMIN) ──────────────────────────────────────────────────────────

    @Transactional
    public ArcoDtos.View verifyIdentity(Long id, ArcoDtos.VerifyIdentity req, User actor) {
        ArcoRequest entity = findOrThrow(id);
        if (cerrada(entity)) throw new IllegalStateException("Esta solicitud ya está cerrada");
        entity.setIdentityVerifiedAt(LocalDateTime.now());
        entity.setIdentityMethod(req.getMethod());
        entity.setIdentityNotes(req.getNotes().trim());
        entity.setIdentityVerifiedBy(actor);
        return toView(repository.save(entity));
    }

    @Transactional
    public ArcoDtos.View requestInfo(Long id, ArcoDtos.InfoRequest req, User actor) {
        ArcoRequest entity = findOrThrow(id);
        if (entity.getStatus() != ArcoRequestStatus.PENDING) {
            throw new IllegalStateException("Solo se puede pedir información a una solicitud pendiente");
        }
        entity.setInfoRequest(req.getInfoRequest().trim());
        entity.setInfoDue(BusinessCalendar.addBusinessDays(LocalDate.now(), INFO_RESPONSE_BUSINESS_DAYS));
        entity.setStatus(ArcoRequestStatus.INFO_REQUESTED);
        ArcoRequest saved = repository.save(entity);
        String url = saved.getTrackingTokenEnc() != null ? trackingUrl(saved.getTrackingTokenEnc()) : null;
        emailService.sendArcoInfoRequestedEmail(saved, url, saved.getRequesterEmail());
        return toView(saved);
    }

    @Transactional
    public ArcoDtos.View extend(Long id, ArcoDtos.Extend req, User actor) {
        ArcoRequest entity = findOrThrow(id);
        if (Boolean.TRUE.equals(entity.getExtended())) {
            throw new IllegalStateException("Esta solicitud ya se extendió una vez; no se puede extender de nuevo");
        }
        if (entity.getDueDate() == null) throw new IllegalStateException("Esta solicitud todavía no tiene un plazo que extender");
        if (cerrada(entity)) throw new IllegalStateException("Esta solicitud ya está cerrada");
        entity.setDueDate(BusinessCalendar.addBusinessDays(entity.getDueDate(), RESPONSE_BUSINESS_DAYS));
        entity.setExtended(true);
        entity.setExtensionReason(req.getReason().trim());
        return toView(repository.save(entity));
    }

    /** Respuesta legal de una solicitud pendiente. Improcedente la cierra; si procede (todo o en parte) queda por llevarse a cabo. */
    @Transactional
    public ArcoDtos.View respond(Long id, ArcoDtos.Respond req, User actor) {
        ArcoRequest entity = findOrThrow(id);
        if (entity.getStatus() != ArcoRequestStatus.PENDING) {
            throw new IllegalStateException("Solo se puede responder una solicitud pendiente "
                    + "(si está esperando información, el titular debe responderla primero)");
        }
        if (entity.getType().needsStrongIdentity() && entity.getIdentityVerifiedAt() == null) {
            throw new IllegalStateException("Verifica la identidad de quien pide antes de responder este tipo de solicitud");
        }
        if (req.getOutcome() != ArcoOutcome.PROCEDENTE && (req.getLegalBasis() == null || req.getLegalBasis().isBlank())) {
            throw new IllegalArgumentException("Explica el motivo o fundamento cuando el resultado no es totalmente procedente");
        }
        entity.setOutcome(req.getOutcome());
        entity.setLegalBasis(blankToNull(req.getLegalBasis()));
        entity.setResolutionNotes(req.getNotes().trim());
        entity.setResolvedAt(LocalDateTime.now());
        entity.setResolvedBy(actor);
        if (req.getOutcome() == ArcoOutcome.IMPROCEDENTE) {
            entity.setStatus(ArcoRequestStatus.REJECTED);
        } else {
            entity.setStatus(ArcoRequestStatus.APPROVED);
            entity.setExecutionDue(BusinessCalendar.addBusinessDays(LocalDate.now(), EXECUTION_BUSINESS_DAYS));
        }
        ArcoRequest saved = repository.save(entity);
        log.info("Solicitud ARCO {} respondida: {} -> {}", saved.getId(), saved.getOutcome(), saved.getStatus());
        emailService.sendArcoRespondedEmail(saved, constanciaPdfService.generate(saved));
        return toView(saved);
    }

    /** Lleva a cabo una solicitud aprobada y la cierra (ver el Javadoc de la clase para lo que se hace solo). */
    @Transactional
    public ArcoDtos.View execute(Long id, ArcoDtos.Execute req, User actor) {
        ArcoRequest entity = findOrThrow(id);
        if (entity.getStatus() != ArcoRequestStatus.APPROVED) {
            throw new IllegalStateException("Solo se puede llevar a cabo una solicitud ya aprobada");
        }
        StringBuilder summary = new StringBuilder(req.getSummary().trim());
        if (entity.getType() == ArcoRequestType.CANCELLATION) {
            summary.append("\n\n[Automático] ").append(cancelar(entity));
        } else if (entity.getType() == ArcoRequestType.ACCESS) {
            summary.append("\n\n[Automático] ").append(resumenDatos(entity));
        }
        entity.setExecutedAt(LocalDateTime.now());
        entity.setExecutedBy(actor);
        entity.setExecutionSummary(summary.toString());
        entity.setStatus(ArcoRequestStatus.COMPLETED);
        ArcoRequest saved = repository.save(entity);
        log.info("Solicitud ARCO {} llevada a cabo y cerrada", saved.getId());
        emailService.sendArcoCompletedEmail(saved, constanciaPdfService.generate(saved));
        return toView(saved);
    }

    // ── Datos del titular ───────────────────────────────────────────────────────────────

    /** Cuentas de cliente del titular: la que levantó la solicitud y las que tienen su correo en cualquier restaurante. */
    private List<Cliente> clientesDe(ArcoRequest r) {
        Map<Long, Cliente> porId = new LinkedHashMap<>();
        if (r.getRequesterCliente() != null) porId.put(r.getRequesterCliente().getId(), r.getRequesterCliente());
        if (r.getRequesterEmail() != null) {
            for (Cliente c : clienteRepository.findByEmailIgnoreCase(r.getRequesterEmail())) porId.putIfAbsent(c.getId(), c);
        }
        return new ArrayList<>(porId.values());
    }

    /** Fichas del directorio de clientes (pedidos en caja) con el teléfono del titular. */
    private List<ClienteDirectorio> fichasDe(ArcoRequest r) {
        String tel = digitos10(r.getRequesterPhone());
        return tel == null ? List.of() : directorioRepository.findByTelefonoClave(tel);
    }

    private List<Reservacion> reservacionesDe(ArcoRequest r, List<Cliente> clientes) {
        Map<Long, Reservacion> porId = new LinkedHashMap<>();
        for (Cliente c : clientes) {
            for (Reservacion x : reservacionRepository.findByClienteIdOrEmailIgnoreCase(c.getId(), r.getRequesterEmail() != null ? r.getRequesterEmail() : c.getEmail())) {
                porId.putIfAbsent(x.getId(), x);
            }
        }
        if (clientes.isEmpty() && r.getRequesterEmail() != null) {
            for (Reservacion x : reservacionRepository.findByClienteIdOrEmailIgnoreCase(-1L, r.getRequesterEmail())) porId.putIfAbsent(x.getId(), x);
        }
        return new ArrayList<>(porId.values());
    }

    /** Acceso: resumen en texto de lo que hay de la persona (sale también en la constancia). */
    private String resumenDatos(ArcoRequest r) {
        StringBuilder sb = new StringBuilder("Datos encontrados en el sistema:");
        User u = r.getRequesterUser();
        if (u != null) {
            sb.append("\n- Cuenta del personal: ").append(u.getName()).append(" <").append(u.getEmail()).append(">");
            if (u.getRole() != null) sb.append(", rol ").append(u.getRole().getName());
            if (u.getTienda() != null) sb.append(", ").append(u.getTienda().getName());
        }
        List<Cliente> clientes = clientesDe(r);
        for (Cliente c : clientes) {
            sb.append("\n- Cuenta de cliente en ").append(c.getTienda().getName()).append(": ").append(c.getNombre())
                    .append(", tel. ").append(c.getTelefono()).append(", <").append(c.getEmail()).append(">");
            if (c.getDireccion() != null && !c.getDireccion().isBlank()) sb.append(", dirección: ").append(c.getDireccion());
            if (c.getCreatedAt() != null) sb.append(", registrada el ").append(c.getCreatedAt().format(DIA));
            sb.append("\n  · ").append(ordenRepository.countByClienteId(c.getId())).append(" pedido(s), ")
                    .append(reservacionRepository.countByClienteId(c.getId())).append(" reservación(es), ")
                    .append(opinionRepository.countByClienteId(c.getId())).append(" opinión(es)");
        }
        for (ClienteDirectorio f : fichasDe(r)) {
            sb.append("\n- Directorio de clientes de ").append(f.getTienda().getName()).append(": ").append(f.getNombre())
                    .append(", tel. ").append(f.getTelefono());
            if (f.getDireccion() != null && !f.getDireccion().isBlank()) sb.append(", dirección: ").append(f.getDireccion());
            sb.append(" (").append(ordenRepository.countByClienteDirectorioId(f.getId())).append(" pedido(s) en caja)");
        }
        long sueltas = reservacionesDe(r, clientes).stream().filter(x -> x.getCliente() == null).count();
        if (sueltas > 0) sb.append("\n- ").append(sueltas).append(" reservación(es) hechas como invitado con ese correo");
        if (u == null && clientes.isEmpty() && sb.indexOf("\n- ") < 0) sb.append("\n- No se encontraron datos con ese correo o teléfono.");
        sb.append("\nSe usan para preparar y entregar sus pedidos, sus reservaciones y su cuenta en la página web del restaurante.");
        return sb.toString();
    }

    /**
     * Cancelación: desactiva la cuenta del personal (nunca la de un SUPER_ADMIN), anonimiza las
     * cuentas de cliente (y cierra sus sesiones), borra sus fichas del directorio y anonimiza sus
     * reservaciones. Los pedidos y cuentas cobradas se conservan por obligación fiscal.
     */
    private String cancelar(ArcoRequest r) {
        List<String> hecho = new ArrayList<>();
        User u = r.getRequesterUser();
        if (u != null && Boolean.TRUE.equals(u.getIsActive())) {
            if (u.getRole() != null && "SUPER_ADMIN".equals(u.getRole().getName())) {
                hecho.add("La cuenta es de un super administrador: no se desactivó automáticamente.");
            } else {
                u.setIsActive(false);
                u.setDeletedAt(LocalDateTime.now());
                userRepository.save(u);
                hecho.add("Se desactivó su cuenta del personal.");
            }
        }
        List<Cliente> clientes = clientesDe(r);
        List<Reservacion> reservaciones = reservacionesDe(r, clientes);
        for (Cliente c : clientes) {
            clienteSesionRepository.deleteByClienteId(c.getId());
            String tienda = c.getTienda().getName();
            c.setNombre(BAJA);
            c.setTelefono("0000000000");
            c.setDireccion("—");
            c.setCalle(null);
            c.setColonia(null);
            c.setCodigoPostal(null);
            c.setEmail("baja-" + c.getId() + "@baja.invalid");
            c.setPasswordHash(passwordEncoder.encode(generateToken()));
            c.setIsActive(false);
            c.setEmailVerificado(false);
            clienteRepository.save(c);
            hecho.add("Se dio de baja y se anonimizó su cuenta de cliente en " + tienda + ".");
        }
        for (ClienteDirectorio f : fichasDe(r)) {
            String tienda = f.getTienda().getName();
            ordenRepository.desligarDirectorio(f.getId());
            directorioRepository.delete(f);
            hecho.add("Se borró su ficha del directorio de clientes de " + tienda + ".");
        }
        for (Reservacion x : reservaciones) {
            x.setNombre(BAJA);
            x.setTelefono("0000000000");
            x.setEmail(null);
            reservacionRepository.save(x);
        }
        if (!reservaciones.isEmpty()) hecho.add("Se anonimizaron " + reservaciones.size() + " reservación(es).");
        if (hecho.isEmpty()) hecho.add("No se encontraron cuentas ni fichas con ese correo o teléfono.");
        hecho.add("Sus pedidos y cuentas cobradas se conservan por obligación fiscal y contable.");
        return String.join("\n", hecho);
    }

    // ── Mantenimiento (ver ArcoMaintenanceJob) ──────────────────────────────────────────

    /** Purga las del formulario público sin confirmar (más de 3 días) y cierra las que no respondieron a tiempo. */
    @Transactional
    public int maintenance() {
        int purged = repository.deleteByStatusAndCreatedAtBefore(ArcoRequestStatus.PENDING_EMAIL, LocalDateTime.now().minusDays(3));
        List<ArcoRequest> vencidas = repository.findByStatusAndInfoDueBefore(ArcoRequestStatus.INFO_REQUESTED, LocalDate.now());
        for (ArcoRequest a : vencidas) {
            a.setStatus(ArcoRequestStatus.NOT_FILED);
            repository.save(a);
            log.info("Solicitud ARCO {} cerrada como no presentada: no respondió la información a tiempo", a.getId());
        }
        return purged + vencidas.size();
    }

    // ── Auxiliares ──────────────────────────────────────────────────────────────────────

    private static boolean cerrada(ArcoRequest a) {
        return a.getStatus() == ArcoRequestStatus.COMPLETED || a.getStatus() == ArcoRequestStatus.REJECTED
                || a.getStatus() == ArcoRequestStatus.NOT_FILED;
    }

    private ArcoRequest findOrThrow(Long id) {
        return repository.findById(id).orElseThrow(() -> new IllegalArgumentException("Solicitud no encontrada: " + id));
    }

    private static void validateRepresentative(Boolean representative, String representativeName) {
        if (Boolean.TRUE.equals(representative) && (representativeName == null || representativeName.isBlank())) {
            throw new IllegalArgumentException("Escribe el nombre de la persona a la que representas");
        }
    }

    private void notifyAdminsNewRequest(ArcoRequest saved) {
        for (User admin : userRepository.findActiveSuperAdmins()) {
            emailService.sendArcoRequestEmail(saved, adminLink(), admin.getEmail());
        }
    }

    private String adminLink() {
        return frontendUrl + "/arco-requests";
    }

    private String trackingUrl(String rawToken) {
        return frontendUrl + "/arco/seguimiento/" + rawToken;
    }

    private String generateToken() {
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String hash(String rawToken) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(rawToken.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Los últimos 10 dígitos de un teléfono (como {@code ClienteDirectorio#telefonoClave}), o null. */
    private static String digitos10(String tel) {
        if (tel == null) return null;
        String d = tel.replaceAll("\\D", "");
        return d.length() >= 10 ? d.substring(d.length() - 10) : null;
    }

    private static String requireText(String s, String message) {
        if (s == null || s.isBlank()) throw new IllegalArgumentException(message);
        return s.trim();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private ArcoDtos.View toView(ArcoRequest a) {
        return ArcoDtos.View.builder()
                .id(a.getId())
                .requesterName(a.getRequesterName())
                .requesterEmail(a.getRequesterEmail())
                .requesterPhone(a.getRequesterPhone())
                .type(a.getType().name())
                .status(a.getStatus().name())
                .channel(a.getChannel().name())
                .details(a.getDetails())
                .representative(a.getRepresentative())
                .representativeName(a.getRepresentativeName())
                .clienteTienda(a.getRequesterCliente() != null ? a.getRequesterCliente().getTienda().getName() : null)
                .createdAt(a.getCreatedAt())
                .receivedAt(a.getReceivedAt())
                .emailVerifiedAt(a.getEmailVerifiedAt())
                .dueDate(a.getDueDate())
                .identityVerifiedAt(a.getIdentityVerifiedAt())
                .identityMethod(a.getIdentityMethod() != null ? a.getIdentityMethod().name() : null)
                .identityNotes(a.getIdentityNotes())
                .infoRequest(a.getInfoRequest())
                .infoDue(a.getInfoDue())
                .infoResponse(a.getInfoResponse())
                .extended(a.getExtended())
                .extensionReason(a.getExtensionReason())
                .outcome(a.getOutcome() != null ? a.getOutcome().name() : null)
                .legalBasis(a.getLegalBasis())
                .resolutionNotes(a.getResolutionNotes())
                .resolvedAt(a.getResolvedAt())
                .resolvedByName(a.getResolvedBy() != null ? a.getResolvedBy().getName() : null)
                .executionDue(a.getExecutionDue())
                .executedAt(a.getExecutedAt())
                .executedByName(a.getExecutedBy() != null ? a.getExecutedBy().getName() : null)
                .executionSummary(a.getExecutionSummary())
                .createdByName(a.getCreatedBy() != null ? a.getCreatedBy().getName() : null)
                .build();
    }
}
