# PostgreSQL database module

The module creates one private PostgreSQL RDS instance, subnet group,
database security group, and administrator credential secret per module
instance. Environments instantiate it with `for_each` over their database
configuration map. Device and Publication each receive their own RDS
instance; they do not share one PostgreSQL server. Each DB allows PostgreSQL
ingress from its matching service security group, plus the optional bastion
group used for administration.

Database passwords are passed separately from non-sensitive database
configuration and are not written to checked-in tfvars examples. The module
stores its credential JSON in Secrets Manager; Terraform state and saved
plans must therefore remain access-controlled.

For additional services, `master_username` and
`TF_VAR_additional_database_passwords` are reserved for DB administration.
`application_username` is a distinct, non-privileged login; its independent
password comes from `TF_VAR_additional_database_application_passwords`.
Terraform stores the application credential JSON in a separate Secrets
Manager secret and ECS receives only that service's username/password fields.
Sensitive variables mask normal CLI output but do not prevent values from
being stored in Terraform state and saved plans.

Terraform cannot connect to the private RDS instances to create PostgreSQL
roles. After provisioning and before enabling ECS, use an authorized private
TLS connection (for example through the configured SSM bastion) to run the
matching script in `scripts/` as the DB administrator. The script creates the
application role with restricted role attributes, prompts for its password
using psql's non-echoing `\password`, revokes public `CONNECT` on the default
`postgres` and `template1` databases while retaining administrator access,
revokes public access to the application database/schema, grants `CONNECT` to
the application role only on its database, and configures schema/object
privileges. Enter the same application password supplied to Secrets Manager.
Do not pass passwords in shell arguments, commit them, or run the script where
terminal input is logged.

The SQL scripts are repeatable for grants; `\password` intentionally resets
the role password on each run, so provide the current configured application
password when rerunning. Existing Identity and Organization database
configuration is unchanged.

For example, from PowerShell after opening an authorized SSM port-forward
tunnel, connect to the private endpoint using TLS and run the matching script:

```powershell
psql "host=<device-rds-endpoint> port=5432 dbname=postgres user=device_admin sslmode=require" -X --file=infrastructure\terraform\modules\database\scripts\device-application-role.sql
psql "host=<publication-rds-endpoint> port=5432 dbname=postgres user=pub_admin sslmode=require" -X --file=infrastructure\terraform\modules\database\scripts\publication-application-role.sql
```

`psql` prompts for the administrator password and then the application
password; do not put either in the command line.

Storage class, backup retention, and Multi-AZ values can be overridden per
database. Consider AWS Academy quotas and recurring RDS costs before enabling
an additional database.
