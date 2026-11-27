-- Replaced by the built-in uuidv7() in PostgreSQL 18; drop this migration when the stack moves to 18.
-- 48-bit unix milliseconds, then the random bits of a v4 UUID with the version nibble set to 7.
CREATE FUNCTION uuidv7() RETURNS uuid
    LANGUAGE sql VOLATILE PARALLEL SAFE
    AS $$
    SELECT encode(
        set_bit(
            set_bit(
                overlay(uuid_send(gen_random_uuid())
                    PLACING substring(int8send(floor(extract(epoch FROM clock_timestamp()) * 1000)::bigint) FROM 3)
                    FROM 1 FOR 6),
                52, 1),
            53, 1),
        'hex')::uuid
$$;
