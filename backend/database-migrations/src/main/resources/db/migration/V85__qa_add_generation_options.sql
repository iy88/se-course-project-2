-- Frozen generation options on each accepted QA generation. Legacy rows receive the default
-- request and effective values (query rewrite off, provider default thinking, v1 fingerprint).
ALTER TABLE public.qa_generation
    ADD COLUMN requested_query_rewrite_enabled boolean NOT NULL DEFAULT false,
    ADD COLUMN requested_thinking_level text,
    ADD COLUMN effective_query_rewrite_enabled boolean NOT NULL DEFAULT false,
    ADD COLUMN effective_thinking_level text NOT NULL DEFAULT 'PROVIDER_DEFAULT',
    ADD COLUMN options_version text NOT NULL DEFAULT 'qa-generation-options-v1',
    ADD COLUMN options_fingerprint text NOT NULL
        DEFAULT '46097a14a67b4a7685175ff25634824bbe5c550dbc16fcd56080009db29ffe96';

ALTER TABLE public.qa_generation
    ADD CONSTRAINT qa_generation_requested_thinking_level_check CHECK (
        requested_thinking_level IS NULL
        OR requested_thinking_level IN ('OFF', 'LOW', 'MEDIUM', 'HIGH')),
    ADD CONSTRAINT qa_generation_effective_thinking_level_check CHECK (
        effective_thinking_level IN ('PROVIDER_DEFAULT', 'OFF', 'LOW', 'MEDIUM', 'HIGH')),
    ADD CONSTRAINT qa_generation_options_version_check CHECK (btrim(options_version) <> ''),
    ADD CONSTRAINT qa_generation_options_fingerprint_check CHECK (btrim(options_fingerprint) <> '');
