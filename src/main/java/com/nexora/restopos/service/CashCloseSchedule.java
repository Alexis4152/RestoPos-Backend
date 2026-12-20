package com.nexora.restopos.service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.regex.Pattern;

/**
 * Reglas de tiempo del cierre de caja, en un solo lugar:
 * <ul>
 *   <li><b>Día de negocio:</b> lo que pasa antes de las 4:00 a. m. cuenta para el día
 *   anterior (una tienda que cierra después de medianoche sigue en "su" día).</li>
 *   <li><b>Hora de cierre por tienda:</b> cuándo le toca correr el cierre automático
 *   ({@link #isDue}) y la ventana para ponerse al día si el servidor estaba apagado.</li>
 *   <li><b>Reapertura de una caja</b> que hizo su corte de fin de día ({@link #reopenAt}).</li>
 * </ul>
 */
public final class CashCloseSchedule {

    /** Antes de esta hora, lo que pasa cuenta para el día de negocio anterior. */
    public static final LocalTime BUSINESS_DAY_CUTOFF = LocalTime.of(4, 0);

    /**
     * Si el cierre no corrió a su hora (servidor apagado o reiniciándose), corre al volver
     * mientras no pase este tiempo. Después ya no: cerraría cortes del día siguiente.
     */
    public static final Duration CATCH_UP_WINDOW = Duration.ofHours(2);

    private static final Pattern HH_MM = Pattern.compile("^([01]\\d|2[0-3]):[0-5]\\d$");

    private CashCloseSchedule() {}

    /** {@code true} si es una hora válida "HH:mm" (00:00 a 23:59). */
    public static boolean isValidTime(String time) {
        return time != null && HH_MM.matcher(time).matches();
    }

    /** Día de negocio al que pertenece un momento. */
    public static LocalDate businessDay(LocalDateTime t) {
        return t.toLocalTime().isBefore(BUSINESS_DAY_CUTOFF) ? t.toLocalDate().minusDays(1) : t.toLocalDate();
    }

    /** Inicio (00:00) del día de negocio al que pertenece un momento. */
    public static LocalDateTime businessDayStart(LocalDateTime t) {
        return businessDay(t).atStartOfDay();
    }

    /** La ocurrencia más reciente de {@code time} hasta {@code now} (hoy o ayer). */
    public static LocalDateTime lastOccurrence(LocalTime time, LocalDateTime now) {
        LocalDateTime today = now.toLocalDate().atTime(time);
        return today.isAfter(now) ? today.minusDays(1) : today;
    }

    /**
     * {@code true} si a la tienda le toca correr el cierre: ya llegó su hora, no ha corrido
     * desde entonces y no se pasó la ventana para ponerse al día.
     *
     * @param time    hora de cierre "HH:mm" de la tienda
     * @param lastRun última vez que corrió (null = nunca)
     */
    public static boolean isDue(String time, LocalDateTime lastRun, LocalDateTime now) {
        if (!isValidTime(time)) return false;
        LocalDateTime due = lastOccurrence(LocalTime.parse(time), now);
        if (lastRun != null && !lastRun.isBefore(due)) return false;
        return !now.isAfter(due.plus(CATCH_UP_WINDOW));
    }

    /**
     * Cuándo se reabre sola una caja que hizo su corte de fin de día en {@code closedAt}: a la
     * medianoche siguiente, o a las 4:00 a. m. si lo hizo de madrugada (sigue siendo el día
     * de negocio anterior, así que no queda bloqueada todo el día). El cierre automático de
     * la tienda la reabre antes si corre primero.
     */
    public static LocalDateTime reopenAt(LocalDateTime closedAt) {
        return closedAt.toLocalTime().isBefore(BUSINESS_DAY_CUTOFF)
                ? closedAt.toLocalDate().atTime(BUSINESS_DAY_CUTOFF)
                : closedAt.toLocalDate().plusDays(1).atStartOfDay();
    }
}
