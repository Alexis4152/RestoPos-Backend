package com.nexora.restopos.service;

import com.nexora.restopos.model.Comanda;
import com.nexora.restopos.model.Orden;
import com.nexora.restopos.model.OrdenDetalle;
import com.nexora.restopos.model.OrdenDetalleModificador;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * Ticket de comanda (lo que se mandó de una orden) en ESC/POS, para la impresora de cocina o
 * la de tickets. Sin precios: solo qué preparar, para quién y con qué notas. Los platillos van
 * en letra grande (doble alto) para que se lean de lejos en la cocina; lo demás en tamaño normal.
 * Papel de 58 mm (32 columnas) u 80 mm (48), según la impresora de la estación.
 */
@Service
public class ComandaTicketService {

    /** Caracteres por renglón de la comanda que se está armando: 32 (58 mm) o 48 (80 mm). */
    private static final ThreadLocal<Integer> COLUMNAS = ThreadLocal.withInitial(() -> 32);

    private static int ancho() {
        return COLUMNAS.get();
    }
    private static final DateTimeFormatter HORA = DateTimeFormatter.ofPattern("dd/MM HH:mm");

    public String build(Comanda comanda, Orden orden, List<OrdenDetalle> lineas) {
        return build(comanda, orden, lineas, 58);
    }

    /** La comanda en papel de {@code anchoMm}: 80 mm = 48 caracteres por renglón, si no 58 mm (32). */
    public String build(Comanda comanda, Orden orden, List<OrdenDetalle> lineas, int anchoMm) {
        COLUMNAS.set(anchoMm >= 76 ? 48 : 32);
        try {
            return armar(comanda, orden, lineas);
        } finally {
            COLUMNAS.remove();
        }
    }

    private String armar(Comanda comanda, Orden orden, List<OrdenDetalle> lineas) {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        ctl(buf, 0x1B, 0x40);                 // ESC @ : inicializa
        buf.writeBytes(com.nexora.restopos.util.EscPosTexto.TABLA_PC850); // acentos y eñes
        ctl(buf, 0x1B, 0x61, 0x01);           // centro
        // Mismo tamaño de letra que el ticket de venta (normal); los encabezados van en negritas.
        ctl(buf, 0x1D, 0x21, 0x00);           // tamaño normal
        ctl(buf, 0x1B, 0x45, 0x01);           // negritas
        text(buf, "COCINA".equals(comanda.getDestino()) ? "COCINA\n" : "ORDEN\n");
        text(buf, wrap(destinoOrden(orden)) + "\n");
        ctl(buf, 0x1B, 0x45, 0x00);
        if (comanda.getEnviadaPor() != null && comanda.getEnviadaPor().startsWith(ComandaService.PREFIJO_REIMPRESION)) {
            // Para que cocina no lo prepare dos veces.
            ctl(buf, 0x1B, 0x45, 0x01);
            text(buf, "*** REIMPRESION ***\n");
            ctl(buf, 0x1B, 0x45, 0x00);
        }
        text(buf, "Orden #" + orden.numeroVisible() + "\n");
        ctl(buf, 0x1B, 0x61, 0x00);           // izquierda
        String hora = comanda.getCreatedAt() != null ? HORA.format(comanda.getCreatedAt()) : "";
        text(buf, padBetween(wrap(comanda.getEnviadaPor() != null ? comanda.getEnviadaPor() : ""), hora) + "\n");
        text(buf, "-".repeat(ancho()) + "\n");

        for (OrdenDetalle d : lineas) {
            // Cantidad y platillo en letra grande (doble alto, mismo ancho: caben las 32 columnas) y negritas.
            ctl(buf, 0x1D, 0x21, 0x01);       // GS ! : doble alto
            ctl(buf, 0x1B, 0x45, 0x01);
            for (String l : partir(cantidad(d.getCantidad()) + " x " + d.getProductoNombre())) text(buf, l + "\n");
            ctl(buf, 0x1B, 0x45, 0x00);
            ctl(buf, 0x1D, 0x21, 0x00);       // tamaño normal para opciones, comensal y notas
            if (d.getModificadores() != null) {
                // Cocina ve cada opción por su nombre ("Cebolla x3"); lo de un grupo de Extras sale como
                // "Extra Verduras" para que se distinga de lo que ya lleva el platillo.
                for (com.nexora.restopos.util.ModsAgrupados.Mod m : com.nexora.restopos.util.ModsAgrupados.agrupar(d.getModificadores())) {
                    String texto = esDeExtras(m) ? "Extra " + m.nombreConCantidad() : m.nombreConCantidad();
                    for (String l : partir("  + " + texto)) text(buf, l + "\n");
                }
            }
            if (d.getComensal() != null) {
                text(buf, "  Comensal " + d.getComensal().getNumero()
                        + (d.getComensal().getNombre() != null ? " (" + d.getComensal().getNombre() + ")" : "") + "\n");
            }
            if (d.getObservaciones() != null && !d.getObservaciones().isBlank()) {
                ctl(buf, 0x1B, 0x45, 0x01);
                for (String l : partir("  Nota: " + d.getObservaciones().trim())) text(buf, l + "\n");
                ctl(buf, 0x1B, 0x45, 0x00);
            }
            text(buf, "\n");
        }
        // "Fin de ticket" centrado: con impresoras sin cuchilla marca dónde arrancar el papel para
        // que no se junte con la comanda siguiente. El avance deja la marca a la altura de la barra
        // dentada; si la impresora sí corta, el corte cae justo debajo.
        text(buf, "-".repeat(ancho()) + "\n");
        ctl(buf, 0x1B, 0x61, 0x01);           // centro
        ctl(buf, 0x1B, 0x45, 0x01);
        text(buf, "*** FIN DE TICKET ***\n");
        ctl(buf, 0x1B, 0x45, 0x00);
        text(buf, "Orden #" + orden.numeroVisible() + "\n");
        ctl(buf, 0x1B, 0x61, 0x00);           // izquierda
        text(buf, "\n\n\n\n");
        ctl(buf, 0x1D, 0x56, 0x01);           // GS V 1 : corte parcial (si la impresora tiene cuchilla)
        return toHex(buf.toByteArray());
    }

    /**
     * ¿La opción viene de un grupo de Extras? Las líneas guardan solo el nombre del grupo (copia al
     * pedir), así que se reconoce por él: "Extra", "Extras", "Extras de verdura"... Si la opción ya
     * dice "extra" no se repite la palabra.
     */
    private static boolean esDeExtras(com.nexora.restopos.util.ModsAgrupados.Mod m) {
        String grupo = m.grupoNombre() == null ? "" : m.grupoNombre().trim().toLowerCase();
        String nombre = m.nombre() == null ? "" : m.nombre().trim().toLowerCase();
        return grupo.startsWith("extra") && !nombre.startsWith("extra");
    }

    private static String destinoOrden(Orden orden) {
        if (orden.getMesa() != null) {
            String n = orden.getMesa().getNumero();
            return n != null && n.toLowerCase().startsWith("mesa") ? n : "Mesa " + n;
        }
        String tipo = OrdenService.etiquetaTipoEntrega(orden.getTipoEntrega());
        return orden.getClienteNombre() != null && !orden.getClienteNombre().isBlank()
                ? tipo + " - " + orden.getClienteNombre() : tipo;
    }

    private static String cantidad(BigDecimal q) {
        return q == null ? "1" : q.stripTrailingZeros().toPlainString();
    }

    /** Parte un texto largo en renglones del ancho del ticket (sin cortar el contenido). */
    private static List<String> partir(String s) {
        String t = s == null ? "" : s;
        if (t.length() <= ancho()) return List.of(t);
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        while (t.length() > ancho()) {
            int corte = t.lastIndexOf(' ', ancho());
            if (corte <= 4) corte = ancho();
            out.add(t.substring(0, corte));
            t = "    " + t.substring(corte).trim();
        }
        out.add(t);
        return out;
    }

    private static String wrap(String s) {
        return s.length() > ancho() ? s.substring(0, ancho()) : s;
    }

    private static String padBetween(String left, String right) {
        int spaces = ancho() - left.length() - right.length();
        return spaces < 1 ? left + " " + right : left + " ".repeat(spaces) + right;
    }

    private static void ctl(ByteArrayOutputStream buf, int... codes) {
        for (int c : codes) buf.write(c);
    }

    /** Texto en la tabla PC850 (la que se elige al inicio): acentos y eñes bien impresos. */
    private static void text(ByteArrayOutputStream buf, String s) {
        buf.writeBytes(com.nexora.restopos.util.EscPosTexto.bytes(s));
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }
}
