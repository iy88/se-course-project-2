CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE sk02_vector_fixture (
    id UUID PRIMARY KEY,
    embedding VECTOR(3) NOT NULL
);
