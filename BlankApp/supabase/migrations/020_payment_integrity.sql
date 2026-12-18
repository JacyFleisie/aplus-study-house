-- 020: Payment integrity hardening.
--
-- Fixes found during the pre-launch payment review:
--   1. A profile could be self-promoted from parent to admin because the
--      "Users can update own profile" policy had no role guard, and signup
--      metadata could set role=admin through handle_new_user. Both paths are
--      closed; new profiles are always created as parent.
--   2. Parents could UPDATE their own pending payments (tamper amount/batch)
--      and INSERT payments with any status (e.g. verified). Parent writes are
--      now limited to a pending cash/payfast/eft row for an invoice they own.
--   3. verify_payfast_payment trusted the amount stored on the client-created
--      payments row. It now verifies the ITN amount against the invoice total
--      (or the configured registration fee), checks the invoice is payable and
--      belongs to the payment's parent, and records/normalises the payment
--      row itself. The client can no longer pay R0.01 for a R1700 invoice.
--   4. Registration-fee PayFast payments are now recorded as verified even
--      though the app never creates a pending payment row for them.
--   5. verify_payfast_batch_payment now verifies each pending row belongs to
--      the invoice's parent, the invoice is payable, and the batch total
--      equals the sum of invoice amounts (not client-entered payment amounts).

-- The checkout edge function reads the registration fee with the service
-- role; app_config was only granted to anon/authenticated in migration 004.
GRANT SELECT ON public.app_config TO service_role;

-- ---------- 1. Profile / role escalation guards ----------

CREATE OR REPLACE FUNCTION public.current_profile_role()
RETURNS TEXT
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public
AS $$
    SELECT role FROM public.profiles WHERE id = auth.uid();
$$;
REVOKE ALL ON FUNCTION public.current_profile_role() FROM public, anon;
GRANT EXECUTE ON FUNCTION public.current_profile_role() TO authenticated;

DROP POLICY IF EXISTS "Users can update own profile" ON public.profiles;
CREATE POLICY "Users can update own profile" ON public.profiles
    FOR UPDATE USING (auth.uid() = id)
    WITH CHECK (auth.uid() = id AND role = public.current_profile_role());

DROP POLICY IF EXISTS "Allow profile creation" ON public.profiles;
CREATE POLICY "Allow profile creation" ON public.profiles
    FOR INSERT WITH CHECK (auth.uid() = id AND role = 'parent');

-- New auth users always become parents. The old trigger trusted
-- raw_user_meta_data->>'role', which a caller could set to 'admin' at signup.
CREATE OR REPLACE FUNCTION public.handle_new_user()
RETURNS TRIGGER AS $$
BEGIN
    INSERT INTO public.profiles (id, email, full_name, phone, role)
    VALUES (
        NEW.id,
        NEW.email,
        COALESCE(NEW.raw_user_meta_data->>'full_name', NEW.email),
        COALESCE(NEW.raw_user_meta_data->>'phone', ''),
        'parent'
    )
    ON CONFLICT (id) DO NOTHING;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql SECURITY DEFINER SET search_path = public;

-- ---------- 2. Parent payment write limits ----------

DROP POLICY IF EXISTS payments_parent_update ON public.payments;
DROP POLICY IF EXISTS "Parents can create own payments" ON public.payments;
DROP POLICY IF EXISTS payments_parent_insert ON public.payments;

CREATE POLICY payments_parent_insert ON public.payments
    FOR INSERT WITH CHECK (
        parent_id = auth.uid()
        AND status = 'pending'
        AND payment_method IN ('cash', 'payfast', 'eft')
        AND (
            invoice_id IS NULL
            OR EXISTS (
                SELECT 1
                FROM public.invoices i
                JOIN public.students s ON s.id = i.student_id
                WHERE i.id = payments.invoice_id
                  AND s.parent_id = auth.uid()
            )
        )
    );

-- ---------- 3 & 4. Single payment verification ----------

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

-- ---------- 5. Batch payment verification ----------

CREATE OR REPLACE FUNCTION public.verify_payfast_batch_payment(
  p_verify_token TEXT,
  p_batch_id TEXT,
  p_amount NUMERIC,
  p_pf_payment_id TEXT
) RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_expected_token TEXT;
  v_expected NUMERIC;
  v_rows INT;
  v_total INT;
  v_bad INT;
  v_updated INT;
BEGIN
  SELECT verify_token INTO v_expected_token
  FROM private.payfast_settings WHERE id = 1;

  IF v_expected_token IS NULL OR p_verify_token IS NULL
     OR p_verify_token <> v_expected_token THEN
    RETURN jsonb_build_object('status', 'forbidden');
  END IF;

  SELECT COUNT(*) INTO v_total
  FROM payments
  WHERE batch_id = p_batch_id
    AND payment_method = 'payfast'
    AND status = 'pending';

  SELECT
    COUNT(*),
    COUNT(*) FILTER (
      WHERE s.parent_id <> p.parent_id
         OR i.status NOT IN ('pending', 'overdue')
    ),
    COALESCE(SUM(i.amount), 0)
  INTO v_rows, v_bad, v_expected
  FROM payments p
  JOIN invoices i ON i.id = p.invoice_id
  JOIN students s ON s.id = i.student_id
  WHERE p.batch_id = p_batch_id
    AND p.payment_method = 'payfast'
    AND p.status = 'pending';

  IF v_total = 0 OR v_rows IS NULL OR v_rows <> v_total THEN
    RETURN jsonb_build_object('status', 'not_found');
  END IF;

  IF v_bad > 0 THEN
    RETURN jsonb_build_object('status', 'not_found');
  END IF;

  IF abs(v_expected - p_amount) > 0.01 THEN
    RETURN jsonb_build_object('status', 'amount_mismatch',
      'expected', v_expected, 'received', p_amount);
  END IF;

  UPDATE payments p
  SET status = 'verified',
      amount = i.amount,
      verified_at = now(),
      proof_url = 'PayFast Transaction: ' || p_pf_payment_id,
      updated_at = now()
  FROM invoices i
  WHERE i.id = p.invoice_id
    AND p.batch_id = p_batch_id
    AND p.payment_method = 'payfast'
    AND p.status = 'pending';
  GET DIAGNOSTICS v_updated = ROW_COUNT;

  UPDATE invoices i
  SET status = 'paid',
      paid_date = CURRENT_DATE,
      updated_at = now()
  FROM payments p
  WHERE p.batch_id = p_batch_id
    AND p.invoice_id = i.id
    AND p.status = 'verified'
    AND p.payment_method = 'payfast'
    AND p.amount = i.amount;

  RETURN jsonb_build_object('status', 'verified',
    'batch_id', p_batch_id, 'payments_verified', v_updated);
END;
$$;

-- ---------- Grants: no direct PostgREST access to verify RPCs ----------
REVOKE ALL ON FUNCTION public.verify_payfast_payment(TEXT, TEXT, TEXT, NUMERIC)
  FROM public, anon, authenticated;
REVOKE ALL ON FUNCTION public.verify_payfast_batch_payment(TEXT, TEXT, NUMERIC, TEXT)
  FROM public, anon, authenticated;
