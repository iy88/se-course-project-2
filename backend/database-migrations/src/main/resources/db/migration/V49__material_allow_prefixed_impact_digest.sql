-- CourseSupport.digest returns the algorithm prefix plus 64 hexadecimal digits.
ALTER TABLE public.material_takedown_request ALTER COLUMN impact_fingerprint TYPE varchar(71);
