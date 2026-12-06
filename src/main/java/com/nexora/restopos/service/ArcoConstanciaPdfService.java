package com.nexora.restopos.service;

import com.lowagie.text.*;
import com.lowagie.text.pdf.PdfWriter;
import com.lowagie.text.pdf.draw.LineSeparator;
import com.nexora.restopos.model.ArcoRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.time.format.DateTimeFormatter;

/**
 * Constancia en PDF de una solicitud ARCO: comprobante de que se recibió y de qué se resolvió o se
 * hizo. Se adjunta al correo al responder y al ejecutar, y el SUPER_ADMIN la puede abrir. Documento
 * de la plataforma: lleva el logo de Nexora, nunca el de un restaurante.
 */
@Service
@Slf4j
public class ArcoConstanciaPdfService {

    private static final DateTimeFormatter FECHA = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
    private static final DateTimeFormatter DIA = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final Color GRIS = new Color(90, 90, 90);
    private static final Color LINEA = new Color(190, 190, 190);

    private static final Font TITULO = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 16);
    private static final Font SUTIL = FontFactory.getFont(FontFactory.HELVETICA, 9, GRIS);
    private static final Font ETIQUETA = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 10);
    private static final Font CUERPO = FontFactory.getFont(FontFactory.HELVETICA, 10);

    /** La constancia con lo que tenga la solicitud en este momento (respondida y, si ya, ejecutada). */
    public byte[] generate(ArcoRequest r) {
        Document doc = new Document(PageSize.LETTER, 54, 54, 40, 40);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            PdfWriter.getInstance(doc, out);
            doc.open();

            logo(doc);
            doc.add(parrafo("Nexora Systems", SUTIL, 0, 2));
            doc.add(parrafo("Constancia de solicitud de derechos ARCO", TITULO, 0, 4));
            doc.add(parrafo("Folio #" + r.getId(), SUTIL, 0, 12));
            separador(doc);

            campo(doc, "Solicitante", r.getRequesterName() + (r.getRequesterEmail() != null ? " (" + r.getRequesterEmail() + ")" : ""));
            if (Boolean.TRUE.equals(r.getRepresentative()) && r.getRepresentativeName() != null) {
                campo(doc, "Representante", r.getRepresentativeName());
            }
            campo(doc, "Derecho ejercido", r.getType().label());
            if (r.getReceivedAt() != null) campo(doc, "Recibida formalmente", r.getReceivedAt().format(FECHA));
            if (r.getDueDate() != null) {
                campo(doc, "Plazo legal de respuesta", r.getDueDate().format(DIA) + (Boolean.TRUE.equals(r.getExtended()) ? " (extendido una vez)" : ""));
            }
            if (r.getIdentityVerifiedAt() != null) {
                campo(doc, "Identidad verificada", r.getIdentityVerifiedAt().format(FECHA)
                        + (r.getIdentityMethod() != null ? " (" + metodo(r) + ")" : ""));
            }

            if (r.getOutcome() != null) {
                separador(doc);
                campo(doc, "Resultado", switch (r.getOutcome()) {
                    case PROCEDENTE -> "Procedente";
                    case PARCIAL -> "Procedente en parte";
                    case IMPROCEDENTE -> "Improcedente";
                });
                if (r.getLegalBasis() != null && !r.getLegalBasis().isBlank()) campo(doc, "Motivo o fundamento", r.getLegalBasis());
                if (r.getResolutionNotes() != null) campo(doc, "Respuesta", r.getResolutionNotes());
                if (r.getResolvedAt() != null) campo(doc, "Respondida el", r.getResolvedAt().format(FECHA));
            }

            if (r.getExecutedAt() != null) {
                separador(doc);
                campo(doc, "Llevada a cabo el", r.getExecutedAt().format(FECHA));
                if (r.getExecutionSummary() != null) campo(doc, "Qué se hizo", r.getExecutionSummary());
            }

            separador(doc);
            doc.add(parrafo("Constancia informativa generada automáticamente por el sistema; no sustituye ningún otro medio de prueba.",
                    SUTIL, 10, 0));
            doc.close();
        } catch (DocumentException e) {
            throw new IllegalStateException("No se pudo generar la constancia ARCO en PDF", e);
        }
        return out.toByteArray();
    }

    private static String metodo(ArcoRequest r) {
        return switch (r.getIdentityMethod()) {
            case PASSWORD -> "confirmó su contraseña";
            case IN_PERSON -> "en persona";
            case PHONE -> "por teléfono";
            case OTHER -> "otro medio";
        };
    }

    private void campo(Document doc, String etiqueta, String valor) throws DocumentException {
        Paragraph p = new Paragraph();
        p.add(new Chunk(etiqueta + ": ", ETIQUETA));
        p.add(new Chunk(valor, CUERPO));
        p.setSpacingAfter(6);
        doc.add(p);
    }

    private void logo(Document doc) {
        try (InputStream in = new ClassPathResource("branding/default-logo.png").getInputStream()) {
            Image img = Image.getInstance(in.readAllBytes());
            img.scaleToFit(60, 60);
            img.setAlignment(Image.ALIGN_CENTER);
            doc.add(img);
        } catch (Exception e) {
            log.warn("No se pudo cargar el logo para la constancia ARCO: {}", e.getMessage());
        }
    }

    private void separador(Document doc) throws DocumentException {
        doc.add(new Chunk(new LineSeparator(0.5f, 100, LINEA, Element.ALIGN_CENTER, -2)));
        Paragraph espacio = new Paragraph(" ");
        espacio.setSpacingAfter(8);
        doc.add(espacio);
    }

    private static Paragraph parrafo(String texto, Font font, float antes, float despues) {
        Paragraph p = new Paragraph(texto, font);
        p.setAlignment(Element.ALIGN_CENTER);
        p.setSpacingBefore(antes);
        p.setSpacingAfter(despues);
        return p;
    }
}
