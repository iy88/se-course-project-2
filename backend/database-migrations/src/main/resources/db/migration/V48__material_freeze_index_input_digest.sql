-- Earlier publication receipts used the file fingerprint as their candidate identity.
ALTER TABLE public.material_version ADD COLUMN index_input_digest text;
