-- V20: Shared matcher for the number-series master rules used by consumable KPI aggregation.
-- Mirrors MasterLookup.Ctx.matchesSeries: '*' is the only wildcard; every other character is literal.
CREATE OR REPLACE FUNCTION inventory_series_matches(p_code text, p_pattern text)
RETURNS boolean
LANGUAGE plpgsql
IMMUTABLE
AS $$
DECLARE
    code text := btrim(p_code);
    pat text := btrim(p_pattern);
    like_pattern text;
BEGIN
    IF code IS NULL OR pat IS NULL OR pat = '' THEN
        RETURN FALSE;
    END IF;

    IF pat = '*' THEN
        RETURN TRUE;
    END IF;

    -- Escape LIKE metacharacters before translating the Java-style '*' wildcard.
    like_pattern := replace(pat, '\', '\\');
    like_pattern := replace(like_pattern, '%', '\%');
    like_pattern := replace(like_pattern, '_', '\_');
    like_pattern := replace(like_pattern, '*', '%');

    RETURN code ILIKE like_pattern ESCAPE '\';
END;
$$;
