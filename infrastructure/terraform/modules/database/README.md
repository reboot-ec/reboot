# PostgreSQL database module

The module creates one private PostgreSQL RDS instance, subnet group,
database security group, and Secrets Manager credentials secret per module
instance. Environments instantiate it with `for_each` over their database
configuration map. Each database allows PostgreSQL ingress from its matching
service security group, plus the optional bastion group used for
administration.

Database passwords are passed separately from non-sensitive database
configuration and are not written to checked-in tfvars examples. The module
stores its credential JSON in Secrets Manager; Terraform state and saved
plans must therefore remain access-controlled.

The environment preserves the `identity` and `organization` module keys and
uses `moved` blocks from their previous named module addresses. To configure a
new service database, add a matching `additional_database_configs` entry and
provide a password using `TF_VAR_additional_database_passwords`. The service
configuration must use the same key.

Storage class, backup retention, and Multi-AZ values can be overridden per
database. Consider AWS Academy quotas and recurring RDS costs before enabling
an additional database.
