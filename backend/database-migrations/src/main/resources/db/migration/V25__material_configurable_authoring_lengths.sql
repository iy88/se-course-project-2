-- The material service validates these user inputs against deployment-specific limits.
ALTER TABLE public.material ALTER COLUMN name TYPE text;
ALTER TABLE public.material_version ALTER COLUMN version_note TYPE text;
ALTER TABLE public.material_upload_ticket ALTER COLUMN file_name TYPE text;
ALTER TABLE public.material_file ALTER COLUMN file_name TYPE text;

-- Image references include the original file name and a "file=" prefix.
ALTER TABLE public.material_extraction_block ALTER COLUMN unit_ref TYPE text;
ALTER TABLE public.material_extraction_image ALTER COLUMN unit_ref TYPE text;
