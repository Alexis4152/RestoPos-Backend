-- Términos y condiciones, Aviso de privacidad y solicitudes de derechos ARCO (traído de Demo PV).
--  * users / clientes: cuándo aceptaron los Términos y el Aviso. Los que ya existían quedan como
--    aceptados en su fecha de alta, para que no les salga de la nada; los nuevos lo aceptan al
--    entrar (personal) o al registrarse (clientes de la página web).
--  * arco_requests: solicitudes ARCO de toda la plataforma (sin tienda), las atiende el SUPER_ADMIN.
-- La app crea las columnas y la tabla sola (ddl-auto); este script además marca a los que ya
-- existían como aceptados. Deshacer: rollback_arco_legal.sql
DO $$
BEGIN
  ALTER TABLE users ADD COLUMN IF NOT EXISTS terms_accepted_at timestamp;
  ALTER TABLE users ADD COLUMN IF NOT EXISTS privacy_notice_accepted_at timestamp;
  UPDATE users SET terms_accepted_at = COALESCE(terms_accepted_at, created_at, now()),
                   privacy_notice_accepted_at = COALESCE(privacy_notice_accepted_at, created_at, now())
   WHERE terms_accepted_at IS NULL OR privacy_notice_accepted_at IS NULL;

  ALTER TABLE clientes ADD COLUMN IF NOT EXISTS terms_accepted_at timestamp;
  ALTER TABLE clientes ADD COLUMN IF NOT EXISTS privacy_notice_accepted_at timestamp;
  UPDATE clientes SET terms_accepted_at = COALESCE(terms_accepted_at, created_at, now()),
                      privacy_notice_accepted_at = COALESCE(privacy_notice_accepted_at, created_at, now())
   WHERE terms_accepted_at IS NULL OR privacy_notice_accepted_at IS NULL;

  CREATE TABLE IF NOT EXISTS arco_requests (
    id                           bigserial PRIMARY KEY,
    requester_name               varchar(150) NOT NULL,
    requester_email              varchar(150),
    requester_phone              varchar(30),
    type                         varchar(20)  NOT NULL CHECK (type IN ('ACCESS','RECTIFICATION','CANCELLATION','OPPOSITION','REVOCATION','LIMITATION')),
    status                       varchar(15)  NOT NULL CHECK (status IN ('PENDING_EMAIL','PENDING','INFO_REQUESTED','APPROVED','COMPLETED','REJECTED','NOT_FILED')),
    channel                      varchar(10)  NOT NULL DEFAULT 'WEB' CHECK (channel IN ('WEB','ACCOUNT','IN_PERSON')),
    details                      text,
    representative               boolean      NOT NULL DEFAULT false,
    representative_name          varchar(150),
    privacy_notice_accepted      boolean      NOT NULL DEFAULT false,
    tracking_token_hash          varchar(64)  UNIQUE,
    tracking_token_enc           text,
    received_at                  timestamp,
    email_verified_at            timestamp,
    due_date                     date,
    identity_verified_at         timestamp,
    identity_method              varchar(15)  CHECK (identity_method IN ('PASSWORD','IN_PERSON','PHONE','OTHER')),
    identity_verified_by_user_id bigint REFERENCES users(id),
    identity_notes               text,
    info_request                 text,
    info_due                     date,
    info_response                text,
    extended                     boolean      NOT NULL DEFAULT false,
    extension_reason             text,
    outcome                      varchar(15)  CHECK (outcome IN ('PROCEDENTE','PARCIAL','IMPROCEDENTE')),
    legal_basis                  text,
    resolution_notes             text,
    resolved_at                  timestamp,
    resolved_by_user_id          bigint REFERENCES users(id),
    execution_due                date,
    executed_at                  timestamp,
    executed_by_user_id          bigint REFERENCES users(id),
    execution_summary            text,
    created_at                   timestamp,
    requester_user_id            bigint REFERENCES users(id),
    requester_cliente_id         bigint REFERENCES clientes(id),
    created_by_user_id           bigint REFERENCES users(id)
  );
  CREATE INDEX IF NOT EXISTS ix_arco_requests_status ON arco_requests (status);
  CREATE INDEX IF NOT EXISTS ix_arco_requests_requester_user ON arco_requests (requester_user_id);
  CREATE INDEX IF NOT EXISTS ix_arco_requests_requester_cliente ON arco_requests (requester_cliente_id);

  RAISE NOTICE 'Términos, aviso de privacidad y solicitudes ARCO listos';
END $$;
