-- Share the passage projection between indexing, recall and calibration export.
CREATE FUNCTION skillhub_discovery_task_examples(snapshot jsonb)
RETURNS text
LANGUAGE sql IMMUTABLE STRICT PARALLEL SAFE
AS $$
    SELECT string_agg(example, E'\n' ORDER BY position)
    FROM generate_series(0, 3) AS positions(position)
    CROSS JOIN LATERAL (
        SELECT (snapshot #> '{frontmatter,x-astron-discovery-examples}') -> positions.position AS value
        WHERE jsonb_typeof(snapshot #> '{frontmatter,x-astron-discovery-examples}') = 'array'
    ) AS item
    CROSS JOIN LATERAL (SELECT btrim(item.value #>> '{}', E' \t\n\r') AS example) AS cleaned
    WHERE jsonb_typeof(item.value) = 'string' AND char_length(example) BETWEEN 1 AND 120;
$$;
