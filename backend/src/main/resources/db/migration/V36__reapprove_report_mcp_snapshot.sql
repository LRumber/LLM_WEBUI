-- Earlier approvals did not verify the snapshot and artifact tools.
UPDATE workshop_executor_binding SET enabled=false
WHERE executor='report_generate' AND enabled;
