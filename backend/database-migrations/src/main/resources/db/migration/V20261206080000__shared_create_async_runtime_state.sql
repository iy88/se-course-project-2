CREATE TABLE public.async_runtime_state (
    singleton boolean PRIMARY KEY CHECK (singleton),
    gate_state text NOT NULL CHECK (gate_state IN ('OPEN', 'FENCED')),
    recovery_epoch uuid NOT NULL,
    topology_version text NOT NULL CHECK (btrim(topology_version) <> ''),
    recovery_record_ref text
);
