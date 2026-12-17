-- Durable cursor for the learning aggregate's material-open projection. The material feed owns
-- the opaque sequence; this singleton row serializes concurrent projectors and advances with
-- the projected rows in one transaction. A database reset truncates this table with the feed.
CREATE TABLE public.material_open_projection_checkpoint (
    checkpoint_id smallint PRIMARY KEY CHECK (checkpoint_id = 1),
    material_open_feed_cursor text CHECK (
        material_open_feed_cursor IS NULL OR btrim(material_open_feed_cursor) <> ''),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

INSERT INTO public.material_open_projection_checkpoint (checkpoint_id, material_open_feed_cursor, updated_at)
VALUES (1, NULL, clock_timestamp());
