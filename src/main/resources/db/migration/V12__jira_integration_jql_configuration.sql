ALTER TABLE jira_integration
    ALTER COLUMN jira_webhook_id DROP NOT NULL;

ALTER TABLE jira_integration
    ADD COLUMN IF NOT EXISTS jql_filter TEXT;

UPDATE jira_integration
SET connection_status = 'CONFIGURATION_REQUIRED',
    webhook_health = 'DISABLED'
WHERE integration_type = 'OAUTH'
  AND (jql_filter IS NULL OR btrim(jql_filter) = '')
  AND connection_status = 'CONNECTED';
