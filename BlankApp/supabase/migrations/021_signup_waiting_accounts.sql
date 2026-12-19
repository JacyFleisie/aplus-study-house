-- 021: Three parent signup paths for the R500 registration fee.
--
-- New parents sign up as "waiting" and only become "active" when the school
-- owner approves them or PayFast confirms their registration payment:
--   * card         -> waiting (waiting_reason NULL) until PayFast ITN confirms
--   * cash         -> waiting (waiting_reason 'cash') until the owner approves
--   * already_paid -> waiting (waiting_reason 'already_paid') until approved;
--                     never starts a PayFast payment.
--
-- Existing profiles default to account_status 'active', so existing parents
-- keep working unchanged. Everything here lives on the server and admin side.
-- To remove one signup path later, hide its button in CreateAccountScreen;
-- the other paths and existing accounts are unaffected.

-- ---------- 1. Profile columns ----------

ALTER TABLE public.profiles
    ADD COLUMN IF NOT EXISTS account_status TEXT NOT NULL DEFAULT 'active',
    ADD COLUMN IF NOT EXISTS waiting_reason TEXT,
    ADD COLUMN IF NOT EXISTS waiting_child_name TEXT,
    ADD COLUMN IF NOT EXISTS approved_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS approved_by UUID;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'profiles_account_status_check') THEN
        ALTER TABLE public.profiles
            ADD CONSTRAINT profiles_account_status_check
            CHECK (account_status IN ('active', 'waiting'));
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'profiles_waiting_reason_check') THEN
        ALTER TABLE public.profiles
            ADD CONSTRAINT profiles_waiting_reason_check
            CHECK (waiting_reason IS NULL OR waiting_reason IN ('cash', 'already_paid'));
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'profiles_waiting_reason_active_check') THEN
        ALTER TABLE public.profiles
            ADD CONSTRAINT profiles_waiting_reason_active_check
            CHECK (account_status = 'waiting' OR waiting_reason IS NULL);
    END IF;
END $$;

-- Existing accounts stay active.
UPDATE public.profiles
SET account_status = 'active'
WHERE account_status IS NULL;

-- ---------- 2. New signups always start waiting ----------

CREATE OR REPLACE FUNCTION public.handle_new_user()
RETURNS TRIGGER AS $$
DECLARE
    v_path TEXT;
BEGIN
    v_path := COALESCE(NEW.raw_user_meta_data->>'signup_path', '');
    INSERT INTO public.profiles
        (id, email, full_name, phone, role, account_status, waiting_reason, waiting_child_name)
    VALUES (
        NEW.id,
        NEW.email,
        COALESCE(NULLIF(NEW.raw_user_meta_data->>'full_name', ''), NEW.email),
        COALESCE(NEW.raw_user_meta_data->>'phone', ''),
        'parent',
        'waiting',
        CASE WHEN v_path IN ('cash', 'already_paid') THEN v_path ELSE NULL END,
        NULLIF(left(trim(COALESCE(NEW.raw_user_meta_data->>'child_name', '')), 120), '')
    )
    ON CONFLICT (id) DO NOTHING;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql SECURITY DEFINER SET search_path = public;

-- ---------- 3. Parents cannot change their own status or reason ----------

CREATE OR REPLACE FUNCTION public.current_profile_account_status()
RETURNS TEXT
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public
AS $$ SELECT account_status FROM public.profiles WHERE id = auth.uid(); $$;

CREATE OR REPLACE FUNCTION public.current_profile_waiting_reason()
RETURNS TEXT
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public
AS $$ SELECT waiting_reason FROM public.profiles WHERE id = auth.uid(); $$;

CREATE OR REPLACE FUNCTION public.current_profile_waiting_child_name()
RETURNS TEXT
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public
AS $$ SELECT waiting_child_name FROM public.profiles WHERE id = auth.uid(); $$;

REVOKE ALL ON FUNCTION public.current_profile_account_status() FROM public, anon;
REVOKE ALL ON FUNCTION public.current_profile_waiting_reason() FROM public, anon;
REVOKE ALL ON FUNCTION public.current_profile_waiting_child_name() FROM public, anon;
GRANT EXECUTE ON FUNCTION public.current_profile_account_status() TO authenticated;
GRANT EXECUTE ON FUNCTION public.current_profile_waiting_reason() TO authenticated;
GRANT EXECUTE ON FUNCTION public.current_profile_waiting_child_name() TO authenticated;

DROP POLICY IF EXISTS "Users can update own profile" ON public.profiles;
CREATE POLICY "Users can update own profile" ON public.profiles
    FOR UPDATE USING (auth.uid() = id)
    WITH CHECK (
        auth.uid() = id
        AND role = public.current_profile_role()
        AND account_status = public.current_profile_account_status()
        AND waiting_reason IS NOT DISTINCT FROM public.current_profile_waiting_reason()
        AND waiting_child_name IS NOT DISTINCT FROM public.current_profile_waiting_child_name()
    );

DROP POLICY IF EXISTS "Allow profile creation" ON public.profiles;
CREATE POLICY "Allow profile creation" ON public.profiles
    FOR INSERT WITH CHECK (
        auth.uid() = id
        AND role = 'parent'
        AND account_status = 'waiting'
        AND waiting_reason IS NULL
        AND waiting_child_name IS NULL
    );

-- Second layer: a trigger blocks any non-admin parent update of the account
-- state fields. Service-role calls (PayFast RPC) and the admin RPC pass.
CREATE OR REPLACE FUNCTION public.protect_profile_account_state()
RETURNS TRIGGER
LANGUAGE plpgsql SECURITY DEFINER SET search_path = public
AS $$
BEGIN
    IF (NEW.account_status IS DISTINCT FROM OLD.account_status
        OR NEW.waiting_reason IS DISTINCT FROM OLD.waiting_reason
        OR NEW.waiting_child_name IS DISTINCT FROM OLD.waiting_child_name
        OR NEW.approved_at IS DISTINCT FROM OLD.approved_at
        OR NEW.approved_by IS DISTINCT FROM OLD.approved_by) THEN
        IF auth.uid() IS NOT NULL
           AND public.current_profile_role() IS DISTINCT FROM 'admin' THEN
            RAISE EXCEPTION 'Only the school can change account status'
                USING ERRCODE = '42501';
        END IF;
    END IF;
    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS profiles_protect_account_state ON public.profiles;
CREATE TRIGGER profiles_protect_account_state
    BEFORE UPDATE ON public.profiles
    FOR EACH ROW EXECUTE FUNCTION public.protect_profile_account_state();

-- ---------- 4. Waiting parents cannot read or write app data ----------

DO $$
DECLARE
    t TEXT;
BEGIN
    FOREACH t IN ARRAY ARRAY[
        'activity_log', 'app_config', 'applications', 'attendance',
        'collection_persons', 'documents', 'invoices', 'medical_info',
        'messages', 'notification_preferences', 'notifications', 'payments',
        'permissions', 'student_sports', 'students'
    ]
    LOOP
        EXECUTE format('DROP POLICY IF EXISTS waiting_parent_block ON public.%I', t);
        EXECUTE format(
            'CREATE POLICY waiting_parent_block ON public.%I AS RESTRICTIVE FOR ALL TO authenticated '
            'USING (public.current_profile_account_status() = ''active'') '
            'WITH CHECK (public.current_profile_account_status() = ''active'')',
            t
        );
    END LOOP;
END $$;

-- ---------- 5. PayFast registration confirmation activates the account ----------

CREATE OR REPLACE FUNCTION public.verify_payfast_payment(
  p_verify_token TEXT,
  p_m_payment_id TEXT,
  p_pf_payment_id TEXT,
  p_amount NUMERIC
) RETURNS JSON
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_expected_token TEXT;
  v_invoice RECORD;
  v_expected NUMERIC;
  v_parent_id UUID;
  v_updated INT;
BEGIN
  SELECT verify_token INTO v_expected_token
  FROM private.payfast_settings WHERE id = 1;

  IF v_expected_token IS NULL OR p_verify_token IS NULL
     OR p_verify_token <> v_expected_token THEN
    RETURN json_build_object('status', 'forbidden');
  END IF;

  IF p_amount IS NULL OR p_amount <= 0 THEN
    RETURN json_build_object('status', 'amount_mismatch',
      'expected', 0, 'received', COALESCE(p_amount, 0));
  END IF;

  -- Registration fee: reference is "registration_<parentId>". No invoice is
  -- attached; the expected amount comes from app_config.
  IF p_m_payment_id LIKE 'registration_%' THEN
    BEGIN
      v_parent_id := substring(p_m_payment_id from 14)::uuid;
    EXCEPTION WHEN others THEN
      RETURN json_build_object('status', 'not_found');
    END;

    IF NOT EXISTS (SELECT 1 FROM profiles WHERE id = v_parent_id) THEN
      RETURN json_build_object('status', 'not_found');
    END IF;

    SELECT COALESCE(value::numeric, 0) INTO v_expected
    FROM app_config WHERE key = 'registration_fee';

    IF v_expected IS NULL OR v_expected <= 0 THEN
      RETURN json_build_object('status', 'not_found');
    END IF;

    IF abs(v_expected - p_amount) > 0.01 THEN
      RETURN json_build_object('status', 'amount_mismatch',
        'expected', v_expected, 'received', p_amount);
    END IF;

    -- Mark any pending registration payment verified; otherwise record one.
    UPDATE payments
    SET status = 'verified',
        amount = v_expected,
        verified_at = now(),
        proof_url = 'PayFast Transaction: ' || p_pf_payment_id,
        updated_at = now()
    WHERE parent_id = v_parent_id
      AND invoice_id IS NULL
      AND payment_method = 'payfast'
      AND status = 'pending';
    GET DIAGNOSTICS v_updated = ROW_COUNT;

    IF v_updated = 0 THEN
      INSERT INTO payments
        (parent_id, amount, payment_method, status, proof_url, payment_date, verified_at)
      VALUES
        (v_parent_id, v_expected, 'payfast', 'verified',
         'PayFast Transaction: ' || p_pf_payment_id, now(), now());
    END IF;

    -- A confirmed PayFast registration payment activates a waiting account.
    -- Cash / already-paid accounts still need owner approval and are not
    -- activated here.
    UPDATE profiles
    SET account_status = 'active',
        waiting_reason = NULL,
        approved_at = now(),
        updated_at = now()
    WHERE id = v_parent_id
      AND account_status = 'waiting'
      AND waiting_reason IS NULL;

    RETURN json_build_object('status', 'verified', 'registration', true);
  END IF;

  -- Normal invoice payment: the invoice total is the source of truth.
  BEGIN
    SELECT i.id, i.amount, i.status, i.student_id, s.parent_id
      INTO v_invoice
      FROM invoices i
      JOIN students s ON s.id = i.student_id
     WHERE i.id = p_m_payment_id::uuid;
  EXCEPTION WHEN others THEN
    RETURN json_build_object('status', 'not_found');
  END;

  IF NOT FOUND THEN
    RETURN json_build_object('status', 'not_found');
  END IF;

  IF v_invoice.status NOT IN ('pending', 'overdue') THEN
    RETURN json_build_object('status', 'not_found');
  END IF;

  IF abs(v_invoice.amount - p_amount) > 0.01 THEN
    RETURN json_build_object('status', 'amount_mismatch',
      'expected', v_invoice.amount, 'received', p_amount);
  END IF;

  UPDATE payments
  SET status = 'verified',
      amount = v_invoice.amount,
      verified_at = now(),
      proof_url = 'PayFast Transaction: ' || p_pf_payment_id,
      updated_at = now()
  WHERE invoice_id = v_invoice.id
    AND parent_id = v_invoice.parent_id
    AND payment_method = 'payfast'
    AND status = 'pending';
  GET DIAGNOSTICS v_updated = ROW_COUNT;

  IF v_updated = 0 THEN
    INSERT INTO payments
      (invoice_id, student_id, parent_id, amount, payment_method, status,
       proof_url, payment_date, verified_at)
    VALUES
      (v_invoice.id, v_invoice.student_id, v_invoice.parent_id, v_invoice.amount,
       'payfast', 'verified', 'PayFast Transaction: ' || p_pf_payment_id, now(), now());
  END IF;

  UPDATE invoices
  SET status = 'paid',
      paid_date = CURRENT_DATE,
      updated_at = now()
  WHERE id = v_invoice.id
    AND status IN ('pending', 'overdue');

  RETURN json_build_object('status', 'verified', 'invoice_id', v_invoice.id);
END;
$$;

REVOKE ALL ON FUNCTION public.verify_payfast_payment(TEXT, TEXT, TEXT, NUMERIC)
  FROM public, anon, authenticated;

-- ---------- 6. Owner-only approve / remove RPCs ----------

CREATE OR REPLACE FUNCTION public.admin_approve_waiting_parent(p_parent_id UUID)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_caller UUID := auth.uid();
  v_target RECORD;
  v_fee NUMERIC;
  v_method TEXT;
  v_proof TEXT;
BEGIN
  IF v_caller IS NULL OR public.current_profile_role() IS DISTINCT FROM 'admin' THEN
    RETURN jsonb_build_object('status', 'forbidden');
  END IF;

  SELECT id, account_status, waiting_reason
    INTO v_target
    FROM public.profiles
   WHERE id = p_parent_id
   FOR UPDATE;

  IF NOT FOUND THEN
    RETURN jsonb_build_object('status', 'not_found');
  END IF;
  IF v_target.account_status <> 'waiting' THEN
    RETURN jsonb_build_object('status', 'not_waiting');
  END IF;

  UPDATE public.profiles
  SET account_status = 'active',
      waiting_reason = NULL,
      approved_at = now(),
      approved_by = v_caller,
      updated_at = now()
  WHERE id = p_parent_id;

  -- Record the confirmed R500 registration fee so the parent is never asked
  -- for it again, unless a verified payment already exists.
  IF NOT EXISTS (
    SELECT 1 FROM public.payments
    WHERE parent_id = p_parent_id
      AND invoice_id IS NULL
      AND status = 'verified'
  ) THEN
    SELECT COALESCE(value::numeric, 0) INTO v_fee
    FROM public.app_config WHERE key = 'registration_fee';

    IF v_fee > 0 THEN
      IF v_target.waiting_reason = 'already_paid' THEN
        v_method := 'eft';
        v_proof := 'Already paid — confirmed by school';
      ELSIF v_target.waiting_reason = 'cash' THEN
        v_method := 'cash';
        v_proof := 'Cash — confirmed by school';
      ELSE
        v_method := 'cash';
        v_proof := 'Confirmed by school';
      END IF;

      INSERT INTO public.payments
        (parent_id, amount, payment_method, status, proof_url, payment_date, verified_at)
      VALUES
        (p_parent_id, v_fee, v_method, 'verified', v_proof, now(), now());
    END IF;
  END IF;

  RETURN jsonb_build_object('status', 'approved');
END;
$$;

CREATE OR REPLACE FUNCTION public.admin_remove_waiting_parent(p_parent_id UUID)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_caller UUID := auth.uid();
  v_status TEXT;
BEGIN
  IF v_caller IS NULL OR public.current_profile_role() IS DISTINCT FROM 'admin' THEN
    RETURN jsonb_build_object('status', 'forbidden');
  END IF;

  SELECT account_status INTO v_status
  FROM public.profiles WHERE id = p_parent_id;

  IF NOT FOUND THEN
    RETURN jsonb_build_object('status', 'not_found');
  END IF;
  IF v_status <> 'waiting' THEN
    RETURN jsonb_build_object('status', 'not_waiting');
  END IF;

  DELETE FROM public.payments WHERE parent_id = p_parent_id;
  DELETE FROM auth.users WHERE id = p_parent_id;

  RETURN jsonb_build_object('status', 'removed');
END;
$$;

REVOKE ALL ON FUNCTION public.admin_approve_waiting_parent(UUID) FROM public, anon;
REVOKE ALL ON FUNCTION public.admin_remove_waiting_parent(UUID) FROM public, anon;
GRANT EXECUTE ON FUNCTION public.admin_approve_waiting_parent(UUID) TO authenticated;
GRANT EXECUTE ON FUNCTION public.admin_remove_waiting_parent(UUID) TO authenticated;
