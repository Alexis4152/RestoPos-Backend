-- Deshace migration_arco_legal.sql. Ojo: borra todas las solicitudes ARCO y el registro de quién
-- aceptó los Términos y el Aviso de privacidad (las solicitudes tienen plazos legales: respáldalas antes).
DO $$
BEGIN
  DROP TABLE IF EXISTS arco_requests;
  ALTER TABLE users DROP COLUMN IF EXISTS terms_accepted_at;
  ALTER TABLE users DROP COLUMN IF EXISTS privacy_notice_accepted_at;
  ALTER TABLE clientes DROP COLUMN IF EXISTS terms_accepted_at;
  ALTER TABLE clientes DROP COLUMN IF EXISTS privacy_notice_accepted_at;
  RAISE NOTICE 'Términos, aviso de privacidad y solicitudes ARCO borrados';
END $$;
