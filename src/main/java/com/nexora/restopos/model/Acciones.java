package com.nexora.restopos.model;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Catálogo de acciones que un rol puede tener dentro de cada módulo ({@link AppSection}), en
 * forma {@code "MODULO:ACCION"} (ej. {@code "CASH_CUTS:COBRAR"}). Ver
 * {@link Role#getActionGrants()} y {@code SectionAccessService#checkAction}.
 *
 * <p>Super admin y supervisor siempre pueden todo. El admin tiene lo que le da el supervisor, y
 * los roles de la tienda lo que les da el admin (nunca más de lo que él tiene).</p>
 *
 * <p>El mismo catálogo vive en el front ({@code src/config/acciones.js}).</p>
 */
public final class Acciones {

    private Acciones() {}

    /** Módulo → sus acciones, en el orden en que se muestran. */
    public static final Map<AppSection, List<String>> CATALOGO = new LinkedHashMap<>();

    static {
        CATALOGO.put(AppSection.TABLES, List.of("MOVER"));
        CATALOGO.put(AppSection.ORDERS, List.of("TOMAR", "EDITAR_LINEA", "CANCELAR_PLATILLO", "CANCELAR_ORDEN", "PRECIO",
                "OPCIONES", "GENERAR_CUENTA", "IMPRIMIR_CUENTA", "CANCELAR_CUENTA"));
        CATALOGO.put(AppSection.TAKEAWAY, List.of("TOMAR", "CANCELAR"));
        CATALOGO.put(AppSection.DELIVERY, List.of("TOMAR", "ENTREGAR"));
        CATALOGO.put(AppSection.CASH_CUTS, List.of("COBRAR", "MI_CORTE", "MOVIMIENTOS", "CANCELAR_PAGO", "DEVOLVER_PAGO"));
        CATALOGO.put(AppSection.SALES, List.of("VER", "REIMPRIMIR", "VERIFICAR"));
        CATALOGO.put(AppSection.MENU, List.of("CREAR", "EDITAR", "ELIMINAR"));
        CATALOGO.put(AppSection.INVENTORY, List.of("CREAR", "EDITAR", "ELIMINAR", "AJUSTAR"));
        CATALOGO.put(AppSection.REPORTS, List.of("EXPORTAR"));
    }

    /** Usuarios y Roles: solo el admin para arriba (así nadie se da permisos a sí mismo). */
    public static final Set<AppSection> GESTION = Set.of(AppSection.USERS, AppSection.ROLES);

    public static String clave(AppSection s, String accion) {
        return s.name() + ":" + accion;
    }

    /** Todas las acciones del catálogo. */
    public static Set<String> todas() {
        Set<String> out = new LinkedHashSet<>();
        CATALOGO.forEach((s, as) -> as.forEach(a -> out.add(clave(s, a))));
        return out;
    }

    /** Todas las acciones de los módulos dados. */
    public static Set<String> deModulos(Collection<AppSection> modulos) {
        Set<String> out = new LinkedHashSet<>();
        for (AppSection s : modulos) CATALOGO.getOrDefault(s, List.of()).forEach(a -> out.add(clave(s, a)));
        return out;
    }

    /** ¿Existe en el catálogo? */
    public static boolean valida(String grant) {
        if (grant == null) return false;
        int i = grant.indexOf(':');
        if (i <= 0) return false;
        try {
            AppSection s = AppSection.valueOf(grant.substring(0, i));
            return CATALOGO.getOrDefault(s, List.of()).contains(grant.substring(i + 1));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Acciones con las que arranca un rol (tienda nueva, o roles que existían antes de las
     * acciones). ADMIN: todas. CAJERO, MESERO y REPARTIDOR: las de su puesto. Cualquier otro rol
     * (hecho desde código): todas las de sus módulos, para no quitarle nada de lo que ya hacía.
     */
    public static Set<String> porDefecto(String rol, Collection<AppSection> modulos) {
        return switch (rol == null ? "" : rol) {
            case "ADMIN", "SUPER_ADMIN", "SUPERVISOR" -> todas();
            // Lo mismo que ya podían hacer antes de las acciones (el admin lo ajusta después).
            case "CAJERO" -> new LinkedHashSet<>(List.of(
                    "TABLES:MOVER", "ORDERS:TOMAR", "ORDERS:EDITAR_LINEA", "ORDERS:CANCELAR_PLATILLO", "ORDERS:CANCELAR_ORDEN",
                    "ORDERS:GENERAR_CUENTA", "ORDERS:IMPRIMIR_CUENTA", "ORDERS:CANCELAR_CUENTA",
                    "TAKEAWAY:TOMAR", "TAKEAWAY:CANCELAR", "CASH_CUTS:COBRAR", "CASH_CUTS:MI_CORTE", "CASH_CUTS:MOVIMIENTOS",
                    "SALES:VER", "SALES:REIMPRIMIR"));
            case "MESERO" -> new LinkedHashSet<>(List.of(
                    "TABLES:MOVER", "ORDERS:TOMAR", "ORDERS:EDITAR_LINEA", "ORDERS:CANCELAR_PLATILLO", "ORDERS:CANCELAR_ORDEN",
                    "ORDERS:GENERAR_CUENTA", "ORDERS:IMPRIMIR_CUENTA"));
            case "REPARTIDOR" -> new LinkedHashSet<>(List.of("DELIVERY:TOMAR", "DELIVERY:ENTREGAR"));
            default -> deModulos(modulos);
        };
    }
}
