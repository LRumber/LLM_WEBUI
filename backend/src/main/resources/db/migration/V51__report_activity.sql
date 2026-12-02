ALTER TABLE report_skill_job ADD COLUMN activity JSONB NOT NULL DEFAULT '[]'::jsonb;

CREATE FUNCTION record_report_activity() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    entries JSONB;
BEGIN
    IF TG_OP = 'UPDATE' THEN
        IF NEW.status IS NOT DISTINCT FROM OLD.status AND NEW.step IS NOT DISTINCT FROM OLD.step THEN
            RETURN NEW;
        END IF;
    END IF;
    entries := NEW.activity;
    IF jsonb_array_length(entries) >= 40 THEN
        entries := entries - 0;
    END IF;
    NEW.activity := entries || jsonb_build_array(jsonb_build_object(
        'status', NEW.status, 'step', NEW.step, 'at', statement_timestamp()));
    RETURN NEW;
END;
$$;

CREATE TRIGGER report_activity
BEFORE INSERT OR UPDATE OF status, step ON report_skill_job
FOR EACH ROW EXECUTE FUNCTION record_report_activity();
