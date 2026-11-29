package com.nexora.restopos.util;

import java.nio.charset.Charset;
import java.nio.charset.CharsetEncoder;
import java.text.Normalizer;

/**
 * Texto para impresoras térmicas ESC/POS con acentos y eñes.
 *
 * <p>Al encenderse (o tras {@code ESC @}) casi todas las térmicas usan la tabla PC437, que no
 * tiene las letras en el mismo lugar que Latin-1: por eso "á", "é", "ñ" salían como símbolos
 * raros. Aquí se elige la tabla PC850 (Multilingüe, {@code ESC t 2}), que es el mismo número en
 * Epson y en la gran mayoría de compatibles (SICAR, Xprinter, etc.), y el texto se codifica en
 * esa misma tabla. Lo que PC850 no tiene (emojis, comillas tipográficas...) se cambia por su
 * letra base o se quita, en vez de imprimirse como "?".</p>
 */
public final class EscPosTexto {

    /**
     * PC850. Si el Java del servidor no la trae (una imagen recortada sin el módulo jdk.charsets),
     * se usa Latin-1 para que el ticket se imprima de todos modos (solo los acentos saldrían mal).
     */
    private static final Charset CP850 = cargar();

    private static Charset cargar() {
        try {
            return Charset.forName("IBM850");
        } catch (Exception e) {
            return java.nio.charset.StandardCharsets.ISO_8859_1;
        }
    }

    /** ESC t 2 : tabla de caracteres PC850. Va después de cada {@code ESC @}, que la reinicia. */
    public static final byte[] TABLA_PC850 = {0x1B, 0x74, 0x02};

    private EscPosTexto() {}

    /** El texto en bytes PC850, listo para mandarse a la impresora. */
    public static byte[] bytes(String s) {
        if (s == null || s.isEmpty()) return new byte[0];
        CharsetEncoder enc = CP850.newEncoder();
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (enc.canEncode(ch)) {
                out.append(ch);
                continue;
            }
            switch (ch) {
                case '‘', '’' -> out.append('\'');
                case '“', '”' -> out.append('"');
                case '–', '—' -> out.append('-');
                case '…' -> out.append("...");
                default -> {
                    // Letra con un acento que PC850 no trae: se deja la letra base. Lo demás se quita.
                    String base = Normalizer.normalize(String.valueOf(ch), Normalizer.Form.NFD).replaceAll("\\p{M}", "");
                    for (char b : base.toCharArray()) if (enc.canEncode(b)) out.append(b);
                }
            }
        }
        return out.toString().getBytes(CP850);
    }
}
