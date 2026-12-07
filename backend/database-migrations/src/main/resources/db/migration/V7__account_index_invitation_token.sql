CREATE UNIQUE INDEX account_verification_current_invitation_digest
    ON public.account_email_verification (code_digest)
    WHERE purpose IN ('INVITE_TEACHER', 'INVITE_ADMIN')
      AND consumed_at IS NULL AND revoked_at IS NULL;
