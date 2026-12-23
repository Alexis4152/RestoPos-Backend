package com.nexora.restopos.service;

import com.nexora.restopos.model.Cuenta;
import com.nexora.restopos.model.CuentaDetalle;
import com.nexora.restopos.model.CuentaEstado;
import com.nexora.restopos.model.Orden;
import com.nexora.restopos.model.OrdenDetalleModificador;
import com.nexora.restopos.model.Pago;
import com.nexora.restopos.model.PaymentMethod;
import com.nexora.restopos.model.Tienda;
import com.nexora.restopos.model.TiendaInfo;
import com.nexora.restopos.repository.TiendaInfoRepository;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Genera el ticket de una {@link Cuenta} en formato ESC/POS: la secuencia de bytes (texto +
 * comandos de control) que entienden directamente las impresoras térmicas de recibos, a
 * diferencia de {@link TicketPdfService}, que genera un PDF pensado para adjuntarse a un
 * correo. Puerto directo del mismo servicio de DemoPV, adaptado al modelo de Cuenta/Orden
 * de RestoPOS (una cuenta puede tener varios {@link Pago} — pago mixto — a diferencia de la
 * venta de pago único de DemoPV).
 *
 * <p>Este ticket no lo imprime el backend: el navegador del cajero, con ayuda de un puente
 * local instalado en su propia computadora (QZ Tray, que sí puede hablarle a un puerto USB),
 * es quien manda estos bytes tal cual a la impresora física. El backend solo construye el
 * contenido, nunca toca hardware directamente.</p>
 *
 * <p>El resultado se entrega como una cadena hexadecimal (dos caracteres ASCII por byte), no
 * como texto con caracteres de control incrustados: los comandos ESC/POS incluyen valores de
 * byte que no son texto válido (ej. 0xFA para el temporizador del cajón), y viajar como texto
 * normal por JSON/HTTP arriesgaría que una conversión de codificación los corrompiera antes de
 * llegar a la impresora.</p>
 *
 * <p>Papel térmico de 58 mm (32 caracteres por línea a fuente estándar) o de 80 mm (48
 * caracteres): cada computadora elige el ancho de su impresora y lo manda en {@code anchoMm}.</p>
 */
@Service
@RequiredArgsConstructor
public class EscPosTicketService {

    /** Caracteres por renglón del ticket que se está armando: 32 (58 mm) o 48 (80 mm). */
    private static final ThreadLocal<Integer> COLUMNAS = ThreadLocal.withInitial(() -> 32);

    private static int ancho() {
        return COLUMNAS.get();
    }

    /** Papel de 80 mm = 48 caracteres; cualquier otro valor se toma como 58 mm (32). */
    private static int columnas(int anchoMm) {
        return anchoMm >= 76 ? 48 : 32;
    }

    private static final NumberFormat MONEY_FMT = NumberFormat.getCurrencyInstance(new Locale("es", "MX"));
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    private final TiendaInfoRepository tiendaInfoRepository;

    @org.springframework.beans.factory.annotation.Value("${app.uploads.dir}")
    private String uploadsDir;
    private final OpinionService opinionService;

    /**
     * Arma el ticket completo de una cuenta y lo entrega como cadena hexadecimal, lista para
     * que el frontend se la pase tal cual a QZ Tray como impresión "raw" en formato hex.
     *
     * <p>La apertura del cajón se agrega al final SOLO si la cuenta tiene al menos un pago en
     * efectivo no cancelado — no tiene sentido abrir la caja si se pagó solo con tarjeta o
     * transferencia, donde no hay dinero físico que entregar de cambio.</p>
     *
     * @param cuenta cuenta ya cobrada (con sus {@link CuentaDetalle} y {@link Pago} cargados)
     * @return el ticket completo codificado en hexadecimal
     */
    public String build(Cuenta cuenta) {
        return build(cuenta, 1);
    }

    /**
     * Igual que {@link #build(Cuenta)} pero con varias copias en un solo trabajo de impresión,
     * cada una con su leyenda: con 2, la primera es "COPIA CLIENTE" (la que se lleva el cliente
     * a la caja, con el QR de opinión) y la segunda "COPIA COMERCIO". Si la cuenta todavía no
     * está pagada, cada copia dice "CUENTA POR PAGAR" para que nadie la tome como comprobante.
     *
     * @param copias de 1 a 3 (fuera de rango se ajusta)
     */
    public String build(Cuenta cuenta, int copias) {
        return build(cuenta, copias, true);
    }

    /**
     * Igual que {@link #build(Cuenta, int)}, pero permite NO abrir el cajón — para reimprimir
     * después de cobrar (el cajón ya se abrió al registrar el pago, ver {@link #soloCajon}).
     *
     * @param abrirCajon {@code false} para no agregar el pulso del cajón aunque haya efectivo
     */
    public String build(Cuenta cuenta, int copias, boolean abrirCajon) {
        return build(cuenta, copias, abrirCajon, 58);
    }

    /** Igual que {@link #build(Cuenta, int, boolean)}, en papel de {@code anchoMm} (58 u 80). */
    public String build(Cuenta cuenta, int copias, boolean abrirCajon, int anchoMm) {
        return String.join("", buildCopias(cuenta, copias, abrirCajon, anchoMm));
    }

    /**
     * Las mismas copias que {@link #build(Cuenta, int, boolean)}, pero cada una por separado
     * (hex), para mandarlas a la impresora como trabajos distintos: así cada copia sale cortada
     * aunque la impresora solo corte al terminar un trabajo. El pulso del cajón, si aplica, va
     * al final de la última.
     */
    public java.util.List<String> buildCopias(Cuenta cuenta, int copias, boolean abrirCajon) {
        return buildCopias(cuenta, copias, abrirCajon, 58);
    }

    /** Igual que {@link #buildCopias(Cuenta, int, boolean)}, en papel de {@code anchoMm} (58 u 80). */
    public java.util.List<String> buildCopias(Cuenta cuenta, int copias, boolean abrirCajon, int anchoMm) {
        COLUMNAS.set(columnas(anchoMm));
        try {
            return armarCopias(cuenta, copias, abrirCajon);
        } finally {
            COLUMNAS.remove();
        }
    }

    private java.util.List<String> armarCopias(Cuenta cuenta, int copias, boolean abrirCajon) {
        int n = Math.max(1, Math.min(copias, 3));
        boolean porPagar = cuenta.getEstado() == CuentaEstado.PENDIENTE;
        java.util.List<String> out = new java.util.ArrayList<>();
        for (int i = 0; i < n; i++) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            String etiqueta = n == 1 ? null : i == 0 ? "COPIA CLIENTE" : i == 1 ? "COPIA COMERCIO" : "COPIA " + (i + 1);
            boolean huboEfectivo = copia(buf, cuenta, etiqueta, porPagar, i == 0);
            // Solo se abre el cajon si hubo al menos un pago en efectivo (ver Javadoc de build()).
            // ESC p m t1 t2 : pulso al pin 2 del conector RJ11 del cajon (m=0).
            if (i == n - 1 && huboEfectivo && abrirCajon) {
                ctl(buf, 0x1B, 0x70, 0x00, 0x19, 0xFA);
            }
            out.add(toHex(buf.toByteArray()));
        }
        return out;
    }

    /**
     * Una sola copia de la cuenta: {@code "CLIENTE"} (con su QR de opinión) o {@code "COMERCIO"}.
     * Para los botones "Imprimir recibo del cliente" / "para el negocio": cada uno sale como
     * su propio ticket. No abre el cajón (eso pasa al cobrar, ver {@link #soloCajon}).
     */
    public String buildRecibo(Cuenta cuenta, String copia) {
        return buildRecibo(cuenta, copia, 58);
    }

    /** Igual que {@link #buildRecibo(Cuenta, String)}, en papel de {@code anchoMm} (58 u 80). */
    public String buildRecibo(Cuenta cuenta, String copia, int anchoMm) {
        COLUMNAS.set(columnas(anchoMm));
        try {
            boolean cliente = !"COMERCIO".equalsIgnoreCase(copia);
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            copia(buf, cuenta, cliente ? "COPIA CLIENTE" : "COPIA COMERCIO", cuenta.getEstado() == CuentaEstado.PENDIENTE, cliente);
            return toHex(buf.toByteArray());
        } finally {
            COLUMNAS.remove();
        }
    }

    /**
     * Solo el pulso que abre el cajón de dinero, SIN imprimir nada — al cobrar, el cajero ya no
     * imprime ticket (el mesero imprimió la cuenta en 2 copias), pero el cajón se tiene que
     * abrir para guardar el efectivo y dar cambio.
     *
     * @return el comando en hexadecimal, o cadena vacía si la cuenta no tiene ningún pago en
     *         efectivo vigente (con tarjeta/transferencia no hay nada que abrir)
     */
    public String soloCajon(Cuenta cuenta) {
        boolean huboEfectivo = cuenta.getPagos().stream()
                .anyMatch(p -> !Boolean.TRUE.equals(p.getCancelado()) && p.getMetodo() == PaymentMethod.CASH);
        if (!huboEfectivo) return "";
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        ctl(buf, 0x1B, 0x40);                         // ESC @ : inicializa la impresora
        ctl(buf, 0x1B, 0x70, 0x00, 0x19, 0xFA);       // ESC p : pulso al cajón
        return toHex(buf.toByteArray());
    }

    /** Escribe una copia completa del ticket (con su corte de papel); devuelve si hubo pago en efectivo. */
    private boolean copia(ByteArrayOutputStream buf, Cuenta cuenta, String etiqueta, boolean porPagar, boolean conQr) {
        Orden orden = cuenta.getOrden();
        Tienda tienda = orden.getTienda();
        TiendaInfo info = tienda != null ? tiendaInfoRepository.findByTiendaId(tienda.getId()).orElse(null) : null;

        ctl(buf, 0x1B, 0x40); // ESC @ : inicializa la impresora
        buf.writeBytes(com.nexora.restopos.util.EscPosTexto.TABLA_PC850); // acentos y eñes

        ctl(buf, 0x1B, 0x61, 0x01); // alinear al centro
        logoRaster(buf, tienda);
        ctl(buf, 0x1B, 0x45, 0x01); // negritas ON
        text(buf, wrap(tienda != null ? tienda.getName() : "RestoPOS") + "\n");
        ctl(buf, 0x1B, 0x45, 0x00); // negritas OFF

        // Datos de la tienda (Configuración > Datos de la tienda): los que estén capturados.
        if (info != null) {
            renglones(buf, info.getRazonSocial());
            if (tiene(info.getRfc())) text(buf, "RFC: " + info.getRfc().trim() + "\n");
            renglones(buf, info.getCalle());
            renglones(buf, info.getColonia());
            // "C.P. 06000" en su renglón y abajo "Localidad, Estado".
            if (tiene(info.getCodigoPostal())) text(buf, "C.P. " + info.getCodigoPostal().trim() + "\n");
            java.util.List<String> lugar = new java.util.ArrayList<>();
            if (tiene(info.getLocalidad())) lugar.add(info.getLocalidad().trim());
            if (tiene(info.getEstado())) lugar.add(info.getEstado().trim());
            renglones(buf, String.join(", ", lugar));
            if (tiene(info.getTelefono())) renglones(buf, "Tel. " + info.getTelefono().trim());
            renglones(buf, info.getPaginaWeb());
        }
        if (porPagar || etiqueta != null) {
            ctl(buf, 0x1B, 0x45, 0x01);
            if (porPagar) text(buf, "CUENTA POR PAGAR\n");
            if (etiqueta != null) text(buf, etiqueta + "\n");
            ctl(buf, 0x1B, 0x45, 0x00);
            if (porPagar) text(buf, "No es comprobante de pago\n");
        }
        ctl(buf, 0x1B, 0x61, 0x00); // alinear a la izquierda
        text(buf, line());

        String folio = cuenta.getTicketFolio() != null ? cuenta.getTicketFolio() : String.valueOf(cuenta.getId());
        text(buf, "Folio: " + folio + "\n");
        if (cuenta.getCreatedAt() != null) {
            text(buf, DATE_FMT.format(cuenta.getCreatedAt()) + "\n");
        }
        if (orden.getMesero() != null) {
            text(buf, "Atendio: " + wrap(orden.getMesero().getName()) + "\n");
        }
        // Sin mesa (para llevar, a domicilio...), el tipo va con los datos de entrega, debajo del total.
        if (orden.getMesa() != null) text(buf, "Mesa: " + orden.getMesa().getNumero() + "\n");
        if (cuenta.getComensal() != null) {
            String nombre = cuenta.getComensal().getNombre();
            text(buf, "Comensal " + cuenta.getComensal().getNumero() + (nombre != null && !nombre.isBlank() ? " (" + wrap(nombre) + ")" : "") + "\n");
        }
        text(buf, line());

        for (CuentaDetalle item : cuenta.getItems()) {
            text(buf, wrap(item.getOrdenDetalle().getProductoNombre()) + "\n");
            BigDecimal unitario = item.getCantidad().compareTo(BigDecimal.ZERO) > 0
                    ? item.getMonto().divide(item.getCantidad(), 2, RoundingMode.HALF_UP)
                    : item.getMonto();
            String left = stripTrailingZeros(item.getCantidad()) + " x " + money(unitario);
            text(buf, padBetween(left, money(item.getMonto())) + "\n");

            // Los extras van sin precio: su costo ya está dentro del precio unitario de arriba, y un
            // importe en su propio renglón el cliente lo leía como un cobro aparte.
            for (com.nexora.restopos.util.ModsAgrupados.Mod mod : com.nexora.restopos.util.ModsAgrupados.agrupar(item.getOrdenDetalle().getModificadores())) {
                text(buf, "  " + wrap(mod.grupoNombre() + " " + mod.nombreConCantidad()) + "\n");
            }
        }
        text(buf, line());

        if (cuenta.getPropina() != null && cuenta.getPropina().compareTo(BigDecimal.ZERO) > 0) {
            BigDecimal subtotal = cuenta.getTotal().subtract(cuenta.getPropina());
            String etiquetaPropina = cuenta.getPropinaPorcentaje() != null
                    ? "Propina (" + cuenta.getPropinaPorcentaje().stripTrailingZeros().toPlainString() + "%)"
                    : "Propina";
            text(buf, padBetween("Subtotal", money(subtotal)) + "\n");
            text(buf, padBetween(etiquetaPropina, money(cuenta.getPropina())) + "\n");
        }
        ctl(buf, 0x1B, 0x45, 0x01);
        text(buf, padBetween("TOTAL", money(cuenta.getTotal())) + "\n");
        ctl(buf, 0x1B, 0x45, 0x00);
        // El total en letra, debajo del total (partido por palabras al ancho del papel).
        for (String renglon : enRenglones(com.nexora.restopos.util.SpanishNumberToWords.leyendaTicket(cuenta.getTotal()))) {
            text(buf, renglon + "\n");
        }

        boolean huboEfectivo = false;
        BigDecimal recibidoTotal = BigDecimal.ZERO;
        BigDecimal cambioTotal = BigDecimal.ZERO;
        // Forma de pago: con un solo pago basta el método (su monto es el mismo TOTAL); con
        // varios (pago mixto o con devolución) va cada uno con lo que se pagó por ese medio.
        java.util.List<Pago> vigentes = cuenta.getPagos().stream().filter(p -> !Boolean.TRUE.equals(p.getCancelado())).toList();
        int pagosActivos = vigentes.size();
        if (pagosActivos == 1) {
            text(buf, "Forma de pago: " + metodoPagoEs(vigentes.get(0).getMetodo()) + "\n");
        } else if (pagosActivos > 1) {
            text(buf, "Formas de pago:\n");
        }
        for (Pago pago : vigentes) {
            if (pagosActivos > 1) {
                text(buf, padBetween("  " + (pago.getPagoOrigenId() != null ? "Devol. " : "") + metodoPagoEs(pago.getMetodo()), money(pago.getMonto())) + "\n");
            }
            if (pago.getMetodo() == PaymentMethod.CASH) huboEfectivo = true;
            if (pago.getRecibido() != null && pago.getRecibido().compareTo(pago.getMonto()) > 0) {
                recibidoTotal = recibidoTotal.add(pago.getRecibido());
                cambioTotal = cambioTotal.add(pago.getRecibido().subtract(pago.getMonto()));
            }
        }
        // "Pagado" (la suma) solo con varios pagos: con uno solo sería otra vez el TOTAL.
        if (pagosActivos > 1) {
            text(buf, padBetween("Pagado", money(cuenta.getTotalPagado())) + "\n");
        }
        if (cambioTotal.signum() > 0) {
            text(buf, padBetween("Recibido", money(recibidoTotal)) + "\n");
            text(buf, padBetween("Cambio", money(cambioTotal)) + "\n");
        }

        datosEntrega(buf, orden);

        text(buf, line());
        ctl(buf, 0x1B, 0x61, 0x01);
        // QR "califica tu visita" (solo cuentas de mesa con página web activa), impreso como
        // imagen raster para que salga en cualquier impresora (ver qrRaster).
        String urlOpinion = null;
        if (conQr) {
            try { urlOpinion = opinionService.enlace(cuenta); } catch (Exception ignored) { /* el ticket sale igual */ }
        }
        if (urlOpinion != null) {
            text(buf, "Que tal estuvo? Califica tu visita\n");
            qrRaster(buf, urlOpinion);
            text(buf, "\n");
        }
        if (porPagar) {
            ctl(buf, 0x1B, 0x45, 0x01);
            text(buf, "Pague con este ticket en caja\n");
            ctl(buf, 0x1B, 0x45, 0x00);
        }
        // Redes sociales y "otros datos" de la tienda, al pie.
        if (info != null) {
            renglones(buf, info.getRedesSociales());
            renglones(buf, info.getNotasAdicionales());
        }
        // Cierre del ticket: "Buen provecho" en negritas y abajo el agradecimiento subrayado.
        text(buf, "\n");
        ctl(buf, 0x1B, 0x45, 0x01);            // negritas ON
        text(buf, "Buen provecho\n");
        ctl(buf, 0x1B, 0x45, 0x00);            // negritas OFF
        ctl(buf, 0x1B, 0x2D, 0x01);            // ESC - 1 : subrayado ON
        renglones(buf, "Muchas gracias por su preferencia");
        ctl(buf, 0x1B, 0x2D, 0x00);            // subrayado OFF
        ctl(buf, 0x1B, 0x61, 0x00);
        text(buf, "\n\n");
        // GS V A n : avanza el papel hasta la cuchilla (+ n puntos) y hace corte COMPLETO al
        // final de cada copia. Es la forma que reconocen más modelos; con GS V 0 (cortar donde
        // va el papel) algunas impresoras dejaban las 2 copias (cliente / comercio) unidas.
        ctl(buf, 0x1D, 0x56, 0x41, 0x10);
        return huboEfectivo;
    }

    /** ¿El dato viene capturado? */
    /**
     * Orden sin mesa (para llevar, a domicilio...): debajo del total, el tipo en negritas, a quién
     * se entrega y su teléfono; a domicilio, además la dirección: "Entregar en: calle y número" y
     * en el renglón de abajo "Col. colonia, C.P. 00000". Solo lo que se haya capturado; lo que no
     * quepa en un renglón sigue en el de abajo (no se corta).
     */
    private void datosEntrega(ByteArrayOutputStream buf, Orden orden) {
        if (orden.getMesa() != null) return;
        text(buf, line());
        ctl(buf, 0x1B, 0x45, 0x01); // negritas ON
        text(buf, OrdenService.etiquetaTipoEntrega(orden.getTipoEntrega()) + "\n");
        ctl(buf, 0x1B, 0x45, 0x00); // negritas OFF
        if (tiene(orden.getClienteNombre())) renglones(buf, "Cliente: " + orden.getClienteNombre().trim());
        if (tiene(orden.getClienteTelefono())) renglones(buf, "Tel. " + orden.getClienteTelefono().trim());
        if (!"DOMICILIO".equals(orden.getTipoEntrega())) return;
        if (tiene(orden.getCalle())) {
            renglones(buf, "Entregar en: " + orden.getCalle().trim());
            java.util.List<String> resto = new java.util.ArrayList<>();
            if (tiene(orden.getColonia())) {
                String col = orden.getColonia().trim();
                // "Col." solo si no lo escribieron ya ("Col. Centro", "Colonia Centro"), como en util.Direccion.
                resto.add(col.toLowerCase().startsWith("col") ? col : "Col. " + col);
            }
            if (tiene(orden.getCodigoPostal())) resto.add("C.P. " + orden.getCodigoPostal().trim());
            renglones(buf, String.join(", ", resto));
        } else if (tiene(orden.getDireccion())) {
            // Pedidos viejos con la dirección en un solo texto.
            renglones(buf, "Entregar en: " + orden.getDireccion().trim());
        }
    }

    private static boolean tiene(String s) {
        return s != null && !s.isBlank();
    }

    /**
     * Escribe un texto capturado por la tienda en renglones del ancho del papel,
     * cortando por palabras (respeta los saltos de línea que traiga). Nada si viene vacío.
     */
    private void renglones(ByteArrayOutputStream buf, String texto) {
        if (texto == null || texto.isBlank()) return;
        int WIDTH = ancho();
        for (String parrafo : texto.replace("\r", "").split("\n")) {
            StringBuilder linea = new StringBuilder();
            for (String palabra : parrafo.trim().split("\\s+")) {
                if (palabra.isEmpty()) continue;
                while (palabra.length() > WIDTH) { // palabra larguísima (p. ej. una URL)
                    if (linea.length() > 0) { text(buf, linea + "\n"); linea.setLength(0); }
                    text(buf, palabra.substring(0, WIDTH) + "\n");
                    palabra = palabra.substring(WIDTH);
                }
                if (linea.length() > 0 && linea.length() + 1 + palabra.length() > WIDTH) {
                    text(buf, linea + "\n");
                    linea.setLength(0);
                }
                if (linea.length() > 0) linea.append(' ');
                linea.append(palabra);
            }
            if (linea.length() > 0) text(buf, linea + "\n");
        }
    }

    /** Ancho máximo del logo impreso, en puntos: todo el papel (384 en 58 mm, 576 en 80 mm). */
    private static int logoAncho() {
        return ancho() >= 48 ? 576 : 384;
    }
    /** Alto máximo del logo, en puntos, para que no gaste mucho papel. */
    private static final int LOGO_ALTO = 320;

    /**
     * Logo de la tienda (el que se sube en Datos de la tienda) como imagen raster (GS v 0), en
     * blanco y negro: lo transparente cuenta como blanco y lo oscuro se imprime. Si la tienda no
     * tiene logo, o no se puede leer (p. ej. WEBP, que Java no abre sin un plugin), el ticket
     * sale sin logo.
     */
    private void logoRaster(ByteArrayOutputStream buf, Tienda tienda) {
        if (tienda == null || tienda.getLogoPath() == null || tienda.getLogoPath().isBlank()) return;
        java.awt.image.BufferedImage img;
        try {
            java.nio.file.Path raiz = java.nio.file.Paths.get(uploadsDir).toAbsolutePath().normalize();
            java.nio.file.Path archivo = raiz.resolve(tienda.getLogoPath().replaceFirst("^/uploads/", "")).normalize();
            if (!archivo.startsWith(raiz) || !java.nio.file.Files.exists(archivo)) return;
            img = javax.imageio.ImageIO.read(archivo.toFile());
        } catch (Exception e) {
            return;
        }
        if (img == null || img.getWidth() == 0 || img.getHeight() == 0) return;
        img = recortarMargen(img);
        if (img == null) return; // el logo no tiene nada oscuro que imprimir
        double escala = Math.min(1.0 * logoAncho() / img.getWidth(), 1.0 * LOGO_ALTO / img.getHeight());
        int ancho = Math.max(8, (int) Math.round(img.getWidth() * escala));
        int alto = Math.max(1, (int) Math.round(img.getHeight() * escala));
        // Se dibuja sobre fondo blanco (lo transparente queda blanco) y escalado con suavizado.
        java.awt.image.BufferedImage lienzo = new java.awt.image.BufferedImage(ancho, alto, java.awt.image.BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = lienzo.createGraphics();
        g.setColor(java.awt.Color.WHITE);
        g.fillRect(0, 0, ancho, alto);
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.drawImage(img, 0, 0, ancho, alto, null);
        g.dispose();
        int anchoBytes = (ancho + 7) / 8;
        ctl(buf, 0x1D, 0x76, 0x30, 0x00, anchoBytes & 0xFF, (anchoBytes >> 8) & 0xFF, alto & 0xFF, (alto >> 8) & 0xFF);
        for (int y = 0; y < alto; y++) {
            for (int xb = 0; xb < anchoBytes; xb++) {
                int b = 0;
                for (int bit = 0; bit < 8; bit++) {
                    int x = xb * 8 + bit;
                    if (x >= ancho) continue;
                    int rgb = lienzo.getRGB(x, y);
                    int luz = (((rgb >> 16) & 0xFF) * 299 + ((rgb >> 8) & 0xFF) * 587 + (rgb & 0xFF) * 114) / 1000;
                    if (luz < 160) b |= 0x80 >> bit; // oscuro = se imprime
                }
                buf.write(b);
            }
        }
        // Un renglón en blanco de separación entre el logo y los datos de la tienda.
        text(buf, "\n");
    }

    /**
     * Quita el margen blanco o transparente alrededor del logo (muchos logos traen mucho espacio
     * vacío arriba y abajo), para que salga pegado a los datos de la tienda.
     *
     * @return el logo recortado a lo que sí se imprime, o {@code null} si no tiene nada oscuro
     */
    private static java.awt.image.BufferedImage recortarMargen(java.awt.image.BufferedImage img) {
        int w = img.getWidth(), h = img.getHeight();
        java.awt.image.BufferedImage plano = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = plano.createGraphics();
        g.setColor(java.awt.Color.WHITE);
        g.fillRect(0, 0, w, h);
        g.drawImage(img, 0, 0, null);
        g.dispose();
        int x0 = w, y0 = h, x1 = -1, y1 = -1;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int rgb = plano.getRGB(x, y);
                int luz = (((rgb >> 16) & 0xFF) * 299 + ((rgb >> 8) & 0xFF) * 587 + (rgb & 0xFF) * 114) / 1000;
                if (luz < 160) {
                    if (x < x0) x0 = x;
                    if (x > x1) x1 = x;
                    if (y < y0) y0 = y;
                    if (y > y1) y1 = y;
                }
            }
        }
        if (x1 < 0) return null;
        return plano.getSubimage(x0, y0, x1 - x0 + 1, y1 - y0 + 1);
    }

    /** Ancho del QR impreso, en puntos: cabe en papel de 58 mm (384 puntos) y de 80 mm. */
    private static final int QR_PUNTOS = 240;

    /**
     * Código QR como IMAGEN en mapa de bits (GS v 0), no con el comando de QR nativo (GS ( k):
     * ese comando no lo soportan muchas impresoras económicas (con él, el ticket de mesa no
     * salía), mientras que la impresión de imágenes raster la acepta prácticamente cualquier
     * impresora ESC/POS. El QR se arma con ZXing y se escala a ~{@value #QR_PUNTOS} puntos.
     */
    private void qrRaster(ByteArrayOutputStream buf, String data) {
        BitMatrix m;
        try {
            // tamaño 0 = la matriz mínima (un punto por módulo); se escala abajo a mano
            m = new QRCodeWriter().encode(data, BarcodeFormat.QR_CODE, 0, 0, java.util.Map.of(EncodeHintType.MARGIN, 1));
        } catch (Exception e) {
            return; // sin QR, el ticket sale igual
        }
        int modulos = m.getWidth();
        int escala = Math.max(1, QR_PUNTOS / modulos);
        int puntos = modulos * escala;
        int anchoBytes = (puntos + 7) / 8;
        ctl(buf, 0x1D, 0x76, 0x30, 0x00, anchoBytes & 0xFF, (anchoBytes >> 8) & 0xFF, puntos & 0xFF, (puntos >> 8) & 0xFF);
        for (int y = 0; y < puntos; y++) {
            for (int xb = 0; xb < anchoBytes; xb++) {
                int b = 0;
                for (int bit = 0; bit < 8; bit++) {
                    int x = xb * 8 + bit;
                    if (x < puntos && m.get(x / escala, y / escala)) b |= 0x80 >> bit;
                }
                buf.write(b);
            }
        }
    }

    private String metodoPagoEs(PaymentMethod pm) {
        if (pm == null) return "—";
        return switch (pm) {
            case CASH -> "Efectivo";
            case CARD -> "Tarjeta";
            case TRANSFER -> "Transferencia";
        };
    }

    private void ctl(ByteArrayOutputStream buf, int... codes) {
        for (int c : codes) buf.write(c);
    }

    /** Texto en la tabla PC850 (la que se elige al inicio de cada copia): acentos y eñes bien impresos. */
    private void text(ByteArrayOutputStream buf, String s) {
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

    private String line() {
        return "-".repeat(ancho()) + "\n";
    }

    private String padBetween(String left, String right) {
        int spaces = ancho() - left.length() - right.length();
        if (spaces < 1) return left + " " + right;
        return left + " ".repeat(spaces) + right;
    }

    /** Parte un texto en renglones del ancho del papel sin cortar palabras (una palabra más larga sí se corta). */
    private java.util.List<String> enRenglones(String text) {
        java.util.List<String> renglones = new java.util.ArrayList<>();
        StringBuilder actual = new StringBuilder();
        for (String palabra : text.trim().split("\\s+")) {
            while (palabra.length() > ancho()) {
                if (actual.length() > 0) { renglones.add(actual.toString()); actual.setLength(0); }
                renglones.add(palabra.substring(0, ancho()));
                palabra = palabra.substring(ancho());
            }
            if (actual.length() > 0 && actual.length() + 1 + palabra.length() > ancho()) {
                renglones.add(actual.toString());
                actual.setLength(0);
            }
            if (actual.length() > 0) actual.append(' ');
            actual.append(palabra);
        }
        if (actual.length() > 0) renglones.add(actual.toString());
        return renglones;
    }

    private String wrap(String text) {
        if (text == null) return "";
        return text.length() > ancho() ? text.substring(0, ancho()) : text;
    }

    private String money(BigDecimal amount) {
        return MONEY_FMT.format(amount != null ? amount : BigDecimal.ZERO);
    }

    private String stripTrailingZeros(BigDecimal qty) {
        return qty.stripTrailingZeros().toPlainString();
    }
}
