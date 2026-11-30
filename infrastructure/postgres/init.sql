\set ON_ERROR_STOP on

\getenv expense_user EXPENSE_DB_USERNAME
\getenv expense_password EXPENSE_DB_PASSWORD
\getenv budget_user BUDGET_DB_USERNAME
\getenv budget_password BUDGET_DB_PASSWORD
\getenv notification_user NOTIFICATION_DB_USERNAME
\getenv notification_password NOTIFICATION_DB_PASSWORD

-- Only the administrator needs access to the maintenance databases.
REVOKE ALL ON DATABASE postgres FROM PUBLIC;
REVOKE ALL ON DATABASE template1 FROM PUBLIC;

CREATE ROLE :"expense_user" LOGIN PASSWORD :'expense_password';
CREATE DATABASE expense_db OWNER :"expense_user";
REVOKE ALL ON DATABASE expense_db FROM PUBLIC;

CREATE ROLE :"budget_user" LOGIN PASSWORD :'budget_password';
CREATE DATABASE budget_db OWNER :"budget_user";
REVOKE ALL ON DATABASE budget_db FROM PUBLIC;

CREATE ROLE :"notification_user" LOGIN PASSWORD :'notification_password';
CREATE DATABASE notification_db OWNER :"notification_user";
REVOKE ALL ON DATABASE notification_db FROM PUBLIC;
