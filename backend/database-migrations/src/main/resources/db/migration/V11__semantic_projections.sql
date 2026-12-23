-- A per-generation head serializes course changes. Half-open intervals keep
-- earlier published graphs readable without cloning the entire corpus.
CREATE TABLE public.semantic_corpus (
    model_generation text PRIMARY KEY,
    corpus_revision bigint NOT NULL DEFAULT 0 CHECK (corpus_revision >= 0),
    network_projection_id uuid,
    network_revision bigint,
    minimum_similarity double precision,
    local_k integer CHECK (local_k BETWEEN 1 AND 64),
    computed_at timestamptz,
    CHECK (network_revision <= corpus_revision),
    CHECK ((network_projection_id IS NULL) = (network_revision IS NULL)),
    CHECK ((network_projection_id IS NULL) = (computed_at IS NULL))
);

CREATE TABLE public.semantic_vector_value (
    vector_digest text PRIMARY KEY,
    model_generation text NOT NULL REFERENCES public.semantic_corpus,
    dimensions integer NOT NULL CHECK (dimensions > 0),
    embedding vector NOT NULL,
    source_count integer NOT NULL CHECK (source_count > 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    CHECK (vector_dims(embedding) = dimensions AND vector_norm(embedding) > 0),
    UNIQUE (model_generation, vector_digest)
);

CREATE TABLE public.semantic_vector_projection (
    model_generation text NOT NULL REFERENCES public.semantic_corpus,
    valid_from bigint NOT NULL,
    valid_until bigint,
    node_key text NOT NULL,
    course_id uuid NOT NULL,
    content_id uuid NOT NULL,
    publication_epoch bigint NOT NULL,
    section_id uuid,
    chapter_id uuid,
    vector_digest text,
    PRIMARY KEY (model_generation, node_key, valid_from),
    FOREIGN KEY (model_generation, vector_digest) REFERENCES public.semantic_vector_value(model_generation, vector_digest),
    CHECK (valid_until IS NULL OR valid_until > valid_from),
    CHECK ((section_id IS NULL) = (chapter_id IS NULL)),
    CHECK (node_key = CASE WHEN section_id IS NULL THEN 'COURSE:' || course_id
                          ELSE 'SECTION:' || course_id || ':' || section_id END)
);
CREATE UNIQUE INDEX semantic_current_node ON public.semantic_vector_projection(model_generation, node_key)
    WHERE valid_until IS NULL;
CREATE INDEX semantic_course_nodes ON public.semantic_vector_projection(model_generation, course_id, valid_from);

CREATE TABLE public.semantic_network_neighbor (
    network_projection_id uuid NOT NULL,
    neighbor_family text NOT NULL CHECK (neighbor_family IN ('COURSE','SECTION_LOCAL','SECTION_CROSS')),
    source_node_key text NOT NULL,
    target_node_key text NOT NULL,
    rank integer NOT NULL CHECK (rank BETWEEN 1 AND 64),
    similarity double precision NOT NULL CHECK (similarity BETWEEN -1 AND 1),
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (network_projection_id, source_node_key, neighbor_family, rank),
    UNIQUE (network_projection_id, source_node_key, target_node_key),
    CHECK (source_node_key <> target_node_key),
    CHECK ((neighbor_family = 'COURSE') = (source_node_key LIKE 'COURSE:%')),
    CHECK ((neighbor_family = 'COURSE') = (target_node_key LIKE 'COURSE:%')),
    CHECK ((neighbor_family = 'SECTION_LOCAL') =
        (split_part(source_node_key, ':', 2) = split_part(target_node_key, ':', 2)))
);
CREATE INDEX semantic_incoming ON public.semantic_network_neighbor(network_projection_id, target_node_key);

-- One row per learner is the atomic profile and published recommendation head.
CREATE TABLE public.semantic_profile (
    account_id uuid PRIMARY KEY,
    model_generation text NOT NULL REFERENCES public.semantic_corpus,
    corpus_revision bigint NOT NULL,
    profile_revision bigint NOT NULL CHECK (profile_revision > 0),
    source_digest text NOT NULL,
    interest_embedding vector NOT NULL CHECK (vector_norm(interest_embedding) > 0),
    last_visit_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL,
    sources jsonb NOT NULL CHECK (jsonb_typeof(sources) = 'array')
);
CREATE TABLE public.semantic_recommendation_item (
    account_id uuid NOT NULL REFERENCES public.semantic_profile ON DELETE CASCADE,
    rank integer NOT NULL CHECK (rank BETWEEN 1 AND 20),
    course_id uuid NOT NULL,
    content_id uuid NOT NULL,
    vector_digest text NOT NULL REFERENCES public.semantic_vector_value,
    similarity double precision NOT NULL CHECK (similarity BETWEEN -1 AND 1),
    reason_course_id uuid NOT NULL,
    reason_content_id uuid NOT NULL,
    reason_section_id uuid NOT NULL,
    PRIMARY KEY (account_id,rank),
    UNIQUE (account_id,course_id),
    CHECK (course_id <> reason_course_id)
);
