package com.nexora.restopos.service;

import com.nexora.restopos.dto.RoleRequest;
import com.nexora.restopos.model.AppSection;
import com.nexora.restopos.model.Role;
import com.nexora.restopos.model.Tienda;
import com.nexora.restopos.model.User;
import com.nexora.restopos.repository.RoleRepository;
import com.nexora.restopos.repository.UserRepository;
import com.nexora.restopos.security.TenantScope;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * CRUD de roles (RBAC) y siembra de los roles por defecto de cada tienda.
 *
 * <p>Un {@link Role} pertenece siempre a una sola tienda (no es global) y define, vía
 * un {@code Set<}{@link AppSection}{@code >}, a qué módulos de la app tienen acceso los
 * usuarios que lo tengan asignado. Cada tienda nueva recibe automáticamente tres roles
 * "de sistema"/base: ADMIN (todas las secciones), CASHIER y SELLER (todas menos USERS y
 * ROLES) — ver {@link #seedDefaultRolesForTienda(Tienda)}.</p>
 */
@Service
@RequiredArgsConstructor
public class RoleService {

    private final RoleRepository roleRepository;
    private final UserRepository userRepository;
    private final TenantScope tenantScope;
    private final AuditoriaService auditoriaService;

    /**
     * Lista los roles activos visibles para el actor: los de su tienda, o todos si es
     * SUPER_ADMIN.
     *
     * @param actor usuario que realiza la consulta
     * @return roles activos dentro del alcance del actor, ordenados por nombre
     */
    public List<Role> findAll(User actor) {
        Long scope = tenantScope.scopeId(actor);
        List<Role> roles = scope == null
                ? new java.util.ArrayList<>(roleRepository.findAllByIsActiveTrueOrderByNameAsc())
                : new java.util.ArrayList<>(roleRepository.findAllByTiendaIdAndIsActiveTrueOrderByNameAsc(scope));
        // Cada quien se ve a sí mismo y a los de abajo: el super admin ve su rol y el de
        // supervisor (puede registrar supervisores); el supervisor ve el suyo. Nadie más los ve.
        java.util.function.Consumer<String> agregar = (nombre) -> roleRepository.findFirstByNameAndTiendaIsNullOrderById(nombre)
                .filter(p -> roles.stream().noneMatch(r -> r.getId().equals(p.getId())))
                .ifPresent(roles::add);
        if (tenantScope.isSuperAdmin(actor)) {
            agregar.accept("SUPER_ADMIN");
            agregar.accept("SUPERVISOR");
        } else if (tenantScope.isSupervisor(actor)) {
            agregar.accept("SUPERVISOR");
        }
        return roles;
    }

    /**
     * Busca un rol por id sin validar a qué tienda pertenece. Uso interno; para flujos
     * con control de acceso usar {@link #findById(Long, User)}.
     *
     * @param id id del rol
     * @return el rol encontrado
     * @throws IllegalArgumentException si no existe
     */
    public Role findById(Long id) {
        return roleRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Rol no encontrado: " + id));
    }

    /**
     * Busca un rol por id validando que pertenezca a la tienda del actor.
     *
     * @param id id del rol
     * @param actor usuario que realiza la consulta
     * @return el rol encontrado, perteneciente al alcance del actor
     * @throws IllegalArgumentException si no existe o no pertenece a la tienda del actor
     */
    public Role findById(Long id, User actor) {
        Role r = findById(id);
        // SUPER_ADMIN puede resolver CUALQUIER rol por id (incluido el de plataforma
        // SUPERVISOR, que no tiene tienda) sin importar en qué tienda esté actuando;
        // UserService#reconcileRoleForTienda corrige un rol de otra tienda.
        if (tenantScope.isSuperAdmin(actor)) return r;
        Long scope = tenantScope.scopeId(actor);
        if (scope != null && (r.getTienda() == null || !scope.equals(r.getTienda().getId()))) {
            throw new IllegalArgumentException("Rol no encontrado: " + id);
        }
        return r;
    }

    /**
     * Crea un rol nuevo (no de sistema) dentro de la tienda del actor.
     *
     * @param req datos del rol: nombre, descripción y secciones habilitadas
     * @param actor usuario que lo crea; determina la tienda del rol y queda como {@code createdBy}
     * @return el rol creado
     * @throws IllegalArgumentException si ya existe un rol con ese nombre en la misma tienda
     */
    public Role create(RoleRequest req, User actor) {
        // tiendaForWrite: para un actor de plataforma (SUPER_ADMIN/SUPERVISOR) resuelve la
        // tienda sobre la que eligió actuar; para cualquier otro actor, siempre la suya.
        Tienda tienda = tenantScope.tiendaForWrite(actor);
        Long tiendaId = tienda != null ? tienda.getId() : null;
        if (roleRepository.existsByNameAndTiendaId(req.getName(), tiendaId)) {
            throw new IllegalArgumentException("Ya existe un rol con ese nombre en tu tienda");
        }
        Role r = new Role();
        r.setName(req.getName());
        r.setDescription(req.getDescription());
        r.setIsSystem(false);
        r.setTienda(tienda);
        r.setSections(sanitizeSections(req.getSections(), false));
        r.setCreatedBy(actor);
        return roleRepository.save(r);
    }

    /**
     * Actualiza un rol existente.
     *
     * <p>Los roles de sistema ({@code isSystem = true}, como ADMIN) no se pueden
     * renombrar, aunque sí se les pueden cambiar descripción y secciones. Para roles
     * normales, un cambio de nombre valida que no choque con otro rol de la misma tienda.</p>
     *
     * @param id id del rol a actualizar
     * @param req nuevos valores: nombre (ignorado si es rol de sistema y no cambia),
     *            descripción y secciones habilitadas
     * @param actor usuario que hace el cambio; debe tener acceso a la tienda del rol;
     *              queda registrado como {@code updatedBy}
     * @return el rol actualizado
     * @throws IllegalArgumentException si intenta renombrar un rol de sistema, o si el
     *         nuevo nombre ya existe en la tienda
     */
    public Role update(Long id, RoleRequest req, User actor) {
        Role r = findById(id, actor);
        // Super admin y supervisor: acceso total fijo, no se editan.
        if (r.getTienda() == null || ACCESO_TOTAL.contains(r.getName())) {
            throw new IllegalArgumentException("Este rol tiene acceso total: no se edita");
        }
        boolean esAdmin = "ADMIN".equals(r.getName());
        boolean actorPlataforma = tenantScope.isPlatformActor(actor);
        // Los permisos del admin los pone el supervisor (o el super admin); el admin no se edita a sí mismo.
        if (esAdmin && !actorPlataforma) {
            throw new org.springframework.security.access.AccessDeniedException("Los permisos del admin solo los cambia el supervisor");
        }
        Long tiendaId = r.getTienda() != null ? r.getTienda().getId() : null;
        if (Boolean.TRUE.equals(r.getIsSystem())) {
            if (req.getName() != null && !req.getName().equals(r.getName())) {
                throw new IllegalArgumentException("No se puede renombrar un rol del sistema");
            }
        } else {
            if (req.getName() != null && !req.getName().equals(r.getName())
                    && roleRepository.existsByNameAndTiendaId(req.getName(), tiendaId)) {
                throw new IllegalArgumentException("Ya existe un rol con ese nombre en tu tienda");
            }
            r.setName(req.getName());
        }
        Object antes = AuditoriaService.mapa("modulos", new java.util.TreeSet<>(r.getSections().stream().map(Enum::name).toList()),
                "acciones", new java.util.TreeSet<>(r.getActionGrants()));
        r.setDescription(req.getDescription());
        Set<AppSection> secciones = sanitizeSections(req.getSections(), esAdmin);
        Set<String> acciones = sanitizeAcciones(req.getActionGrants(), secciones);
        // El admin solo da lo que él tiene.
        if (!actorPlataforma) {
            Role mio = actor.getRole();
            for (AppSection s : secciones) {
                if (!mio.getSections().contains(s)) throw new IllegalArgumentException("No puedes dar el módulo " + s + ": tú no lo tienes");
            }
            for (String a : acciones) {
                if (!mio.getActionGrants().contains(a)) throw new IllegalArgumentException("No puedes dar la acción " + a + ": tú no la tienes");
            }
        }
        r.setSections(secciones);
        r.setActionGrants(acciones);
        r.setAccionesConfiguradas(true);
        r.setUpdatedBy(actor);
        Role saved = roleRepository.save(r);
        auditoriaService.log(actor, "ROL_PERMISOS", "Role", saved.getId(), antes,
                AuditoriaService.mapa("modulos", new java.util.TreeSet<>(secciones.stream().map(Enum::name).toList()),
                        "acciones", new java.util.TreeSet<>(acciones)), saved.getName());
        // Cascada: lo que el admin ya no tiene, se les quita a los roles de su tienda.
        if (esAdmin && tiendaId != null) {
            for (Role otro : roleRepository.findAllByTiendaIdAndIsActiveTrueOrderByNameAsc(tiendaId)) {
                if (otro.getId().equals(saved.getId())) continue;
                Object antesOtro = AuditoriaService.mapa("modulos", new java.util.TreeSet<>(otro.getSections().stream().map(Enum::name).toList()),
                        "acciones", new java.util.TreeSet<>(otro.getActionGrants()));
                boolean cambio = otro.getSections().retainAll(secciones);
                cambio |= otro.getActionGrants().removeIf(a -> !acciones.contains(a)
                        || !otro.getSections().contains(AppSection.valueOf(a.substring(0, a.indexOf(':')))));
                if (cambio) {
                    otro.setUpdatedBy(actor);
                    roleRepository.save(otro);
                    auditoriaService.log(actor, "ROL_PERMISOS_CASCADA", "Role", otro.getId(), antesOtro,
                            AuditoriaService.mapa("modulos", new java.util.TreeSet<>(otro.getSections().stream().map(Enum::name).toList()),
                                    "acciones", new java.util.TreeSet<>(otro.getActionGrants())),
                            otro.getName() + " (se le quitó lo que el admin ya no tiene)");
                }
            }
        }
        return saved;
    }

    /** Roles con acceso total fijo (de plataforma). */
    private static final Set<String> ACCESO_TOTAL = Set.of("SUPER_ADMIN", "SUPERVISOR");

    /** Solo acciones del catálogo y de los módulos que el rol tiene. */
    private static Set<String> sanitizeAcciones(Set<String> requested, Set<AppSection> secciones) {
        Set<String> out = new HashSet<>();
        if (requested == null) return out;
        for (String a : requested) {
            if (!com.nexora.restopos.model.Acciones.valida(a)) continue;
            if (secciones.contains(AppSection.valueOf(a.substring(0, a.indexOf(':'))))) out.add(a);
        }
        return out;
    }

    /**
     * Roles que existían antes de las acciones (o recién sembrados por código sin ellas): les
     * pone las de su puesto una sola vez (ver Acciones#porDefecto). Idempotente.
     */
    @org.springframework.transaction.annotation.Transactional
    public void configurarAccionesIniciales() {
        for (Role r : roleRepository.findAll()) {
            if (Boolean.TRUE.equals(r.getAccionesConfiguradas())) continue;
            r.setActionGrants(new HashSet<>(com.nexora.restopos.model.Acciones.porDefecto(r.getName(), r.getSections())));
            r.setAccionesConfiguradas(true);
            roleRepository.save(r);
        }
    }

    // antes borraba la fila; ahora es borrado suave (igual que products/users/tiendas/categories)
    // para poder conservar quién y cuándo lo eliminó.
    /**
     * Elimina (borrado suave) un rol: marca {@code isActive=false} y registra quién y
     * cuándo lo eliminó, sin borrar la fila de la base de datos.
     *
     * <p>No se permite eliminar roles de sistema (ADMIN) ni roles que sigan teniendo
     * usuarios asignados, para no dejar usuarios huérfanos sin rol.</p>
     *
     * @param id id del rol a eliminar
     * @param actor usuario que elimina; debe tener acceso a la tienda del rol
     * @throws IllegalArgumentException si es un rol de sistema, o si aún tiene usuarios asignados
     */
    public void delete(Long id, User actor) {
        Role r = findById(id, actor);
        if (Boolean.TRUE.equals(r.getIsSystem())) {
            throw new IllegalArgumentException("No se puede eliminar un rol del sistema");
        }
        if (userRepository.countByRole(r) > 0) {
            throw new IllegalArgumentException("No se puede eliminar: hay usuarios con este rol asignado");
        }
        r.setIsActive(false);
        r.setDeletedBy(actor);
        r.setDeletedAt(java.time.LocalDateTime.now());
        roleRepository.save(r);
    }

    // usado al crear una tienda nueva y por la migración de roles compartidos a roles por tienda
    /**
     * Crea un rol directamente con los valores dados, sin las validaciones de
     * {@link #create(RoleRequest, User)} (no verifica duplicados ni asigna auditoría de
     * creador). Pensado para siembra de datos: alta de tienda nueva y migración de roles
     * que antes eran compartidos entre tiendas.
     *
     * @param name nombre del rol
     * @param description descripción del rol
     * @param isSystem si es un rol de sistema (no editable/eliminable en su nombre)
     * @param sections secciones habilitadas para el rol
     * @param tienda tienda a la que pertenece el rol
     * @return el rol creado
     */
    public Role createSeedRole(String name, String description, boolean isSystem, Set<AppSection> sections, Tienda tienda) {
        Role r = new Role();
        r.setName(name);
        r.setDescription(description);
        r.setIsSystem(isSystem);
        r.setTienda(tienda);
        r.setSections(new HashSet<>(sections));
        r.setActionGrants(new HashSet<>(com.nexora.restopos.model.Acciones.porDefecto(name, sections)));
        r.setAccionesConfiguradas(true);
        return roleRepository.save(r);
    }

    /**
     * Siembra los tres roles por defecto (ADMIN, CASHIER, SELLER) para una tienda recién
     * creada. ADMIN es de sistema y tiene acceso a todas las secciones; CASHIER y SELLER
     * tienen acceso a todo excepto USERS y ROLES.
     *
     * <p>Es idempotente: si la tienda ya tiene un rol ADMIN no hace nada, para poder
     * llamarse de forma segura sin duplicar roles.</p>
     *
     * @param tienda tienda para la que se siembran los roles
     */
    public void seedDefaultRolesForTienda(Tienda tienda) {
        if (roleRepository.existsByNameAndTiendaId("ADMIN", tienda.getId())) return;

        Set<AppSection> meseroSections = EnumSet.of(AppSection.DASHBOARD, AppSection.TABLES, AppSection.ORDERS);

        createSeedRole("ADMIN", "Administrador — acceso total", true, EnumSet.allOf(AppSection.class), tienda);
        createSeedRole("MESERO", "Mesero — mesas y toma de órdenes", false, meseroSections, tienda);
        ensureRepartidorRole(tienda);
        ensureCajeroRole(tienda);
    }

    /**
     * Asegura que la tienda tenga el rol CAJERO: cobra las cuentas que generan los meseros (y el
     * dinero que traen los repartidores) en su propio corte de caja. Cobrar = tener la sección
     * CASH_CUTS; el mesero no la tiene, solo genera e imprime la cuenta. Idempotente.
     */
    public void ensureCajeroRole(Tienda tienda) {
        if (roleRepository.existsByNameAndTiendaId("CAJERO", tienda.getId())) return;
        createSeedRole("CAJERO", "Cajero — cobra las cuentas y maneja el corte de caja", false,
                EnumSet.of(AppSection.DASHBOARD, AppSection.TABLES, AppSection.ORDERS, AppSection.TAKEAWAY,
                        AppSection.CASH_CUTS, AppSection.SALES), tienda);
    }

    /**
     * Asegura que la tienda tenga el rol REPARTIDOR (solo entregas a domicilio: el dinero que
     * trae lo recibe la caja). Idempotente: no hace nada si ya existe un rol con ese nombre en
     * la tienda (aunque el admin le haya cambiado secciones).
     */
    public void ensureRepartidorRole(Tienda tienda) {
        if (roleRepository.existsByNameAndTiendaId("REPARTIDOR", tienda.getId())) return;
        createSeedRole("REPARTIDOR", "Repartidor — entregas a domicilio", false,
                EnumSet.of(AppSection.DELIVERY), tienda);
    }

    /**
     * Normaliza el conjunto de secciones solicitado para un rol: convierte un valor nulo
     * en un conjunto vacío y, si el rol es de sistema, fuerza que incluya siempre ROLES
     * para que el administrador nunca se quede sin acceso a la pantalla de roles (y por
     * ende sin forma de recuperar el acceso).
     *
     * @param requested secciones solicitadas (puede ser null)
     * @param isSystem si el rol es de sistema
     * @return conjunto de secciones saneado
     */
    private Set<AppSection> sanitizeSections(Set<AppSection> requested, boolean esAdmin) {
        Set<AppSection> sections = requested == null ? new HashSet<>() : new HashSet<>(requested);
        if (esAdmin) {
            // el admin siempre conserva Usuarios y Roles: la tienda nunca se queda sin quien la administre
            sections.addAll(com.nexora.restopos.model.Acciones.GESTION);
        } else {
            // los roles de la tienda nunca administran usuarios ni permisos
            sections.removeAll(com.nexora.restopos.model.Acciones.GESTION);
        }
        return sections;
    }
}
