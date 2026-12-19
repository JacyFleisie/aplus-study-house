-- 022: Choose the signup path only after the registration forms are submitted.
--
-- New order:
--   1. Parent creates account -> profiles.account_status = 'waiting',
--      signup_path = NULL, waiting_reason = NULL.
--   2. Waiting parent with signup_path NULL may fill in the registration forms
--      and submit their own application only. All other app tables stay blocked.
--   3. After submit, the app shows Pay by card / Pay cash / Already paid.
--      public.choose_signup_path() refuses a path until an application exists,
--      then saves signup_path and sets waiting_reason for cash/already_paid.
--   4. Card activation and approval require a chosen signup_path.
--
-- To remove one signup path later, hide its button in SignupPathScreen.kt;
-- existing accounts and the other paths stay unchanged.

-- ---------- 1. Profile signup_path column ----------

ALTER TABLE public.profiles
    ADD COLUMN IF NOT EXISTS signup_path TEXT;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'profiles_signup_path_check') THEN
        ALTER TABLE public.profiles
            ADD CONSTRAINT profiles_signup_path_check
            CHECK (signup_path IS NULL OR signup_path IN ('card', 'cash', 'already_paid'));
    END IF;
END $$;

-- Existing waiting accounts from v1.6.23 already picked a path.
UPDATE public.profiles
SET signup_path = COALESCE(waiting_reason, 'card')
WHERE account_status = 'waiting'
  AND signup_path IS NULL;

-- ---------- 2. New signups start waiting with no path chosen ----------

CREATE OR REPLACE FUNCTION public.handle_new_user()
RETURNS TRIGGER AS $$
BEGIN
    INSERT INTO public.profiles
        (id, email, full_name, phone, role, account_status, waiting_reason, waiting_child_name, signup_path)
    VALUES (
        NEW.id,
        NEW.email,
        COALESCE(NULLIF(NEW.raw_user_meta_data->>'full_name', ''), NEW.email),
        COALESCE(NEW.raw_user_meta_data->>'phone', ''),
        'parent',
        'waiting',
        NULL,
        NULLIF(left(trim(COALESCE(NEW.raw_user_meta_data->>'child_name', '')), 120), ''),
        NULL
    )
    ON CONFLICT (id) DO NOTHING;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql SECURITY DEFINER SET search_path = public;

-- ---------- 3. Parents cannot change signup_path or account state ----------

CREATE OR REPLACE FUNCTION public.current_profile_signup_path()
RETURNS TEXT
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public
AS $$ SELECT signup_path FROM public.profiles WHERE id = auth.uid(); $$;

REVOKE ALL ON FUNCTION public.current_profile_signup_path() FROM public, anon;
GRANT EXECUTE ON FUNCTION public.current_profile_signup_path() TO authenticated;

DROP POLICY IF EXISTS "Users can update own profile" ON public.profiles;
CREATE POLICY "Users can update own profile" ON public.profiles
    FOR UPDATE USING (auth.uid() = id)
    WITH CHECK (
        auth.uid() = id
        AND role = public.current_profile_role()
        AND account_status = public.current_profile_account_status()
        AND waiting_reason IS NOT DISTINCT FROM public.current_profile_waiting_reason()
        AND waiting_child_name IS NOT DISTINCT FROM public.current_profile_waiting_child_name()
        AND signup_path IS NOT DISTINCT FROM public.current_profile_signup_path()
    );

DROP POLICY IF EXISTS "Allow profile creation" ON public.profiles;
CREATE POLICY "Allow profile creation" ON public.profiles
    FOR INSERT WITH CHECK (
        auth.uid() = id
        AND role = 'parent'
        AND account_status = 'waiting'
        AND waiting_reason IS NULL
        AND waiting_child_name IS NULL
        AND signup_path IS NULL
    );

CREATE OR REPLACE FUNCTION public.protect_profile_account_state()
RETURNS TRIGGER
LANGUAGE plpgsql SECURITY DEFINER SET search_path = public
AS $$
BEGIN
    -- Only the SECURITY DEFINER choose_signup_path() function sets this
    -- transaction-local flag to record the parent's own path choice.
    IF current_setting('app.signup_path_change', true) = 'on' THEN
        RETURN NEW;
    END IF;
    IF (NEW.account_status IS DISTINCT FROM OLD.account_status
        OR NEW.waiting_reason IS DISTINCT FROM OLD.waiting_reason
        OR NEW.waiting_child_name IS DISTINCT FROM OLD.waiting_child_name
        OR NEW.signup_path IS DISTINCT FROM OLD.signup_path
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

-- ---------- 4. Onboarding can write its own application only ----------

-- Waiting parents with no signup_path yet may read/write their own application
-- (the registration forms + submit step). All other app tables stay blocked.
DROP POLICY IF EXISTS waiting_parent_block ON public.applications;
CREATE POLICY waiting_parent_block ON public.applications
    AS RESTRICTIVE FOR ALL TO authenticated
    USING (
        public.current_profile_account_status() = 'active'
        OR (
            public.current_profile_account_status() = 'waiting'
            AND public.current_profile_signup_path() IS NULL
            AND parent_id = auth.uid()
        )
    )
    WITH CHECK (
        public.current_profile_account_status() = 'active'
        OR (
            public.current_profile_account_status() = 'waiting'
            AND public.current_profile_signup_path() IS NULL
            AND parent_id = auth.uid()
        )
    );

-- ---------- 5. Choose signup path only after registration submit ----------

CREATE OR REPLACE FUNCTION public.choose_signup_path(p_path TEXT)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
    v_uid UUID := auth.uid();
    v_profile RECORD;
    v_child TEXT;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'forbidden');
    END IF;

    IF p_path IS NULL OR p_path NOT IN ('card', 'cash', 'already_paid') THEN
        RETURN jsonb_build_object('status', 'invalid_path');
    END IF;

    SELECT id, role, account_status, signup_path
      INTO v_profile
      FROM public.profiles
     WHERE id = v_uid
     FOR UPDATE;

    IF NOT FOUND OR v_profile.role IS DISTINCT FROM 'parent' THEN
        RETURN jsonb_build_object('status', 'forbidden');
    END IF;
    IF v_profile.signup_path IS NOT NULL THEN
        RETURN jsonb_build_object('status', 'already_chosen');
    END IF;
    IF v_profile.account_status <> 'waiting' THEN
        RETURN jsonb_build_object('status', 'not_waiting');
    END IF;

    -- The registration application must exist before a path can be chosen.
    SELECT NULLIF(trim(concat_ws(' ', student_first_name, student_last_name)), '')
      INTO v_child
      FROM public.applications
     WHERE parent_id = v_uid
     ORDER BY created_at DESC
     LIMIT 1;

    IF NOT FOUND THEN
        RETURN jsonb_build_object('status', 'not_ready');
    END IF;

    PERFORM set_config('app.signup_path_change', 'on', true);
    UPDATE public.profiles
       SET signup_path = p_path,
           waiting_reason = CASE WHEN p_path IN ('cash', 'already_paid') THEN p_path ELSE NULL END,
           waiting_child_name = COALESCE(v_child, waiting_child_name),
           updated_at = now()
     WHERE id = v_uid;

    RETURN jsonb_build_object('status', 'chosen', 'path', p_path);
END;
$$;

REVOKE ALL ON FUNCTION public.choose_signup_path(TEXT) FROM public, anon;
GRANT EXECUTE ON FUNCTION public.choose_signup_path(TEXT) TO authenticated;

-- ---------- 6. PayFast confirmation requires the card path ----------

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
  v_status TEXT;
  v_signup_path TEXT;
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

    SELECT account_status, signup_path
      INTO v_status, v_signup_path
      FROM profiles WHERE id = v_parent_id;
    IF NOT FOUND THEN
      RETURN json_build_object('status', 'not_found');
    END IF;

    -- A waiting account can only be activated by the card path. Accounts that
    -- have not chosen a path (or chose cash / already paid) are refused.
    IF v_status = 'waiting' AND COALESCE(v_signup_path, '') <> 'card' THEN
      RETURN json_build_object('status', 'forbidden');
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

    -- A confirmed PayFast registration payment activates a waiting card account.
    UPDATE profiles
    SET account_status = 'active',
        waiting_reason = NULL,
        approved_at = now(),
        updated_at = now()
    WHERE id = v_parent_id
      AND account_status = 'waiting'
      AND signup_path = 'card';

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

-- ---------- 7. Owner approval requires a chosen path ----------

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

  SELECT id, account_status, waiting_reason, signup_path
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
  IF v_target.signup_path IS NULL THEN
    RETURN jsonb_build_object('status', 'not_ready');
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

REVOKE ALL ON FUNCTION public.admin_approve_waiting_parent(UUID) FROM public, anon;
GRANT EXECUTE ON FUNCTION public.admin_approve_waiting_parent(UUID) TO authenticated;
