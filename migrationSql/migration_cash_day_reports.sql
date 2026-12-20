-- Reportes de fin de día (traído de Demo PV): cada reporte (correo con el Excel de los cortes de
-- una caja) se guarda antes de mandarlo, para reintentarlo cada 5 min hasta las 5:00 a. m. si el
-- correo falla, y para reenviarlo o descargarlo desde el historial de cortes (ver
-- CashDayReportService). Cada corte apunta a su reporte con cash_cuts.day_report_id.
-- ddl-auto=update lo crearía, pero se deja explícito. Idempotente. No toca datos: los cortes
-- existentes quedan con day_report_id NULL y aun así se pueden reenviar/descargar.
DO $$
BEGIN
    CREATE TABLE IF NOT EXISTS cash_day_reports (
        id               BIGSERIAL PRIMARY KEY,
        tienda_id        BIGINT NOT NULL REFERENCES tiendas(id),
        cash_register_id BIGINT REFERENCES cash_registers(id),
        report_trigger   VARCHAR(10) NOT NULL
            CONSTRAINT cash_day_reports_report_trigger_check CHECK (report_trigger IN ('MANUAL', 'SCHEDULED', 'RESEND')),
        status           VARCHAR(10) NOT NULL
            CONSTRAINT cash_day_reports_status_check CHECK (status IN ('PENDING', 'SENT', 'FAILED')),
        attempts         INTEGER NOT NULL DEFAULT 0,
        last_attempt_at  TIMESTAMP(6),
        retry_until      TIMESTAMP(6),
        sent_at          TIMESTAMP(6),
        resent_at        TIMESTAMP(6),
        sent_to          TEXT,
        last_error       TEXT,
        created_at       TIMESTAMP(6)
    );
    -- El job de reintentos busca los PENDING cada 5 min.
    CREATE INDEX IF NOT EXISTS ix_cash_day_reports_status ON cash_day_reports (status);

    ALTER TABLE cash_cuts ADD COLUMN IF NOT EXISTS day_report_id BIGINT;
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint c JOIN pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = ANY (c.conkey)
        WHERE c.conrelid = 'cash_cuts'::regclass AND c.contype = 'f' AND a.attname = 'day_report_id'
    ) THEN
        ALTER TABLE cash_cuts ADD CONSTRAINT fk_cash_cuts_day_report
            FOREIGN KEY (day_report_id) REFERENCES cash_day_reports(id);
    END IF;
    CREATE INDEX IF NOT EXISTS ix_cash_cuts_day_report ON cash_cuts (day_report_id);
END
$$;
