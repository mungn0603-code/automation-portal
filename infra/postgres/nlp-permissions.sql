-- Invoked by ops/nlp_permissions.py inside one transaction.
-- Names are configuration, credentials arrive only in memory via stdin.
DO $policy$
DECLARE
  cfg jsonb := current_setting('ax.nlp_policy')::jsonb;
  applying boolean := (cfg->>'apply')::boolean;
  runtime_name text := cfg->>'nlp_role';
  owner_name text := cfg->>'owner_role';
  backend_name text := cfg->>'backend_role';
  runtime_oid oid;
  owner_oid oid;
  schema_owner text;
  item text;
  r record;
  relation_oid oid;
  sequence_name text;
  backend_create boolean;
BEGIN
  IF current_database() <> cfg->>'database' OR current_user <> cfg->>'admin' THEN
    RAISE EXCEPTION 'Database/admin identity differs from the explicitly expected target';
  END IF;
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname=current_user AND rolsuper) THEN
    RAISE EXCEPTION 'Use the existing cluster administrator; this tool never elevates a role';
  END IF;
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname=backend_name AND rolcanlogin) THEN
    RAISE EXCEPTION 'Existing backend LOGIN role is required: %', backend_name;
  END IF;
  backend_create := has_schema_privilege(backend_name,'public','CREATE');
  IF EXISTS (SELECT FROM pg_namespace n CROSS JOIN LATERAL
      aclexplode(coalesce(n.nspacl,acldefault('n',n.nspowner))) a
      WHERE n.nspname='public' AND a.grantee=0 AND a.privilege_type='CREATE') THEN
    RAISE EXCEPTION 'PUBLIC CREATE exists on public; separate review is required';
  END IF;
  FOR item IN SELECT jsonb_array_elements_text(cfg->'public_roles') LOOP
    IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname=item) THEN
      RAISE EXCEPTION 'Approved public-schema role does not exist: %', item;
    END IF;
  END LOOP;
  -- Include non-login application roles used by SET ROLE / SECURITY DEFINER.
  FOR r IN SELECT * FROM pg_roles WHERE NOT rolsuper
           AND rolname NOT IN (runtime_name,owner_name)
           AND rolname NOT LIKE 'pg\_%' ESCAPE '\' LOOP
    IF has_schema_privilege(r.rolname,'public','USAGE')
       AND NOT (cfg->'public_roles' ? r.rolname::text) THEN
      RAISE EXCEPTION 'Unapproved application role uses public; review --public-role: %', r.rolname;
    END IF;
  END LOOP;
  SELECT oid INTO runtime_oid FROM pg_roles WHERE rolname=runtime_name;
  SELECT oid INTO owner_oid FROM pg_roles WHERE rolname=owner_name;
  FOR r IN SELECT * FROM pg_roles WHERE rolname IN (runtime_name,owner_name) LOOP
    IF r.rolsuper OR r.rolcreatedb OR r.rolcreaterole OR r.rolreplication OR r.rolbypassrls
       OR r.rolcanlogin <> (r.rolname=runtime_name)
       OR (r.rolname=runtime_name AND r.rolinherit)
       OR EXISTS (SELECT FROM pg_auth_members WHERE member=r.oid OR roleid=r.oid) THEN
      RAISE EXCEPTION 'Unexpected attributes or membership on existing policy role: %', r.rolname;
    END IF;
    IF r.rolconfig IS NOT NULL THEN
      RAISE EXCEPTION 'Existing global role settings require review: %', r.rolname;
    END IF;
  END LOOP;
  IF runtime_oid IS NOT NULL THEN
    IF EXISTS (SELECT FROM pg_shdepend WHERE refclassid='pg_authid'::regclass
               AND refobjid=runtime_oid AND deptype='o')
       OR EXISTS (SELECT FROM pg_class WHERE relowner=runtime_oid)
       OR EXISTS (SELECT FROM pg_namespace WHERE nspowner=runtime_oid)
       OR EXISTS (SELECT FROM pg_database WHERE datdba=runtime_oid) THEN
      RAISE EXCEPTION 'NLP runtime already owns objects; ownership is never changed';
    END IF;
    IF EXISTS (SELECT FROM pg_namespace n CROSS JOIN LATERAL
        aclexplode(coalesce(n.nspacl,acldefault('n',n.nspowner))) a
        WHERE n.nspname='public' AND a.grantee=runtime_oid) THEN
      RAISE EXCEPTION 'NLP has direct public-schema grants; manual review required';
    END IF;
    FOR r IN SELECT c.oid AS relation_oid,n.nspname,c.relname,c.relkind,a.privilege_type,a.is_grantable
             FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
             CROSS JOIN LATERAL aclexplode(c.relacl) a WHERE a.grantee=runtime_oid LOOP
      IF r.nspname <> 'nlp' OR r.is_grantable
         OR (r.relkind IN ('r','p') AND
             (NOT (cfg->'tables' ? r.relname::text)
              OR r.privilege_type NOT IN ('SELECT','INSERT','UPDATE','DELETE')))
         OR (r.relkind='S' AND r.privilege_type <> 'USAGE')
         OR r.relkind NOT IN ('r','p','S') THEN
        RAISE EXCEPTION 'Unexpected existing NLP object grant: %.% %',r.nspname,r.relname,r.privilege_type;
      END IF;
      IF r.relkind='S' AND NOT EXISTS (
        SELECT FROM pg_depend d JOIN pg_class t ON t.oid=d.refobjid
        JOIN pg_namespace n ON n.oid=t.relnamespace
        WHERE d.objid=r.relation_oid AND d.classid='pg_class'::regclass
          AND d.refclassid='pg_class'::regclass AND d.deptype IN ('a','i')
          AND n.nspname='nlp' AND cfg->'tables' ? t.relname::text) THEN
        RAISE EXCEPTION 'Existing NLP sequence grant is outside the approved tables: %',r.relname;
      END IF;
    END LOOP;
    IF EXISTS (SELECT FROM pg_attribute a JOIN pg_class c ON c.oid=a.attrelid
       JOIN pg_namespace n ON n.oid=c.relnamespace CROSS JOIN LATERAL aclexplode(a.attacl) g
       WHERE g.grantee=runtime_oid AND (n.nspname <> 'nlp' OR NOT (cfg->'tables' ? c.relname::text)
                                       OR g.is_grantable OR g.privilege_type NOT IN ('SELECT','INSERT','UPDATE'))) THEN
      RAISE EXCEPTION 'Unexpected existing NLP column grant';
    END IF;
    IF NOT (cfg->>'grant_future')::boolean AND EXISTS (
       SELECT FROM pg_default_acl d JOIN pg_namespace n ON n.oid=d.defaclnamespace
       CROSS JOIN LATERAL aclexplode(d.defaclacl) a
       WHERE n.nspname='nlp' AND d.defaclrole=owner_oid AND a.grantee=runtime_oid) THEN
      RAISE EXCEPTION 'Existing future grants require --grant-future or separate review';
    END IF;
  END IF;
  IF owner_oid IS NOT NULL AND (
      EXISTS (SELECT FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
              WHERE c.relowner=owner_oid AND n.nspname <> 'nlp'
                AND NOT (n.nspname='pg_toast' AND (
                  EXISTS (SELECT FROM pg_class parent JOIN pg_namespace pn ON pn.oid=parent.relnamespace
                          WHERE pn.nspname='nlp' AND parent.reltoastrelid=c.oid)
                  OR EXISTS (SELECT FROM pg_index ix JOIN pg_class parent ON parent.reltoastrelid=ix.indrelid
                             JOIN pg_namespace pn ON pn.oid=parent.relnamespace
                             WHERE ix.indexrelid=c.oid AND pn.nspname='nlp'))))
      OR EXISTS (SELECT FROM pg_namespace WHERE nspowner=owner_oid AND nspname <> 'nlp')
      OR EXISTS (SELECT FROM pg_database WHERE datdba=owner_oid)) THEN
    RAISE EXCEPTION 'NLP creator owns unrelated objects; ownership is never changed';
  END IF;
  SELECT pg_get_userbyid(nspowner) INTO schema_owner FROM pg_namespace WHERE nspname='nlp';
  IF schema_owner IS NOT NULL AND schema_owner NOT IN (owner_name,current_user,backend_name) THEN
    RAISE EXCEPTION 'Unexpected existing nlp schema owner: %', schema_owner;
  END IF;
  IF EXISTS (SELECT FROM pg_proc p JOIN pg_namespace n ON n.oid=p.pronamespace
             WHERE n.nspname='nlp' AND p.prosecdef) THEN
    RAISE EXCEPTION 'SECURITY DEFINER routines in nlp require separate review';
  END IF;
  FOR r IN SELECT * FROM pg_namespace WHERE nspname NOT LIKE 'pg\_%' ESCAPE '\'
           AND nspname NOT IN ('public','nlp','information_schema') LOOP
    IF EXISTS (SELECT FROM aclexplode(coalesce(r.nspacl,acldefault('n',r.nspowner))) a
               WHERE a.grantee=0 AND a.privilege_type IN ('USAGE','CREATE'))
       OR (runtime_oid IS NOT NULL AND
           (has_schema_privilege(runtime_name,r.oid,'USAGE') OR has_schema_privilege(runtime_name,r.oid,'CREATE'))) THEN
      RAISE EXCEPTION 'Other accessible application schema requires review: %',r.nspname;
    END IF;
  END LOOP;
  -- Every existing table requires an explicit allowlist, including empty schemas.
  FOR r IN SELECT c.relname,c.relkind FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
           WHERE n.nspname='nlp' AND c.relkind IN ('r','p','v','m','f') LOOP
    IF NOT (cfg->'tables' ? r.relname::text) OR r.relkind NOT IN ('r','p') THEN
      RAISE EXCEPTION 'Unapproved/unsupported existing NLP relation: %', r.relname;
    END IF;
  END LOOP;
  FOR item IN SELECT jsonb_array_elements_text(cfg->'tables') LOOP
    relation_oid := to_regclass(format('nlp.%I',item));
    IF relation_oid IS NULL THEN
      RAISE EXCEPTION 'Approved table must exist before application: nlp.%', item;
    END IF;
  END LOOP;
  IF applying THEN
    IF runtime_oid IS NULL AND length(current_setting('ax.nlp_password')) < 32 THEN
      RAISE EXCEPTION 'New NLP role needs NLP_DB_PASSWORD with at least 32 characters';
    END IF;
    IF owner_oid IS NULL THEN
      EXECUTE format('CREATE ROLE %I NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS',owner_name);
    END IF;
    IF runtime_oid IS NULL THEN
      EXECUTE format('CREATE ROLE %I LOGIN NOINHERIT NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD %L',
                     runtime_name,current_setting('ax.nlp_password'));
    END IF;
    IF schema_owner IS NULL THEN
      EXECUTE format('CREATE SCHEMA nlp AUTHORIZATION %I',owner_name);
    END IF;
    -- Preserve approved application access BEFORE removing the common grant.
    FOR item IN SELECT jsonb_array_elements_text(cfg->'public_roles') LOOP
      EXECUTE format('GRANT USAGE ON SCHEMA public TO %I',item);
    END LOOP;
    REVOKE USAGE ON SCHEMA public FROM PUBLIC;
    EXECUTE format('GRANT CONNECT ON DATABASE %I TO %I',current_database(),runtime_name);
    EXECUTE format('GRANT USAGE ON SCHEMA nlp TO %I',runtime_name);
    EXECUTE format('GRANT USAGE, CREATE ON SCHEMA nlp TO %I',owner_name);
    EXECUTE format('ALTER ROLE %I IN DATABASE %I SET search_path = pg_catalog, nlp',runtime_name,current_database());
    FOR item IN SELECT jsonb_array_elements_text(cfg->'tables') LOOP
      EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE nlp.%I TO %I',item,runtime_name);
      FOR r IN SELECT a.attname FROM pg_attribute a
               WHERE a.attrelid=to_regclass(format('nlp.%I',item)) AND a.attnum>0 AND NOT a.attisdropped LOOP
        sequence_name := pg_get_serial_sequence(format('nlp.%I',item),r.attname);
        IF sequence_name IS NOT NULL THEN
          IF sequence_name::regclass::oid NOT IN
             (SELECT c.oid FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='nlp') THEN
            RAISE EXCEPTION 'Approved table depends on a sequence outside nlp';
          END IF;
          EXECUTE format('GRANT USAGE ON SEQUENCE %s TO %I',sequence_name,runtime_name);
        END IF;
      END LOOP;
    END LOOP;
    IF (cfg->>'grant_future')::boolean THEN
      EXECUTE format('ALTER DEFAULT PRIVILEGES FOR ROLE %I IN SCHEMA nlp GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO %I',owner_name,runtime_name);
      EXECUTE format('ALTER DEFAULT PRIVILEGES FOR ROLE %I IN SCHEMA nlp GRANT USAGE ON SEQUENCES TO %I',owner_name,runtime_name);
    END IF;
    IF has_schema_privilege(runtime_name,'public','USAGE')
       OR has_schema_privilege(runtime_name,'public','CREATE')
       OR has_schema_privilege(runtime_name,'nlp','CREATE')
       OR NOT has_schema_privilege(backend_name,'public','USAGE')
       OR has_schema_privilege(backend_name,'public','CREATE') <> backend_create THEN
      RAISE EXCEPTION 'Postcondition failed: NLP isolation/backend access';
    END IF;
    FOR r IN SELECT nspname FROM pg_namespace WHERE nspname NOT LIKE 'pg\_%' ESCAPE '\'
             AND nspname NOT IN ('nlp','information_schema') LOOP
      IF has_schema_privilege(runtime_name,r.nspname,'USAGE')
         OR has_schema_privilege(runtime_name,r.nspname,'CREATE') THEN
        RAISE EXCEPTION 'NLP still has access to another application schema: %',r.nspname;
      END IF;
    END LOOP;
  END IF;
  PERFORM set_config('ax.nlp_report',jsonb_build_object(
    'mode',CASE WHEN applying THEN 'applied' ELSE 'plan' END,
    'database',current_database(),'admin',current_user,'backend_role',backend_name,
    'nlp_role',runtime_name,'owner_role',owner_name,'needs_new_password',NOT applying AND runtime_oid IS NULL,
    'role_created',applying AND runtime_oid IS NULL,
    'password_logging_safe',current_setting('log_statement')='none'
       AND (SELECT setting::int<0 FROM pg_settings WHERE name='log_min_duration_statement')
       AND (SELECT setting::int<0 FROM pg_settings WHERE name='log_min_duration_sample')
       AND current_setting('log_transaction_sample_rate')::numeric=0
       AND position('pgaudit' IN (current_setting('shared_preload_libraries')||current_setting('session_preload_libraries')))=0
       AND position('auto_explain' IN (current_setting('shared_preload_libraries')||current_setting('session_preload_libraries')))=0,
    'public_usage_revoked',NOT EXISTS (
       SELECT FROM pg_namespace n CROSS JOIN LATERAL aclexplode(coalesce(n.nspacl,acldefault('n',n.nspowner))) a
       WHERE n.nspname='public' AND a.grantee=0 AND a.privilege_type='USAGE'),
    'backend_public_usage',has_schema_privilege(backend_name,'public','USAGE'),
    'tables',cfg->'tables','grant_future',cfg->'grant_future')::text,true);
END $policy$;
SELECT current_setting('ax.nlp_report');
